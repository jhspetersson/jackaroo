package jackaroo.engine

import kotlin.random.Random

enum class Suit(val sym: String) { S("♠"), H("♥"), D("♦"), C("♣") }

data class Card(val rank: Int, val suit: Suit) {
    val id: String get() = "$rank${suit.name}"
    val label: String get() = rankLabel(rank) + suit.sym
    override fun toString() = label

    companion object {
        fun rankLabel(r: Int) = when (r) { 1 -> "A"; 4 -> "-4"; 11 -> "J"; 13 -> "K"; else -> r.toString() }  // a 4 only moves backwards

        /** A card rank as people type it: "a", "ace", "1" and "11" are the ace, "q", "queen" and "12" the queen, etc. */
        fun parseRank(word: String): Int? = when (val w = word.lowercase()) {
            "a", "ace", "1", "11", "one", "eleven" -> 1
            "j", "jack" -> 11
            "q", "queen", "12", "twelve" -> 12
            "k", "king", "13" -> 13
            "-4", "back" -> 4
            "two" -> 2; "three" -> 3; "four" -> 4; "five" -> 5; "six" -> 6
            "seven" -> 7; "eight" -> 8; "nine" -> 9; "ten" -> 10
            else -> w.toIntOrNull()?.takeIf { it in 2..10 }
        }
        fun fullDeck(): ArrayList<Card> {
            val d = ArrayList<Card>(52)
            for (s in Suit.values()) for (r in 1..13) d.add(Card(r, s))
            return d
        }
    }
}

/**
 * Board model. The track is a loop of 76 holes (19 per player). Marble positions:
 * BASE (-1) = waiting in the base, 0..75 = track hole, SAFE+0..SAFE+3 = the owner's safe zone.
 * Marble id = seat * 4 + index. Seats 0/2 and 1/3 are partners. Marbles move towards seat+1; turns pass to seat-1.
 */
object Board {
    const val TRACK = 76
    const val SECTION = 19
    const val BASE = -1
    const val SAFE = 100
    const val SAFE_SIZE = 4
    val COLOURS = listOf("Red", "Blue", "Yellow", "Green")

    fun start(seat: Int) = seat * SECTION
    fun entry(seat: Int) = (seat * SECTION - 2 + TRACK) % TRACK
    fun partner(seat: Int) = (seat + 2) % 4
    /** Turns pass counter-clockwise, while seats (and marble movement) are numbered clockwise. */
    fun next(seat: Int) = (seat + 3) % 4
    fun team(seat: Int) = seat % 2
    fun marbleName(m: Int) = "${COLOURS[m / 4]}#${m % 4 + 1}"
    fun posName(p: Int) = when {
        p == BASE -> "base"
        p >= SAFE -> "safe${p - SAFE + 1}"
        else -> "t$p"
    }
}

enum class Kind { EXIT, MOVE, SWAP, BURN, DISCARD }
enum class Phase { PLAY, OVER }

class Step(val marble: Int, val from: Int, val to: Int, val kills: List<Int>)

/**
 * A complete legal action. [picks] is the sequence of UI selections that identifies it:
 * "m:<marbleId>" = tap that marble, "o:<label>" = choose that option.
 */
class Move(val card: Card, val kind: Kind, val picks: List<String>, val steps: List<Step>, val desc: String)

class GameState {
    val pos = IntArray(16) { Board.BASE }
    val hands = Array(4) { ArrayList<Card>() }
    var deck = ArrayList<Card>()
    val discard = ArrayList<Card>()
    var dealer = 0
    var current = 0
    var dealNo = 0
    var phase = Phase.PLAY
    /** The current player was hit by a 10 and must discard a card of their choice. */
    var burn = false
    var winner = -1
    /**
     * Public knowledge: on their latest turn of this deal the player discarded because no card was playable
     * (not because of a 10). Until the board changes for them, they will most likely just discard again.
     */
    val stuck = BooleanArray(4)

    fun finished(seat: Int) = (0..3).all { pos[seat * 4 + it] >= Board.SAFE }

    /** Whose marbles this seat moves: their own, or their partner's once all of theirs are home. */
    fun colourOf(seat: Int) = if (finished(seat)) Board.partner(seat) else seat
}

object Rules {
    fun trackOcc(pos: IntArray, p: Int): Int {
        for (m in 0..15) if (pos[m] == p) return m
        return -1
    }

