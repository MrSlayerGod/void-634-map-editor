package org.redrune.maps

import java.io.File
import java.net.BindException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import kotlin.system.exitProcess

/**
 * The map editor.
 *
 *   --game folder   where the server is. Without it, the first folder above this one that has its files
 *   --own           there is no server: maps are only made for caches that are loaded. This is how other people get it, see MapMaker.java
 *   --files folder  where everything is kept then, instead of the folder "Map maker" of the user
 *   --apply         only puts the maps into the game that are meant to be in it. start.ps1 does this before it starts the server
 *   --no-window     does not open the page, and does not stop when the page is closed
 *   --port number   another port than the usual one
 *   --web folder    takes the page from a folder, to work on it
 *   --mcp           passes on what an agent says on the standard input to the editor, and its answers back. If none is open, one is opened without the page
 */
fun main(args: Array<String>) {
    fun option(name: String) = args.indexOf(name).takeIf { it >= 0 }?.let { args.getOrNull(it + 1) ?: error("$name needs something after it") }
    // The game of the server here is 667
    val own = "--own" in args || About.isVoid
    val home = File(System.getProperty("user.home"))
    val root = if (own) option("--files")?.let { File(it).absoluteFile } ?: File(home, About.name) else option("--game")?.let { File(it).absoluteFile } ?: generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "data/repository").isDirectory }
        ?: error("The folder of the server was not found")
    if (own) check(root.isDirectory || root.mkdirs()) { "The folder $root could not be made" }
    // Java opens a socket file in the temp folder, which Windows can refuse. In .gradle it works on the computer of the server. Nobody knows which folder
    // is good on another one, but where a folder does not exist Java sees that at once, and takes an ordinary connection instead.
    if (System.getProperty(SOCKETS) == null) System.setProperty(SOCKETS, (if (own) File(root, "no sockets") else File(home, ".gradle").also { it.mkdirs() }).path)
    val game = Folders(root)
    val serverRuns = { try { ServerSocket(SERVER_PORT, 1, InetAddress.getLoopbackAddress()).close(); false } catch (_: java.io.IOException) { true } }

    if ("--apply" in args) {
        if (!game.maps.isDirectory) return
        check(File(game.cache, Caches.DATA).exists()) { "The cache of the server was not found. It belongs in data/cache." }
        // An open editor holds on to the files that have to be replaced, so it does this itself
        val done = if (runs(PORT, game.cache, "maps")) ask("install").contains("\"done\"") else Studio(game, serverRuns).use { it.install() == "done" }
        println(if (done) "Your own maps are in the game." else "The server runs, so your own maps were not changed.")
        exitProcess(0)
    }

    val port = option("--port")?.toInt() ?: if (own) OWN_PORT + (if (About.isVoid) 1 else 0) else PORT
    val window = "--no-window" !in args
    val caches = Caches(root, !own)
    if ("--mcp" in args) return bridge(port, { runs(port, caches.home, "home") }) { About.remember(if (own) File(root, "log.txt") else null); Api(caches, serverRuns, port, null) }
    if (runs(port, caches.home, "home")) return if (window) show("http://127.0.0.1:$port/") else println("It is already open")
    About.remember(if (own) File(root, "log.txt") else null)
    println("${About.name} ${About.version}")
    val api = try { Api(caches, serverRuns, port, option("--web")?.let(::File)) } catch (_: BindException) { Api(caches, serverRuns, 0, null) }
    Runtime.getRuntime().addShutdownHook(Thread { api.open?.saveAll() })
    println("The map editor is at ${api.address}")
    if (window) {
        show(api.address)
        // A page that is hidden is only heard of once in a minute
        while (api.heard == 0L || System.currentTimeMillis() - api.heard < GONE_AFTER) Thread.sleep(2000)
        api.stop()
        api.open?.close()
        exitProcess(0)
    }
    Thread.currentThread().join()
}

/**
 * For programs that start an agent's tools by themselves and talk to them with a line for each message, such as Claude Desktop.
 *
 * @param open opens an editor in this program. When the one that was there is closed, the next message does that.
 */
