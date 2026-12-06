package moe.yui.morph.gui

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TranslatableComponent
import net.kyori.adventure.text.TranslationArgument
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DisguiseMenuTextTest {
    @Test
    fun `translation text arguments lose italics without changing numeric arguments`() {
        val name = Component.text("玩家").decorate(TextDecoration.ITALIC)
        val count = TranslationArgument.numeric(3)
        val input = Component.translatable("example.count", name, count)
        val result = input.menuText() as TranslatableComponent
        assertEquals(name.decoration(TextDecoration.ITALIC, false), result.arguments()[0].value())
        assertEquals(count, result.arguments()[1])
    }

    @Test
    fun `nested message styles and placeholders keep everything except italics`() {
        val input = MiniMessage.miniMessage().deserialize(
            "标题 <#ff9ecf><italic>当前：<bold><disguise></bold></italic></#ff9ecf>",
            Placeholder.component("disguise", Component.translatable("entity.minecraft.pig")),
        )

        fun check(original: Component, actual: Component) {
            assertEquals(TextDecoration.State.FALSE, actual.decoration(TextDecoration.ITALIC))
            assertEquals(original.decoration(TextDecoration.ITALIC, false).children(emptyList()), actual.children(emptyList()))
            assertEquals(original.children().size, actual.children().size)
            original.children().zip(actual.children()).forEach { (before, after) -> check(before, after) }
        }
        check(input, input.menuText())
    }
}
