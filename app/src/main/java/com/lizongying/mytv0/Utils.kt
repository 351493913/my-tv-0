package com.lizongying.mytv0

import android.content.res.Resources
import android.util.Log
import android.util.TypedValue
import com.lizongying.mytv0.requests.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale


object Utils {
    const val TAG = "Utils"

    private var between: Long = 0

    fun getDateFormat(format: String): String {
        return SimpleDateFormat(
            format,
            Locale.CHINA
        ).format(Date(System.currentTimeMillis() - between))
    }

    fun getDateFormat(format: String, seconds: Int): String {
        return SimpleDateFormat(
            format,
            Locale.CHINA
        ).format(Date(seconds * 1000L))
    }

    fun getDateTimestamp(): Long {
        return (System.currentTimeMillis() - between) / 1000
    }

    init {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val currentTimeMillis = getTimestampFromServer()
                Log.i(TAG, "currentTimeMillis $currentTimeMillis")
                if (currentTimeMillis > 0) {
                    between = System.currentTimeMillis() - currentTimeMillis
                }
            } catch (e: Exception) {
                Log.e(TAG, "init", e)
            }
        }
    }

    private suspend fun getTimestampFromServer(): Long {
        return withContext(Dispatchers.IO) {
            try {
                val request = okhttp3.Request.Builder()
                    .url("https://ip.ddnspod.com/timestamp")
                    .build()

                HttpClient.okHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext 0
                    response.bodyAlias()?.string()?.toLong() ?: 0
                }
            } catch (e: Exception) {
                Log.e(TAG, "getTimestampFromServer", e)
                0
            }
        }
    }

    fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, dp.toFloat(), Resources.getSystem().displayMetrics
        ).toInt()
    }

    fun formatUrl(url: String): String {
        if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("file://") || url.startsWith(
                "socks://"
            ) || url.startsWith("socks5://")
        ) {
            return url
        }

        if (url.startsWith("//")) {
            return "http:$url"
        }

        return "http://$url"
    }

    fun getUrls(url: String): List<String> {
        val u = toRawUrl(url)
        return if (u.startsWith("https://raw.githubusercontent.com") || u.startsWith("https://github.com")) {
            // 按可用性排序：ghproxy.net 实测可用，放在第一个，减少启动等待
            listOf(
                "https://ghproxy.net/",
                "https://ghproxy.cn/",
                "https://ghfast.top",
                "https://gh.llkk.cc/",
                "https://github.moeyy.xyz/",
                "https://mirror.ghproxy.com/",
                "https://ghproxy.click/",
                "https://ghproxy.com/",
                "https://github.moeyy.cn/",
                "https://gh-proxy.llyke.com/",
                "https://www.ghproxy.cc/",
                "https://cf.ghproxy.cc/",
                "https://ghp.ci/",
            ).map {
                "$it$u"
            }
        } else {
            listOf(u)
        }
    }

    // github.com/xxx/blob/yyy -> raw.githubusercontent.com/xxx/yyy
    private val gitHubBlobRegex =
        Regex("""^https://github\.com/([^/]+)/([^/]+)/blob/(.+)$""")

    // raw.githubusercontent.com/xxx/refs/heads/yyy -> raw.githubusercontent.com/xxx/yyy
    private val gitHubRefsRegex =
        Regex("""^(https://raw\.githubusercontent\.com/[^/]+/[^/]+)/refs/(?:heads|tags)/(.+)$""")

    private fun toRawUrl(url: String): String {
        gitHubBlobRegex.find(url)?.let {
            return "https://raw.githubusercontent.com/${it.groupValues[1]}/${it.groupValues[2]}/${it.groupValues[3]}"
        }

        gitHubRefsRegex.find(url)?.let {
            return "${it.groupValues[1]}/${it.groupValues[2]}"
        }

        return url
    }
}