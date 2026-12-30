package org.redrune.maps

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.math.hypot
import kotlin.random.Random

/**
 * Lets agents such as Claude build maps, with the Model Context Protocol: they send JSON-RPC, and each tool here is something they can do. They cannot
 * delete a map or put one into the game.
 *
 * shortcut: this is the protocol up to 2025-11-25, with a handshake. The one of 2026-07-28 has none, and is only needed once a client gives up the older ones.
 *
 * @param studio what is open, or words for the user about what to do first
 */
class Mcp(private val studio: () -> Studio) {

    private class Tool(val name: String, val about: String, val schema: String, val changes: Boolean, val run: (Given) -> List<JsonObject>)

    /** @return null if there is nothing to answer */
    fun answer(text: String): String? {
        val asked = try { JsonParser().parse(text) as? JsonObject } catch (_: JsonParseException) { return wrong(null, -32700, "This is not JSON") } ?: return wrong(null, -32600, "One request at a time")
        val id = asked["id"]?.takeUnless { it.isJsonNull } ?: return null
        val with = asked["params"] as? JsonObject ?: JsonObject()
        val method = (asked["method"] as? com.google.gson.JsonPrimitive)?.asString ?: return wrong(id, -32600, "There is no method")
        val result = when (method) {
            "initialize" -> json("protocolVersion" to ((with["protocolVersion"] as? com.google.gson.JsonPrimitive)?.asString?.takeIf { it in VERSIONS } ?: VERSIONS.first()), "capabilities" to json("tools" to JsonObject()),
                "serverInfo" to json("name" to "map-maker-${About.revision}", "version" to About.version), "instructions" to HOW)
            "ping" -> JsonObject()
            "tools/list" -> json("tools" to tools.map { json("name" to it.name, "description" to it.about, "inputSchema" to JsonParser().parse(it.schema), "annotations" to json("readOnlyHint" to !it.changes, "destructiveHint" to it.changes, "openWorldHint" to false)) })
            "tools/call" -> {
                val name = (with["name"] as? com.google.gson.JsonPrimitive)?.asString
                val tool = tools.find { it.name == name } ?: return wrong(id, -32602, "There is no tool $name")
                call(tool, with["arguments"] as? JsonObject ?: JsonObject())
            }
            else -> return wrong(id, -32601, "There is no method $method")
        }
        return GSON.toJson(json("jsonrpc" to "2.0", "id" to id, "result" to result))
    }

    private fun wrong(id: JsonElement?, code: Int, words: String) = GSON.toJson(json("jsonrpc" to "2.0", "id" to (id ?: com.google.gson.JsonNull.INSTANCE), "error" to json("code" to code, "message" to words)))

    private fun call(tool: Tool, with: JsonObject): JsonObject {
        fun failed(words: String) = json("content" to listOf(text(words)), "isError" to true)
        return try {
            val known = JsonParser().parse(tool.schema).asJsonObject.getAsJsonObject("properties").keySet()
            with.keySet().find { it !in known }?.let { return failed("${tool.name} has no \"$it\". It has: ${known.joinToString()}") }
            json("content" to tool.run(Given(with)))
        } catch (e: IllegalArgumentException) {
            failed(e.message ?: "This is not right")
        } catch (e: Exception) {
            e.printStackTrace()
            failed("Something went wrong in the map maker: $e")
        }
    }

    /** What an agent sent for a tool, or for a part of it */
    private class Given(val all: JsonObject) {
        private fun <T> get(name: String, what: String, read: (JsonElement) -> T): T? {
            val one = all[name]?.takeUnless { it.isJsonNull } ?: return null
            return try { read(one) } catch (_: RuntimeException) { throw IllegalArgumentException("\"$name\" has to be $what") }
        }

        fun has(name: String) = all[name]?.isJsonNull == false
        private fun whole(one: JsonElement) = one.asBigDecimal.intValueExact()
        fun number(name: String) = get(name, "a whole number", ::whole)
        fun must(name: String) = number(name) ?: throw IllegalArgumentException("\"$name\" is missing")
        fun part(name: String) = get(name, "a number") { it.asDouble.also { value -> check(value.isFinite()) } }
        fun text(name: String) = get(name, "text") { it.asJsonPrimitive.asString }
        fun yes(name: String) = get(name, "true or false") { check(it.asJsonPrimitive.isBoolean); it.asBoolean }
        fun numbers(name: String) = get(name, "a whole number, or a list of them") { if (it.isJsonArray) it.asJsonArray.map(::whole) else listOf(whole(it)) }
        fun texts(name: String) = get(name, "a list of texts") { list -> list.asJsonArray.map { it.asString } }
        fun part(name: String, what: String) = get(name, what) { Given(it.asJsonObject) }
        fun list(name: String) = get(name, "a list") { list -> list.asJsonArray.map { Given(it.asJsonObject) } }.orEmpty()
        fun tiles(name: String) = get(name, "a list of tiles, such as [[3,4],[10,4]]") { list -> list.asJsonArray.map { it.asJsonArray.let { one -> check(one.size() == 2); whole(one[0]) to whole(one[1]) } } }
    }

    /** @param x the tile at the south west corner */
    private class Area(val x: Int, val y: Int, val w: Int, val l: Int) {
        val tiles get() = (x..<x + w).flatMap { i -> (y..<y + l).map { i to it } }
        override fun toString() = "x $x to ${x + w - 1}, y $y to ${y + l - 1}"
    }

    // --------------------------------------------------------------------------------------------------------- what they all need

    private fun Given.map(name: String = "map"): String {
        val id = text(name) ?: throw IllegalArgumentException("\"$name\" is missing")
        require(id == Studio.WORLD || studio().store.file(id).exists()) { "There is no map \"$id\". list_maps says which there are" }
        return id
    }

    private fun Given.own(): String = map().also { require(it != Studio.WORLD) { "The world of the game can only be looked at and copied from" } }

    private fun Given.level() = (number("level") ?: 0).also { require(it in 0..<Tiles.LEVELS) { "\"level\" is from 0 to 3" } }

    private fun Given.area(most: Int) = Area(must("x"), must("y"), must("w"), must("l")).also { require(it.w in 1..most && it.l in 1..most) { "\"w\" and \"l\" are from 1 to $most tiles here" } }

    private fun Area.on(land: Land): Area = also {
        if (land is GameMap) require(land.tiles.has(x, y) && land.tiles.has(x + w - 1, y + l - 1)) { "$this is not all on the map, which has the tiles 0 to ${land.tiles.width - 1} and 0 to ${land.tiles.length - 1}" }
        else require(x >= 0 && y >= 0 && x + w <= 200 * 64 && y + l <= 256 * 64) { "$this is not in the world" }
    }

