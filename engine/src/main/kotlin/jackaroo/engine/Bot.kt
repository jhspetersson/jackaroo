package jackaroo.engine

/**
 * What the whole table has learned about hands from the chat: [cards] are known to be held by that seat,
 * [full] = those are all of that seat's cards.
 */
class Intel {
    val cards = Array(4) { ArrayList<Card>() }
    val full = BooleanArray(4)
    fun clear() { cards.forEach { it.clear() }; full.fill(false) }
}

/** One-ply heuristic bot: scores the board after every legal move and plays the best one. */
object Bot {
    private fun marbleValue(pos: IntArray, m: Int): Double {
        val p = pos[m]
        if (p == Board.BASE) return 0.0
        if (p >= Board.SAFE) return 110.0 + 4 * (p - Board.SAFE)
        val dist = (Board.entry(m / 4) - p + Board.TRACK) % Board.TRACK // holes left to the safe-zone entry
        return 12.0 + (75 - dist) + if (Rules.isProtected(pos, m)) 5.0 else 0.0
    }

    /** Marbles that [seat] could capture right now with one of [cards]. */
    private fun capturable(pos: IntArray, seat: Int, cards: List<Card>): Set<Int> {
        val t = GameState()
        pos.copyInto(t.pos)
        val hit = HashSet<Int>()
        for (c in cards.distinctBy { it.rank }) for (mv in Rules.movesFor(t, seat, c)) for (st in mv.steps) hit.addAll(st.kills)
        return hit
    }

    /**
     * Board value from [team]'s point of view: marble progress minus exposure to capture.
     * With [intel], opponents' known cards replace guesswork: a marble they can capture with a card they are
     * known to hold is in real danger, and an opponent whose whole hand is known poses no other threat.
     */
    fun eval(pos: IntArray, team: Int, intel: Intel? = null): Double {
        var sum = 0.0
        val hit = HashSet<Int>()
        if (intel != null) for (e in 0..3) if (Board.team(e) != team && intel.cards[e].isNotEmpty())
            capturable(pos, e, intel.cards[e]).filterTo(hit) { Board.team(it / 4) == team }
        for (m in 0..15) {
            val v = marbleValue(pos, m)
            val sign = if (Board.team(m / 4) == team) 1.0 else -1.0
            sum += sign * v
            val p = pos[m]
            if (p !in 0 until Board.TRACK || Rules.isProtected(pos, m)) continue
            // each enemy marble within 13 holes behind is a threat to this marble
            var threats = 0
            for (o in 0..15) {
                if (Board.team(o / 4) == Board.team(m / 4)) continue
                if (intel != null && intel.full[o / 4] && Board.team(m / 4) == team) continue
                val q = pos[o]
                if (q in 0 until Board.TRACK && (p - q + Board.TRACK) % Board.TRACK in 1..13) threats++
            }
            sum -= sign * threats * 0.10 * v
            if (m in hit) sum -= 0.45 * v
        }
        return sum
    }

    /** How much a card is worth keeping in hand. */
    fun keepValue(s: GameState, seat: Int, c: Card): Double {
        val col = s.colourOf(seat)
        val inBase = (0..3).count { s.pos[col * 4 + it] == Board.BASE }
        return when (c.rank) {
            13 -> if (inBase > 0) 9.0 else 0.0
            1 -> if (inBase > 0) 9.0 else 4.0
            11 -> 4.0
            7 -> 3.0
            4, 5, 10 -> 2.0
            else -> 0.5
        }
    }

    fun choose(s: GameState, seat: Int, moves: List<Move>, intel: Intel? = null, log: (String) -> Unit): Move {
        val team = Board.team(seat)
        val before = eval(s.pos, team, intel)
        val scored = moves.map { mv ->
            val keep = keepValue(s, seat, mv.card)
            var why: String
            val score = when (mv.kind) {
                Kind.DISCARD -> { why = "discard, card worth $keep"; -keep }
                Kind.BURN -> {
                    val next = Board.next(seat)
                    val enemy = Board.team(next) != team
                    // Burning someone who would discard anyway achieves nothing: they are known to have no
                    // playable card (they just discarded for that reason, or their whole hand is known).
                    val idle = enemy && (s.stuck[next] ||
                        (intel != null && intel.full[next] && intel.cards[next].all { Rules.movesFor(s, next, it).isEmpty() }))
                    val gain = if (!enemy) -10.0 else if (idle) 0.0 else 6.0
                    why = "burn ${if (!enemy) "partner -10" else if (idle) "opponent who has nothing to play anyway +0" else "opponent +6"}, cardCost -${keep * 0.5}"
                    gain - keep * 0.5
                }
                else -> {
                    val p = s.pos.clone()
                    Rules.apply(p, mv.steps)
                    val delta = eval(p, team, intel) - before
                    val cost = if (mv.kind == Kind.EXIT) 0.0 else keep * 0.5
                    why = "board Δ%+.1f, cardCost -%.1f".format(delta, cost)
                    delta - cost
                }
            }
            Triple(mv, score, why)
        }.sortedByDescending { it.second }
        val best = scored[0]
        val seen = if (intel == null) "" else (0..3).filter { Board.team(it) != team && intel.cards[it].isNotEmpty() }
            .joinToString("") { " Knows ${Board.COLOURS[it]} holds [${intel.cards[it].joinToString(" ")}]${if (intel.full[it]) " (whole hand)" else ""}." }
        log(
            "${Board.COLOURS[seat]} bot: hand [${s.hands[seat].joinToString(" ")}], ${moves.size} legal moves, board eval %.1f.$seen Top candidates:\n".format(before) +
                scored.take(6).joinToString("\n") { (m, sc, why) -> "   %+7.1f  %-4s %s  (%s)".format(sc, m.card.label, m.desc, why) } +
                "\n   => plays ${best.first.card}: ${best.first.desc}"
        )
        return best.first
    }
}
