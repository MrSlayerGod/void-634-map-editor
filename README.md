# Map maker 634

A map editor for RuneScape caches of revision 634, made for the server [Void](https://github.com/GregHib/void). It runs on its own: no server is needed. It also writes the files for the NPCs and the ladders of Void.

Your cache is only read. Your maps go into a copy of it.

## Open it

The quickest way is the folder `Ready to run`, where it is already built:

- `Map maker 634\Map maker 634.exe` is for Windows and needs no Java. Keep the folders `app` and `runtime` beside it
- `Map maker 634 1.1.jar` needs Java 21

To open it from this source instead, you need Java 21 (a JDK). In both cases you need a 634 cache.

- Windows: double click `Open the map editor.cmd`. It finds Java 21 itself, also when another Java is the normal one on the computer
- Others: `./gradlew run`, with `JAVA_HOME` set to Java 21

Then press **Load cache** and choose `main_file_cache.dat2` in the folder of your cache. Everything else is explained in the program, under **How to use**.

Your maps are kept in the folder `Map maker 634` in your own user folder.

## Build with Claude

Claude can build maps in the map maker: it searches the cache, shapes the land, builds rooms, copies houses out of the game, plants forests and looks at the result. If you have the map open, you see each step, and Ctrl Z takes a step back. Claude cannot delete your maps or put them into the cache. All of it stays on your own computer, and only programs on it can reach the map maker.

**Claude Code**: open the map maker, load a cache, and run this once:

    claude mcp add --transport http map-maker http://127.0.0.1:6672/mcp

The map maker has to be open when you start Claude Code. The one for 667 has the port 6671, or 6670 beside a server.

**Claude Desktop**: open Settings, Developer, Edit Config, and add this with the place of your own jar. Then start Claude Desktop again.

    {
      "mcpServers": {
        "map-maker": {
          "command": "java",
          "args": ["-Xmx3g", "-jar", "/folder/of/Map maker 634 1.1.jar", "--mcp"]
        }
      }
    }

The jar in `Ready to run` has this only after a new release. From this source, run `./gradlew installDist` and use `build/634/install/void-map-editor/bin/void-map-editor` as the command, with only `--mcp` in the args.

With `--mcp` the map maker opens by itself without a window, unless one is open already. It uses the cache that you loaded last, so load one in the window first. When you close Claude Desktop, that map maker saves and closes too.

Then ask for something, such as: *Make a fishing village on the coast with a dock, six houses and a small market.*

## Make the version to give away

This works on Windows and also needs [Node](https://nodejs.org).

    gradlew release

In `build/634/release` are then `Map maker 634 <version>.jar`, for computers that have Java 21, and `Map maker 634 <version> for Windows.zip`, which has Java in it.

## What is where

| Folder | What is in it |
| --- | --- |
| `src/main/resources/web` | The page: tools, panels and the 3D view |
| `src/main/kotlin` | Caches, maps, saving, import and export |
| `src/main/java` | Building the ground and objects with the classes of the client |
| `src/test` | Tests: `gradlew test`. Those that need a cache are skipped, unless `MAP_TEST_GAME` is a folder with `data/cache` in it |
| `src/main/resources/void` | The names that Void has for NPCs and objects, with its license (BSD 3-Clause, GregHib) |
| `libs` | The classes of the 634 client that the editor draws |

What is new in each version is in `src/main/resources/web/guide.js`, and the version itself is in `build.gradle.kts`.
