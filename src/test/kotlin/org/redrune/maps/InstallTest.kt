package org.redrune.maps

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.redrune.osrs.Cache
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Puts a map into a copy of the game, changes it and takes it out again. What the game had has to stay as it is all the time. */
class InstallTest {

    private fun newCache(game: Folders) {
        game.cache.mkdirs()
        for (file in Game.cache.listFiles { file -> file.name.startsWith("main_file_cache.") }!!) Files.copy(file.toPath(), File(game.cache, file.name).toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    @Test
    fun `a map goes into the game and out again without a trace`(@TempDir root: File) {
        val game = Folders(root)
        newCache(game)
        val table = Cache(Game.cache).use { it.table(World.MAPS) }
        var serverRuns = true
        Studio(game) { serverRuns }.use { studio ->
            val id = studio.create("My town!", 2, 1, "empty", 0, 0).id
            val map = studio.map(id)
            val tile = map.tiles.at(0, 70, 10)
            studio.edit(map, Studio.Change(
                tiles = intArrayOf(tile, 49, 112, 0, 1, 40), add = intArrayOf(1, 1276, 10, 2, 0, 80, 20, 2, 1747, 10, 1, 0, 5, 6),
                npcs = listOf(Npc(1, 0, 100, 30, 2), Npc(1, 0, 100, 30, 4), Npc(1, 1, 100, 30, 2), Npc(4_000_000, 0, 101, 30, 2)), start = intArrayOf(0, 60, 12), sky = Sky(fogRange = 700), lamps = listOf(Lamp(0, 70 * 128 + 64, 20 * 128 + 64, 144, 3, 4741, 6), Lamp(1, 5 * 128, 6 * 128, 200, 1, 960)),
                links = listOf(Link(0, 5, 6, "world", 0, 3222, 3218), Link(0, 80, 20, id, 1, 7, 8))))
            map.inGame = true
            map.changes++

            val before = sizes(game)
            assertEquals("waiting", studio.install())
            assertEquals(before, sizes(game), "Nothing may change while the server runs")

            serverRuns = false
            assertEquals("done", studio.install())
            val place = map.place!!
            sameAsBefore(game, table)
            Cache(game.cache).use { cache ->
                val world = World(cache, game.keys, Scene.hills()::applyAsInt)
                val east = world.read(place[0] + 1, place[1])!!
                val at = east.tiles.at(0, 6, 10)
                assertEquals(listOf(49, 112, 1, 40), listOf(east.tiles.underlay[at].toInt(), east.tiles.overlay[at].toInt(), east.tiles.flags[at].toInt(), east.tiles.height[at].toInt()))
                assertEquals(listOf(Spot(1276, 10, 2, 0, 16, 20)), east.objects)
                assertEquals(700, Sky.read(east.rest).fogRange)
                assertEquals(listOf(Lamp(0, 6 * 128 + 64, 20 * 128 + 64, 144, 3, 4741, 6)), Rest.read(east.rest).lamps)
                assertTrue(east.bed != null, "There is water, so there has to be a bed")
            }
            val spawns = File(game.spawns, if (About.isVoid) "$id.npc-spawns.toml" else "${place[0] + 1 shl 8 or place[1]}.json")
            assertTrue((if (About.isVoid) "{ id = \"man\", x = ${place[0] * 64 + 100}, y = ${place[1] * 64 + 30}, direction = \"EAST\" }," else "\"npcId\": 1") in spawns.readText() && "EAST" in spawns.readText(), spawns.readText())
            // The server would not start with the one that stands there twice, or with the one that does not exist
            assertEquals(2, spawns.readText().split(if (About.isVoid) "id =" else "npcId").size - 1)
            if (About.isVoid) assertTrue("tile = { x = ${place[0] * 64 + 5}, y = ${place[1] * 64 + 6} }\nto = { x = 3222, y = 3218 }" in File(game.spawns, "$id.teles.toml").readText())
            assertEquals(4, map.npcs.size, "The map keeps them")
            val there = Installer(game, studio.store).installed().maps.single()
            assertArrayEquals(intArrayOf(place[0] * 64 + 60, place[1] * 64 + 12, 0), there.start)
            assertArrayEquals(intArrayOf(3222, 3218, 0), there.links[0].to)
            assertArrayEquals(intArrayOf(place[0] * 64 + 7, place[1] * 64 + 8, 1), there.links[1].to)

            // The same again does nothing, and a change does not make the files grow each time
            val first = sizes(game)
            assertEquals("done", studio.install())
            assertEquals(first, sizes(game))
            repeat(3) { i ->
                studio.edit(map, Studio.Change(tiles = intArrayOf(tile, 49, 0, 0, 0, 50 + i)))
                studio.install()
            }
            assertTrue(File(game.cache, DATA).length() <= first.getValue(DATA) + 20_000)
            assertArrayEquals(place, map.place, "It stays where it is")
            sameAsBefore(game, table)

            map.inGame = false
            map.changes++
            assertEquals("done", studio.install())
            sameAsBefore(game, table)
            Cache(game.cache).use { assertEquals(table.groups.size, it.table(World.MAPS).groups.size) }
            assertFalse(spawns.exists())
            assertEquals(1, studio.store.list().size, "The map itself is still in the editor")
        }

        // An OSRS import makes the cache anew, without the maps. They go in again, as start.ps1 asks for before the server starts.
        Studio(game) { false }.use { studio ->
            val map = studio.map(studio.store.list().single().id)
            map.inGame = true
            map.changes++
            studio.install()
        }
        newCache(game)
        Studio(game) { false }.use { assertEquals("done", it.install()) }
        sameAsBefore(game, table)
        Cache(game.cache).use { assertTrue(it.table(World.MAPS).groups.size > table.groups.size) }
    }

    @Test
    fun `ways between two maps lead to where the other one is in the world`(@TempDir root: File) {
        val game = Folders(root)
        newCache(game)
        Studio(game) { false }.use { studio ->
            val (town, cave) = listOf("Town", "Cave").map { studio.map(studio.create(it, 1, 1, "empty", 0, 0).id) }
            studio.edit(town, Studio.Change(add = intArrayOf(1, 1746, 10, 0, 0, 5, 6), links = listOf(Link(0, 5, 6, cave.id, 0, 7, 8))))
            studio.edit(cave, Studio.Change(add = intArrayOf(1, 1747, 10, 0, 0, 9, 10), links = listOf(Link(0, 9, 10, town.id, 0, 5, 5))))
            fun links() = Installer(game, studio.store).installed().maps.associate { map -> map.id to map.links.map { it.to.toList() } }
            fun ways(map: GameMap) = File(game.spawns, "${map.id}.teles.toml").readText()

            // The cave is not in the game yet, so nothing can lead there
            town.inGame = true
            town.changes++
            assertEquals("done", studio.install())
            assertEquals(mapOf(town.id to emptyList<List<Int>>()), links())
            if (About.isVoid) assertTrue("leads to the map ${cave.id}, which is not in the game" in ways(town), ways(town))

            cave.inGame = true
            cave.changes++
            assertEquals("done", studio.install())
            fun at(map: GameMap, x: Int, y: Int) = listOf(map.place!![0] * 64 + x, map.place!![1] * 64 + y, 0)
            assertEquals(mapOf(town.id to listOf(at(cave, 7, 8)), cave.id to listOf(at(town, 5, 5))), links())
            if (About.isVoid) for ((from, to) in listOf(town to at(cave, 7, 8), cave to at(town, 5, 5))) assertTrue("to = { x = ${to[0]}, y = ${to[1]} }" in ways(from), ways(from))
        }
    }

    @Test
    fun `a map can hide the land that it was copied from, which comes back after it`(@TempDir root: File) {
        val game = Folders(root)
        newCache(game)
        val table = Cache(Game.cache).use { it.table(World.MAPS) }
        fun names(cache: Cache) = cache.table(World.MAPS).groups.entries.associate { it.value.name to it.key }
        Studio(game) { false }.use { studio ->
            // Lumbridge has a river, and with it a bed
            val town = studio.map(studio.create("Town", 1, 1, "copy", 50, 50).id)
            val other = studio.map(studio.create("Other", 1, 1, "copy", 50, 50).id)
            assertTrue(Cache(Game.cache).use { Format.hash("um50_50") in names(it) }, "This test needs a place with water")
            studio.edit(town, Studio.Change(tiles = (0..<4096).flatMap { listOf(it, 49, 0, 0, 0, 40) }.toIntArray(), add = intArrayOf(town.highest + 1, 1276, 10, 0, 0, 20, 20), replaces = true))
            town.inGame = true
            town.changes++
            assertEquals("done", studio.install())
            assertArrayEquals(intArrayOf(50, 50), town.place)
            Cache(game.cache).use { cache ->
                val now = names(cache)
                val mine = listOf("m", "l", "um", "ul").map { Format.hash("${it}50_50") }
                assertEquals(table.groups.size, now.size, "It takes the groups that are there")
                Cache(Game.cache).use { old -> for ((id, group) in table.groups) if (group.name !in mine) assertArrayEquals(old.raw(World.MAPS, id), cache.raw(World.MAPS, now.getValue(group.name))) }
                val there = World(cache, game.keys, Scene.hills()::applyAsInt).read(50, 50)!!
                assertEquals(49, there.tiles.underlay[there.tiles.at(0, 30, 30)].toInt())
                assertTrue(Spot(1276, 10, 0, 0, 20, 20) in there.objects)
                assertTrue((0..<4096).all { there.bed!!.overlay[it].toInt() == 0 && there.bed!!.height[it].toInt() == 0 }, "The river is gone, so its bed is too")
            }

            // The files do not grow, and what is hidden is not forgotten when the map changes
            val first = sizes(game)
            repeat(2) { i -> studio.edit(town, Studio.Change(tiles = intArrayOf(5, 49, 0, 0, 0, 50 + i))); studio.install() }
            assertTrue(File(game.cache, DATA).length() <= first.getValue(DATA) + 20_000)

            studio.edit(other, Studio.Change(replaces = true))
            other.inGame = true
            val before = sizes(game)
            assertTrue("same place" in assertThrows<IllegalStateException> { studio.install() }.message!!)
            assertEquals(before, sizes(game))
            other.inGame = false
            other.changes++

            // To an empty place, back again, and out
            studio.edit(town, Studio.Change(replaces = false))
            assertEquals("done", studio.install())
            assertTrue(town.place!![0] >= 66)
            sameAsBefore(game, table)
            studio.edit(town, Studio.Change(replaces = true))
            studio.install()
            assertArrayEquals(intArrayOf(50, 50), town.place)
            town.inGame = false
            town.changes++
            assertEquals("done", studio.install())
            sameAsBefore(game, table)
            Cache(game.cache).use { assertEquals(names(Cache(Game.cache)), names(it)) }
        }
    }

    @Test
    fun `only a copy of a place in the game can go to a place in the game`(@TempDir root: File) {
        val game = Folders(root)
        newCache(game)
        Studio(game) { false }.use { studio ->
            val made = studio.map(studio.create("Made", 1, 1, "grass", 0, 0).id)
            assertThrows<IllegalArgumentException> { studio.edit(made, Studio.Change(replaces = true)) }
            // The land north of the elves is not in the game, and a map can have it all the same
            val copy = studio.map(studio.create("Copy", 2, 2, "copy", 34, 51).id)
            studio.edit(copy, Studio.Change(replaces = true))
            studio.saveAll()
            assertTrue(studio.store.load(copy.id).replaces)
            copy.inGame = true
            copy.changes++
            assertEquals("done", studio.install())
            assertArrayEquals(intArrayOf(34, 51), copy.place)
        }
    }

    private fun sizes(game: Folders) = game.cache.listFiles()!!.associate { it.name to it.length() }

    private fun sameAsBefore(game: Folders, table: org.redrune.osrs.Table) = Cache(Game.cache).use { old ->
        Cache(game.cache).use { new ->
            val now = new.table(World.MAPS).groups
            for ((id, group) in table.groups) {
                assertEquals(group.name, now[id]?.name)
                assertArrayEquals(old.raw(World.MAPS, id), new.raw(World.MAPS, id)) { "Part $id of the maps was changed" }
            }
        }
    }

    private companion object {
        const val DATA = "main_file_cache.dat2"
    }
}