    /** The things of the cache that is open, by their numbers. They are only sorted once for each. */
    @Volatile private var known: Pair<Catalog.All, Map<Int, Catalog.Thing>>? = null

    private fun things(): Map<Int, Catalog.Thing> {
        val all = studio().all
        return (known?.takeIf { it.first === all } ?: (all to all.things.associateBy { it.id }).also { known = it }).second
    }

    private fun thing(id: Int) = things()[id] ?: throw IllegalArgumentException("This cache has no object $id that can be seen. Use search to find one")

    private fun name(id: Int) = things()[id]?.name?.ifEmpty { null } ?: "(no name)"

    /** The floor as the tiles have it: its number and one more, or 0 for none */
    private fun floor(id: Int, overlay: Boolean): Int {
        require(id == NONE || studio().all.run { if (overlay) overlays else underlays }.any { it.id == id }) { "There is no ${if (overlay) "overlay" else "underlay"} $id. Use search to find one, or -1 for none" }
        return id + 1
    }

    /** Changes a map with a draft, and gives back what [work] says about it */
    private fun build(id: String, work: (Draft, GameMap) -> String): List<JsonObject> {
        var words = ""
        val things = things()
        val change = studio().change(id) { map -> Draft(map, things).let { draft -> words = work(draft, map); draft.change() } }
        val counts = listOfNotNull(change.tiles?.let { "${it.size / 6} tiles changed" }, change.add?.let { "${it.size / 7} objects added" }, change.remove?.let { "${it.size} objects removed" })
        return listOf(text("$words\n${counts.joinToString().ifEmpty { "Nothing is different" }}.".trim()))
    }

    // --------------------------------------------------------------------------------------------------------- looking

    private fun listMaps(): List<JsonObject> {
        val studio = studio()
        val maps = studio.store.list()
        return listOf(text("The cache \"${studio.game.name}\" of revision ${About.revision} is open." + (if (studio.isLocked) " Its objects are locked, since the keys are missing. Tell the user." else "") + "\n" +
            maps.joinToString("\n") { "${it.id}: \"${it.name}\", ${it.squaresX * 64} by ${it.squaresY * 64} tiles${if (it.inGame) ", in the game" else ""}" }.ifEmpty { "There are no maps yet." }))
    }

    private fun createMap(given: Given): List<JsonObject> {
        val studio = studio()
        val name = given.text("name")?.trim().orEmpty()
        require(name.isNotEmpty()) { "The map needs a name" }
        val w = given.number("w") ?: 1
        val l = given.number("l") ?: 1
        require(w in 1..GameMap.LARGEST && l in 1..GameMap.LARGEST) { "A map has 1 to ${GameMap.LARGEST} squares of 64 tiles at each side" }
        val copy = given.has("copy_x") || given.has("copy_y")
        val x = if (copy) given.must("copy_x").floorDiv(64) else 0
        val y = if (copy) given.must("copy_y").floorDiv(64) else 0
        require(!copy || studio.read(Studio.WORLD) { world -> (x..<x + w).any { i -> (y..<y + l).any { i >= 0 && it >= 0 && (world as World).exists(i, it) } } }) { "The game has no land there" }
        val ground = floor(given.number("ground") ?: GRASS, false)
        val map = studio.create(studio.store.unlike(name), w, l, if (copy) "copy" else "grass", x, y)
        if (!copy) build(map.id) { draft, own -> for (i in 0..<own.tiles.area) draft.set(i, underlay = ground); "" }
        return listOf(text("Made \"${map.id}\", ${w * 64} by ${l * 64} tiles: x 0 to ${w * 64 - 1}, y 0 to ${l * 64 - 1}." + if (copy) " Its tile 0,0 is ${x * 64},${y * 64} of the world." else ""))
    }

    private fun search(given: Given): List<JsonObject> {
        val all = studio().all
        val asked = given.text("query").orEmpty().trim().lowercase()
        val words = asked.split(' ').filter { it.isNotEmpty() }
        val id = asked.toIntOrNull()
        val most = (given.number("limit") ?: 25).coerceIn(1, 100)
        fun fits(own: Int, vararg names: String) = if (id != null) own == id else names.joinToString(" ").lowercase().let { text -> words.all { it in text } }
        fun floors(floors: List<Catalog.Ground>): List<String> {
            val colour = Regex("#[0-9a-f]{6}").matchEntire(asked)?.value?.drop(1)?.toInt(16)
            require(colour != null || id != null || asked.isEmpty() || asked == "water") { "Floors have no names. Search for a colour such as #4d7a2a, for \"water\", for a number, or for nothing to see the ones that the game uses most" }
            fun far(rgb: Int) = listOf(16, 8, 0).sumOf { ((rgb shr it and 255) - (colour!! shr it and 255)).let { d -> d * d } }
            val some = floors.filter { if (id != null) it.id == id else (asked != "water" || it.water) && (colour == null || it.seen > 0 && it.uses > 0) }
            return (if (colour != null) some.sortedBy { far(it.seen) } else some.sortedByDescending { it.uses }).map {
                "${it.id}: ${if (it.seen < 0) "cannot be seen" else "#%06x".format(it.seen)}${if (it.texture >= 0) ", with a texture" else ""}${if (it.water) ", water" else ""}, on ${it.uses} tiles of the game"
            }
        }
        val kind = given.text("kind") ?: "object"
        val shape = given.number("shape")
        val found = when (kind) {
            "object" -> all.things.asSequence().filter { fits(it.id, it.name, it.options.joinToString(" ")) && (shape == null || shape in it.shapes) }.sortedByDescending { it.uses }.map {
                "${it.id}: ${it.name.ifEmpty { "(no name)" }}, ${it.width} by ${it.length}, shapes ${it.shapes.joinToString("/")}" + (if (it.shapes.size > 1) " (mostly ${it.shape})" else "") + (if (it.options.any { one -> one != "Examine" }) ", players can ${(it.options - "Examine").joinToString()}" else "") +
                    (if (it.hidden) ", nobody can see it" else if (it.side == Catalog.OUTSIDE || it.side == Catalog.INSIDE) ", a wall that only looks good from one side" else "") + (if (it.solid) "" else ", can be walked through") + ", ${it.uses} times in the game"
            }.toList()
            "npc" -> all.people.filter { fits(it.id, it.name, it.options.joinToString(" ")) && (id != null || it.name.isNotEmpty()) }.map { "${it.id}: ${it.name}, ${it.size} by ${it.size}, ${if (it.combat > 0) "level ${it.combat}" else "no fighter"}, ${it.options.joinToString()}" }
            "underlay" -> floors(all.underlays)
            "overlay" -> floors(all.overlays)
            "place" -> all.places.filter { fits(-1, it.name) }.map { "${it.name}: ${it.x},${it.y} of the world" }
            "sign" -> all.signs.map { "object ${it.`object` ?: it.seen}, ${it.uses} times in the game" + it.where?.let { (x, y) -> ", such as at $x,$y of the world" }.orEmpty() }
            else -> throw IllegalArgumentException("\"kind\" is object, npc, underlay, overlay, place or sign")
        }
        return listOf(text(if (found.isEmpty()) "Nothing was found. Use fewer or other words." else found.take(most).joinToString("\n") + if (found.size > most) "\n${found.size - most} more. Use more words, or a higher limit." else ""))
    }

