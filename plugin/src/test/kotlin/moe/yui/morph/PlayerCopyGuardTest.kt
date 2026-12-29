package moe.yui.morph

import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class PlayerCopyGuardTest {
    private val mini = MiniMessage.builder().strict(true).build()
    private val plain = PlainTextComponentSerializer.plainText()
    // 各消息的占位符契约：与发送端一致，翻译可调整顺序，但不能漏用或串用。
    private val arguments = buildMap {
        fun messages(names: String, keys: String) {
            for (key in keys.split(' ')) put(key, names.split(' '))
        }
        messages("disguise", "morph.success morph.already morph.not-unlocked morph.no-permission morph.banned morph.banned-removed morph.no-space property.none property.header action.none action.header unlock.new gui.unmorph")
        messages("id", "morph.invalid-id gui.entry-id admin.banned admin.unbanned admin.already-banned admin.not-banned")
        messages("name", "morph.fetching-skin morph.skin-failed action.entry")
        messages("key value values", "property.entry")
        messages("key value", "property.set property.invalid-value")
        messages("key", "property.reset property.unknown-key property.no-permission")
        messages("action", "action.hover action.unknown")
        messages("version", "help.header")
        messages("description usage", "help.entry")
        messages("page pages", "gui.prev gui.next")
        messages("player", "request.already-exchanged request.pending request.accepted request.accepted-by request.denied request.denied-by request.not-found request.offline request.revoke-confirm request.revoked request.revoked-by admin.force-unmorphed admin.query-none admin.lookup-empty")
        messages("player seconds", "request.sent request.received")
        messages("disguise player", "admin.granted admin.already-granted admin.revoked admin.not-granted admin.forced")
        messages("banned disguised version", "admin.status")
        messages("disguise id player properties", "admin.query")
        messages("count", "admin.queryall-header")
        messages("disguise id player", "admin.queryall-entry")
        messages("count list player", "admin.lookup")
        messages("list", "admin.bans")
        messages("path", "admin.import.no-source")
        messages("error", "admin.import.failed")
        messages("changed files players props restores skipped unlocks", "admin.import.preview")
        messages("backup changed players props restores unlocks", "admin.import.done")
    }
    private val oldColors = Regex("""</?(?:white|gray|red|green|yellow)>""", RegexOption.IGNORE_CASE)
    private val forbiddenCopy = Regex("您|UUID|数据库|数据存储|首期|回退命令|点击切换", RegexOption.IGNORE_CASE)
    private val halfWidth = Regex("""\p{IsHan}\s*[():]|[():]\s*\p{IsHan}""")

    @Test
    fun `all shipped messages parse strictly and follow player copy rules`() {
        val lang = Path.of("src/main/resources/lang")
        assertTrue(Files.isRegularFile(lang.resolve("zh_cn.yml")))
        Files.walk(lang).use { files ->
            files.filter { Files.isRegularFile(it) && it.toFile().extension in setOf("yml", "yaml") }.forEach { file ->
                val yaml = YamlConfiguration().apply { load(file.toFile()) }
                val keys = yaml.getKeys(true).filterNot(yaml::isConfigurationSection)
                if (file.fileName.toString() == "zh_cn.yml") {
                    assertTrue(keys.containsAll(arguments.keys), "内置中文缺少消息：${arguments.keys - keys.toSet()}")
                }
                for (key in keys) {
                    val location = "$file:$key"
                    assertTrue(yaml.isString(key), "$location 必须是消息文本")
                    val raw = yaml.getString(key)!!
                    assertFalse(oldColors.containsMatchIn(raw), "$location 使用了旧颜色")
                    val placeholders = arguments[key].orEmpty().map { name ->
                        assertTrue("<$name>" in raw, "$location 缺少占位符 <$name>")
                        Placeholder.unparsed(name, name)
                    }.toTypedArray()
                    val component = try {
                        mini.deserialize(raw, *placeholders)
                    } catch (e: RuntimeException) {
                        throw AssertionError("$location 的 MiniMessage 无法解析", e)
                    }
                    val visible = plain.serialize(component)
                    // MiniMessage 即使在严格模式下，也会把不认识或残缺的标签当成普通文本
                    assertTrue('<' !in visible && '>' !in visible, "$location 残留未解析的标签：$visible")
                    assertFalse(forbiddenCopy.containsMatchIn(visible), "$location 用词不合规：$visible")
                    assertFalse(visible.trimEnd().endsWith('。') || visible.trimEnd().endsWith('.'), "$location 句尾有句号")
                    assertFalse(halfWidth.containsMatchIn(visible), "$location 中文旁有半角标点：$visible")
                    if (file.fileName.toString().startsWith("zh_")) {
                        assertTrue('(' !in visible && ')' !in visible, "$location 请用全角括号：$visible")
                    }
                }
            }
        }
    }
}
