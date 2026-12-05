import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    id("org.jetbrains.kotlin.plugin.compose")
}

java { toolchain { languageVersion.set(JavaLanguageVersion.of(25)) } }
kotlin { compilerOptions.jvmTarget.set(JvmTarget.JVM_25) }
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }

dependencies {
    if (project == rootProject) {
        compileOnly(files(providers.gradleProperty("echoReportSdk").get()))
    } else {
        compileOnly(project(":"))
    }
    compileOnly("org.jetbrains.compose.desktop:desktop:1.13.0-rc01")
}

if (project != rootProject) {
    layout.buildDirectory.set(rootProject.layout.buildDirectory.dir("preview-program/${rootProject.extra["previewPeriod"]}"))
    val authored = rootProject.file("programs/${rootProject.extra["previewPeriod"]}/src/main")
    if (authored.isDirectory) {
        sourceSets.main {
            java.setSrcDirs(listOf(authored.resolve("java")))
            resources.setSrcDirs(listOf(authored.resolve("resources")))
        }
        kotlin.sourceSets.main { kotlin.setSrcDirs(listOf(authored.resolve("kotlin"))) }
    }

    val preview = sourceSets.create("preview")
    kotlin.target.compilations.getByName("preview").associateWith(kotlin.target.compilations.getByName("main"))
    val previewRoot = authored.resolveSibling("preview")
    preview.java.setSrcDirs(listOf(previewRoot.resolve("java")))
    preview.resources.setSrcDirs(listOf(previewRoot.resolve("resources")))
    kotlin.sourceSets.named("preview") { kotlin.setSrcDirs(listOf(previewRoot.resolve("kotlin"))) }
    configurations[preview.compileOnlyConfigurationName].extendsFrom(configurations.compileOnly.get())
    dependencies.add(preview.compileOnlyConfigurationName, sourceSets.main.get().output)
    tasks.register<Jar>("previewJar") {
        from(preview.output)
        archiveFileName.set("preview.jar")
    }
}

tasks.jar {
    archiveFileName.set("program.jar")
}