    private fun look(given: Given): List<JsonObject> {
        val id = given.map()
        val level = given.level()
        val studio = studio()
        val area: Area
        val left: Int
        val top: Int // the first row that is not in the picture any more
        val whole: ByteArray
        if (id == Studio.WORLD) {
            area = given.area(LOOK).on(studio.read(id) { it })
            left = area.x / 64 * 64
            val bottom = area.y / 64 * 64
            val squaresX = (area.x + area.w - 1) / 64 - left / 64 + 1
            val squaresY = (area.y + area.l - 1) / 64 - bottom / 64 + 1
            top = bottom + squaresY * 64
            whole = studio.plan(left / 64, bottom / 64, squaresX, squaresY, level)
        } else {
            val map = studio.map(id)
            area = if (given.has("x") || given.has("y") || given.has("w") || given.has("l")) given.area(GameMap.LARGEST * 64).on(map) else Area(0, 0, map.tiles.width, map.tiles.length)
            left = 0
            top = map.tiles.length
            whole = studio.plan(map, level)
        }
        val picture = ImageIO.read(whole.inputStream()).getSubimage((area.x - left) * DOTS, (top - area.y - area.l) * DOTS, area.w * DOTS, area.l * DOTS)
        return listOf(image(ruled(picture, area)), text("$id, level $level, $area. North is up. NPCs and many small things such as furniture are not shown: read_area and set_details say what is there."))
    }

    /** Makes a picture larger, with the numbers of the tiles beside it */
    private fun ruled(picture: BufferedImage, area: Area): ByteArray {
        val tile = (SIDE / maxOf(area.w, area.l)).coerceIn(DOTS, 32)
        val every = listOf(1, 2, 5, 10, 20, 50).first { it * tile >= 40 }
        val out = BufferedImage(area.w * tile + EDGE, area.l * tile + EDGE / 2, BufferedImage.TYPE_INT_RGB)
        out.createGraphics().run {
            drawImage(picture, EDGE, 0, area.w * tile, area.l * tile, null)
            setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            for (x in area.x..<area.x + area.w) if (x % every == 0) {
                val at = EDGE + (x - area.x) * tile
                color = LINES; drawLine(at, 0, at, area.l * tile)
                color = Color.WHITE; drawString("$x", at + 2, area.l * tile + 14)
            }
            for (y in area.y..<area.y + area.l) if (y % every == 0) {
                val at = (area.y + area.l - y) * tile
                color = LINES; drawLine(EDGE, at, EDGE + area.w * tile, at)
                color = Color.WHITE; drawString("$y", 2, at - 2)
            }
            dispose()
        }
        return ByteArrayOutputStream().also { ImageIO.write(out, "png", it) }.toByteArray()
    }

    private fun readArea(given: Given): List<JsonObject> {
        val id = given.map()
        val level = given.level()
        val area = given.area(READ)
        // Before the map is held
        things()
        return listOf(text(studio().read(id) { land ->
            area.on(land)
            val out = StringBuilder("$id, level $level, $area. The first row is the most northern one, and the first sign of a row is x ${area.x}.\n")
            fun rows(sign: (Int, Int) -> String) { for (y in area.y + area.l - 1 downTo area.y) out.append("y $y: ").append((area.x..<area.x + area.w).joinToString("") { sign(it, y) }).append('\n') }

            val kinds = area.tiles.groupingBy { (x, y) -> land.underlay(level, x, y) to land.overlay(level, x, y) }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
            val signs = kinds.zip(SIGNS.asIterable()).toMap()
            out.append("Floors: ").append(signs.entries.joinToString { (kind, sign) -> "$sign = " + listOfNotNull(if (kind.first > 0) "underlay ${kind.first - 1}" else null, if (kind.second > 0) "overlay ${kind.second - 1}" else null).joinToString(" + ").ifEmpty { "nothing" } })
            if (kinds.size > signs.size) out.append(", ? = others")
            out.append('\n')
            if (kinds.size > 1) rows { x, y -> (signs[land.underlay(level, x, y) to land.overlay(level, x, y)] ?: '?').toString() }

            fun high(x: Int, y: Int) = -land.height(level, x, y) / Tiles.STEP
            val heights = area.tiles.map { (x, y) -> high(x, y) }.distinct()
            if (heights.size == 1) out.append("Height: ${heights.single()} everywhere\n") else { out.append("Heights, in sixteenths of a tile at the south west corner of each tile:\n"); rows { x, y -> "${high(x, y)} " } }

            val marks = area.tiles.associateWith { (x, y) -> land.flags(level, x, y) and 7 }
            if (marks.values.any { it != 0 }) { out.append("Marks: # = blocked, r = under a roof, R = both, b = bridge\n"); rows { x, y -> marks.getValue(x to y).let { if (it and Draft.BRIDGE != 0) "b" else if (it and 5 == 5) "R" else if (it and Draft.ROOF != 0) "r" else if (it != 0) "#" else "." } } }

            val objects = land.objects(area.x, area.y, area.x + area.w - 1, area.y + area.l - 1)
            val here = objects.filter { it.level == level }
            out.append("Objects on this level: ${here.size}${if (here.isEmpty()) "" else ". ${if (land is GameMap) "#number " else ""}x,y rN, turned N times"}\n")
            for ((kind, same) in here.take(MOST).groupBy { it.id to it.shape }) out.append("${kind.first} ${name(kind.first)}, shape ${kind.second}: ").append(same.joinToString("; ") { (if (land is GameMap) "#${it.number} " else "") + "${it.x},${it.y} r${it.rotation}" }).append('\n')
            if (here.size > MOST) out.append("${here.size - MOST} more. Read a smaller area to see them.\n")
            objects.filter { it.level != level }.groupingBy { it.level }.eachCount().toSortedMap().forEach { (other, count) -> out.append("Level $other has $count objects here.\n") }
            out.toString()
        }))
    }

    // --------------------------------------------------------------------------------------------------------- building

