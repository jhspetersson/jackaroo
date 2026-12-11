package jackaroo.server

import jackaroo.engine.Board
import jackaroo.engine.Bot
import jackaroo.engine.Card
import jackaroo.engine.Game
import jackaroo.engine.Intel
import jackaroo.engine.Move
import jackaroo.engine.Phase
import jackaroo.engine.Rules
import java.net.NetworkInterface
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** One table: seats, lobby, turn handling, bots. All state is touched only on the single game thread. */
class GameSession(private val humansNeeded: Int, private val together: Boolean, private val dev: DevLog, private val botDelayMs: Long = 2400) {
    private val exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "jackaroo-game").apply { isDaemon = true } }
    private val rng = Random(System.nanoTime())
    private val names = Array(4) { "Bot ${Board.COLOURS[it]}" }
    private val human = BooleanArray(4)
    /** Picture of each player (an index into the client's list): humans choose in the lobby, bots get one when the game starts. */
    private val avatars = IntArray(4) { -1 }
    private val tokens = arrayOfNulls<String>(4)
    private val seatConn = arrayOfNulls<WsConn>(4)
    private val clients = LinkedHashMap<WsConn, String?>()
    private var game: Game? = null
    /** Changes on every server start, so browsers left open on an older build reload themselves. */
    private val boot = System.currentTimeMillis().toString()
    private var version = 0
    /** Event + chat log shown to every client. seat = -1 for game events, otherwise the chatting player. */
    private val feed = ArrayList<Map<String, Any?>>()
    private var feedSeq = 0
    private var lastSaid = ""
    /** What the chat has revealed about hands; every bot may use it, exactly as the humans reading the chat can. */
    private val intel = Intel()
    private var intelDeal = -1
    /** Pending order from a human to their partner bot: -1 none, 0 = "move", otherwise the card rank to play. */
    private val orders = IntArray(4) { -1 }

    /** Forget what no longer holds: played cards, and everything once new hands are dealt. */
    private fun syncIntel(g: Game) {
        if (g.deals != intelDeal) { intel.clear(); orders.fill(-1); intelDeal = g.deals }
        for (seat in 0..3) intel.cards[seat].retainAll(g.s.hands[seat].toSet())
    }

    private val haveAsk = Regex("^(?:do you |you )?(?:have|got)\\s+(?:an?\\s+)?(\\S+?)\\s*\\?$")
    private val haveTell = Regex("^(?:i\\s+)?(?:have|got)\\s+(?:an?\\s+)?(\\S+)$")

    /** Chat commands a human gives to their partner bot. The bot answers in the public chat. */
    private fun command(g: Game, from: Int, text: String) {
        if (g.s.phase != Phase.PLAY) return
        syncIntel(g)
        val bot = Board.partner(from)
        val t = text.lowercase().trim().trimEnd('.', '!').trim()
        // "have 3": the player tells the table about their own hand. It only counts when it is true, so bots can't be bluffed.
        val told = haveTell.find(t)?.let { Card.parseRank(it.groupValues[1]) }
        if (told != null) {
            val card = g.s.hands[from].firstOrNull { it.rank == told }
            if (card != null && intel.cards[from].none { it.rank == told }) intel.cards[from].add(card)
        }
        if (human[bot]) return
        val hand = g.s.hands[bot]
        val asked = haveAsk.find(t)?.let { Card.parseRank(it.groupValues[1]) }
        val reply = when {
            told != null -> "OK"
            asked != null -> {
                val card = hand.firstOrNull { it.rank == asked }
                if (card != null && intel.cards[bot].none { it.rank == asked }) intel.cards[bot].add(card)
                if (card != null) "Yes" else "No"
            }
            else -> null
        } ?: when (t) {
            "?", "cards", "cards?" -> {
                intel.cards[bot].clear(); intel.cards[bot].addAll(hand); intel.full[bot] = true
                if (hand.isEmpty()) "No cards left" else hand.sortedBy { it.rank }.joinToString("  ")
            }
            "move" -> { orders[bot] = 0; "OK" }
            else -> {
                val rank = Card.parseRank(t.replace(Regex("^(use|go|play)\\s+"), "")) ?: return
                if (hand.none { it.rank == rank }) "I have no ${Card.rankLabel(rank)}"
                else {
                    orders[bot] = rank
                    // everyone reading the chat now knows the bot holds such a card
                    if (intel.cards[bot].none { it.rank == rank }) intel.cards[bot].add(hand.first { it.rank == rank })
                    "OK"
                }
            }
        }
        say(reply, bot)
        dev.log("CHAT", "${names[bot]}: $reply")
    }

    /** The moves that carry out [order], or the bot's excuse when none does. */
    private fun obey(g: Game, seat: Int, order: Int, moves: List<Move>): Pair<List<Move>, String> {
        if (order > 0) return moves.filter { it.card.rank == order && it.kind != jackaroo.engine.Kind.DISCARD } to "I can't play ${Card.rankLabel(order)} now"
        // "move": the marble standing on its start hole (nobody can pass it), or else the only marble on the track
        val col = g.s.colourOf(seat)
        val onTrack = (col * 4 until col * 4 + 4).filter { g.s.pos[it] in 0 until Board.TRACK }
        val target = onTrack.firstOrNull { g.s.pos[it] == Board.start(col) } ?: onTrack.singleOrNull()
            ?: return emptyList<Move>() to "I have no blocking marble to move"
        return moves.filter { mv -> mv.steps.any { it.marble == target } } to "I can't move that marble now"
    }

    /**
     * Whether a human may still sit here. In a two-human game the first player picks freely; the second gets
     * the partner seat ([together]) or one of the two opposing seats. With one, three or four humans any free seat will do.
     */
    private fun open(s: Int): Boolean {
        if (human[s]) return false
        val first = human.indexOf(true)
        return first < 0 || humansNeeded != 2 || (Board.team(s) == Board.team(first)) == together
    }

    private fun say(text: String, seat: Int = -1) {
        if (seat < 0) lastSaid = text
        feed.add(mapOf("n" to ++feedSeq, "seat" to seat, "text" to text))
        if (feed.size > 120) feed.removeAt(0)
    }

    val handler = object : WsHandler {
        override fun onOpen(c: WsConn) = run { clients[c] = null }
        override fun onText(c: WsConn, text: String) = run { val m = Json.parse(text) as? Map<*, *>; if (m != null) handle(c, m) }
        override fun onClose(c: WsConn) = run {
            clients.remove(c)
            val seat = seatConn.indexOf(c)
            if (seat >= 0) {
                seatConn[seat] = null
                dev.info("${names[seat]} disconnected")
                broadcast()
            }
        }
    }

    fun shutdown() { exec.shutdownNow() }

    private companion object { const val AVATARS = 12 }

    private fun run(block: () -> Unit) {
        try {
            exec.execute { try { block() } catch (e: Throwable) { dev.info("ERROR $e\n${e.stackTraceToString()}") } }
        } catch (_: Exception) {}
    }

    private fun handle(c: WsConn, m: Map<*, *>) {
        val g = game
        val seat = seatConn.indexOf(c)
        when (m["t"]) {
            "hello" -> {
                val token = (m["token"] as? String)?.take(64) ?: return
                clients[c] = token
                val s = tokens.indexOf(token)
                if (s >= 0) {
                    seatConn[s]?.takeIf { it !== c }?.close()
                    seatConn[s] = c
                    dev.info("${names[s]} reconnected")
                    broadcast()
                } else sendView(c)
            }
            "join" -> {
                val token = clients[c]
                val s = (m["seat"] as? Double)?.toInt() ?: -1
                if (g != null || token == null || s !in 0..3 || !open(s) || token in tokens) { sendView(c); return }
                val name = ((m["name"] as? String) ?: "").filter { it >= ' ' }.trim().take(14).ifEmpty { "Player ${s + 1}" }
                human[s] = true; tokens[s] = token; names[s] = name; seatConn[s] = c
                avatars[s] = (m["avatar"] as? Double)?.toInt()?.takeIf { it in 0 until AVATARS } ?: -1
                dev.info("$name joined as ${Board.COLOURS[s]} (${human.count { it }}/$humansNeeded humans)")
                if (human.count { it } >= humansNeeded) startGame() else broadcast()
            }
            "play" -> {
                if (g == null || g.s.phase != Phase.PLAY || seat != g.s.current || m["v"] != version.toDouble()) return
                val mv = g.moves().getOrNull((m["i"] as? Double)?.toInt() ?: -1) ?: return
                g.play(mv)
                say(g.lastEvent)
                afterChange()
            }
            "chat" -> {
                // table chat: every message is visible to everyone at the table
                val text = ((m["text"] as? String) ?: "").filter { it >= ' ' }.trim().take(200)
                if (g == null || seat < 0 || text.isEmpty()) return
                say(text, seat)
                dev.log("CHAT", "${names[seat]}: $text")
                command(g, seat, text)
                broadcast()
            }
            "again" -> if (g != null && g.s.phase == Phase.OVER && seat >= 0) startGame()
        }
    }

    private fun startGame() {
        // bots take pictures too, different from every human's and from each other's
        for (seat in 0..3) if (!human[seat] && avatars[seat] < 0)
            avatars[seat] = (0 until AVATARS).filter { it !in avatars }.random(rng)
        val g = Game(rng, names) { cat, msg -> dev.log(cat, msg) }
        game = g
        shownPos = null
        shownDeals = -1
        feed.clear()
        intel.clear(); orders.fill(-1); intelDeal = -1
        g.start()
        say(g.lastEvent)
        afterChange()
    }

    /** How long the web client needs to show the last move: marbles hop hole by hole, then the turn marker passes on. */
    private fun animMs(old: IntArray?, pos: IntArray): Long {
        if (old == null) return 0
        var longest = 0L
        var captured = false
        var moved = false
        for (m in 0 until 16) {
            val a = old[m]; val b = pos[m]
            if (a == b) continue
            moved = true
            if (b == Board.BASE) { captured = true; continue }
            val hops = when {
                a == Board.BASE -> -1
                a >= Board.SAFE -> b - a
                b >= Board.SAFE -> (Board.entry(m / 4) - a + Board.TRACK) % Board.TRACK + (b - Board.SAFE + 1)
                else -> { val f = (b - a + Board.TRACK) % Board.TRACK; if (f <= 13) f else if (f == Board.TRACK - 4) 4 else -1 }
            }
            longest = maxOf(longest, if (hops in 1..17) maxOf(500L, hops * 210L) else 1100L)
        }
        if (captured) longest = longest * 85 / 100 + 1100
        return (if (moved) longest + 150 else 0) + 750
    }
    private var shownPos: IntArray? = null
    private var shownDeals = -1

    private fun afterChange() {
        val g = game ?: return
        syncIntel(g)
        version++
        // plus the card flying to the table and, after a 10, the burn flying to its victim
        // ... and a fresh deal being handed round
        val anim = animMs(shownPos, g.s.pos) + 500 + (if (g.s.burn) 800 else 0) + (if (g.deals != shownDeals) 1900 else 0)
        shownDeals = g.deals
        shownPos = g.s.pos.clone()
        if (lastSaid != g.lastEvent) say(g.lastEvent)
        if (dev.enabled) {
            dev.table(mapOf(
                "names" to names.toList(), "human" to human, "current" to g.s.current, "phase" to g.s.phase.name,
                "deck" to g.s.deck.size, "dealer" to g.s.dealer,
                "hands" to g.s.hands.map { h -> h.map { it.label } },
                "pos" to (0..3).map { seat -> (0..3).map { Board.posName(g.s.pos[seat * 4 + it]) } },
            ))
            if (g.s.phase == Phase.PLAY) {
                val cur = g.s.current
                val mv = g.moves()
                dev.log("TURN", "${g.who(cur)} to play${if (g.s.burn) " (BURNED: must discard)" else ""}. Hand [${g.s.hands[cur].joinToString(" ")}], ${mv.size} legal moves:\n" +
                    mv.take(60).joinToString("\n") { "   ${it.card.label.padEnd(4)} ${it.desc}" } + if (mv.size > 60) "\n   … ${mv.size - 60} more" else "")
            }
        }
        broadcast()
        if (g.s.phase == Phase.PLAY && !human[g.s.current]) {
            val v = version
            exec.schedule({
                try {
                    if (version == v && game === g) {
                        val seat = g.s.current
                        syncIntel(g)
                        var moves = g.moves()
                        val order = orders[seat]
                        orders[seat] = -1
                        if (order >= 0) {
                            val (wanted, excuse) = obey(g, seat, order, moves)
                            if (wanted.isEmpty()) { say(excuse, seat); dev.log("CHAT", "${names[seat]}: $excuse") }
                            else { moves = wanted; dev.log("BOT", "${Board.COLOURS[seat]} bot follows its partner's order, ${wanted.size} matching move(s)") }
                        }
                        g.play(Bot.choose(g.s, seat, moves, intel) { dev.log("BOT", it) })
                        say(g.lastEvent)
                        afterChange()
                    }
                } catch (e: Throwable) { dev.info("ERROR $e\n${e.stackTraceToString()}") }
            }, if (botDelayMs > 0) maxOf(botDelayMs, anim + botDelayMs / 2) else 0, TimeUnit.MILLISECONDS)
        }
    }

    private fun broadcast() { for (c in clients.keys) sendView(c) }

    private fun sendView(c: WsConn) {
        val seat = seatConn.indexOf(c)
        val g = game
        val online = (0..3).map { !human[it] || seatConn[it] != null }
        if (g == null) {
            c.send(Json.write(mapOf(
                "t" to "lobby", "boot" to boot, "seat" to seat, "names" to names.toList(), "taken" to human,
                "needed" to humansNeeded, "joined" to human.count { it }, "avatars" to avatars,
                "open" to (0..3).map { open(it) }, "together" to together,
            )))
            return
        }
        val s = g.s
        val v = LinkedHashMap<String, Any?>()
        v["t"] = "state"; v["boot"] = boot; v["v"] = version; v["seat"] = seat
        v["names"] = names.toList(); v["avatars"] = avatars; v["human"] = human; v["online"] = online
        v["pos"] = s.pos; v["counts"] = s.hands.map { it.size }
        v["hand"] = if (seat >= 0) s.hands[seat].map { it.id } else emptyList<String>()
        v["current"] = s.current; v["dealer"] = s.dealer; v["phase"] = s.phase.name
        v["burn"] = s.burn; v["top"] = s.discard.lastOrNull()?.id; v["deck"] = s.deck.size
        v["feed"] = feed.takeLast(50); v["winner"] = s.winner; v["deals"] = g.deals; v["last"] = g.playedBy; v["lastKind"] = g.playedKind?.name
        v["colour"] = if (seat >= 0) s.colourOf(seat) else -1
        fun view(i: Int, m: Move) = mapOf("i" to i, "card" to m.card.id, "kind" to m.kind.name, "picks" to m.picks,
            "dests" to m.steps.map { listOf(it.marble, it.to) }, "kills" to m.steps.flatMap { it.kills })
        if (seat >= 0 && s.phase == Phase.PLAY) {
            if (seat == s.current) v["moves"] = g.moves().mapIndexed(::view)
            // not their turn: what each card could do on the board as it stands, for the client's trajectory preview only
            else v["peek"] = s.hands[seat].flatMap { Rules.movesFor(s, seat, it) }.mapIndexed(::view)
        }
        c.send(Json.write(v))
    }
}

