import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    java
    kotlin("jvm") version "2.4.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
    id("com.xuncorp.spw.workshop") version "0.1.0-dev24"
}

version = "0.2.1"
java { toolchain { languageVersion.set(JavaLanguageVersion.of(25)) } }
kotlin { compilerOptions.jvmTarget.set(JvmTarget.JVM_25) }

val embeddedPluginLibraries = configurations.create("embeddedPluginLibraries") {
    isCanBeConsumed = false
    attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
}
configurations.compileOnly { extendsFrom(embeddedPluginLibraries) }
configurations.testImplementation { extendsFrom(embeddedPluginLibraries) }

dependencies {
    compileOnly("org.jetbrains.compose.desktop:desktop:1.13.0-rc01")
    compileOnly("org.jetbrains.compose.components:components-resources-desktop:1.12.2") { isTransitive = false }
    compileOnly("io.github.moriafly:salt-ui:3.1.0-alpha02")
    compileOnly("com.github.Moriafly.spw-workshop-api:spw-workshop-api:0.1.0-dev24") { isTransitive = false }
    compileOnly("org.pf4j:pf4j:3.12.0")
    compileOnly("org.jetbrains.kotlin:kotlin-stdlib:2.4.20")
    add(embeddedPluginLibraries.name, "com.google.code.gson:gson:2.14.0")
    add(embeddedPluginLibraries.name, "org.xerial:sqlite-jdbc:3.53.1.0")
    testImplementation("junit:junit:4.13.2")
}
configurations.runtimeClasspath { exclude(group = "org.jetbrains.kotlin") }

sourceSets.test { java.setSrcDirs(listOf("test/java")) }
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }
tasks.processResources {
    into("dev/gaboron/echo/sidebar") { from("PRIVACY.md") }
}
tasks.jar {
    manifest.attributes["Main-Class"] = "dev.gaboron.echo.EchoCli"
}

spmod {
    PluginId = "dev.gaboron.echo"
    PluginClass = "dev.gaboron.echo.EchoPlugin"
    PluginName = "Echo"
    PluginProvider = "GaBoron"
    PluginVersion = project.version.toString()
    PluginDescription = "SPW 本地听歌记录"
    PluginOpenSourceUrl = "https://github.com/GaBoron/SPW-Echo"
    PluginHasConfig = true
    PluginPermissions = listOf(
        com.xuncorp.spw.workshop.gradle.PluginPermission.LIBRARY_READ,
        com.xuncorp.spw.workshop.gradle.PluginPermission.CLASS_TRANSFORM
    )
}

tasks.named<Zip>("plugin") {
    archiveFileName.set("spw-echo-${project.version}.spmod")
    // Host history import uses SQLite only on Windows. Keep the two 64-bit DLLs.
    val sqliteNative = "org/sqlite/native/"
    val windowsSqliteLibraries = listOf(
        "${sqliteNative}Windows/x86_64/sqlitejdbc.dll",
        "${sqliteNative}Windows/aarch64/sqlitejdbc.dll"
    )
    // An open dependency JAR can prevent SPW from moving the old installation on Windows.
    into("classes") {
        from(embeddedPluginLibraries.elements.map { libraries ->
            libraries.map { library ->
                zipTree(library.asFile).matching {
                    exclude { entry ->
                        val path = entry.path
                        path.startsWith(sqliteNative) && windowsSqliteLibraries.none { dll ->
                            dll == path || dll.startsWith("$path/")
                        }
                    }
                }
            }
        })
        exclude("META-INF/MANIFEST.MF", "META-INF/versions/**", "module-info.class",
            "org/sqlite/SQLiteJDBCLoader\$VersionHolder.class")
    }
    from("PRIVACY.md", "README.md")
    into("docs") {
        from("docs/backend.md", "docs/report-editions.md", "docs/echo-format.md", "docs/echo-events.md")
        from("tools/read_echo.py", "src/main/resources/dev/gaboron/echo/echo-v1-dictionary.txt")
    }
}

val standardPlugin = tasks.named<Zip>("plugin")
tasks.register<Zip>("pluginUnlocked") {
    group = "development"
    description = "Build a local development package with all report editions available for preview"
    dependsOn(standardPlugin)
    destinationDirectory.set(layout.buildDirectory.dir("development"))
    archiveFileName.set("spw-echo-${project.version}-unlocked.spmod")
    from(standardPlugin.flatMap { it.archiveFile }.map { zipTree(it.asFile) })
    from("src/unlockedPreview/resources") { into("classes") }
}

tasks.register<Jar>("cliJar") {
    group = "build"
    description = "Build the standalone Echo history CLI"
    archiveBaseName.set("spw-echo-cli")
    from(sourceSets.main.get().output)
    exclude("**/EchoPlugin*.class", "**/EchoExtension.class", "**/Native*Capture*.class",
        "**/sidebar/**", "**/reports/**", "**/reportapi/**", "org/sqlite/**", "META-INF/extensions.idx")
    manifest.attributes["Main-Class"] = "dev.gaboron.echo.EchoCli"
}

tasks.register<Jar>("reportSdkJar") {
    group = "build"
    description = "Build the SDK for independent Echo report editions"
    archiveBaseName.set("spw-echo-report-sdk")
    from(sourceSets.main.get().output)
    include("dev/gaboron/echo/reportapi/**", "META-INF/*.kotlin_module")
}

val hookVersion = providers.gradleProperty("spwHookHelperVersion").orNull?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?: error("Missing spwHookHelperVersion in gradle.properties")
val embeddedHooks = configurations.create("embeddedHooks") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies.add(embeddedHooks.name, "io.github.gaboron:spw-hook-helper:$hookVersion")
configurations.compileOnly { extendsFrom(embeddedHooks) }
configurations.testImplementation { extendsFrom(embeddedHooks) }

val verifyEmbeddedHooks = tasks.register("verifyEmbeddedHooks") {
    val expected = "spw-hook-helper-$hookVersion.jar"
    val jars = embeddedHooks.elements
    inputs.files(jars)
    doLast {
        val jar = jars.get().single().asFile
        check(jar.name == expected) {
            "SPW Hook Helper version mismatch: expected $expected from gradle.properties, got ${jar.name} ($jar)"
        }
    }
}
tasks.named("compileKotlin") { dependsOn(verifyEmbeddedHooks) }

tasks.named<Zip>("plugin") {
    into("classes") {
        from(embeddedHooks.elements.map { files ->
            val jar = files.single().asFile
            check(jar.name == "spw-hook-helper-$hookVersion.jar") { "Unexpected SPW Hook Helper: $jar" }
            zipTree(jar)
        })
        include("io/github/gaboron/spwhooks/**", "META-INF/spw-hook-helper.kotlin_module")
    }
}
