import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.4.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
}

java { toolchain { languageVersion.set(JavaLanguageVersion.of(25)) } }
kotlin { compilerOptions.jvmTarget.set(JvmTarget.JVM_25) }

dependencies {
    compileOnly(files(providers.gradleProperty("echoReportSdk").get()))
    compileOnly("org.jetbrains.compose.desktop:desktop:1.13.0-rc01")
}

tasks.jar {
    archiveFileName.set("program.jar")
}
