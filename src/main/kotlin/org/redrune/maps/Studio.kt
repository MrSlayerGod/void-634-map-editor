package org.redrune.maps

import org.redrune.osrs.Cache
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/** The maps that are open, and what the game has to show them with */
class Studio(val game: Folders, private val serverRuns: () -> Boolean) : Closeable {

    /** Lets go of the files of the game while they are replaced */
    private val files = ReentrantReadWriteLock()

    private var scenes = open()
    private var cache = Cache(game.source)
    private var world = world()

    private var catalog = Catalog(game.source, game.keys, { scenes }, game.kept)
    val progress get() = catalog.progress
    val all by lazy { files.read { catalog.load() } }

    private val water by lazy { Water(files.read { catalog.floors.second }.filter { it.water }.mapTo(HashSet()) { it.id + 1 }) }
    val store by lazy { Store(game.maps, water, game.shared) }

    /** See [World.isLocked] */
    val isLocked by lazy { files.read { world.isLocked() } }

    private val maps = ConcurrentHashMap<String, GameMap>()
    private val saved = ConcurrentHashMap<String, Int>()
    private val copied = ConcurrentHashMap<String, Long>()
    private val saving = ConcurrentHashMap<String, Progress>()

    /** What goes on while maps are put into the game */
    @Volatile var installing: Progress? = null
        private set

    /** Maps that need no copy when they are opened: the page has yet to fill them, or they come from a copy */
    private val fresh = ConcurrentHashMap.newKeySet<String>()
    private val saver = Executors.newSingleThreadScheduledExecutor { Thread(it, "saver").apply { isDaemon = true } }

    init {
        saver.scheduleWithFixedDelay({ try { saveAll() } catch (e: Exception) { e.printStackTrace() } }, 1, 1, TimeUnit.SECONDS)
    }

    private fun open() = Scenes(game.source, (Runtime.getRuntime().availableProcessors() / 3).coerceIn(2, 5))

    private fun world() = World(cache, game.keys, Scene.hills()::applyAsInt)

    fun <T> scene(task: (Scene) -> T): T = files.read { scenes.run(task) }

    fun picture() = files.read { catalog.worldPicture() }

    /** An older version of a map */
    fun picture(id: String, time: String) = files.read { catalog.picture(store.read(id, store.copy(id, time)).tiles) }

    fun picture(map: GameMap) = files.read { map.lock.read { catalog.picture(map.tiles) } }

    fun map(id: String): GameMap = maps.computeIfAbsent(id) { store.load(id).also { if (!fresh.remove(id)) store.backup(id); saved[id] = it.changes; copied[id] = System.currentTimeMillis() } }

    /** A map that somebody goes to work on. The one that they had before is kept, unless it is as new. */
    @Synchronized
    fun begin(id: String): GameMap {
        val open = maps.containsKey(id)
        val map = map(id)
        if (open) { saveAll(); store.backup(id); copied[id] = System.currentTimeMillis() }
        return map
    }

    fun create(name: String, squaresX: Int, squaresY: Int, template: String, fromX: Int, fromY: Int): GameMap {
        val map = store.create(name, squaresX, squaresY)
        map.from = if (template == "copy") intArrayOf(fromX, fromY) else IntArray(0)
        if (template == "copy") files.read { copy(map, fromX, fromY) } else Templates.fill(map, template)
        store.save(map)
        fresh += map.id
        return map
    }

    /** Takes whole squares of the world */
    private fun copy(map: GameMap, fromX: Int, fromY: Int) {
        for (x in 0..<map.squaresX) for (y in 0..<map.squaresY) {
            copy(map, x, y, world.read(fromX + x, fromY + y) ?: continue)
        }
        map.sky = Sky.read(world.read(fromX, fromY)?.rest ?: ByteArray(0))
    }

    private fun copy(map: GameMap, x: Int, y: Int, square: World.Square) {
        map.tiles.copy(square.tiles, 0, 0, x * 64, y * 64, 64, 64)
        // The lowest steps cannot be written: a height of 1 means 0
        for (level in 0..<Tiles.LEVELS) for (i in 0..<64) for (j in 0..<64) map.tiles.at(level, x * 64 + i, y * 64 + j).let { if (map.tiles.height[it].toInt() == 1) map.tiles.height[it] = 2 }
        square.objects.forEach { map.add(it, x * 64, y * 64) }
        map.lamps += lamps(Rest.read(square.rest), x, y)
    }