    /** The tiles of a rectangle, a circle or a path, each with how far it is inside, from 0 at the edge to 1 */
    private fun Given.where(draft: Draft): Map<Pair<Int, Int>, Double> {
        require(listOf("rect", "circle", "path").count(::has) == 1) { "Each change needs one of \"rect\", \"circle\" and \"path\"" }
        part("rect", "x, y, w and l")?.let { rect ->
            val area = rect.area(GameMap.LARGEST * 64)
            return area.tiles.associateWith { (x, y) -> minOf(minOf(x - area.x, area.x + area.w - 1 - x) / (area.w / 2.0), minOf(y - area.y, area.y + area.l - 1 - y) / (area.l / 2.0)).coerceIn(0.0, 1.0) }.filterKeys { (x, y) -> draft.has(x, y) }
        }
        fun near(x: Int, y: Int, reach: Double, far: (Int, Int) -> Double, into: MutableMap<Pair<Int, Int>, Double>) {
            val around = Math.ceil(reach).toInt()
            for (i in x - around..x + around) for (j in y - around..y + around) if (draft.has(i, j)) far(i, j).let { if (it < reach) into.merge(i to j, 1 - it / reach, ::maxOf) }
        }
        val found = LinkedHashMap<Pair<Int, Int>, Double>()
        part("circle", "x, y and r")?.let { circle ->
            val x = circle.must("x")
            val y = circle.must("y")
            val r = circle.part("r") ?: throw IllegalArgumentException("\"r\" is missing")
            require(r in 0.0..256.0) { "\"r\" is from 0 to 256" }
            near(x, y, r + 0.5, { i, j -> hypot((i - x).toDouble(), (j - y).toDouble()) }, found)
            return found
        }
        val path = tiles("path")!!
        val wide = part("width") ?: 1.0
        require(path.isNotEmpty() && path.size <= 200 && path.all { (x, y) -> draft.has(x, y) }) { "\"path\" needs 1 to 200 tiles that are on the map" }
        require(wide in 1.0..64.0) { "\"width\" is from 1 to 64" }
        for ((from, to) in if (path.size == 1) listOf(path[0] to path[0]) else path.zipWithNext()) {
            val steps = maxOf(Math.abs(to.first - from.first), Math.abs(to.second - from.second), 1)
            for (step in 0..steps) {
                val x = from.first + (to.first - from.first) * step / steps.toDouble()
                val y = from.second + (to.second - from.second) * step / steps.toDouble()
                // A path of an even width has its middle between two tiles
                val off = if (wide.toInt() % 2 == 0) 0.5 else 0.0
                near(Math.round(x).toInt(), Math.round(y).toInt(), wide / 2 + 0.01, { i, j -> hypot(i - x - off, j - y - off) }, found)
            }
        }
        return found
    }

    private fun editGround(given: Given): List<JsonObject> {
        val changes = given.list("changes")
        require(changes.isNotEmpty()) { "\"changes\" is empty" }
        return build(given.own()) { draft, _ ->
            for (change in changes) {
                val level = change.level()
                val where = change.where(draft)
                require(where.isNotEmpty()) { "One of the changes is not on the map" }
                val tiles = where.keys.toList()
                change.numbers("underlay")?.let { ids ->
                    require(ids.isNotEmpty()) { "\"underlay\" is empty" }
                    val floors = ids.map { floor(it, false) }
                    for ((x, y) in tiles) draft.set(draft.at(level, x, y), underlay = floors[(patch(x, y) * floors.size).toInt().coerceIn(floors.indices)])
                }
                change.number("overlay")?.let { draft.pave(level, tiles, floor(it, true)) }
                fun mark(name: String, flag: Int, on: Int = level) { change.yes(name)?.let { yes -> for ((x, y) in tiles) draft.at(on, x, y).let { i -> draft.set(i, flags = draft.tile(i)[Draft.FLAGS].let { if (yes) it or flag else it and flag.inv() }) } } }
                mark("blocked", Draft.BLOCKED)
                mark("roof", Draft.ROOF)
                mark("bridge", Draft.BRIDGE, 1)
                val height = change.number("height")
                val raise = change.number("raise")
                require(height == null || raise == null) { "Use \"height\" or \"raise\", not both" }
                if (height == null && raise == null) continue
                require(height == null || height in 0..255 * (level + 1)) { "\"height\" is from 0 to 255, in sixteenths of a tile" }
                val soft = change.yes("soft") ?: (raise != null)
                // A tile has its height at its south west corner, so a flat floor needs those at its far sides too
                val corners = if (soft) where else tiles.flatMap { (x, y) -> listOf(x to y, x + 1 to y, x to y + 1, x + 1 to y + 1) }.filter { (x, y) -> draft.has(x, y) }.associateWith { 1.0 }
                val next = corners.map { (at, inside) ->
                    val now = draft.corner(level, at.first, at.second)
                    val much = if (soft) Draft.ease(inside) else 1.0
                    at to Math.round(if (height != null) now + (height - now) * much else now + raise!! * much).toInt()
                }
                for ((at, high) in next) draft.raise(level, at.first, at.second, high)
            }
            ""
        }
    }

    private fun placeObjects(given: Given): List<JsonObject> {
        val objects = given.list("objects")
        val scatter = given.list("scatter")
        require(objects.size + scatter.size > 0) { "Say what to place in \"objects\" or \"scatter\"" }
        return build(given.own()) { draft, map ->
            val words = ArrayList<String>()
            for (one in objects) {
                val thing = thing(one.must("id"))
                val shape = one.number("shape") ?: thing.shape
                require(shape in thing.shapes) { "Object ${thing.id} has no shape $shape. It has ${thing.shapes.joinToString()}" }
                val rotation = one.number("rotation") ?: 0
                require(rotation in 0..3) { "\"rotation\" is from 0 to 3" }
                val x = one.must("x")
                val y = one.must("y")
                val level = one.level()
                val under = draft.under(thing.id, shape, rotation, x, y)
                require(under.all { (i, j) -> draft.has(i, j) }) { "Object ${thing.id} at $x,$y does not fit on the map" }
                if (shape in 9..11) {
                    // Those that reach over these tiles can have their own corner some tiles away
                    val there = (x - LARGE..under.maxOf { it.first }).flatMap { i -> (y - LARGE..under.maxOf { it.second }).flatMap { draft.on(level, i, it) } }
                    there.firstOrNull { it.shape in 9..11 && !(it.id == thing.id && it.x == x && it.y == y) && draft.under(it.id, it.shape, it.rotation, it.x, it.y).any(under::contains) }?.let { words += "${thing.id} at $x,$y stands in ${it.id} ${name(it.id)} at ${it.x},${it.y}." }
                }
                draft.place(thing.id, shape, rotation, level, x, y)
            }
            for (one in scatter) {
                val some = one.numbers("ids").orEmpty().map(::thing)
                require(some.isNotEmpty()) { "\"ids\" is missing" }
                val count = one.must("count")
                require(count in 1..5000) { "\"count\" is from 1 to 5000" }
                val level = one.level()
                val random = Random(one.number("seed") ?: (map.highest + words.size))
                val done = draft.scatter(some, one.where(draft).keys.toList(), level, count, one.yes("on_paths") ?: false, random)
                if (done < count) words += "There was only room for $done of $count."
            }
            words.take(20).joinToString("\n") + if (words.size > 20) "\nAnd ${words.size - 20} more like that." else ""
        }
    }

