package com.foldslice.bambulan.mqtt

import com.foldslice.bambulan.model.BambuLanException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Strongly-typed MQTT 3.1.1 control packets supported by FoldSlice's pure-Kotlin MQTTS transport.
 */
sealed class MqttPacket {
    data class Connect(
        val clientId: String,
        val username: String,
        val password: String,
        val keepAliveSeconds: Int = DEFAULT_KEEP_ALIVE_SECONDS,
        val cleanSession: Boolean = true,
    ) : MqttPacket()

    data class ConnAck(
        val sessionPresent: Boolean,
        val returnCode: Int,
    ) : MqttPacket()

    data class Publish(
        val topic: String,
        val payload: ByteArray,
        val qos: Int = 0,
        val packetId: Int? = null,
        val retain: Boolean = false,
        val dup: Boolean = false,
    ) : MqttPacket() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Publish) return false
            return topic == other.topic &&
                payload.contentEquals(other.payload) &&
                qos == other.qos &&
                packetId == other.packetId &&
                retain == other.retain &&
                dup == other.dup
        }

        override fun hashCode(): Int {
            var result = topic.hashCode()
            result = HASH_MULTIPLIER * result + payload.contentHashCode()
            result = HASH_MULTIPLIER * result + qos
            result = HASH_MULTIPLIER * result + (packetId ?: 0)
            result = HASH_MULTIPLIER * result + retain.hashCode()
            result = HASH_MULTIPLIER * result + dup.hashCode()
            return result
        }
    }

    data class PubAck(
        val packetId: Int,
    ) : MqttPacket()

    data class Subscribe(
        val packetId: Int,
        val topicFilter: String,
        val qos: Int = 0,
    ) : MqttPacket()

    data class SubAck(
        val packetId: Int,
        val returnCodes: List<Int>,
    ) : MqttPacket()

    data object PingReq : MqttPacket()

    data object PingResp : MqttPacket()

    data object Disconnect : MqttPacket()

    companion object {
        const val DEFAULT_KEEP_ALIVE_SECONDS: Int = 30
        private const val HASH_MULTIPLIER = 31
    }
}

/**
 * Pure-Kotlin MQTT 3.1.1 binary packet encoder and decoder with strict varint and 2 MB size guards.
 */
object MqttCodec {
    const val PROTOCOL_NAME: String = "MQTT"
    const val PROTOCOL_LEVEL_3_1_1: Int = 4
    const val MAX_REMAINING_LENGTH: Int = 2 * 1024 * 1024
    const val MAX_VARINT_BYTES: Int = 4

    const val CONNACK_ACCEPTED: Int = 0x00
    const val CONNACK_BAD_USERNAME_OR_PASSWORD: Int = 0x04
    const val CONNACK_NOT_AUTHORIZED: Int = 0x05
    const val SUBACK_FAILURE: Int = 0x80

    private const val PACKET_TYPE_CONNECT = 1
    private const val PACKET_TYPE_CONNACK = 2
    private const val PACKET_TYPE_PUBLISH = 3
    private const val PACKET_TYPE_PUBACK = 4
    private const val PACKET_TYPE_SUBSCRIBE = 8
    private const val PACKET_TYPE_SUBACK = 9
    private const val PACKET_TYPE_PINGREQ = 12
    private const val PACKET_TYPE_PINGRESP = 13
    private const val PACKET_TYPE_DISCONNECT = 14

    private const val TYPE_SHIFT = 4
    private const val FLAGS_MASK = 0x0F
    private const val BYTE_MASK = 0xFF
    private const val VARINT_VALUE_MASK = 0x7F
    private const val VARINT_CONTINUATION_BIT = 0x80
    private const val VARINT_BASE = 128

