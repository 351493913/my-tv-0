package com.lizongying.mytv0

import MainViewModel
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.marginEnd
import androidx.core.view.marginTop
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.lizongying.mytv0.databinding.ChannelBinding
import com.lizongying.mytv0.models.TVModel

class ChannelFragment : Fragment() {
    private var _binding: ChannelBinding? = null
    private val binding get() = _binding!!

    private val handler = Handler(Looper.getMainLooper())
    private val delay: Long = 5000
    private var channel = 0
    private var channelCount = 0

    private lateinit var viewModel: MainViewModel

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = ChannelBinding.inflate(inflater, container, false)
        binding.root.visibility = View.GONE

        val application = requireActivity().applicationContext as MyTVApplication

        binding.channel.layoutParams.width = application.px2Px(binding.channel.layoutParams.width)
        binding.channel.layoutParams.height = application.px2Px(binding.channel.layoutParams.height)

        val layoutParams = binding.channel.layoutParams as ViewGroup.MarginLayoutParams
        layoutParams.topMargin = application.px2Px(binding.channel.marginTop)
        layoutParams.marginEnd = application.px2Px(binding.channel.marginEnd)
        binding.channel.layoutParams = layoutParams

        binding.content.textSize = application.px2PxFont(binding.content.textSize)
        binding.time.textSize = application.px2PxFont(binding.time.textSize)

        binding.main.layoutParams.width = application.shouldWidthPx()
        binding.main.layoutParams.height = application.shouldHeightPx()

        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val context = requireActivity()
        viewModel = ViewModelProvider(context)[MainViewModel::class.java]
    }

    fun show(tvModel: TVModel) {
        val tv = tvModel.tv
        Log.i(TAG, "show $tv")
        handler.removeCallbacks(hideRunnable)
        handler.removeCallbacks(playRunnable)
        if (_binding != null) {
            binding.content.text =
                if (tv.number == -1) (tv.id.plus(1)).toString() else tv.number.toString()
        }
        view?.visibility = View.VISIBLE
        channel = 0
        channelCount = 0
        handler.postDelayed(hideRunnable, delay)
    }

    fun show(channel: Int) {
        Log.i(TAG, "input $channel ${this.channel}")
        val b = _binding ?: return
        val tv = viewModel.groupModel.getCurrent()?.tv ?: return
        val currentNumber = if (tv.number == -1) tv.id + 1 else tv.number
        if (currentNumber > 10 && currentNumber == this.channel) {
            this.channel = 0
            channelCount = 0
        }
        if (channelCount > 2) {
            return
        }
        if (channel < 0) {
            return
        }
        channelCount++
        val next = "${this.channel}$channel"
        this.channel = next.toIntOrNull() ?: 0
        handler.removeCallbacks(hideRunnable)
        handler.removeCallbacks(playRunnable)
        Log.d(TAG, "channelCount $channelCount")
        b.content.text = "${this.channel}"
        view?.visibility = View.VISIBLE
        if (channelCount < 3) {
            handler.postDelayed(playRunnable, delay)
        } else {
            playNow()
        }
    }

    fun playNow() {
        handler.postDelayed(playRunnable, 0)
    }

    override fun onResume() {
        super.onResume()
        if (view?.visibility == View.VISIBLE) {
            handler.postDelayed(hideRunnable, delay)
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(hideRunnable)
        handler.removeCallbacks(playRunnable)
    }

    private val hideRunnable = Runnable {
        _binding?.content?.text = BLANK
        view?.visibility = View.GONE
    }

    fun hideSelf() {
        channel = 0
        channelCount = 0
        handler.postDelayed(hideRunnable, 0)
    }

    private val playRunnable = Runnable {
        val activity = activity as? MainActivity ?: return@Runnable
        val number = channel
        // 频道号是稳定编号，优先按频道号查找；找不到时（如全部频道旧逻辑）按列表下标回退
        val target = viewModel.listModel.firstOrNull { it.tv.number == number }
        val played = if (target != null) {
            activity.play(target.tv.id)
        } else {
            activity.play(number - 1)
        }
        if (played) {
            channel = 0
            channelCount = 0
            handler.postDelayed(hideRunnable, delay)
        } else {
            hideSelf()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        handler.removeCallbacks(hideRunnable)
        handler.removeCallbacks(playRunnable)
        _binding = null
    }

    companion object {
        private const val TAG = "ChannelFragment"
        private const val BLANK = ""
    }
}