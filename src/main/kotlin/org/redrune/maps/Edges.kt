package org.redrune.maps

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

enum class Side { WEST, EAST, SOUTH, NORTH }

/**
 * The same map with a row of squares more or less at one side. Everything on it stays where it is seen, so it all gets other numbers if that side is
 * the west or the south, and objects keep their own. What stood on squares that are taken away is gone.
 *
 * @param by 1 or -1
 * @param seed the patches of new ground are others with each number
 */
fun GameMap.resized(side: Side, by: Int, seed: Int = Random.nextInt()): GameMap {
    require(by == 1 || by == -1) { "One row at a time" }
    val across = side == Side.WEST || side == Side.EAST
    val w = squaresX + if (across) by else 0
    val h = squaresY + if (across) 0 else by
    require(w <= GameMap.LARGEST && h <= GameMap.LARGEST) { "A map can have up to ${GameMap.LARGEST} by ${GameMap.LARGEST} squares" }
    require(w > 0 && h > 0) { "The last square cannot be taken off" }
    val map = GameMap(id, name, w, h, water)
    val squaresLeft = if (side == Side.WEST) by else 0
    val squaresBelow = if (side == Side.SOUTH) by else 0
    val dx = squaresLeft * Format.SIZE
    val dy = squaresBelow * Format.SIZE
    fun has(x: Int, y: Int) = map.tiles.has(x + dx, y + dy)

    map.tiles.copy(tiles, maxOf(-dx, 0), maxOf(-dy, 0), maxOf(dx, 0), maxOf(dy, 0), minOf(tiles.width, map.tiles.width), minOf(tiles.length, map.tiles.length))
    if (by > 0) grow(map, side, seed)
    placed.filter { has(it.x, it.y) }.forEach { map.add(Land.Placed(it.number, it.id, it.shape, it.rotation, it.level, it.x + dx, it.y + dy)) }
    npcs.filter { has(it.x, it.y) }.mapTo(map.npcs) { it.copy(x = it.x + dx, y = it.y + dy) }
    links.map { if (it.map == id) it.copy(x = it.x + dx, y = it.y + dy, toX = it.toX + dx, toY = it.toY + dy) else it.copy(x = it.x + dx, y = it.y + dy) }
        .filterTo(map.links) { map.tiles.has(it.x, it.y) && (it.map != id || map.tiles.has(it.toX, it.toY)) }
    lamps.map { it.copy(x = it.x + dx * Lamp.TILE, y = it.y + dy * Lamp.TILE) }.filterTo(map.lamps) { it.x in 0..<map.tiles.width * Lamp.TILE && it.y in 0..<map.tiles.length * Lamp.TILE }
    map.sky = sky
    map.from = from?.let { if (it.isEmpty()) it else intArrayOf(it[0] - squaresLeft, it[1] - squaresBelow) }
    map.start = intArrayOf(start[0], (start[1] + dx).coerceIn(0, map.tiles.width - 1), (start[2] + dy).coerceIn(0, map.tiles.length - 1))
    map.inGame = inGame
    map.replaces = replaces
    // What was there stays at its place in the world, if the map still fits between what else is there
    map.place = place?.let { intArrayOf(it[0] - squaresLeft, it[1] - squaresBelow) }?.takeIf { Installer.fits(it, w, h) }
    map.changes = changes + 1
    return map
}