    private fun safeOcc(pos: IntArray, owner: Int, p: Int): Int {
        for (i in 0..3) if (pos[owner * 4 + i] == p) return owner * 4 + i
        return -1
    }

    /** A marble on its own start hole can't be passed, captured, swapped or moved by others. */
    fun isProtected(pos: IntArray, m: Int) = pos[m] == Board.start(m / 4)

    /**
     * Walk marble [m] forward [n] holes. Returns null when the walk is illegal.
     * [home] = the marble is moved by its own team: at its entry hole it must turn into its safe zone and can
     * never continue past it. Without [home] (an opponent pushing it with a 5) it simply stays on the track.
     * A marble can't pass a marble of its own colour, can't pass two marbles in one move, can't pass a marble
     * on its own start hole, and can't enter its safe zone over an enemy marble sitting on the entry hole.
     */
    fun walk(pos: IntArray, m: Int, n: Int, home: Boolean): Step? {
        val owner = m / 4
        var cur = pos[m]
        if (cur == Board.BASE) return null
        if (!home && cur >= Board.SAFE) return null
        val kills = ArrayList<Int>()
        var passed = 0
        for (i in 1..n) {
            val next = when {
                cur >= Board.SAFE -> cur + 1
                home && cur == Board.entry(owner) -> Board.SAFE
                else -> (cur + 1) % Board.TRACK
            }
            if (next >= Board.SAFE) {
                if (next >= Board.SAFE + Board.SAFE_SIZE) return null
                if (safeOcc(pos, owner, next) != -1) return null // no jumping inside the safe zone
            } else {
                val o = trackOcc(pos, next)
                if (o != -1 && o != m) {
                    if (isProtected(pos, o) || o / 4 == owner) return null
                    if (i == n) kills.add(o)
                    else {
                        if (++passed >= 2) return null
                        if (home && next == Board.entry(owner) && Board.team(o / 4) != Board.team(owner)) return null
                    }
                }
            }
            cur = next
        }
        return Step(m, pos[m], cur, kills)
    }

    fun walkBack(pos: IntArray, m: Int, n: Int): Step? {
        var cur = pos[m]
        if (cur < 0 || cur >= Board.TRACK) return null
        val kills = ArrayList<Int>()
        var passed = 0
        for (i in 1..n) {
            val next = (cur - 1 + Board.TRACK) % Board.TRACK
            val o = trackOcc(pos, next)
            if (o != -1 && o != m) {
                if (isProtected(pos, o) || o / 4 == m / 4) return null
                if (i == n) kills.add(o) else if (++passed >= 2) return null
            }
            cur = next
        }
        return Step(m, pos[m], cur, kills)
    }

    fun apply(pos: IntArray, steps: List<Step>) {
        for (s in steps) {
            for (k in s.kills) pos[k] = Board.BASE
            pos[s.marble] = s.to
        }
    }

    private fun describe(steps: List<Step>): String = steps.joinToString("; ") { s ->
        "${Board.marbleName(s.marble)} ${Board.posName(s.from)}→${Board.posName(s.to)}" +
            if (s.kills.isEmpty()) "" else " captures " + s.kills.joinToString(", ") { Board.marbleName(it) }
    }

