package com.alforjadigital.ultimatemaps.core.shops

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.util.zip.CRC32

class ShopFileException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The shops of the file as parallel arrays: thousands of rows, read on every search. */
class ShopDataset(
    val generatedAtEpochSeconds: Long,
    val brands: List<String>,
    internal val hours: List<String>,
    internal val latE6: IntArray,
    internal val lonE6: IntArray,
    internal val brandOf: ByteArray,
    internal val hoursOf: ShortArray,
    internal val dayOf: ShortArray,
) {
    val size: Int get() = latE6.size

    companion object {
        val EMPTY = ShopDataset(0, emptyList(), emptyList(), IntArray(0), IntArray(0), ByteArray(0), ShortArray(0), ShortArray(0))
    }
}

/**
 * Reader of `shops-es.bin`, written by `scripts/build-shops.py` (layout in docs/phase2/shop-hours.md). Anything damaged,
 * truncated or from a newer version is rejected as a whole; the caller keeps what it had.
 */
object ShopFile {
    const val MAGIC = 0x554D5348 // "UMSH"
    const val VERSION = 1
    const val MAX_BYTES = 4 shl 20
    private const val MAX_SHOPS = 100_000
    private const val MIN_BYTES = 4 + 2 + 8 + 1 + 2 + 4 + 4

    fun parse(bytes: ByteArray): ShopDataset {
        if (bytes.size < MIN_BYTES || bytes.size > MAX_BYTES) throw ShopFileException("bad size ${bytes.size}")
        val crc = CRC32().apply { update(bytes, 0, bytes.size - 4) }.value
        val stored = DataInputStream(ByteArrayInputStream(bytes, bytes.size - 4, 4)).readInt().toLong() and 0xFFFFFFFFL
        if (crc != stored) throw ShopFileException("checksum mismatch")
        try {
            val inp = DataInputStream(ByteArrayInputStream(bytes, 0, bytes.size - 4))
            if (inp.readInt() != MAGIC) throw ShopFileException("not a shop file")
            val version = inp.readUnsignedShort()
            if (version != VERSION) throw ShopFileException("unsupported version $version")
            val generated = inp.readLong()
            val brands = List(inp.readUnsignedByte()) { inp.readUTF() }
            val hours = List(inp.readUnsignedShort()) { inp.readUTF() }
            val n = inp.readInt()
            if (n !in 0..MAX_SHOPS) throw ShopFileException("bad count")
            val lat = IntArray(n)
            val lon = IntArray(n)
            val brand = ByteArray(n)
            val hour = ShortArray(n)
            val day = ShortArray(n)
            for (i in 0 until n) {
                lat[i] = inp.readInt()
                lon[i] = inp.readInt()
                val b = inp.readUnsignedByte()
                val h = inp.readUnsignedShort()
                if (lat[i] !in -90_000_000..90_000_000 || lon[i] !in -180_000_000..180_000_000) throw ShopFileException("bad position")
                if (b >= brands.size || h >= hours.size) throw ShopFileException("bad index")
                brand[i] = b.toByte()
                hour[i] = h.toShort()
                day[i] = inp.readShort()
            }
            if (inp.available() != 0) throw ShopFileException("trailing bytes")
            return ShopDataset(generated, brands, hours, lat, lon, brand, hour, day)
        } catch (e: EOFException) {
            throw ShopFileException("truncated", e)
        } catch (e: ShopFileException) {
            throw e
        } catch (e: IOException) {
            throw ShopFileException("unreadable", e)
        }
    }
}
