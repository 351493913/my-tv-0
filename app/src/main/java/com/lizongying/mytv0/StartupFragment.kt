package com.lizongying.mytv0

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.marginTop
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.lizongying.mytv0.data.StartupStatus
import com.lizongying.mytv0.databinding.StartupBinding

/**
 * 启动时获取最新直播源的等待界面，显示当前状态和进度
 */
class StartupFragment : Fragment() {
    private var _binding: StartupBinding? = null
    private val binding get() = _binding!!

    private val handler = Handler(Looper.getMainLooper())
    private val delayHide = 400L

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = StartupBinding.inflate(inflater, container, false)

        val application = requireActivity().applicationContext as MyTVApplication

        binding.panel.layoutParams.width = application.px2Px(binding.panel.layoutParams.width)

        val layoutParamsStatus = binding.status.layoutParams as ViewGroup.MarginLayoutParams
        layoutParamsStatus.topMargin = application.px2Px(binding.status.marginTop)
        binding.status.layoutParams = layoutParamsStatus

        val layoutParamsBar = binding.bar.layoutParams as ViewGroup.MarginLayoutParams
        layoutParamsBar.topMargin = application.px2Px(binding.bar.marginTop)
        layoutParamsBar.height = application.px2Px(layoutParamsBar.height)
        binding.bar.layoutParams = layoutParamsBar

        val layoutParamsDetail = binding.detail.layoutParams as ViewGroup.MarginLayoutParams
        layoutParamsDetail.topMargin = application.px2Px(binding.detail.marginTop)
        binding.detail.layoutParams = layoutParamsDetail

        binding.title.textSize = application.px2PxFont(binding.title.textSize)
        binding.status.textSize = application.px2PxFont(binding.status.textSize)
        binding.detail.textSize = application.px2PxFont(binding.detail.textSize)

        binding.main.layoutParams.width = application.shouldWidthPx()
        binding.main.layoutParams.height = application.shouldHeightPx()

        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val viewModel = ViewModelProvider(requireActivity())[MainViewModel::class.java]

        viewModel.startupState.observe(viewLifecycleOwner) { state ->
            if (state == null || _binding == null) {
                return@observe
            }

            binding.bar.progress = state.progress
            binding.status.text = when (state.status) {
                StartupStatus.PREPARING -> getString(R.string.startup_preparing)
                StartupStatus.FETCHING -> getString(R.string.startup_fetching)

                StartupStatus.PARSING -> getString(R.string.startup_parsing)
                StartupStatus.SUCCESS -> getString(R.string.startup_success, state.channelCount)
                StartupStatus.SKIPPED -> getString(R.string.startup_skipped)
                StartupStatus.FAILED -> if (state.channelCount > 0) {
                    getString(R.string.startup_failed_cached, state.channelCount)
                } else {
                    getString(R.string.startup_failed_empty)
                }
            }
            binding.detail.text = ""

            if (state.finished) {
                handler.removeCallbacks(hideRunnable)
                handler.postDelayed(hideRunnable, delayHide)
            }
        }
    }

    private val hideRunnable = Runnable {
        (activity as? MainActivity)?.onStartupFinished()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        handler.removeCallbacks(hideRunnable)
        _binding = null
    }
}
