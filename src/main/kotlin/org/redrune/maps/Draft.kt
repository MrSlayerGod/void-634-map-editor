package org.redrune.maps

import kotlin.math.hypot
import kotlin.random.Random

/**
 * What is going to be changed on a map. It can be looked at as if it were done already, so that one thing can be built on another. Walls, floors and
 * pieces go down the way the page does it, see tools.js and land.js.
 *
 * @param isWater whether an overlay, as the tiles have it, is water
 */
class Draft(private val map: GameMap, private val things: Map<Int, Catalog.Thing>, private val isWater: (Int) -> Boolean = map::isWater) {

    private val ground = map.tiles
    private val tiles = LinkedHashMap<Int, IntArray>()
    private val gone = LinkedHashSet<Int>()
    private val added = LinkedHashMap<Int, LinkedHashSet<Land.Placed>>()

    fun has(x: Int, y: Int) = ground.has(x, y)

    fun at(level: Int, x: Int, y: Int) = ground.at(level, x, y)

    /** Underlay, overlay, form, flags and height */
    private fun before(i: Int) = intArrayOf(ground.underlay[i].toInt() and 0xffff, ground.overlay[i].toInt() and 0xffff, ground.form[i].toInt(), ground.flags[i].toInt(), ground.height[i].toInt())

    fun tile(i: Int) = tiles[i] ?: before(i)

    fun set(i: Int, underlay: Int? = null, overlay: Int? = null, form: Int? = null, flags: Int? = null, height: Int? = null) {
        val now = tile(i)
        // A height of 1 means 0
        val high = height?.coerceIn(0, 255)?.let { if (it == 1) 0 else it }
        tiles[i] = intArrayOf(underlay ?: now[0], overlay ?: now[1], form ?: now[2], flags ?: now[3], high ?: now[4])
    }

    /** The height of a corner in steps, from the very bottom. Beside the map its edge goes on. */
    fun corner(level: Int, x: Int, y: Int) = (0..level).sumOf { tile(at(it, x.coerceIn(0, ground.width - 1), y.coerceIn(0, ground.length - 1)))[HEIGHT] }

    /** Sets a corner to a height from the very bottom, in steps */
    fun raise(level: Int, x: Int, y: Int, high: Int) = set(at(level, x, y), height = high - if (level > 0) corner(level - 1, x, y) else 0)

    fun on(level: Int, x: Int, y: Int): List<Land.Placed> =
        if (!has(x, y)) emptyList() else map.objects(x, y, x, y).filter { it.level == level && it.number !in gone } + added[at(level, x, y)].orEmpty()

    fun remove(one: Land.Placed) { if (one.number == 0) added[at(one.level, one.x, one.y)]?.remove(one) else gone += one.number }

    private fun add(id: Int, shape: Int, rotation: Int, level: Int, x: Int, y: Int) {
        added.getOrPut(at(level, x, y)) { LinkedHashSet() } += Land.Placed(0, id, shape, rotation and 3, level, x, y)
    }

    /** Puts an object down in the place of one that cannot stay there with it */
    fun place(id: Int, shape: Int, rotation: Int, level: Int, x: Int, y: Int) {
        val mine = slot(shape)
        on(level, x, y).filter { slot(it.shape) == mine && (mine != THING || it.id == id) }.forEach(::remove)
        add(id, shape, rotation, level, x, y)
    }

    fun change(): Studio.Change {
        val changed = tiles.filter { (i, now) -> !now.contentEquals(before(i)) }
        val objects = added.values.flatten()
        return Studio.Change(
            tiles = changed.flatMap { (i, now) -> listOf(i) + now.asList() }.toIntArray().takeIf { it.isNotEmpty() },
            add = objects.flatMap { listOf(0, it.id, it.shape, it.rotation, it.level, it.x, it.y) }.toIntArray().takeIf { it.isNotEmpty() },
            remove = gone.toIntArray().takeIf { it.isNotEmpty() },
        )
    }

