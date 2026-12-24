package com.nova.agent.screen

/** One line of text read off a screenshot, in screen pixels. Lines of one [block] belong together (a two-line button). */
data class SeenText(val text: String, val bounds: Bounds, val block: Int)

/**
 * What a screenshot says around a point Nova wants to tap, so ActionPolicy can judge a tap the
 * element list knows nothing about.
 *
 * @param at on the point itself: the words of the button drawn there.
 * @param row level with the point: a wide button can have its words far from where it is tapped.
 * @param elsewhere the rest of the screen.
 */
data class PointWords(val at: List<String>, val row: List<String>, val elsewhere: List<String>) {
    companion object {
        /** A button is about this many text heights taller, and its words this far from its edge. */
        private const val PAD_Y = 1.3
        private const val PAD_X = 1.5
        private const val MAX_BUTTON_LINES = 3

        fun around(x: Int, y: Int, seen: List<SeenText>): PointWords {
            val buttonBlocks = seen.groupBy { it.block }.values
                .filter { lines -> lines.size <= MAX_BUTTON_LINES && lines.any { near(x, y, it.bounds) } }
                .flatten().toSet()
            val at = seen.filter { it in buttonBlocks || near(x, y, it.bounds) }
            val row = seen.filter { it !in at && y >= it.bounds.top - it.bounds.height && y < it.bounds.bottom + it.bounds.height }
            return PointWords(at.map { it.text }, row.map { it.text }, (seen - at.toSet() - row.toSet()).map { it.text })
        }

        /** For a control that is clicked itself: only what is drawn on it, without the [other] controls inside it. */
        fun within(bounds: Bounds, seen: List<SeenText>, other: List<Bounds> = emptyList()): PointWords =
            PointWords(
                seen.filter { s -> bounds.contains(s.bounds.centerX, s.bounds.centerY) && other.none { it.contains(s.bounds.centerX, s.bounds.centerY) } }
                    .map { it.text },
                emptyList(), emptyList(),
            )

        private fun near(x: Int, y: Int, b: Bounds): Boolean {
            val dx = (b.height * PAD_X).toInt()
            val dy = (b.height * PAD_Y).toInt()
            return x >= b.left - dx && x < b.right + dx && y >= b.top - dy && y < b.bottom + dy
        }
    }
}
