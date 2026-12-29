package com.lizongying.mytv0

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Player.DISCONTINUITY_REASON_AUTO_TRANSITION
import androidx.media3.common.Player.REPEAT_MODE_ALL
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.lizongying.mytv0.data.SourceType
import com.lizongying.mytv0.databinding.PlayerBinding
import com.lizongying.mytv0.models.TVModel
import com.lizongying.mytv0.requests.VideoDataSource


class PlayerFragment : Fragment() {
    private var _binding: PlayerBinding? = null
    private val binding get() = _binding!!

    private var player: ExoPlayer? = null

    private var tvModel: TVModel? = null
    private val aspectRatio = 16f / 9f

    private val handler = Handler(Looper.getMainLooper())
    private val delayHideVolume = 2 * 1000L

    // 直播源无响应超时时间（起播通常 1~3 秒即可见分晓，慢源实测约 4~5 秒，留一点余量）
    private val delaySourceTimeout = 10 * 1000L
    private var isPlayingNow = false

    // 出画面后持续播放这么久才算稳定，避免"起播即断流"的源反复重置重试计数形成死循环。
    // 不能设太短：直播源中途短暂缓冲（重缓冲）是正常现象，门槛过短会把能播的线路误判为断流。
    private val stablePlayDelay = 6 * 1000L

    // 当前线路是否已经撑过稳定播放计时
    private var sourceStable = false

    // 本次播放尝试是否真的出过画面
    private var hasPlayedCurrentSource = false

    // 同一线路在稳定之前"起播→真正断开"的累计次数，超过上限就放弃该线路
    private var shortPlayKey: String? = null
    private var shortPlayCount = 0
    private val maxShortPlays = 4

    // 稳定播放计时是否已经为本条线路启动（期间短暂重缓冲不重新计时，避免永远达不到稳定门槛）
    private var stableTimerStarted = false

    private val stablePlayRunnable = Runnable { checkStablePlay() }

    private fun checkStablePlay() {
        val tv = tvModel ?: return
        if (isPaused || !hasPlayedCurrentSource) {
            stableTimerStarted = false
            return
        }
        if (!isPlayingNow) {
            // 计时点正好落在一次短暂重缓冲里：稍后再检查，不因此漏记这条能播的线路
            if (player?.playbackState == Player.STATE_BUFFERING) {
                handler.postDelayed(stablePlayRunnable, 1000L)
            } else {
                stableTimerStarted = false
            }
            return
        }
        // 真正稳定出画面后，才清零失败计数并记住这条可用线路
        stableTimerStarted = false
        sourceStable = true
        shortPlayKey = null
        shortPlayCount = 0
        tv.timeoutTimes = 0
        tv.retryTimes = 0
        tv.rememberPlayingSource()
        Log.i(TAG, "${tv.tv.title} 稳定播放 ${tv.videoIndexValue + 1}/${tv.tv.uris.size}")
    }

    // 上一次已经按「同源同类型」启动过的播放请求，用于跳过重复的 play 请求
    private var lastPlayKey: String? = null

    // 正在计时的直播源（頻道 + 源索引），同一个源内部的重试不重新计时
    private var timeoutSourceKey: String? = null

    // 应用是否处于后台（onPause 之后），后台主动 stop 引发的回调不做失败判断
    private var isPaused = false

    // 本次起播开始的时间：用于区分"快速连接失败"（几百毫秒，多半是瞬时重置，值得重试）
    // 和"连接超时"（要等 4 秒以上，重试只会白白拖慢换源）
    private var playStartedAt = 0L

    private val sourceTimeoutRunnable = Runnable {
        onSourceTimeout()
    }

    private fun startSourceTimeout(tv: TVModel) {
        if (_binding == null) {
            return
        }
        val key = "${tv.tv.id}-${tv.videoIndexValue}"
        if (key == timeoutSourceKey) {
            return
        }

        timeoutSourceKey = key
        handler.removeCallbacks(sourceTimeoutRunnable)
        handler.postDelayed(sourceTimeoutRunnable, delaySourceTimeout)
    }

    private fun stopSourceTimeout() {
        timeoutSourceKey = null
        handler.removeCallbacks(sourceTimeoutRunnable)
    }

    private fun stopStablePlayTimer() {
        stableTimerStarted = false
        handler.removeCallbacks(stablePlayRunnable)
    }

