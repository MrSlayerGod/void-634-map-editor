package org.redrune.maps

import org.redrune.osrs.Cache
import org.redrune.osrs.Table
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.CRC32
import java.util.zip.GZIPOutputStream

/**
 * Puts the owner's maps into the game: the squares into the cache, the NPCs into the spawns of the server, and the names and the links
 * into a file that the server reads. It works on a copy of the cache, which takes the place of the old one when all is well.
 *
 * What the game had before is never changed. A list says which parts of the cache are from here, and only those are ever replaced. A map that goes to
 * the place it was copied from hides the land there: that stays in the file, the list says where, and it comes back when the map leaves.
 */
class Installer(private val game: Folders, private val store: Store, private val progress: Progress = Progress(), private val things: (Int) -> Catalog.Thing? = { null }) {

    /** @param old what the game had there, or null if there was nothing */
    class Part(val name: String, val group: Int, val crc: Int, val content: String, val old: Old? = null)

    /** A group of the game that is hidden. [entry] is what the index says about where it is in the large file. */
    class Old(val entry: String, val crc: Int, val version: Int, val files: IntArray, val fileNames: IntArray?) {
        fun group(name: Int) = Table.Group(name, crc, null, version, files, fileNames)
    }

    class InGame(val name: String, val id: String, val place: IntArray, val size: IntArray, val start: IntArray, val links: List<Way>)

    /** Tiles of the world: x, y and level */
    class Way(val from: IntArray, val to: IntArray)

    /** @param from the length of the large file before the first part from here, and [to] after the last. What is between is only from here. */
    class Installed(val maps: List<InGame> = emptyList(), val parts: List<Part> = emptyList(), val spawns: List<Int> = emptyList(), val from: Long = 0, val to: Long = 0)

    private class Spawn(val npcId: Int, val tile: At, val direction: String)
    private class At(val x: Int, val y: Int, val plane: Int)

    private val list = File(game.maps, "in-game.json")

    fun installed(): Installed = if (list.exists()) list.reader().use { Store.JSON.fromJson(it, Installed::class.java) } else Installed()

    /**
     * Makes the game have exactly the maps that are meant to be in it.
     *
     * @param release lets go of the cache just before it is replaced
     * @return whether anything had to be changed
     */
    fun apply(maps: List<GameMap>, release: () -> Unit): Boolean {
        val before = installed()
        val wanted = LinkedHashMap<String, ByteArray>()
        var plan: Installed? = null
        var changed = false
        Cache(game.cache).use { cache ->
            val table = cache.table(World.MAPS)
            val names = table.groups.entries.associate { it.value.name to it.key }
            // Another program can have made the cache anew. Then these are gone, or their numbers belong to something else.
            val ours = before.parts.filter { part -> table.groups[part.group]?.let { it.name == Format.hash(part.name) && it.crc == part.crc } == true }
            val foreign = names.keys - ours.map { Format.hash(it.name) }.toSet()
            fun taken(x: Int, y: Int) = KINDS.any { Format.hash("$it${x}_$y") in foreign }
            settle(maps, ::taken)
            val hidden = ours.filter { it.old != null }.map { it.name }.toSet()
            /** Whether the game itself has something there, which this would hide */
            fun covers(name: String) = Format.hash(name) in foreign || name in hidden
            progress.say("Writing the maps")
            for (map in maps) for (x in 0..<map.squaresX) for (y in 0..<map.squaresY) {
                val at = "${map.place!![0] + x}_${map.place!![1] + y}"
                val (ground, objects, water) = map.square(x, y)
                // The bed of the old water would still be there without another one
                val bed = water ?: if (map.replaces && covers("um$at")) Format.writeBed(NO_BED, 0, 0) else null
                if (map.replaces && Format.hash("l$at") in foreign) check(isOpen(cache, names.getValue(Format.hash("l$at")))) {
                    "The objects of the game at the place of ${map.name} are locked. The server would use that key for the ones of the map too, so it cannot go there"
                }
                check(!About.isVoid || !Format.isWide(map.tiles, x * Format.SIZE, y * Format.SIZE)) { "${map.name} has floors with higher numbers than ${About.revision} knows" }
                wanted["m$at"] = ground
                wanted["l$at"] = objects
                if (bed != null) { wanted["um$at"] = bed; wanted["ul$at"] = byteArrayOf(0) }
            }
            val same = ours.size == before.parts.size && ours.associate { it.name to it.content } == wanted.mapValues { content(it.value) }
            plan = if (same) Installed(parts = ours, from = before.from, to = before.to) else patch(cache, table, ours, before, wanted).also { changed = true }
        }
        if (changed) {
            release()
            replace()
        }
        val places = maps.associate { it.id to it.place!! }
        val spawns = if (About.isVoid) emptyList<Int>().also { VoidFiles.write(game.spawns, maps.map { it to it.npcs.fit() }, things) } else spawns(maps, before)
        val next = Installed(maps.map { describe(it, places) }, plan!!.parts, spawns, plan!!.from, plan!!.to)
        val text = Store.JSON.toJson(next)
        if (!list.exists() || list.readText() != text) { Store.replace(list, text.toByteArray()); changed = true }
        return changed
    }

