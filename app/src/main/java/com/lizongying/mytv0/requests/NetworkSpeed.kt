package com.lizongying.mytv0.requests

import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * 视频流流量统计，只统计当前播放的视频流下载的字节数（不含 EPG、台标等请求）
 */
object NetworkSpeed {
    private val totalBytes = AtomicLong(0L)

    fun add(bytes: Int) {
        if (bytes > 0) {
            totalBytes.addAndGet(bytes.toLong())
        }
    }

    fun snapshot(): Long {
        return totalBytes.get()
    }

    fun format(bytesPerSecond: Long): String {
        return when {
            bytesPerSecond >= 1024 * 1024 ->
                String.format(Locale.CHINA, "%.1f MB/s", bytesPerSecond / 1024.0 / 1024.0)

            bytesPerSecond >= 1024 ->
                String.format(Locale.CHINA, "%d KB/s", bytesPerSecond / 1024)

            else -> String.format(Locale.CHINA, "%d B/s", bytesPerSecond)
        }
    }
}
