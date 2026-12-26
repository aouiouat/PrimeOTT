package com.primeott.app.presentation.common

import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.min

/**
 * DeltaPatchEngine — High-speed streaming BSDIFF40 binary patcher & SHA-256 verifier.
 *
 * Primary path: Native C++ NDK library `libreyzopatch.so` (~1s, <2 MB RAM).
 * Fallback path: Streaming pure-Kotlin BSDIFF40 implementation (in case a debug build lacks NDK).
 */
object DeltaPatchEngine {

    private const val CHUNK_SIZE = 64 * 1024
    private const val MAX_ALLOWED_APK_SIZE = 512L * 1024L * 1024L

    private val nativeAvailable: Boolean by lazy {
        try {
            System.loadLibrary("reyzopatch")
            true
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    private external fun nativeApplyBsPatch(oldPath: String, patchPath: String, newPath: String): Int

    fun computeFileSha256(file: File): String {
        if (!file.exists() || !file.isFile) return ""
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(CHUNK_SIZE)
        BufferedInputStream(FileInputStream(file), CHUNK_SIZE).use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Applies a BSDIFF40 binary delta patch [patchFile] onto [oldFile] and writes the
     * reconstructed APK to [outFile].
     *
     * @return true if patching completed cleanly without errors.
     */
    fun applyPatch(oldFile: File, patchFile: File, outFile: File): Boolean {
        if (!oldFile.exists() || !patchFile.exists()) return false
        runCatching { if (outFile.exists()) outFile.delete() }

        if (nativeAvailable) {
            val rc = runCatching {
                nativeApplyBsPatch(oldFile.absolutePath, patchFile.absolutePath, outFile.absolutePath)
            }.getOrDefault(-999)
            if (rc == 0 && outFile.exists() && outFile.length() > 100_000L) {
                return true
            }
            runCatching { outFile.delete() }
        }

        return runCatching {
            applyBsPatchPureKotlin(oldFile, patchFile, outFile)
            outFile.exists() && outFile.length() > 100_000L
        }.getOrElse {
            runCatching { outFile.delete() }
            false
        }
    }

    private fun offtin(buf: ByteArray, offset: Int): Long {
        var y = (buf[offset + 7].toInt() and 0x7F).toLong()
        y = (y shl 8) or (buf[offset + 6].toInt() and 0xFF).toLong()
        y = (y shl 8) or (buf[offset + 5].toInt() and 0xFF).toLong()
        y = (y shl 8) or (buf[offset + 4].toInt() and 0xFF).toLong()
        y = (y shl 8) or (buf[offset + 3].toInt() and 0xFF).toLong()
        y = (y shl 8) or (buf[offset + 2].toInt() and 0xFF).toLong()
        y = (y shl 8) or (buf[offset + 1].toInt() and 0xFF).toLong()
        y = (y shl 8) or (buf[offset + 0].toInt() and 0xFF).toLong()
        if ((buf[offset + 7].toInt() and 0x80) != 0) y = -y
        return y
    }

    private fun readFully(input: InputStream, dest: ByteArray, len: Int) {
        var offset = 0
        while (offset < len) {
            val got = input.read(dest, offset, len - offset)
            if (got < 0) throw EOFException("Unexpected EOF in BSDIFF40 stream")
            offset += got
        }
    }

    private fun openBoundedBZip2Stream(file: File, startOffset: Long, byteLength: Long): BZip2CompressorInputStream {
        val fis = FileInputStream(file)
        fis.channel.position(startOffset)
        val bounded = object : InputStream() {
            private var remaining = byteLength
            override fun read(): Int {
                if (remaining <= 0L) return -1
                val b = fis.read()
                if (b >= 0) remaining--
                return b
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0L) return -1
                val toRead = min(len.toLong(), remaining).toInt()
                val got = fis.read(b, off, toRead)
                if (got > 0) remaining -= got
                return got
            }
            override fun close() {
                fis.close()
            }
        }
        return BZip2CompressorInputStream(BufferedInputStream(bounded, 16 * 1024))
    }

    private fun applyBsPatchPureKotlin(oldFile: File, patchFile: File, outFile: File) {
        val patchTotalLen = patchFile.length()
        if (patchTotalLen < 32L) error("Patch too small")

        val header = ByteArray(32)
        FileInputStream(patchFile).use { readFully(it, header, 32) }
        val magic = String(header, 0, 8, Charsets.US_ASCII)
        if (magic != "BSDIFF40") error("Invalid BSDIFF40 magic")

        val ctrlLen = offtin(header, 8)
        val diffLen = offtin(header, 16)
        val newSize = offtin(header, 24)
        val extraOffset = 32L + ctrlLen + diffLen
        if (ctrlLen < 0L || diffLen < 0L || newSize <= 0L || newSize > MAX_ALLOWED_APK_SIZE || extraOffset > patchTotalLen) {
            error("Invalid BSDIFF40 header bounds")
        }

        val oldSize = oldFile.length()
        if (oldSize <= 0L || oldSize > MAX_ALLOWED_APK_SIZE) error("Invalid base APK size")

        RandomAccessFile(oldFile, "r").use { oldRaf ->
            openBoundedBZip2Stream(patchFile, 32L, ctrlLen).use { ctrlIn ->
                openBoundedBZip2Stream(patchFile, 32L + ctrlLen, diffLen).use { diffIn ->
                    openBoundedBZip2Stream(patchFile, extraOffset, patchTotalLen - extraOffset).use { extraIn ->
                        BufferedOutputStream(FileOutputStream(outFile), CHUNK_SIZE).use { out ->
                            val ctrlRaw = ByteArray(24)
                            val diffBuf = ByteArray(CHUNK_SIZE)
                            val oldBuf = ByteArray(CHUNK_SIZE)
                            val extraBuf = ByteArray(CHUNK_SIZE)

                            var oldPos = 0L
                            var newPos = 0L

                            while (newPos < newSize) {
                                readFully(ctrlIn, ctrlRaw, 24)
                                val addLen = offtin(ctrlRaw, 0)
                                val extraLen = offtin(ctrlRaw, 8)
                                val seekOffset = offtin(ctrlRaw, 16)

                                if (addLen < 0L || extraLen < 0L || newPos + addLen + extraLen > newSize) {
                                    error("Corrupt BSDIFF40 control block")
                                }

                                var remAdd = addLen
                                while (remAdd > 0L) {
                                    val step = min(remAdd, CHUNK_SIZE.toLong()).toInt()
                                    readFully(diffIn, diffBuf, step)
                                    oldBuf.fill(0, 0, step)

                                    val sliceStart = maxOf(0L, oldPos)
                                    val sliceEnd = minOf(oldSize, oldPos + step)
                                    if (sliceStart < sliceEnd) {
                                        val dstOffset = (sliceStart - oldPos).toInt()
                                        val readCount = (sliceEnd - sliceStart).toInt()
                                        oldRaf.seek(sliceStart)
                                        oldRaf.readFully(oldBuf, dstOffset, readCount)
                                    }

                                    for (i in 0 until step) {
                                        diffBuf[i] = ((diffBuf[i].toInt() + oldBuf[i].toInt()) and 0xFF).toByte()
                                    }
                                    out.write(diffBuf, 0, step)
                                    oldPos += step
                                    newPos += step
                                    remAdd -= step
                                }

                                var remExtra = extraLen
                                while (remExtra > 0L) {
                                    val step = min(remExtra, CHUNK_SIZE.toLong()).toInt()
                                    readFully(extraIn, extraBuf, step)
                                    out.write(extraBuf, 0, step)
                                    newPos += step
                                    remExtra -= step
                                }

                                oldPos += seekOffset
                            }
                            out.flush()
                        }
                    }
                }
            }
        }
    }
}