    private fun describe(map: GameMap, places: Map<String, IntArray>): InGame {
        val left = map.place!![0] * 64
        val bottom = map.place!![1] * 64
        val links = map.links.mapNotNull { link ->
            link.target(places)?.let { (toX, toY) -> Way(intArrayOf(left + link.x, bottom + link.y, link.level), intArrayOf(toX, toY, link.toLevel)) }
        }
        return InGame(map.name, map.id, map.place!!, intArrayOf(map.squaresX, map.squaresY), intArrayOf(left + map.start[1], bottom + map.start[2], map.start[0]), links)
    }

    /** Gives each map its place in the world. One that has a place keeps it, unless something else is there now, or one that grew came right beside it. */
    private fun settle(maps: List<GameMap>, taken: (Int, Int) -> Boolean) {
        val used = HashMap<Pair<Int, Int>, GameMap>()
        fun squares(map: GameMap, x: Int, y: Int, gap: Int) = (x - gap..<x + map.squaresX + gap).flatMap { i -> (y - gap..<y + map.squaresY + gap).map { i to it } }
        val homeless = ArrayList<GameMap>()
        for (map in maps.filter { it.replaces }) {
            val (x, y) = map.from?.takeIf { it.size == 2 } ?: error("Nobody knows where ${map.name} was copied from")
            check(x >= 0 && y >= 0) { "${map.name} is larger than the world on that side" }
            for (square in squares(map, x, y, 0)) used.put(square, map)?.let { error("${it.name} and ${map.name} are from the same place in the game, and only one of them can go there") }
            map.place = intArrayOf(x, y)
        }
        for (map in maps.filter { !it.replaces }) {
            val place = map.place?.takeIf { fits(it, map.squaresX, map.squaresY) }
            if (place != null && squares(map, place[0], place[1], 0).none { (x, y) -> taken(x, y) } && squares(map, place[0], place[1], 1).none { it in used }) squares(map, place[0], place[1], 0).forEach { used[it] = map } else homeless += map
        }
        for (map in homeless) {
            // From the far end, since what comes from OSRS begins at the other
            val spot = (LAST_X - map.squaresX + 1 downTo FIRST_X).firstNotNullOfOrNull { x ->
                (LAST_Y - map.squaresY + 1 downTo FIRST_Y).firstOrNull { y -> squares(map, x, y, GAP).none { (i, j) -> taken(i, j) || i to j in used } }?.let { x to it }
            } ?: error("There is no empty place left in the world")
            map.place = intArrayOf(spot.first, spot.second)
            squares(map, spot.first, spot.second, 0).forEach { used[it] = map }
        }
    }

    private fun patch(cache: Cache, table: Table, ours: List<Part>, before: Installed, wanted: Map<String, ByteArray>): Installed {
        val work = game.work
        work.mkdirs()
        for (name in FILES) progress.copy(File(game.cache, name), File(work, name))
        val parts = ArrayList<Part>()
        val from: Long
        val to: Long
        RandomAccessFile(File(work, DATA), "rw").use { data ->
            // If nothing was added since, what is at the end is from here, and is not needed any more
            from = if (before.to > 0 && before.to == data.length() && ours.size == before.parts.size) before.from else (data.length() + SECTOR - 1) / SECTOR * SECTOR
            data.setLength(from)
            val groups = LinkedHashMap(table.groups)
            ours.forEach { groups -= it.group }
            // The land that was hidden comes back, and is hidden again below where a map still is
            for (part in ours) if (part.old != null) {
                groups[part.group] = part.old.group(Format.hash(part.name))
                entry(work, World.MAPS, part.group, HexFormat.of().parseHex(part.old.entry))
            }
            val there = groups.entries.associate { it.value.name to it.key }
            val numbers = ours.associate { it.name to it.group }
            var highest = table.highest()
            val free = ArrayDeque(ours.filter { it.name !in wanted && it.old == null }.map { it.group })
            for ((name, content) in wanted) {
                val hides = there[Format.hash(name)]
                val old = hides?.let { id -> groups.remove(id)!!.let { Old(HexFormat.of().formatHex(entry(work, World.MAPS, id)), it.crc, it.version, it.files, it.fileNames) } }
                val group = hides ?: numbers[name] ?: free.removeFirstOrNull() ?: ++highest
                check(group !in groups) { "Group $group is not free" }
                val packed = pack(content)
                val version = (table.groups[group]?.version ?: 0) + 1
                put(data, work, World.MAPS, group, packed + byteArrayOf((version shr 8).toByte(), version.toByte()))
                groups[group] = Table.Group(Format.hash(name), crc(packed), null, version, intArrayOf(0), if (table.flags and 1 != 0) intArrayOf(0) else null)
                parts += Part(name, group, crc(packed), content(content), old)
            }
            for (group in free) erase(work, World.MAPS, group)
            val sorted = groups.entries.sortedBy { it.key }.associateTo(LinkedHashMap()) { it.key to it.value }
            put(data, work, Cache.META, World.MAPS, pack(write(Table(table.format, table.revision + 1, table.flags, sorted))))
            to = data.length()
        }
        progress.say("Checking that nothing else changed")
        verify(work, cache, table, ours, parts, wanted)
        return Installed(parts = parts, from = from, to = to)
    }

