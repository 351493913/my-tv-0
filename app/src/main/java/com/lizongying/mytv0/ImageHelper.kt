package com.lizongying.mytv0

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.Log
import com.bumptech.glide.Glide
import com.lizongying.mytv0.requests.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit


class ImageHelper(private val context: Context) {
    private val cacheDir = context.cacheDir

    private var dir: File = File(cacheDir, LOGO)
    private val files = ConcurrentHashMap<String, File>()

    // 已经请求过的台标，避免滚动列表时重复下载
    private val requested = ConcurrentHashMap.newKeySet<String>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // 台标只是装饰，超时要短，不能影响播放
    private val client by lazy {
        HttpClient.okHttpClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    init {
        if (!dir.exists()) {
            dir.mkdir()
        }
        dir.listFiles()?.forEach { file ->
            files[file.name] = file
        }
    }

    private suspend fun downloadImage(url: String, file: File): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val request = okhttp3.Request.Builder()
                    .url(url)
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext false
                    val body = response.bodyAlias() ?: return@withContext false
                    body.byteStream().use { input ->
                        file.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                    if (!isValidImage(file)) {
                        // 下载到的不是有效图片（HTML 错误页、空文件等），删掉后重试下一个地址
                        file.delete()
                        return@withContext false
                    }
                    true
                }
            } catch (e: Exception) {
//                Log.e(TAG, "downloadImage error $url", e)
                Log.e(TAG, "downloadImage error $url")
                file.delete()
                false
            }
        }
    }

    /**
     * 校验缓存/下载的台标文件是否为有效图片。
     * 损坏或写了一半的文件交给 Glide 会触发 MediaMetadataRetriever 报错并刷屏。
     */
    private fun isValidImage(file: File): Boolean {
        if (!file.exists() || file.length() < MIN_IMAGE_SIZE) {
            return false
        }
        val header = ByteArray(12)
        val read = try {
            file.inputStream().use { it.read(header) }
        } catch (e: Exception) {
            return false
        }
        if (read < 4) {
            return false
        }
        // PNG
        if (header[0] == 0x89.toByte() && header[1] == 0x50.toByte() &&
            header[2] == 0x4E.toByte() && header[3] == 0x47.toByte()
        ) {
            return true
        }
        // JPEG
        if (header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte()) {
            return true
        }
        // GIF
        if (header[0] == 'G'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == '8'.code.toByte()
        ) {
            return true
        }
        // WEBP: RIFF....WEBP
        if (read >= 12 &&
            header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() && header[9] == 'E'.code.toByte() &&
            header[10] == 'B'.code.toByte() && header[11] == 'P'.code.toByte()
        ) {
            return true
        }
        // BMP
        if (header[0] == 'B'.code.toByte() && header[1] == 'M'.code.toByte()) {
            return true
        }
        // 其它一律视为无效（包括 < 开头的 HTML 错误页）
        return false
    }

    private suspend fun preloadImage(
        key: String,
        urlList: List<String>,
    ) {
        val file = files[key]
        if (file != null) {
            Log.d(TAG, "image exists ${file.absolutePath}")
            return
        }

        if (urlList.isEmpty()) {
            return
        }

        for (url in urlList) {
            val file = File(cacheDir, "$LOGO/$key")
            if (downloadImage(url, file)) {
                files[file.name] = file
                Log.d(TAG, "downloadImage success $url ${file.absolutePath}")
                break
            }
        }
    }

    /**
     * 台标改为显示时按需下载，避免启动时批量下载几百个台标占用带宽
     */
    private fun requestLogo(key: String) {
        if (key.isEmpty() || files.containsKey(key) || !requested.add(key)) {
            return
        }

        scope.launch {
            preloadImage(
                key,
                listOf(
                    "https://live.fanmingming.cn/tv/$key.png",
                    "https://ghproxy.cn/https://raw.githubusercontent.com/fanmingming/live/main/tv/$key.png",
                )
            )
        }
    }

    fun loadImage(
        key: String,
        imageView: androidx.appcompat.widget.AppCompatImageView,
        bitmap: Bitmap,
        url: String,
    ) {
        var file = files[key]
        if (file != null && !isValidImage(file)) {
            // 缓存文件已损坏：删除并重新下载，避免 Glide 每次加载都报错
            Log.w(TAG, "invalid logo cache ${file.absolutePath}, re-download")
            file.delete()
            files.remove(key)
            requested.remove(key)
            file = null
        }
        if (file != null) {
            Log.d(TAG, "image exists ${file.absolutePath}")
            Glide.with(context)
                .load(file)
                .placeholder(BitmapDrawable(context.resources, bitmap))
                .error(BitmapDrawable(context.resources, bitmap))
                .fitCenter()
                .into(imageView)
            return
        }

        requestLogo(key)

        if (url.isEmpty()) {
            Log.i(TAG, "$key image bitmap")
            Glide.with(context)
                .load(bitmap)
                .fitCenter()
                .into(imageView)
        } else {
            Log.i(TAG, "$key image $url")
            Glide.with(context)
                .load(url)
                .placeholder(BitmapDrawable(context.resources, bitmap))
                .error(BitmapDrawable(context.resources, bitmap))
                .fitCenter()
                .into(imageView)
        }
    }

    fun clearImage() {
        val dir = File(cacheDir, LOGO)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
    }

    companion object {
        const val TAG = "ImageHelper"
        const val LOGO = "logo"
        private const val MIN_IMAGE_SIZE = 64L
    }
}
