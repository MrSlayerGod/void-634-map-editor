package org.redrune.maps

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The files for the server Void, as NPCSpawnLoader.kt and ObjectTeleports.kt of it read them */
class VoidTest {

    private fun thing(id: Int, vararg options: String) = Catalog.Thing(id, "Ladder", 1, 1, intArrayOf(10), options.toList(), true, false, 0, 10, false, 0)

    private val things = mapOf(1 to thing(1, "Climb", "Climb-up", "Climb-down"), 2 to thing(2, "Examine"), 3 to thing(3, "Enter")).let { all -> { id: Int -> all[id] } }

    private fun map(id: String) = GameMap(id, "My\nmap", 1, 1, Water(emptySet())).also { it.place = intArrayOf(90, 10) }

    @Test
    fun `NPCs have the name that Void gives them`() {
        assertEquals("# The NPCs of My map\nspawns = [\n  { id = \"hans\", x = 5761, y = 642, direction = \"NORTH_EAST\" },\n  { id = \"999999\", x = 5760, y = 640, level = 2, direction = \"SOUTH\" },\n]\n",
            VoidFiles.npcs(map("a"), listOf(Npc(0, 0, 1, 2, 1), Npc(999999, 2, 0, 0, 4))))
    }

    @Test
    fun `a way belongs to an object and to what a player does with it`() {
        val map = map("a")
        listOf(Triple(1, 1, 5), Triple(2, 7, 7), Triple(3, 9, 9)).forEach { (id, x, y) -> map.add(Spot(id, 10, 0, 1, x, y), 0, 0) }
        map.tiles.flags[map.tiles.at(1, 9, 9)] = 2
        map.links += listOf(Link(1, 1, 5, "a", 2, 3, 4), Link(1, 7, 7, "a", 0, 3, 4), Link(1, 9, 9, "world", 0, 3222, 3218), Link(1, 1, 5, "another", 0, 1, 1), Link(1, 1, 5, "gone", 0, 1, 1))
        val name = { id: Int -> javaClass.getResource("/void/objs.txt")!!.readText().lines().find { it.startsWith("$id ") }?.substringAfter(' ') ?: "$id" }
        assertEquals("""
            # The ways of My map

            # Ladder
            [${name(1)}]
            option = "Climb-up"
            tile = { x = 5761, y = 645, level = 1 }
            to = { x = 5763, y = 644, level = 2 }

            # Not made: there is nothing to click on at x = 5767, y = 647, level = 1, and Void needs that. It would lead to x = 5763, y = 644

            # Ladder
            [${name(3)}]
            option = "Enter"
            tile = { x = 5769, y = 649 }
            to = { x = 3222, y = 3218 }

            # Ladder
            [${name(1)}]
            option = "Climb-down"
            tile = { x = 5761, y = 645, level = 1 }
            to = { x = 4481, y = 321 }

            # Not made: the way at x = 5761, y = 645, level = 1 leads to the map gone, which is not in the game

        """.trimIndent(), VoidFiles.ways(map, mapOf("a" to map.place!!, "another" to intArrayOf(70, 5)), things))
    }

    @Test
    fun `files of maps that are not in the cache any more go away`(@TempDir folder: File) {
        File(folder, "mine.txt").writeText("stays")
        VoidFiles.write(folder, listOf(map("a") to listOf(Npc(0, 0, 1, 2, 1)), map("b") to emptyList()), things)
        assertEquals(listOf("a.npc-spawns.toml", "mine.txt"), folder.list()!!.sorted())
        VoidFiles.write(folder, emptyList(), things)
        assertEquals(listOf("mine.txt"), folder.list()!!.sorted())
    }
}
