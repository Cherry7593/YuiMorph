package moe.yui.morph.client

import moe.yui.morph.protocol.C2SHello
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.UUID

class HandshakeGateTest {

    @Test
    fun `completes immediately when channel is already registered`() {
        val gate = HandshakeGate()
        val uuid = UUID.randomUUID()
        val hello = C2SHello(3, "0.5.0")

        assertEquals(hello, gate.onHello(uuid, hello, channelRegistered = true))
        assertNull(gate.onChannelRegistered(uuid))
    }

    @Test
    fun `defers handshake until channel registration completes`() {
        val gate = HandshakeGate()
        val uuid = UUID.randomUUID()
        val hello = C2SHello(3, "0.5.0")

        assertNull(gate.onHello(uuid, hello, channelRegistered = false))
        assertEquals(hello, gate.onChannelRegistered(uuid))
        assertNull(gate.onChannelRegistered(uuid))
    }

    @Test
    fun `keeps latest hello while waiting for registration`() {
        val gate = HandshakeGate()
        val uuid = UUID.randomUUID()
        val first = C2SHello(2, "0.4.0")
        val second = C2SHello(3, "0.5.0")

        assertNull(gate.onHello(uuid, first, channelRegistered = false))
        assertNull(gate.onHello(uuid, second, channelRegistered = false))
        assertEquals(second, gate.onChannelRegistered(uuid))
    }

    @Test
    fun `clears pending handshake on quit`() {
        val gate = HandshakeGate()
        val uuid = UUID.randomUUID()

        assertNull(gate.onHello(uuid, C2SHello(3, "0.5.0"), channelRegistered = false))
        gate.onQuit(uuid)
        assertNull(gate.onChannelRegistered(uuid))
    }
}