    /**
     * Where in the world a map was copied from. Older maps do not say it, so their squares are looked for there once: nearly all tiles have to be
     * the same, and in one place only.
     *
     * @return the square under its south west corner, or null if it was made here
     */
    @Synchronized
    fun origin(map: GameMap): Pair<Int, Int>? {
        val from = map.from ?: (find(map)?.let { intArrayOf(it.first, it.second) } ?: IntArray(0)).also { map.from = it; map.changes++ }
        return if (from.size == 2) from[0] to from[1] else null
    }

    private fun find(map: GameMap): Pair<Int, Int>? = files.read {
        map.lock.read {
            val some = (0..<4096).filter { it % 61 == 0 }.map { it / 64 to it % 64 }
            for (x in 0..<map.squaresX) for (y in 0..<map.squaresY) {
                fun same(tiles: Tiles, list: List<Pair<Int, Int>>) = list.count { (i, j) ->
                    val a = map.tiles.at(0, x * 64 + i, y * 64 + j)
                    val b = tiles.at(0, i, j)
                    map.tiles.underlay[a] == tiles.underlay[b] && map.tiles.overlay[a] == tiles.overlay[b] && Math.abs(map.tiles.height[a] - tiles.height[b]) < 2
                } >= list.size * 0.9
                // Flat land of one kind is the same everywhere
                if (some.map { (i, j) -> map.tiles.at(0, x * 64 + i, y * 64 + j).let { Triple(map.tiles.underlay[it], map.tiles.overlay[it], map.tiles.height[it]) } }.distinct().size < 12) continue
                val found = world.squares.filter { (i, j) -> world.ground(i, j)?.let { same(it, some) && same(it, ALL) } == true }
                if (found.size == 1) return@read found[0].first - x to found[0].second - y
            }
            null
        }
    }

    /** The square of the world that would come first in a new row at a side, or null if there is nothing or if nobody knows where the map is from */
    fun beside(map: GameMap, side: Side): Pair<Int, Int>? {
        val (x, y) = origin(map) ?: return null
        val at = when (side) {
            Side.WEST -> x - 1 to y
            Side.EAST -> x + map.squaresX to y
            Side.SOUTH -> x to y - 1
            Side.NORTH -> x to y + map.squaresY
        }
        return at.takeIf { row(map, side, it).any { (i, j) -> world.exists(i, j) } }
    }

    private fun row(map: GameMap, side: Side, at: Pair<Int, Int>) =
        if (side == Side.WEST || side == Side.EAST) (0..<map.squaresY).map { at.first to at.second + it } else (0..<map.squaresX).map { at.first + it to at.second }

    private fun lamps(rest: Rest, x: Int, y: Int) = rest.lamps.filter { it.reach <= Lamp.FARTHEST && it.level < Tiles.LEVELS && it.x < 64 * Lamp.TILE && it.y < 64 * Lamp.TILE }
        .map { it.copy(x = it.x + x * 64 * Lamp.TILE, y = it.y + y * 64 * Lamp.TILE) }

    /** The lamps of some squares of the world */
    fun lamps(squareX: Int, squareY: Int, squaresX: Int, squaresY: Int): List<Lamp> {
        require(squaresX in 1..8 && squaresY in 1..8) { "That is too much of the world at once" }
        return files.read { (0..<squaresX).flatMap { x -> (0..<squaresY).flatMap { y -> world.square(squareX + x, squareY + y)?.let { lamps(Rest.read(it.rest), x, y) }.orEmpty() } } }
    }

    /** The light of a square of the world */
    fun sky(squareX: Int, squareY: Int) = files.read { Sky.read(world.square(squareX, squareY)?.rest ?: ByteArray(0)) }

    /** A piece of a map, or of the world if [id] is "world", as triangles */
    fun chunk(id: String, x: Int, y: Int): ByteArray {
        if (id == WORLD) return files.read { scenes.run { it.chunk(world, x, y) } }
        val map = map(id)
        return files.read { scenes.run { scene -> map.lock.read { scene.chunk(map, x, y) } } }
    }