    private fun buildRoom(given: Given): List<JsonObject> = build(given.own()) { draft, map ->
        val area = given.area(64).on(map)
        val floor = given.number("floor")?.let { floor(it, true) }
        val doors = given.list("doors").map { door -> Draft.Door(door.must("x"), door.must("y"), door.number("id")?.also { require(0 in thing(it).shapes) { "Object $it cannot stand in a wall: it does not have shape 0" } }) }
        draft.room(thing(given.must("wall")), given.level(), area.x, area.y, area.w, area.l, floor, given.yes("roof") ?: true, doors)
        ""
    }

    private fun removeObjects(given: Given): List<JsonObject> = build(given.own()) { draft, map ->
        val numbers = given.numbers("numbers")
        if (numbers != null) {
            require(listOf("x", "y", "w", "l", "level", "kinds").none(given::has)) { "Use \"numbers\" or an area, not both" }
            val missing = numbers.filter { map.get(it) == null }
            require(missing.isEmpty()) { "The map has no objects with these numbers: ${missing.take(10).joinToString()}. read_area says which there are" }
            numbers.forEach { draft.remove(map.get(it)!!) }
            return@build ""
        }
        val area = given.area(GameMap.LARGEST * 64).on(map)
        val level = if (given.has("level")) given.level() else null
        val kinds = given.texts("kinds")
        kinds?.find { it !in KINDS }?.let { throw IllegalArgumentException("\"kinds\" has no \"$it\". There are: ${KINDS.keys.joinToString()}") }
        map.objects(area.x, area.y, area.x + area.w - 1, area.y + area.l - 1).filter { one -> (level == null || one.level == level) && (kinds == null || kinds.any { KINDS.getValue(it)(one.shape) }) }.forEach(draft::remove)
        ""
    }

    private fun copyArea(given: Given): List<JsonObject> {
        val from = given.map("from")
        val area = given.area(COPY)
        val x = given.must("to_x")
        val y = given.must("to_y")
        return build(given.own()) { draft, map ->
            Area(x, y, area.w, area.l).on(map)
            studio().read(from) { land -> draft.copy(area.on(land).let { land }, area.x, area.y, area.w, area.l, x, y, given.yes("heights") ?: true) }
            ""
        }
    }

    private fun copyBuilding(given: Given): List<JsonObject> {
        val from = given.map("from")
        val things = things()

        fun find(land: Land): Draft.Building {
            Area(given.must("x"), given.must("y"), 1, 1).on(land)
            return requireNotNull(Draft.building(land, things, given.must("x"), given.must("y"))) { "There is no roof over this tile. Choose one in the middle of a building, or use copy_area" }
        }

        /** @param x where its south west corner is, or comes */
        fun about(house: Draft.Building, x: Int, y: Int): String {
            val doors = house.objects.filter { it.level == 0 && (it.shape == 0 || it.shape == 9) && things[it.id]?.options.orEmpty().any { option -> option == "Open" || option == "Close" } }
            return "${house.w} by ${house.l} tiles, at ${Area(x, y, house.w, house.l)}. " + if (doors.isEmpty()) "It has no doors on the ground." else "Doors: " + doors.joinToString { "${it.x - house.x + x},${it.y - house.y + y} at the ${listOf("west", "north", "east", "south")[it.rotation]} side of that tile" } + "."
        }

        if (!given.has("map")) return listOf(text(studio().read(from) { land -> find(land).let { "The building is " + about(it, it.x, it.y) + " Nothing was copied: say \"map\", \"to_x\" and \"to_y\" for that." } }))
        val x = given.must("to_x")
        val y = given.must("to_y")
        return build(given.own()) { draft, map ->
            studio().read(from) { land ->
                val house = find(land)
                Area(x, y, house.w, house.l).on(map)
                draft.copy(land, house.x, house.y, house.w, house.l, x, y, true, house)
                "The building is " + about(house, x, y)
            }
        }
    }

    private fun setDetails(given: Given): List<JsonObject> {
        val id = given.own()
        val studio = studio()
        val people = studio.all.people.associateBy { it.id }
        if (given.yes("real_place") == true) requireNotNull(studio.origin(studio.map(id))) { "This map was not copied from a place in the game, so it has no real place" }
        if (given.all.keySet().any { it != "map" }) studio.change(id) { map ->
            fun <T> next(name: String, now: List<T>, more: List<T>): List<T>? = if (more.isEmpty() && name !in given.texts("clear").orEmpty()) null else (if (name in given.texts("clear").orEmpty()) emptyList() else now) + more
            given.texts("clear")?.find { it !in listOf("npcs", "links", "lamps") }?.let { throw IllegalArgumentException("\"clear\" can have npcs, links and lamps, but not \"$it\"") }
            val npcs = next("npcs", map.npcs, given.list("add_npcs").map { one ->
                val person = people[one.must("id")] ?: throw IllegalArgumentException("There is no NPC ${one.must("id")}. Use search to find one")
                require(map.tiles.has(one.must("x") + person.size - 1, one.must("y") + person.size - 1)) { "NPC ${person.id} does not fit on the map at ${one.must("x")},${one.must("y")}" }
                Npc(person.id, one.level(), one.must("x"), one.must("y"), one.number("direction") ?: 4)
            })
            npcs?.groupBy { Triple(it.level, it.x, it.y) }?.values?.find { it.size > 1 }?.first()?.let { throw IllegalArgumentException("There are two NPCs at ${it.x},${it.y}") }
            val links = next("links", map.links, given.list("add_links").map { one ->
                val to = if (one.has("to_map")) one.map("to_map") else id
                val link = Link(one.level(), one.must("x"), one.must("y"), to, one.number("to_level") ?: 0, one.must("to_x"), one.must("to_y"))
                require(to != id || map.tiles.has(link.toX, link.toY)) { "The link leads to ${link.toX},${link.toY}, which is not on the map" }
                link
            })
            val lamps = next("lamps", map.lamps, given.list("add_lamps").map { one ->
                val lamp = LAMPS[one.text("kind") ?: "torch"] ?: throw IllegalArgumentException("There is no such lamp. There are: ${LAMPS.keys.joinToString()}")
                lamp.copy(level = one.level(), x = one.must("x") * Lamp.TILE + Lamp.TILE / 2, y = one.must("y") * Lamp.TILE + Lamp.TILE / 2, reach = one.number("reach") ?: lamp.reach, phase = Math.floorMod(one.must("x") * 3 + one.must("y"), 8))
            })
            val sky = given.part("sky", "the light and the fog")?.let { sky(it, map.sky) }
            val start = given.numbers("start")
            require(start == null || start.size == 3) { "\"start\" is a list of the level, x and y" }
            Studio.Change(npcs = npcs, links = links, lamps = lamps, sky = sky, start = start?.toIntArray(), name = given.text("name"), replaces = given.yes("real_place"))
        }
        return listOf(text(studio.read(id) { map ->
            map as GameMap
            "\"${map.name}\". Players arrive at level ${map.start[0]}, ${map.start[1]},${map.start[2]}.\n" +
                "NPCs: " + map.npcs.joinToString("; ") { "${it.id} ${people[it.id]?.name} at ${it.x},${it.y} level ${it.level}" }.ifEmpty { "none" } + "\n" +
                "Links: " + map.links.joinToString("; ") { "${it.x},${it.y} level ${it.level} to ${if (it.map == id) "" else "${it.map} "}${it.toX},${it.toY} level ${it.toLevel}" }.ifEmpty { "none" } + "\n" +
                "Lamps: " + map.lamps.joinToString("; ") { "${it.x / Lamp.TILE},${it.y / Lamp.TILE} level ${it.level}" }.ifEmpty { "none" } + "\n" +
                "Sky: ${GSON.toJson(map.sky)}" + if (map.replaces) "\nIn the game it takes the place of the land that it was copied from." else ""
        }))
    }