    // ----------------------------------------------------------------------------------------------------------------- floors

    /** Lays paths or water, or takes them away with 0. Players cannot walk on water. */
    fun pave(level: Int, where: List<Pair<Int, Int>>, overlay: Int) {
        val old = HashSet<Int>()
        for ((x, y) in where) {
            val i = at(level, x, y)
            val now = tile(i)
            if (now[OVERLAY] != 0) old += now[OVERLAY]
            set(i, overlay = overlay, form = 0, flags = if (isWater(overlay)) now[FLAGS] or BLOCKED else if (isWater(now[OVERLAY])) now[FLAGS] and BLOCKED.inv() else null)
        }
        for (one in old + overlay) if (one != 0) smooth(level, where, one)
    }

    /** Cuts the corners off a floor, so that its edge is a slope and not a staircase */
    private fun smooth(level: Int, where: List<Pair<Int, Int>>, overlay: Int) {
        // Beside the map a floor goes on
        fun same(x: Int, y: Int) = !has(x, y) || tile(at(level, x, y))[OVERLAY] == overlay
        val near = where.flatMapTo(LinkedHashSet()) { (x, y) -> listOf(x to y, x - 1 to y, x + 1 to y, x to y - 1, x to y + 1) }
        for ((x, y) in near) {
            if (!has(x, y)) continue
            val i = at(level, x, y)
            val now = tile(i)
            if (now[OVERLAY] != overlay || now[FORM] > 7) continue // other shapes were chosen by somebody
            val west = same(x - 1, y)
            val north = same(x, y + 1)
            val east = same(x + 1, y)
            val south = same(x, y - 1)
            val turn = when {
                west && south && !north && !east -> 0
                west && north && !south && !east -> 1
                north && east && !west && !south -> 2
                east && south && !west && !north -> 3
                else -> -1
            }
            set(i, underlay = if (now[UNDERLAY] == 0) underlayNear(level, x, y) else null, form = if (turn < 0) 0 else 4 + turn)
        }
    }

    /** A soft floor for a tile that has none: the most common beside it */
    private fun underlayNear(level: Int, x: Int, y: Int) = (x - 1..x + 1).flatMap { i -> (y - 1..y + 1).filter { has(i, it) }.map { tile(at(level, i, it))[UNDERLAY] } }
        .filter { it != 0 }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 0

    // ----------------------------------------------------------------------------------------------------------------- rooms

    /** @param inside the tile of the room that it stands beside, or null for a corner */
    private class Wall(val id: Int, val shape: Int, val x: Int, val y: Int, val rotation: Int, val inside: Pair<Int, Int>?)

    /** A door at a tile inside of the room, or a gap without an [id] */
    class Door(val x: Int, val y: Int, val id: Int?)

    /**
     * Builds the walls of a room the way the game does. A wall that can be seen from both sides, or from its own tile, stands on the tiles of the room, and
     * one that can only be seen from outside its tile, as in a cave, on those around it. The corners are what the game mostly has there.
     */
    fun room(wall: Catalog.Thing, level: Int, x: Int, y: Int, w: Int, l: Int, floor: Int?, roof: Boolean, doors: List<Door>) {
        require(w >= 2 && l >= 2) { "A room needs at least 2 by 2 tiles" }
        require(0 in wall.shapes) { "Object ${wall.id} is no wall: it does not have shape 0" }
        val walls = walls(wall, x, y, w, l)
        require(walls.all { has(it.x, it.y) }) { "The room does not fit on the map. A wall with one side stands around the room, and needs one more tile at each side" }
        for (door in doors) require(walls.any { it.inside == door.x to door.y }) { "There is no wall for a door at ${door.x},${door.y}. It has to be a tile of the room beside a wall, and not in a corner" }
        val slanted = HashMap<Pair<Int, Int>, Int>()
        for (one in walls) {
            val door = doors.find { it.x to it.y == one.inside }
            if (door == null) place(one.id, one.shape, one.rotation, level, one.x, one.y)
            else {
                on(level, one.x, one.y).filter { slot(it.shape) == WALL }.forEach(::remove)
                if (door.id != null) place(door.id, 0, one.rotation, level, one.x, one.y)
            }
            if (one.shape == 9) slanted[one.x to one.y] = one.rotation
        }
        for (i in x..<x + w) for (j in y..<y + l) {
            // A slanted wall goes through the middle of its tile, and the floor goes up to it
            val slant = slanted[i to j]
            val at = at(level, i, j)
            set(at, overlay = floor, form = if (floor == null) null else if (slant == null) 0 else 4 + (slant + 3 and 3), flags = if (roof) tile(at)[FLAGS] or ROOF else null)
        }
    }

