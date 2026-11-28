package com.example.fcam

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Small-footprint burst alignment and robust fusion.
 * Estimates global translation on a downscaled luminance image, then fuses RGB pixels.
 */
object NightStacker {
    private const val PREVIEW_W = 160
    private const val SEARCH = 8

    fun averageAlignedFrames(
        frames: List<ByteArray>,
        width: Int,
        height: Int,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): IntArray {
        require(frames.isNotEmpty())
        val decoded = frames.mapNotNull { BitmapFactory.decodeByteArray(it, 0, it.size) }
            .filter { it.width == width && it.height == height }
        require(decoded.isNotEmpty()) { "Не удалось декодировать кадры" }

        val ref = decoded.first()
        val refSmall = smallLuma(ref)
        val offsets = ArrayList<Pair<Int, Int>>()
        offsets.add(0 to 0)
        for (i in 1 until decoded.size) {
            offsets.add(estimateShift(refSmall, smallLuma(decoded[i])))
            onProgress(i, decoded.size)
        }

        val n = width * height
        val refPixels = IntArray(n)
        ref.getPixels(refPixels, 0, width, 0, 0, width, height)
        val out = IntArray(n)
        val buffers = decoded.map { IntArray(n).also { p -> it.getPixels(p, 0, width, 0, 0, width, height) } }
        val scaleX = width.toFloat() / refSmall.second.first
val scaleY = height.toFloat() / refSmall.second.second

        for (y in 0 until height) {
            for (x in 0 until width) {
                val rr = ArrayList<Int>(buffers.size)
                val gg = ArrayList<Int>(buffers.size)
                val bb = ArrayList<Int>(buffers.size)
                for (k in buffers.indices) {
                    val dx = (offsets[k].first * scaleX).toInt()
                    val dy = (offsets[k].second * scaleY).toInt()
                    val sx = x + dx
                    val sy = y + dy
                    if (sx in 0 until width && sy in 0 until height) {
                        val p = buffers[k][sy * width + sx]
                        rr.add((p shr 16) and 255); gg.add((p shr 8) and 255); bb.add(p and 255)
                    }
                }
                if (rr.isEmpty()) { out[y * width + x] = refPixels[y * width + x]; continue }
                rr.sort(); gg.sort(); bb.sort()
                // Median suppresses transient moving objects and misaligned outliers.
                val m = rr.size / 2
                out[y * width + x] = (0xff shl 24) or (rr[m] shl 16) or (gg[m] shl 8) or bb[m]
            }
        }
        decoded.forEach { it.recycle() }
        onProgress(decoded.size, decoded.size)
        return out
    }

    private fun smallLuma(bitmap: Bitmap): Pair<IntArray, Pair<Int, Int>> {
        val sw = PREVIEW_W
        val sh = max(1, bitmap.height * sw / bitmap.width)
        val small = Bitmap.createScaledBitmap(bitmap, sw, sh, true)
        val p = IntArray(sw * sh)
        small.getPixels(p, 0, sw, 0, 0, sw, sh)
        if (small !== bitmap) small.recycle()
        val l = IntArray(p.size) { i ->
            val c = p[i]
            (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8
        }
        return l to (sw to sh)
    }

    private fun estimateShift(reference: Pair<IntArray, Pair<Int, Int>>, current: Pair<IntArray, Pair<Int, Int>>): Pair<Int, Int> {
        val (a, dims) = reference
        val (b, _) = current
        val w = dims.first
        val h = dims.second
        val step = 3
        var bestX = 0
        var bestY = 0
        var best = Double.MAX_VALUE
        for (dy in -SEARCH..SEARCH) for (dx in -SEARCH..SEARCH) {
            var sum = 0L
            var count = 0
            for (y in SEARCH until h - SEARCH step step) {
                val yy = y + dy
                for (x in SEARCH until w - SEARCH step step) {
                    val xx = x + dx
                    sum += abs(a[y * w + x] - b[yy * w + xx])
                    count++
                }
            }
            if (count > 0) {
                val score = sum.toDouble() / count
                if (score < best) { best = score; bestX = dx; bestY = dy }
            }
        }
        return bestX to bestY
    }
}
