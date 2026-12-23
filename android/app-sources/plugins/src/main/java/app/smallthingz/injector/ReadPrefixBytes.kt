package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Reads up to [limit] bytes, leaving any remaining bytes in the stream. */
internal fun InputStream.readPrefixBytes(limit: Int): ByteArray {
    require(limit >= 0)
    val buffer = ByteArray(minOf(8192, limit))
    val output = ByteArrayOutputStream(buffer.size)
    while (output.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - output.size()))
        if (count < 0) break
        if (count == 0) {
            val byte = read()
            if (byte < 0) break
            output.write(byte)
        } else {
            output.write(buffer, 0, count)
        }
    }
    return output.toByteArray()
}
