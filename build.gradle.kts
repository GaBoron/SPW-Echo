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
    "ReportEdition", "ReportHistory", "ReportModule", "ReportRelease", "ReportResources", "Track", "WeekStore"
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
        "dev/gaboron/echo/previewapi/**",
        "dev/gaboron/echo/reportapi/**",
        "dev/gaboron/echo/reports/CompiledReportPage.kt",
        "dev/gaboron/echo/reports/FallingLeafMotion.kt",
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
}
application { mainClass.set("dev.gaboron.echo.ReportPreviewKt") }

val period = providers.gradleProperty("previewPeriod").orElse("2026-12").get()
require(Regex("[0-9]{4}(-(0[1-9]|1[0-2]))?").matches(period)) { "Use YYYY or YYYY-MM for -PpreviewPeriod." }
extra["previewPeriod"] = period
val edition = file("editions/${if (period.length == 4) "year" else "month"}/$period")
val authoredSources = file("programs/$period/src/main").isDirectory
val existingProgram = providers.gradleProperty("previewProgram").orNull?.let { file(it) }
    ?: edition.resolve("program.jar").takeIf { !authoredSources && it.isFile }
val existingControls = providers.gradleProperty("previewControls").orNull?.let { file(it) }

// Give the production asset reader a local view of the current artwork. Release files and index stay outside this task.
val previewArtwork = tasks.register<Zip>("previewArtwork") {
    from(edition) { include("edition.properties", "cover.webp", "motion.webp", "pages/**") }
    destinationDirectory.set(layout.buildDirectory.dir("preview/$period"))
    archiveFileName.set("artwork.zip")
}

tasks.named<JavaExec>("run") {
    dependsOn(previewArtwork)
    if (existingProgram == null) dependsOn(":program:jar")
    if (existingControls == null && existingProgram == null) dependsOn(":program:previewControlsJar")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    doFirst {
        require(edition.resolve("edition.properties").isFile && edition.resolve("cover.webp").isFile) {
            "Missing edition.properties or cover.webp in $edition"
        }
        val program = existingProgram ?: layout.buildDirectory.file("preview-program/libs/program.jar").get().asFile
        systemProperty("echo.preview.period", period)
        systemProperty("echo.preview.artwork", previewArtwork.get().archiveFile.get().asFile.absolutePath)
        systemProperty("echo.preview.program", program.absolutePath)
        val controls = existingControls ?: if (existingProgram == null) {
            layout.buildDirectory.file("preview-program/libs/preview-controls.jar").get().asFile
        } else null
        controls?.let { systemProperty("echo.preview.controls", it.absolutePath) }
        systemProperty("echo.preview.example", existingProgram == null && !authoredSources)
        providers.gradleProperty("previewEcho").orNull?.let { systemProperty("echo.preview.history", file(it).absolutePath) }
        providers.gradleProperty("previewCases").orNull?.let { systemProperty("echo.preview.cases", file(it).absolutePath) }
        providers.gradleProperty("previewZone").orNull?.let { systemProperty("echo.preview.zone", it) }
    }
    if (os.startsWith("mac")) jvmArgs("-XstartOnFirstThread")
}