    /** All that is not said stays as it is */
    private fun sky(given: Given, now: Sky): Sky {
        fun colour(name: String, usual: Int) = given.text(name)?.let { text -> Regex("#[0-9a-fA-F]{6}").matchEntire(text)?.value?.drop(1)?.toInt(16) ?: throw IllegalArgumentException("\"$name\" has to be a colour such as #ffe2b8") } ?: usual
        fun light(name: String, usual: Double) = (given.part(name) ?: usual).also { require(it in 0.0..3.0) { "\"$name\" is from 0 to 3" } }
        given.all.keySet().find { it !in SKY }?.let { throw IllegalArgumentException("The sky has no \"$it\". It has: ${SKY.joinToString()}") }
        val sun = given.numbers("sun_from") ?: listOf(now.sunX, now.sunY, now.sunZ)
        require(sun.size == 3 && sun.all { it in -500..500 } && sun[1] < 0) { "\"sun_from\" is east, up and north, each from -500 to 500, and up is less than 0" }
        val fog = given.number("fog_range") ?: now.fogRange
        require(fog in 0..6000) { "\"fog_range\" is from 0 to 6000" }
        return now.copy(sunColour = colour("sun_colour", now.sunColour), ambient = light("ambient", now.ambient), sun = light("sun", now.sun), shade = light("shade", now.shade), sunX = sun[0], sunY = sun[1], sunZ = sun[2], fogColour = colour("fog_colour", now.fogColour), fogRange = fog)
    }

    // --------------------------------------------------------------------------------------------------------- what an agent is told

