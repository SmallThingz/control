package app.smallthingz.injector

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ReadPrefixBytesTest {
    @Test fun shortReadsAccumulateUntilEof() {
        val bytes = byteArrayOf(1, 2, 3)
        val stream = object : ByteArrayInputStream(bytes) {
            override fun read(target: ByteArray, offset: Int, length: Int): Int =
                super.read(target, offset, minOf(1, length))
        }
        assertArrayEquals(bytes, stream.readPrefixBytes(10))
        assertArrayEquals(byteArrayOf(), stream.readPrefixBytes(10))
    }

    @Test fun stopsAtOneMiBWithoutConsumingTheFollowingByte() {
        val limit = 1024 * 1024
        val bytes = ByteArray(limit + 1) { it.toByte() }
        val stream = ByteArrayInputStream(bytes)
        assertArrayEquals(byteArrayOf(), stream.readPrefixBytes(0))
        assertArrayEquals(bytes.copyOf(limit), stream.readPrefixBytes(limit))
        assertEquals(bytes.last().toInt() and 255, stream.read())
    }

    @Test fun zeroLengthBulkReadFallsBackToSingleByteIncludingEof() {
        val bytes = byteArrayOf(0, 1)
        val source = ByteArrayInputStream(bytes)
        val stream = object : InputStream() {
            var bulkReads = 0
            override fun read(): Int = source.read()
            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                check(++bulkReads <= bytes.size + 1)
                return 0
            }
        }
        assertArrayEquals(bytes, stream.readPrefixBytes(10))
    }
}