    private const val CONNECT_FLAG_CLEAN_SESSION = 0x02
    private const val CONNECT_FLAG_PASSWORD = 0x40
    private const val CONNECT_FLAG_USERNAME = 0x80
    private const val CONNACK_SESSION_PRESENT_MASK = 0x01
    private const val PUBLISH_DUP_FLAG = 0x08
    private const val PUBLISH_RETAIN_FLAG = 0x01
    private const val PUBLISH_QOS_SHIFT = 1
    private const val PUBLISH_QOS_MASK = 0x03
    private const val SUBSCRIBE_FIXED_FLAGS = 0x02
    private const val MAX_QOS = 2
    private const val INVALID_QOS = 3
    private const val MAX_UINT16 = 65_535
    private const val HIGH_BYTE_SHIFT = 8

    fun encodeRemainingLength(length: Int): ByteArray {
        if (length !in 0..MAX_REMAINING_LENGTH) {
            throw BambuLanException.ProtocolError(
                "MQTT remaining length $length is outside allowed bounds 0..$MAX_REMAINING_LENGTH.",
            )
        }
        val output = ByteArrayOutputStream(MAX_VARINT_BYTES)
        var remaining = length
        do {
            var encodedByte = remaining % VARINT_BASE
            remaining /= VARINT_BASE
            if (remaining > 0) {
                encodedByte = encodedByte or VARINT_CONTINUATION_BIT
            }
            output.write(encodedByte)
        } while (remaining > 0)
        return output.toByteArray()
    }

    fun readRemainingLength(input: InputStream): Int {
        var multiplier = 1
        var value = 0
        var bytesRead = 0
        while (true) {
            val encoded = input.read()
            if (encoded < 0) {
                throw EOFException("Unexpected EOF while reading MQTT remaining length.")
            }
            bytesRead++
            val chunk = encoded and VARINT_VALUE_MASK
            if (chunk > (MAX_REMAINING_LENGTH - value) / multiplier) {
                throw BambuLanException.ProtocolError(
                    "MQTT packet remaining length exceeds $MAX_REMAINING_LENGTH-byte limit.",
                )
            }
            value += chunk * multiplier
            if ((encoded and VARINT_CONTINUATION_BIT) == 0) {
                return value
            }
            if (bytesRead >= MAX_VARINT_BYTES) {
                throw BambuLanException.ProtocolError(
                    "Malformed MQTT remaining length: exceeded $MAX_VARINT_BYTES varint bytes.",
                )
            }
            multiplier *= VARINT_BASE
        }
    }

    fun writePacket(
        output: OutputStream,
        packet: MqttPacket,
    ) {
        output.write(encodePacket(packet))
        output.flush()
    }

    fun encodePacket(packet: MqttPacket): ByteArray {
        val body = ByteArrayOutputStream()
        val fixedHeaderByte =
            when (packet) {
                is MqttPacket.Connect -> encodeConnectBody(packet, body)
                is MqttPacket.ConnAck -> {
                    val flags = if (packet.sessionPresent) CONNACK_SESSION_PRESENT_MASK else 0
                    body.write(flags)
                    body.write(packet.returnCode and BYTE_MASK)
                    PACKET_TYPE_CONNACK shl TYPE_SHIFT
                }
                is MqttPacket.Publish -> encodePublishBody(packet, body)
                is MqttPacket.PubAck -> {
                    writeUInt16(body, packet.packetId, validatePacketId = true)
                    PACKET_TYPE_PUBACK shl TYPE_SHIFT
                }
                is MqttPacket.Subscribe -> {
                    require(packet.qos in 0..MAX_QOS) { "MQTT SUBSCRIBE QoS must be 0..2, got ${packet.qos}." }
                    writeUInt16(body, packet.packetId, validatePacketId = true)
                    writeUtf8String(body, packet.topicFilter)
                    body.write(packet.qos)
                    (PACKET_TYPE_SUBSCRIBE shl TYPE_SHIFT) or SUBSCRIBE_FIXED_FLAGS
                }
                is MqttPacket.SubAck -> {
                    writeUInt16(body, packet.packetId, validatePacketId = true)
                    for (code in packet.returnCodes) {
                        body.write(code and BYTE_MASK)
                    }
                    PACKET_TYPE_SUBACK shl TYPE_SHIFT
                }
                MqttPacket.PingReq -> PACKET_TYPE_PINGREQ shl TYPE_SHIFT
                MqttPacket.PingResp -> PACKET_TYPE_PINGRESP shl TYPE_SHIFT
                MqttPacket.Disconnect -> PACKET_TYPE_DISCONNECT shl TYPE_SHIFT
            }
        val bodyBytes = body.toByteArray()
        val remainingLengthBytes = encodeRemainingLength(bodyBytes.size)
        val packetBytes = ByteArrayOutputStream(1 + remainingLengthBytes.size + bodyBytes.size)
        packetBytes.write(fixedHeaderByte)
        packetBytes.write(remainingLengthBytes)
        packetBytes.write(bodyBytes)
        return packetBytes.toByteArray()
    }