    private val tools = listOf(
        Tool("list_maps", "The maps that the user has, with their ids and sizes, and which cache is open.", """{"type":"object","properties":{}}""", false) { listMaps() },
        Tool("create_map", "Makes a new map of flat ground, or a copy of a place of the game. Always make a new map unless the user names one of theirs.", schema("name",
            "name" to """{"type":"string"}""", "w" to """{"type":"integer","minimum":1,"maximum":4,"description":"Squares of 64 tiles from west to east. Default 1"}""", "l" to """{"type":"integer","minimum":1,"maximum":4,"description":"Squares of 64 tiles from south to north. Default 1"}""",
            "ground" to """{"type":"integer","description":"The underlay everywhere. Default $GRASS, which is grass"}""", "copy_x" to """{"type":"integer","description":"A tile of the world. The squares from the one that it is on are copied"}""", "copy_y" to INT), true, ::createMap),
        Tool("search", "Finds things to build with. Those that the game uses most come first. Many walls and roofs have no name: search with an empty query and a shape, or use read_area on a building of the game to see what it is made of.", schema("kind",
            "kind" to """{"type":"string","enum":["object","npc","underlay","overlay","place","sign"],"description":"underlay is soft ground such as grass; overlay lies on it, such as paths and water; place is a name of the world map with its tile"}""",
            "query" to """{"type":"string","description":"Words of the name and of what players can do with it, or a number. For floors a colour such as #8a7a5a, or water"}""",
            "shape" to """{"type":"integer","description":"Only objects that have this shape: 0 wall or door, 4 on a wall, 10 standing, 12 to 21 roof, 22 on the ground"}""", "limit" to INT), false, ::search),
        Tool("look", "A picture of a map, or of the world of the game, as its small map shows it, with the numbers of the tiles. Look after each step to check your work.", schema("map",
            "map" to MAP_OR_WORLD, "x" to """{"type":"integer","description":"With y, w and l: only this area, up to $LOOK by $LOOK tiles of the world. Leave them out to see a whole map"}""", "y" to INT, "w" to INT, "l" to INT, "level" to LEVEL), false, ::look),
        Tool("read_area", "Exactly what is on up to $READ by $READ tiles of a map or of the world: floors, heights, marks, and each object. Use it on buildings of the game to learn how they are made.", schema("map x y w l",
            "map" to MAP_OR_WORLD, "x" to INT, "y" to INT, "w" to INT, "l" to INT, "level" to LEVEL), false, ::readArea),
        Tool("edit_ground", "Changes floors, heights and marks. The changes are done one after the other. Edges of overlays are made smooth.", schema("map changes", "map" to MAP, "changes" to """{"type":"array","items":{"type":"object","properties":{$WHERE,"level":$LEVEL,
            "underlay":{"type":["integer","array"],"items":{"type":"integer"},"description":"The soft ground. Several numbers are mixed in natural patches"},"overlay":{"type":"integer","description":"Path, floor or water. -1 takes it away. Water is blocked by itself"},
            "height":{"type":"integer","description":"The height from the very bottom, in sixteenths of a tile"},"raise":{"type":"integer","description":"This much higher, or lower if it is less than 0"},"soft":{"type":"boolean","description":"Whether the height runs out to the edge, as a hill does. Default true for raise and false for height"},
            "blocked":{"type":"boolean","description":"Whether players cannot walk there"},"roof":{"type":"boolean","description":"Hides what is above while a player stands there"},"bridge":{"type":"boolean","description":"Players on level 0 walk on level 1 there"}}}}"""), true, ::editGround),
        Tool("place_objects", "Puts objects on a map: each at its own tile, or many spread over an area where there is room, for forests, flowers and rocks.", schema("map", "map" to MAP,
            "objects" to """{"type":"array","items":{"type":"object","required":["id","x","y"],"properties":{"id":$INT,"x":{"type":"integer","description":"The south west tile of the object"},"y":$INT,"level":$LEVEL,"rotation":{"type":"integer","minimum":0,"maximum":3,"description":"$TURNS"},"shape":{"type":"integer","description":"Default is the one that it mostly has in the game"}}}}""",
            "scatter" to """{"type":"array","items":{"type":"object","required":["ids","count"],"properties":{"ids":{"type":"array","items":{"type":"integer"}},"count":$INT,$WHERE,"level":$LEVEL,"on_paths":{"type":"boolean","description":"Whether they can stand on overlays too. Default false"},"seed":{"type":"integer"}}}}"""), true, ::placeObjects),
        Tool("build_room", "Builds the four walls of a room with the right corners, and doors, a floor and the mark that hides what is above. It has no roof. For a house, copy_building often looks better.", schema("map x y w l wall", "map" to MAP, "x" to INT, "y" to INT, "w" to INT, "l" to INT, "level" to LEVEL,
            "wall" to """{"type":"integer","description":"An object with shape 0"}""", "floor" to """{"type":"integer","description":"An overlay for the floor"}""", "roof" to """{"type":"boolean","description":"Whether what is above hides for players inside. Default true"}""",
            "doors" to """{"type":"array","items":{"type":"object","required":["x","y"],"properties":{"x":{"type":"integer","description":"A tile of the room beside a wall, not in a corner"},"y":$INT,"id":{"type":"integer","description":"A door, which is an object with shape 0. Without it there is a gap"}}}}"""), true, ::buildRoom),
        Tool("remove_objects", "Takes objects off a map: those with some numbers of read_area, or those in an area.", schema("map", "map" to MAP, "numbers" to """{"type":"array","items":{"type":"integer"}}""", "x" to INT, "y" to INT, "w" to INT, "l" to INT,
            "level" to """{"type":"integer","minimum":0,"maximum":3,"description":"Only this level. Default is all of them"}""", "kinds" to """{"type":"array","items":{"type":"string","enum":[${KINDS.keys.joinToString { "\"$it\"" }}]},"description":"Default is all of them"}"""), true, ::removeObjects),
        Tool("copy_building", "Copies one whole building with its walls, roof, furniture and all levels, but nothing around it. Houses that touch count as one. Leave out \"map\" to only hear how large it is and where its doors are, before you choose a place. The best way to get houses that look real: find a town with search, look at it, and choose a tile in the middle of a house.", schema("from x y",
            "from" to MAP_OR_WORLD, "x" to """{"type":"integer","description":"A tile inside of the building"}""", "y" to INT, "map" to MAP, "to_x" to """{"type":"integer","description":"Where its south west corner comes"}""", "to_y" to INT), true, ::copyBuilding),
        Tool("copy_area", "Copies up to $COPY by $COPY tiles with floors, heights and objects on all levels, from the world of the game or from a map, in the place of what is there. For streets, docks and gardens. A house is cut off at the edge of the area, so use copy_building for those.", schema("from x y w l map to_x to_y",
            "from" to MAP_OR_WORLD, "x" to INT, "y" to INT, "w" to INT, "l" to INT, "map" to MAP, "to_x" to """{"type":"integer","description":"Where its south west corner comes"}""", "to_y" to INT, "heights" to """{"type":"boolean","description":"Default true. With false the ground keeps its heights"}"""), true, ::copyArea),
        Tool("set_details", "Changes the name, where players arrive, NPCs, links, lamps and the sky, and says what there is. With only \"map\" it changes nothing.", schema("map", "map" to MAP, "name" to """{"type":"string"}""", "real_place" to """{"type":"boolean","description":"Only for a copy of a place of the game: whether it goes there when the user puts it into the game, in the place of the land there. Otherwise it gets an empty place, far from everything. Only if the user wants it"}""", "start" to """{"type":"array","items":{"type":"integer"},"description":"Level, x and y of where players arrive"}""",
            "clear" to """{"type":"array","items":{"type":"string","enum":["npcs","links","lamps"]},"description":"Takes all of these away first"}""",
            "add_npcs" to """{"type":"array","items":{"type":"object","required":["id","x","y"],"properties":{"id":$INT,"x":$INT,"y":$INT,"level":$LEVEL,"direction":{"type":"integer","minimum":0,"maximum":7,"description":"0 north, 2 east, 4 south, 6 west"}}}}""",
            "add_links" to """{"type":"array","description":"Tiles such as those of ladders that take players somewhere else","items":{"type":"object","required":["x","y","to_x","to_y"],"properties":{"x":$INT,"y":$INT,"level":$LEVEL,"to_map":{"type":"string","description":"Default is the same map. world is the world of the game"},"to_x":$INT,"to_y":$INT,"to_level":$LEVEL}}}""",
            "add_lamps" to """{"type":"array","description":"Light on the ground around a tile. Put one at each torch, candle and fire","items":{"type":"object","required":["x","y"],"properties":{"x":$INT,"y":$INT,"level":$LEVEL,"kind":{"type":"string","enum":[${LAMPS.keys.joinToString { "\"$it\"" }}]},"reach":{"type":"integer","minimum":0,"maximum":${Lamp.FARTHEST}}}}}""",
            "sky" to """{"type":"object","description":"Day is ambient 1.15, sun 0.7, shade 1.2 and no fog. Night is sun_colour #8fa6e8, ambient 0.62, sun 0.35, shade 0.8, fog_colour #0b1024, fog_range 1400","properties":{"sun_colour":{"type":"string"},"ambient":{"type":"number"},"sun":{"type":"number"},"shade":{"type":"number"},"sun_from":{"type":"array","items":{"type":"integer"}},"fog_colour":{"type":"string"},"fog_range":{"type":"integer"}}}"""), true, ::setDetails),
    )

