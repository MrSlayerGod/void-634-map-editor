package org.redrune.maps

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WaterTest {

    private val water = Water(setOf(112))

    private fun lake(form: (Int, Int) -> Int?) = Tiles(64, 64).also { tiles ->
        for (x in 0..<64) for (y in 0..<64) form(x, y)?.let { tiles.overlay[tiles.at(0, x, y)] = 112; tiles.form[tiles.at(0, x, y)] = it.toByte() }
    }

    private fun Tiles.depth(x: Int, y: Int) = water.bed(this, 0, 0, 63, 63)!!.depth(x, y) / Tiles.STEP

    @Test
    fun `The bed only touches the water where there is land`() {
        // A square lake whose south west corner is cut off, so that only the north east of that tile is water
        val tiles = lake { x, y -> if (x !in 20..30 || y !in 20..30) null else if (x == 20 && y == 20) 6 else 0 }
        assertEquals(0, tiles.depth(20, 25))
        assertEquals(0, tiles.depth(21, 20))
        assertEquals(5, tiles.depth(21, 21))
        for (x in 21..30) for (y in 21..30) assertTrue(tiles.depth(x, y) >= 5, "$x $y")
        assertTrue(tiles.depth(25, 25) > tiles.depth(21, 21))
    }

    @Test
    fun `A turned shape reaches other corners`() {
        // From the south west the way a clock goes: a half tile has one of them, and most of a tile has three
        assertEquals(listOf(true, false, false, false), (0..3).map { Water.reaches(4, it) })
        assertEquals(listOf(false, true, false, false), (0..3).map { Water.reaches(5, it) })
        assertEquals(listOf(false, true, true, true), (0..3).map { Water.reaches(32, it) })
        assertEquals(listOf(true, false, true, true), (0..3).map { Water.reaches(33, it) })
        assertEquals(listOf(true, true, true, true), (0..3).map { Water.reaches(3, it) })
    }
}