    /**
     * Reads one MQTT 3.1.1 packet from [input]. Returns `null` only on clean EOF before the first byte.
     */
    fun readPacket(input: InputStream): MqttPacket? {
        val header = input.read()
        if (header < 0) {
            return null
        }
        val packetType = header ushr TYPE_SHIFT
        val flags = header and FLAGS_MASK
        val remainingLength = readRemainingLength(input)
        val body = readExactBytes(input, remainingLength)
        val bodyInput = ByteArrayInputStream(body)

        return when (packetType) {
            PACKET_TYPE_CONNECT -> decodeConnect(flags, bodyInput)
            PACKET_TYPE_CONNACK -> decodeConnAck(flags, bodyInput, remainingLength)
            PACKET_TYPE_PUBLISH -> decodePublish(flags, bodyInput)
            PACKET_TYPE_PUBACK -> decodePubAck(flags, bodyInput, remainingLength)
            PACKET_TYPE_SUBSCRIBE -> decodeSubscribe(flags, bodyInput)
            PACKET_TYPE_SUBACK -> decodeSubAck(flags, bodyInput, remainingLength)
            PACKET_TYPE_PINGREQ -> decodeEmptyPacket(flags, remainingLength, "PINGREQ", MqttPacket.PingReq)
            PACKET_TYPE_PINGRESP -> decodeEmptyPacket(flags, remainingLength, "PINGRESP", MqttPacket.PingResp)
            PACKET_TYPE_DISCONNECT -> decodeEmptyPacket(flags, remainingLength, "DISCONNECT", MqttPacket.Disconnect)
            else -> throw BambuLanException.ProtocolError("Unsupported MQTT packet type: $packetType.")
        }
    }

    private fun encodeConnectBody(
        packet: MqttPacket.Connect,
        body: ByteArrayOutputStream,
    ): Int {
        require(packet.keepAliveSeconds in 0..MAX_UINT16) {
            "MQTT keepAliveSeconds must be in 0..$MAX_UINT16, got ${packet.keepAliveSeconds}."
        }
        writeUtf8String(body, PROTOCOL_NAME)
        body.write(PROTOCOL_LEVEL_3_1_1)
        var connectFlags = CONNECT_FLAG_USERNAME or CONNECT_FLAG_PASSWORD
        if (packet.cleanSession) {
            connectFlags = connectFlags or CONNECT_FLAG_CLEAN_SESSION
        }
        body.write(connectFlags)
        writeUInt16(body, packet.keepAliveSeconds, validatePacketId = false)
        writeUtf8String(body, packet.clientId)
        writeUtf8String(body, packet.username)
        writeUtf8String(body, packet.password)
        return PACKET_TYPE_CONNECT shl TYPE_SHIFT
    }