    private fun walls(wall: Catalog.Thing, x: Int, y: Int, w: Int, l: Int): List<Wall> {
        val list = ArrayList<Wall>()
        val x2 = x + w - 1
        val y2 = y + l - 1
        fun own(shape: Int) = if (shape in wall.shapes) intArrayOf(wall.id, shape) else null
        // Never a corner that nobody can see
        fun there(corner: IntArray?) = corner?.takeIf { things[it[0]]?.hidden == wall.hidden }
        fun side(i: Int, j: Int, rotation: Int, inside: Pair<Int, Int>?) { list += Wall(wall.id, 0, i, j, rotation, inside) }
        fun corner(what: IntArray, i: Int, j: Int, rotation: Int) { list += Wall(what[0], what[1], i, j, rotation, null) }
        if (wall.side == Catalog.OUTSIDE) {
            for (j in y..y2) { side(x - 1, j, 2, x to j); side(x2 + 1, j, 0, x2 to j) }
            for (i in x..x2) { side(i, y2 + 1, 3, i to y2); side(i, y - 1, 1, i to y) }
            (own(1) ?: there(wall.outer) ?: own(3))?.let { corner(it, x2 + 1, y - 1, 0); corner(it, x - 1, y - 1, 1); corner(it, x - 1, y2 + 1, 2); corner(it, x2 + 1, y2 + 1, 3) }
            return list
        }
        for (j in y + 1..<y2) { side(x, j, 0, x to j); side(x2, j, 2, x2 to j) }
        for (i in x + 1..<x2) { side(i, y2, 1, i to y2); side(i, y, 3, i to y) }
        val inner = own(2) ?: there(wall.inner) ?: own(9)
        listOf(x to y2, x2 to y2, x2 to y, x to y).forEachIndexed { rotation, (i, j) ->
            if (inner != null) return@forEachIndexed corner(inner, i, j, rotation)
            // The game has no corner of this wall. A tile holds one wall, so the second one stands on the tile outside, at the same side of the room
            side(i, j, rotation, null)
            val (a, b) = listOf(0 to 1, 1 to 0, 0 to -1, -1 to 0)[rotation]
            if (has(i + a, j + b)) side(i + a, j + b, rotation + 3 and 3, null)
        }
        return list
    }

    // ----------------------------------------------------------------------------------------------------------------- objects

    fun under(id: Int, shape: Int, rotation: Int, x: Int, y: Int) = under(things, id, shape, rotation, x, y)

    /** The tiles of a level that something stands on, besides what lies on the ground */
    private fun taken(level: Int): MutableSet<Pair<Int, Int>> = (map.placed.filter { it.number !in gone } + added.values.flatten())
        .filter { it.level == level && it.shape != LOW_SHAPE }.flatMapTo(HashSet()) { under(it.id, it.shape, it.rotation, it.x, it.y) }

