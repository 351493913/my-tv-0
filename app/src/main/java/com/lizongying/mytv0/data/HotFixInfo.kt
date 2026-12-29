package com.lizongying.mytv0.data

/**
 * version.json 中的热更新描述
 */
data class HotFixInfo(
    val id: String? = null,
    val version: String? = null,
    val url: String? = null,
    val md5: String? = null,
    val size: Long? = null,
    val base_version_code: Int? = null,
    val hotfix: HotFixInfo? = null,
)