    private fun encodePublishBody(
        packet: MqttPacket.Publish,
        body: ByteArrayOutputStream,
    ): Int {
        if (packet.qos !in 0..1) {
            throw BambuLanException.ProtocolError("Unsupported outbound MQTT PUBLISH QoS: ${packet.qos}.")
        }
        writeUtf8String(body, packet.topic)
        if (packet.qos > 0) {
            val id =
                packet.packetId
                    ?: throw IllegalArgumentException("MQTT PUBLISH with QoS ${packet.qos} requires a packetId.")
            writeUInt16(body, id, validatePacketId = true)
        }
        body.write(packet.payload)
        var flags = packet.qos shl PUBLISH_QOS_SHIFT
        if (packet.dup) {
            flags = flags or PUBLISH_DUP_FLAG
        }
        if (packet.retain) {
            flags = flags or PUBLISH_RETAIN_FLAG
        }
        return (PACKET_TYPE_PUBLISH shl TYPE_SHIFT) or flags
    }

    private fun decodeConnect(
        flags: Int,
        body: ByteArrayInputStream,
    ): MqttPacket.Connect {
        requireZeroFlags(flags, "CONNECT")
        val protocolName = readUtf8String(body)
        if (protocolName != PROTOCOL_NAME) {
            throw BambuLanException.ProtocolError("Unexpected MQTT protocol name: '$protocolName'.")
        }
        val level = readUnsignedByte(body)
        if (level != PROTOCOL_LEVEL_3_1_1) {
            throw BambuLanException.ProtocolError("Unsupported MQTT protocol level: $level.")
        }
        val connectFlags = readUnsignedByte(body)
        val keepAlive = readUInt16(body)
        val clientId = readUtf8String(body)
        val cleanSession = (connectFlags and CONNECT_FLAG_CLEAN_SESSION) != 0
        val username = if ((connectFlags and CONNECT_FLAG_USERNAME) != 0) readUtf8String(body) else ""
        val password = if ((connectFlags and CONNECT_FLAG_PASSWORD) != 0) readUtf8String(body) else ""
        ensureConsumed(body, "CONNECT")
        return MqttPacket.Connect(
            clientId = clientId,
            username = username,
            password = password,
            keepAliveSeconds = keepAlive,
            cleanSession = cleanSession,
        )
    }

    private fun decodeConnAck(
        flags: Int,
        body: ByteArrayInputStream,
        remainingLength: Int,
    ): MqttPacket.ConnAck {
        requireZeroFlags(flags, "CONNACK")
        if (remainingLength != 2) {
            throw BambuLanException.ProtocolError("Invalid MQTT CONNACK remaining length: $remainingLength.")
        }
        val ackFlags = readUnsignedByte(body)
        val returnCode = readUnsignedByte(body)
        return MqttPacket.ConnAck(
            sessionPresent = (ackFlags and CONNACK_SESSION_PRESENT_MASK) != 0,
            returnCode = returnCode,
        )
    }

    private fun decodePublish(
        flags: Int,
        body: ByteArrayInputStream,
    ): MqttPacket.Publish {
        val dup = (flags and PUBLISH_DUP_FLAG) != 0
        val qos = (flags ushr PUBLISH_QOS_SHIFT) and PUBLISH_QOS_MASK
        val retain = (flags and PUBLISH_RETAIN_FLAG) != 0
        if (qos == INVALID_QOS) {
            throw BambuLanException.ProtocolError("Invalid MQTT PUBLISH QoS value 3.")
        }
        val topic = readUtf8String(body)
        val packetId = if (qos > 0) readUInt16(body) else null
        val payload = body.readBytes()
        return MqttPacket.Publish(
            topic = topic,
            payload = payload,
            qos = qos,
            packetId = packetId,
            retain = retain,
            dup = dup,
        )
    }

    private fun decodePubAck(
        flags: Int,
        body: ByteArrayInputStream,
        remainingLength: Int,
    ): MqttPacket.PubAck {
        requireZeroFlags(flags, "PUBACK")
        if (remainingLength != 2) {
            throw BambuLanException.ProtocolError("Invalid MQTT PUBACK remaining length: $remainingLength.")
        }
        return MqttPacket.PubAck(packetId = readUInt16(body))
    }