private fun bridge(port: Int, runs: () -> Boolean, open: () -> Api) {
    val out = java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.out), true, Charsets.UTF_8)
    System.setOut(System.err) // Only answers may go there
    for (line in generateSequence(System.`in`.bufferedReader(Charsets.UTF_8)::readLine)) {
        if (line.isBlank()) continue
        try {
            if (!runs()) try { open().let { api -> Runtime.getRuntime().addShutdownHook(Thread { api.open?.saveAll() }) } } catch (_: BindException) { check(runs()) { "Another program uses port $port. Use --port with another number" } }
            val answer = (URI("http://127.0.0.1:$port/mcp").toURL().openConnection() as java.net.HttpURLConnection).run {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(line.toByteArray()) }
                check(responseCode in 200..299) { "This map maker is too old for agents. Close it, and open the new one" }
                inputStream.readBytes().toString(Charsets.UTF_8)
            }
            if (answer.isNotEmpty()) out.println(answer)
        } catch (e: Exception) {
            System.err.println(e)
            val id = try { Store.JSON.fromJson(line, com.google.gson.JsonObject::class.java)?.get("id") } catch (_: com.google.gson.JsonParseException) { null } ?: continue
            out.println(com.google.gson.JsonObject().apply { addProperty("jsonrpc", "2.0"); add("id", id); add("error", com.google.gson.JsonObject().apply { addProperty("code", -32603); addProperty("message", e.message ?: "$e") }) })
        }
    }
    exitProcess(0) // An editor that was opened here saves its maps then
}

private const val SOCKETS = "jdk.net.unixdomain.tmpdir"
private const val PORT = 6670
private const val OWN_PORT = 6671
private const val SERVER_PORT = 50001
private const val GONE_AFTER = 150_000L

/** Whether an editor of the same game is open, or, with "maps", whether it has the cache of the server open right now */
private fun runs(port: Int, folder: File, what: String) = try {
    URI("http://127.0.0.1:$port/api/ping").toURL().openConnection().run { connectTimeout = 500; readTimeout = 2000; getInputStream().readBytes().toString(Charsets.UTF_8) }.let { Store.JSON.fromJson(it, Map::class.java)?.get(what) } == folder.canonicalPath
} catch (_: java.io.IOException) { false } catch (_: com.google.gson.JsonParseException) { false }

private fun ask(what: String) = (URI("http://127.0.0.1:$PORT/api/$what").toURL().openConnection() as java.net.HttpURLConnection).run {
    requestMethod = "POST"
    doOutput = true
    setRequestProperty("X-Maps", "1")
    outputStream.close()
    check(responseCode == 200) { errorStream?.readBytes()?.toString(Charsets.UTF_8) ?: "The open map editor did not answer" }
    inputStream.readBytes().toString(Charsets.UTF_8)
}

/** Edge comes with Windows, and can show a page as if it were a program. Any other browser does as well. */
private fun show(address: String) {
    val edge = listOf("ProgramFiles(x86)", "ProgramFiles").mapNotNull { System.getenv(it) }.map { File(it, "Microsoft/Edge/Application/msedge.exe") }.firstOrNull { it.exists() }
    if (edge != null) ProcessBuilder(edge.path, "--app=$address", "--start-maximized").start()
    else open(address)
}

/** Opens a folder or an address with the program of the desktop. Java cannot do this on KDE and other desktops without GNOME libraries. */
internal fun open(what: String) {
    val desktop = if (java.awt.Desktop.isDesktopSupported()) java.awt.Desktop.getDesktop() else null
    val web = what.startsWith("http")
    if (web && desktop?.isSupported(java.awt.Desktop.Action.BROWSE) == true) desktop.browse(URI(what))
    else if (!web && desktop?.isSupported(java.awt.Desktop.Action.OPEN) == true) desktop.open(File(what))
    else ProcessBuilder("xdg-open", what).start()
}
