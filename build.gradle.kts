plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.shadow) apply false
    // Mod 节点由 loom-back-compat 按 MC 版本二选一（同一个 jar 里的两个插件）
    alias(libs.plugins.fabric.loom) apply false
    alias(libs.plugins.fabric.loom.remap) apply false
}

subprojects {
    group = rootProject.group
    version = rootProject.version

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = Charsets.UTF_8.name()
    }
}

// 插件跑在 Folia 26.3（Java 25）上；protocol 会打进每个版本的 Mod，最低要能在 1.21.11（Java 21）上加载。
// Mod 各节点的 Java 版本见 mod/build.gradle.kts。
project(":plugin") {
    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> { jvmToolchain(25) }
    }
}
project(":protocol") {
    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> { jvmToolchain(21) }
    }
}