    private fun decodeSubscribe(
        flags: Int,
        body: ByteArrayInputStream,
    ): MqttPacket.Subscribe {
        if (flags != SUBSCRIBE_FIXED_FLAGS) {
            throw BambuLanException.ProtocolError("Invalid MQTT SUBSCRIBE fixed header flags: $flags.")
        }
        val packetId = readUInt16(body)
        val topicFilter = readUtf8String(body)
        val qos = readUnsignedByte(body)
        if (qos !in 0..MAX_QOS) {
            throw BambuLanException.ProtocolError("Invalid MQTT SUBSCRIBE QoS: $qos.")
        }
        ensureConsumed(body, "SUBSCRIBE")
        return MqttPacket.Subscribe(packetId = packetId, topicFilter = topicFilter, qos = qos)
    }

    private fun decodeSubAck(
        flags: Int,
        body: ByteArrayInputStream,
        remainingLength: Int,
    ): MqttPacket.SubAck {
        requireZeroFlags(flags, "SUBACK")
        if (remainingLength < 3) {
            throw BambuLanException.ProtocolError("Invalid MQTT SUBACK remaining length: $remainingLength.")
        }
        val packetId = readUInt16(body)
        val returnCodes = ArrayList<Int>(remainingLength - 2)
        while (body.available() > 0) {
            returnCodes.add(readUnsignedByte(body))
        }
        return MqttPacket.SubAck(packetId = packetId, returnCodes = returnCodes)
    }

    private fun <T : MqttPacket> decodeEmptyPacket(
        flags: Int,
        remainingLength: Int,
        name: String,
        packet: T,
    ): T {
        requireZeroFlags(flags, name)
        if (remainingLength != 0) {
            throw BambuLanException.ProtocolError("Invalid MQTT $name remaining length: $remainingLength.")
        }
        return packet
    }

    private fun requireZeroFlags(
        flags: Int,
        name: String,
    ) {
        if (flags != 0) {
            throw BambuLanException.ProtocolError("Invalid MQTT $name fixed header flags: $flags.")
        }
    }

    private fun ensureConsumed(
        body: ByteArrayInputStream,
        name: String,
    ) {
        if (body.available() != 0) {
            throw BambuLanException.ProtocolError("Unexpected trailing bytes in MQTT $name packet.")
        }
    }

    private fun writeUtf8String(
        output: ByteArrayOutputStream,
        value: String,
    ) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > MAX_UINT16) {
            throw BambuLanException.ProtocolError("MQTT UTF-8 string exceeds $MAX_UINT16 bytes.")
        }
        writeUInt16(output, bytes.size, validatePacketId = false)
        output.write(bytes)
    }

    private fun readUtf8String(input: ByteArrayInputStream): String {
        val length = readUInt16(input)
        val bytes = readExactBytes(input, length)
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun writeUInt16(
        output: ByteArrayOutputStream,
        value: Int,
        validatePacketId: Boolean,
    ) {
        val minValue = if (validatePacketId) 1 else 0
        require(value in minValue..MAX_UINT16) {
            "MQTT uint16 value must be in $minValue..$MAX_UINT16, got $value."
        }
        output.write((value ushr HIGH_BYTE_SHIFT) and BYTE_MASK)
        output.write(value and BYTE_MASK)
    }

    private fun readUInt16(input: ByteArrayInputStream): Int {
        val high = readUnsignedByte(input)
        val low = readUnsignedByte(input)
        return (high shl HIGH_BYTE_SHIFT) or low
    }

    private fun readUnsignedByte(input: ByteArrayInputStream): Int {
        val value = input.read()
        if (value < 0) {
            throw EOFException("Unexpected EOF inside MQTT packet body.")
        }
        return value and BYTE_MASK
    }

    private fun readExactBytes(
        input: InputStream,
        length: Int,
    ): ByteArray {
        if (length == 0) {
            return ByteArray(0)
        }
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buffer, offset, length - offset)
            if (read < 0) {
                throw EOFException("Unexpected EOF reading MQTT payload ($offset/$length bytes read).")
            }
            offset += read
        }
        return buffer
    }
}
