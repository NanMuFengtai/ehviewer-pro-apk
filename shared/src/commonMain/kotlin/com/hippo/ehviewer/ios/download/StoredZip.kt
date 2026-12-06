package com.hippo.ehviewer.ios.download

import okio.Buffer
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * 极简 **STORED（不压缩）** zip 写入与读取。
 *
 * 为什么自己写：iOS 没有 `java.util.zip`，而 Android 的 CBZ 是「全 STORED + 页序 + 最后一条
 * `ComicInfo.xml`」。图片本来就压不动，STORED 既省 CPU 又和 Android 的校验口径一致
 * （Android `verifyCbz` 要求每条 `method == STORED`、`size > 0`、顺序按页号）。
 *
 * CRC32 自己算（表驱动），不依赖 zlib：两端/单测行为一致，也不怕平台绑定差异。
 */
object StoredZip {

    data class Input(val name: String, val bytes: ByteArray)

    /** 读回来的条目信息（只读中央目录，够校验用）。 */
    data class EntryInfo(val name: String, val method: Int, val crc: Long, val size: Long)

    private const val LOCAL_SIG = 0x04034b50L
    private const val CENTRAL_SIG = 0x02014b50L
    private const val EOCD_SIG = 0x06054b50L
    private const val UTF8_FLAG = 0x0800

    /** 写一个 zip 到 [path]（自动 `.part` 再原子改名），返回文件字节数。 */
    fun writeTo(path: String, entries: List<Input>): Long {
        require(entries.isNotEmpty()) { "empty zip" }
        val fs = FileSystem.SYSTEM
        val target = path.toPath()
        val tmp = (target.parent ?: target) / (target.name + ".part")
        val buffer = Buffer()
        val central = Buffer()
        var offset = 0L
        val (dosTime, dosDate) = dosDateTime()

        for (entry in entries) {
            val name = entry.name.encodeToByteArray()
            val crc = crc32(entry.bytes)
            val size = entry.bytes.size.toLong()

            buffer.writeIntLe(LOCAL_SIG)
            buffer.writeShortLe(20)          // version needed
            buffer.writeShortLe(UTF8_FLAG)   // flags: UTF-8 名字
            buffer.writeShortLe(0)           // method: STORED
            buffer.writeShortLe(dosTime)
            buffer.writeShortLe(dosDate)
            buffer.writeIntLe(crc)
            buffer.writeIntLe(size)
            buffer.writeIntLe(size)
            buffer.writeShortLe(name.size)
            buffer.writeShortLe(0)           // extra length
            buffer.write(name)
            buffer.write(entry.bytes)

            central.writeIntLe(CENTRAL_SIG)
            central.writeShortLe(20)         // version made by
            central.writeShortLe(20)         // version needed
            central.writeShortLe(UTF8_FLAG)
            central.writeShortLe(0)
            central.writeShortLe(dosTime)
            central.writeShortLe(dosDate)
            central.writeIntLe(crc)
            central.writeIntLe(size)
            central.writeIntLe(size)
            central.writeShortLe(name.size)
            central.writeShortLe(0)          // extra
            central.writeShortLe(0)          // comment
            central.writeShortLe(0)          // disk
            central.writeShortLe(0)          // internal attrs
            central.writeIntLe(0)            // external attrs
            central.writeIntLe(offset)
            central.write(name)

            offset += 30L + name.size + size
        }

        val centralSize = central.size
        val eocd = Buffer().apply {
            writeIntLe(EOCD_SIG)
            writeShortLe(0)
            writeShortLe(0)
            writeShortLe(entries.size)
            writeShortLe(entries.size)
            writeIntLe(centralSize)
            writeIntLe(offset)
            writeShortLe(0)
        }

        fs.write(tmp) {
            write(buffer.readByteArray())
            write(central.readByteArray())
            write(eocd.readByteArray())
        }
        fs.atomicMove(tmp, target)
        return fs.metadata(target).size ?: 0L
    }

