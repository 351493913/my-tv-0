package com.lizongying.mytv0.requests

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import com.lizongying.mytv0.SP
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 统计视频流流量的监听器
 */
@OptIn(UnstableApi::class)
class TransferCountingListener : TransferListener {
    override fun onTransferInitializing(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean
    ) {
    }

    override fun onTransferStart(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean
    ) {
    }

    override fun onBytesTransferred(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean,
        bytesTransferred: Int
    ) {
        if (isNetwork) {
            NetworkSpeed.add(bytesTransferred)
        }
    }

    override fun onTransferEnd(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean
    ) {
    }
}

/**
 * 播放视频流使用的数据源与加载策略。
 *
 * 换台慢的主要原因：ExoPlayer 默认会对同一个失败的直播源在内部静默重试 3~6 次
 * （每次间隔最长 5 秒），之后才把错误抛给上层切下一个源。这里把内部重试次数设为 0，
 * 失败立刻交给 PlayerFragment 处理，避免坏源拖住换台。
 */
@OptIn(UnstableApi::class)
object VideoDataSource {
    // 单个直播源在播放器内部不重试，失败立即上报
    val errorPolicy = DefaultLoadErrorHandlingPolicy(0)

    @Volatile
    private var cachedClient: OkHttpClient? = null

    @Volatile
    private var cachedProxy: String? = null

    /**
     * 播放专用客户端：连接超时比默认更短，避免坏源长时间卡住；
     * 复用底层的连接池与 DNS 缓存；代理设置改变后自动重建。
     */
    fun client(): OkHttpClient {
        val proxy = SP.proxy
        cachedClient?.let {
            if (cachedProxy == proxy) {
                return it
            }
        }
        synchronized(this) {
            val current = cachedClient
            if (current != null && cachedProxy == proxy) {
                return current
            }
            val created = HttpClient.getClientWithProxy().newBuilder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .writeTimeout(12, TimeUnit.SECONDS)
                .build()
            cachedClient = created
            cachedProxy = proxy
            return created
        }
    }

    val factory: DataSource.Factory by lazy {
        createDataSourceFactory(null)
    }

    /**
     * 为单个频道创建带独立请求头的数据源工厂。
     */
    fun createDataSourceFactory(headers: Map<String, String>?): OkHttpDataSource.Factory {
        return OkHttpDataSource.Factory(client()).apply {
            setTransferListener(TransferCountingListener())
            if (!headers.isNullOrEmpty()) {
                setDefaultRequestProperties(headers)
            }
        }
    }
}