    /** Looks at a map, or at the world if [id] is "world", while nobody changes it */
    fun <T> read(id: String, task: (Land) -> T): T {
        if (id == WORLD) return files.read { task(world) }
        val map = map(id)
        return files.read { map.lock.read { task(map) } }
    }

    /**
     * Changes a map for an agent, and remembers it for a page that shows the map. New objects have the number 0 and get their own here: an odd one, since
     * the page gives even ones. Nothing can be closed or resized in the meantime.
     *
     * @param plan says what to change, from the map as it is now
     */
    @Synchronized
    fun change(id: String, plan: (GameMap) -> Change): Change {
        val map = map(id)
        return files.read {
            map.lock.write {
                val change = plan(map)
                var number = map.highest + 1 or 1
                change.add?.let { list -> for (i in list.indices step 7) if (list[i] == 0) { list[i] = number; number += 2 } }
                map.stepped(GameMap.Step(change, edit(map, change)))
                change
            }
        }
    }

    /** What agents did to a map after a number of steps, or null if that is too long ago to know */
    fun steps(map: GameMap, since: Int): Pair<Int, List<GameMap.Step>?> = map.lock.read {
        val missed = map.stepped - since
        map.stepped to if (missed in 0..map.steps.size) map.steps.takeLast(missed) else null
    }

    /** Some squares of a map, or of the world */
    private class Area(val land: Land, val lock: java.util.concurrent.locks.ReentrantReadWriteLock?, val squareX: Int, val squareY: Int, val squaresX: Int, val squaresY: Int) {
        fun <T> read(task: () -> T) = if (lock == null) task() else lock.read(task)
    }

    private fun area(map: GameMap) = Area(map, map.lock, 0, 0, map.squaresX, map.squaresY)

    private fun area(x: Int, y: Int, w: Int, h: Int): Area {
        require(x in 0..199 && y in 0..255 && w in 1..8 && h in 1..8) { "That is too much of the world at once" }
        return Area(world, null, x, y, w, h)
    }

    /** What the small map of the game shows to a player on a floor, 4 dots for each tile */
    fun plan(map: GameMap, level: Int) = plan({ area(map) }, level)
    fun plan(x: Int, y: Int, w: Int, h: Int, level: Int) = plan({ area(x, y, w, h) }, level)

    private fun plan(what: () -> Area, level: Int): ByteArray {
        require(level in 0..<Tiles.LEVELS) { "There is no floor $level" }
        val size = files.read(what)
        val wide = size.squaresX * GameMap.CHUNKS
        val long = size.squaresY * GameMap.CHUNKS
        val side = Scene.CHUNK * DOTS
        val image = java.awt.image.BufferedImage(wide * side, long * side, java.awt.image.BufferedImage.TYPE_INT_RGB)
        java.util.stream.IntStream.range(0, wide * long).parallel().forEach { i ->
            val x = i / long
            val y = i % long
            // The world is another one after maps were put into it
            val dots = files.read { what().let { area -> scenes.run { scene -> area.read { scene.plan(area.land, area.squareX * GameMap.CHUNKS + x, area.squareY * GameMap.CHUNKS + y, level) } } } }
            synchronized(image) { image.setRGB(x * side, (long - 1 - y) * side, side, side, dots, 0, side) }
        }
        return png(image)
    }

    /** A piece of the world map window of the game, see [Scene.worldMap] */
    fun worldMap(area: Int, x: Int, y: Int, tiles: Int, dots: Int, names: Boolean): ByteArray {
        require(dots in listOf(1, 2, 3, 4, 8) && tiles in 1..512 && tiles * dots <= 512 && x in 0..16384 && y in 0..16384) { "That is too much of the world at once" }
        val side = tiles * dots
        val image = java.awt.image.BufferedImage(side, side, java.awt.image.BufferedImage.TYPE_INT_RGB)
        image.setRGB(0, 0, side, side, scene { it.worldMap(area, x, y, tiles, dots, names) }, 0, side)
        return png(image)
    }

