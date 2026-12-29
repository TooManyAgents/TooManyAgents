import dev.kikugie.stonecutter.controller.task.StonecutterTaskMutexService
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption

// One target: a Minecraft version on NeoForge, in versions/<version>. tools/dev launches its clients and servers
// from the devLaunch description.

plugins {
    java
    id("net.neoforged.moddev") version "2.0.148"
    id("me.modmuss50.mod-publish-plugin") version "2.2.1"
}

val minecraft = sc.current.version
val javaVersion = sc.properties["game.java"].toInt()
group = "toomanyagents"
// The plugin manifest holds the release version for both halves and every target, and the mod's GitHub repository,
// which the mod metadata, the in-game links, agents and releases all follow.
@Suppress("UNCHECKED_CAST")
val manifest = JsonSlurper().parse(rootProject.file("bb-plugin/package.json")) as Map<String, Any>
version = manifest["version"] as String
// The mod compares plugin versions as x.y.z, so only the JAR's file name carries the Minecraft version.
if (!Regex("""\d+\.\d+\.\d+""").matches(version.toString()))
    throw GradleException("bb-plugin/package.json version must be x.y.z, not $version.")
val repository = manifest["repository"] as String
base.archivesName = "too-many-agents"
java.toolchain.languageVersion = JavaLanguageVersion.of(javaVersion)

val packagedJarRun = providers.gradleProperty("packagedJarRun").isPresent
// Gradle's packaged client plays in run/, the test client's game directory.
val runDirectory = rootProject.file("run")

// Holds the game directory through staging and launch, including task failures.
abstract class PackagedGameLock : BuildService<BuildServiceParameters.None>, AutoCloseable {
    private var channel: FileChannel? = null
    private var lock: FileLock? = null

