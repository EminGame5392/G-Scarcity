// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

import org.gradle.api.initialization.resolve.RepositoriesMode

pluginManagement {
    includeBuild("build-logic")
    repositories { gradlePluginPortal() }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        exclusiveContent {
            forRepository { maven("https://repo.papermc.io/repository/maven-public/") { name = "papermc" } }
            filter {
                includeModule("com.destroystokyo.paper", "paper-api")
                includeModule("com.destroystokyo.paper", "paper-parent")
            }
        }
    }
}

includeBuild("../G-Core")
rootProject.name = "g-scarcity"
include("common", "platforms:paper", "distributions:legacy")
