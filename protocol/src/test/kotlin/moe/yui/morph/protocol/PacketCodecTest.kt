package moe.yui.morph.protocol

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.Test

class PacketCodecTest {
    @Test
    fun `C2S 包往返编解码`() {
        listOf(
            C2SHello(Protocol.VERSION, "0.1.0"),
            C2SMorph("minecraft:pig"),
            C2SMorph("minecraft:sheep", mapOf("color" to "pink")),
            C2SPreview(7, "minecraft:cat", null),
            C2SPreview(8, "player:Notch", mapOf("skin" to "jeb_")),
            C2SRequestSkins(listOf("Notch", "jeb_")),
            C2SUnmorph,
            C2SPlayAction("sit"),
        ).forEach { assertEquals(it, PacketCodec.decodeC2S(PacketCodec.encode(it))) }
    }

    @Test
    fun `S2C 包往返编解码`() {
        listOf(
            S2CHello(Protocol.VERSION, true, "0.1.0"),
            S2CUnlockedSync(true, listOf("minecraft:pig", "player:中文名"), emptyList()),
            S2CSelfDisguise("minecraft:sheep", null, mapOf("color" to "pink"), listOf("sit", "stop"), -1001),
            S2CSelfDisguise("player:Notch", "Notch", emptyMap(), listOf("lay"), -1002),
            S2CSelfDisguise.NONE,
            S2CPreview(
                7, "minecraft:sheep", -2, mapOf("color" to "pink"),
                listOf(PropertySpec("color", listOf("white", "pink"), 32), PropertySpec("name", null, 32)),
                listOf("eat"),
            ),
            S2CPreview(9, "player:Notch", -2, emptyMap(), emptyList(), listOf("lay"), SkinTexture("ZXlKMFpYaDA=", "c2ln")),
            S2CSkin("Notch", SkinTexture("ZXlKMFpYaDA=", null)),
            S2CSkin("Nobody", null),
        ).forEach { assertEquals(it, PacketCodec.decodeS2C(PacketCodec.encode(it))) }
    }

    @Test
    fun `完整解锁列表分包后仍可按顺序还原，包括清空旧列表`() {
        for (count in listOf(0, 1, 4096, 4097, 9000)) {
            val ids = List(count) { "player:Name$it" }
            val packets = S2CUnlockedSync.fullSync(ids).map { PacketCodec.decodeS2C(PacketCodec.encode(it)) as S2CUnlockedSync }
            assertEquals(maxOf(1, (count + 4095) / 4096), packets.size)
            packets.forEachIndexed { index, packet ->
                assertEquals(index == 0, packet.full)
                assertEquals(emptyList<String>(), packet.removed)
            }
            assertEquals(ids, packets.flatMap { it.added })
        }
    }

    @Test
    fun `拒绝非法数据`() {
        assertThrows<ProtocolException> { PacketCodec.decodeC2S(byteArrayOf()) }
        assertThrows<ProtocolException> { PacketCodec.decodeC2S(byteArrayOf(99)) }
        // 字符串长度声明远大于实际数据
        assertThrows<ProtocolException> { PacketCodec.decodeC2S(byteArrayOf(1, 0x7F)) }
        // 多余尾部数据
        assertThrows<ProtocolException> { PacketCodec.decodeC2S(byteArrayOf(2, 0)) }
    }

    @Test
    fun `预览属性数量只能在零到上限之间`() {
        val preview = S2CPreview(1, "minecraft:pig", -2, emptyMap(), emptyList(), emptyList())
        fun roundTrip(count: Int): S2CPacket {
            val spec = PropertySpec("x", null, 1)
            val p = preview.copy(specs = List(count) { spec })
            return PacketCodec.decodeS2C(PacketCodec.encode(p))
        }
        assertEquals(64, (roundTrip(64) as S2CPreview).specs.size)
        assertThrows<ProtocolException> { roundTrip(65) }
        val invalidCount = PacketWriter().byte(3).varInt(1).string(preview.disguiseId).varInt(-2)
            .stringMap(emptyMap()).varInt(-1).toByteArray()
        assertThrows<ProtocolException> { PacketCodec.decodeS2C(invalidCount) }
    }

    @Test
    fun `VarInt 拒绝超出 32 位的高位`() {
        val overflow = ByteArray(5) { 0x80.toByte() }.also { it[4] = 0x10 }
        assertThrows<ProtocolException> { PacketReader(overflow).varInt() }
    }

    @Test
    fun `VarInt 边界值`() {
        listOf(0, 1, 127, 128, 255, 25565, Int.MAX_VALUE, -1, Int.MIN_VALUE).forEach {
            assertEquals(it, PacketReader(PacketWriter().varInt(it).toByteArray()).varInt())
        }
    }
}