    private companion object {
        /** The newest first */
        val VERSIONS = listOf("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")
        val GSON = Gson()

        const val NONE = -1
        const val GRASS = 48

        /** The most tiles at each side */
        const val LOOK = 192
        const val READ = 64
        const val COPY = 128

        /** The most objects that are written down at once */
        const val MOST = 800

        /** No object is larger than that */
        const val LARGE = 12

        /** The dots of a tile on the small map, the size of a picture, and the room for numbers beside it */
        const val DOTS = 4
        const val SIDE = 1000
        const val EDGE = 36
        val LINES = Color(255, 255, 255, 50)

        val SIGNS = ('a'..'z') + ('A'..'Z') + ('0'..'9')
        val SKY = listOf("sun_colour", "ambient", "sun", "shade", "sun_from", "fog_colour", "fog_range")

        val KINDS = linkedMapOf<String, (Int) -> Boolean>("walls" to { Draft.slot(it) == Draft.WALL }, "on_walls" to { Draft.slot(it) == Draft.ON_WALL }, "things" to { it == 10 || it == 11 }, "roofs" to { it in Draft.ROOFS }, "on_ground" to { Draft.slot(it) == Draft.LOW })

        /** The same as in tools.js. Their colours are those of the palette of the client. */
        val LAMPS = linkedMapOf("torch" to lamp(0xffa040, 28, 220, 3, 6), "candle" to lamp(0xffc060, 14, 144, 2, 11), "fire" to lamp(0xff7828, 36, 96, 4, 8), "white" to lamp(0xfff0d8, 36, 384, 4, 0), "moon" to lamp(0x7898ff, 30, 512, 6, 0),
            "magic" to lamp(0xb060ff, 36, 144, 3, 14), "poison" to lamp(0x68ff58, 30, 112, 3, 14), "lava" to lamp(0xff4010, 42, 64, 4, 16))

        /** See colourOf in lamps.js: 6 bits for the hue, 3 for how strong it is and 7 for how bright. The client makes its colours brighter by a power of 0.7. */
        fun lamp(rgb: Int, bright: Int, high: Int, reach: Int, flicker: Int): Lamp {
            val (r, g, b) = listOf(16, 8, 0).map { Math.pow((rgb shr it and 255) / 255.0, 1 / 0.7) }
            val most = maxOf(r, g, b)
            val least = minOf(r, g, b)
            val strong = (most - least) / (most + least)
            val hue = when (most) { r -> ((g - b) / (most - least) + 6) % 6; g -> (b - r) / (most - least) + 2; else -> (r - g) / (most - least) + 4 }
            return Lamp(0, 0, 0, high, reach, minOf(63, (hue / 6 * 64).toInt()) shl 10 or (minOf(7, (strong * 8).toInt()) shl 7) or bright, flicker)
        }

        /** From 0 to 1, in patches of some tiles. It is always the same for a tile, so that painting it again changes nothing. */
        fun patch(x: Int, y: Int): Double {
            fun random(i: Int, j: Int): Double { var h = i * 374761393 + j * 668265263; h = (h xor (h ushr 13)) * 1103515245; return ((h xor (h ushr 16)) and 0xffff) / 65536.0 }
            fun smooth(size: Double): Double {
                val i = Math.floor(x / size).toInt()
                val j = Math.floor(y / size).toInt()
                val a = Draft.ease(x / size - i)
                val b = Draft.ease(y / size - j)
                return (random(i, j) * (1 - a) + random(i + 1, j) * a) * (1 - b) + (random(i, j + 1) * (1 - a) + random(i + 1, j + 1) * a) * b
            }
            // The middle comes up most, so it is stretched to give all floors a share
            return ((smooth(9.0) * 0.6 + smooth(3.2) * 0.4 - 0.5) * 1.6 + 0.5).coerceIn(0.0, 0.999)
        }

        fun json(vararg parts: Pair<String, Any>) = JsonObject().apply { for ((name, value) in parts) add(name, if (value is JsonElement) value else if (value is List<*>) JsonArray().also { list -> value.forEach { list.add(it as? JsonElement ?: GSON.toJsonTree(it)) } } else GSON.toJsonTree(value)) }
        fun text(words: String) = json("type" to "text", "text" to words)
        fun image(png: ByteArray) = json("type" to "image", "data" to Base64.getEncoder().encodeToString(png), "mimeType" to "image/png")

        const val INT = """{"type":"integer"}"""
        const val LEVEL = """{"type":"integer","minimum":0,"maximum":3,"description":"Default 0, the ground"}"""
        const val MAP = """{"type":"string","description":"The id of a map"}"""
        const val MAP_OR_WORLD = """{"type":"string","description":"The id of a map, or world for the world of the game"}"""
        const val TURNS = "How often it is turned clockwise. A wall is at the west side of its tile with 0, north with 1, east with 2 and south with 3"
        const val WHERE = """"rect":{"type":"object","required":["x","y","w","l"],"properties":{"x":$INT,"y":$INT,"w":$INT,"l":$INT}},"circle":{"type":"object","required":["x","y","r"],"properties":{"x":$INT,"y":$INT,"r":{"type":"number"}}},
            "path":{"type":"array","items":{"type":"array","items":{"type":"integer"}},"description":"Tiles that a line goes along, such as [[3,4],[20,9]]"},"width":{"type":"number","description":"How wide the path is. Default 1"}"""

        /** @param needed the names that have to be there, with spaces between them */
        fun schema(needed: String, vararg parts: Pair<String, String>) = """{"type":"object","required":[${needed.split(' ').joinToString { "\"$it\"" }}],"properties":{${parts.joinToString { (name, what) -> "\"$name\":$what" }}}}"""

        val HOW = """
            Builds maps for RuneScape, revision ${About.revision}. Everything is saved by itself. The user can have the map open and see each step, and Ctrl+Z there takes back a step.

            Tiles: x goes east and y goes north. A map starts with 0,0 at its south west corner. Areas are x, y, w (tiles to the east) and l (tiles to the north). The world of the game is the map "world" with its own tiles, such as 3222,3218 in Lumbridge. It can only be looked at and copied from.
            Levels: 0 is the ground, and 1 to 3 are the floors above it.
            Floors: each tile has an underlay (grass, sand, snow) and can have an overlay on it (path, wooden floor, water). They have no names. Underlay 48 is grass, 61 sand, 25 snow and 148 the ground of a cave. Search for water, or for colours. To find a path that fits, read_area on a road of the game.
            Heights: in sixteenths of a tile. A level is about 30 above the one below. Water and buildings need flat ground: make it level first. A hill is 20 to 80 high.
            Objects: an id, a shape, a rotation and the south west tile. A tile holds one wall on each level.

            How to work: decide on a layout with tiles first. Then ground and heights, water, paths, buildings, trees and small things, and last NPCs, lamps and where players arrive. Look after each step and repair what is wrong.
            To look like the game, study it: search for a place, look at the world there, read_area to learn the ids of its walls, floors and roofs, or take a building with copy_building.
            Leave paths to doors free, and put the start on a tile where players can walk.
            You cannot delete maps or put them into the game. The user does that in the map maker.
        """.trimIndent()
    }
}
