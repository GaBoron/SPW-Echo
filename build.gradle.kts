import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    java
    kotlin("jvm") version "2.4.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
    id("com.xuncorp.spw.workshop") version "0.1.0-dev24"
}

version = "0.1.0"
java { toolchain { languageVersion.set(JavaLanguageVersion.of(25)) } }
kotlin { compilerOptions.jvmTarget.set(JvmTarget.JVM_25) }

dependencies {
    compileOnly("org.jetbrains.compose.desktop:desktop:1.13.0-rc01")
    compileOnly("org.jetbrains.compose.components:components-resources-desktop:1.12.2") { isTransitive = false }
    compileOnly("io.github.moriafly:salt-ui:3.1.0-alpha02")
    compileOnly("com.github.Moriafly.spw-workshop-api:spw-workshop-api:0.1.0-dev24") { isTransitive = false }
    compileOnly("org.pf4j:pf4j:3.12.0")
    compileOnly("org.jetbrains.kotlin:kotlin-stdlib:2.4.20")
    implementation("com.google.code.gson:gson:2.14.0")
    implementation("org.xerial:sqlite-jdbc:3.53.1.0")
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
        "**/sidebar/**", "**/reports/**", "**/reportapi/**", "META-INF/extensions.idx")
    manifest.attributes["Main-Class"] = "dev.gaboron.echo.EchoCli"
}

tasks.register<Jar>("reportSdkJar") {
    group = "build"
    description = "Build the SDK for independent Echo report editions"
    archiveBaseName.set("spw-echo-report-sdk")
    from(sourceSets.main.get().output)
    include("dev/gaboron/echo/reportapi/**", "META-INF/*.kotlin_module")
}
