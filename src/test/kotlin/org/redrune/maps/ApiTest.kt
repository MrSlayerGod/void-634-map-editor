package org.redrune.maps

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.redrune.osrs.Cache
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

class ApiTest {

    @Test
    fun `nothing is open before a cache is loaded`(@TempDir root: File) {
        val source = Game.cache
        val api = Api(Caches(root), { false }, 0, null)
        try {
            fun call(what: String, cache: String? = null, post: Boolean = false, page: String? = null, body: String? = null): Pair<Int, String> {
                val request = HttpRequest.newBuilder(URI("${api.address}api/$what")).header("X-Maps", "1")
                if (cache != null) request.header("X-Cache", cache)
                if (page != null) request.header("X-Page", page)
                if (post) request.POST(if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body))
                return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString()).run { statusCode() to body() }
            }
            assertFalse("\"cache\"" in call("start").second)
            assertEquals(400 to """{"error":"Load a cache first"}""", call("lists"))
            assertTrue("\"there\":false" in call("caches").second, "A server without a cache is no reason to stop")

            assertEquals(200, call("find?path=" + URLEncoder.encode(source.path, Charsets.UTF_8), post = true).first)
            val id = api.open!!.game.id
            assertTrue("\"id\":\"$id\"" in call("start").second)
            assertEquals(200, call("lists", cache = id).first)
            assertEquals(409, call("lists", cache = "server").first, "A page of another cache")
            assertEquals(400, call("load?cache=server", post = true).first)
            assertEquals(id, api.open!!.game.id, "What is open stays open")

            // What was kept is found again
            assertEquals(200, call("piece?name=My%20house", post = true, body = "{}").first)
            assertEquals(200 to """["My house"]""", call("pieces"))

            // Two windows with the same map would put their objects in the place of each other
            call("new", post = true, body = """{"name":"Town"}""")
            val edit = """{"tiles":[]}"""
            assertEquals(200, call("map?id=town", page = "one").first)
            assertEquals(200, call("edit?id=town", post = true, page = "one", body = edit).first)
            assertEquals(200, call("map?id=town", page = "two").first)
            assertEquals(409, call("edit?id=town", post = true, page = "one", body = edit).first)
            assertEquals(200, call("edit?id=town", post = true, page = "two", body = edit).first)
            // It becomes larger for the window that has it, and how it was before is kept
            assertEquals(409, call("resize?id=town&side=west&by=1", post = true, page = "one", body = "{}").first)
            val larger = call("resize?id=town&side=west&by=1", post = true, page = "two", body = "{}")
            assertTrue(larger.first == 200 && "\"w\":2,\"h\":1" in larger.second, larger.second)
            assertTrue(call("history?id=town").second.length > 4)
            assertEquals(400, call("resize?id=town&side=up&by=1", post = true, page = "two", body = "{}").first)
            assertEquals(200, call("edit?id=town", post = true, page = "two", body = edit).first)

            // One that cannot go into the game does not stay marked for it, or no other could go in any more
            for (name in listOf("first", "second")) {
                assertEquals(200, call("new", post = true, body = """{"name":"$name","template":"copy","x":50,"y":50}""").first)
                call("map?id=$name", page = "one")
                assertEquals(200, call("edit?id=$name", post = true, page = "one", body = """{"replaces":true}""").first)
            }
            assertTrue("\"place\":[50,50]" in call("game?id=first&on=true", post = true).second)
            val refused = call("game?id=second&on=true", post = true)
            assertTrue(refused.first == 400 && "same place" in refused.second, refused.second)
            assertEquals(listOf("first"), api.open!!.store.list().filter { it.inGame }.map { it.id })
            assertEquals(200, call("install", post = true).first)
            // When it is loaded again the objects have other numbers, which the page does not know
            assertEquals(200, call("close?id=town", post = true).first)
            assertEquals(409, call("edit?id=town", post = true, page = "two", body = edit).first)
        } finally {
            api.stop()
            api.open?.close()
        }
    }

    @Test
    fun `it runs without a server`(@TempDir root: File) {
        val caches = Caches(root, false)
        assertTrue(caches.list().isEmpty())
        assertEquals(null, caches.last())
        val api = Api(caches, { false }, 0, null)
        try {
            fun call(what: String, body: String? = null): HttpResponse<ByteArray> {
                val request = HttpRequest.newBuilder(URI("${api.address}api/$what")).header("X-Maps", "1")
                if (body != null) request.POST(HttpRequest.BodyPublishers.ofString(body))
                return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofByteArray())
            }
            fun text(what: String) = call(what).body().toString(Charsets.UTF_8)
            assertEquals("[]", text("caches"))
            assertEquals(root.canonicalPath, Store.JSON.fromJson(text("ping"), Map::class.java)["home"])
            assertTrue("\"version\":\"${About.version}\",\"revision\":${About.revision}" in text("about") && "\"own\":true" in text("about"), text("about"))

            fun report(body: String): Map<String, ByteArray> {
                val answer = call("report", body)
                assertEquals(200, answer.statusCode())
                return java.util.zip.ZipInputStream(answer.body().inputStream()).use { zip -> generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() } }
            }
            // Nothing has to be open for that
            assertEquals(setOf("report.txt"), report("{}").keys)

            assertEquals(200, call("find?path=" + URLEncoder.encode(Game.cache.path, Charsets.UTF_8), "").statusCode())
            // The cache is the one of a server, so its keys are there too. Those who keep a cache of 634 for Void took the locks off.
            assertEquals((Game.keys.takeIf { it.isDirectory } ?: File(root, "keys")).canonicalPath, api.open!!.game.keys.canonicalPath)
            assertTrue("\"locked\":false" in text("start"), text("start"))
            assertEquals(File(root, "keys").path, Folders(root, "x", "X", File(root, "elsewhere"), File(root, "own")).keys.path)
            // Without them it says so
            Cache(Game.cache).use { assertEquals(!About.isVoid, World(it, File(root, "keys")) { _, _ -> 0 }.isLocked()) }
            assertEquals(200, call("new", """{"name":"Town"}""").statusCode())
            val home = System.getProperty("user.home").replace("\\", "\\\\")
            val sent = report("""{"words":"It is black","page":["Shown: $home is gone"],"map":"town"}""")
            assertEquals(setOf("report.txt", "town.map"), sent.keys)
            val words = sent.getValue("report.txt").toString(Charsets.UTF_8)
            assertTrue("It is black" in words && "Shown: (home) is gone" in words && About.version in words, words)
        } finally {
            api.stop()
            api.open?.close()
        }
    }

    @Test
    fun `the page says what is new in this version`() {
        val guide = javaClass.getResource("/web/guide.js")!!.readText()
        assertEquals(About.version, Regex("version: '([^']+)'").find(guide)!!.groupValues[1])
    }
}
