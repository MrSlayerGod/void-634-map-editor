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
