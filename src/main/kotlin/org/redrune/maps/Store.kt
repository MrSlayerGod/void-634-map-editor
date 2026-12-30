package org.redrune.maps

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Keeps each map in one file, which is a zip with its squares as the game has them. Before a map is changed, and now and then while it
 * is, a copy goes to the folder with the backups. Maps that are deleted go to a folder too. Pieces and lists of objects are in [shared],
 * for the maps of all caches.
 */
class Store(private val folder: File, private val water: Water, private val shared: File = folder) {

    /** What a file has besides the ground and the objects */
    private class Info(
        val name: String, val squaresX: Int, val squaresY: Int, val start: IntArray, val npcs: List<Npc>, val links: List<Link>, val lamps: List<Lamp>?, val sky: Sky, val inGame: Boolean, val place: IntArray?, val from: IntArray?, val replaces: Boolean,
    )

    class Entry(val id: String, val name: String, val squaresX: Int, val squaresY: Int, val inGame: Boolean, val place: IntArray?, val changed: Long)

    private val backups = File(folder, "backups")

    fun file(id: String): File {
        require(id.matches(NAME)) { "This is not the name of a map" }
        return File(folder, "$id.map")
    }

    fun list(): List<Entry> = folder.listFiles { file -> file.name.endsWith(".map") }.orEmpty().mapNotNull { file ->
        try {
            val info = info(file.readBytes())
            Entry(file.name.removeSuffix(".map"), info.name, info.squaresX, info.squaresY, info.inGame, info.place, file.lastModified())
        } catch (_: Exception) {
            null // It is no map. It stays where it is.
        }
    }.sortedByDescending { it.changed }

    fun create(name: String, squaresX: Int, squaresY: Int): GameMap {
        require(squaresX in 1..GameMap.LARGEST && squaresY in 1..GameMap.LARGEST) { "A map can have up to ${GameMap.LARGEST} by ${GameMap.LARGEST} squares" }
        return GameMap(free(name), name.trim().ifEmpty { "My map" }.take(60), squaresX, squaresY, water)
    }

    /** A name that no other map has, so that they can be told apart */
    fun unlike(name: String): String {
        val taken = list().map { it.name }.toSet()
        val plain = name.trim().ifEmpty { "My map" }.take(54)
        return generateSequence(1) { it + 1 }.map { if (it == 1) plain else "$plain $it" }.first { it !in taken }
    }

    private fun free(name: String): String {
        val plain = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifEmpty { "map" }
        return generateSequence(1) { it + 1 }.map { if (it == 1) plain else "$plain-$it" }.first { !file(it).exists() }
    }

    fun load(id: String) = read(id, file(id).readBytes())

    fun read(id: String, data: ByteArray): GameMap {
        fun damaged(): Nothing = throw IllegalArgumentException("This map is damaged. A part of its file is missing")
        val files = try { unzip(data) } catch (_: java.io.IOException) { damaged() }
        val info = info(data)
        val map = GameMap(id, info.name, info.squaresX, info.squaresY, water)
        for (x in 0..<map.squaresX) for (y in 0..<map.squaresY) {
            val ground = Format.readGround(files["m${x}_$y"] ?: damaged()) { _, _ -> 0 }
            map.tiles.copy(ground.tiles, 0, 0, x * 64, y * 64, 64, 64)
            Format.readObjects(files["l${x}_$y"] ?: damaged()).forEach { map.add(it, x * 64, y * 64) }
        }
        map.npcs += info.npcs
        map.links += info.links
        map.lamps += info.lamps.orEmpty() // files from before there were lamps have none
        map.sky = info.sky
        map.start = info.start
        map.inGame = info.inGame
        map.place = info.place
        map.from = info.from
        map.replaces = info.replaces
        return map
    }

