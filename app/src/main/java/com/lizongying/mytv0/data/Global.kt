package com.lizongying.mytv0.data

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

object Global {
    val gson = Gson()

    val typeTvList = object : TypeToken<List<TV>>() {}.type

    val typeSourceList = object : TypeToken<List<Source>>() {}.type

    val typeEPGMap = object : TypeToken<Map<String, List<EPG>>>() {}.type

    // 頻道穩定編號映射：channelKey -> 固定頻道號
    val typeChannelNumbers = object : TypeToken<Map<String, Int>>() {}.type

    // 頻道最近一次可用的直播源地址：頻道號 -> 直播源地址
    val typeStringMap = object : TypeToken<Map<String, String>>() {}.type
}