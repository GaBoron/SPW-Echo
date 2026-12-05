import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    application
    kotlin("jvm")
    id("org.jetbrains.kotlin.plugin.compose")
}

layout.buildDirectory.set(layout.projectDirectory.dir("build/report-preview"))
java { toolchain { languageVersion.set(JavaLanguageVersion.of(25)) } }
kotlin { compilerOptions.jvmTarget.set(JvmTarget.JVM_25) }
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }

// Compile the host-independent readers and Compose faces directly from the plugin checkout.
val plugin = file(providers.gradleProperty("echoPluginDir").orElse("../SPW Echo").get())
require(plugin.resolve("src/main/java/dev/gaboron/echo/ReportHistory.java").isFile) {
    "Point -PechoPluginDir at a plugin checkout with the Echo report SDK and report renderer."
}
val hostJava = listOf(
    "CoverTier", "EchoEvent", "HostObservation", "ListeningReport", "PlaybackRecorder", "ReportAssets",
    "ReportDownloads", "ReportEdition", "ReportHistory", "ReportModule", "ReportRelease", "ReportResources", "Track", "WeekStore"
).map { "dev/gaboron/echo/$it.java" }
sourceSets.main {
    java.srcDir(plugin.resolve("src/main/java"))
    java.include(hostJava + "dev/gaboron/echo/reportapi/**")
    resources.srcDir(plugin.resolve("src/main/resources"))
    resources.include("dev/gaboron/echo/echo-v1-dictionary.txt")
}
kotlin.sourceSets.main {
    kotlin.srcDir(plugin.resolve("src/main/kotlin"))
    kotlin.include(
        "dev/gaboron/echo/ReportPreview*.kt",
        "dev/gaboron/echo/Studio*.kt",
        "dev/gaboron/echo/previewapi/**",
        "dev/gaboron/echo/reportapi/**",
        "dev/gaboron/echo/reports/CompiledReportPage.kt",
        "dev/gaboron/echo/reports/ReportCoverImage.kt",
        "dev/gaboron/echo/reports/ReportEditionDesign.kt"
    )
}

val os = System.getProperty("os.name").lowercase()
val arm = System.getProperty("os.arch") in listOf("aarch64", "arm64")
val desktop = when {
    os.startsWith("windows") -> if (arm) "windows-arm64" else "windows-x64"
    os.startsWith("mac") -> if (arm) "macos-arm64" else "macos-x64"
    else -> if (arm) "linux-arm64" else "linux-x64"
}
dependencies {
    implementation("org.jetbrains.compose.desktop:desktop-jvm-$desktop:1.13.0-rc01")
    implementation("io.github.moriafly:salt-ui:3.1.0-alpha02")
    implementation("com.google.code.gson:gson:2.14.0")
}
application {
    mainClass.set("dev.gaboron.echo.StudioKt")
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED") +
        if (os.startsWith("mac")) listOf("-XstartOnFirstThread") else emptyList()
}
distributions.main {
    contents.duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    contents.eachFile {
        if (relativePath.segments.firstOrNull() == "lib" && name.endsWith(".jar")) {
            val group = file.invariantSeparatorsPath.substringAfter("/files-2.1/", "").substringBefore('/')
            if (group.isNotEmpty()) name = "$group-$name"
        }
    }
}
tasks.startScripts {
    doLast {
        val windowsClasspath = "set CLASSPATH=%APP_HOME%\\lib\\*"
        val unixClasspath = "CLASSPATH=\$APP_HOME/lib/*"
        windowsScript.writeText(windowsScript.readText().replace(Regex("(?m)^set CLASSPATH=.*")) { windowsClasspath })
        unixScript.writeText(unixScript.readText().replace(Regex("(?m)^CLASSPATH=.*")) { unixClasspath })
    }
}