/** The ground of the new squares goes on from the edge, so that nobody can see where it was */
private fun GameMap.grow(map: GameMap, side: Side, seed: Int) {
    val old = tiles
    val new = map.tiles
    val across = side == Side.WEST || side == Side.EAST
    val rows = if (across) old.length else old.width
    /** A tile of this map that is that far from the edge */
    fun inside(far: Int, row: Int, level: Int = 0) = when (side) {
        Side.WEST -> old.at(level, far, row)
        Side.EAST -> old.at(level, old.width - 1 - far, row)
        Side.SOUTH -> old.at(level, row, far)
        Side.NORTH -> old.at(level, row, old.length - 1 - far)
    }
    fun outside(far: Int, row: Int, level: Int = 0) = when (side) {
        Side.WEST -> new.at(level, Format.SIZE - 1 - far, row)
        Side.EAST -> new.at(level, old.width + far, row)
        Side.SOUTH -> new.at(level, row, Format.SIZE - 1 - far)
        Side.NORTH -> new.at(level, row, old.length + far)
    }

    val water = BooleanArray(rows) { row -> inside(0, row).let { isWater(old.overlay[it].toInt() and 0xffff) && old.form[it].toInt() shr 2 == 0 } }
    // The rock around a cave
    val rock = (0..<rows).count { !water[it] && old.flags[inside(0, it)].toInt() and BLOCKED != 0 } > rows / 2
    val usual = (0..<rows).map { old.underlay[inside(0, it)] }.filter { it.toInt() != 0 }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: GRASS
    val near = plain(rows, (0..<rows).filter { !rock || old.flags[inside(0, it)].toInt() and BLOCKED != 0 }.mapTo(HashSet()) { old.underlay[inside(0, it)] }) { far, row ->
        inside(far, row).let { if (old.overlay[it].toInt() == 0) old.underlay[it] else 0 }
    }
    val ground = patches(near, rows, seed)
    val shore = IntArray(rows) { row -> water.indices.filter { water[it] }.minOfOrNull { abs(it - row) } ?: rows }
    val sums = IntArray(rows + 1)
    for (row in 0..<rows) sums[row + 1] = sums[row] + old.height[inside(0, row)]

    for (far in 0..<Format.SIZE) for (row in 0..<rows) {
        val edge = inside(0, row)
        val tile = outside(far, row)
        val own = old.underlay[edge].takeIf { it.toInt() != 0 } ?: usual
        if (water[row]) {
            new.underlay[tile] = own
            new.overlay[tile] = old.overlay[edge]
            new.flags[tile] = (old.flags[edge].toInt() and BLOCKED).toByte()
        } else {
            // The ground goes on, but paths and what is built on it do not
            new.underlay[tile] = ground[far * rows + row].takeIf { it.toInt() != 0 } ?: own
            if (rock) new.flags[tile] = BLOCKED.toByte()
        }
        // Hills become softer further away. At water they do not, since it is level.
        val from = maxOf(row - far / 2, 0)
        val to = minOf(row + far / 2, rows - 1)
        val soft = (sums[to + 1] - sums[from]) / (to + 1 - from).toDouble()
        val share = minOf(shore[row] / SHORE, 1.0)
        new.height[tile] = (old.height[edge] * (1 - share) + soft * share).roundToInt().coerceIn(0, 255).let { if (it == 1) 0 else it }.toShort()
        // The floors above a house at the edge end at the corners of these
        if (far == 0) for (level in 1..<Tiles.LEVELS) new.height[outside(0, row, level)] = old.height[inside(0, row, level)]
    }
}

/**
 * The soft ground near an edge as if nothing was built there. Under a path or a house, and where there is dirt that the edge does not have, it is the
 * ground that is nearest, with its edges made round, so that new ground gets no stripes.
 */
private fun plain(rows: Int, known: Set<Short>, at: (Int, Int) -> Short): ShortArray {
    val found = ShortArray(Format.SIZE * rows) { i -> at(i / rows, i % rows).takeIf { it in known } ?: 0 }
    val next = ArrayDeque(found.indices.filter { found[it].toInt() != 0 })
    val filled = found.indices.filter { found[it].toInt() == 0 }
    while (next.isNotEmpty()) {
        val one = next.removeFirst()
        val far = one / rows
        val row = one % rows
        for ((i, j) in listOf(far - 1 to row, far + 1 to row, far to row - 1, far to row + 1)) if (i in 0..<Format.SIZE && j in 0..<rows && found[i * rows + j].toInt() == 0) {
            found[i * rows + j] = found[one]
            next += i * rows + j
        }
    }
    // What was filled in has straight edges and thin lines. Each tile of it becomes what most tiles around it are.
    repeat(4) {
        val before = found.copyOf()
        for (one in filled) {
            val around = HashMap<Short, Int>()
            for (i in one / rows - 2..one / rows + 2) for (j in one % rows - 2..one % rows + 2) if (i in 0..<Format.SIZE && j in 0..<rows) around.merge(before[i * rows + j], 1, Int::plus)
            val most = around.values.max()
            if (around[before[one]] != most) found[one] = around.filterValues { it == most }.keys.min()
        }
    }
    return found
}

/**
 * New ground beside ground that is there. It is put together from pieces of the ground nearby, turned at random, so that it has the same patches and
 * mixtures and still is not the same again. At the edge it goes on as in a mirror, and each piece ends where it differs least from what it lies on.
 *
 * @param near the ground that is there, by how far it is from the edge and then by row
 */
