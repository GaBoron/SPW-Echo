plugins {
    java
    id("com.xuncorp.spw.workshop") version "0.1.0-dev24"
}

version = "0.1.0"
java { toolchain { languageVersion.set(JavaLanguageVersion.of(25)) } }

dependencies {
    compileOnly("com.github.Moriafly.spw-workshop-api:spw-workshop-api:0.1.0-dev24") { isTransitive = false }
    compileOnly("org.pf4j:pf4j:3.12.0")
    compileOnly("org.jetbrains.kotlin:kotlin-stdlib:2.4.20")
    testImplementation("junit:junit:4.13.2")
}

sourceSets.test { java.setSrcDirs(listOf("test/java")) }
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }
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
    PluginPermissions = listOf(com.xuncorp.spw.workshop.gradle.PluginPermission.LIBRARY_READ)
}

tasks.named<Zip>("plugin") {
    archiveFileName.set("spw-echo-${project.version}.spmod")
    from("PRIVACY.md", "README.md")
    into("docs") { from("docs/backend.md") }
}

tasks.register<Jar>("cliJar") {
    group = "build"
    description = "Build the standalone Echo history CLI"
    archiveBaseName.set("spw-echo-cli")
    from(sourceSets.main.get().output)
    exclude("**/EchoPlugin*.class", "**/EchoExtension.class", "META-INF/extensions.idx")
    manifest.attributes["Main-Class"] = "dev.gaboron.echo.EchoCli"
}
