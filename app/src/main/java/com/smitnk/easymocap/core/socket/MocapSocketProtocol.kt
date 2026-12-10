package com.smitnk.easymocap.core.socket

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.dataset.PersonKeypoints3D
import com.smitnk.easymocap.core.smpl.SmplParams
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * A single real-time motion capture frame streamed over TCP, carrying 3D skeleton
 * keypoints and/or fitted SMPL body parameters.
 */
data class StreamFramePacket(
    val frameIndex: Int,
    val timestampMs: Long,
    val persons3D: List<PersonKeypoints3D>,
    val smplParams: List<SmplParams> = emptyList()
)

/**
 * Framing and JSON codec for EasyMocap real-time TCP streaming, ported from
 * `easymocap/socket/base.py`, `base_client.py`, and `utils.py`.
 *
 * Wire format:
 * - 4-byte big-endian signed integer payload length `N` (`0 < N <= MAX_PACKET_BYTES`)
 * - `N` bytes of compact UTF-8 JSON matching EasyMocap's `keypoints3d` and SMPL
 *   (`id`, `Rh`, `Th`, `poses`, `shapes`) conventions.
 */
object MocapSocketProtocol {

    private const val HEADER_SIZE_BYTES = 4
    private const val MAX_PACKET_BYTES = 16 * 1024 * 1024 // 16 MiB safety cap

    /**
     * Encodes [packet] into a length-prefixed binary frame:
     * 4-byte big-endian byte length followed by compact UTF-8 JSON bytes.
     */
    fun encodePacket(packet: StreamFramePacket): ByteArray {
        val jsonBytes = toJson(packet).toByteArray(StandardCharsets.UTF_8)
        val buffer = ByteBuffer.allocate(HEADER_SIZE_BYTES + jsonBytes.size)
            .order(ByteOrder.BIG_ENDIAN)
        buffer.putInt(jsonBytes.size)
        buffer.put(jsonBytes)
        return buffer.array()
    }

    /**
     * Reads and decodes a single length-prefixed [StreamFramePacket] from [stream].
     *
     * Returns `null` cleanly on EOF, truncated frames, invalid length headers, or malformed JSON.
     */
    fun decodePacket(stream: InputStream): StreamFramePacket? {
        val header = readExactBytes(stream, HEADER_SIZE_BYTES) ?: return null
        val payloadLength = ByteBuffer.wrap(header)
            .order(ByteOrder.BIG_ENDIAN)
            .int

        if (payloadLength <= 0 || payloadLength > MAX_PACKET_BYTES) {
            return null
        }

        val payloadBytes = readExactBytes(stream, payloadLength) ?: return null
        val json = String(payloadBytes, StandardCharsets.UTF_8)
        return fromJson(json)
    }

    /**
     * Serializes [packet] to compact JSON using EasyMocap's field conventions.
     */
    fun toJson(packet: StreamFramePacket): String {
        val root = JsonObject()
        root.addProperty("frameIndex", packet.frameIndex)
        root.addProperty("timestampMs", packet.timestampMs)

        val personsArray = JsonArray()
        for (person in packet.persons3D) {
            val personObj = JsonObject()
            personObj.addProperty("id", person.personId)
            personObj.addProperty("type", person.bodyType.id)

            val kptsArray = JsonArray()
            for (kp in person.keypoints) {
                val kpArr = JsonArray(4)
                kpArr.add(kp.x)
                kpArr.add(kp.y)
                kpArr.add(kp.z)
                kpArr.add(kp.confidence)
                kptsArray.add(kpArr)
            }
            personObj.add("keypoints3d", kptsArray)
            personsArray.add(personObj)
        }
        root.add("persons3D", personsArray)

        val smplArray = JsonArray()
        for (smpl in packet.smplParams) {
            val smplObj = JsonObject()
            smplObj.addProperty("id", smpl.id)
            smplObj.add("Rh", wrapSingleRow(smpl.rh))
            smplObj.add("Th", wrapSingleRow(smpl.th))
            smplObj.add("poses", wrapSingleRow(smpl.poses))
            smplObj.add("shapes", wrapSingleRow(smpl.shapes))
            smplArray.add(smplObj)
        }
        root.add("smplParams", smplArray)

        return root.toString()
    }

