package org.redrune.maps

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The ground under the water, which 667 has for each square with a sea. The water takes its depth and its colour from there. It is made
 * from the ground above, the way tools/osrs does it: level with the land at the shore, and deeper further away.
 */
class Water(private val ids: Set<Int>) {

    fun isWater(overlay: Int) = overlay in ids

    /** Null if there is no water on the lowest level near these tiles */
    fun bed(tiles: Tiles, fromX: Int, fromY: Int, toX: Int, toY: Int): Land.Bed? {
        if (ids.isEmpty()) return null
        val found = (maxOf(fromX, 0)..minOf(toX, tiles.width - 1)).any { x -> (maxOf(fromY, 0)..minOf(toY, tiles.length - 1)).any { y -> isWater(tiles.overlay[tiles.at(0, x, y)].toInt() and 0xffff) } }
        return if (found) Made(tiles, fromX, fromY, toX, toY) else null
    }

    private inner class Made(private val tiles: Tiles, private val fromX: Int, private val fromY: Int, toX: Int, toY: Int) : Land.Bed {

        private val length = toY - fromY + 2
        private val depths = depths(toX - fromX + 2, length)

        private fun overlay667(x: Int, y: Int) = if (tiles.has(x, y)) tiles.overlay[tiles.at(0, x, y)].toInt() and 0xffff else -1
        private fun form(x: Int, y: Int) = tiles.form[tiles.at(0, x, y)].toInt()

        /** Outside of the map the sea goes on */
        private fun isDeep(x: Int, y: Int) = !tiles.has(x, y) || isWater(overlay667(x, y)) && form(x, y) < 4

        /** What is left of a tile that is not all water, or -1 */
        private fun land(x: Int, y: Int): Int = when {
            !tiles.has(x, y) -> -1
            !isWater(overlay667(x, y)) -> 0
            else -> opposite(form(x, y))
        }

        override fun overlay(x: Int, y: Int) = if (land(x, y) >= 0) HIDDEN else 0
        override fun shape(x: Int, y: Int) = maxOf(land(x, y), 0) shr 2
        override fun rotation(x: Int, y: Int) = maxOf(land(x, y), 0) and 3

        /** The floor of the land goes on into the water a little */
        override fun underlay(x: Int, y: Int): Int {
            if (!tiles.has(x, y)) return 0
            for (far in 0..BEACH) for (i in x - far..x + far) for (j in y - far..y + far) {
                if (maxOf(abs(i - x), abs(j - y)) != far || isDeep(i, j)) continue
                val floor = tiles.underlay[tiles.at(0, i, j)].toInt() and 0xffff
                if (floor > 0) return floor
            }
            return SAND
        }

        override fun depth(x: Int, y: Int) = depths[(x - fromX) * length + y - fromY] * Tiles.STEP

        private fun isShore(x: Int, y: Int) = !(isDeep(x, y) && isDeep(x - 1, y) && isDeep(x, y - 1) && isDeep(x - 1, y - 1))

        /** Whether a tile has water at one of its corners, counted from the south west one the way a clock goes */
        private fun isWet(x: Int, y: Int, corner: Int) = !tiles.has(x, y) || isWater(overlay667(x, y)) && reaches(form(x, y), corner)

        /** Whether there is water all around the south west corner of a tile. Where the bed is level with the water there, both of them flicker. */
        private fun isUnderWater(x: Int, y: Int) = isWet(x, y, 0) && isWet(x, y - 1, 1) && isWet(x - 1, y - 1, 2) && isWet(x - 1, y, 3)

        /** The depth at the south west corner of each tile */
        private fun depths(width: Int, length: Int): IntArray {
            val edge = FAR + SOFT
            val shore = Array(width + 2 * edge) { i -> BooleanArray(length + 2 * edge) { j -> isShore(fromX + i - edge, fromY + j - edge) } }
            // How far each corner is from land in its own row, and then in all directions
            val row = Array(length + 2 * edge) { j ->
                val near = IntArray(width + 2 * edge) { i -> if (shore[i][j]) 0 else FAR }
                for (i in 1..<near.size) near[i] = minOf(near[i], near[i - 1] + 1)
                for (i in near.size - 2 downTo 0) near[i] = minOf(near[i], near[i + 1] + 1)
                near
            }
            val deep = Array(width + 2 * SOFT) { i ->
                DoubleArray(length + 2 * SOFT) { j ->
                    var least = FAR.toDouble()
                    for (it in 0..2 * FAR) {
                        val side = row[j + it][i + FAR]
                        if (side < least && abs(it - FAR) < least) least = minOf(least, hypot(side.toDouble(), (it - FAR).toDouble()))
                    }
                    DEEPEST * (least / FAR) * (2 - least / FAR)
                }
            }
            return IntArray(width * length) {
                val x = it / length
                val y = it % length
                if (!isUnderWater(fromX + x, fromY + y)) return@IntArray 0
                if (shore[x + edge][y + edge]) return@IntArray SHALLOW
                var sum = 0.0
                for (i in x..x + 2 * SOFT) for (j in y..y + 2 * SOFT) sum += deep[i][j]
                maxOf(SHALLOW, (sum / ((2 * SOFT + 1) * (2 * SOFT + 1))).roundToInt())
            }
        }
    }

    companion object {
        /** Floors of 667 with one more: what it has under land, and under most of its sea */
        private const val HIDDEN = 42
        private const val SAND = 55

        private const val DEEPEST = 60

        /** What the game has at most corners between land and deeper water */
        private const val SHALLOW = 5
        private const val FAR = 20
        private const val SOFT = 2
        private const val BEACH = 2

        /** How far away a change of the shore can be seen in the water */
        const val REACH = FAR + SOFT + 2

        /** The corners that the overlay of each shape reaches when it is not turned, as bits. Those of the game's own shores show it. */
        private val CORNERS = intArrayOf(15, 1, 2, 4, 12, 3, 3, 1, 14, 2, 8, 0)

        fun reaches(form: Int, corner: Int) = CORNERS[form shr 2] shr (corner - form and 3) and 1 == 1

        /** What is left of a tile with an overlay of this form, or -1 if nothing is. See Seabed.kt of tools/osrs. */
        fun opposite(form: Int): Int {
            val turn = form and 3
            return when (val shape = form shr 2) {
                1, 6 -> shape * 4 + (turn + 2 and 3)
                2, 3 -> (shape + 2) * 4 + turn
                4, 5 -> (shape - 2) * 4 + turn
                7, 9 -> (shape + 1) * 4 + turn
                8, 10 -> (shape - 1) * 4 + turn
                else -> -1
            }
        }
    }
}
