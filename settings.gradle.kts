pluginManagement {
    repositories {
        maven("https://maven.fabricmc.net/") { name = "Fabric" }
        maven("https://maven.kikugie.dev/releases") { name = "KikuGie" }
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    // Mod 多版本构建，见 https://stonecutter.kikugie.dev/
    id("dev.kikugie.stonecutter") version "0.9.8"
    // 按 MC 版本选择 fabric-loom-remap（混淆的 1.21.11）或 fabric-loom（26.1+）
    id("dev.kikugie.loom-back-compat") version "0.4.3"
    // 本机找不到对应 JDK 时自动下载（1.21.11 节点用 Java 21 编译和运行）
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/") { name = "PaperMC" }
        maven("https://repo.codemc.io/repository/maven-releases/") { name = "CodeMC" }
        maven("https://maven.fabricmc.net/") { name = "Fabric" }
    }
}

rootProject.name = "YuiMorph"

include("protocol", "plugin", "mod")

// Mod 的每个 MC 版本是一个子项目 :mod:<版本>（目录 mod/versions/<版本>），共用 mod/src 里的同一份代码，
// 版本差异写成 `//? if >=26.1 {` 这样的条件注释。版本相关的依赖写在 mod/versions/<版本>/gradle.properties。
stonecutter {
    create(":mod") {
        versions("1.21.11", "26.1.2", "26.2", "26.3")
        vcsVersion = "26.3"
    }
}
