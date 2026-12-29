package com.lizongying.mytv0.models

import android.net.Uri
import androidx.annotation.OptIn
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.rtmp.RtmpDataSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.lizongying.mytv0.SP
import com.lizongying.mytv0.data.EPG
import com.lizongying.mytv0.data.SourceType
import com.lizongying.mytv0.data.TV
import com.lizongying.mytv0.requests.VideoDataSource
import kotlin.math.max
import kotlin.math.min

class TVModel(var tv: TV) : ViewModel() {
    var retryTimes = 0
    var retryMaxTimes = 10

    // 当前頻道连续多少个直播源无响应（播放成功时清零）
    var timeoutTimes = 0

    private var _groupIndex = 0
    val groupIndex: Int
        get() = if (SP.showAllChannels || _groupIndex == 0) _groupIndex else _groupIndex - 1

    fun setGroupIndex(index: Int) {
        _groupIndex = index
    }

    fun getGroupIndexInAll(): Int {
        return _groupIndex
    }

    var listIndex = 0

    private var sourceTypeList: List<SourceType> =
        listOf(
            SourceType.UNKNOWN,
        )
    private var sourceTypeIndex = 0

    private val _errInfo = MutableLiveData<String>()
    val errInfo: LiveData<String>
        get() = _errInfo

    fun setErrInfo(info: String) {
        _errInfo.value = info
    }

    private var _epg = MutableLiveData<List<EPG>>()
    val epg: LiveData<List<EPG>>
        get() = _epg
    val epgValue: List<EPG>
        get() = _epg.value ?: emptyList()

    fun setEpg(epg: List<EPG>) {
        _epg.value = epg
    }

    private val _videoIndex = MutableLiveData<Int>()
    val videoIndex: LiveData<Int>
        get() = _videoIndex
    val videoIndexValue: Int
        get() = _videoIndex.value ?: 0

    // 频道稳定编号（用于记住上次可用的直播源）
    private val channelNumber: Int
        get() = if (tv.number == -1) tv.id + 1 else tv.number

    fun getVideoUrl(): String? {
        if (videoIndexValue >= tv.uris.size) {
            return null
        }

        return tv.uris[videoIndexValue]
    }

    private val _like = MutableLiveData<Boolean>()
    val like: LiveData<Boolean>
        get() = _like

    fun setLike(liked: Boolean) {
        _like.value = liked
    }

    private val _ready = MutableLiveData<Long>()
    val ready: LiveData<Long>
        get() = _ready

    fun setReady(retry: Boolean = false) {
        if (!retry) {
            setErrInfo("")
            retryTimes = 0
            timeoutTimes = 0

            _videoIndex.value = max(0, min(tv.uris.size - 1, tv.videoIndex))
            // 优先从上次真正出过画面的线路开始，避免再次踩到第一条失效线路
            val remembered = SourceMemory.indexOf(channelNumber, tv.uris)
            if (remembered >= 0) {
                _videoIndex.value = remembered
            }
            sourceTypeIndex =
                max(0, min(sourceTypeList.size - 1, sourceTypeList.indexOf(tv.sourceType)))
        }
        // LiveData 相同值不会触发观察者，用时间戳保证每次请求都能被消费
        _ready.value = System.nanoTime()
    }

    private var userAgent = ""

    private var _httpDataSource: DataSource.Factory? = null
    private var _mediaItem: MediaItem? = null

    @OptIn(UnstableApi::class)
    fun getMediaItem(): MediaItem? {
        _mediaItem = getVideoUrl()?.let {
            val uri = Uri.parse(it) ?: return@let null
            val path = uri.path ?: return@let null
            val scheme = uri.scheme ?: return@let null

            // 播放专用数据源：更短的连接超时、无内部重试、独立请求头
            tv.headers?.forEach { (key, value) ->
                if (key.equals("user-agent", ignoreCase = true)) {
                    userAgent = value
                    return@forEach
                }
            }
            _httpDataSource = VideoDataSource.createDataSourceFactory(tv.headers)

            sourceTypeList = if (path.lowercase().endsWith(".m3u8")) {
                listOf(SourceType.HLS)
            } else if (path.lowercase().endsWith(".mpd")) {
                listOf(SourceType.DASH)
            } else if (scheme.lowercase() == "rtsp") {
                listOf(SourceType.RTSP)
            } else if (scheme.lowercase() == "rtmp") {
                listOf(SourceType.RTMP)
            } else if (scheme.lowercase() == "rtp") {
                listOf(SourceType.RTP)
            } else {
                listOf(SourceType.HLS, SourceType.PROGRESSIVE)
            }

            MediaItem.fromUri(it)
        }
        return _mediaItem
    }

    fun getSourceTypeDefault(): SourceType {
        return tv.sourceType
    }

