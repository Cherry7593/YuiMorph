// 每个 MC 版本节点（mod/versions/<版本>）的构建脚本。源码都在 mod/src，由 Stonecutter 按版本处理条件注释。
plugins {
    alias(libs.plugins.kotlin.jvm)
    // 按版本应用 fabric-loom-remap（1.21.11，混淆）或 fabric-loom（26.1+）
    id("dev.kikugie.loom-back-compat")
}

val minecraft = sc.current.version
val javaVersion = property("deps.java").toString().toInt()
val mcCompat = property("mod.mc_compat").toString()

base.archivesName = "yuimorph-fabric"
version = "${rootProject.version}+$minecraft"

java.toolchain.languageVersion = JavaLanguageVersion.of(javaVersion)
kotlin.jvmToolchain(javaVersion)

loom {
    splitEnvironmentSourceSets()
    mods {
        register("yuimorph") {
            sourceSet(sourceSets.main.get())
            sourceSet(sourceSets["client"])
        }
    }
}

// 客户端自动化测试：./gradlew :mod:26.3:runClientGameTest（会打开一个游戏窗口，测试完自动关闭）
fabricApi {
    configureTests {
        createSourceSet = true
        modId = "yuimorph-gametest"
        enableGameTests = false
        enableClientGameTests = true
        eula = true
        // 保留运行目录，便于预置 options.txt（例如在 macOS 上切换到 Vulkan）
        clearRunDirectory = false
    }
}

dependencies {
    minecraft("com.mojang:minecraft:$minecraft")
    // 1.21.11 用 Mojang 官方映射；26.1 起游戏不再混淆，这一行不起作用
    loomx.applyMojangMappings()

    // 26.1+ 上 loom-back-compat 把 mod* 配置映射成普通配置
    modImplementation(libs.fabric.loader)
    modImplementation("net.fabricmc.fabric-api:fabric-api:${property("deps.fabric_api")}")
    modImplementation(libs.fabric.kotlin)

    // 协议模块打包进 Mod（jar-in-jar）
    implementation(project(":protocol"))
    include(project(":protocol"))

    testImplementation(platform(libs.junit.bom))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 单元测试只测客户端里不依赖游戏类的纯计算代码
sourceSets.named("test") {
    compileClasspath += sourceSets["client"].output
    runtimeClasspath += sourceSets["client"].output
}

tasks.test {
    useJUnitPlatform()
}

// 只在部分版本存在的 Mixin（mixin 配置是 JSON，不能写条件注释，在这里按版本补进列表）
val versionMixins = buildList {
    // 26.3 才有第一人称的提取阶段（PlayerRenderState）；之前的版本在 FirstPersonHandsMixin 里提取
    if (sc.current.parsed >= "26.3") addAll(listOf("LevelExtractorMixin", "PlayerRenderStateMixin"))
}

// fabric.mod.json 在 main，mixin 配置在 client
tasks.withType<ProcessResources>().configureEach {
    val props = mapOf(
        "version" to project.version.toString(),
        "minecraft" to mcCompat,
        "java" to javaVersion.toString(),
        "versionMixins" to versionMixins.joinToString("") { ",\n    \"$it\"" },
    )
    inputs.properties(props)
    filesMatching(listOf("fabric.mod.json", "yuimorph.client.mixins.json")) { expand(props) }
}

tasks.matching { it.name == "runClientGameTest" }.configureEach {
    this as JavaExec
    // 第一人称手臂画廊只截部分生物：./gradlew :mod:26.3:runClientGameTest -ParmGallery=pig,zombie
    providers.gradleProperty("armGallery").orNull?.let { systemProperty("yuimorph.armGallery", it) }
    // 连真实服务器的端到端测试（见 ServerE2EGameTest）：-Pyuimorph.e2e=localhost:25570
    providers.gradleProperty("yuimorph.e2e").orNull?.let {
        systemProperty("yuimorph.e2e", it)
        // gametest 的网络同步只支持内置服务器，连外部服务器时要关掉
        systemProperty("fabric.client.gametest.disableNetworkSynchronizer", "true")
    }
}

// 测试源码需要访问客户端代码
sourceSets.named("gametest") {
    compileClasspath += sourceSets["client"].output
    runtimeClasspath += sourceSets["client"].output
}

// 把可发布的 jar 收集到仓库根目录的 build/libs/mod/
tasks.register<Copy>("collectJar") {
    group = "build"
    from(loomx.modJar.flatMap { it.archiveFile })
    into(rootProject.layout.buildDirectory.dir("libs/mod"))
}
