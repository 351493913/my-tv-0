package com.lizongying.mytv0.hotfix

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.lizongying.mytv0.Utils
import com.lizongying.mytv0.data.HotFixInfo
import com.lizongying.mytv0.requests.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** 启动时加载已安装补丁，并在每次启动后台检查新补丁。 */
object HotFixManager {
    private const val TAG = "HotFixManager"
    private const val VERSION_URL = "https://raw.githubusercontent.com/351493913/my-tv-0/main/version.json"
    private const val PATCH_FILE = "patch.zip"
    private const val MANIFEST_FILE = ".complete"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun initialize(context: Context) {
        val appContext = context.applicationContext
        loadActive(appContext)
        scope.launch { checkAndDownload(appContext) }
    }

    fun checkNow(context: Context) {
        val appContext = context.applicationContext
        scope.launch { checkAndDownload(appContext) }
    }

    private fun loadActive(context: Context) {
        val id = HotFixStore.activeId(context)
        if (id.isEmpty() || id == HotFixStore.badId(context)) return
        val names = HotFixStore.activeDexNames(context)
        val dir = HotFixStore.patchDir(context, id)
        val files = names.map { File(dir, it) }
        if (files.isEmpty() || files.any { !it.isFile || it.length() == 0L }) {
            Log.w(TAG, "active patch is incomplete: $id")
            return
        }
        try {
            if (DexInjector.inject(context.classLoader, files, File(dir, "optimized"))) {
                HotFixStore.setLoadedId(context, id)
                Log.i(TAG, "loaded patch $id")
            } else {
                HotFixStore.setBadId(context, id, HotFixStore.activeBase(context).toLongOrNull() ?: 0L)
                HotFixStore.clearActive(context)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "load patch failed: $id", t)
            HotFixStore.setBadId(context, id, HotFixStore.activeBase(context).toLongOrNull() ?: 0L)
            HotFixStore.clearActive(context)
        }
    }

    private fun checkAndDownload(context: Context) {
        try {
            val body = fetchText(VERSION_URL) ?: return
            val rootInfo = Gson().fromJson(body, HotFixInfo::class.java) ?: return
            val info = rootInfo.hotfix ?: rootInfo
            val id = info.id?.trim().orEmpty()
            val url = info.url?.trim().orEmpty()
            val md5 = info.md5?.trim()?.lowercase().orEmpty()
            if (id.isEmpty() || url.isEmpty() || md5.length != 32) return
            if (id == HotFixStore.badId(context)) return
            if (id == HotFixStore.activeId(context) || id == HotFixStore.loadedId(context)) return
            val base = info.base_version_code?.toLong() ?: 0L
            if (base != 0L && base != appVersionCode(context)) {
                Log.w(TAG, "patch $id targets base $base, current=${appVersionCode(context)}")
                return
            }
            val root = HotFixStore.hotfixRoot(context)
            root.mkdirs()
            val workDir = File(root, "$id.tmp")
            deleteRecursively(workDir)
            workDir.mkdirs()
            val archive = File(workDir, PATCH_FILE)
            if (!download(url, archive)) {
                deleteRecursively(workDir)
                return
            }
            if (md5(archive) != md5) {
                Log.e(TAG, "patch md5 mismatch: $id")
                deleteRecursively(workDir)
                HotFixStore.setBadId(context, id, base)
                return
            }
            val dexNames = extractDex(archive, workDir)
            if (dexNames.isEmpty()) {
                Log.e(TAG, "patch has no dex: $id")
                deleteRecursively(workDir)
                HotFixStore.setBadId(context, id, base)
                return
            }
            File(workDir, MANIFEST_FILE).writeText("$id\n$md5\n")
            val finalDir = HotFixStore.patchDir(context, id)
            deleteRecursively(finalDir)
            if (!workDir.renameTo(finalDir)) {
                Log.e(TAG, "cannot commit patch: $id")
                deleteRecursively(workDir)
                return
            }
            HotFixStore.setActive(context, id, info.version ?: id, md5, dexNames, base)
            HotFixStore.clearBad(context)
            Log.i(TAG, "downloaded patch $id; it will load on the next process start")
        } catch (t: Throwable) {
            Log.e(TAG, "check patch failed", t)
        }
    }

    private fun fetchText(url: String): String? {
        for (candidate in Utils.getUrls(url)) {
            try {
                val request = Request.Builder().url(candidate).get().build()
                HttpClient.getClientWithProxy().newCall(request).execute().use { response ->
                    if (response.isSuccessful) return response.body?.string()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "fetch failed: $candidate (${t.message})")
            }
        }
        return null
    }

    private fun download(url: String, target: File): Boolean {
        for (candidate in Utils.getUrls(url)) {
            try {
                val request = Request.Builder().url(candidate).get().build()
                HttpClient.getClientWithProxy().newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val body = response.body ?: return@use
                    FileOutputStream(target).use { output -> body.byteStream().use { it.copyTo(output) } }
                    if (target.isFile && target.length() > 0L) return true
                }
            } catch (t: Throwable) {
                Log.w(TAG, "download failed: $candidate (${t.message})")
            }
        }
        return false
    }

    private fun extractDex(archive: File, dir: File): List<String> {
        val result = mutableListOf<String>()
        ZipInputStream(FileInputStream(archive).buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (!entry.isDirectory && name.matches(Regex("classes\\d*\\.dex"))) {
                    val output = File(dir, name)
                    FileOutputStream(output).use { zip.copyTo(it) }
                    result += name
                }
                zip.closeEntry()
            }
        }
        return result.sortedWith(compareBy<String> { it.length }.thenBy { it })
    }

    private fun md5(file: File): String {
        val digest = MessageDigest.getInstance("MD5")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count <= 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    private fun appVersionCode(context: Context): Long =
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    private fun deleteRecursively(file: File) {
        if (file.isDirectory) file.listFiles()?.forEach { deleteRecursively(it) }
        file.delete()
    }
}