    /**
     * 当前直播源超时还没有画面时，自动切换到下一个直播源
     */
    private fun onSourceTimeout() {
        timeoutSourceKey = null
        val tv = tvModel
        if (tv == null) {
            Log.e(TAG, "tvModel == null")
            return
        }

        if (isPlayingNow) {
            return
        }

        if (tv.tv.uris.isEmpty()) {
            return
        }

        Log.i(TAG, "${tv.tv.title} 直播源无响应 ${tv.videoIndexValue + 1}/${tv.tv.uris.size}")
        switchToNextSource(tv)
    }

    /**
     * 放弃当前直播源，切到当前频道的下一个线路。
     * 同一频道所有线路都试过一轮仍失败时显示错误界面。
     */
    private fun switchToNextSource(tv: TVModel) {
        // 无论后续换源还是报错，都先停掉超时/稳定计时，避免错误界面出现后计时器再次触发
        stopSourceTimeout()
        stopStablePlayTimer()
        if (tv.tv.uris.isEmpty()) {
            return
        }
        // 当前线路是最后一条可尝试的线路时，直接显示错误
        if (tv.timeoutTimes + 1 >= tv.tv.uris.size) {
            isPlayingNow = false
            lastPlayKey = null
            sourceStable = false
            hasPlayedCurrentSource = false
            shortPlayKey = null
            shortPlayCount = 0
            Log.w(TAG, "${tv.tv.title} 所有直播源均无法播放")
            tv.setErrInfo(R.string.play_error.getString())
            return
        }
        isPlayingNow = false
        lastPlayKey = null
        sourceStable = false
        hasPlayedCurrentSource = false
        shortPlayKey = null
        shortPlayCount = 0
        tv.timeoutTimes++
        tv.retryTimes = 0
        tv.nextVideo()
        Log.i(TAG, "${tv.tv.title} 切换到线路 ${tv.videoIndexValue + 1}/${tv.tv.uris.size}")
        tv.setReady(true)
    }