    fun movesFor(s: GameState, seat: Int, card: Card): List<Move> {
        val pos = s.pos
        val col = s.colourOf(seat)
        val mine = (0..3).map { col * 4 + it }
        val out = ArrayList<Move>()

        fun add(kind: Kind, picks: List<String>, steps: List<Step>, desc: String = describe(steps)) {
            out.add(Move(card, kind, picks, steps, desc))
        }

        fun forward(n: Int) {
            for (m in mine) walk(pos, m, n, true)?.let { add(Kind.MOVE, listOf("m:$m", "o:Move $n"), listOf(it)) }
        }

        fun exits() {
            val st = Board.start(col)
            val occ = trackOcc(pos, st)
            if (occ != -1 && occ / 4 == col) return
            val kills = if (occ != -1) listOf(occ) else emptyList()
            // base marbles are interchangeable, so the player never has to say which one comes out
            val m = mine.firstOrNull { pos[it] == Board.BASE } ?: return
            add(Kind.EXIT, listOf("o:Bring a marble out"), listOf(Step(m, Board.BASE, st, kills)))
        }

        fun burn() {
            val target = Board.next(seat)
            if (s.hands[target].isEmpty()) return
            val text = "Burn: ${Board.COLOURS[target]} must discard a card instead of playing"
            add(Kind.BURN, listOf("o:Make ${Board.COLOURS[target]} discard"), emptyList(), text)
        }

        when (card.rank) {
            1 -> { exits(); forward(1); forward(11) }
            13 -> exits() // a King only brings a marble out
            11 -> { // a Jack only swaps; your own marble may be on its start hole, the other one may not
                for (a in mine) {
                    if (pos[a] !in 0 until Board.TRACK) continue
                    for (b in 0..15) {
                        if (b / 4 == col || pos[b] !in 0 until Board.TRACK || isProtected(pos, b)) continue
                        add(
                            Kind.SWAP, listOf("m:$a", "o:Swap", "m:$b"),
                            listOf(Step(a, pos[a], pos[b], emptyList()), Step(b, pos[b], pos[a], emptyList())),
                            "swap ${Board.marbleName(a)} (${Board.posName(pos[a])}) ⇄ ${Board.marbleName(b)} (${Board.posName(pos[b])})"
                        )
                    }
                }
            }
            10 -> { // the player first chooses what the 10 is for: move 10 holes, or make the next player discard
                for (m in mine) walk(pos, m, 10, true)?.let { add(Kind.MOVE, listOf("o:Move 10", "m:$m"), listOf(it)) }
                burn()
            }
            4 -> for (m in mine) walkBack(pos, m, 4)?.let { add(Kind.MOVE, listOf("m:$m", "o:Back 4"), listOf(it)) }
            5 -> {
                forward(5)
                // A 5 may also move any other player's marble. An opponent's marble stays on the track;
                // the partner's marble follows the same rules as your own (it turns into its safe zone).
                val mate = Board.partner(col)
                for (m in 0..15) {
                    if (m / 4 == col || s.pos[m] == Board.BASE || isProtected(pos, m)) continue
                    val st = if (m / 4 == mate) walk(pos, m, 5, true) else walk(pos, m, 5, false)
                    st?.let { add(Kind.MOVE, listOf("m:$m", "o:Move 5"), listOf(it)) }
                }
            }
            7 -> {
                for (a in mine) for (k in 1..7) {
                    val sa = walk(pos, a, k, true) ?: continue
                    if (k == 7) { add(Kind.MOVE, listOf("m:$a", "o:Move 7"), listOf(sa)); continue }
                    val tmp = pos.clone()
                    apply(tmp, listOf(sa))
                    for (b in mine) {
                        if (b == a) continue
                        walk(tmp, b, 7 - k, true)?.let { add(Kind.MOVE, listOf("m:$a", "o:$k + ${7 - k}", "m:$b"), listOf(sa, it)) }
                    }
                    // The last marble comes home with part of the 7: the rest goes to one of the partner's marbles.
                    if (mine.all { tmp[it] >= Board.SAFE }) {
                        val mate = Board.partner(col)
                        for (b in mate * 4 until mate * 4 + 4)
                            walk(tmp, b, 7 - k, true)?.let { add(Kind.MOVE, listOf("m:$a", "o:$k + ${7 - k}", "m:$b"), listOf(sa, it)) }
                    }
                }
            }
            else -> forward(card.rank)
        }
        return out
    }

    /** All legal actions for [seat]. Playing is mandatory; with no playable card one card is discarded. */
    fun legal(s: GameState, seat: Int): List<Move> {
        val hand = s.hands[seat]
        if (!s.burn) {
            val all = hand.flatMap { movesFor(s, seat, it) }
            if (all.isNotEmpty()) return all
        }
        val why = if (s.burn) "burned" else "no legal move"
        return hand.map { Move(it, Kind.DISCARD, listOf("o:Discard"), emptyList(), "discards ($why)") }
    }
}

class Game(private val rng: Random, val names: Array<String>, private val log: (String, String) -> Unit) {
    val s = GameState()
    var lastEvent = ""
    var lastSeat = -1
    /** Who put the top card of the discard pile there. Unlike [lastSeat] it survives a new deal. */
    var playedBy = -1
        private set
    /** How that card was used (played, or thrown away as a DISCARD). */
    var playedKind: Kind? = null
        private set
    /** Number of deals so far; changes whenever everyone gets a new hand. */
    var deals = 0
        private set
    private var cache: List<Move>? = null

