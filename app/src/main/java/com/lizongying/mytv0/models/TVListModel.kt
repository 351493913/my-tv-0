package com.lizongying.mytv0.models

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.lizongying.mytv0.SP

class TVListModel(private val name: String, private val groupIndex: Int) : ViewModel() {
    fun getName(): String {
        return name
    }

    // position in tvGroup. No filters
    fun getGroupIndex(): Int {
        return groupIndex
    }

    private val _tvList = MutableLiveData<List<TVModel>>()
    private val tvListValue: List<TVModel>
        get() = _tvList.value ?: emptyList()

    private val _position = MutableLiveData<Int>()
    val position: LiveData<Int>
        get() = _position
    val positionValue: Int
        get() = _position.value ?: 0

    fun setPosition(position: Int) {
        _position.value = position
    }

    private val _positionPlaying = MutableLiveData<Int>()
    val positionPlaying: LiveData<Int>
        get() = _positionPlaying
    val positionPlayingValue: Int
        get() = _positionPlaying.value ?: 0

    fun setPositionPlaying(position: Int) {
        _positionPlaying.value = position
        SP.position = position
    }

    fun setPositionPlaying() {
        setPositionPlaying(positionValue)
    }

    fun setTVListModel(tvList: List<TVModel>) {
        _tvList.value = tvList
    }

    fun addTVModel(tvModel: TVModel) {
        _tvList.value = tvListValue.toMutableList().apply {
            add(tvModel)
        }

    }

    fun removeTVModel(id: Int) {
        if (tvListValue.isEmpty()) {
            return
        }

        val index = tvListValue.indexOfFirst { it.tv.id == id }
        if (index != -1) {
            _tvList.value = tvListValue.toMutableList().apply {
                removeAt(index)
            }

        }
    }

    fun replaceTVModel(tvModel: TVModel) {
        if (_tvList.value == null) {
            _tvList.value = mutableListOf(tvModel)
            return
        }

        val index = tvListValue.indexOfFirst { it.tv.id == tvModel.tv.id }
        if (index == -1) {
            _tvList.value = tvListValue.toMutableList().apply {
                add(tvModel)
            }

        } else if (tvListValue[index] !== tvModel) {
            // 直播源刷新后是新的 TVModel 实例，这里替换掉旧的，避免收藏里还是旧数据
            _tvList.value = tvListValue.toMutableList().apply {
                set(index, tvModel)
            }
        }
    }

    /**
     * 单纯按下标读取频道，不改变菜单焦点位置。
     * 之前这里会顺带 setPosition(idx)，导致列表每次绑定/读取都会把焦点位置改掉。
     */
    fun getTVModel(idx: Int): TVModel? {
        if (idx < 0 || idx >= size()) {
            return null
        }

        return tvListValue[idx]
    }

    /**
     * 正在播放的频道，按 positionPlaying 取，而不是菜单焦点 position。
     * 菜单滚动/焦点移动只会改变 position，不应影响"当前播放的是哪个频道"。
     */
    fun getCurrent(): TVModel? {
        if (tvListValue.isEmpty()) {
            return null
        }
        val idx = positionPlayingValue
        if (idx < 0 || idx >= tvListValue.size) {
            return tvListValue[0]
        }
        return tvListValue[idx]
    }

    fun getPrev(): TVModel? {
        if (size() == 0) {
            return null
        }

        val p = (size() + positionPlayingValue - 1) % size()
        setPositionPlaying(p)
        setPosition(p)
        return tvListValue[p]
    }

    fun getNext(): TVModel? {
        if (size() == 0) {
            return null
        }

        val p = (positionPlayingValue + 1) % size()
        setPositionPlaying(p)
        setPosition(p)
        return tvListValue[p]
    }

    fun initTVList() {
        _tvList.value = mutableListOf()
    }

    init {
        _position.value = SP.position
        // 启动时"正在播放的位置"默认与恢复的列表位置一致
        _positionPlaying.value = SP.position
    }

    fun size(): Int {
        return tvListValue.size
    }
}