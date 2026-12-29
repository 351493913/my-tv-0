package com.lizongying.mytv0.models

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.lizongying.mytv0.SP

class TVGroupModel : ViewModel() {
    var version = 0
    var isInLikeMode = false

    private val _tvGroup = MutableLiveData<List<TVListModel>>()
    val tvGroup: LiveData<List<TVListModel>>
        get() = _tvGroup
    val tvGroupValue: List<TVListModel>
        get() = _tvGroup.value ?: emptyList()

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
        get() = _positionPlaying.value ?: DEFAULT_POSITION_PLAYING

    fun setPositionPlaying(position: Int) {
        _positionPlaying.value = position
        SP.positionGroup = position
    }

    fun setPositionPlaying() {
        setPositionPlaying(positionValue)
    }

    private val _change = MutableLiveData<Int>()
    val change: LiveData<Int>
        get() = _change

    fun setChange() {
        _change.value = version
        version++
    }

    fun addTVListModel(listTVModel: TVListModel) {
        _tvGroup.value = tvGroupValue.toMutableList().apply {
            add(listTVModel)
        }
    }

    fun getTVListModel(idx: Int): TVListModel? {
        if (idx < 0 || idx >= size()) {
            return null
        }

        if (SP.showAllChannels) {
            return tvGroupValue[idx]
        }

        return tvGroupValue.filterIndexed { index, _ -> index != 1 }[idx]
    }

    private fun getTVListModelNotFilter(idx: Int): TVListModel? {
        if (idx < 0 || idx >= tvGroupValue.size) {
            return null
        }

        return tvGroupValue[idx]
    }

    fun getCurrent(): TVModel? {

        // No item
        if (tvGroupValue.size < 3 || tvGroupValue[1].size() == 0) {
            return null
        }

        // 以"正在播放的分组"为准，菜单里焦点移动/分组浏览不能改变当前播放的频道
        val playingList = getTVListModelNotFilter(positionPlayingValue)
        return playingList?.getCurrent() ?: getCurrentList()?.getCurrent()
    }

    private fun playingListOrNull(): TVListModel? {
        val list = getTVListModelNotFilter(positionPlayingValue)
            ?: return null
        return if (list.size() > 0) list else null
    }

    /**
     * 把菜单焦点（分组位置 + 组内位置）重新对齐到正在播放的频道。
     * 换台后调用，保证菜单里高亮的始终就是当前播放的频道。
     */
    fun focusPlaying() {
        val group = positionPlayingValue
        if (group >= 0 && group < tvGroupValue.size) {
            setPosition(group)
        }
        getPlayingList()?.let {
            val pos = it.positionPlayingValue
            if (pos >= 0 && pos < it.size()) {
                it.setPosition(pos)
            }
        }
    }

    /**
     * 正在播放的频道所在的分组列表。
     * 菜单里浏览其它分组只会改变 positionValue，不应影响播放所在分组。
     */
    fun getPlayingList(): TVListModel? {
        return getTVListModelNotFilter(positionPlayingValue)
            ?: getCurrentList()
    }

    fun getCurrentList(): TVListModel? {
        return getTVListModelNotFilter(positionValue)
    }

    fun getFavoritesList(): TVListModel? {
        return getTVListModelNotFilter(0)
    }

    fun getAllList(): TVListModel? {
        return getTVListModelNotFilter(1)
    }

    // get & set
    // keep: In the current list loop
    fun getPrev(keep: Boolean = false): TVModel? {
        // No item
        if (tvGroupValue.size < 3 || tvGroupValue[1].size() == 0) {
            return null
        }

        var tvListModel = playingListOrNull() ?: getCurrentList() ?: return null

        if (keep) {
            return tvListModel.getPrev()
        }

        // Prev tvListModel
        if (tvListModel.positionPlayingValue == 0) {
            var p = (tvGroupValue.size + positionPlayingValue - 1) % tvGroupValue.size
            if (p == 1 || p == 0) {
                // 最後一組
                p = (tvGroupValue.size - 1) % tvGroupValue.size
            }
            setPositionPlaying(p)
            setPosition(p)

//            Log.i(TAG, "group positionPlaying $p/${tvGroupValue.size - 1}")
            tvListModel = getTVListModelNotFilter(p) ?: return null
            val last = tvListModel.size() - 1
            if (last < 0) {
                return null
            }
            // 跨组切换时必须同步设置目标列表的焦点位置与播放位置，
            // 不能依赖 getTVModel 的副作用（读取频道不应修改位置）
            tvListModel.setPosition(last)
            tvListModel.setPositionPlaying(last)
            return tvListModel.getTVModel(last)
        }

        return tvListModel.getPrev()
    }

    // get & set
    fun getNext(keep: Boolean = false): TVModel? {
        // No item
        if (tvGroupValue.size < 3 || tvGroupValue[1].size() == 0) {
            return null
        }

        var tvListModel = playingListOrNull() ?: getCurrentList() ?: return null

        if (keep) {
            return tvListModel.getNext()
        }

        // Next tvListModel
        if (tvListModel.positionPlayingValue == tvListModel.size() - 1) {
            var p = (positionPlayingValue + 1) % tvGroupValue.size
            if (p == 0) {
                // 第一組
                p = 2
            }
            setPositionPlaying(p)
            setPosition(p)

//            Log.i(TAG, "group positionPlaying $p/${tvGroupValue.size - 1}")
            tvListModel = getTVListModelNotFilter(p) ?: return null
            if (tvListModel.size() <= 0) {
                return null
            }
            // 跨组切换时必须同步设置目标列表的焦点位置与播放位置，
            // 不能依赖 getTVModel 的副作用（读取频道不应修改位置）
            tvListModel.setPosition(0)
            tvListModel.setPositionPlaying(0)
            return tvListModel.getTVModel(0)
        }

        return tvListModel.getNext()
    }

    fun defaultPosition(): Int {
        // 1 全部
        // 2 第一組
        return if (tvGroupValue.size > 2) 2 else 1
    }

    fun initTVGroup() {
        if (tvGroupValue.size < 2) {
            return
        }
        _tvGroup.value = mutableListOf(
            tvGroupValue[0],
            tvGroupValue[1]
        )
        tvGroupValue[1].initTVList()
    }

    fun initPosition() {
        setPosition(defaultPosition())
        setPositionPlaying()
    }

    init {
        setPosition(SP.positionGroup)
        setPositionPlaying()
        isInLikeMode = SP.defaultLike && positionValue == 0
    }

    fun size(): Int {
        if (SP.showAllChannels) {
            return tvGroupValue.size
        }

        return tvGroupValue.size - 1
    }

    companion object {
        const val DEFAULT_POSITION_PLAYING = -1
    }
}