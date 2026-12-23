pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "akebono"
include(":app")
include(":moonlight")
project(":moonlight").projectDir = file("../moonlight")