    /** The signs on that map, such as the one of a bank: the tile of each and the number of its picture */
    /** Some pieces of such a picture above each other, after they were changed */
    fun plan(map: GameMap, level: Int, pieces: List<Pair<Int, Int>>): ByteArray {
        require(level in 0..<Tiles.LEVELS) { "There is no floor $level" }
        require(pieces.isNotEmpty() && pieces.size <= MOST_PIECES && pieces.all { (x, y) -> x in 0..<map.squaresX * GameMap.CHUNKS && y in 0..<map.squaresY * GameMap.CHUNKS }) { "There are no such pieces" }
        val side = Scene.CHUNK * DOTS
        val image = java.awt.image.BufferedImage(side, side * pieces.size, java.awt.image.BufferedImage.TYPE_INT_RGB)
        pieces.forEachIndexed { i, (x, y) ->
            val dots = files.read { scenes.run { scene -> map.lock.read { scene.plan(map, x, y, level) } } }
            image.setRGB(0, i * side, side, side, dots, 0, side)
        }
        return png(image)
    }

    fun signs(map: GameMap, level: Int) = files.read { signs(area(map), level) }
    fun signs(x: Int, y: Int, w: Int, h: Int, level: Int) = files.read { signs(area(x, y, w, h), level) }

    private fun signs(area: Area, level: Int): List<IntArray> {
        val fromX = area.squareX * Format.SIZE
        val fromY = area.squareY * Format.SIZE
        val objects = area.read {
            area.land.objects(fromX, fromY, fromX + area.squaresX * Format.SIZE - 1, fromY + area.squaresY * Format.SIZE - 1).filter { it.level >= level && area.land.isSeenFrom(level, it.level, it.x, it.y) }
        }
        return scenes.run { scene ->
            val signs = objects.map { it.id }.distinct().associateWith { id -> scene.signOf(id).takeIf { it >= 0 && scene.sign(it) != null } }
            objects.mapNotNull { one -> signs[one.id]?.let { listOf(one.x - fromX, one.y - fromY, it) } }.distinct().map { it.toIntArray() }
        }
    }

    /** Whether the small map shows a tile of a level to a player on another one. See Static696.isTileVisibleFrom of the client. */
    private fun Land.isSeenFrom(player: Int, level: Int, x: Int, y: Int): Boolean {
        val own = flags(level, x, y)
        return when {
            flags(0, x, y) and 2 != 0 -> true
            own and 16 != 0 -> false
            own and 8 != 0 -> player == 0
            else -> player == if (level > 0 && flags(1, x, y) and 2 != 0) level - 1 else level
        }
    }

    fun sign(id: Int): ByteArray? = scene { it.sign(id) }?.let(::png)

    /** A picture of the client's small map, such as the dot of an NPC */
    fun mark(name: String, number: Int): ByteArray? = scene { it.mark(name, number) }?.let(::png)

    private fun png(sign: Scene.Sign) =
        png(java.awt.image.BufferedImage(sign.width, sign.height, java.awt.image.BufferedImage.TYPE_INT_ARGB).also { it.setRGB(0, 0, sign.width, sign.height, sign.dots, 0, sign.width) })

