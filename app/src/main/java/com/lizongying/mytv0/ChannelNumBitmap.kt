package com.lizongying.mytv0

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.LruCache
import androidx.core.content.ContextCompat

/**
 * 频道号占位图缓存：没有台标时显示频道号。
 * 之前每次绑定列表项、每次刷新频道信息都会新建 300x180 的 Bitmap，这里按频道号缓存复用。
 */
object ChannelNumBitmap {
    private const val WIDTH = 300
    private const val HEIGHT = 180

    private val cache = LruCache<String, Bitmap>(24)

    fun get(context: Context, channelNum: Int): Bitmap {
        val key = channelNum.toString()
        cache.get(key)?.let { return it }

        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        var size = 150f
        if (channelNum > 99) {
            size = 100f
        }
        if (channelNum > 999) {
            size = 75f
        }
        val paint = Paint().apply {
            color = ContextCompat.getColor(context, R.color.title_blur)
            textSize = size
            textAlign = Paint.Align.CENTER
        }
        val x = WIDTH / 2f
        val y = HEIGHT / 2f - (paint.descent() + paint.ascent()) / 2
        canvas.drawText(channelNum.toString(), x, y, paint)

        cache.put(key, bitmap)
        return bitmap
    }
}
