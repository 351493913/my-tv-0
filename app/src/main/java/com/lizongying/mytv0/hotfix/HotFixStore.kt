package com.lizongying.mytv0.hotfix

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/**
 * 热更新状态与补丁元数据。使用独立的 SharedPreferences，在 Application 初始化之前也能使用。
 * 所有写入都使用 commit，确保进程退出前已经落盘。
 */
object HotFixStore {
    private const val PREFS_NAME = "hotfix_state"
    private const val KEY_ACTIVE_ID = "active_id"
    private const val KEY_ACTIVE_VERSION = "active_version"
    private const val KEY_ACTIVE_MD5 = "active_md5"
    private const val KEY_ACTIVE_DEX = "active_dex"
    private const val KEY_ACTIVE_BASE = "active_base"
    private const val KEY_LOADED_ID = "loaded_id"
    private const val KEY_PENDING_ID = "pending_id"
    private const val KEY_CONFIRMED_ID = "confirmed_id"
    private const val KEY_BAD_ID = "bad_id"
    private const val KEY_BAD_BASE = "bad_base"

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun hotfixRoot(context: Context): File = File(context.filesDir, "hotfix")

    fun patchDir(context: Context, id: String): File = File(hotfixRoot(context), id)

    fun activeId(context: Context): String =
        prefs(context).getString(KEY_ACTIVE_ID, "") ?: ""

    fun activeVersion(context: Context): String =
        prefs(context).getString(KEY_ACTIVE_VERSION, "") ?: ""

    fun activeMd5(context: Context): String =
        prefs(context).getString(KEY_ACTIVE_MD5, "") ?: ""

    fun activeBase(context: Context): String =
        prefs(context).getString(KEY_ACTIVE_BASE, "") ?: ""

    fun activeDexNames(context: Context): List<String> =
        (prefs(context).getString(KEY_ACTIVE_DEX, "") ?: "")
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    fun setActive(
        context: Context,
        id: String,
        version: String,
        md5: String,
        dexNames: List<String>,
        baseVersionCode: Long
    ) {
        prefs(context).edit()
            .putString(KEY_ACTIVE_ID, id)
            .putString(KEY_ACTIVE_VERSION, version)
            .putString(KEY_ACTIVE_MD5, md5)
            .putString(KEY_ACTIVE_DEX, dexNames.joinToString(","))
            .putString(KEY_ACTIVE_BASE, baseVersionCode.toString())
            .commit()
    }

    fun clearActive(context: Context) {
        prefs(context).edit()
            .remove(KEY_ACTIVE_ID)
            .remove(KEY_ACTIVE_VERSION)
            .remove(KEY_ACTIVE_MD5)
            .remove(KEY_ACTIVE_DEX)
            .remove(KEY_ACTIVE_BASE)
            .commit()
    }

    fun loadedId(context: Context): String =
        prefs(context).getString(KEY_LOADED_ID, "") ?: ""

    fun setLoadedId(context: Context, id: String) {
        prefs(context).edit().putString(KEY_LOADED_ID, id).commit()
    }

    fun pendingId(context: Context): String =
        prefs(context).getString(KEY_PENDING_ID, "") ?: ""

    fun setPendingId(context: Context, id: String) {
        prefs(context).edit().putString(KEY_PENDING_ID, id).commit()
    }

    fun confirmedId(context: Context): String =
        prefs(context).getString(KEY_CONFIRMED_ID, "") ?: ""

    fun setConfirmedId(context: Context, id: String) {
        prefs(context).edit().putString(KEY_CONFIRMED_ID, id).commit()
    }

    fun badId(context: Context): String =
        prefs(context).getString(KEY_BAD_ID, "") ?: ""

    fun setBadId(context: Context, id: String, baseVersionCode: Long) {
        prefs(context).edit()
            .putString(KEY_BAD_ID, id)
            .putString(KEY_BAD_BASE, baseVersionCode.toString())
            .commit()
    }

    fun badBase(context: Context): String =
        prefs(context).getString(KEY_BAD_BASE, "") ?: ""

    fun clearBad(context: Context) {
        prefs(context).edit().remove(KEY_BAD_ID).remove(KEY_BAD_BASE).commit()
    }
}
