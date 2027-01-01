package moe.yui.morph.config

import moe.yui.morph.disguise.DisguiseId
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.EntityType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MorphConfigTest {
    private fun config(vararg banned: String) = MorphConfig("zh_cn", true, banned.toSet(), emptySet())

    @Test
    fun `按完整 ID 封禁`() {
        val c = config("player:Notch")
        assertTrue(c.isBanned(DisguiseId.Player("Notch")))
        assertFalse(c.isBanned(DisguiseId.Player("jeb_")))
    }

    @Test
    fun `血量模式解析`() {
        assertEquals(HealthMode.NONE, HealthMode.parse(null))
        assertEquals(HealthMode.NONE, HealthMode.parse("bogus"))
        assertEquals(HealthMode.CAPPED, HealthMode.parse("capped"))
        assertEquals(HealthMode.UNLIMITED, HealthMode.parse(" Unlimited "))
        assertEquals(HealthMode.NONE, config().healthMode)
    }

    @Test
    fun `击杀解锁可以只对生物生效`() {
        val c = config()
        assertTrue(c.grantsOnKill(victimIsPlayer = false))
        assertTrue(c.grantsOnKill(victimIsPlayer = true))

        val mobsOnly = c.copy(unlockOnPlayerKill = false)
        assertTrue(mobsOnly.grantsOnKill(victimIsPlayer = false))
        assertFalse(mobsOnly.grantsOnKill(victimIsPlayer = true))

        val off = c.copy(unlockOnKill = false)
        assertFalse(off.grantsOnKill(victimIsPlayer = false))
        assertFalse(off.grantsOnKill(victimIsPlayer = true))
    }

    @Test
    fun `反写的缩放范围不超过配置上限`() {
        val yaml = YamlConfiguration()
        yaml.set("bounding-box.min-scale", 4.0)
        yaml.set("bounding-box.max-scale", 0.5)
        val box = MorphConfig.load(yaml).boundingBox
        assertEquals(0.5, box.minScale)
        assertEquals(0.5, box.maxScale)
    }

    @Test
    fun `非数字的缩放与音效频率回落到默认值`() {
        val yaml = YamlConfiguration()
        for (key in listOf("bounding-box.min-scale", "bounding-box.max-scale", "ambient-sound-frequency")) {
            yaml.set(key, Double.NaN)
        }
        val c = MorphConfig.load(yaml)
        assertEquals(BoundingBoxConfig(), c.boundingBox)
        assertEquals(1.0, c.ambientSoundFrequency)
    }

    @Test
    fun `击杀封禁伪装不会触发解锁`() {
        val wither = DisguiseId.Mob(EntityType.WITHER)
        val dragon = DisguiseId.Mob(EntityType.ENDER_DRAGON)
        val zombie = DisguiseId.Mob(EntityType.ZOMBIE)
        val c = config("minecraft:wither", "minecraft:ender_dragon", "player:@all")
        assertFalse(c.grantsOnKill(wither))
        assertFalse(c.grantsOnKill(dragon))
        assertFalse(c.grantsOnKill(DisguiseId.Player("Notch")))
        assertTrue(c.grantsOnKill(zombie))
        assertFalse(c.copy(unlockOnKill = false).grantsOnKill(zombie))
    }

    @Test
    fun `按分类封禁`() {
        val c = config("player:@all")
        assertTrue(c.isBanned(DisguiseId.Player("anyone")))
    }
}