    /**
     * 是否属于解析类错误：同一个地址换另一种播放类型可能就能播。
     */
    private fun isParseError(error: PlaybackException): Boolean {
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> true

            else -> false
        }
    }

    /**
     * 是否属于「重试同一个地址也没用 / 重试代价太高」的错误：
     * 地址不存在、HTTP 错误、解析失败、解码失败、连接超时等，应直接换下一个源。
     *
     * 注意：仅"连接被拒绝/被重置"（ERROR_CODE_IO_NETWORK_CONNECTION_FAILED）不在此列——
     * 这种错误通常几百毫秒内就会返回，跨境源又经常瞬时抖动，先在同一条线路上重试一次再换源；
     * 连接超时本身就要等 4 秒，重试代价太高，直接换源。
     */
    private fun isFatalError(error: PlaybackException): Boolean {
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
            PlaybackException.ERROR_CODE_TIMEOUT,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED -> true

            else -> false
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = PlayerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        updatePlayer()
        (activity as MainActivity).ready(TAG)
    }

    @OptIn(UnstableApi::class)
    fun updatePlayer() {
        if (context == null) {
            Log.e(TAG, "context == null")
            return
        }

        val ctx = requireContext()

        val playerView = binding.playerView

        val renderersFactory = DefaultRenderersFactory(ctx)
        val playerMediaCodecSelector = PlayerMediaCodecSelector()
        renderersFactory.setMediaCodecSelector(playerMediaCodecSelector)
        renderersFactory.setExtensionRendererMode(
            if (SP.softDecode) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
        )

        if (player != null) {
            player?.release()
            player = null
        }

        // 直播场景缩短缓冲阈值：只要缓冲够起播即可出画面，不必等满默认的 2.5 秒 / 5 秒
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                MIN_BUFFER_MS,
                MAX_BUFFER_MS,
                BUFFER_FOR_PLAYBACK_MS,
                BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            )
            .build()

        player = ExoPlayer.Builder(ctx)
            .setRenderersFactory(renderersFactory)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(VideoDataSource.factory)
                    .setLoadErrorHandlingPolicy(VideoDataSource.errorPolicy)
            )
            .build()
        player?.repeatMode = REPEAT_MODE_ALL
        player?.playWhenReady = true
        player?.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                // 视图还没完成布局时宽高可能为 0，直接除会抛 ArithmeticException
                val width = playerView.measuredWidth
                val height = playerView.measuredHeight
                if (width <= 0 || height <= 0) {
                    return
                }
                val ratio = width.toFloat() / height
                val layoutParams = playerView.layoutParams ?: return
                if (ratio < aspectRatio) {
                    layoutParams.height = (width / aspectRatio).toInt()
                    playerView.layoutParams = layoutParams
                } else if (ratio > aspectRatio) {
                    layoutParams.width = (height * aspectRatio).toInt()
                    playerView.layoutParams = layoutParams
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                super.onIsPlayingChanged(isPlaying)

                val tv = tvModel
                if (tv == null) {
                    Log.e(TAG, "tvModel == null")
                    return
                }

                if (isPlaying) {
                    isPlayingNow = true
                    hasPlayedCurrentSource = true
                    stopSourceTimeout()
                    tv.confirmSourceType()
                    tv.confirmVideoIndex()
                    tv.setErrInfo("")
                    // 不在这里清零失败计数：等稳定播放一段时间后再清零并记住该线路，
                    // 这样"起播 0.7 秒又断流"的坏源不会被无限重置计数。
                    // 短暂重缓冲恢复后不重新从头计时，避免频繁缓冲的可用线路永远达不到稳定门槛。
                    if (!sourceStable && !stableTimerStarted) {
                        stableTimerStarted = true
                        handler.removeCallbacks(stablePlayRunnable)
                        handler.postDelayed(stablePlayRunnable, stablePlayDelay)
                    }
                } else {
                    isPlayingNow = false
                    if (isPaused) {
                        // 应用切到后台主动 stop 引发的回调，不做任何失败判断
                        stopStablePlayTimer()
                        return
                    }
                    val current = player
                    val playbackState = current?.playbackState
                    // 播放中重新缓冲（下溢 / 网络短暂抖动）不是断流：
                    // 不计短播、不换源，交给超时检测兜底；恢复后 onIsPlayingChanged(true) 会重新计时
                    if (playbackState == Player.STATE_BUFFERING) {
                        if (hasPlayedCurrentSource) {
                            Log.i(
                                TAG,
                                "${tv.tv.title} 缓冲中 ${tv.videoIndexValue + 1}/${tv.tv.uris.size}"
                            )
                        }
                        startSourceTimeout(tv)
                        return
                    }
                    // 已就绪但被系统临时抑制（如音频焦点被抢占），不是源的问题，不换源也不计时
                    if (playbackState == Player.STATE_READY) {
                        Log.i(TAG, "${tv.tv.title} 播放被抑制")
                        return
                    }
                    // 因播放错误导致的停止，统一由 onPlayerError 处理，避免重复计数/重复换源
                    if (current?.playerError != null) {
                        Log.i(TAG, "${tv.tv.title} 播放出错停止，交由错误处理")
                        return
                    }
                    if (hasPlayedCurrentSource && !sourceStable) {
                        // 本次确实出过画面但没撑过稳定计时就真正断开，累计短播次数
                        val key = sourceKey(tv)
                        if (shortPlayKey == key) {
                            shortPlayCount++
                        } else {
                            shortPlayKey = key
                            shortPlayCount = 1
                        }
                        if (shortPlayCount >= maxShortPlays) {
                            Log.w(
                                TAG,
                                "${tv.tv.title} 线路反复起播即断流 " +
                                        "${tv.videoIndexValue + 1}/${tv.tv.uris.size} " +
                                        "第 $shortPlayCount 次，放弃该线路"
                            )
                            switchToNextSource(tv)
                            return
                        }
                        // 先在同一条线路上重试，不急着换源（缓存/网络抖动恢复后往往还能继续播）。
                        // 不占用 retryTimes：那是给 onPlayerError 的瞬时错误重试用的，两者互不干扰
                        Log.i(
                            TAG,
                            "${tv.tv.title} 起播后断流，重试当前线路 " +
                                    "${tv.videoIndexValue + 1}/${tv.tv.uris.size} " +
                                    "第 $shortPlayCount 次"
                        )
                        lastPlayKey = null
                        tv.setReady(true)
                        return
                    }
                    Log.i(TAG, "${tv.tv.title} 播放停止")
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                if (reason == DISCONTINUITY_REASON_AUTO_TRANSITION) {
                    (activity as MainActivity).onPlayEnd()
                }
                super.onPositionDiscontinuity(oldPosition, newPosition, reason)
            }

            override fun onPlayerError(error: PlaybackException) {
                super.onPlayerError(error)

                // 后台被 onPause 主动 stop 后不再处理错误，避免在后台继续换源/起播
                if (isPaused) {
                    return
                }

                // 这里不取消超时检测：错误发生在起播阶段时，超时检测兜底切换下一个源
                val tv = tvModel
                if (tv == null) {
                    Log.e(TAG, "tvModel == null")
                    return
                }

                Log.w(
                    TAG,
                    "${tv.tv.title} 播放失败 ${error.errorCodeName}(${error.errorCode}) " +
                            "${tv.getSourceTypeCurrent()} ${tv.videoIndexValue + 1}/${tv.tv.uris.size} " +
                            "${tv.getVideoUrl()} : ${error.message}"
                )

                val maxRetry = minOf(tv.retryMaxTimes, tv.getSourceTypeCount())

                // 解析类错误（多见于把裸 TS 的 HTTP 网关地址当 HLS 解析）：
                // 同一个地址先换下一种播放类型再试，别急着判死换源
                if (isParseError(error) && tv.tryNextSourceType()) {
                    Log.i(
                        TAG,
                        "${tv.tv.title} 解析失败，同地址改试 ${tv.getSourceTypeCurrent()} " +
                                "${tv.videoIndexValue + 1}/${tv.tv.uris.size}"
                    )
                    lastPlayKey = null
                    tv.setReady(true)
                    return
                }

                if (isFatalError(error)) {
                    // 地址失效、HTTP 错误、解析失败、解码失败等确定性坏源：重试同一地址毫无意义，直接换源
                    switchToNextSource(tv)
                    return
                }

                // 连接失败可能是瞬时抖动：但只有"快速失败"（< 3 秒，连接被拒绝/被重置）
                // 才值得在同一条线路上重试一次；慢速失败多半是连接超时，直接换源更快
                val quickFailure = android.os.SystemClock.elapsedRealtime() - playStartedAt < 3000L
                if (quickFailure && tv.retryTimes < maxRetry) {
                    // 每次失败都算一次尝试，避免单个源无限重试
                    if (tv.getSourceTypeDefault() == SourceType.UNKNOWN) {
                        tv.nextSourceType()
                    }
                    tv.retryTimes++
                    Log.i(
                        TAG,
                        "retry ${tv.videoIndexValue} ${tv.getSourceTypeCurrent()} ${tv.retryTimes}/$maxRetry"
                    )
                    // 这是明确的重试请求，允许重建同一线路的 MediaSource
                    lastPlayKey = null
                    tv.setReady(true)
                } else {
                    // 当前源重试次数用完，换下一个直播源
                    switchToNextSource(tv)
                }
            }
        })

        playerView.player = player
        tvModel?.let {
            play(it)
        }
    }

    private fun sourceKey(tvModel: TVModel): String {
        return "${tvModel.tv.id}-${tvModel.videoIndexValue}-${tvModel.getSourceTypeCurrent()}"
    }

    /**
     * 播放器当前正在播放的频道模型（切换线路/信息展示都应以它为准）。
     */
    fun currentTVModel(): TVModel? {
        return tvModel
    }

    /**
     * 是否正在播放同一个频道、同一条线路、同一种播放类型。
     * 用于跳过重复的 setReady 请求，避免反复重建 MediaSource/MediaCodec 与 Fragment 事务。
     */
    fun isSameSourcePlaying(tvModel: TVModel): Boolean {
        val current = player ?: return false
        if (this.tvModel !== tvModel) {
            return false
        }
        if (sourceKey(tvModel) != lastPlayKey) {
            return false
        }
        return current.playbackState != Player.STATE_IDLE &&
                current.playbackState != Player.STATE_ENDED
    }

    @OptIn(UnstableApi::class)
    fun play(tvModel: TVModel) {
        // 同一频道、同一线路、同一播放类型已经在播放/缓冲时，重复的 setReady 不再重建 MediaSource
        if (isSameSourcePlaying(tvModel)) {
            Log.i(TAG, "${tvModel.tv.title} 已在播放，忽略重复请求")
            return
        }

        this.tvModel = tvModel
        stopSourceTimeout()
        stopStablePlayTimer()
        if (_binding == null) {
            return
        }

        val current = player ?: return
        if (tvModel.getVideoUrl() == null) {
            tvModel.setErrInfo(R.string.play_error.getString())
            return
        }

        isPlayingNow = false
        sourceStable = false
        hasPlayedCurrentSource = false
        playStartedAt = android.os.SystemClock.elapsedRealtime()
        var prepared = false

        while (true) {
            val last = tvModel.isLastVideo()
            val mediaItem = tvModel.getMediaItem()
            if (mediaItem == null) {
                if (last) {
                    tvModel.setErrInfo(R.string.play_error.getString())
                    return
                }
                tvModel.nextVideo()
                continue
            }
            val mediaSource = tvModel.getMediaSource()
            if (mediaSource != null) {
                current.setMediaSource(mediaSource)
            } else {
                current.setMediaItem(mediaItem)
            }
            current.prepare()
            prepared = true
            break
        }

        // 开始计时，超时还没画面就自动切换下一个直播源
        if (prepared) {
            lastPlayKey = sourceKey(tvModel)
            startSourceTimeout(tvModel)
        }
    }

    /**
     * 主动切换当前频道的直播线路。
     *
     * 线路切换需要停止旧源、重新构造 MediaSource 并立即播放，避免只更新索引
     * 却继续播放旧的 MediaItem。
     */
    fun switchVideo(offset: Int): Boolean {
        val tv = tvModel ?: return false
        if (player == null) {
            return false
        }
        if (!tv.switchVideo(offset)) {
            return false
        }

        stopSourceTimeout()
        stopStablePlayTimer()
        lastPlayKey = null
        sourceStable = false
        hasPlayedCurrentSource = false
        shortPlayKey = null
        shortPlayCount = 0
        isPlayingNow = false
        player?.stop()
        tv.retryTimes = 0
        tv.timeoutTimes = 0
        tv.setErrInfo("")
        tv.setReady(true)
        return true
    }

    @OptIn(UnstableApi::class)
    class PlayerMediaCodecSelector : MediaCodecSelector {
        override fun getDecoderInfos(
            mimeType: String,
            requiresSecureDecoder: Boolean,
            requiresTunnelingDecoder: Boolean
        ): MutableList<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> {
            val infos = MediaCodecUtil.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder
            )
            if (mimeType == MimeTypes.VIDEO_H265 && !requiresSecureDecoder && !requiresTunnelingDecoder) {
                if (infos.isNotEmpty()) {
                    val infosNew = infos.find { it.name == "c2.android.hevc.decoder" }
                        ?.let { mutableListOf(it) }
                    if (infosNew != null) {
                        return infosNew
                    }
                }
            }
            return infos
        }
    }

    fun showVolume(visibility: Int) {
        val b = _binding ?: return
        b.icon.visibility = visibility
        b.volume.visibility = visibility
        hideVolume()
    }

    fun setVolumeMax(volume: Int) {
        _binding?.let {
            it.volume.max = volume
        }
    }

    fun setVolume(progress: Int, volume: Boolean = false) {
        val b = _binding ?: return
        val context = context ?: return
        b.volume.progress = progress
        b.icon.setImageDrawable(
            ContextCompat.getDrawable(
                context,
                if (volume) {
                    if (progress > 0) R.drawable.volume_up_24px else R.drawable.volume_off_24px
                } else {
                    R.drawable.light_mode_24px
                }
            )
        )
    }

    fun hideVolume() {
        handler.removeCallbacks(hideVolumeRunnable)
        handler.postDelayed(hideVolumeRunnable, delayHideVolume)
    }

    fun hideVolumeNow() {
        handler.removeCallbacks(hideVolumeRunnable)
        handler.postDelayed(hideVolumeRunnable, 0)
    }

    private val hideVolumeRunnable = Runnable {
        val b = _binding ?: return@Runnable
        b.icon.visibility = View.GONE
        b.volume.visibility = View.GONE
    }

    override fun onResume() {
        super.onResume()
        isPaused = false
        if (player?.isPlaying == false) {
            player?.prepare()
            player?.play()
            isPlayingNow = false
            lastPlayKey = null
            tvModel?.let { startSourceTimeout(it) }
        }
    }

    override fun onPause() {
        super.onPause()
        isPaused = true
        // 后台不再做超时切换
        stopSourceTimeout()
        stopStablePlayTimer()
        if (player?.isPlaying == true) {
            player?.stop()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopSourceTimeout()
        stopStablePlayTimer()
        player?.release()
        player = null
    }

    override fun onDestroyView() {
        super.onDestroyView()
        stopSourceTimeout()
        stopStablePlayTimer()
        handler.removeCallbacks(hideVolumeRunnable)
        _binding = null
    }

    companion object {
        private const val TAG = "PlayerFragment"

        // 直播缓冲阈值（毫秒）：起播只需要很少的缓冲，避免默认值带来的额外等待
        private const val MIN_BUFFER_MS = 1500
        private const val MAX_BUFFER_MS = 8000
        private const val BUFFER_FOR_PLAYBACK_MS = 800
        private const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 1200
    }
}