    private fun png(image: java.awt.image.BufferedImage) = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(image, "png", it) }.toByteArray()

    /** The tiles and the objects of a map, see the page for the format */
    fun land(map: GameMap): ByteArray = map.lock.read { write(map.tiles, map.placed) }

    /** The same for some squares of the world */
    fun land(squareX: Int, squareY: Int, squaresX: Int, squaresY: Int): ByteArray {
        require(squaresX in 1..8 && squaresY in 1..8) { "That is too much of the world at once" }
        val tiles = Tiles(squaresX * 64, squaresY * 64)
        val objects = ArrayList<Land.Placed>()
        files.read {
            for (x in 0..<squaresX) for (y in 0..<squaresY) {
                val square = (if (squareX + x < 0 || squareY + y < 0) null else world.square(squareX + x, squareY + y)) ?: continue
                tiles.copy(square.tiles, 0, 0, x * 64, y * 64, 64, 64)
                square.objects.forEachIndexed { i, one -> objects += Land.Placed(World.number(squareX + x, squareY + y, i), one.id, one.shape, one.rotation, one.level, x * 64 + one.x, y * 64 + one.y) }
            }
        }
        return write(tiles, objects)
    }

    private fun write(tiles: Tiles, objects: Collection<Land.Placed>): ByteArray {
        val count = Tiles.LEVELS * tiles.area
        val out = ByteBuffer.allocate(12 + count * 8 + objects.size * 28).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(tiles.width).putInt(tiles.length).putInt(objects.size)
        for (floors in listOf(tiles.underlay, tiles.overlay, tiles.height)) floors.forEach { out.putShort(it) }
        out.put(tiles.form).put(tiles.flags)
        for (one in objects) out.putInt(one.number).putInt(one.id).putInt(one.shape).putInt(one.rotation).putInt(one.level).putInt(one.x).putInt(one.y)
        return out.array()
    }

    /**
     * Changes a map. All of it is checked before any of it is done.
     *
     * @return the pieces that look different now
     */
    fun edit(map: GameMap, change: Change): Set<Int> = map.lock.write {
        val tiles = map.tiles
        val dirty = HashSet<Int>()
        change.tiles?.let { list ->
            require(list.size % 6 == 0) { "A tile has six numbers" }
            for (i in list.indices step 6) {
                require(list[i] in 0..<Tiles.LEVELS * tiles.area && list[i + 1] in 0..32767 && list[i + 2] in 0..32767 && list[i + 3] in 0..47 && list[i + 4] in 0..31 && list[i + 5] in 0..255 && list[i + 5] != 1) { "This is no tile: ${list.slice(i..<i + 6)}" }
            }
        }
        change.add?.let { require(it.size % 7 == 0) { "An object has seven numbers" } }
        change.npcs?.forEach { require(tiles.has(it.x, it.y) && it.level in 0..3 && it.direction in 0..7 && it.id >= 0) { "This NPC is not on the map" } }
        change.links?.forEach { require(tiles.has(it.x, it.y) && it.level in 0..3 && it.toLevel in 0..3 && it.toX in 0..16383 && it.toY in 0..16383) { "This link is not on the map" } }
        change.lamps?.let { list -> require(list.size <= MOST_LAMPS) { "There are too many lamps" }; list.forEach { it.check(tiles.width, tiles.length) } }
        change.start?.let { require(it.size == 3 && it[0] in 0..3 && tiles.has(it[1], it[2])) { "The start is not on the map" } }
        require(change.replaces != true || map.from?.size == 2) { "This map was not copied from a place in the game" }

        change.tiles?.let { list ->
            for (i in list.indices step 6) {
                val tile = list[i]
                val x = tile % tiles.area / tiles.length
                val y = tile % tiles.length
                val shore = tile < tiles.area && (map.isWater(list[i + 2]) || map.isWater(tiles.overlay[tile].toInt())) && (list[i + 2] != tiles.overlay[tile].toInt() || list[i + 3] != tiles.form[tile].toInt())
                tiles.underlay[tile] = list[i + 1].toShort()
                tiles.overlay[tile] = list[i + 2].toShort()
                tiles.form[tile] = list[i + 3].toByte()
                tiles.flags[tile] = list[i + 4].toByte()
                tiles.height[tile] = list[i + 5].toShort()
                map.around(x, y, if (shore) Water.REACH else NEAR, dirty, SHADE)
            }
        }
        change.remove?.forEach { number -> map.remove(number)?.let { map.around(it.x, it.y, NEAR, dirty, SHADE) } }
        change.add?.let { list ->
            for (i in list.indices step 7) {
                val one = Land.Placed(list[i], list[i + 1], list[i + 2], list[i + 3], list[i + 4], list[i + 5], list[i + 6])
                map.get(one.number)?.let { map.around(it.x, it.y, NEAR, dirty, SHADE) }
                map.add(one)
                map.around(one.x, one.y, NEAR, dirty, SHADE)
            }
        }
        change.npcs?.let { map.npcs.clear(); map.npcs += it }
        change.links?.let { map.links.clear(); map.links += it }
        change.lamps?.let { map.lamps.clear(); map.lamps += it }
        change.sky?.let {
            val before = map.sun(0, 0)
            map.sky = it
            if (!before.contentEquals(map.sun(0, 0))) map.everywhere(dirty) // all shadows fall another way
        }
        change.start?.let { map.start = it }
        change.replaces?.let { map.replaces = it }
        change.name?.let { map.name = it.trim().take(60).ifEmpty { map.name } }
        map.changes++
        dirty
    }

    /** What the page sends when something was changed. Only what is there is changed. A tile is its number, underlay, overlay, form, flags and height. */
    class Change(
        val tiles: IntArray? = null, val add: IntArray? = null, val remove: IntArray? = null, val npcs: List<Npc>? = null,
        val links: List<Link>? = null, val lamps: List<Lamp>? = null, val sky: Sky? = null, val start: IntArray? = null, val name: String? = null, val replaces: Boolean? = null,
    )

    @Synchronized
    fun saveAll() {
        for ((id, map) in maps) {
            val changes = map.changes
            if (saved[id] == changes) continue
            if (System.currentTimeMillis() - (copied[id] ?: 0) > COPY_EVERY) { store.backup(id); copied[id] = System.currentTimeMillis() }
            val progress = Progress().also { saving[id] = it }
            try { store.save(map, progress) } finally { saving.remove(id) }
            saved[id] = changes
        }
    }

    fun isSaved(map: GameMap) = saved[map.id] == map.changes

    /** How much of a map is written, while it is being saved */
    fun partSaved(map: GameMap) = saving[map.id]?.part ?: 0.0

    /** A map as a file for something else: "map" for this editor, "pack" as RSPSi saves it, or "zip" with two files for each square */
    fun export(id: String, kind: String): Pair<String, ByteArray> {
        val map = map(id)
        saveAll()
        return when (kind) {
            "map" -> "$id.map" to store.file(id).readBytes()
            "pack" -> "$id.pack" to map.lock.read { MapFiles.pack(map) }
            "zip" -> "$id-files.zip" to map.lock.read { MapFiles.separate(map) }
            else -> throw IllegalArgumentException("There is no such kind of file")
        }
    }

    /** Closes a map after saving it */
    @Synchronized
    fun close(id: String) { saveAll(); maps.remove(id); saved.remove(id) }

    /**
     * Gives a map more squares on one side, or takes them away there. How it was before is kept as an older version.
     *
     * @param at the first square of the world to put there, or null for new ground
     */
    @Synchronized
    fun resize(id: String, side: Side, by: Int, at: Pair<Int, Int>? = null): GameMap {
        val before = map(id)
        val row = if (at == null || by < 0) emptyList() else row(before, side, at)
        require(at == null || row.any { (x, y) -> world.exists(x, y) }) { "There is no land at this place in the game" }
        saveAll()
        store.backup(id)
        copied[id] = System.currentTimeMillis()
        val map = before.lock.read { before.resized(side, by) }
        // Where the game has nothing the new ground stays
        files.read {
            row.forEachIndexed { i, (squareX, squareY) ->
                val x = when (side) { Side.WEST -> 0; Side.EAST -> map.squaresX - 1; else -> i }
                val y = when (side) { Side.SOUTH -> 0; Side.NORTH -> map.squaresY - 1; else -> i }
                world.read(squareX, squareY)?.let { copy(map, x, y, it) }
            }
        }
        maps[id] = map
        saveAll()
        return map
    }

    @Synchronized
    fun restore(id: String, time: String) {
        val data = store.copy(id, time)
        store.read(id, data) // It has to be whole
        close(id)
        store.backup(id)
        Store.replace(store.file(id), data)
        fresh += id // there is a copy of it already
    }

    @Synchronized
    fun import(name: String, data: ByteArray): String {
        val given = store.read("import", data)
        val map = store.create(store.unlike(given.name.ifEmpty { name }), given.squaresX, given.squaresY)
        // In the game it would be at the place of the map it was made from
        val copy = store.read(map.id, data).also { it.name = map.name; it.inGame = false; it.place = null; it.replaces = false }
        // Ways inside the map have its old name in them
        copy.links.replaceAll { if (it.map == WORLD) it else it.copy(map = map.id) }
        store.save(copy)
        return map.id
    }

    /** What became of files of another editor, with how much of them this cache does not have */
    class Opened(val id: String, val objects: Int, val floors: Int, val hills: Boolean)

    /** Makes a map of files that another editor saved */
    @Synchronized
    fun open(files: List<MapFiles.Given>): Opened {
        val found = MapFiles.open(files, Scene.hills()::applyAsInt)
        val map = store.create(store.unlike(found.name), found.squaresX, found.squaresY).also { it.from = IntArray(0) }
        val (soft, hard) = this.files.read { catalog.floors }.let { (under, over) -> under.mapTo(hashSetOf(0)) { it.id + 1 } to over.mapTo(hashSetOf(0)) { it.id + 1 } }
        val known = this.files.read { catalog.objects(cache) }
        var objects = 0
        var floors = 0
        for (square in found.squares) {
            val tiles = square.ground.tiles
            for (i in tiles.underlay.indices) {
                if (tiles.underlay[i].toInt() and 0xffff !in soft) { tiles.underlay[i] = 0; floors++ }
                if (tiles.overlay[i].toInt() and 0xffff !in hard) { tiles.overlay[i] = 0; tiles.form[i] = 0; floors++ }
            }
            map.tiles.copy(tiles, 0, 0, square.x * 64, square.y * 64, 64, 64)
            for (one in square.objects) if (one.id in known) map.add(one, square.x * 64, square.y * 64) else objects++
            if (square.ground.rest.isEmpty()) continue
            val rest = Rest.read(square.ground.rest)
            if (square === found.squares.first()) map.sky = rest.sky
            map.lamps += lamps(rest, square.x, square.y)
        }
        store.save(map)
        fresh += map.id
        return Opened(map.id, objects, floors, found.hills)
    }

    /**
     * Puts the maps that are meant to be in the game into it, if the server does not run. If this is not the cache of the server, they go
     * into a copy of it.
     *
     * @return "done", or "waiting" if they go in when the server starts the next time
     */
    @Synchronized
    fun install(): String {
        saveAll()
        if (serverRuns()) return "waiting"
        val wanted = store.list().filter { it.inGame }.map { map(it.id) }.sortedBy { it.id }
        val places = wanted.map { it.place?.toList() }
        if (!game.isServer && wanted.isEmpty() && !game.cache.exists()) return "done"
        var closed = false
        val progress = Progress().also { installing = it }
        try {
            val all = if (game.needsCopy()) Folders.files(game.source).sumOf { it.length() } else 0
            progress.begin(all + Installer.size(if (all > 0) game.source else game.cache))
            game.copy(progress)
            val things = if (About.isVoid) this.all.things.associateBy { it.id } else emptyMap() // before the files are let go
            Installer(game, store, progress) { things[it] }.apply(wanted) {
                if (!game.isServer) return@apply // what is open here is not what is replaced
                files.writeLock().lock()
                closed = true
                scenes.close()
                cache.close()
            }
        } finally {
            installing = null
            if (closed) {
                scenes = open()
                cache = Cache(game.source)
                world = world()
                files.writeLock().unlock()
            }
        }
        wanted.forEachIndexed { i, map -> if (map.place?.toList() != places[i]) map.changes++ }
        saveAll()
        // What is saved from now on is not in the game yet
        java.io.File(game.maps, "in-game.json").setLastModified(System.currentTimeMillis() + 1000)
        return "done"
    }

    /** Whether a map in the game is not the same as the one here */
    fun isWaiting(entry: Store.Entry): Boolean {
        val file = java.io.File(game.maps, "in-game.json")
        val there = Installer(game, store).installed().maps.any { it.id == entry.id }
        return if (entry.inGame) !there || entry.changed > file.lastModified() else there
    }

    override fun close() {
        saveAll()
        saver.shutdownNow()
        scenes.close()
        cache.close()
    }

    companion object {
        const val WORLD = "world"

        private val ALL = (0..<4096).map { it / 64 to it % 64 }

        /** How far a change can be seen: floors run into each other over 5 tiles, and large objects lie on the ground under them */
        private const val NEAR = 7
        /** How far shadows fall from what makes them with the client's own sun, for three floors and a tree on them */
        private const val SHADE = 10

        private const val MOST_PIECES = 64
        private const val MOST_LAMPS = 5000

        /** For each tile on the small map */
        private const val DOTS = 4

        private const val COPY_EVERY = 10 * 60 * 1000L
    }
}