    @Synchronized
    fun acquire(file: File) {
        if (lock != null) return
        file.parentFile.mkdirs()
        val opened = FileChannel.open(file.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        lock = try { opened.tryLock() } catch (_: OverlappingFileLockException) { null }
        if (lock == null) {
            opened.close()
            throw GradleException("Another development session is using run/. Stop it first (tools/dev stop test).")
        }
        channel = opened
    }

    override fun close() { channel?.close() }
}
val packagedGameLock = gradle.sharedServices.registerIfAbsent("tooManyAgentsPackagedGameLock-${project.name}", PackagedGameLock::class) {}

// A game directory's worlds belong to one Minecraft version; another version would upgrade them for good.
// tools/launcher.py keeps the same record.
fun claimGameDirectory() {
    packagedGameLock.get().acquire(runDirectory.resolve("dev.lock"))
    val record = runDirectory.resolve("too-many-agents/development-target")
    // Directories with worlds from before targets existed hold 1.21.1 worlds.
    val owner = if (record.isFile) record.readText().trim() else if (runDirectory.resolve("saves").exists()) "1.21.1" else null
    if (owner != null && owner != minecraft)
        throw GradleException("run/ holds Minecraft $owner worlds, which Minecraft $minecraft must not open.")
    record.parentFile.mkdirs()
    record.writeText("$minecraft\n")
}

repositories { mavenCentral() }
// The version ranges below are for jarJar's metadata; each prefers the version it resolves to. Re-listing their
// versions every day only gets CI rate limited by Maven Central. Gradle keeps this in int milliseconds, so more than
// 24 days overflows into "always expired".
configurations.configureEach { resolutionStrategy.cacheDynamicVersionsFor(24, "days") }
val jcef = configurations.create("jcef") { isTransitive = false }
// The Chromium build screens download, pinned with each platform's checksum; jcef's Java API must be the same release.
val jcefRelease = groovy.json.JsonSlurper().parse(rootProject.file("src/main/resources/too_many_agents/chromium.json")).let { (it as Map<*, *>)["release"] as String }
val jcefApi = "me.friwi:jcef-api:$jcefRelease"
val imageLibraries = listOf("com.twelvemonkeys.imageio:imageio-webp", "com.twelvemonkeys.imageio:imageio-core",
    "com.twelvemonkeys.imageio:imageio-metadata", "com.twelvemonkeys.common:common-lang",
    "com.twelvemonkeys.common:common-io", "com.twelvemonkeys.common:common-image")
dependencies {
    // Only the confined DFS object reader is used; never JGit's filesystem repository or transports.
    jarJar(implementation("org.eclipse.jgit:org.eclipse.jgit") {
        // Minecraft supplies these; the confined object reader uses no newer codec APIs.
        exclude(group = "commons-codec", module = "commons-codec")
        exclude(group = "org.slf4j", module = "slf4j-api")
    }) {
        version { strictly("7.4.0.202509020913-r") }
    }
    jarJar(implementation("com.googlecode.javaewah:JavaEWAH") {}) {
        version { strictly("1.2.3") }
    }

    imageLibraries.forEach { artifact ->
        jarJar(implementation(artifact) {}) { version { strictly("[3.12.0,3.13.0)"); prefer("3.12.0") } }
    }
    listOf("commonmark", "commonmark-ext-gfm-tables", "commonmark-ext-gfm-strikethrough",
        "commonmark-ext-task-list-items", "commonmark-ext-autolink").forEach { artifact ->
        jarJar(implementation("org.commonmark:$artifact") {}) {
            version { strictly("[0.30.0,0.31.0)"); prefer("0.30.0") }
        }
    }
    // Autolink's transitive dependency must also be available in the packaged mod.
    jarJar(implementation("org.nibor.autolink:autolink") {}) {
        version { strictly("[0.12.0,0.13.0)"); prefer("0.12.0") }
    }
    // The camera's vendored BlueMap code does its vector math with flow-math.
    jarJar(implementation("com.flowpowered:flow-math") {}) {
        version { strictly("[1.0.3,1.1)"); prefer("1.0.3") }
    }
    // WebRTC's audio processing, for echo cancellation. Only its Java half: the native library for the
    // player's platform is downloaded with Mouthpiece, the first time they talk out loud, or from settings,
    // pinned in src/main/resources/too_many_agents/echo.json, which must name this release.
    jarJar(implementation("dev.onvoid.webrtc:webrtc-java") {}) {
        version { strictly("[1.0.2]"); prefer("1.0.2") }
    }
    // Opus in Java, which compresses the players' voices.
    jarJar(implementation("io.github.jaredmdobson:concentus") {}) {
        version { strictly("[1.0.2]"); prefer("1.0.2") }
    }
    // Embedded Chromium for screens. Minecraft already ships the commons/gson libraries jcefmaven wants.
    jcef("me.friwi:jcefmaven:152.0.6")
    jcef(jcefApi)
    compileOnly(files(jcef))
}
// jcef's classes join our mod's own module, so our off-screen browser can extend its package-private base.
val unpackJcef = tasks.register<Sync>("unpackJcef") {
    from({ jcef.map { zipTree(it) } })
    exclude("META-INF/**")
    into(layout.buildDirectory.dir("jcef-classes"))
}
sourceSets.main {
    output.dir(mapOf("builtBy" to unpackJcef), layout.buildDirectory.dir("jcef-classes"))
    // Data files whose format differs between Minecraft versions, kept whole for each format: 26.3's serves 26.4 too.
    resources.srcDir(rootProject.file("src/main/resources-" + if (sc.current.parsed >= "26.3") "26.3" else "1.21.1"))
}
// A fresh test run starts muted, without the narrator prompt or tutorial toasts.
// Existing options are left alone.
val quietTestOptions = tasks.register("quietTestOptions") {
    usesService(packagedGameLock)
    val options = runDirectory.resolve("options.txt")
    val dataVersion = sc.properties["game.data_version"]
    onlyIf { !options.exists() }
    doLast {
        claimGameDirectory()
        options.parentFile.mkdirs()
        options.writeText(listOf("version:$dataVersion", "onboardAccessibility:false", "narrator:0", "soundCategory_master:0.0",
            "tutorialStep:none", "pauseOnLostFocus:false").joinToString("\n") + "\n")
    }
}
val stagePackagedTooManyAgents = tasks.register<Copy>("stagePackagedTooManyAgents") {
    usesService(packagedGameLock)
    // The JAR tools/build built, as a file: packaged runs leave out the access transformers, so must not rebuild it.
    val artifact = layout.buildDirectory.file("libs/too-many-agents-$version+$minecraft.jar")
    from(artifact)
    into(runDirectory.resolve("mods"))
    doFirst {
        if (!packagedJarRun) throw GradleException("Use runPackagedClient -PpackagedJarRun after tools/build :$minecraft:build.")
        if (!artifact.get().asFile.isFile) throw GradleException("Build the TooManyAgents JAR first with tools/build :$minecraft:build.")
        claimGameDirectory()
        delete(fileTree(runDirectory.resolve("mods")) { include("too-many-agents*.jar") })
    }
}

neoForge {
    version = sc.properties["deps.neoforge"]
    // The target's own copy, with its version conditions applied.
    accessTransformers.from(tasks.named("stonecutterGenerate").map {
        layout.buildDirectory.file("generated/stonecutter/main/resources/META-INF/accesstransformer.cfg")
    })
    // Packaged runs must obtain access changes from the JAR, not the development sources.
    if (packagedJarRun) accessTransformers.files.setFrom()
    runs {
        // Compiles access transformers for development. tools/dev launches clients.
        register("client") {
            client()
        }
        register("packagedClient") {
            client()
            gameDirectory = runDirectory
            loadedMods = emptySet()
            taskBefore(stagePackagedTooManyAgents)
            if (providers.gradleProperty("devWorld").isPresent) {
                taskBefore(quietTestOptions)
                systemProperty("too_many_agents.devWorld", "true")
            }
        }
        // tools/dev server launches it in run/server with the packaged JAR in its mods folder.
        register("packagedServer") {
            server()
            loadedMods = emptySet()
        }
    }
    mods {
        register("too_many_agents") { sourceSet(sourceSets.main.get()) }
    }
}

// ModDevGradle's run task types are internal; read their properties by name.
fun Task.runFiles(name: String) = property(name) as ConfigurableFileCollection
fun Task.runFile(name: String) = (property(name) as RegularFileProperty).get().asFile

// Every supported launch loads the packaged mod, which supplies these libraries through jar-in-jar.
// Adding them to NeoForge's legacy classpath as well creates duplicate Java modules.

tasks.named("runClient") {
    doFirst { throw GradleException("Start development clients with tools/dev (tools/dev start test for the test world).") }
}
tasks.named("runPackagedServer") {
    runFiles("classpathProvider").setFrom(configurations.runtimeClasspath)
    doFirst { throw GradleException("Start the development server with tools/dev server start.") }
}
tasks.named("runPackagedClient") {
    // Empty loadedMods alone still lets FML discover main's processed resources on the classpath.
    runFiles("classpathProvider").setFrom(configurations.runtimeClasspath)
    usesService(packagedGameLock)
    doFirst {
        if (!packagedJarRun) throw GradleException("Use runPackagedClient -PpackagedJarRun after tools/build :$minecraft:build.")
        claimGameDirectory()
    }
}

tasks.named("createMinecraftArtifacts") {
    dependsOn("stonecutterGenerate")
    usesService(StonecutterTaskMutexService.create(gradle, name))
}

// tools/dev freezes the packaged JAR with this launch description and starts the JVM itself.
tasks.register("devLaunch") {
    val jar = tasks.jar
    val output = layout.buildDirectory.file("dev/launch.json")
    val launcher = javaToolchains.launcherFor(java.toolchain)
    dependsOn("preparePackagedClientRun", "preparePackagedServerRun", jar)
    outputs.file(output)
    outputs.upToDateWhen { false }
    doLast {
        val projectOutput = sourceSets.main.get().output.classesDirs.files + sourceSets.main.get().output.resourcesDir!!
        fun describe(run: String, prepare: String): Map<String, Any> {
            val runTask = tasks.getByName(run)
            val classpath = runTask.runFiles("classpathProvider").files
            if (classpath.any { entry -> projectOutput.any { entry.toPath().startsWith(it.toPath()) } })
                throw GradleException("The $run classpath includes project output.")
            val prepareTask = tasks.getByName(prepare)
            return mapOf(
                "mainClass" to (runTask.property("mainClass") as Property<*>).get(),
                "classpath" to classpath.map { it.absolutePath },
                "vmArgsFile" to prepareTask.runFile("vmArgsFile").absolutePath,
                "programArgsFile" to prepareTask.runFile("programArgsFile").absolutePath,
            )
        }
        output.get().asFile.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(
            mapOf(
                "target" to project.name,
                "version" to project.version.toString(),
                "jar" to jar.get().archiveFile.get().asFile.absolutePath,
                "java" to launcher.get().executablePath.asFile.absolutePath,
            ) + describe("runPackagedClient", "preparePackagedClientRun") + mapOf(
                "server" to describe("runPackagedServer", "preparePackagedServerRun"),
            )
        )) + "\n")
    }
}

