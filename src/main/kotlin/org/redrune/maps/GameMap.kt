package org.redrune.maps

import java.util.concurrent.locks.ReentrantReadWriteLock

/** An NPC of a map. It looks to one of 8 sides, with 0 as north and 2 as east. */
data class Npc(val id: Int, val level: Int, val x: Int, val y: Int, val direction: Int)

/** A tile that takes players to another one. The other is on the map with the id [map], or in the world if that is "world". */
data class Link(val level: Int, val x: Int, val y: Int, val map: String, val toLevel: Int, val toX: Int, val toY: Int) {

    /**
     * @param places where the maps in the game are, by their ids, in squares
     * @return the tile of the world that it leads to, or null if that map is not in the game
     */
    fun target(places: Map<String, IntArray>): Pair<Int, Int>? =
        if (map == Studio.WORLD) toX to toY else places[map]?.let { (x, y) -> x * Format.SIZE + toX to y * Format.SIZE + toY }
}

/** The light and the sky, as the client has them by itself */
data class Sky(
    val sunColour: Int = 0xffffff, val ambient: Double = 1.1523438, val sun: Double = 0.69921875, val shade: Double = 1.2,
    val sunX: Int = -50, val sunY: Int = -60, val sunZ: Int = -50, val fogColour: Int = 13156520, val fogRange: Int = 0,
    val bloomThreshold: Double = 1.0, val bloomStrength: Double = 0.25, val bloomWhite: Double = 1.0,
) {
    /** What a square says about it after its tiles. See Environment of the client. */
    fun write(): ByteArray {
        fun part(value: Double) = (value * 256).toInt().coerceIn(0, 65535)
        fun glow(value: Double) = Math.round(value * 255 / 8).toInt().coerceIn(0, 255)
        val out = Bytes().p1(0).p1(0x7f).p4(sunColour).p2(part(ambient)).p2(part(sun)).p2(part(shade)).p2(sunX).p2(sunY).p2(sunZ).p4(fogColour).p2(fogRange)
        if (bloomThreshold != 1.0 || bloomStrength != 0.25 || bloomWhite != 1.0) out.p1(2).p1(glow(bloomWhite)).p1(glow(bloomStrength)).p1(glow(bloomThreshold))
        return out.array()
    }

    companion object {
        fun read(rest: ByteArray) = Rest.read(rest).sky
    }
}

/** What a square of the game says after its tiles, as far as it is used here */
class Rest(val sky: Sky, val lamps: List<Lamp>) {

    companion object {
        /** See MapRegion.decodeEnvironment of the client */
        fun read(rest: ByteArray): Rest {
            val data = java.nio.ByteBuffer.wrap(rest)
            fun p1() = data.get().toInt() and 0xff
            fun p2() = data.short.toInt() and 0xffff
            var sky = Sky()
            val lamps = ArrayList<Lamp>()
            while (data.hasRemaining()) when (p1()) {
                0 -> {
                    val has = p1()
                    fun part(bit: Int, usual: Double) = if (has and bit != 0) p2() / 256.0 else usual
                    val colour = if (has and 1 != 0) data.int else 0xffffff
                    val ambient = part(2, 1.1523438)
                    val sun = part(4, 0.69921875)
                    val shade = part(8, 1.2)
                    val from = if (has and 16 != 0) List(3) { data.short.toInt() } else listOf(-50, -60, -50)
                    val fog = if (has and 32 != 0) data.int else 13156520
                    val range = if (has and 64 != 0) p2() else 0
                    if (has and 128 != 0) repeat(6) { p2() }
                    sky = sky.copy(sunColour = colour, ambient = ambient, sun = sun, shade = shade, sunX = from[0], sunY = from[1], sunZ = from[2], fogColour = fog, fogRange = range)
                }
                1 -> lamps += Lamp.read(data)
                2 -> sky = sky.copy(bloomWhite = p1() * 8 / 255.0, bloomStrength = p1() * 8 / 255.0, bloomThreshold = p1() * 8 / 255.0)
                128 -> data.position(data.position() + 10)
                else -> return Rest(sky, lamps)
            }
            return Rest(sky, lamps)
        }
    }
}