val availableEditions = listOf("month", "year").flatMap { kind ->
    file("editions/$kind").listFiles().orEmpty().filter { it.resolve("edition.properties").isFile }
}
val period = providers.gradleProperty("previewPeriod").orNull
    ?: availableEditions.maxOfOrNull { it.name } ?: "2000"
require(Regex("[0-9]{4}(-(0[1-9]|1[0-2]))?").matches(period)) { "Use YYYY or YYYY-MM for -PpreviewPeriod." }
extra["previewPeriod"] = period
val edition = file("editions/${if (period.length == 4) "year" else "month"}/$period")
val authoredSources = file("programs/$period/src/main").isDirectory
val existingProgram = providers.gradleProperty("previewProgram").orNull?.let { file(it) }
    ?: edition.resolve("program.jar").takeIf { !authoredSources && it.isFile }
val existingControls = providers.gradleProperty("previewControls").orNull?.let { file(it) }
val coverSource = file("programs/$period/src/cover")
val cover = sourceSets.create("cover") {
    java.setSrcDirs(listOf(coverSource.resolve("java")))
    resources.setSrcDirs(listOf(coverSource.resolve("resources")))
}
kotlin.sourceSets.named("cover") { kotlin.setSrcDirs(listOf(coverSource.resolve("kotlin"))) }
configurations[cover.compileOnlyConfigurationName].extendsFrom(configurations.implementation.get())
dependencies.add(cover.compileOnlyConfigurationName, sourceSets.main.get().output)

sourceSets.test { java.setSrcDirs(listOf("test/$period/java")) }
dependencies {
    testImplementation(cover.output)
    testImplementation(project(":program"))
    testImplementation("junit:junit:4.13.2")
}

val previewCover = tasks.register<Jar>("previewCoverJar") {
    from(cover.output)
    destinationDirectory.set(layout.buildDirectory.dir("preview/$period"))
    archiveFileName.set("cover.jar")
}
val coverJar = if (coverSource.isDirectory) previewCover.flatMap { it.archiveFile }
    else providers.provider { layout.projectDirectory.file("${edition.relativeTo(projectDir).invariantSeparatorsPath}/cover.jar") }

// Give the production asset reader a local view of the current artwork. Release files and index stay outside this task.
val previewArtwork = tasks.register<Zip>("previewArtwork") {
    from(edition) { include("edition.properties", "cover.webp", "motion.webp", "pages/**") }
    from(coverJar)
    destinationDirectory.set(layout.buildDirectory.dir("preview/$period"))
    archiveFileName.set("artwork.zip")
}

tasks.named<JavaExec>("run") {
    systemProperty("echo.studio.root", projectDir.absolutePath)
    systemProperty("echo.studio.plugin", plugin.absolutePath)
    for (key in listOf("previewPeriod", "previewFace", "previewPage", "previewEcho", "previewPictures", "previewZone")) {
        providers.gradleProperty(key).orNull?.let { systemProperty("echo.studio.$key", it) }
    }
}

tasks.register<Copy>("studioBuild") {
    into(layout.buildDirectory.dir("studio/$period"))
    from(previewArtwork)
    if (existingProgram != null) from(existingProgram) { rename { "program.jar" } }
    else if (authoredSources) {
        dependsOn(":program:jar")
        from(layout.buildDirectory.file("preview-program/$period/libs/program.jar"))
    }
    if (existingControls != null) from(existingControls) { rename { "preview-controls.jar" } }
    else if (existingProgram == null && authoredSources) {
        dependsOn(":program:previewControlsJar")
        from(layout.buildDirectory.file("preview-program/$period/libs/preview-controls.jar"))
    }
    val hasProgram = existingProgram != null || authoredSources
    val hasControls = existingControls != null || (existingProgram == null && authoredSources)
    inputs.property("hasProgram", hasProgram)
    inputs.property("hasControls", hasControls)
    doLast {
        destinationDir.resolve("studio.properties").writeText("program=$hasProgram\ncontrols=$hasControls\n")
    }
}