tasks.jar {
    archiveVersion = "${project.version}+$minecraft"
}

tasks.processResources {
    // The root project builds the bundled plugin and the agent runtime's pins once for every target.
    dependsOn(":packageBbPlugin", ":packageBbRuntime")
    val shared = rootProject.layout.buildDirectory
    from(shared.file("bb-plugin.zip")) { into("too_many_agents") }
    from(shared.dir("bb-runtime-jar")) {
        include("runtime.json", "package.json", "package-lock.json", "supervisor.ts")
        into("too_many_agents/bb-runtime")
    }
    from(shared.dir("generated/files-view"))
    val metadata = mapOf(
        "version" to project.version.toString(), "repository" to repository, "minecraft" to minecraft,
        "minecraft_range" to sc.properties["mod.minecraft_range"], "neoforge_range" to sc.properties["mod.neoforge_range"],
    )
    inputs.properties(metadata)
    from(rootProject.file("bb-plugin/surface/tools.json")) { into("too_many_agents/surface") }
    from(rootProject.file("LICENSE"))
    filesMatching("META-INF/neoforge.mods.toml") { expand(metadata) }
    // Local agent state can appear in any directory; keep it out of the JAR.
    exclude("**/.claude", "**/.claude/**")
}
tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    // Shows every compile error, not the first hundred.
    options.compilerArgs.addAll(listOf("-Xmaxerrs", "10000", "-Xmaxwarns", "10000"))
}
tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// A version tag's CI run uploads the JARs it built and tested (-PreleaseJars names their folder) to the mod sites
// named in gradle.properties, with the GitHub release's notes. -PdryRun writes what would be uploaded into each
// target's build/ instead.
publishMods {
    file = providers.gradleProperty("releaseJars")
        .map { rootProject.layout.projectDirectory.dir(it).file("too-many-agents-${project.version}+$minecraft.jar") }
        .orElse(tasks.jar.flatMap { it.archiveFile })
    displayName = "Too Many Agents ${project.version} for Minecraft $minecraft"
    // Every target shares the release number, so the sites tell their files apart by Minecraft version, as the JARs do.
    version = "${project.version}+$minecraft"
    changelog = providers.environmentVariable("RELEASE_NOTES").orElse("")
    type = STABLE
    modLoaders.add("neoforge")
    dryRun = providers.gradleProperty("dryRun").isPresent
    findProperty("modrinthProject")?.toString()?.takeIf { it.isNotBlank() }?.let { id ->
        modrinth {
            accessToken = providers.environmentVariable("MODRINTH_TOKEN")
            projectId = id
            minecraftVersions.add(minecraft)
            environment = CLIENT_AND_SERVER
        }
    }
    findProperty("curseforgeProject")?.toString()?.takeIf { it.isNotBlank() }?.let { id ->
        curseforge {
            accessToken = providers.environmentVariable("CURSEFORGE_TOKEN")
            projectId = id
            minecraftVersions.add(minecraft)
            javaVersions.add(JavaVersion.toVersion(javaVersion))
            client = true
            server = true
        }
    }
}
