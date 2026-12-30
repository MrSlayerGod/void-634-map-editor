package org.redrune.maps

import com.google.gson.Gson
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Shows the editor to the browser of this computer. Nobody else can reach it: it only listens to this computer, and does not answer to
 * other websites that are open in the same browser.
 */
class Api(private val caches: Caches, private val serverRuns: () -> Boolean, port: Int, private val webFolder: File?) {

    /** The cache that was loaded, which can be the one of the server. Nothing is open before someone chooses. */
    @Volatile var open: Studio? = null
        private set

    private val studio get() = open ?: throw Wrong("Load a cache first")

    private val gson = Gson()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 64)
    val address = "http://127.0.0.1:${server.address.port}/"

    /** When the page was last heard of, or 0 before it was */
    @Volatile var heard = 0L
        private set

    /** What is only worked out once for a cache */
    private var things = lazyOf(ByteArray(0))
    private var lights = lazyOf(ByteArray(0))
    private var areas: Lazy<List<Any>> = lazyOf(emptyList())

    private fun begin() {
        things = lazy { things() }
        lights = lazy { lights() }
        areas = lazy { areas() }
    }

    private fun things() = studio.all.run { gson.toJson(mapOf("things" to things, "people" to people, "underlays" to underlays, "overlays" to overlays, "places" to places, "signs" to signs, "carriers" to carriers,
        "world" to listOf(left, bottom, width, height))).toByteArray() }

    /** The maps of the world map window, with the surface first. Some have the same name, such as the three cellars of the tutorial. */
    private fun areas(): List<Any> {
        val all = studio.scene { it.worldAreas() }.sortedWith(compareBy({ it.name }, { it.id }))
        val surface = all.find { area -> area.parts.any { it[1] == it[5] && it[2] == it[6] && LUMBRIDGE.first in it[1]..it[3] && LUMBRIDGE.second in it[2]..it[4] } }
        val sorted = listOfNotNull(surface) + (all - setOfNotNull(surface))
        return sorted.map { area ->
            val same = sorted.filter { it.name == area.name }
            mapOf("id" to area.id, "name" to if (same.size == 1) area.name else "${area.name} ${same.indexOf(area) + 1}", "x" to area.x, "y" to area.y, "w" to area.width, "h" to area.height,
                "startX" to area.startX, "startY" to area.startY, "parts" to area.parts)
        }
    }

    /** The palette of the client, the numbers it flickers by, and then each way to flicker of the cache in four numbers */
    private fun lights(): ByteArray {
        val all = studio.scene { it.lights() }
        val out = ByteBuffer.allocate((all.palette.size + all.noise.size + all.types.size * 4) * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (numbers in listOf(all.palette, all.noise) + all.types) numbers.forEach(out::putInt)
        return out.array()
    }

    /** Agents such as Claude build here, see [Mcp] */
    private val mcp = Mcp {
        open ?: caches.last()?.let { load(it); open } ?: throw IllegalArgumentException("No cache is open. Ask the user to press \"Load cache\" in the map maker first")
    }

    init {
        begin()
        server.executor = Executors.newVirtualThreadPerTaskExecutor()
        server.createContext("/") { exchange -> exchange.use { answer(it) } }
        server.start()
    }

    fun stop() = server.stop(0)

    private fun HttpExchange.use(block: (HttpExchange) -> Unit) { try { block(this) } finally { close() } }

    private open class Wrong(message: String) : Exception(message)

    /** What a page shows is not what is open here any more, so it has to stop */
    private class Gone(message: String) : Wrong(message)

    /** The page that opened each map last. Two of them would give the same numbers to other objects, and so would
     * one from before this program was started: the numbers are new each time a map is loaded. */
    private val owners = ConcurrentHashMap<String, String>()

    private fun answer(exchange: HttpExchange) {
        try {
            val host = exchange.requestHeaders.getFirst("Host")
            val origin = exchange.requestHeaders.getFirst("Origin")
            val own = address.removeSuffix("/")
            if ("http://$host" != own || origin != null && origin != own) return exchange.send(403, "text/plain", "No".toByteArray())
            val path = exchange.requestURI.path
            if (path == "/mcp") return agent(exchange)
            if (!path.startsWith("/api/")) return page(exchange, path)
            heard = System.currentTimeMillis()
            val query = exchange.requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }.associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) } + (PAGE to exchange.requestHeaders.getFirst(PAGE).orEmpty())
            // A page that still shows another cache must not change the maps of this one
            if (exchange.requestHeaders.getFirst("X-Cache").let { it != null && it != open?.game?.id }) throw Gone("Another cache was loaded in the map maker, or it was started again.")
            val result = if (exchange.requestMethod == "POST") {
                if (exchange.requestHeaders.getFirst("X-Maps") == null) return exchange.send(403, "text/plain", "No".toByteArray())
                post(path.removePrefix("/api/"), query, exchange.requestBody.readNBytes(LARGEST))
            } else get(path.removePrefix("/api/"), query)
            when (result) {
                is Picture -> exchange.send(200, "image/png", result.data)
                is ByteArray -> exchange.send(200, "application/octet-stream", result)
                is Text -> exchange.send(200, "application/json", result.data)
                is Download -> { exchange.responseHeaders["Content-Disposition"] = "attachment; filename=\"${result.name}\""; exchange.send(200, "application/octet-stream", result.data) }
                else -> exchange.send(200, "application/json", gson.toJson(result).toByteArray())
            }
        } catch (e: Exception) {
            // The page shows these words to the user
            if (e !is Wrong && e !is IllegalArgumentException && e !is java.io.IOException) e.printStackTrace()
            try { exchange.send(if (e is Gone) 409 else 400, "application/json", gson.toJson(mapOf("error" to (e.message ?: "Something went wrong: $e"))).toByteArray()) } catch (_: java.io.IOException) {}
        }
    }

    private fun agent(exchange: HttpExchange) {
        heard = System.currentTimeMillis()
        // Nothing is ever sent by itself, so there is nothing to listen to
        if (exchange.requestMethod != "POST") { exchange.responseHeaders["Allow"] = "POST"; return exchange.send(405, "text/plain", "Only POST".toByteArray()) }
        val answer = mcp.answer(exchange.requestBody.readNBytes(LARGEST).toString(Charsets.UTF_8))
        heard = System.currentTimeMillis()
        exchange.send(if (answer == null) 202 else 200, "application/json", answer.orEmpty().toByteArray())
    }

    private class Picture(val data: ByteArray)
    private class Text(val data: ByteArray)
    private class Download(val name: String, val data: ByteArray)

    private fun HttpExchange.send(code: Int, type: String, data: ByteArray) {
        responseHeaders["Content-Type"] = if (type.startsWith("text/") || type == "application/json") "$type; charset=utf-8" else type
        responseHeaders["Cache-Control"] = "no-store"
        responseHeaders["X-Content-Type-Options"] = "nosniff"
        sendResponseHeaders(code, if (data.isEmpty()) -1 else data.size.toLong())
        if (data.isNotEmpty()) responseBody.write(data)
    }

    private fun page(exchange: HttpExchange, path: String) {
        val name = if (path == "/") "index.html" else path.removePrefix("/")
        val type = TYPES[name.substringAfterLast('.')]
        val data = if (type == null || ".." in name) null else if (webFolder != null) File(webFolder, name).takeIf { it.isFile }?.readBytes() else javaClass.getResourceAsStream("/web/$name")?.use { it.readBytes() }
        if (data == null) return exchange.send(404, "text/plain", "Not found".toByteArray())
        // The page has to know from its first moment which game it is for
        exchange.send(200, type!!, if (name == "index.html") data.toString(Charsets.UTF_8).replace("data-revision=\"${About.USUAL}\"", "data-revision=\"${About.revision}\"").replace("<title>Map maker<", "<title>${About.name}<").toByteArray() else data)
    }

    private fun Map<String, String>.text(name: String) = this[name] ?: throw Wrong("$name is missing")
    private fun Map<String, String>.number(name: String) = text(name).toIntOrNull() ?: throw Wrong("$name is not a number")

    private fun get(what: String, query: Map<String, String>): Any = when (what) {
        "ping" -> mapOf("maps" to open?.game?.cache?.canonicalPath.orEmpty(), "home" to caches.home.canonicalPath)
        "start" -> if (open == null) mapOf("maps" to emptyList<Any>()) else mapOf("maps" to studio.store.list().map(::entry), "server" to (studio.game.isServer && serverRuns()), "cache" to describe(studio.game) + mapOf("locked" to studio.isLocked, "keys" to studio.game.keys.path))
        "about" -> mapOf("version" to About.version, "revision" to About.revision, "files" to caches.root.path, "own" to !caches.hasServer)
        "caches" -> caches.list().sortedByDescending { it.id == caches.last()?.id }.map { describe(it) + mapOf("maps" to Store(it.maps, Water(emptySet())).list().map { map -> mapOf("id" to map.id, "name" to map.name, "w" to map.squaresX, "h" to map.squaresY) }) }
        "progress" -> mapOf("progress" to studio.progress, "doing" to studio.installing?.let { mapOf("part" to it.part, "text" to it.text) })
        "things" -> Text(things.value)
        "world.png" -> { studio.all; Picture(studio.picture()) }
        "worldareas" -> areas.value
        "worldnames" -> studio.scene { it.worldNames(query.number("area")) }.map { mapOf("text" to it.text, "x" to it.x, "y" to it.y, "size" to it.size, "colour" to it.colour) }
        "worldmap" -> Picture(studio.worldMap(query.number("area"), query.number("x"), query.number("y"), query.number("tiles"), query.number("dots"), query["names"] == "1"))
        "picture" -> Picture(query["time"]?.let { studio.picture(query.text("id"), it) } ?: studio.picture(studio.map(query.text("id"))))
        "map" -> info(studio.begin(query.text("id"))).also { owners[query.text("id")] = query.text(PAGE) }
        "agent" -> studio.map(query.text("id")).let { map -> studio.steps(map, query.number("since")).let { (now, steps) -> mapOf("now" to now, "steps" to steps?.map { mapOf("change" to it.change, "chunks" to chunks(map, it.pieces)) }) } }
        "land" -> if (query["id"] != null) studio.land(studio.map(query.text("id"))) else studio.land(query.number("x"), query.number("y"), query.number("w"), query.number("h"))
        "plan" -> Picture(if (query["id"] != null) studio.plan(studio.map(query.text("id")), query.number("level")) else studio.plan(query.number("x"), query.number("y"), query.number("w"), query.number("h"), query.number("level")))
        "patches" -> Picture(studio.plan(studio.map(query.text("id")), query.number("level"), query.text("pieces").split(",").map { one -> one.split(".").map { it.toIntOrNull() ?: throw Wrong("$one is no piece") }.let { (it.getOrNull(0) ?: 0) to (it.getOrNull(1) ?: -1) } }))
        "mark" -> Picture(studio.mark(query.text("name"), query.number("number")) ?: throw Wrong("There is no picture ${query["name"]}"))
        "signs" -> if (query["id"] != null) studio.signs(studio.map(query.text("id")), query.number("level")) else studio.signs(query.number("x"), query.number("y"), query.number("w"), query.number("h"), query.number("level"))
        "sign" -> Picture(studio.sign(query.number("id")) ?: throw Wrong("There is no sign ${query["id"]}"))
        "sky" -> studio.sky(query.number("x"), query.number("y"))
        "lamps" -> studio.lamps(query.number("x"), query.number("y"), query.number("w"), query.number("h"))
        "lights" -> lights.value
        "chunk" -> studio.chunk(query.text("id"), query.number("x"), query.number("y"))
        "object" -> studio.scene { it.`object`(query.number("id"), query.number("shape"), query.number("rotation")) }
        "values" -> studio.scene { it.objectValues(query.number("id")) }
        "npc" -> studio.scene { it.npc(query.number("id")) }
        "poses" -> if (query["npc"] != null) studio.scene { it.npcPoses(query.number("npc"), query.number("stance"), query.number("way")) }
            else studio.scene { it.objectPoses(query.number("object"), query.number("shape"), query.number("rotation")) }
        "texture" -> texture(query.number("id"))
        "ripples" -> studio.scene { it.ripples() }
        "mirror" -> studio.scene { it.mirror() }
        "saved" -> studio.map(query.text("id")).let { mapOf("saved" to studio.isSaved(it), "part" to studio.partSaved(it)) }
        "pieces" -> studio.store.pieces()
        "lists" -> studio.store.lists()
        "piece" -> Text(studio.store.piece(query.text("name")))
        "history" -> studio.store.copies(query.text("id")).map { it.name.removeSuffix(".map") }
        "export" -> studio.export(query.text("id"), query["as"] ?: "map").let { (name, data) -> Download(name, data) }
        "beside" -> studio.map(query.text("id")).let { map -> mapOf("from" to studio.origin(map)?.toList(), "at" to studio.beside(map, side(query))?.toList()) }
        "exportable" -> mapOf("high" to MapFiles.hasHighFloors(studio.map(query.text("id"))))
        else -> throw Wrong("There is no $what")
    }

    private fun post(what: String, query: Map<String, String>, body: ByteArray): Any {
        fun <T> read(type: Class<T>): T = gson.fromJson(body.toString(Charsets.UTF_8), type) ?: throw Wrong("Nothing was sent")
        val nothing = emptyMap<String, Any>()
        return when (what) {
            "new" -> read(New::class.java).let { info(studio.create(it.name, it.w, it.h, it.template, it.x, it.y)) }
            "edit" -> {
                own(query)
                val map = studio.map(query.text("id"))
                mapOf("chunks" to chunks(map, studio.edit(map, read(Studio.Change::class.java))))
            }
            "resize" -> {
                own(query)
                info(studio.resize(query.text("id"), side(query), query.number("by"), if ("x" in query) query.number("x") to query.number("y") else null))
            }
            "install" -> mapOf("state" to studio.install())
            "save" -> { studio.saveAll(); nothing }
            "close" -> { owners -= query.text("id"); studio.close(query.text("id")); nothing }
            "delete" -> { val id = query.text("id"); if (studio.map(id).inGame) throw Wrong("Take the map out of the game first"); owners -= id; studio.close(id); studio.store.delete(id); nothing }
            "duplicate" -> { studio.saveAll(); val id = studio.import("copy", studio.store.file(query.text("id")).readBytes()); studio.edit(studio.map(id), Studio.Change(name = studio.map(id).name.take(50) + " copy")); studio.saveAll(); mapOf("id" to id) }
            "restore" -> { owners -= query.text("id"); studio.restore(query.text("id"), query.text("time")); nothing }
            "piece" -> mapOf("name" to studio.store.keepPiece(query.text("name"), body))
            "lists" -> { studio.store.keepLists(read(Array<Store.Objects>::class.java).toList()); nothing }
            "ask" -> mapOf("path" to Caches.ask())
            "find" -> describe(load(caches.find(query.text("path"))))
            "load" -> describe(load(caches.get(query.text("cache"))))
            "reveal" -> { open((studio.game.cache.takeIf { it.exists() } ?: studio.game.source).path); nothing }
            "files" -> { open(caches.root.path); nothing }
            "report" -> read(Trouble::class.java).let { about ->
                val map = about.map?.takeIf { open != null }?.let { id -> studio.export(id, "map") }
                Download("map-maker-report.zip", About.report(about.words, about.page, open?.game?.name, map))
            }
            "bring" -> mapOf("id" to studio.import("map", Store(caches.get(query.text("from")).maps, Water(emptySet())).file(query.text("id")).readBytes()))
            "unpiece" -> { studio.store.deletePiece(query.text("name")); nothing }
            "import" -> mapOf("id" to studio.import("map", body))
            "open" -> read(Array<Sent>::class.java).map { MapFiles.Given(it.name, java.util.Base64.getDecoder().decode(it.data)) }.let(studio::open)
            "game" -> {
                val map = studio.map(query.text("id"))
                studio.saveAll()
                // They all go in together
                val others = studio.store.list().filter { it.inGame && it.id != map.id && studio.isWaiting(it) }.map { it.name }
                val before = map.inGame
                map.inGame = query.text("on") == "true"
                map.changes++
                // One that cannot go in would keep all others out from then on
                val state = try { studio.install() } catch (e: Exception) { map.inGame = before; map.changes++; studio.saveAll(); throw e }
                mapOf("state" to state, "others" to others) + info(map)
            }
            else -> throw Wrong("There is no $what")
        }
    }

    private fun chunks(map: GameMap, pieces: Set<Int>) = (map.squaresY * GameMap.CHUNKS).let { across -> pieces.map { listOf(it / across, it % across) } }

    private fun side(query: Map<String, String>) = Side.entries.find { it.name.equals(query.text("side"), true) } ?: throw Wrong("There is no side ${query["side"]}")

    private fun own(query: Map<String, String>) { if (owners[query.text("id")] != query.text(PAGE)) throw Gone("This map was opened in another window, or the map maker was started again.") }

    private fun describe(game: Folders) = mapOf("id" to game.id, "name" to game.name, "path" to game.source.path, "copy" to game.cache.path, "there" to File(game.source, Caches.DATA).exists())

    /** Goes on with another cache. What is open stays open if that one cannot be read. */
    @Synchronized
    private fun load(game: Folders): Folders {
        val before = open
        if (game.id == before?.game?.id) {
            if (!before.isLocked) return game
            // Its keys can be there by now
            before.saveAll()
            open = null
            before.close()
        }
        Caches.check(game)
        before?.saveAll()
        val next = Studio(game, if (game.isServer) serverRuns else ({ false }))
        caches.keep(game)
        caches.remember(game)
        open = next
        owners.clear()
        begin()
        before?.close()
        return game
    }

    /** What someone wrote about something that went wrong */
    private class Trouble(val words: String = "", val page: List<String> = emptyList(), val map: String? = null)

    private class Sent(val name: String = "", val data: String = "")

    private class New(val name: String = "", val w: Int = 1, val h: Int = 1, val template: String = "grass", val x: Int = 0, val y: Int = 0)

    private fun entry(entry: Store.Entry) = mapOf("id" to entry.id, "name" to entry.name, "w" to entry.squaresX, "h" to entry.squaresY, "inGame" to entry.inGame, "place" to entry.place, "changed" to entry.changed, "waiting" to studio.isWaiting(entry))

    private fun info(map: GameMap) = mapOf("id" to map.id, "name" to map.name, "w" to map.squaresX, "h" to map.squaresY, "npcs" to map.npcs, "links" to map.links, "lamps" to map.lamps, "sky" to map.sky, "start" to map.start, "inGame" to map.inGame, "place" to map.place, "replaces" to map.replaces, "highest" to map.highest, "stepped" to map.stepped)

    /** Its size, its speeds and its effect in four bytes each, with its strength above the effect and above that whether it is added, and then its dots */
    private fun texture(id: Int): ByteArray {
        val texture = studio.scene { it.texture(id) } ?: throw Wrong("There is no texture $id")
        return ByteBuffer.allocate(16 + texture.dots.size).order(ByteOrder.LITTLE_ENDIAN).putInt(texture.size).putInt(texture.speedU).putInt(texture.speedV).putInt(texture.effect or (texture.strength shl 8) or (if (texture.added) 1 shl 16 else 0)).put(texture.dots).array()
    }

    private companion object {
        const val LARGEST = 64 shl 20
        const val PAGE = "X-Page"

        /** A tile that only the map of the surface has */
        val LUMBRIDGE = 3222 to 3218

        val TYPES = mapOf("html" to "text/html", "css" to "text/css", "js" to "text/javascript", "svg" to "image/svg+xml", "png" to "image/png")
    }
}