private fun patches(near: ShortArray, rows: Int, seed: Int): ShortArray {
    if (near.distinct().size < 2) return near
    val random = Random(seed)
    val ground = ShortArray(near.size)
    near.copyInto(ground, 0, 0, OVERLAP * rows)
    val piece = ShortArray(PIECE * PIECE)
    /** @param way which of the eight ways to turn and mirror it */
    fun take(far: Int, row: Int, way: Int, into: ShortArray) {
        for (i in 0..<PIECE) for (j in 0..<PIECE) {
            val a = if (way and 1 == 0) i else PIECE - 1 - i
            val b = if (way and 2 == 0) j else PIECE - 1 - j
            into[i * PIECE + j] = if (way and 4 == 0) near[(far + a) * rows + row + b] else near[(far + b) * rows + row + a]
        }
    }
    for (far in 0..<Format.SIZE - OVERLAP step PIECE - OVERLAP) for (row in 0..<rows - OVERLAP step PIECE - OVERLAP) {
        /** Whether there is ground already where a tile of the piece comes */
        fun there(i: Int, j: Int) = far + i < Format.SIZE && row + j < rows && (i < OVERLAP || row > 0 && j < OVERLAP)
        val tries = List(TRIES) {
            val fromFar = random.nextInt(Format.SIZE - PIECE + 1)
            val fromRow = random.nextInt(maxOf(row - NEARBY, 0).coerceAtMost(rows - PIECE), minOf(row + NEARBY, rows - PIECE) + 1)
            Triple(fromFar, fromRow, random.nextInt(8))
        }
        val wrong = tries.map { (fromFar, fromRow, way) ->
            take(fromFar, fromRow, way, piece)
            piece.indices.count { there(it / PIECE, it % PIECE) && piece[it] != ground[(far + it / PIECE) * rows + row + it % PIECE] }
        }
        val least = wrong.min()
        val (fromFar, fromRow, way) = tries[tries.indices.filter { wrong[it] <= least + least / 8 + 1 }.random(random)]
        take(fromFar, fromRow, way, piece)
        fun differs(i: Int, j: Int) = there(i, j) && piece[i * PIECE + j] != ground[(far + i) * rows + row + j]
        val below = cut(random) { along, deep -> differs(deep, along) }
        val beside = if (row > 0) cut(random) { along, deep -> differs(along, deep) } else IntArray(PIECE)
        for (i in 0..<PIECE) for (j in 0..<PIECE) if (far + i < Format.SIZE && row + j < rows && (i >= below[j] && j >= beside[i] || !there(i, j))) {
            ground[(far + i) * rows + row + j] = piece[i * PIECE + j]
        }
    }
    return ground
}

/** The line along a piece where it differs least from the ground that it lies on: how many tiles deep that ground stays, by how far along it is */
private fun cut(random: Random, differs: (along: Int, deep: Int) -> Boolean): IntArray {
    // The first tiles always stay, so that nothing changes at the edge
    val cost = Array(PIECE) { along -> DoubleArray(OVERLAP) { deep -> if (deep == 0) UNWANTED else (if (differs(along, deep)) 1.0 else 0.0) + random.nextDouble() / 4 } }
    fun before(along: Int, deep: Int) = (maxOf(deep - 1, 0)..minOf(deep + 1, OVERLAP - 1)).minBy { cost[along - 1][it] }
    for (along in 1..<PIECE) for (deep in 0..<OVERLAP) cost[along][deep] += cost[along - 1][before(along, deep)]
    val line = IntArray(PIECE)
    line[PIECE - 1] = cost[PIECE - 1].indices.minBy { cost[PIECE - 1][it] }
    for (along in PIECE - 1 downTo 1) line[along - 1] = before(along, line[along])
    return line
}

private const val BLOCKED = 1
private const val GRASS: Short = 49

/** How long and wide the pieces of new ground are, and how much of that lies on ground that is there */
private const val PIECE = 18
private const val OVERLAP = 6

/** So many pieces are looked at for each place, from at most so many rows away, so that snow does not come to the other end of a map */
private const val TRIES = 200
private const val NEARBY = 32
private const val UNWANTED = 1000.0

/** In so many tiles from water the land begins to be as it likes */
private const val SHORE = 6.0
