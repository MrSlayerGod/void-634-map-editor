package org.redrune.maps

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Base64
import javax.imageio.ImageIO

class McpTest {

    private fun Api.send(body: String?, how: HttpRequest.Builder.() -> Unit = {}): HttpResponse<String> =
        HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI("${address}mcp")).apply { if (body != null) POST(HttpRequest.BodyPublishers.ofString(body)) }.apply(how).build(), HttpResponse.BodyHandlers.ofString())

    private fun parse(text: String): JsonObject = JsonParser().parse(text).asJsonObject

    @Test
    fun `it speaks the protocol`(@TempDir root: File) {
        val api = Api(Caches(root, false), { false }, 0, null)
        try {
            val hello = parse(api.send("""{"jsonrpc":"2.0","id":"a","method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"test","version":"1"}}}""").body())
            assertEquals("a", hello["id"].asString)
            assertEquals("2025-06-18", hello.getAsJsonObject("result")["protocolVersion"].asString)
            assertTrue("world" in hello.getAsJsonObject("result")["instructions"].asString)
            val later = parse(api.send("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2099-01-01"}}""").body())
            assertEquals("2025-11-25", later.getAsJsonObject("result")["protocolVersion"].asString)

            val quiet = api.send("""{"jsonrpc":"2.0","method":"notifications/initialized"}""")
            assertEquals(202 to "", quiet.statusCode() to quiet.body())
            assertEquals("{}", parse(api.send("""{"jsonrpc":"2.0","id":2,"method":"ping"}""").body())["result"].toString())
            assertEquals(405, api.send(null).statusCode())
            assertEquals(403, api.send("""{"jsonrpc":"2.0","id":2,"method":"ping"}""") { header("Origin", "https://example.com") }.statusCode(), "Another website")

            val tools = parse(api.send("""{"jsonrpc":"2.0","id":3,"method":"tools/list"}""").body()).getAsJsonObject("result").getAsJsonArray("tools").map { it.asJsonObject }
            assertEquals(12, tools.size)
            for (tool in tools) {
                val schema = tool.getAsJsonObject("inputSchema")
                val known = schema.getAsJsonObject("properties").keySet()
                assertTrue(schema.getAsJsonArray("required").orEmpty().all { it.asString in known }, tool["name"].asString)
            }
            for ((body, code) in listOf("""{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"delete_map"}}""" to -32602, """{"jsonrpc":"2.0","id":4,"method":"server/discover"}""" to -32601, "{" to -32700, "[]" to -32600))
                assertEquals(code, parse(api.send(body).body()).getAsJsonObject("error")["code"].asInt, body)

            val none = parse(api.send("""{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"list_maps","arguments":{}}}""").body()).getAsJsonObject("result")
            assertTrue(none["isError"].asBoolean && "Load cache" in none.toString(), "$none")
            assertTrue(api.heard > 0, "An editor that is used by an agent does not stop")
        } finally { api.stop() }
    }

    private fun com.google.gson.JsonArray?.orEmpty() = this ?: com.google.gson.JsonArray()

    @Test
    fun `an agent builds`(@TempDir root: File) {
        val source = Game.cache
        val api = Api(Caches(root, false), { false }, 0, null)
        try {
            fun page(what: String, body: String? = null) = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI("${api.address}api/$what")).header("X-Maps", "1").header("X-Page", "one").apply { if (body != null) POST(HttpRequest.BodyPublishers.ofString(body)) }.build(), HttpResponse.BodyHandlers.ofString()).body()
            page("find?path=" + java.net.URLEncoder.encode(source.path, Charsets.UTF_8), "")

            fun result(tool: String, with: String) = parse(api.send("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$tool","arguments":$with}}""").body()).getAsJsonObject("result")
            fun words(result: JsonObject) = result.getAsJsonArray("content").map { it.asJsonObject }.first { it["type"].asString == "text" }["text"].asString
            fun call(tool: String, with: String) = result(tool, with).let { assertFalse(it.has("isError"), "$it"); words(it) }
            fun wrong(tool: String, with: String) = result(tool, with).let { assertTrue(it.has("isError"), "$it"); words(it) }

            assertTrue("\"town\"" in call("create_map", """{"name":"Town"}"""))
            val map = api.open!!.map("town")
            val tiles = map.tiles
            assertEquals(49, tiles.underlay[0].toInt(), "Grass")
            assertTrue("\"town-2\"" in call("create_map", """{"name":"Town"}"""))
            assertEquals(setOf("Town", "Town 2"), api.open!!.store.list().map { it.name }.toSet())

            // Searching
            assertTrue(call("search", """{"kind":"object","query":"oak chop"}""").lines().first().contains("Oak"))
            assertTrue("water" in call("search", """{"kind":"overlay","query":"water"}"""))
            assertTrue("3222" !in call("search", """{"kind":"place","query":"varrock"}"""))
            assertTrue("Floors have no names" in wrong("search", """{"kind":"overlay","query":"grey stone"}"""))

            // The page has the map open
            val stepped = parse(page("map?id=town"))["stepped"].asInt

            // Ground
            val water = api.open!!.all.overlays.first { it.water }.id
            call("edit_ground", """{"map":"town","changes":[{"circle":{"x":50,"y":10,"r":5},"overlay":$water},{"rect":{"x":0,"y":0,"w":4,"l":4},"height":40},{"circle":{"x":30,"y":50,"r":8},"raise":32}]}""")
            val pond = tiles.at(0, 50, 10)
            assertEquals(water + 1 to 1, tiles.overlay[pond].toInt() to tiles.flags[pond].toInt(), "Nobody walks on water")
            assertTrue((0..<tiles.area).any { tiles.overlay[it].toInt() == water + 1 && tiles.form[it] in 4..7 }, "Its edge is smooth")
            assertEquals(listOf(40, 40, 0), listOf(tiles.height[tiles.at(0, 0, 0)], tiles.height[tiles.at(0, 4, 4)], tiles.height[tiles.at(0, 5, 4)]).map { it.toInt() }, "The far corners are high too")
            assertTrue(tiles.height[tiles.at(0, 30, 50)] > 28 && tiles.height[tiles.at(0, 30, 57)] < 8, "A hill runs out")

            // A room, with a wall that the game has its own corner of
            val wall = api.open!!.all.things.filter { 0 in it.shapes && 2 in it.shapes && it.side == Catalog.BOTH && !it.hidden }.maxBy { it.uses }.id
            val door = api.open!!.all.things.filter { 0 in it.shapes && "Open" in it.options }.maxBy { it.uses }.id
            call("build_room", """{"map":"town","x":10,"y":20,"w":6,"l":5,"wall":$wall,"floor":$water,"doors":[{"x":12,"y":20,"id":$door},{"x":15,"y":22}]}""")
            fun at(x: Int, y: Int) = map.objects(x, y, x, y).map { Triple(it.id, it.shape, it.rotation) }
            assertEquals(listOf(Triple(wall, 2, 0)), at(10, 24), "North west")
            assertEquals(listOf(Triple(wall, 2, 2)), at(15, 20), "South east")
            assertEquals(listOf(Triple(wall, 0, 0)), at(10, 22))
            assertEquals(listOf(Triple(door, 0, 3)), at(12, 20))
            assertEquals(emptyList<Any>(), at(15, 22), "A gap")
            assertEquals(4, tiles.flags[tiles.at(0, 12, 22)].toInt() and 4)
            assertTrue("not in a corner" in wrong("build_room", """{"map":"town","x":10,"y":20,"w":6,"l":5,"wall":$wall,"doors":[{"x":10,"y":20}]}"""))

            // Trees, which stand where there is room
            val before = map.placed.size
            call("place_objects", """{"map":"town","objects":[{"id":1281,"x":2,"y":30}],"scatter":[{"ids":[1281],"count":25,"rect":{"x":0,"y":0,"w":64,"l":64}}]}""")
            assertEquals(before + 26, map.placed.size)
            val taken = map.placed.filter { it.id == 1281 }.flatMap { tree -> (0..2).flatMap { x -> (0..2).map { tree.x + x to tree.y + it } } }
            assertEquals(taken.size, taken.toSet().size)
            assertTrue(taken.none { (x, y) -> tiles.overlay[tiles.at(0, x, y)].toInt() != 0 })
            assertTrue("does not fit" in wrong("place_objects", """{"map":"town","objects":[{"id":1281,"x":62,"y":30}]}"""))
            assertTrue("no shape 0" in wrong("place_objects", """{"map":"town","objects":[{"id":1281,"x":20,"y":30,"shape":0}]}"""))
            assertTrue("stands in" in call("place_objects", """{"map":"town","objects":[{"id":1276,"x":3,"y":31}]}"""))

            // The page hears of all that, and what it makes itself has other numbers
            assertTrue(map.placed.all { it.number % 2 == 1 })
            val news = parse(page("agent?id=town&since=$stepped"))
            assertEquals(4, news.getAsJsonArray("steps").size())
            assertEquals(stepped + 4, news["now"].asInt)
            assertTrue(news.getAsJsonArray("steps").all { it.asJsonObject.getAsJsonArray("chunks").size() > 0 })
            assertFalse(parse(page("agent?id=town&since=999")).has("steps"), "From before the map was loaded again")
            page("edit?id=town", """{"add":[${map.highest + 1},1281,10,0,0,40,40]}""")
            call("place_objects", """{"map":"town","objects":[{"id":1276,"x":60,"y":60}]}""")
            assertEquals(map.placed.size, map.placed.map { it.number }.toSet().size)
            assertTrue(map.objects(40, 40, 40, 40).isNotEmpty())

            // Lumbridge castle
            val world = api.open!!
            val there = world.read(Studio.WORLD) { land -> land.objects(3200, 3200, 3231, 3231).size }
            call("create_map", """{"name":"Copy"}""")
            call("copy_area", """{"from":"world","x":3200,"y":3200,"w":32,"l":32,"map":"copy","to_x":10,"to_y":12}""")
            val copy = world.map("copy")
            assertEquals(there, copy.placed.size)
            world.read(Studio.WORLD) { land ->
                for (x in 0..31) for (y in 0..31) for (level in 0..3) if (level > 0 || land.underlay(0, 3200 + x, 3200 + y) != 0) assertEquals(land.overlay(level, 3200 + x, 3200 + y), copy.overlay(level, 10 + x, 12 + y))
                assertEquals(land.height(1, 3210, 3210) - land.height(0, 3210, 3210), copy.height(1, 20, 22) - copy.height(0, 20, 22))
            }
            assertTrue("not all on the map" in wrong("copy_area", """{"from":"world","x":3200,"y":3200,"w":32,"l":32,"map":"copy","to_x":40,"to_y":12}"""))

            // A house of Lumbridge, without what is around it
            call("create_map", """{"name":"House"}""")
            assertTrue("Nothing was copied" in call("copy_building", """{"from":"world","x":3205,"y":3243}""") && world.map("house").placed.isEmpty())
            val told = call("copy_building", """{"from":"world","x":3205,"y":3243,"map":"house","to_x":20,"to_y":20}""")
            val house = world.map("house")
            assertTrue("Doors: " in told, told)
            for (side in 0..3) assertTrue(house.placed.count { it.level == 0 && it.shape == 0 && it.rotation == side } >= 3, "Side $side has a wall")
            assertTrue(house.placed.any { it.shape in 12..21 } && house.placed.none { it.id == 1276 || it.id == 1278 || it.id == 1281 }, "A roof, and no trees")
            assertEquals(49 to 0, house.tiles.at(0, 19, 19).let { house.tiles.underlay[it].toInt() to house.tiles.overlay[it].toInt() })
            assertTrue("no roof" in wrong("copy_building", """{"from":"world","x":3222,"y":3218,"map":"house","to_x":20,"to_y":20}"""))

            // Taking away
            call("remove_objects", """{"map":"copy","x":0,"y":0,"w":64,"l":64,"kinds":["roofs"]}""")
            assertTrue(copy.placed.isNotEmpty() && copy.placed.none { it.shape in 12..21 })
            val one = copy.placed.first().number
            call("remove_objects", """{"map":"copy","numbers":[$one]}""")
            assertEquals(null, copy.get(one))
            assertTrue("no objects with these numbers" in wrong("remove_objects", """{"map":"copy","numbers":[$one]}"""))

            // People, light and ways
            val man = world.all.people.first { it.name == "Man" }.id
            val said = call("set_details", """{"map":"town","name":"New town","start":[0,20,20],"add_npcs":[{"id":$man,"x":21,"y":21}],"add_lamps":[{"x":5,"y":6}],"add_links":[{"x":1,"y":1,"to_map":"world","to_x":3222,"to_y":3218}],"sky":{"sun_colour":"#8fa6e8","ambient":0.62}}""")
            assertTrue("New town" in said && "Man at 21,21" in said, said)
            assertEquals(0x8fa6e8 to 1.2, map.sky.sunColour to map.sky.shade)
            assertEquals(5 * 128 + 64, map.lamps.single().x)
            assertTrue("two NPCs" in wrong("set_details", """{"map":"town","add_npcs":[{"id":$man,"x":21,"y":21}]}"""))
            call("set_details", """{"map":"town","clear":["npcs"]}""")
            assertTrue(map.npcs.isEmpty() && map.lamps.size == 1)

            // Looking
            val picture = result("look", """{"map":"town"}""").getAsJsonArray("content").first().asJsonObject
            assertEquals("image/png", picture["mimeType"].asString)
            assertTrue(ImageIO.read(Base64.getDecoder().decode(picture["data"].asString).inputStream()).width > 900)
            call("look", """{"map":"world","x":3200,"y":3190,"w":60,"l":40}""")
            val read = call("read_area", """{"map":"town","x":8,"y":18,"w":10,"l":9}""")
            assertTrue("$door " in read && "12,20 r3" in read && "#" in read, read)

            // What is not right changes nothing
            val changes = map.changes
            assertTrue("no map \"nowhere\"" in wrong("look", """{"map":"nowhere"}"""))
            assertTrue("not the name" in wrong("look", """{"map":"../x"}"""))
            assertTrue("can only be looked at" in wrong("edit_ground", """{"map":"world","changes":[{"rect":{"x":1,"y":1,"w":1,"l":1},"height":3}]}"""))
            assertTrue("has no \"tile\"" in wrong("look", """{"map":"town","tile":3}"""))
            assertTrue("whole number" in wrong("look", """{"map":"town","x":"a","y":1,"w":4,"l":4}"""))
            assertTrue("no overlay 9999" in wrong("edit_ground", """{"map":"town","changes":[{"rect":{"x":1,"y":1,"w":1,"l":1},"height":3},{"rect":{"x":1,"y":1,"w":1,"l":1},"overlay":9999}]}"""))
            assertEquals(changes, map.changes)
        } finally {
            api.stop()
            api.open?.close()
        }
    }
}