    /**
     * 只读中央目录：返回每条的 name / method / crc / size。
     *
     * 用来做「条目数校验」：页数 + 1（ComicInfo.xml）、顺序按页号、全部 STORED。
     * 不解压，所以很快；读取解析出问题直接抛（调用方按失败处理）。
     */
    fun readEntries(path: String): List<EntryInfo> {
        val bytes = FileSystem.SYSTEM.read(path.toPath()) { readByteArray() }
        val eocd = findEocd(bytes) ?: error("不是有效的 zip（找不到 EOCD）")
        val count = u16(bytes, eocd + 10)
        var pos = u32(bytes, eocd + 16).toInt()
        val result = ArrayList<EntryInfo>(count)
        repeat(count) {
            if (u32(bytes, pos) != CENTRAL_SIG) error("中央目录签名不对 @$pos")
            val method = u16(bytes, pos + 10)
            val crc = u32(bytes, pos + 16)
            val size = u32(bytes, pos + 24)
            val nameLen = u16(bytes, pos + 28)
            val extraLen = u16(bytes, pos + 30)
            val commentLen = u16(bytes, pos + 32)
            val name = bytes.copyOfRange(pos + 46, pos + 46 + nameLen).decodeToString()
            result.add(EntryInfo(name = name, method = method, crc = crc, size = size))
            pos += 46 + nameLen + extraLen + commentLen
        }
        return result
    }

    private fun findEocd(bytes: ByteArray): Int? {
        var i = bytes.size - 22
        val min = (bytes.size - 22 - 0xFFFF).coerceAtLeast(0)
        while (i >= min) {
            if (u32(bytes, i) == EOCD_SIG) return i
            i--
        }
        return null
    }

    private fun u16(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    private fun u32(bytes: ByteArray, at: Int): Long =
        (bytes[at].toLong() and 0xFF) or
            ((bytes[at + 1].toLong() and 0xFF) shl 8) or
            ((bytes[at + 2].toLong() and 0xFF) shl 16) or
            ((bytes[at + 3].toLong() and 0xFF) shl 24)

    private fun Buffer.writeIntLe(value: Long) {
        writeByte((value and 0xFF).toInt())
        writeByte(((value shr 8) and 0xFF).toInt())
        writeByte(((value shr 16) and 0xFF).toInt())
        writeByte(((value shr 24) and 0xFF).toInt())
    }

    private fun Buffer.writeShortLe(value: Int) {
        writeByte(value and 0xFF)
        writeByte((value shr 8) and 0xFF)
    }

    /** ZIP 的时间戳字段（DOS 格式）；拿不到时间就用 1980-01-01，读起来仍然正常。 */
    private fun dosDateTime(): Pair<Int, Int> {
        val epochMs = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val seconds = epochMs / 1000
        val days = seconds / 86400
        val secOfDay = (seconds % 86400).toInt()
        // 从 1980-01-01 起的天数转年月日（简化算法，够用）
        var year = 1980
        var remaining = days
        while (true) {
            val leap = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0
            val daysInYear = if (leap) 366 else 365
            if (remaining < daysInYear) break
            remaining -= daysInYear
            year++
        }
        val monthDays = intArrayOf(31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
        val leap = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0
        var month = 1
        for (m in 0 until 12) {
            val dim = if (m == 1 && leap) 29 else monthDays[m]
            if (remaining < dim) {
                month = m + 1
                break
            }
            remaining -= dim
        }
        val day = remaining.toInt() + 1
        val hour = secOfDay / 3600
        val minute = (secOfDay % 3600) / 60
        val second = secOfDay % 60
        val date = (((year - 1980) and 0x7F) shl 9) or ((month and 0x0F) shl 5) or (day and 0x1F)
        val time = ((hour and 0x1F) shl 11) or ((minute and 0x3F) shl 5) or ((second / 2) and 0x1F)
        return time to date
    }

    private val crcTable: LongArray by lazy {
        LongArray(256) { n ->
            var c = n.toLong()
            repeat(8) {
                c = if (c and 1L != 0L) 0xEDB88320L xor (c ushr 1) else c ushr 1
            }
            c and 0xFFFFFFFFL
        }
    }

    /** 标准 CRC32（和 zlib/java.util.zip.CRC32 一致）。 */
    fun crc32(bytes: ByteArray): Long {
        var crc = 0xFFFFFFFFL
        for (b in bytes) {
            crc = crcTable[((crc xor (b.toLong() and 0xFF)) and 0xFF).toInt()] xor (crc ushr 8)
        }
        return crc xor 0xFFFFFFFFL
    }
}