/**
 * The whole server: static web client, player WebSocket (/ws) and, only in developer mode,
 * the log console (/dev, /ws-dev).
 */
/** [humans]: 1 to 4 people, bots take the remaining seats. [together]: with two humans, whether they are partners (true) or play against each other, each with a bot partner. */
class GameServer(val port: Int, val devMode: Boolean, val humans: Int, val together: Boolean = true, botDelayMs: Long = 2400, sink: (String) -> Unit) {
    val log = DevLog(devMode, sink)
    private val session = GameSession(humans.coerceIn(1, 4), together, log, botDelayMs)
    private val net = HttpWsServer(port, ::http, ::ws)

    fun start() {
        net.start()
        log.info("Jackaroo server listening on port $port (dev mode ${if (devMode) "ON" else "off"}, $humans human player(s)${if (humans == 2) if (together) ", same team" else ", opposing teams" else ""})")
    }

    fun stop() { net.stop(); session.shutdown() }

    private fun http(path: String): HttpResponse? {
        val (file, type) = when (path) {
            "/", "/index.html" -> "index.html" to "text/html; charset=utf-8"
            "/app.js" -> "app.js" to "application/javascript; charset=utf-8"
            "/style.css" -> "style.css" to "text/css; charset=utf-8"
            "/dev" -> if (devMode) "dev.html" to "text/html; charset=utf-8" else return null
            else -> return null
        }
        val bytes = GameServer::class.java.getResourceAsStream("/web/$file")?.use { it.readBytes() } ?: return null
        return HttpResponse(200, type, bytes)
    }

    private fun ws(path: String): WsHandler? = when {
        path == "/ws" -> session.handler
        path == "/ws-dev" && devMode -> object : WsHandler {
            private val subs = HashMap<WsConn, (String) -> Unit>()
            override fun onOpen(c: WsConn) {
                val l: (String) -> Unit = { c.send(it) }
                synchronized(subs) { subs[c] = l }
                log.subscribe(l)
            }
            override fun onText(c: WsConn, text: String) {}
            override fun onClose(c: WsConn) { synchronized(subs) { subs.remove(c) }?.let { log.unsubscribe(it) } }
        }
        else -> null
    }

    companion object {
        /** IPv4 addresses other devices on the local network can use to reach this server. */
        fun localAddresses(): List<String> = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filter { it is java.net.Inet4Address && it.isSiteLocalAddress }
                .map { it.hostAddress ?: "" }.filter { it.isNotEmpty() }
        } catch (e: Exception) { emptyList() }
    }
}
