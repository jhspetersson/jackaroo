import jackaroo.engine.Board
import jackaroo.engine.Bot
import jackaroo.engine.Card
import jackaroo.engine.Game
import jackaroo.engine.GameState
import jackaroo.engine.Intel
import jackaroo.engine.Rules
import jackaroo.engine.Suit
import jackaroo.engine.Phase
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SimulationTest {
    @Test
    fun sevenFinishesLastMarbleAndRestGoesToPartner() {
        val s = GameState()
        for (m in 0..15) s.pos[m] = Board.BASE
        for (i in 0..2) s.pos[i] = Board.SAFE + 1 + i
        s.pos[3] = (Board.entry(0) - 2 + Board.TRACK) % Board.TRACK   // 3 holes from the last free safe hole
        s.pos[8] = 50; s.pos[9] = 60                                   // two partner marbles on the track
        s.pos[4] = 30                                                  // an opponent's marble must not be offered
        val seven = Card(7, Suit.S)
        val moves = Rules.movesFor(s, 0, seven)
        assertEquals(setOf(listOf("m:3", "o:3 + 4", "m:8"), listOf("m:3", "o:3 + 4", "m:9")), moves.map { it.picks }.toSet())
        val mv = moves.first { it.picks.last() == "m:9" }
        Rules.apply(s.pos, mv.steps)
        assertEquals(Board.SAFE, s.pos[3]); assertEquals(64, s.pos[9])
        // with no partner marble on the table the 7 stays unplayable for that marble
        s.pos[3] = (Board.entry(0) - 2 + Board.TRACK) % Board.TRACK; s.pos[8] = Board.BASE; s.pos[9] = Board.BASE
        assertTrue(Rules.movesFor(s, 0, seven).isEmpty())
    }

    @Test
    fun cardNamesAndKnownHands() {
        for (w in listOf("a", "A", "ace", "1", "11")) assertEquals(1, Card.parseRank(w))
        for (w in listOf("q", "Q", "12", "queen")) assertEquals(12, Card.parseRank(w))
        assertEquals(11, Card.parseRank("J")); assertEquals(13, Card.parseRank("k")); assertEquals(3, Card.parseRank("3"))
        assertEquals(4, Card.parseRank("-4")); assertEquals(4, Card.parseRank("4")); assertEquals("-4♠", Card(4, Suit.S).label)
        assertEquals(null, Card.parseRank("hello")); assertEquals(null, Card.parseRank("14"))
        // a Red marble 3 holes ahead of a Blue one: far worse once Blue is known to hold a 3, harmless once Blue's hand is known to lack one
        val pos = IntArray(16) { Board.BASE }
        pos[0] = 43; pos[4] = 40
        val plain = Bot.eval(pos, 0)
        val has3 = Intel().apply { cards[1].add(Card(3, Suit.S)) }
        val no3 = Intel().apply { cards[1].add(Card(9, Suit.S)); full[1] = true }
        assertTrue(Bot.eval(pos, 0, has3) < plain)
        assertTrue(Bot.eval(pos, 0, no3) > plain)
    }

    @Test
    fun botKeepsItsTenWhenTheNextPlayerIsAlreadyDiscarding() {
        val s = GameState()
        s.pos[0] = 30                                   // Red has a marble that can move 10
        val ten = Card(10, Suit.S)
        s.hands[0].add(ten); s.hands[3].add(Card(2, Suit.H))   // Green (an opponent) plays after Red
        val moves = Rules.legal(s, 0)
        // Green is known to be discarding for lack of a playable card, so the 10 is better spent on moving
        s.stuck[3] = true
        assertEquals(jackaroo.engine.Kind.MOVE, Bot.choose(s, 0, moves) {}.kind)
        // with no marble to move, burning is still legal and gets played
        s.pos[0] = Board.BASE
        assertEquals(jackaroo.engine.Kind.BURN, Bot.choose(s, 0, Rules.legal(s, 0)) {}.kind)
    }

    @Test
    fun botGamesFinishAndKeepInvariants() {
        var totalTurns = 0
        repeat(150) { n ->
            val g = Game(Random(n), Array(4) { Board.COLOURS[it] }) { _, _ -> }
            g.start()
            var turns = 0
            while (g.s.phase != Phase.OVER) {
                val moves = g.moves()
                assertTrue(moves.isNotEmpty(), "player to move always has an action")
                g.play(Bot.choose(g.s, g.s.current, moves) {})
                turns++
                // invariants: 52 cards in total, no two marbles on one hole
                val s = g.s
                assertEquals(52, s.deck.size + s.discard.size + s.hands.sumOf { it.size })
                val seen = HashSet<Int>()
                for (m in 0..15) {
                    val p = s.pos[m]
                    if (p == Board.BASE) continue
                    val key = if (p >= Board.SAFE) 1000 * (m / 4 + 1) + p else p
                    assertTrue(seen.add(key), "two marbles on ${Board.posName(p)} in game $n")
                    assertTrue(p in 0 until Board.TRACK || p in Board.SAFE until Board.SAFE + Board.SAFE_SIZE)
                }
                assertTrue(turns < 20000, "game $n does not terminate")
            }
            assertTrue(g.s.winner in 0..1)
            totalTurns += turns
        }
        println("average turns per game: ${totalTurns / 150}")
    }
}
