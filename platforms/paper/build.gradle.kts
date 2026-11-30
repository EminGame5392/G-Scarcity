// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

plugins { id("gmc.java8-library-conventions") }

dependencyLocking { ignoredDependencies.add("com.destroystokyo.paper:paper-api") }

tasks.named<ProcessResources>("processResources") {
    val pluginVersion = project.version.toString()
    inputs.property("version", pluginVersion)
    filesMatching("plugin.yml") { expand("version" to pluginVersion) }
}

dependencies {
    implementation(project(":common"))
    compileOnly(libs.g.core.api)
    testImplementation(libs.g.core.api)
    compileOnly(libs.paper.api) {
        exclude(group = "junit")
        exclude(group = "org.hamcrest")
    }
    testImplementation(libs.paper.api) {
        exclude(group = "junit")
        exclude(group = "org.hamcrest")
    }
}
