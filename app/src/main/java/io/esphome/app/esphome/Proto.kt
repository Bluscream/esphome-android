package io.esphome.app.esphome

import java.io.ByteArrayOutputStream

/** Minimal protobuf (proto3) encoder for the few ESPHome messages the app sends. Default values are omitted, as proto3 does. */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun uint(field: Int, value: Long): ProtoWriter = apply {
        if (value != 0L) {
            tag(field, WIRE_VARINT)
            rawVarint(value)
        }
    }

    fun bool(field: Int, value: Boolean): ProtoWriter = uint(field, if (value) 1L else 0L)

    /** Entity keys are always written, even when 0, so a command is never silently addressed to "nothing". */
    fun fixed32(field: Int, value: Int): ProtoWriter = apply {
        tag(field, WIRE_FIXED32)
        rawFixed32(value)
    }

    fun float(field: Int, value: Float): ProtoWriter = apply {
        if (value != 0f) {
            tag(field, WIRE_FIXED32)
            rawFixed32(value.toRawBits())
        }
    }

    fun string(field: Int, value: String): ProtoWriter = apply {
        if (value.isNotEmpty()) {
            val bytes = value.encodeToByteArray()
            tag(field, WIRE_LEN)
            rawVarint(bytes.size.toLong())
            out.write(bytes)
        }
    }

    /** An embedded message; always written, even when empty (an empty string argument is still an argument). */
    fun message(field: Int, inner: ProtoWriter): ProtoWriter = apply {
        val bytes = inner.toByteArray()
        tag(field, WIRE_LEN)
        rawVarint(bytes.size.toLong())
        out.write(bytes)
    }

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun tag(field: Int, wire: Int) = rawVarint(((field shl 3) or wire).toLong())

    private fun rawVarint(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun rawFixed32(value: Int) {
        for (shift in 0 until 32 step 8) out.write((value ushr shift) and 0xFF)
    }
}

/** Parsed protobuf message: the last value wins for scalars, every value is kept for repeated fields. */
class ProtoFields(bytes: ByteArray) {
    private val varints = HashMap<Int, MutableList<Long>>()
    private val fixed32s = HashMap<Int, Int>()
    private val lengths = HashMap<Int, MutableList<ByteArray>>()

    init {
        var pos = 0
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                if (pos >= bytes.size) throw ProtocolException("truncated varint")
                val b = bytes[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
                if (shift > 63) throw ProtocolException("varint too long")
            }
        }
        while (pos < bytes.size) {
            val key = varint()
            val field = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                WIRE_VARINT -> varints.getOrPut(field) { mutableListOf() }.add(varint())
                WIRE_FIXED64 -> pos = skip(pos, 8, bytes.size)
                WIRE_LEN -> {
                    val len = varint().toInt()
                    val end = skip(pos, len, bytes.size)
                    lengths.getOrPut(field) { mutableListOf() }.add(bytes.copyOfRange(pos, end))
                    pos = end
                }
                WIRE_FIXED32 -> {
                    val end = skip(pos, 4, bytes.size)
                    var v = 0
                    for (i in 3 downTo 0) v = (v shl 8) or (bytes[pos + i].toInt() and 0xFF)
                    fixed32s[field] = v
                    pos = end
                }
                else -> throw ProtocolException("unsupported wire type in field $field")
            }
        }
    }

    /** Whether the message carried [field] at all (proto3 omits zero values, so absence can also mean 0). */
    fun has(field: Int): Boolean = field in varints || field in lengths || field in fixed32s
    fun uint(field: Int): Long = varints[field]?.last() ?: 0L
    fun bool(field: Int): Boolean = uint(field) != 0L
    fun fixed32(field: Int): Int = fixed32s[field] ?: 0
    fun float(field: Int): Float = Float.fromBits(fixed32(field))
    fun string(field: Int): String = lengths[field]?.lastOrNull()?.decodeToString() ?: ""
    fun bytesList(field: Int): List<ByteArray> = lengths[field].orEmpty()
    fun strings(field: Int): List<String> = lengths[field]?.map { it.decodeToString() } ?: emptyList()

    /**
     * A repeated enum/varint field. ESPHome firmware writes one tag per element (unpacked); the packed form, which
     * standard proto3 encoders produce, is accepted as well.
     */
    fun varintList(field: Int): List<Long> =
        lengths[field].orEmpty().flatMap { decodePacked(it) } + varints[field].orEmpty()

    private fun decodePacked(bytes: ByteArray): List<Long> {
        val out = mutableListOf<Long>()
        var pos = 0
        while (pos < bytes.size) {
            var result = 0L
            var shift = 0
            while (true) {
                if (pos >= bytes.size) throw ProtocolException("truncated packed varint")
                val b = bytes[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) break
                shift += 7
                if (shift > 63) throw ProtocolException("packed varint too long")
            }
            out += result
        }
        return out
    }

    private fun skip(pos: Int, count: Int, size: Int): Int {
        // `pos + count` would overflow for a huge declared length and slip past the check.
        if (count < 0 || count > size - pos) throw ProtocolException("truncated field")
        return pos + count
    }
}

class ProtocolException(message: String) : java.io.IOException(message)

private const val WIRE_VARINT = 0
private const val WIRE_FIXED64 = 1
private const val WIRE_LEN = 2
private const val WIRE_FIXED32 = 5
