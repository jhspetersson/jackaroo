(() => {
'use strict';
const $ = s => document.querySelector(s);
const NS = 'http://www.w3.org/2000/svg';
const COLORS = ['#e3131f', '#1650f0', '#ffd400', '#0c9c4c'];
const shade = (hex, f) => '#' + [1, 3, 5].map(i => Math.round(parseInt(hex.slice(i, i + 2), 16) * f).toString(16).padStart(2, '0')).join('');
const CNAMES = ['Red', 'Blue', 'Yellow', 'Green'];
// pictures a player can choose in the lobby; the server only stores the index (keep the count in step with GameSession.AVATARS)
const AVATARS = [['🐢', 'Turtle'], ['🪴', 'Monstera'], ['🐶', 'Dog'], ['🐱', 'Cat'], ['🍾', 'Bottle'], ['🍷', 'Glass of wine'],
  ['📱', 'Mobile phone'], ['💻', 'Computer'], ['🌙', 'Moon'], ['🌸', 'Flower'], ['🦙', 'Alpaca'], ['🧀', 'Cheese']];
const faceOf = (s, seat) => { const a = AVATARS[s.avatars ? s.avatars[seat] : -1]; return a ? a[0] : esc((s.names[seat].replace(/^Bot /, '') || '?')[0].toUpperCase()); };
let avatar = localStorage.jk_avatar === undefined ? Math.floor(Math.random() * 12) : +localStorage.jk_avatar;
const SUITS = { S: '♠', H: '♥', D: '♦', C: '♣' };
const RANKS = { 1: 'A', 4: '-4', 11: 'J', 13: 'K' };   // the queen is shown as 12, which is what it moves; a 4 only moves backwards
const HINTS = { 1: 'out · 1 · 11', 13: 'out', 11: 'swap', 10: '10 · burn', 7: 'split', 5: 'any marble', 4: 'back 4' };
const TRACK = 76, SAFE = 100;
// the Jack's symbol: two arrows chasing each other round a circle (it swaps two marbles)
const SWAP_D = 'M4 12a8 8 0 0 1 13.7-5.6M18 3v4h-4M20 12a8 8 0 0 1-13.7 5.6M6 21v-4h4';
const SWAP_SVG = `<svg viewBox="0 0 24 24"><path d="${SWAP_D}"/></svg>`;

let boot = null;
let ws, state = null, lobby = null, selCard = null, path = [], sent = false, builtFor = -2;
const token = localStorage.jk_token || (localStorage.jk_token = Math.random().toString(36).slice(2) + Date.now().toString(36));

// ---------- board geometry: classic cross-shaped track, 19 holes per player, viewer's arm at the bottom ----------
const U = 8.6, Q = [];
for (let i = 0; i < 6; i++) Q.push([-2, 10.5 - i]);                    // up the left side of the arm
for (let i = 1; i <= 4; i++) Q.push([-2 - .7 * i, 5.5 - .7 * i]);        // diagonal to the next arm
for (let i = 0; i < 6; i++) Q.push([-5.5 - i, 2]);                      // out along the next arm
for (let i = 1; i <= 3; i++) Q.push([-10.5, 2 - i]);                    // across its tip
const rot = (p, k) => { let [x, y] = p; for (let i = 0; i < k; i++) [x, y] = [-y, x]; return [x * U, y * U]; };
const holes = [];
for (let j = 0; j < 76; j++) holes.push(rot(Q[j % 19], Math.floor(j / 19)));
const mySeat = () => (state && state.seat >= 0 ? state.seat : 0);
const local = seat => (seat - mySeat() + 4) % 4;
const safeXY = (ls, k) => rot([0, 9.5 - k], ls);
const BASE_C = [-5.3, 7], DIAMOND = [[0, -1], [-1, 0], [1, 0], [0, 1]];
const baseXY = (ls, i) => rot([BASE_C[0] + DIAMOND[i][0] * .95, BASE_C[1] + DIAMOND[i][1] * .95], ls);
function posXY(owner, idx, p) {
  const ls = local(owner);
  if (p < 0) return baseXY(ls, idx);
  if (p >= SAFE) return safeXY(ls, p - SAFE);
  return holes[(p - 19 * mySeat() + TRACK) % TRACK];
}

function el(tag, attrs, parent) {
  const e = document.createElementNS(NS, tag);
  for (const k in attrs) e.setAttribute(k, attrs[k]);
  if (parent) parent.appendChild(e);
  return e;
}

const svg = $('#board');
let marbleEls = [], destLayer, pileLayer, trajLayer, killLayer;
function buildBoard() {
  builtFor = mySeat();
  prevPos = null; shown = []; anims = {}; turnSeat = -1;
  svg.innerHTML = '';
  const defs = el('defs', {}, svg);
  COLORS.forEach((c, i) => {
    const g = el('radialGradient', { id: 'mg' + i, cx: '35%', cy: '30%', r: '75%' }, defs);
    // mostly flat, saturated colour: only a small highlight and a narrow darker rim, so the hue stays readable
    el('stop', { offset: '0', 'stop-color': '#fff', 'stop-opacity': '.9' }, g);
    el('stop', { offset: '.2', 'stop-color': c }, g);
    el('stop', { offset: '.78', 'stop-color': c }, g);
    el('stop', { offset: '1', 'stop-color': shade(c, .62) }, g);
  });
  const bg = el('radialGradient', { id: 'bg', cx: '45%', cy: '40%', r: '75%' }, defs);
  el('stop', { offset: '0', 'stop-color': '#ecd3a4' }, bg);
  el('stop', { offset: '1', 'stop-color': '#c79c63' }, bg);
  el('circle', { r: 103, fill: '#0e3b33' }, svg);
  el('circle', { r: 100.5, fill: '#e9c873' }, svg);
  el('circle', { r: 97.5, fill: 'url(#bg)', stroke: '#8d6a3c', 'stroke-width': .8 }, svg);
  const hole = (p, extra) => el('circle', Object.assign({ cx: p[0], cy: p[1], r: 2.9, fill: '#7b5a35' }, extra), svg);
  for (let seat = 0; seat < 4; seat++) {
    const ls = local(seat), col = COLORS[seat];
    const c = rot(BASE_C, ls);
    for (let i = 0; i < 4; i++) { const p = baseXY(ls, i); el('circle', { cx: p[0], cy: p[1], r: 5.4, fill: '#b98a52', opacity: .55 }, svg); }
    el('circle', { cx: c[0], cy: c[1], r: 5, fill: '#b98a52', opacity: .55 }, svg);
    for (let i = 0; i < 4; i++) hole(baseXY(ls, i), { stroke: col, 'stroke-width': 1.1 });
    for (let k = 0; k < 4; k++) hole(safeXY(ls, k), { stroke: col, 'stroke-width': 1.3 });
  }
  for (let j = 0; j < TRACK; j++) hole(holes[j]);
  for (let seat = 0; seat < 4; seat++) {
    const st = holes[19 * local(seat)];
    el('rect', { x: st[0] - 3.9, y: st[1] - 3.9, width: 7.8, height: 7.8, rx: 2, fill: '#7b5a35', stroke: COLORS[seat], 'stroke-width': 1.4 }, svg);
  }
  pileLayer = el('g', {}, svg);
  destLayer = el('g', {}, svg);
  trajLayer = el('g', {}, svg);
  marbleEls = [];
  for (let m = 0; m < 16; m++) {
    const g = el('g', { class: 'marble' }, svg);
    el('circle', { r: 3.7, cy: .6, fill: '#000', opacity: .3 }, g);
    el('circle', { r: 3.6, fill: `url(#mg${m >> 2})`, stroke: '#1a1208', 'stroke-width': .55 }, g);
    el('circle', { r: 5.4, class: 'ring' }, g);
    marbleEls.push(g);
  }
  killLayer = el('g', {}, svg);
}

// ---------- marble animation: marbles travel hole by hole along the track ----------
const HOP_MS = 210, GLIDE_MS = 1100;
let prevPos = null, shown = [], anims = {}, raf = 0;
function place(m, x, y, k) {
  shown[m] = [x, y];
  marbleEls[m].style.transform = `translate(${x}px,${y}px) scale(${k || 1})`;
}
/** Holes a marble passes going from position a to b, or null when it should glide straight (base, swap). */
function pathFor(m, a, b) {
  const o = m >> 2, entry = (19 * o - 2 + TRACK) % TRACK, pts = [], xy = p => posXY(o, m & 3, p);
  if (a < 0 || b < 0) return null;
  if (a >= SAFE) {
    if (b <= a) return null;
    for (let p = a + 1; p <= b; p++) pts.push(xy(p));
    return pts;
  }
  if (b >= SAFE) {
    const d = (entry - a + TRACK) % TRACK;
    if (d > 13) return null;
    for (let i = 1; i <= d; i++) pts.push(xy((a + i) % TRACK));
    for (let p = SAFE; p <= b; p++) pts.push(xy(p));
    return pts;
  }
  const f = (b - a + TRACK) % TRACK;
  if (f <= 13) { for (let i = 1; i <= f; i++) pts.push(xy((a + i) % TRACK)); return pts; }
  if (f === TRACK - 4) { for (let i = 1; i <= 4; i++) pts.push(xy((a - i + TRACK) % TRACK)); return pts; }
  return null;
}
function moveMarbles(pos) {
  const fresh = !prevPos, now = performance.now(), moved = [];
  for (let m = 0; m < 16; m++) {
    const target = posXY(m >> 2, m & 3, pos[m]);
    if (fresh || !shown[m]) { place(m, target[0], target[1]); continue; }
    if (prevPos[m] === pos[m]) { if (!anims[m]) place(m, target[0], target[1]); continue; }
    moved.push(m);
  }
  let longest = 0;
  const plan = moved.map(m => {
    const a = prevPos[m], b = pos[m];
    const swapped = moved.some(n => n !== m && prevPos[n] === b && pos[n] === a && a >= 0 && a < SAFE && b >= 0 && b < SAFE);
    const hops = swapped ? null : pathFor(m, a, b);
    const pts = [shown[m]].concat(hops || [posXY(m >> 2, m & 3, b)]);
    const dur = hops ? Math.max(500, hops.length * HOP_MS) : GLIDE_MS;
    if (b >= 0) longest = Math.max(longest, dur);
    return { m, pts, dur, captured: b < 0 };
  });
  plan.forEach(p => {
    const cum = [0];
    for (let i = 1; i < p.pts.length; i++) cum.push(cum[i - 1] + Math.hypot(p.pts[i][0] - p.pts[i - 1][0], p.pts[i][1] - p.pts[i - 1][1]));
    // a captured marble waits until the capturing marble has almost arrived
    anims[p.m] = { pts: p.pts, cum, dur: p.dur, t0: now + (p.captured ? longest * .85 : 0) };
    svg.appendChild(marbleEls[p.m]);
  });
  prevPos = pos.slice();
  if (!raf && plan.length) raf = requestAnimationFrame(frame);
}
function frame(now) {
  raf = 0;
  let busy = false;
  for (const m in anims) {
    const a = anims[m], t = (now - a.t0) / a.dur;
    if (t < 0) { busy = true; continue; }
    const last = a.pts[a.pts.length - 1];
    if (t >= 1) { place(+m, last[0], last[1]); delete anims[m]; continue; }
    busy = true;
    const e = t * t * t * (t * (6 * t - 15) + 10), want = e * a.cum[a.cum.length - 1];
    let i = 1;
    while (i < a.cum.length - 1 && a.cum[i] < want) i++;
    const f = (want - a.cum[i - 1]) / ((a.cum[i] - a.cum[i - 1]) || 1);
    place(+m, a.pts[i - 1][0] + (a.pts[i][0] - a.pts[i - 1][0]) * f, a.pts[i - 1][1] + (a.pts[i][1] - a.pts[i - 1][1]) * f, 1 + .22 * Math.sin(Math.PI * t));
  }
  if (busy) raf = requestAnimationFrame(frame);
  else { syncTurn(); checkOver(); }
}

// ---------- trajectory preview: where the pressed (or selected) card can take marbles, and what it would capture ----------
let peekCard = null, peekAt = 0;
const hints = () => (state && (state.moves || state.peek)) || [];
function drawTraj() {
  if (!trajLayer) return;
  trajLayer.innerHTML = ''; killLayer.innerHTML = '';
  if (!state) return;
  const list = peekCard ? hints().filter(m => m.card === peekCard) : selCard && myTurn() && !sent ? cands() : [];
  const seen = new Set(), dead = new Set();
  list.forEach(mv => {
    mv.kills.forEach(k => dead.add(k));
    (mv.kind === 'SWAP' ? mv.dests.slice(0, 1) : mv.dests).forEach(([m, to]) => {
      const key = m + ':' + to;
      if (seen.has(key)) return;
      seen.add(key);
      const from = state.pos[m], end = posXY(m >> 2, m & 3, to);
      const pts = [posXY(m >> 2, m & 3, from)].concat((mv.kind !== 'SWAP' && pathFor(m, from, to)) || [end]);
      const d = pts.map(p => p[0].toFixed(1) + ',' + p[1].toFixed(1)).join(' ');
      el('polyline', { points: d, class: 'traj under' }, trajLayer);
      el('polyline', { points: d, class: 'traj', stroke: COLORS[m >> 2] }, trajLayer);
      el('circle', { cx: end[0], cy: end[1], r: 1.6, class: 'trajEnd', fill: COLORS[m >> 2] }, trajLayer);
    });
  });
  dead.forEach(k => {
    const [x, y] = posXY(k >> 2, k & 3, state.pos[k]);
    el('circle', { cx: x, cy: y, r: 5.3, class: 'killRing' }, killLayer);
    el('path', { d: `M${x - 2.6},${y - 2.6}L${x + 2.6},${y + 2.6}M${x + 2.6},${y - 2.6}L${x - 2.6},${y + 2.6}`, class: 'killX' }, killLayer);
  });
  svg.appendChild(killLayer);   // moving marbles are re-appended on top, so keep the capture marks above them
}
const unpeek = () => { if (peekCard) { peekCard = null; drawTraj(); } };
window.addEventListener('pointerup', unpeek);
window.addEventListener('pointercancel', unpeek);

// ---------- card effects: a played card flies from its player to the pile; a 10's burn flies on to its victim ----------
const FLY_MS = 520, BURN_MS = 800;
let pileTop = null, pileRed = false, fxBusy = 0, fxV = -1;
function fxEl(cls, html) {
  const d = document.createElement('div');
  d.className = 'fx ' + cls; d.innerHTML = html;
  $('#boardWrap').appendChild(d);
  return d;
}
function glide(d, frames, ms, done, delay) {
  fxBusy++;
  const end = () => { d.remove(); if (done) done(); fxBusy--; if (state) { drawPile(); syncTurn(); checkOver(); } };
  if (!d.animate) { setTimeout(end, ms + (delay || 0)); return; }
  d.animate(frames, { duration: ms, delay: delay || 0, easing: 'cubic-bezier(.35,.6,.3,1)', fill: 'both' }).onfinish = end;
}
// a new deal: face-down cards fly one by one from the middle of the table to each player, in turn order
const DEAL_MS = 380, DEAL_GAP = 70;
let dealsSeen = null, dealing = false;   // dealsSeen: null = just loaded the page, so there is nothing to animate
function dealFx(s, wait) {
  const p = pileXY(), k = p[2] * 23.4 / 54, rounds = Math.max(...s.counts);
  let i = 0;
  dealing = true;
  for (let r = 0; r < rounds; r++) for (let j = 0; j < 4; j++) {
    const seat = (s.current - j + 4) % 4, b = avXY(seat), last = r === rounds - 1 && j === 3;
    const at = `translate(${b[0]}px,${b[1]}px) scale(${k * .6}) rotate(200deg)`;
    glide(fxEl('back', ''), [
      { transform: `translate(${p[0]}px,${p[1]}px) scale(${k}) rotate(0deg)`, opacity: 1 },
      { transform: at, opacity: 1, offset: .85 },
      { transform: at, opacity: 0 }
    ], DEAL_MS, last ? () => { dealing = false; render(); } : null, wait + i++ * DEAL_GAP);
  }
}
function pileXY() {
  const r = svg.getBoundingClientRect(), w = $('#boardWrap').getBoundingClientRect();
  return [r.left + r.width / 2 - w.left, r.top + r.height / 2 - w.top, Math.min(r.width, r.height) / 208];
}
const bigOf = id => rankOf(id) === 11 ? SWAP_SVG : SUITS[suitOf(id)];
const cardFace = id => `<span class="r">${rankLabel(id)}</span><span class="s">${SUITS[suitOf(id)]}</span><span class="big">${bigOf(id)}</span>`;
function flyCard(seat, card, burnTo, disc) {
  const a = avXY(seat), b = pileXY(), k = b[2] * 23.4 / 54;   // land at the size of the pile's top card
  // a discard is thrown away: marked red, it tumbles a full turn on its way to the pile
  glide(fxEl('card' + (isRed(card) ? ' red' : '') + (disc ? ' disc' : ''), cardFace(card)), [
    { transform: `translate(${a[0]}px,${a[1]}px) scale(${k * .45}) rotate(-25deg)`, opacity: .2 },
    { opacity: 1, offset: .2 },
    { transform: `translate(${b[0]}px,${b[1]}px) scale(${k}) rotate(${disc ? 368 : 8}deg)`, opacity: 1 }
  ], disc ? FLY_MS + 180 : FLY_MS, () => { pileTop = card; pileRed = disc; if (burnTo >= 0) flyBurn(seat, burnTo); });
}
function flyBurn(from, to) {
  const a = avXY(from), b = avXY(to);
  glide(fxEl('flame', '🔥'), [
    { transform: `translate(${a[0]}px,${a[1]}px) scale(.7)`, opacity: 1 },
    { transform: `translate(${b[0]}px,${b[1]}px) scale(1.25)`, opacity: 1, offset: .75 },
    { transform: `translate(${b[0]}px,${b[1]}px) scale(2.4)`, opacity: 0 }
  ], BURN_MS);
}
function drawPile() {
  const s = state;
  pileLayer.innerHTML = '';
  if (pileTop) {
    [[-4, 2, -24], [5, -2, 31], [-2, -4, 12], [3, 4, -9]].forEach(p => svgCard(false, p[0], p[1], p[2], 1.15));
    const c = svgCard(true, 0, 0, 8, 1.3), col = isRed(pileTop) ? '#c9252d' : '#1b1b1f';
    text(c, rankLabel(pileTop), -5, -5.5, 6, col, 700);
    text(c, SUITS[suitOf(pileTop)], -5, -.5, 5, col);
    if (rankOf(pileTop) === 11) el('path', { d: SWAP_D, transform: 'translate(-4.5,-3.5) scale(.5)', fill: 'none', stroke: col, 'stroke-width': 2.4, 'stroke-linecap': 'round', 'stroke-linejoin': 'round' }, c);
    else text(c, rankLabel(pileTop), 1.5, 8.5, 13, col, 700);
    if (pileRed) { c.firstChild.setAttribute('stroke', '#e0201f'); c.firstChild.setAttribute('stroke-width', 1.5); c.firstChild.setAttribute('fill', '#ffdedb'); }
  }
  if (s.deck > 0) text(pileLayer, `${s.deck} in deck`, 0, 30, 4.6, '#6b4f2c');
}

// ---------- turn marker: the turn passes only after the previous move has finished animating ----------
const PASS_MS = 700;
let turnSeat = -1, passing = false;   // turnSeat = the player shown as "to move"; it lags behind state.current while things animate
function avXY(seat) {
  const a = $('.seat.c' + local(seat) + ' .av').getBoundingClientRect(), w = $('#boardWrap').getBoundingClientRect();
  return [a.left + a.width / 2 - w.left, a.top + a.height / 2 - w.top];
}
function syncTurn() {
  if (!state || passing || fxBusy) return;
  const want = state.phase === 'PLAY' ? state.current : -1;
  if (want === turnSeat) return;
  for (const m in anims) return;            // marbles still moving: frame() calls back when they stop
  if (turnSeat < 0 || want < 0) { turnSeat = want; render(); return; }
  const tok = $('#turnTok'), a = avXY(turnSeat), b = avXY(want);
  passing = true;
  tok.hidden = false;
  render();
  const done = () => { tok.hidden = true; passing = false; turnSeat = want; render(); };
  if (!tok.animate) { setTimeout(done, PASS_MS); tok.style.transform = `translate(${b[0]}px,${b[1]}px)`; return; }
  tok.animate([
    { transform: `translate(${a[0]}px,${a[1]}px) scale(1)`, opacity: 1 },
    { transform: `translate(${(a[0] + b[0]) / 2}px,${(a[1] + b[1]) / 2}px) scale(.55)`, opacity: 1, offset: .5 },
    { transform: `translate(${b[0]}px,${b[1]}px) scale(1)`, opacity: 1 }
  ], { duration: PASS_MS, easing: 'ease-in-out', fill: 'forwards' }).onfinish = done;
}

function svgCard(face, x, y, deg, k) {
  const g = el('g', { transform: `translate(${x},${y}) rotate(${deg}) scale(${k || 1})` }, pileLayer);
  el('rect', { x: -9, y: -13, width: 18, height: 26, rx: 2.4, fill: face ? '#fbfaf5' : '#e4e2da', stroke: '#9a978c', 'stroke-width': .4 }, g);
  return g;
}
function text(parent, s, x, y, size, fill, weight) {
  const t = el('text', { x, y, 'font-size': size, fill, 'text-anchor': 'middle', 'font-weight': weight || 600, 'font-family': 'system-ui, sans-serif' }, parent);
  t.textContent = s;
  return t;
}
const rankOf = id => parseInt(id, 10), suitOf = id => id.slice(-1);
const rankLabel = id => RANKS[rankOf(id)] || String(rankOf(id));
const isRed = id => 'HD'.includes(suitOf(id));

// ---------- connection ----------
function connect() {
  ws = new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws');
  ws.onopen = () => { $('#conn').textContent = 'online'; $('#conn').className = 'conn'; send({ t: 'hello', token }); };
  ws.onclose = () => { $('#conn').textContent = 'reconnecting…'; $('#conn').className = 'conn off'; setTimeout(connect, 1200); };
  ws.onmessage = e => {
    const m = JSON.parse(e.data);
    // the server was restarted (possibly with a newer client): reload instead of running stale code
    if (m.boot) { if (boot && boot !== m.boot) { location.reload(); return; } boot = m.boot; }
    if (m.t === 'lobby') { lobby = m; state = null; fxV = -1; dealsSeen = 0; renderLobby(); }
    else if (m.t === 'state') {
      const fresh = !state || state.v !== m.v;
      state = m; lobby = null;
      if (fresh) { selCard = null; path = []; sent = false; }
      render();
    }
  };
}
function send(o) { if (ws && ws.readyState === 1) ws.send(JSON.stringify(o)); }
setInterval(() => send({ t: 'ping' }), 20000);

// ---------- lobby ----------
function renderLobby() {
  $('#lobby').hidden = false; $('#table').hidden = true;
  stopEnd();
  const l = lobby, seated = l.seat >= 0;
  $('#lobbyInfo').textContent = seated
    ? `You are ${CNAMES[l.seat]}. Waiting for ${l.needed - l.joined} more player(s) to join…`
    : `${l.joined} of ${l.needed} player(s) joined. The game starts when everyone is seated.`
      + (l.needed === 2 ? (l.together ? ' Both players are on the same team.' : ' The two players are on opposing teams, each with a bot partner.') : '');
  $('#name').hidden = seated;
  if (!$('#name').value && localStorage.jk_name) $('#name').value = localStorage.jk_name;
  const pick = $('#avatars');
  pick.hidden = seated;
  pick.innerHTML = '';
  AVATARS.forEach((a, i) => {
    const b = document.createElement('button');
    b.type = 'button'; b.textContent = a[0]; b.title = a[1]; b.setAttribute('aria-label', a[1]);
    if (i === avatar) b.className = 'on';
    b.onclick = () => { avatar = i; localStorage.jk_avatar = i; renderLobby(); };
    pick.appendChild(b);
  });
  const box = $('#seats');
  box.innerHTML = '';
  [0, 1, 3, 2].forEach(s => {
    const b = document.createElement('button');
    b.style.background = COLORS[s];
    b.innerHTML = `${CNAMES[s]}<small>${l.taken[s] ? faceOf(l, s) + ' ' + esc(l.names[s]) : 'free'} · team ${s % 2 ? 'Blue/Green' : 'Red/Yellow'}</small>`;
    b.disabled = !l.open[s] || seated;
    b.onclick = () => { const n = $('#name').value.trim(); localStorage.jk_name = n; send({ t: 'join', seat: s, name: n, avatar }); };
    box.appendChild(b);
  });
}

// ---------- game ----------
const myTurn = () => state && state.phase === 'PLAY' && state.seat === state.current && state.seat >= 0 && turnSeat === state.current && !passing;
const cands = () => (state.moves || []).filter(m => m.card === selCard && path.every((p, i) => m.picks[i] === p));

function advance() {
  for (;;) {
    const c = cands();
    if (!c.length) { selCard = null; path = []; break; }
    if (c.every(m => m.picks.length === path.length)) {
      send({ t: 'play', i: c[0].i, v: state.v });
      sent = true; selCard = null; path = [];
      break;
    }
    const toks = [...new Set(c.map(m => m.picks[path.length]))];
    // nothing to choose: a lone marble is picked automatically, and so is a lone option once a marble is involved
    // (bringing a marble out, or a 10 whose only use is to make the next player discard, needs no confirmation either)
    if (toks.length === 1 && (toks[0][0] === 'm' || path.length > 0 || c[0].kind === 'EXIT' || c[0].kind === 'MOVE' || c[0].kind === 'BURN' || c[0].kind === 'DISCARD')) { path.push(toks[0]); continue; }
    break;
  }
  render();
}

function render() {
  const s = state;
  $('#lobby').hidden = true; $('#table').hidden = false;
  if (builtFor !== mySeat()) buildBoard();
  const wantTurn = s.phase === 'PLAY' ? s.current : -1;
  if (turnSeat < 0 || wantTurn < 0) turnSeat = wantTurn;   // nothing to animate from: show the turn at once

  // seats
  for (let seat = 0; seat < 4; seat++) {
    const t = $('.seat.c' + local(seat)), keep = t.querySelector('.bubble');
    t.className = 'seat c' + local(seat) + (turnSeat === seat && !passing ? ' turn' : '') + (s.online[seat] ? '' : ' offline');
    t.innerHTML = `<div class="av" style="background:${COLORS[seat]}"><span>${faceOf(s, seat)}</span>` +
      `<i class="cnt">${s.counts[seat]}</i><i class="team${seat % 2 ? ' b' : ''}">${seat % 2 ? 'B' : 'A'}</i></div>` +
      `<div class="nm">${esc(s.names[seat])}${s.dealer === seat ? ' ●' : ''}</div>` +
      // hit by a 10: everyone sees who has to throw a card away (once the turn marker has reached them)
      (s.burn && s.phase === 'PLAY' && s.current === seat && turnSeat === seat && !passing ? '<div class="burnTag">DISCARD</div>' : '');
    if (keep) t.appendChild(keep);
  }

  // centre: discard pile with the last played card on top
  let flew = false;
  if (fxV !== s.v) {
    const known = fxV >= 0;          // nothing to animate from on the first state after loading or the lobby
    fxV = s.v;
    const disc = s.lastKind === 'DISCARD';
    if (known && s.last >= 0 && s.top && s.top !== pileTop) { flyCard(s.last, s.top, s.burn ? s.current : -1, disc); flew = true; }
    else { pileTop = s.top; pileRed = disc && !!s.top; }
  }
  if (s.deals !== dealsSeen) {
    const show = dealsSeen !== null && s.phase === 'PLAY';
    dealsSeen = s.deals;
    if (show) dealFx(s, flew ? FLY_MS : 0);   // the round's last card lands first
  }
  drawPile();

  // what can be selected right now
  let optToks = [], marbleToks = new Set(), picked = new Set(), dests = [];
  const mine = myTurn() && !sent;
  if (mine && selCard) {
    const c = cands();
    const toks = [...new Set(c.map(m => m.picks[path.length]))];
    optToks = toks.filter(t => t[0] === 'o');
    toks.filter(t => t[0] === 'm').forEach(t => marbleToks.add(+t.slice(2)));
    path.filter(t => t[0] === 'm').forEach(t => picked.add(+t.slice(2)));
    if (path.length) c.forEach(m => m.dests.forEach(d => { if (picked.has(d[0])) dests.push(d); }));
  }

  // marbles
  moveMarbles(s.pos);
  for (let m = 0; m < 16; m++)
    marbleEls[m].setAttribute('class', 'marble' + (marbleToks.has(m) ? ' sel' : '') + (picked.has(m) ? ' picked' : '') +
      (s.phase === 'OVER' && endV === s.v && (m >> 2) % 2 === s.winner ? ' cheer' : ''));
  destLayer.innerHTML = '';
  const seen = new Set();
  dests.forEach(([m, p]) => {
    const key = (p >= SAFE ? (m >> 2) + ':' : '') + p;
    if (seen.has(key)) return;
    seen.add(key);
    const [x, y] = posXY(m >> 2, m & 3, p);
    el('circle', { cx: x, cy: y, r: 4.4, class: 'dest' }, destLayer);
  });
  if (peekCard && !s.hand.includes(peekCard)) peekCard = null;
  drawTraj();

  // status + feed
  $('#feed').innerHTML = s.feed.slice(-3).map(feedRow).join('');
  if (!$('#hist').hidden) renderHist();
  const maxN = s.feed.length ? s.feed[s.feed.length - 1].n : 0;
  if (lastN >= 0) s.feed.forEach(f => { if (f.n > lastN && f.seat >= 0) bubble(f.seat, f.text); });
  lastN = maxN;
  const st = $('#status');
  let msg = '';
  const allDiscard = mine && s.moves.every(m => m.kind === 'DISCARD');
  if (s.seat < 0) msg = 'Table is full – you are watching';
  else if (s.phase === 'PLAY') {
    if (!myTurn()) msg = turnSeat < 0 || passing || turnSeat === s.seat ? '…' : `Waiting for ${s.names[turnSeat]}${s.online[turnSeat] ? '' : ' (offline)'}…`;
    else if (sent) msg = '…';
    else if (s.burn) msg = 'You were burned – discard a card';
    else if (allDiscard) msg = 'No playable card – discard one';
    else if (!selCard) msg = 'Your turn – pick a card' + (s.colour !== s.seat ? " (you play your partner's marbles)" : '');
    else if (marbleToks.size) msg = optToks.length ? 'Tap a marble or choose an option' : 'Tap a highlighted marble';
    else msg = 'Choose an option';
  }
  st.textContent = msg;
  st.className = mine && (allDiscard || s.burn) ? 'discard' : myTurn() ? 'me' : '';

  // option buttons
  const opts = $('#opts');
  opts.innerHTML = '';
  const btn = (label, fn, cls) => { const b = document.createElement('button'); b.textContent = label; if (cls) b.className = cls; b.onclick = fn; opts.appendChild(b); };
  if (mine && selCard) {
    optToks.forEach(t => btn(t.slice(2), () => { path.push(t); advance(); }));
    btn(path.length ? 'Back' : 'Cancel', () => { if (path.length) path = []; else selCard = null; render(); }, 'cancel');
  }

  // hand
  const hand = $('#hand');
  hand.innerHTML = '';
  hand.style.visibility = dealing ? 'hidden' : '';   // your cards turn up when the deal has gone round
  hand.className = (mine && (allDiscard || s.burn) ? 'discard' : '') + (mine && s.burn ? ' burned' : '');
  const order = [...s.hand].sort((a, b) => rankOf(a) - rankOf(b) || suitOf(a).localeCompare(suitOf(b)));
  const playable = new Set((s.moves || []).map(m => m.card));
  const killers = new Set(hints().filter(m => m.kills.length).map(m => m.card));
  const homers = new Set(hints().filter(m => m.dests.some(([mm, to]) => to >= SAFE && s.pos[mm] < SAFE)).map(m => m.card));
  const w = Math.min(54, Math.floor((Math.min(window.innerWidth, 760) - 16 - 6 * (order.length - 1)) / Math.max(order.length, 1)));
  order.forEach(id => {
    const d = document.createElement('div');
    const can = mine && playable.has(id);
    d.className = 'card' + (isRed(id) ? ' red' : '') + (id === selCard ? ' on' : can ? ' ok' : mine ? ' dim' : '');
    d.style.width = w + 'px';
    d.innerHTML = `<span class="r">${rankLabel(id)}</span><span class="s">${SUITS[suitOf(id)]}</span><span class="big">${bigOf(id)}</span><span class="h">${HINTS[rankOf(id)] || ''}</span>` +
      (killers.has(id) ? '<span class="kill">kill</span>' : '') + (homers.has(id) ? '<span class="safe">safe</span>' : '');
    // press and hold shows where the card can go; a long hold only looks, a short tap also selects
    d.onpointerdown = () => { peekCard = id; peekAt = Date.now(); drawTraj(); };
    d.oncontextmenu = e => e.preventDefault();
    d.onclick = () => {
      if (!can || Date.now() - peekAt > 450) return;
      selCard = selCard === id ? null : id; path = [];
      if (selCard && mine) advance(); else render();
    };
    hand.appendChild(d);
  });
  if (mine && s.burn) {
    const warn = document.createElement('div');
    warn.className = 'burnWarn'; warn.textContent = 'DISCARD';
    hand.appendChild(warn);
  }

  checkOver();
  syncTurn();
}

// ---------- game over: confetti and cheering marbles for the winners, a grey-out and falling ash for the losers ----------
let endV = -1, endRaf = 0, endTimer = 0;
function stopEnd() {
  cancelAnimationFrame(endRaf); clearTimeout(endTimer);
  endV = -1;
  $('#endFx').hidden = true; $('#over').hidden = true;
  $('#table').classList.remove('lost');
}
function checkOver() {
  const s = state;
  if (!s || s.phase !== 'OVER') { if (endV >= 0) stopEnd(); return; }
  if (endV === s.v || fxBusy) return;
  for (const m in anims) return;             // let the winning move finish first; frame() calls back
  endV = s.v;
  const w0 = s.winner, won = s.seat < 0 || s.seat % 2 === w0;
  $('#overTitle').textContent = s.seat >= 0 ? (won ? 'You win! 🎉' : 'You lose') : 'Game over';
  $('#overText').textContent = `${s.names[w0]} & ${s.names[w0 + 2]} brought all eight marbles home.`;
  $('#againBtn').hidden = s.seat < 0;
  $('#over').className = 'modal ' + (won ? 'win' : 'lose');
  $('#table').classList.toggle('lost', !won);
  particles(won);
  clearTimeout(endTimer);
  endTimer = setTimeout(() => { $('#over').hidden = false; }, won ? 1500 : 1900);   // the animation first, then the box
  render();                                  // winners' marbles start to hop
}
function particles(won) {
  const c = $('#endFx'), ctx = c.getContext('2d'), dpr = window.devicePixelRatio || 1;
  const W = window.innerWidth, H = window.innerHeight, R = Math.random;
  c.width = W * dpr; c.height = H * dpr; c.hidden = false;
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  const cols = won ? COLORS.concat('#ffe27a', '#ffffff') : ['#8a949c', '#5d666d', '#aab3ba'];
  const ps = [], n = won ? 190 : 90, pow = Math.sqrt(H) * .62;
  for (let i = 0; i < n; i++) {
    const left = i % 2 === 0;
    ps.push(won
      // two cannons in the bottom corners firing up and inwards, in three volleys
      ? { x: left ? 0 : W, y: H, vx: (left ? 1 : -1) * (2 + R() * W / 70), vy: -pow * (.55 + R() * .6), w: 6 + R() * 6, h: 9 + R() * 7, a: R() * 6, va: (R() - .5) * .4, t: (i % 3) * 550 }
      : { x: R() * W, y: -R() * H, vx: 0, vy: 1.2 + R() * 2.2, w: 2 + R() * 3.5, h: 0, a: R() * 6, va: 0, t: 0 });
    ps[i].c = cols[i % cols.length];
  }
  const t0 = performance.now(), life = won ? 6000 : 5000;
  let last = t0;
  const step = now => {
    const dt = Math.min(40, now - last) / 16.7, age = now - t0;
    last = now;
    ctx.clearRect(0, 0, W, H);
    ctx.globalAlpha = Math.max(0, Math.min(1, (life - age) / 900));
    for (const p of ps) {
      if (age < p.t) continue;
      if (won) { p.vy += .3 * dt; p.vx *= Math.pow(.99, dt); if (p.vy > 3.2) p.vy = 3.2; }
      else p.vx = Math.sin(age / 700 + p.a) * .6;
      p.x += p.vx * dt; p.y += p.vy * dt; p.a += p.va * dt;
      ctx.fillStyle = p.c;
      if (won) {
        ctx.save(); ctx.translate(p.x, p.y); ctx.rotate(p.a); ctx.scale(1, Math.cos(p.a * 2.3));
        ctx.fillRect(-p.w / 2, -p.h / 2, p.w, p.h); ctx.restore();
      } else { ctx.beginPath(); ctx.arc(p.x, p.y, p.w, 0, 6.3); ctx.fill(); }
    }
    if (age < life) endRaf = requestAnimationFrame(step); else c.hidden = true;
  };
  cancelAnimationFrame(endRaf);
  endRaf = requestAnimationFrame(step);
}

const feedRow = f => f.seat >= 0
  ? `<div class="chat"><b style="color:${COLORS[f.seat]}">${esc(state.names[f.seat])}:</b> ${esc(f.text)}</div>`
  : `<div>${esc(f.text)}</div>`;
function renderHist() {
  const h = $('#histList'), atEnd = h.scrollTop + h.clientHeight >= h.scrollHeight - 30 || !h.innerHTML;
  h.innerHTML = state.feed.map(feedRow).join('');
  if (atEnd) h.scrollTop = h.scrollHeight;
}
let lastN = -1;
const bubbleTimers = {};
function bubble(seat, t) {
  const box = $('.seat.c' + local(seat));
  const old = box.querySelector('.bubble');
  if (old) old.remove();
  const b = document.createElement('div');
  b.className = 'bubble'; b.textContent = t;
  box.appendChild(b);
  clearTimeout(bubbleTimers[seat]);
  bubbleTimers[seat] = setTimeout(() => b.remove(), 5000);
}

function esc(t) { return String(t).replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c])); }

