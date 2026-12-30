package org.redrune.maps

import java.io.File

/**
 * What the server Void has to know of the maps besides the cache: a file with the NPCs of each, and one with its ways. Void reads all files in its data
 * folder that end like these. See NPCSpawnLoader.kt and ObjectTeleports.kt of it.
 */
object VoidFiles {

    private const val NPCS = ".npc-spawns.toml"
    private const val WAYS = ".teles.toml"
    private const val BRIDGE = 2
    private val SIDES = listOf("NORTH", "NORTH_EAST", "EAST", "SOUTH_EAST", "SOUTH", "SOUTH_WEST", "WEST", "NORTH_WEST")

    /** Void knows most NPCs and objects by a name of its own, and what it does with them belongs to that name. The others have their number. */
    private val npcs by lazy { names("npcs") }
    private val objects by lazy { names("objs") }

    private fun names(what: String) = javaClass.getResourceAsStream("/void/$what.txt")!!.bufferedReader().useLines { lines ->
        lines.filter { it.isNotEmpty() && it[0] != '#' }.associate { it.substringBefore(' ').toInt() to it.substringAfter(' ') }
    }

    /**
     * Makes the files of all maps that are in the cache, and takes away those of others.
     *
     * @param maps each with those of its NPCs that the cache has
     */
    fun write(folder: File, maps: List<Pair<GameMap, List<Npc>>>, things: (Int) -> Catalog.Thing?) {
        val files = LinkedHashMap<String, String>()
        val places = maps.associate { (map) -> map.id to map.place!! }
        for ((map, people) in maps) {
            if (people.isNotEmpty()) files[map.id + NPCS] = npcs(map, people)
            if (map.links.isNotEmpty()) files[map.id + WAYS] = ways(map, places, things)
        }
        folder.listFiles { file -> file.name.endsWith(NPCS) || file.name.endsWith(WAYS) }.orEmpty().filter { it.name !in files }.forEach { it.delete() }
        for ((name, text) in files) Store.replace(File(folder, name), text.toByteArray())
    }

    private fun tile(x: Int, y: Int, level: Int) = "x = $x, y = $y" + if (level == 0) "" else ", level = $level"

    /** A name can have anything in it, but a remark ends with its line */
    private fun remark(text: String) = "# " + text.replace(Regex("\\p{Cntrl}"), " ") + "\n"

    fun npcs(map: GameMap, people: List<Npc>) = buildString {
        val (left, bottom) = map.place!!.map { it * Format.SIZE }
        append(remark("The NPCs of ${map.name}")).append("spawns = [\n")
        for (one in people) append("  { id = \"${npcs[one.id] ?: one.id}\", ${tile(left + one.x, bottom + one.y, one.level)}, direction = \"${SIDES[one.direction and 7]}\" },\n")
        append("]\n")
    }

    /**
     * In Void a way belongs to an object and to one of the things that a player can do with it
     *
     * @param places where the maps in the game are, see [Link.target]
     */
    fun ways(map: GameMap, places: Map<String, IntArray>, things: (Int) -> Catalog.Thing?) = buildString {
        val (left, bottom) = map.place!!.map { it * Format.SIZE }
        append(remark("The ways of ${map.name}"))
        for (link in map.links) {
            val target = link.target(places)
            if (target == null) {
                append('\n').append(remark("Not made: the way at ${tile(left + link.x, bottom + link.y, link.level)} leads to the map ${link.map}, which is not in the game"))
                continue
            }
            val (toX, toY) = target
            val here = map.objects(link.x, link.y, link.x, link.y).filter { it.level == link.level }.mapNotNull { one -> things(one.id)?.let { thing -> option(thing.options, link)?.let { thing to it } } }.firstOrNull()
            append('\n')
            if (here == null) {
                append(remark("Not made: there is nothing to click on at ${tile(left + link.x, bottom + link.y, link.level)}, and Void needs that. It would lead to ${tile(toX, toY, link.toLevel)}"))
                continue
            }
            val (thing, option) = here
            // Void has what stands on a bridge one floor lower, as the game does. See MapObjectDecoder.kt of it.
            val level = if (link.level > 0 && map.flags(1, link.x, link.y) and BRIDGE != 0) link.level - 1 else link.level
            append(remark(thing.name.ifEmpty { "Object ${thing.id}" }))
            append("[${objects[thing.id] ?: thing.id}]\noption = \"${option.replace("\\", "\\\\").replace("\"", "\\\"")}\"\n")
            append("tile = { ${tile(left + link.x, bottom + link.y, level)} }\nto = { ${tile(toX, toY, link.toLevel)} }\n")
        }
    }

    /** A ladder in the middle can be climbed both ways, and "Climb" asks which one */
    private fun option(options: List<String>, link: Link): String? {
        val all = options.filter { it.isNotBlank() && it != "Examine" }
        val word = if (link.toLevel > link.level) "up" else if (link.toLevel < link.level) "down" else null
        return all.firstOrNull { word != null && it.lowercase().split('-', ' ').contains(word) } ?: all.firstOrNull()
    }
}
