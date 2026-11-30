plugins {
    id("dev.kikugie.stonecutter")
}

// The target src/ is currently written for. Switch with tools/build "Set active project to 26.3",
// and back with tools/build "Reset active project" before committing.
stonecutter active "1.21.1"

stonecutter parameters {
    // Applies the ["version"] sections of stonecutter.properties.toml.
    properties { tags(current.project) }
}

// The bundled BB runtime and plugin are the same for every Minecraft version, so the root project builds them once
// into build/ and every target's JAR packs that one output.

// Node, the pinned bb-app package and our supervisor for every platform in bb-runtime/platforms.json, as the mod
// extracts and runs them. One JAR carries them all, so launchers and mod sites can offer the same file to everyone.
val bbRuntimePins = files("bb-runtime/package.json", "bb-runtime/package-lock.json", "bb-runtime/platforms.json",
    "bb-runtime/supervisor.ts", "tools/bbruntime.py")
val packageBbRuntime = tasks.register<Exec>("packageBbRuntime") {
    inputs.files(bbRuntimePins)
    outputs.dir(layout.buildDirectory.dir("bb-runtime-jar"))
    commandLine("python3", "tools/bbruntime.py")
}

tasks.register<Exec>("packageBbPlugin") {
    // The plugin is built with the bundled BB's own CLI, which this assembles for the build's computer.
    mustRunAfter(packageBbRuntime)
    inputs.files(fileTree("bb-plugin") { exclude("node_modules/**", "dist/**") }, file("tools/package-plugin"), bbRuntimePins)
    outputs.file(layout.buildDirectory.file("bb-plugin.zip"))
    outputs.file(file("bb-plugin/dist/server.js"))
    outputs.file(file("bb-plugin/dist/host.js"))
    outputs.file(file("bb-plugin/dist/scripting/bot.js"))
    outputs.file(file("bb-plugin/dist/scripting/licenses.txt"))
    outputs.dir(layout.buildDirectory.dir("generated/files-view"))
    outputs.file(file("bb-plugin/node_modules/.package-lock.json"))
    commandLine("python3", "tools/package-plugin")
}