svg.addEventListener('click', e => {
  if (!state || !myTurn() || !selCard || sent) return;
  const pt = svg.createSVGPoint();
  pt.x = e.clientX; pt.y = e.clientY;
  const p = pt.matrixTransform(svg.getScreenCTM().inverse());
  const toks = new Set(cands().map(m => m.picks[path.length]).filter(t => t[0] === 'm'));
  let best = null, bd = 9;
  toks.forEach(t => {
    const m = +t.slice(2), [x, y] = posXY(m >> 2, m & 3, state.pos[m]), d = Math.hypot(x - p.x, y - p.y);
    if (d < bd) { bd = d; best = t; }
  });
  if (best) { path.push(best); advance(); }
});
$('#chat').onsubmit = e => {
  e.preventDefault();
  const t = $('#msg').value.trim();
  if (t) send({ t: 'chat', text: t });
  $('#msg').value = '';
};
$('#histBtn').onclick = () => { $('#hist').hidden = false; $('#histList').innerHTML = ''; renderHist(); };
$('#histClose').onclick = () => { $('#hist').hidden = true; };
$('#againBtn').onclick = () => send({ t: 'again' });
$('#helpBtn').onclick = () => { $('#help').hidden = false; };
$('#helpClose').onclick = () => { $('#help').hidden = true; };
window.addEventListener('resize', () => { if (state) render(); });
connect();
})();
