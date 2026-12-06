package moe.yui.morph

import java.nio.file.Files
import java.nio.file.Paths
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 服务端线程与物品界面 API 的源码门禁。 */
class ArchitectureGuardTest {

    @Test
    fun `paper plugin descriptor declares folia support`() {
        val descriptor = Paths.get("src/main/resources/paper-plugin.yml")
        assertTrue(Files.isRegularFile(descriptor), "Missing src/main/resources/paper-plugin.yml")
        val text = Files.readString(descriptor)
        assertTrue(
            Regex("""(?m)^\s*folia-supported\s*:\s*true\s*$""").containsMatchIn(text),
            "paper-plugin.yml 必须声明 folia-supported: true",
        )
    }

    @Test
    fun `production Kotlin never calls legacy BukkitScheduler`() {
        val forbidden = Regex("""\bBukkit\s*(?:\.|::)\s*getScheduler\b|\b(?:server|getServer\s*\(\s*\))\s*\.\s*(?:get)?[Ss]cheduler\b|\.\s*getScheduler\s*\(\s*\)""")
        assertNoProductionMatches(forbidden, "禁止使用旧 BukkitScheduler（Folia 不兼容）")
    }

    @Test
    fun `production UI uses component metadata and no gray panes`() {
        assertNoProductionMatches(
            Regex("""\b(?:setDisplayName|setLore|GRAY_STAINED_GLASS_PANE)\b"""),
            "物品名称和描述必须用组件 API，底栏请用黑玻璃板",
        )
    }

    private fun assertNoProductionMatches(forbidden: Regex, reason: String) {
        val srcRoot = Paths.get("src/main")
        assertTrue(Files.isDirectory(srcRoot.resolve("kotlin")), "Missing src/main/kotlin")
        val violations = mutableListOf<String>()
        Files.walk(srcRoot).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.toFile().extension in setOf("kt", "java") }
                .forEach { file ->
                    val text = Files.readString(file)
                    forbidden.findAll(text).forEach { match ->
                        val line = text.take(match.range.first).count { it == '\n' } + 1
                        violations += "$file:$line -> ${match.value}"
                    }
                }
        }
        assertTrue(violations.isEmpty(), "$reason:\n${violations.joinToString("\n")}")
    }
}
