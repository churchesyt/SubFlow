package subflow.subtitle

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

internal data class DecodedSubtitle(
    val text: String,
    val encoding: SubtitleEncoding,
    val charset: Charset,
    val utf8Bom: Boolean = false
)

internal fun decodeSubtitle(bytes: ByteArray): DecodedSubtitle {
    fun hasPrefix(vararg values: Int): Boolean =
        bytes.size >= values.size && values.indices.all { bytes[it].toInt() and 0xff == values[it] }

    fun decode(charset: Charset, encoding: SubtitleEncoding, offset: Int = 0): DecodedSubtitle {
        val text = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
        return DecodedSubtitle(text, encoding, charset, offset == 3)
    }

    if (hasPrefix(0xef, 0xbb, 0xbf)) return decode(Charsets.UTF_8, SubtitleEncoding.UTF8, 3)
    if (hasPrefix(0xff, 0xfe)) return decode(Charsets.UTF_16LE, SubtitleEncoding.UTF16_LE, 2)
    if (hasPrefix(0xfe, 0xff)) return decode(Charsets.UTF_16BE, SubtitleEncoding.UTF16_BE, 2)

    val pairs = minOf(bytes.size / 2, 256)
    val evenZeros = (0 until pairs).count { bytes[it * 2] == 0.toByte() }
    val oddZeros = (0 until pairs).count { bytes[it * 2 + 1] == 0.toByte() }
    if (pairs >= 4 && oddZeros * 2 > pairs && evenZeros * 8 < pairs) {
        return decode(Charsets.UTF_16LE, SubtitleEncoding.UTF16_LE)
    }
    if (pairs >= 4 && evenZeros * 2 > pairs && oddZeros * 8 < pairs) {
        return decode(Charsets.UTF_16BE, SubtitleEncoding.UTF16_BE)
    }

    val header = String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1)
    XML_ENCODING.find(header)?.let {
        val charset = Charset.forName(it.groupValues[3])
        val encoding = when (charset) {
            Charsets.UTF_8 -> SubtitleEncoding.UTF8
            Charsets.ISO_8859_1 -> SubtitleEncoding.LATIN1
            Charset.forName("windows-1252") -> SubtitleEncoding.WINDOWS_1252
            else -> SubtitleEncoding.DECLARED
        }
        return decode(charset, encoding)
    }
    try {
        return decode(Charsets.UTF_8, SubtitleEncoding.UTF8)
    } catch (_: CharacterCodingException) {
        if (bytes.any { (it.toInt() and 0xff) in 0x80..0x9f }) {
            try {
                return decode(Charset.forName("windows-1252"), SubtitleEncoding.WINDOWS_1252)
            } catch (_: CharacterCodingException) {
                // Undefined Windows-1252 bytes can still be represented in Latin-1.
            }
        }
    }
    return decode(Charsets.ISO_8859_1, SubtitleEncoding.LATIN1)
}