    /**
     * Spreads objects over some tiles, but not on others, on water or on blocked tiles.
     *
     * @param paved whether they can stand on paths as well
     * @return how many there was room for
     */
    fun scatter(some: List<Catalog.Thing>, where: List<Pair<Int, Int>>, level: Int, count: Int, paved: Boolean, random: Random): Int {
        val taken = taken(level)
        var done = 0
        if (where.isEmpty()) return 0
        repeat(count * TRIES) {
            if (done == count) return done
            val (x, y) = where.random(random)
            val thing = some.random(random)
            val rotation = if (thing.shape == 10 || thing.shape == 11 || thing.shape == LOW_SHAPE) random.nextInt(4) else 0
            val under = under(thing.id, thing.shape, rotation, x, y)
            val free = under.all { (i, j) -> has(i, j) && i to j !in taken && tile(at(level, i, j)).let { it[FLAGS] and BLOCKED == 0 && !isWater(it[OVERLAY]) && (paved || it[OVERLAY] == 0) } }
            if (!free) return@repeat
            add(thing.id, thing.shape, rotation, level, x, y)
            taken += under
            done++
        }
        return done
    }

    // ----------------------------------------------------------------------------------------------------------------- pieces

    /**
     * Copies a piece of land with everything on it, in the place of what is there. Its heights go up from the lowest corner that is there now, and the land
     * around it runs up to it.
     *
     * @param only a building, to leave out everything that is not a part of it
     */
    fun copy(from: Land, fromX: Int, fromY: Int, w: Int, l: Int, x: Int, y: Int, heights: Boolean, only: Building? = null) {
        val objects = only?.objects ?: from.objects(fromX, fromY, fromX + w - 1, fromY + l - 1)
        fun steps(level: Int, i: Int, j: Int) = -from.height(level, fromX + i, fromY + j) / Tiles.STEP
        val corners = (0..w).flatMap { i -> (0..l).map { i to it } }
        val low = corners.minOf { (i, j) -> steps(0, i, j) }
        val base = corners.filter { (i, j) -> has(x + i, y + j) }.minOf { (i, j) -> corner(0, x + i, y + j) }
        for (level in 0..<Tiles.LEVELS) for (i in 0..<w) for (j in 0..<l) {
            on(level, x + i, y + j).forEach(::remove)
            val a = fromX + i
            val b = fromY + j
            if (only != null && a to b !in only.tiles) continue
            val underlay = from.underlay(level, a, b)
            val overlay = from.overlay(level, a, b)
            if (level > 0 || underlay != 0 || overlay != 0) set(at(level, x + i, y + j), underlay, overlay, from.shape(level, a, b) * 4 + from.rotation(level, a, b), from.flags(level, a, b))
        }
        if (heights) {
            // With the corners on the far sides, or the last walls and roofs would hang down to the land beside them
            fun high(level: Int, i: Int, j: Int) = if (level > 0) steps(level, i, j) - steps(level - 1, i, j) else steps(0, i, j) - low + base
            for (level in 0..<Tiles.LEVELS) for ((i, j) in corners) if (has(x + i, y + j)) set(at(level, x + i, y + j), height = high(level, i, j))
            // The land around it runs up to it, but not where something is built
            fun built(i: Int, j: Int) = (0..<Tiles.LEVELS).any { level -> (-1..0).any { a -> (-1..0).any { b -> on(level, i + a, j + b).any { slot(it.shape) == WALL || it.shape in ROOFS } } } }
            for (i in -AROUND..w + AROUND) for (j in -AROUND..l + AROUND) {
                val a = i.coerceIn(0, w)
                val b = j.coerceIn(0, l)
                val far = hypot((i - a).toDouble(), (j - b).toDouble())
                if (far == 0.0 || far > AROUND || !has(x + i, y + j) || built(x + i, y + j)) continue
                val k = ease(far / (AROUND + 1))
                raise(0, x + i, y + j, Math.round(high(0, a, b) * (1 - k) + corner(0, x + i, y + j) * k).toInt())
            }
        }
        for (one in objects) add(one.id, one.shape, one.rotation, one.level, x + one.x - fromX, y + one.y - fromY)
    }

