pluginManagement {
    repositories {
        gradlePluginPortal()
        maven("https://maven.neoforged.net/releases/") { name = "NeoForged" }
        maven("https://maven.kikugie.dev/releases") { name = "KikuGie" }
    }
}

plugins {
    id("dev.kikugie.stonecutter") version "0.10"
    // Lets Gradle download the Java 25 it runs on, and each target's toolchain.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

// Every target is a Minecraft version on NeoForge. Each gets a project in versions/<version>, built by
// build.gradle.kts from the one source tree in src/.
stonecutter {
    create(rootProject) {
        versions("1.21.1", "26.3", "26.4")
        // src/ is committed as written for this target.
        vcsVersion = "26.4"
    }
}

rootProject.name = "TooManyAgents"