/** A map that the owner of the server makes, of some squares of 64 by 64 tiles */
class GameMap(val id: String, var name: String, val squaresX: Int, val squaresY: Int, internal val water: Water) : Land {

    val tiles = Tiles(squaresX * Format.SIZE, squaresY * Format.SIZE)
    val lock = ReentrantReadWriteLock()

    val npcs = ArrayList<Npc>()
    val links = ArrayList<Link>()
    val lamps = ArrayList<Lamp>()
    var sky = Sky()

    /** The square of the world that its south west corner was copied from, so that more of the world can come beside it. Empty if it was made here, and null if nobody has looked yet. */
    var from: IntArray? = null

    /** Where players arrive: level, x and y */
    var start = intArrayOf(0, tiles.width / 2, tiles.length / 2)

    /** Whether it goes into the game, and which square of the world its south west corner has there, or null before it has one */
    var inGame = false
    var place: IntArray? = null

    /** Whether its place is the one it was copied from, instead of the land that is there. Otherwise it gets an empty one, far from everything. */
    var replaces = false

    /** Goes up with each change */
    @Volatile var changes = 0

    /** Something that an agent did, and the pieces that look different since */
    class Step(val change: Studio.Change, val pieces: Set<Int>)

    /** The last things that agents did since this map was loaded, for a page that shows it, and how many there were in all */
    val steps = ArrayDeque<Step>()
    var stepped = 0
        private set

    fun stepped(step: Step) {
        steps += step
        if (steps.size > STEPS) steps.removeFirst()
        stepped++
    }

    private val objects = HashMap<Int, Land.Placed>()
    private val chunksY = squaresY * CHUNKS
    private val cells = Array(squaresX * CHUNKS * chunksY) { LinkedHashSet<Int>() }
    var highest = 0
        private set

    val placed: Collection<Land.Placed> get() = objects.values

    private fun cell(x: Int, y: Int) = cells[x / Scene.CHUNK * chunksY + y / Scene.CHUNK]

    fun add(one: Land.Placed) {
        require(tiles.has(one.x, one.y) && one.level in 0..3 && one.rotation in 0..3 && one.shape in 0..22 && one.id >= 0 && one.number > 0) { "This object is not on the map: $one" }
        remove(one.number)
        objects[one.number] = one
        cell(one.x, one.y).add(one.number)
        highest = maxOf(highest, one.number)
    }

    fun add(spot: Spot, x: Int, y: Int) = add(Land.Placed(highest + 1, spot.id, spot.shape, spot.rotation, spot.level, x + spot.x, y + spot.y))

    fun remove(number: Int): Land.Placed? = objects.remove(number)?.also { cell(it.x, it.y).remove(number) }

    fun get(number: Int) = objects[number]

    /**
     * The numbers of the pieces that a change on this tile can be seen on
     *
     * @param shade how far a shadow falls from there with the client's own sun. It falls further while the sun is low, and only to one side.
     */
    fun around(x: Int, y: Int, far: Int, into: MutableSet<Int>, shade: Int = 0) {
        fun falls(side: Int) = (shade * (side / -minOf(sky.sunY, -1).toDouble()) / USUAL_FALL).toInt().coerceIn(-SHADOWS_WITHIN, SHADOWS_WITHIN)
        fun chunks(at: Int, side: Int, size: Int) = maxOf(at - maxOf(far, -falls(side)), 0) / Scene.CHUNK..minOf(at + maxOf(far, falls(side)), size - 1) / Scene.CHUNK
        for (i in chunks(x, -sky.sunX, tiles.width)) for (j in chunks(y, -sky.sunZ, tiles.length)) into += i * chunksY + j
    }