    /** Reads everything back. The old parts have to be in the same sectors as before, and are not touched by what is written after them. */
    private fun verify(work: File, old: Cache, table: Table, ours: List<Part>, parts: List<Part>, wanted: Map<String, ByteArray>) {
        Cache(work).use { new ->
            val now = new.table(World.MAPS).groups
            for (part in parts) check(new.group(World.MAPS, part.group).contentEquals(wanted.getValue(part.name))) { "${part.name} was not written well" }
            val back = ours.filter { one -> one.old != null && parts.none { it.group == one.group } }
            for (one in back) {
                val old = one.old!!
                val there = now[one.group]
                check(there?.crc == old.crc && there.version == old.version && new.raw(World.MAPS, one.group)?.let { crc(it.copyOf(it.size - 2)) } == old.crc) { "${one.name} of the game did not come back" }
            }
            val kept = table.groups - (ours + parts).map { it.group }.toSet()
            check(now.size == kept.size + parts.size + back.size) { "The list of maps is not right" }
            for ((id, group) in kept) check(now[id]?.let { it.name == group.name && it.crc == group.crc && it.version == group.version } == true) { "Square $id of the game was changed" }
        }
        val a = File(old.folder, "main_file_cache.idx5").readBytes()
        val b = File(work, "main_file_cache.idx5").readBytes()
        val mine = (ours + parts).map { it.group }.toSet()
        for (id in 0..<a.size / 6) if (id !in mine) for (i in id * 6..<id * 6 + 6) check(a[i] == b[i]) { "Square $id of the game was moved" }
    }

    /** The large file last: until then the old small ones still fit it, since it only grows at its end */
    private fun replace() {
        progress.say("Putting them in place")
        for (name in FILES) progress.copy(File(game.work, name), File(game.cache, "$name.new"))
        for (name in FILES) Files.move(File(game.cache, "$name.new").toPath(), File(game.cache, name).toPath(), REPLACE_EXISTING)
        for (name in FILES) File(game.work, name).delete()
    }

    /** The server does not start if an NPC stands twice on a tile, or is not in the cache. Such a one is left out here, and stays in the map. */
    private fun List<Npc>.fit(): List<Npc> = Cache(game.cache).use { it.table(NPCS).groups }.let { known -> distinctBy { listOf(it.id, it.level, it.x, it.y) }.filter { known[it.id shr 7]?.files?.contains(it.id and 127) == true } }

    private fun spawns(maps: List<GameMap>, before: Installed): List<Int> {
        val files = LinkedHashMap<Int, List<Spawn>>()
        for (map in maps) for ((square, npcs) in map.npcs.fit().groupBy { (map.place!![0] + it.x / 64 shl 8) or (map.place!![1] + it.y / 64) })
            files[square] = npcs.map { Spawn(it.id, At(map.place!![0] * 64 + it.x, map.place!![1] * 64 + it.y, it.level), SIDES[it.direction and 7]) }
        for ((square, npcs) in files) {
            val file = File(game.spawns, "$square.json")
            check(!file.exists() || square in before.spawns) { "The server has NPCs of its own on square $square" }
            Store.replace(file, Store.JSON.toJson(npcs).toByteArray())
        }
        for (square in before.spawns) if (square !in files) File(game.spawns, "$square.json").delete()
        return files.keys.toList()
    }

    private fun erase(folder: File, index: Int, group: Int) = entry(folder, index, group, ByteArray(6))

    private fun entry(folder: File, index: Int, group: Int, data: ByteArray) = RandomAccessFile(File(folder, "main_file_cache.idx$index"), "rw").use { it.seek(group * 6L); it.write(data) }

    private fun entry(folder: File, index: Int, group: Int) = RandomAccessFile(File(folder, "main_file_cache.idx$index"), "r").use { file -> file.seek(group * 6L); ByteArray(6).also(file::readFully) }

