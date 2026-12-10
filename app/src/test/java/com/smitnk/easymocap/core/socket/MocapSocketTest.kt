package com.smitnk.easymocap.core.socket

import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.dataset.PersonKeypoints3D
import com.smitnk.easymocap.core.smpl.SmplParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class MocapSocketTest {

    private fun samplePacket(frameIndex: Int = 42): StreamFramePacket {
        val person = PersonKeypoints3D(
            personId = 1,
            keypoints = listOf(
                Keypoint3D(0.1f, 1.65f, 2.3f, 0.98f),
                Keypoint3D(0.0f, 1.45f, 2.25f, 0.95f),
                Keypoint3D(-0.2f, 1.42f, 2.28f, 0.91f)
            ),
            bodyType = BodyType.BODY25
        )
        val smpl = SmplParams(
            id = 1,
            rh = floatArrayOf(0.1f, -0.2f, 0.05f),
            th = floatArrayOf(0.0f, 0.95f, 2.3f),
            poses = FloatArray(SmplParams.NUM_BODY_POSES) { idx -> (idx % 7) * 0.05f },
            shapes = FloatArray(SmplParams.NUM_SHAPES) { idx -> (idx - 5) * 0.1f }
        )
        return StreamFramePacket(
            frameIndex = frameIndex,
            timestampMs = 1_700_000_000_000L + frameIndex * 33L,
            persons3D = listOf(person),
            smplParams = listOf(smpl)
        )
    }

    @Test
    fun encodeDecodeRoundTripPreservesKeypointsAndSmpl() {
        val original = samplePacket(frameIndex = 7)

        val encoded = MocapSocketProtocol.encodePacket(original)
        assertTrue("Encoded frame must exceed 4-byte header", encoded.size > 4)

        val prefixedLength = ByteBuffer.wrap(encoded, 0, 4)
            .order(ByteOrder.BIG_ENDIAN)
            .int
        assertEquals(encoded.size - 4, prefixedLength)

        val decoded = MocapSocketProtocol.decodePacket(ByteArrayInputStream(encoded))
        assertNotNull(decoded)
        assertEquals(original, decoded)
    }

    @Test
    fun decodeMultipleSequentialPacketsFromSingleStream() {
        val p1 = samplePacket(frameIndex = 1)
        val p2 = samplePacket(frameIndex = 2)

        val combined = ByteArrayOutputStream().apply {
            write(MocapSocketProtocol.encodePacket(p1))
            write(MocapSocketProtocol.encodePacket(p2))
        }.toByteArray()

        val stream = ByteArrayInputStream(combined)
        assertEquals(p1, MocapSocketProtocol.decodePacket(stream))
        assertEquals(p2, MocapSocketProtocol.decodePacket(stream))
        assertNull(MocapSocketProtocol.decodePacket(stream))
    }

    @Test
    fun decodeReturnsNullOnEmptyOrTruncatedStream() {
        assertNull(MocapSocketProtocol.decodePacket(ByteArrayInputStream(ByteArray(0))))
        assertNull(MocapSocketProtocol.decodePacket(ByteArrayInputStream(byteArrayOf(0, 0))))

        val valid = MocapSocketProtocol.encodePacket(samplePacket(frameIndex = 3))
        val truncated = valid.copyOf(valid.size - 5)
        assertNull(MocapSocketProtocol.decodePacket(ByteArrayInputStream(truncated)))
    }

    @Test
    fun loopbackServerAndClientStreamFrameWithinTwoSeconds() {
        val server = MocapSocketServer(0)
        val received = AtomicReference<StreamFramePacket?>(null)
        val latch = CountDownLatch(1)
        val expected = samplePacket(frameIndex = 99)

        server.start { packet ->
            received.set(packet)
            latch.countDown()
        }

        val client = MocapSocketClient("127.0.0.1", server.boundPort)
        try {
            assertTrue("Server should bind to an ephemeral port > 0", server.boundPort > 0)
            assertTrue("Client should connect to loopback server", client.connect(timeoutMs = 2000))
            assertTrue(client.isConnected)
            assertTrue("Client should send frame successfully", client.sendFrame(expected))

            assertTrue(
                "Server did not receive streamed packet within 2 seconds",
                latch.await(2, TimeUnit.SECONDS)
            )
            assertEquals(expected, received.get())
        } finally {
            client.disconnect()
            assertFalse(client.isConnected)
            server.stop()
        }
    }
}
