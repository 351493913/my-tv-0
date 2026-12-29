package com.lizongying.mytv0.models

import android.util.Log
import com.lizongying.mytv0.SP
import com.lizongying.mytv0.data.Global.gson
import com.lizongying.mytv0.data.Global.typeStringMap

/**
 * 记住每个频道最近一次真正出画面的直播源地址。
 *
 * 频道通常有多条线路，第一条经常是失效的；记住上次可用的线路后，
 * 再次切到这个频道可以直接从可用线路开始，不用再逐个试错。
 */
object SourceMemory {
    private const val TAG = "SourceMemory"
    private const val MAX_ENTRIES = 500

    private var loaded = false
    private val map = LinkedHashMap<String, String>()

    private fun load() {
        if (loaded) {
            return
        }
        loaded = true
        val str = SP.lastSources
        if (str.isNullOrEmpty()) {
            return
        }
        try {
            val saved: Map<String, String> = gson.fromJson(str, typeStringMap) ?: emptyMap()
            map.putAll(saved)
        } catch (e: Exception) {
            Log.e(TAG, "load", e)
        }
    }

    /**
     * 记录频道可用的直播源地址。[channel] 为稳定频道号。
     */
    fun remember(channel: Int, url: String) {
        if (channel <= 0 || url.isEmpty()) {
            return
        }
        load()
        if (map[channel.toString()] == url) {
            return
        }
        map[channel.toString()] = url

        // 限制条目数量，避免长期使用后配置无限增大
        val iterator = map.entries.iterator()
        while (map.size > MAX_ENTRIES && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
        try {
            SP.lastSources = gson.toJson(map)
        } catch (e: Exception) {
            Log.e(TAG, "save", e)
        }
    }

    /**
     * 返回该频道上次可用直播源在当前线路列表中的下标，没有记录时返回 -1。
     */
    fun indexOf(channel: Int, uris: List<String>): Int {
        if (channel <= 0 || uris.isEmpty()) {
            return -1
        }
        load()
        val url = map[channel.toString()] ?: return -1
        return uris.indexOf(url)
    }

    fun clear() {
        loaded = true
        map.clear()
        SP.lastSources = ""
    }
}
