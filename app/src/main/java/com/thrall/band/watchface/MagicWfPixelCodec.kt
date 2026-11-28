package com.thrall.band.watchface

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class MagicWfBitmap(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(width in 1..0xffff && height in 1..0xffff)
        require(argb.size.toLong() == width.toLong() * height)
    }
}

internal object MagicWfPixelCodec {
    private const val MAGIC = 0x2345
    private const val ARGB_8888 = 0x8888
    private const val RUN_MARKER = 0x23456789
    private const val HEADER_SIZE = 8

    fun encode(bitmap: MagicWfBitmap): ByteArray = ByteArrayOutputStream().apply {
        writeShortLE(MAGIC)
        writeShortLE(ARGB_8888)
        writeShortLE(bitmap.width)
        writeShortLE(bitmap.height)

        var pixel = premultiply(bitmap.argb.first())
        var count = 0
        for (argb in bitmap.argb) {
            val next = premultiply(argb)
            if (next != pixel) {
                writeRun(pixel, count)
                pixel = next
                count = 0
            }
            count++
        }
        writeRun(pixel, count)
    }.toByteArray()

    fun isValid(bytes: ByteArray, offset: Int, length: Int): Boolean {
        if (offset < 0 || length < HEADER_SIZE + 4 || length > bytes.size - offset || length % 4 != 0) return false
        val input = ByteBuffer.wrap(bytes, offset, length).order(ByteOrder.LITTLE_ENDIAN)
        if ((input.short.toInt() and 0xffff) != MAGIC || (input.short.toInt() and 0xffff) != ARGB_8888) return false
        val width = input.short.toInt() and 0xffff
        val height = input.short.toInt() and 0xffff
        var remaining = width.toLong() * height
        if (remaining == 0L) return false
        while (input.hasRemaining()) {
            val count = if (input.int == RUN_MARKER) {
                if (input.remaining() < 8) return false
                input.int // Run pixel.
                input.int.toLong()
            } else {
                1L
            }
            if (count !in 1..remaining) return false
            remaining -= count
        }
        return remaining == 0L
    }

    private fun premultiply(argb: Int): Int {
        val alpha = argb ushr 24
        if (alpha == 255) return argb
        if (alpha == 0) return 0
        val red = ((argb ushr 16 and 0xff) * alpha + 127) / 255
        val green = ((argb ushr 8 and 0xff) * alpha + 127) / 255
        val blue = ((argb and 0xff) * alpha + 127) / 255
        return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
    }

    private fun ByteArrayOutputStream.writeRun(pixel: Int, count: Int) {
        if (count > 2) {
            writeIntLE(RUN_MARKER)
            writeIntLE(pixel)
            writeIntLE(count)
        } else {
            repeat(count) { writeIntLE(pixel) }
        }
    }

    private fun ByteArrayOutputStream.writeShortLE(value: Int) {
        write(value)
        write(value ushr 8)
    }

    private fun ByteArrayOutputStream.writeIntLE(value: Int) {
        writeShortLE(value)
        writeShortLE(value ushr 16)
    }
}