    fun getSourceTypeCurrent(): SourceType {
        sourceTypeIndex = max(0, min(sourceTypeList.size - 1, sourceTypeIndex))
        return sourceTypeList[sourceTypeIndex]
    }

    /**
     * 切换到下一个播放类型，返回是否已经把所有类型都试过一轮。
     * 每次调用都算一次尝试，由调用方累加 retryTimes，避免单个源无限重试。
     */
    fun nextSourceType(): Boolean {
        if (sourceTypeList.isEmpty()) {
            return true
        }
        sourceTypeIndex = (sourceTypeIndex + 1) % sourceTypeList.size
        return sourceTypeIndex == 0
    }

    /**
     * 当前直播源可尝试的播放类型数量。
     * 单一类型（如 .m3u8）没必要按 retryMaxTimes 反复重试同一个地址。
     */
    fun getSourceTypeCount(): Int {
        return max(1, sourceTypeList.size)
    }

    fun confirmSourceType() {
        // TODO save default sourceType
        tv.sourceType = getSourceTypeCurrent()
    }

    /**
     * 同一个地址换下一种播放类型再试（例如 HTTP 网关地址先按 HLS 解析失败，
     * 改按 PROGRESSIVE 裸 TS 再试）。没有更多类型可试时返回 false。
     */
    fun tryNextSourceType(): Boolean {
        if (sourceTypeList.size <= 1) {
            return false
        }
        if (sourceTypeIndex >= sourceTypeList.size - 1) {
            return false
        }
        sourceTypeIndex++
        return true
    }

    fun confirmVideoIndex() {
        tv.videoIndex = videoIndexValue
    }

    /**
     * 播放真正出画面时记录当前线路，下次切回该频道直接从这里开始。
     */
    fun rememberPlayingSource() {
        val url = getVideoUrl() ?: return
        SourceMemory.remember(channelNumber, url)
    }

    @OptIn(UnstableApi::class)
    fun getMediaSource(): MediaSource? {
        if (sourceTypeList.isEmpty()) {
            return null
        }

        if (_mediaItem == null) {
            return null
        }
        val mediaItem = _mediaItem ?: return null

        if (_httpDataSource == null) {
            return null
        }
        val httpDataSource = _httpDataSource ?: return null

        return when (getSourceTypeCurrent()) {
            SourceType.HLS -> HlsMediaSource.Factory(httpDataSource)
                .setLoadErrorHandlingPolicy(VideoDataSource.errorPolicy)
                .createMediaSource(mediaItem)

            SourceType.RTSP -> if (userAgent.isEmpty()) {
                RtspMediaSource.Factory().createMediaSource(mediaItem)
            } else {
                RtspMediaSource.Factory().setUserAgent(userAgent).createMediaSource(mediaItem)
            }

            SourceType.RTMP -> {
                val rtmpDataSource = RtmpDataSource.Factory()
                ProgressiveMediaSource.Factory(rtmpDataSource)
                    .setLoadErrorHandlingPolicy(VideoDataSource.errorPolicy)
                    .createMediaSource(mediaItem)
            }

            SourceType.RTP -> null

            SourceType.DASH -> DashMediaSource.Factory(httpDataSource)
                .setLoadErrorHandlingPolicy(VideoDataSource.errorPolicy)
                .createMediaSource(mediaItem)

            SourceType.PROGRESSIVE -> ProgressiveMediaSource.Factory(httpDataSource)
                .setLoadErrorHandlingPolicy(VideoDataSource.errorPolicy)
                .createMediaSource(mediaItem)

            else -> null
        }
    }

    fun isLastVideo(): Boolean {
        return videoIndexValue == tv.uris.size - 1
    }

    /**
     * 主动切换当前频道的播放线路。
     *
     * 线路切换只改变播放地址，不改变当前频道；播放类型也需要重新探测，
     * 因为不同线路可能使用不同的协议。
     */
    fun switchVideo(offset: Int): Boolean {
        if (tv.uris.isEmpty() || offset == 0) {
            return false
        }

        val size = tv.uris.size
        val nextIndex = ((videoIndexValue + offset) % size + size) % size
        _videoIndex.value = nextIndex
        sourceTypeList = listOf(
            SourceType.UNKNOWN,
        )
        sourceTypeIndex = 0
        tv.sourceType = SourceType.UNKNOWN
        return true
    }

    fun nextVideo(): Boolean {
        if (!switchVideo(1)) {
            return false
        }

        return isLastVideo()
    }

    init {
        _videoIndex.value = max(0, min(tv.uris.size - 1, tv.videoIndex))
        // 收藏按稳定频道号判断（applyChannels 内还会按最终频道号重新设置）
        _like.value = SP.getLike(if (tv.number == -1) tv.id else tv.number)
    }
}