    fun everywhere(into: MutableSet<Int>) {
        into += 0 until tiles.width / Scene.CHUNK * chunksY
    }

    fun isWater(overlay: Int) = water.isWater(overlay)

    override fun sun(x: Int, y: Int) = intArrayOf(sky.sunX, sky.sunY, sky.sunZ)

    override fun worldX() = (place?.get(0) ?: 0) * Format.SIZE
    override fun worldY() = (place?.get(1) ?: 0) * Format.SIZE
    override fun underlay(level: Int, x: Int, y: Int) = if (tiles.has(x, y)) tiles.underlay[tiles.at(level, x, y)].toInt() and 0xffff else 0
    override fun overlay(level: Int, x: Int, y: Int) = if (tiles.has(x, y)) tiles.overlay[tiles.at(level, x, y)].toInt() and 0xffff else 0
    override fun shape(level: Int, x: Int, y: Int) = if (tiles.has(x, y)) tiles.form[tiles.at(level, x, y)].toInt() shr 2 else 0
    override fun rotation(level: Int, x: Int, y: Int) = if (tiles.has(x, y)) tiles.form[tiles.at(level, x, y)].toInt() and 3 else 0
    override fun flags(level: Int, x: Int, y: Int) = if (tiles.has(x, y)) tiles.flags[tiles.at(level, x, y)].toInt() else 0

    /** Beside the map the client goes on with its edge for one tile */
    override fun height(level: Int, x: Int, y: Int): Int {
        val inX = if (x == tiles.width) x - 1 else x
        val inY = if (y == tiles.length) y - 1 else y
        return if (tiles.has(inX, inY)) tiles.sum(level, inX, inY) else -level * Tiles.STOREY * Tiles.STEP
    }

    override fun objects(fromX: Int, fromY: Int, toX: Int, toY: Int): List<Land.Placed> {
        val found = ArrayList<Land.Placed>()
        for (i in maxOf(fromX, 0) / Scene.CHUNK..minOf(toX, tiles.width - 1) / Scene.CHUNK)
            for (j in maxOf(fromY, 0) / Scene.CHUNK..minOf(toY, tiles.length - 1) / Scene.CHUNK)
                for (number in cells[i * chunksY + j]) objects.getValue(number).let { if (it.x in fromX..toX && it.y in fromY..toY) found += it }
        return found
    }

    override fun bed(fromX: Int, fromY: Int, toX: Int, toY: Int) = water.bed(tiles, fromX, fromY, toX, toY)

    /** One of its squares as the game stores it: the ground, the objects, and the ground under the water if it has any */
    fun square(x: Int, y: Int): Triple<ByteArray, ByteArray, ByteArray?> {
        val left = x * Format.SIZE
        val bottom = y * Format.SIZE
        val spots = objects(left, bottom, left + 63, bottom + 63).map { Spot(it.id, it.shape, it.rotation, it.level, it.x - left, it.y - bottom) }
        val lit = lamps.filter { it.x / Lamp.TILE in left..left + 63 && it.y / Lamp.TILE in bottom..bottom + 63 }.map { it.copy(x = it.x - left * Lamp.TILE, y = it.y - bottom * Lamp.TILE) }
        return Triple(Format.writeGround(tiles, left, bottom, sky.write() + Lamp.write(lit)), Format.writeObjects(spots), bed(left, bottom, left + 63, bottom + 63)?.let { Format.writeBed(it, left, bottom) })
    }

    companion object {
        const val CHUNKS = Format.SIZE / Scene.CHUNK
        /** Tiles to the side for each tile down, with the client's own sun */
        private const val USUAL_FALL = 50 / 60.0
        /** The furthest a piece looks for what makes its shadows */
        private const val SHADOWS_WITHIN = 26

        /** A page asks once a second, so it is never this far behind */
        private const val STEPS = 100

        /** The most squares in one direction */
        const val LARGEST = 4
    }
}