    /** Whether objects can be read without a key */
    private fun isOpen(cache: Cache, group: Int) = try { cache.group(World.MAPS, group)?.let(Format::readObjects); true } catch (_: Exception) { false }

    private fun put(data: RandomAccessFile, folder: File, index: Int, group: Int, packed: ByteArray) {
        check(group < 65536)
        var sector = ((data.length() + SECTOR - 1) / SECTOR).toInt()
        RandomAccessFile(File(folder, "main_file_cache.idx$index"), "rw").use {
            if (it.length() < group * 6L) it.setLength(group * 6L)
            it.seek(group * 6L)
            it.write(byteArrayOf((packed.size shr 16).toByte(), (packed.size shr 8).toByte(), packed.size.toByte(), (sector shr 16).toByte(), (sector shr 8).toByte(), sector.toByte()))
        }
        data.seek(sector.toLong() * SECTOR)
        val out = ByteArrayOutputStream()
        for ((chunk, position) in (packed.indices step 512).withIndex()) {
            val length = minOf(512, packed.size - position)
            val next = if (position + length < packed.size) ++sector else 0
            out.write(byteArrayOf((group shr 8).toByte(), group.toByte(), (chunk shr 8).toByte(), chunk.toByte(), (next shr 16).toByte(), (next shr 8).toByte(), next.toByte(), index.toByte()))
            out.write(packed, position, length)
            if (length < 512) out.write(ByteArray(512 - length))
        }
        data.write(out.toByteArray())
    }

    companion object {
        private const val DATA = "main_file_cache.dat2"
        private val FILES = listOf(DATA, "main_file_cache.idx5", "main_file_cache.idx255")
        private const val SECTOR = 520

        /** How many bytes are copied when a map goes into the cache in [folder]: to where it is made, and from there to its place */
        fun size(folder: File) = FILES.sumOf { File(folder, it).length() } * 2

        /** The ground under water where there is none */
        private val NO_BED = object : Land.Bed {
            override fun underlay(x: Int, y: Int) = 0
            override fun overlay(x: Int, y: Int) = 0
            override fun shape(x: Int, y: Int) = 0
            override fun rotation(x: Int, y: Int) = 0
            override fun depth(x: Int, y: Int) = 0
        }

        private val KINDS = listOf("m", "l", "um", "ul", "n")
        /** The archive with the NPCs, 128 in each group */
        private const val NPCS = 18
        private val SIDES = listOf("NORTH", "NORTHEAST", "EAST", "SOUTHEAST", "SOUTH", "SOUTHWEST", "WEST", "NORTHWEST")

        /** A part of the world without maps in the game, and without rules of the server. See Places.kt of tools/osrs. */
        private const val FIRST_X = 66
        /** Void makes the places that are only there for a while, such as those of minigames, from 100 on. See Instances.kt of it. */
        private val LAST_X = if (About.isVoid) 97 else 120
        private const val FIRST_Y = 3
        private const val LAST_Y = 27

        /** The empty squares around a map. More than what can be seen. */
        private const val GAP = 2

        /** Whether a map of that size may be at this place */
        fun fits(place: IntArray, squaresX: Int, squaresY: Int) = place[0] in FIRST_X..LAST_X + 1 - squaresX && place[1] in FIRST_Y..LAST_Y + 1 - squaresY

        private fun content(data: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)).take(24)

        private fun crc(data: ByteArray) = CRC32().also { it.update(data) }.value.toInt()

        private fun pack(data: ByteArray): ByteArray {
            val packed = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(data) } }.toByteArray()
            return Bytes().p1(2).p4(packed.size).p4(data.size).raw(packed).array()
        }

        private fun write(table: Table): ByteArray = Bytes().apply {
            fun id(value: Int) { if (table.format < 7 || value < 32768) p2(value) else p4(value or Int.MIN_VALUE) }
            fun steps(ids: Iterable<Int>) { var last = 0; ids.forEach { id(it - last); last = it } }
            check(table.flags and 1.inv() == 0) { "The list of maps has something that is not known" }
            p1(table.format)
            if (table.format >= 6) p4(table.revision)
            p1(table.flags)
            id(table.groups.size)
            steps(table.groups.keys)
            val groups = table.groups.values
            if (table.flags and 1 != 0) groups.forEach { p4(it.name) }
            groups.forEach { p4(it.crc) }
            groups.forEach { p4(it.version) }
            groups.forEach { id(it.files.size) }
            groups.forEach { steps(it.files.asIterable()) }
            if (table.flags and 1 != 0) groups.forEach { group -> group.fileNames!!.forEach { p4(it) } }
        }.array()
    }
}
