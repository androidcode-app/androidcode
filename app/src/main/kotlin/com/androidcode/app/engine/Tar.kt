package com.androidcode.app.engine

import java.io.File
import java.io.InputStream

object Tar {
    fun extract(input: InputStream, name: String, out: File): Boolean {
        val header = ByteArray(512)
        while (true) {
            if (!readFully(input, header)) return false
            if (header.all { it.toInt() == 0 }) return false
            val entry = String(header, 0, 100).trimEnd('\u0000')
            val prefix = String(header, 345, 155).trimEnd('\u0000')
            val path = if (prefix.isNotEmpty()) "$prefix/$entry" else entry
            val size = String(header, 124, 12).trim('\u0000', ' ').toLong(8)
            val padded = (size + 511) / 512 * 512
            if (path == name) {
                out.outputStream().use { o ->
                    val buf = ByteArray(1 shl 16)
                    var left = size
                    while (left > 0) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) error("tar cut short")
                        o.write(buf, 0, n)
                        left -= n
                    }
                }
                return true
            }
            var skip = padded
            while (skip > 0) {
                val n = input.skip(skip)
                if (n <= 0) { if (input.read() < 0) return false else skip-- } else skip -= n
            }
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var at = 0
        while (at < buf.size) {
            val n = input.read(buf, at, buf.size - at)
            if (n < 0) return false
            at += n
        }
        return true
    }
}