    fun write(map: GameMap, progress: Progress = Progress()): ByteArray {
        progress.begin(map.squaresX * map.squaresY.toLong())
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, data: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry() }
            put(INFO, JSON.toJson(Info(map.name, map.squaresX, map.squaresY, map.start, map.npcs, map.links, map.lamps, map.sky, map.inGame, map.place, map.from, map.replaces)).toByteArray())
            for (x in 0..<map.squaresX) for (y in 0..<map.squaresY) {
                val (ground, objects) = map.square(x, y)
                put("m${x}_$y", ground)
                put("l${x}_$y", objects)
                progress.did(1)
            }
        }
        return out.toByteArray()
    }

    fun save(map: GameMap, progress: Progress = Progress()) {
        val data = map.lock.readLock().run { lock(); try { write(map, progress) } finally { unlock() } }
        replace(file(map.id), data)
    }

    /** Copies the file of a map as it is now, unless the last copy is the same */
    fun backup(id: String) {
        val file = file(id)
        if (!file.exists()) return
        val copies = copies(id)
        val data = file.readBytes()
        if (copies.firstOrNull()?.readBytes()?.contentEquals(data) == true) return
        File(backups, id).mkdirs()
        // Two in the same second may not take the place of each other
        val free = generateSequence(LocalDateTime.now()) { it.plusSeconds(1) }.map { File(File(backups, id), it.format(TIME) + ".map") }.first { !it.exists() }
        replace(free, data)
        copies.drop(KEPT - 1).forEach { it.delete() }
    }

    fun copies(id: String): List<File> { file(id); return File(backups, id).listFiles { file -> file.name.endsWith(".map") }.orEmpty().sortedByDescending { it.name } }

    fun copy(id: String, time: String) = copies(id).firstOrNull { it.name == "$time.map" }?.readBytes() ?: error("There is no such copy")

    /** Pieces of maps that are kept to be used again, as the page made them */
    fun pieces(): List<String> = File(shared, "pieces").listFiles { file -> file.name.endsWith(".json") }.orEmpty().map { it.name.removeSuffix(".json") }.sorted()

    fun piece(name: String) = pieceFile(name).readBytes()

    /** @return the name that it has now: a file cannot have every one */
    fun keepPiece(name: String, data: ByteArray): String {
        val free = generateSequence(1) { it + 1 }.map { pieceFile(if (it == 1) name else "$name $it") }.first { !it.exists() }
        replace(free, data)
        return free.name.removeSuffix(".json")
    }

    fun deletePiece(name: String) { pieceFile(name).delete() }

    private fun pieceFile(name: String): File {
        val plain = name.filter { it.isLetterOrDigit() || it in " -_'" }.trim().take(50)
        require(plain.isNotEmpty()) { "The name needs a letter" }
        return File(File(shared, "pieces"), "$plain.json")
    }

    /** Objects that the owner put together to find them again, each with its number and its shape */
    class Objects(val name: String, val objects: List<IntArray>)

    private val lists = File(shared, "lists.json")

    fun lists(): List<Objects> = if (lists.exists()) lists.reader().use { JSON.fromJson(it, Array<Objects>::class.java) }.toList() else emptyList()

    fun keepLists(all: List<Objects>) {
        require(all.size <= 100 && all.all { list -> list.name.isNotBlank() && list.name.length <= 40 && list.objects.size <= 2000 && list.objects.all { it.size == 2 } }) { "These lists are too long" }
        require(all.distinctBy { it.name.lowercase() }.size == all.size) { "There is a list with this name already" }
        replace(lists, JSON.toJson(all).toByteArray())
    }

    /** Puts a map aside. Its file is still in the folder "deleted". */
    fun delete(id: String) {
        val gone = File(folder, "deleted").also { it.mkdirs() }
        Files.move(file(id).toPath(), File(gone, "$id ${LocalDateTime.now().format(TIME)}.map").toPath())
    }

    private fun info(data: ByteArray): Info = JSON.fromJson((unzip(data, INFO)[INFO] ?: error("This is not a map")).toString(Charsets.UTF_8), Info::class.java).also {
        require(it.squaresX in 1..GameMap.LARGEST && it.squaresY in 1..GameMap.LARGEST) { "This map has no size" }
    }

    private fun unzip(data: ByteArray, only: String? = null): Map<String, ByteArray> {
        val files = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(data)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (only != null && entry.name != only) continue
                files[entry.name] = zip.readNBytes(LARGEST_FILE)
                if (only != null) break
            }
        }
        return files
    }

    companion object {
        private const val INFO = "map.json"
        private const val KEPT = 30
        private const val LARGEST_FILE = 16 shl 20
        private val NAME = Regex("[a-z0-9][a-z0-9-]{0,50}")
        private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss")
        val JSON: Gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

        /** Never leaves half a file behind */
        fun replace(file: File, data: ByteArray) {
            file.parentFile.mkdirs()
            val next = File(file.parentFile, file.name + ".new")
            next.writeBytes(data)
            Files.move(next.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        }
    }
}
