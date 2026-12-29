import proguard.gradle.ProGuardTask

buildscript {
    repositories { mavenCentral() }
    dependencies { classpath("com.guardsquare:proguard-gradle:7.10.0") }
}

plugins {
    kotlin("jvm") version "2.5.0"
    application
}

// What is new in each version is in guide.js
version = "1.1"

repositories { mavenCentral() }

kotlin { jvmToolchain(21) }

// There is a map maker for each version of the game, made of the same code: gradlew -Prevision=634 makes the one for the server Void
val revision = (findProperty("revision") ?: "667").toString()
require(revision == "667" || revision == "634") { "There is no map maker for $revision" }
val title = if (revision == "667") "Map maker" else "Map maker $revision"
if (revision != "667") layout.buildDirectory = file("build/$revision")

dependencies {
    // The classes of the 667 client build the ground and the objects
    implementation(fileTree("libs") { include("*.jar") })
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("com.google.code.gson:gson:2.15.0")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
    maxParallelForks = 2
}

tasks.withType<JavaCompile> { options.encoding = "UTF-8" }

tasks.processResources {
    val words = mapOf("version" to version, "revision" to revision, "title" to title, "caps" to title.uppercase())
    inputs.properties(words)
    filesMatching("version.txt") { expand(words) }
}

// ---------------------------------------------------------------------------------------------------- the map maker for other people

// Runs in an old Java as well, to say that it needs a newer one
val start: SourceSet by sourceSets.creating
tasks.named<JavaCompile>(start.compileJavaTaskName) {
    options.release = 8
    options.compilerArgs.add("-Xlint:-options")
}

// The client has much more beside it that is not needed to draw a map
val needed = listOf("runescape", "export", "stub", "gson", "kotlin-stdlib", "commons-compress", "commons-io")

// Bundles the web page's many files into one and minifies it, with esbuild (needs Node). The readable files stay for development;
// only the jar that is given away gets the bundled one, so the page is not plain text in it.
val webBundle = layout.buildDirectory.file("webmin/app.js")
val minifyWeb by tasks.registering(Exec::class) {
    description = "Bundles and minifies the web page into one file"
    val web = file("src/main/resources/web")
    inputs.dir(web)
    outputs.file(webBundle)
    workingDir = web
    doFirst { webBundle.get().asFile.parentFile.mkdirs() }
    commandLine("cmd", "/c", "npx", "-y", "esbuild", "app.js", "--bundle", "--minify", "--format=esm", "--target=es2020", "--legal-comments=none", "--outfile=${webBundle.get().asFile.path}")
}

val bigJar by tasks.registering(Jar::class) {
    description = "One file that needs nothing else but Java, before it is scrambled"
    archiveFileName = "$title $version.jar"
    destinationDirectory = layout.buildDirectory.dir("plain")
    manifest { attributes("Main-Class" to "MapMaker", "Implementation-Title" to title, "Implementation-Version" to version, "Multi-Release" to true) }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    dependsOn(minifyWeb)
    // Leave out the readable page files, and put in the one bundled file instead.
    from(start.output)
    from(sourceSets.main.get().output) { exclude("web/*.js") }
    from(webBundle) { into("web") }
    from(configurations.runtimeClasspath.map { files -> files.filter { file -> needed.any { file.name.startsWith(it) } }.map(::zipTree) }) {
        exclude("META-INF/MANIFEST.MF", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/maven/**", "**/module-info.class")
    }
}

// Renames the classes and methods of the tool, so a decompiler gives a mess. Rules are in src/app/scramble.pro.
val scramble by tasks.registering(ProGuardTask::class) {
    description = "Scrambles the tool's own code in the jar"
    dependsOn(bigJar)
    val home = javaToolchains.launcherFor(java.toolchain).get().metadata.installationPath
    injars(bigJar.flatMap { it.archiveFile })
    outjars(layout.buildDirectory.file("release/$title $version.jar"))
    libraryjars(fileTree(home.dir("jmods")) { include("*.jmod") })
    configuration("src/app/scramble.pro")
    // The map from scrambled names back to real ones, to read a crash report with. Kept out of the jar, never given away.
    val mapping = layout.buildDirectory.file("scramble/mapping.txt")
    doFirst { mapping.get().asFile.parentFile.mkdirs() }
    printmapping(mapping)
}
val scrambledJar = scramble.map { layout.buildDirectory.file("release/$title $version.jar").get() }

val windowsApp by tasks.registering(Exec::class) {
    description = "A program for Windows with Java in it"
    val launcher = javaToolchains.launcherFor(java.toolchain)
    val jar = scrambledJar
    val input = temporaryDir.resolve("input")
    val output = layout.buildDirectory.dir("app").get().asFile
    inputs.file(jar)
    inputs.dir("src/app")
    outputs.dir(output)
    doFirst {
        delete(input, output)
        copy { from(jar); into(input) }
        executable = launcher.get().metadata.installationPath.file("bin/jpackage").asFile.path
        args("--type", "app-image", "--name", title, "--app-version", version, "--description", "Map maker for revision $revision", "--vendor", "Map maker",
            "--input", input, "--main-jar", jar.get().asFile.name, "--main-class", "MapMaker", "--icon", file("src/app/icon.ico"), "--dest", output,
            "--java-options", "-Xmx3g", "--add-modules", "java.base,java.desktop,java.sql,java.logging,java.management,jdk.httpserver,jdk.unsupported",
            "--jlink-options", "--strip-debug --no-man-pages --no-header-files --compress=zip-6")
    }
}

// Both of them are what a friend can get: gradlew release
val release by tasks.registering(Zip::class) {
    description = "Makes the map maker for other people, in build/release"
    archiveFileName = "$title $version for Windows.zip"
    destinationDirectory = layout.buildDirectory.dir("release")
    val words = mapOf("version" to version, "revision" to revision, "title" to title, "caps" to title.uppercase())
    inputs.properties(words)
    from(windowsApp)
    from("src/app") {
        include("How to use.txt")
        filteringCharset = "UTF-8"
        expand(words)
    }
}

// gradlew run opens it. It needs no server: --own keeps the maps in a folder of the user
application {
    mainClass = "org.redrune.maps.MainKt"
    applicationDefaultJvmArgs = listOf("-Xmx3g")
}
tasks.run.configure { args("--own") }