    fun who(seat: Int) = "${names[seat]} [${Board.COLOURS[seat]}]"

    fun handsText() = (0..3).joinToString("  |  ") { "${who(it)}: ${s.hands[it].joinToString(" ").ifEmpty { "-" }}" }

    fun start() {
        s.dealer = rng.nextInt(4)
        log("GAME", "New game. Teams: ${who(0)} + ${who(2)}  vs  ${who(1)} + ${who(3)}")
        deal()
    }

    private fun deal() {
        if (s.deck.size < 16) {
            s.deck = Card.fullDeck()
            s.deck.shuffle(rng)
            s.discard.clear()
            s.dealNo = 0
            log("DEAL", "Fresh 52-card deck shuffled")
        }
        val n = if (s.dealNo == 2) 5 else 4
        s.dealer = Board.next(s.dealer)
        for (seat in 0..3) repeat(n) { s.hands[seat].add(s.deck.removeAt(s.deck.size - 1)) }
        s.dealNo++
        deals++
        s.phase = Phase.PLAY
        s.current = Board.next(s.dealer)
        s.burn = false
        s.stuck.fill(false)
        cache = null
        lastSeat = -1
        lastEvent = "New deal: $n cards each. ${names[s.current]} starts"
        log("DEAL", "Deal ${s.dealNo}/3 ($n cards each), dealer ${who(s.dealer)}, ${s.deck.size} cards left in deck")
        log("HANDS", handsText())
    }

    fun moves(): List<Move> {
        if (s.phase != Phase.PLAY) return emptyList()
        return cache ?: Rules.legal(s, s.current).also { cache = it }
    }

    fun play(move: Move) {
        val seat = s.current
        check(s.phase == Phase.PLAY && s.hands[seat].remove(move.card))
        cache = null
        s.discard.add(move.card)
        val col = s.colourOf(seat)
        Rules.apply(s.pos, move.steps)
        if (move.kind != Kind.DISCARD) s.stuck[seat] = false else if (!s.burn) s.stuck[seat] = true
        s.burn = false
        val killed = move.steps.flatMap { it.kills }
        var text = "${names[seat]} played ${move.card}: " + when (move.kind) {
            Kind.EXIT -> "brings a marble out"
            Kind.SWAP -> "swaps places with a ${Board.COLOURS[move.steps[1].marble / 4]} marble"
            else -> {
                val other = move.steps.firstOrNull { it.marble / 4 != col && it.from != Board.BASE }
                val n = move.steps.sumOf { st -> if (st.to >= Board.SAFE || st.from >= Board.SAFE) 0 else (st.to - st.from + Board.TRACK) % Board.TRACK }
                if (other != null && move.card.rank == 7)
                    "brings the last marble home, the rest of the 7 moves a ${Board.COLOURS[other.marble / 4]} marble"
                else (if (other != null) "moves a ${Board.COLOURS[other.marble / 4]} marble 5" else if (move.card.rank == 4) "moves back 4" else "moves" + if (n in 1..13) " $n" else "") +
                    if (move.steps.any { it.to >= Board.SAFE }) " into the safe zone" else ""
            }
        } + if (killed.isEmpty()) "" else ", capturing " + killed.joinToString(" and ") { Board.COLOURS[it / 4] }
        if (move.kind == Kind.BURN) {
            s.burn = true
            text = "${names[seat]} played ${move.card}: ${names[Board.next(seat)]} must discard a card"
        } else if (move.kind == Kind.DISCARD) {
            text = "${names[seat]} discarded ${move.card}"
        }
        lastEvent = text
        lastSeat = seat
        playedBy = seat
        playedKind = move.kind
        log("MOVE", "${who(seat)} plays ${move.card} [${move.kind}] ${move.desc}")
        log("HANDS", handsText())

        for (team in 0..1) if (s.finished(team) && s.finished(team + 2)) {
            s.winner = team
            s.phase = Phase.OVER
            lastEvent = "$text — ${names[team]} & ${names[team + 2]} win!"
            log("GAME", "Game over: team ${who(team)} + ${who(team + 2)} wins")
            return
        }
        if (s.hands.all { it.isEmpty() }) { deal(); return }
        var next = Board.next(seat)
        while (s.hands[next].isEmpty()) { next = Board.next(next); s.burn = false }
        s.current = next
    }
}
