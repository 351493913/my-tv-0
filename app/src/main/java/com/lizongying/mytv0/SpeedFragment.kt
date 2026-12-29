package com.lizongying.mytv0

import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.marginEnd
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.lizongying.mytv0.databinding.SpeedBinding
import com.lizongying.mytv0.requests.NetworkSpeed
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 右上角显示当前频道号和视频流的实时下载速度
 */
class SpeedFragment : Fragment() {
    private var _binding: SpeedBinding? = null
    private val binding get() = _binding!!

    private lateinit var viewModel: MainViewModel

    private val interval: Long = 1000

    private var job: Job? = null

    private var lastBytes = 0L
    private var lastTime = 0L

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = SpeedBinding.inflate(inflater, container, false)

        val application = requireActivity().applicationContext as MyTVApplication

        for (textView in listOf(binding.channel, binding.speed)) {
            val layoutParams = textView.layoutParams as ViewGroup.MarginLayoutParams
            layoutParams.topMargin = application.px2Px(layoutParams.topMargin)
            layoutParams.marginEnd = application.px2Px(layoutParams.marginEnd)
            textView.layoutParams = layoutParams
            textView.textSize = application.px2PxFont(textView.textSize)
        }

        binding.main.layoutParams.width = application.shouldWidthPx()
        binding.main.layoutParams.height = application.shouldHeightPx()

        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewModel = ViewModelProvider(requireActivity())[MainViewModel::class.java]
        start()
    }

    private fun start() {
        job?.cancel()
        lastTime = 0L
        lastBytes = NetworkSpeed.snapshot()
        job = viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                val bytes = NetworkSpeed.snapshot()
                val now = SystemClock.elapsedRealtime()

                var speed = 0L
                if (lastTime > 0L) {
                    val cost = now - lastTime
                    if (cost > 0) {
                        speed = (bytes - lastBytes) * 1000 / cost
                    }
                }

                lastBytes = bytes
                lastTime = now

                if (_binding != null) {
                    binding.speed.text = NetworkSpeed.format(speed)
                    updateChannel()
                }

                delay(interval)
            }
        }
    }

    /**
     * 右上角常驻显示当前频道号
     */
    private fun updateChannel() {
        // 以正在播放的频道为准：菜单里移动焦点/浏览其它分组不应改变右上角显示的频道号
        val tv = viewModel.groupModel.getCurrent()?.tv
        binding.channel.text = if (tv == null) {
            ""
        } else {
            getString(
                R.string.channel_number,
                if (tv.number == -1) tv.id + 1 else tv.number
            )
        }
    }

    override fun onResume() {
        super.onResume()
        if (view?.visibility == View.VISIBLE) {
            start()
        }
    }

    override fun onPause() {
        super.onPause()
        job?.cancel()
        job = null
    }

    override fun onDestroyView() {
        super.onDestroyView()
        job?.cancel()
        job = null
        _binding = null
    }
}
