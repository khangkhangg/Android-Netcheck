package org.netcheck.app.scan

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.zip.ZipFile

private const val MAX_DEX_BYTES = 256L * 1024 * 1024
private const val MAX_DEX_FILES = 200
private const val MAX_NAME_BYTES = 1024
private val DEX_NAME = Regex("classes\\d*\\.dex")

internal fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

internal fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return hex(digest.digest())
}

/** Copies one dex file at a time to [temp] and maps it, so the APK never has to fit in memory. */
internal fun forEachClass(apk: File, temp: File, action: (String) -> Unit) {
    ZipFile(apk).use { zip ->
        zip.entries().asSequence().filter { DEX_NAME.matches(it.name) }.take(MAX_DEX_FILES).forEach { entry ->
            zip.getInputStream(entry).use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_DEX_BYTES) throw IOException("Dex file too large")
                        output.write(buffer, 0, n)
                    }
                }
            }
            RandomAccessFile(temp, "r").use { file ->
                dexClasses(file.channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length())).forEach(action)
            }
        }
    }
}

/** Names of the classes that a dex file defines. A malformed file throws, mostly IndexOutOfBoundsException. */
internal fun dexClasses(dex: ByteBuffer): Sequence<String> = sequence {
    dex.order(ByteOrder.LITTLE_ENDIAN)
    if (dex.getInt(0) != 0x0a786564) throw IOException("Not a dex file")
    val strings = dex.getInt(60)
    val types = dex.getInt(68)
    val count = dex.getInt(96)
    val classes = dex.getInt(100)
    val name = ByteArray(MAX_NAME_BYTES)
    for (i in 0 until count) {
        val type = dex.getInt(classes + i * 32)
        val string = dex.getInt(types + type * 4)
        var at = dex.getInt(strings + string * 4)
        while (dex.get(at++) < 0) Unit // skips the length, whose last byte has no high bit
        var length = 0
        while (length < MAX_NAME_BYTES) {
            val byte = dex.get(at++)
            if (byte.toInt() == 0) break
            name[length++] = byte
        }
        yield(String(name, 0, length, Charsets.UTF_8).removePrefix("L").removeSuffix(";").replace('/', '.'))
    }
}
