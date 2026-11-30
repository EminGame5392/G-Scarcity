// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import java.util.zip.ZipFile

plugins {
    java
    alias(libs.plugins.shadow)
}

base { archivesName = "G-Scarcity" }
dependencies { implementation(project(":platforms:paper")) }

tasks.named<ShadowJar>("shadowJar") {
    archiveClassifier = "legacy"
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(rootProject.file("LICENSE")) { into("META-INF"); rename { "LICENSE-G-Scarcity.txt" } }
}

tasks.named("assemble") { dependsOn("shadowJar") }
val verifyLegacyJar = tasks.register("verifyLegacyJar") {
    val archive = tasks.named<ShadowJar>("shadowJar").flatMap { it.archiveFile }
    inputs.file(archive)
    doLast {
        ZipFile(archive.get().asFile).use { jar ->
            require(jar.getEntry("config.yml") != null)
            require(jar.getEntry("META-INF/LICENSE-G-Scarcity.txt") != null)
            val descriptor = jar.getInputStream(jar.getEntry("plugin.yml")).bufferedReader().use { it.readText() }
            require(descriptor.contains("depend: [G-Core]"))
            val classes = jar.entries().asSequence().filter { it.name.endsWith(".class") }.toList()
            require(classes.isNotEmpty())
            classes.forEach { entry ->
                require(entry.name.startsWith("xyz/gortex/gmcplugins/scarcity/")) { entry.name }
                jar.getInputStream(entry).use { input ->
                    val header = input.readNBytes(8)
                    val major = ((header[6].toInt() and 0xff) shl 8) or (header[7].toInt() and 0xff)
                    require(major == 52) { "${entry.name}: bytecode ${major}" }
                }
            }
        }
    }
}
tasks.named("check") { dependsOn(verifyLegacyJar) }