    /**
     * Parses a [StreamFramePacket] from its JSON representation, returning `null` if malformed.
     */
    fun fromJson(json: String): StreamFramePacket? {
        return try {
            val element = JsonParser.parseString(json)
            if (!element.isJsonObject) return null
            val root = element.asJsonObject

            val frameIndex = root.get("frameIndex")?.asInt ?: 0
            val timestampMs = root.get("timestampMs")?.asLong ?: 0L

            val persons3D = mutableListOf<PersonKeypoints3D>()
            val personsElem = root.get("persons3D")
            if (personsElem != null && personsElem.isJsonArray) {
                for (item in personsElem.asJsonArray) {
                    if (!item.isJsonObject) continue
                    val obj = item.asJsonObject
                    val personId = obj.get("id")?.asInt ?: 0
                    val typeId = obj.get("type")?.asString ?: BodyType.BODY25.id
                    val bodyType = BodyType.values().firstOrNull {
                        it.id.equals(typeId, ignoreCase = true) ||
                            it.name.equals(typeId, ignoreCase = true)
                    } ?: BodyType.BODY25

                    val keypoints = mutableListOf<Keypoint3D>()
                    val kptsElem = obj.get("keypoints3d")
                    if (kptsElem != null && kptsElem.isJsonArray) {
                        for (kpElem in kptsElem.asJsonArray) {
                            if (!kpElem.isJsonArray) continue
                            val arr = kpElem.asJsonArray
                            if (arr.size() < 3) continue
                            val x = arr[0].asFloat
                            val y = arr[1].asFloat
                            val z = arr[2].asFloat
                            val conf = if (arr.size() >= 4) arr[3].asFloat else 1f
                            keypoints.add(Keypoint3D(x = x, y = y, z = z, confidence = conf))
                        }
                    }

                    persons3D.add(
                        PersonKeypoints3D(
                            personId = personId,
                            keypoints = keypoints,
                            bodyType = bodyType
                        )
                    )
                }
            }

            val smplParams = mutableListOf<SmplParams>()
            val smplElem = root.get("smplParams")
            if (smplElem != null && smplElem.isJsonArray) {
                for (item in smplElem.asJsonArray) {
                    if (!item.isJsonObject) continue
                    val obj = item.asJsonObject
                    val id = obj.get("id")?.asInt ?: 0
                    val rh = parseFloatRow(obj.get("Rh")) ?: FloatArray(3)
                    val th = parseFloatRow(obj.get("Th")) ?: FloatArray(3)
                    val poses = parseFloatRow(obj.get("poses")) ?: FloatArray(SmplParams.NUM_BODY_POSES)
                    val shapes = parseFloatRow(obj.get("shapes")) ?: FloatArray(SmplParams.NUM_SHAPES)

                    smplParams.add(
                        SmplParams(
                            id = id,
                            rh = rh,
                            th = th,
                            poses = poses,
                            shapes = shapes
                        )
                    )
                }
            }

            StreamFramePacket(
                frameIndex = frameIndex,
                timestampMs = timestampMs,
                persons3D = persons3D,
                smplParams = smplParams
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun wrapSingleRow(values: FloatArray): JsonArray {
        val inner = JsonArray(values.size)
        for (v in values) {
            inner.add(v)
        }
        val outer = JsonArray(1)
        outer.add(inner)
        return outer
    }

    private fun parseFloatRow(element: JsonElement?): FloatArray? {
        if (element == null || !element.isJsonArray) return null
        val outer = element.asJsonArray
        if (outer.size() == 0) return FloatArray(0)
        val target = if (outer[0].isJsonArray) outer[0].asJsonArray else outer
        return FloatArray(target.size()) { i -> target[i].asFloat }
    }

    private fun readExactBytes(stream: InputStream, count: Int): ByteArray? {
        val buffer = ByteArray(count)
        var offset = 0
        try {
            while (offset < count) {
                val read = stream.read(buffer, offset, count - offset)
                if (read == -1) {
                    return null
                }
                offset += read
            }
        } catch (_: IOException) {
            return null
        }
        return buffer
    }
}