    /** What one roof covers, with the walls around it. The [tiles] and [objects] have their places in the land that it is from. */
    class Building(val tiles: Set<Pair<Int, Int>>, val objects: List<Land.Placed>) {
        val x = minOf(tiles.minOf { it.first }, objects.minOf { it.x })
        val y = minOf(tiles.minOf { it.second }, objects.minOf { it.y })
        val w = maxOf(tiles.maxOf { it.first }, objects.maxOf { it.x }) - x + 1
        val l = maxOf(tiles.maxOf { it.second }, objects.maxOf { it.y }) - y + 1
    }

    companion object {
        /** The tiles that a wall has beside it, by its turn: west, north, east, south */
        private val BESIDE = listOf(-1 to 0, 0 to 1, 1 to 0, 0 to -1)

        /** How far a building can go on from the tile that it is looked for at */
        private const val FAR = 48

        const val UNDERLAY = 0
        const val OVERLAY = 1
        const val FORM = 2
        const val FLAGS = 3
        const val HEIGHT = 4

        const val BLOCKED = 1
        const val BRIDGE = 2
        const val ROOF = 4

        const val WALL = 0
        const val ON_WALL = 1
        const val THING = 2
        const val LOW = 3
        private const val LOW_SHAPE = 22
        val ROOFS = 12..21

        /** How far the land around a piece is changed to run up to it */
        private const val AROUND = 5

        /** How many tiles are tried for each object that is spread */
        private const val TRIES = 30

        /** Things of the same kind cannot be on one tile together: a new wall takes the place of the old one */
        fun slot(shape: Int) = if (shape <= 3 || shape == 9) WALL else if (shape <= 8) ON_WALL else if (shape == LOW_SHAPE) LOW else THING

        /** From 0 to 1, slowly at both ends */
        fun ease(t: Double) = t * t * (3 - 2 * t)

        /** The tiles that an object stands on */
        fun under(things: Map<Int, Catalog.Thing>, id: Int, shape: Int, rotation: Int, x: Int, y: Int): List<Pair<Int, Int>> {
            val thing = things[id]
            val (w, l) = if (thing == null || shape < 9 || shape > 11 && shape != LOW_SHAPE) 1 to 1 else if (rotation and 1 == 1) thing.length to thing.width else thing.width to thing.length
            return (x..<x + w).flatMap { i -> (y..<y + l).map { i to it } }
        }

        /** The building that a tile is in, or null if there is no roof over it. The page finds houses in the same way, see whole in land.js. */
        fun building(land: Land, things: Map<Int, Catalog.Thing>, x: Int, y: Int): Building? {
            val near = land.objects(x - FAR, y - FAR, x + FAR, y + FAR)
            // Porches and towers have roofs of loose parts without a name, on the floors above
            fun isLoose(one: Land.Placed) = one.level > 0 && (one.shape == 10 || one.shape == 11) && things[one.id]?.name?.isEmpty() == true
            val roofs = near.filter { it.shape in ROOFS }.mapTo(HashSet()) { it.x to it.y }
            val covered = roofs + near.filter(::isLoose).flatMap { under(things, it.id, it.shape, it.rotation, it.x, it.y) }
            if (x to y !in covered) return null
            val tiles = linkedSetOf(x to y)
            val open = ArrayDeque(tiles)
            while (open.isNotEmpty()) open.removeFirst().let { (i, j) -> BESIDE.forEach { (a, b) -> (i + a to j + b).let { if (it in covered && tiles.add(it)) open += it } } }
            // Without a real roof it is a town wall or a tower
            if (tiles.none(roofs::contains)) return null
            require(tiles.all { (i, j) -> Math.abs(i - x) < FAR && Math.abs(j - y) < FAR }) { "This building is too large. Take it with copy_area" }
            // A wall can stand on the tile beside the roof, with its face to the house
            fun faces(one: Land.Placed) = when (one.shape) { 0 -> listOf(one.rotation); 2 -> listOf(one.rotation, one.rotation + 1 and 3); else -> emptyList() }
                .any { side -> BESIDE[side].let { (a, b) -> one.x + a to one.y + b in tiles } }
            return Building(tiles, near.filter { it.x to it.y in tiles || it.x to it.y !in covered && faces(it) })
        }
    }
}
