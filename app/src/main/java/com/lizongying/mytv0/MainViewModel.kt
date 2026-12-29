import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.net.toFile
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lizongying.mytv0.R
import com.lizongying.mytv0.SP
import com.lizongying.mytv0.Utils.getDateFormat
import com.lizongying.mytv0.Utils.getUrls
import com.lizongying.mytv0.bodyAlias
import com.lizongying.mytv0.codeAlias
import com.lizongying.mytv0.data.EPG
import com.lizongying.mytv0.data.Global.gson
import com.lizongying.mytv0.data.Global.typeChannelNumbers
import com.lizongying.mytv0.data.Global.typeEPGMap
import com.lizongying.mytv0.data.Global.typeTvList
import com.lizongying.mytv0.data.Source
import com.lizongying.mytv0.data.SourceType
import com.lizongying.mytv0.data.StartupState
import com.lizongying.mytv0.data.StartupStatus
import com.lizongying.mytv0.data.TV
import com.lizongying.mytv0.models.EPGXmlParser
import com.lizongying.mytv0.models.Sources
import com.lizongying.mytv0.models.TVGroupModel
import com.lizongying.mytv0.models.TVListModel
import com.lizongying.mytv0.models.TVModel
import com.lizongying.mytv0.requests.HttpClient
import com.lizongying.mytv0.showToast
import io.github.lizongying.Gua
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit


class MainViewModel : ViewModel() {
    private var timeFormat = if (SP.displaySeconds) "HH:mm:ss" else "HH:mm"

    private lateinit var appDirectory: File
    var listModel: List<TVModel> = emptyList()
    val groupModel = TVGroupModel()
    private var cacheFile: File? = null
    private var cacheChannels = ""

    private lateinit var cacheEPG: File
    private var epgUrl = SP.epg

    // 视频源会依次尝试多个镜像，单个镜像不宜等待太久
    private val importClient by lazy {
        HttpClient.okHttpClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    val sources = Sources()

    private val _channelsOk = MutableLiveData<Boolean>()
    val channelsOk: LiveData<Boolean>
        get() = _channelsOk

    private val _startupState = MutableLiveData<StartupState>()
    val startupState: LiveData<StartupState>
        get() = _startupState

    private var startupRunning = false

    fun setDisplaySeconds(displaySeconds: Boolean) {
        timeFormat = if (displaySeconds) "HH:mm:ss" else "HH:mm"
        SP.displaySeconds = displaySeconds
    }

    fun getTime(): String {
        return getDateFormat(timeFormat)
    }

    fun updateEPG(force: Boolean = false) {
        // 节目单体积大，每天只更新一次，避免每次启动都占用带宽
        if (!force && this::cacheEPG.isInitialized && cacheEPG.length() > 0 &&
            System.currentTimeMillis() - cacheEPG.lastModified() < EPG_CACHE_VALIDITY
        ) {
            Log.i(TAG, "EPG cache is fresh, skip")
            return
        }

        viewModelScope.launch {
            var success = false
            val url = epgUrl
            if (!url.isNullOrEmpty()) {
                success = updateEPG(url)
            }
            val spUrl = SP.epg
            if (!success && !spUrl.isNullOrEmpty()) {
                updateEPG(spUrl)
            }
        }
    }

    /**
     * 启动时通过配置的地址（可多个，用逗号分隔）获取最新的直播源，
     * 期间通过 [startupState] 上报状态和进度
     */
    fun startup() {
        if (startupRunning) {
            return
        }
        startupRunning = true

        val config = SP.configUrl?.takeIf { it.isNotEmpty() } ?: SP.DEFAULT_CONFIG_URL
        val urls = config.split(",").map { it.trim() }.filter { it.startsWith("http") }
        Log.i(TAG, "startup urls=$urls cache=${listModel.size}")

        viewModelScope.launch {
            updateStartup(StartupState(StartupStatus.PREPARING, 0))

            if (urls.isEmpty()) {
                Log.i(TAG, "startup skip, config url is not http")
                updateStartup(
                    StartupState(
                        StartupStatus.SKIPPED,
                        100,
                        channelCount = listModel.size,
                        finished = true
                    )
                )
                _channelsOk.value = true
                return@launch
            }

            updateStartup(StartupState(StartupStatus.FETCHING, 30))
            val fetched = fetchAll(urls)

            updateStartup(StartupState(StartupStatus.PARSING, 85))
            val lists = fetched.mapNotNull { (_, str) -> parseChannels(str) }
            val merged = mergeChannels(lists)
            var ok = false
            if (merged.isNotEmpty()) {
                val text = channelsToText(merged)
                val same = text == cacheChannels
                applyChannels(merged, same)
                cacheFile?.writeText(text)
                cacheChannels = text
                fetched.forEach { (url, _) ->
                    sources.addSource(Source(id = url, uri = url))
                }
                ok = true
                Log.i(TAG, "startup channels=${merged.size} groups=${groupModel.tvGroupValue.size}")
            }

            updateStartup(
                StartupState(
                    status = if (ok) StartupStatus.SUCCESS else StartupStatus.FAILED,
                    progress = 100,
                    channelCount = listModel.size,
                    finished = true,
                )
            )
            Log.i(TAG, "startup finished ok=$ok channels=${listModel.size}")

            // 无论成功与否都继续播放（成功用最新频道，失败用上次缓存）
            _channelsOk.value = true
        }
    }

    /**
     * 手动导入配置里的全部直播源（多源配置，合并去重后写入缓存）
     */
    fun importFromConfig() {
        val config = SP.configUrl.orEmpty()
        val urls = config.split(",").map { it.trim() }.filter { it.startsWith("http") }
        Log.i(TAG, "import from config urls=$urls")

        viewModelScope.launch {
            if (urls.isEmpty()) {
                R.string.channel_import_error.showToast()
                return@launch
            }

            val fetched = fetchAll(urls)
            val lists = fetched.mapNotNull { (_, str) -> parseChannels(str) }
            val merged = mergeChannels(lists)
            if (merged.isEmpty()) {
                Log.w(TAG, "import from config empty")
                R.string.channel_import_error.showToast()
                return@launch
            }

            val text = channelsToText(merged)
            val same = text == cacheChannels
            applyChannels(merged, same)
            cacheFile?.writeText(text)
            cacheChannels = text
            fetched.forEach { (url, _) ->
                sources.addSource(Source(id = url, uri = url))
            }
            _channelsOk.value = true
            R.string.channel_import_success.showToast()
            Log.i(TAG, "import from config ${merged.size}")
        }
    }

    private fun updateStartup(state: StartupState) {
        _startupState.value = state
    }

    private fun getCache(): String {
        return cacheFile?.takeIf { it.exists() }?.readText().orEmpty()
    }

    fun init(context: Context) {
        groupModel.addTVListModel(TVListModel("我的收藏", 0))
        groupModel.addTVListModel(TVListModel("全部頻道", 1))

        appDirectory = context.filesDir
        cacheFile = File(appDirectory, CACHE_FILE_NAME)
        if (cacheFile?.exists() == false) {
            cacheFile?.createNewFile()
        }

        cacheChannels = getCache()

        Log.i(TAG, "cacheChannels $cacheFile $cacheChannels")

        if (cacheChannels.isNotEmpty()) {
            try {
                val list = parseChannels(cacheChannels)
                val merged = if (list == null) emptyList() else mergeChannels(listOf(list))
                if (merged.isNotEmpty()) {
                    val text = channelsToText(merged)
                    applyChannels(merged, text == cacheChannels)
                    if (text != cacheChannels) {
                        cacheFile?.writeText(text)
                        cacheChannels = text
                    }
                } else {
                    cacheFile?.deleteOnExit()
                    R.string.channel_read_error.showToast()
                }
            } catch (e: Exception) {
                Log.e(TAG, "init", e)
                cacheFile?.deleteOnExit()
                R.string.channel_read_error.showToast()
            }
        }

        viewModelScope.launch {
            cacheEPG = File(appDirectory, CACHE_EPG)
            if (!cacheEPG.exists()) {
                cacheEPG.createNewFile()
            } else {
                Log.i(TAG, "cacheEPG exists")
                if (readEPG(cacheEPG.readText())) {
                    Log.i(TAG, "cacheEPG success")
                } else {
                    Log.i(TAG, "cacheEPG failure")
                }
            }
        }

        // 就绪信号由 startup() 在获取完成后发出，保证先显示等待界面再播放
    }

    suspend fun readEPG(input: InputStream): Boolean = withContext(Dispatchers.IO) {
        try {
            val res = EPGXmlParser().parse(input)

            withContext(Dispatchers.Main) {
                val e1 = mutableMapOf<String, List<EPG>>()
                for (m in listModel) {
                    val name = m.tv.name.ifEmpty { m.tv.title }.lowercase()
                    if (name.isEmpty()) {
                        continue
                    }

                    for ((n, epg) in res) {
                        if (name.contains(n, ignoreCase = true)) {
                            m.setEpg(epg)
                            e1[name] = epg
                            break
                        }
                    }
                }
                cacheEPG.writeText(gson.toJson(e1))
            }
            Log.i(TAG, "readEPG success")
            true
        } catch (e: Exception) {
            Log.e(TAG, "readEPG", e)
            false
        }
    }

    private suspend fun readEPG(str: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val res: Map<String, List<EPG>> = gson.fromJson(str, typeEPGMap)

            withContext(Dispatchers.Main) {
                for (m in listModel) {
                    val name = m.tv.name.ifEmpty { m.tv.title }.lowercase()
                    if (name.isEmpty()) {
                        continue
                    }

                    val epg = res[name]
                    if (epg != null) {
                        m.setEpg(epg)
                    }
                }
            }
            Log.i(TAG, "readEPG success")
            true
        } catch (e: Exception) {
            Log.e(TAG, "readEPG", e)
            false
        }
    }

    private suspend fun updateEPG(url: String): Boolean {
        val urls = url.split(",").flatMap { u -> getUrls(u) }

        var success = false
        for (a in urls) {
            Log.i(TAG, "request $a")
            withContext(Dispatchers.IO) {
                try {
                    val request = okhttp3.Request.Builder().url(a).build()
                    val response = HttpClient.okHttpClient.newCall(request).execute()

                    if (response.isSuccessful) {
                        response.bodyAlias()?.byteStream()?.let {
                            if (readEPG(it)) {
                                Log.i(TAG, "EPG $a success")
                                success = true
                            }
                        }
                    } else {
                        Log.e(TAG, "EPG $a ${response.codeAlias()}")
                    }
                } catch (e: Exception) {
//                    Log.e(TAG, "EPG $a error", e)
                    Log.e(TAG, "EPG $a error")
                }
            }

            if (success) {
                break
            }
        }

        return success
    }

    private suspend fun importFromUrl(
        url: String,
        id: String = "",
        notify: Boolean = true,
        ready: Boolean = true,
        onFetching: (() -> Unit)? = null,
        onParsing: (() -> Unit)? = null,
    ): Boolean {
        onFetching?.invoke()

        // 同时向所有镜像发起请求，取第一个有效内容，避免逐个重试拖慢启动
        val str = fetchSource(url)

        if (str == null) {
            Log.e(TAG, "import failure $url")
            if (notify) {
                R.string.channel_import_error.showToast()
            }
            return false
        }

        val ok = withContext(Dispatchers.Main) {
            onParsing?.invoke()
            tryStr2Channels(
                str,
                null,
                url,
                id,
                notify = notify,
                ready = ready
            )
        }

        if (ok) {
            Log.i(TAG, "import success $url")
        } else {
            Log.e(TAG, "import failure $url")
        }
        return ok
    }

    /**
     * 并发请求所有配置地址，每个地址各自尝试其镜像，返回成功获取到的 (地址, 内容) 列表
     */
    private suspend fun fetchAll(urls: List<String>): List<Pair<String, String>> = coroutineScope {
        urls.map { url ->
            async(Dispatchers.IO) {
                fetchSource(url)?.let { text -> url to text }
            }
        }.awaitAll().filterNotNull()
    }

    /**
     * 并发请求一个地址的所有镜像，返回第一个看起来是频道列表的响应
     */
    private suspend fun fetchSource(url: String): String? {
        val urls = getUrls(url)
        val result = Channel<String>(Channel.UNLIMITED)
        // 不能等所有镜像都结束，卡住的请求会拖慢启动，拿到结果后直接取消
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val calls = ConcurrentHashMap.newKeySet<okhttp3.Call>()

        val jobs = urls.map { a ->
            scope.launch {
                val str = fetch(a, calls)
                if (str != null) {
                    result.trySend(str)
                }
            }
        }
        scope.launch {
            jobs.joinAll()
            result.close()
        }

        val str = result.receiveCatching().getOrNull()

        scope.cancel()
        // 断开还没返回的镜像，避免它们继续占用带宽
        calls.forEach { it.cancel() }
        return str
    }

    private fun fetch(url: String, calls: MutableSet<okhttp3.Call>): String? {
        val call = importClient.newCall(okhttp3.Request.Builder().url(url).build())
        calls.add(call)
        return try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    Log.e(TAG, "request ${response.codeAlias()} $url")
                    return null
                }
                val str = response.bodyAlias()?.string().orEmpty()
                if (!looksLikeChannels(str)) {
                    // GitHub 代理限流时返回的是 HTML/JSON 错误页，不能当作频道配置
                    Log.w(TAG, "invalid channels $url")
                    return null
                }
                Log.i(TAG, "request success $url ${str.length}")
                str
            }
        } catch (e: Exception) {
            Log.e(TAG, "request error $url")
            null
        } finally {
            calls.remove(call)
        }
    }

    private fun looksLikeChannels(str: String): Boolean {
        val s = str.trimStart()
        // HTML 错误页、JSON 错误对象（{"code":404...}）都不是频道配置
        if (s.isEmpty() || s.startsWith("<") || s.startsWith("{")) {
            return false
        }
        return s.contains("://")
    }

    fun reset() {
        cacheFile?.delete()
        cacheChannels = ""
        listModel = emptyList()
        groupModel.initTVGroup()
        groupModel.initPosition()
        groupModel.setChange()
        Log.i(TAG, "reset channels")
    }

    fun importFromUri(uri: Uri, id: String = "") {
        if (uri.scheme == "file") {
            val file = uri.toFile()
            Log.i(TAG, "file $file")
            val str = if (file.exists()) {
                file.readText()
            } else {
                R.string.file_not_exist.showToast()
                return
            }

            tryStr2Channels(str, file, uri.toString(), id)
        } else {
            viewModelScope.launch {
                importFromUrl(uri.toString(), id)
            }
        }
    }

    fun tryStr2Channels(
        str: String,
        file: File?,
        url: String,
        id: String = "",
        notify: Boolean = true,
        ready: Boolean = true,
    ): Boolean {
        try {
            val list = parseChannels(str)
            val merged = if (list == null) emptyList() else mergeChannels(listOf(list))
            if (merged.isNotEmpty()) {
                val text = channelsToText(merged)
                val same = text == cacheChannels
                applyChannels(merged, same)
                Log.i(TAG, "write to cacheFile $cacheFile length ${text.length}")
                cacheFile?.writeText(text)
                cacheChannels = text
                if (url.isNotEmpty()) {
                    SP.configUrl = url
                    sources.addSource(
                        Source(
                            id = id,
                            uri = url
                        )
                    )
                }
                if (ready) {
                    _channelsOk.value = true
                }
                if (notify) {
                    R.string.channel_import_success.showToast()
                }
                Log.i(TAG, "channel import success ${merged.size}")
                return true
            } else {
                if (notify) {
                    R.string.channel_import_error.showToast()
                }
                Log.w(TAG, "channel import error")
                return false
            }
        } catch (e: Exception) {
            Log.e(TAG, "tryStr2Channels", e)
            file?.deleteOnExit()
            if (notify) {
                R.string.channel_read_error.showToast()
            }
            return false
        }
    }

    private fun parseChannels(str: String): List<TV>? {
        if (str.isEmpty()) {
            Log.w(TAG, "channels is empty")
            return null
        }

        var string = str
        val g = Gua()
        if (g.verify(str)) {
            string = g.decode(str)
        }

        if (string.isEmpty()) {
            Log.w(TAG, "channels is empty")
            return null
        }

        return when (string[0]) {
            '<' -> {
                // GitHub 代理限流等情况下会返回 HTML 错误页，不能当作频道配置
                Log.w(TAG, "channels is html, not a valid config")
                null
            }

            '[' -> {
                try {
                    val list: List<TV> = gson.fromJson(string, typeTvList)
                    Log.i(TAG, "parse json ${list.size}")
                    list
                } catch (e: Exception) {
                    Log.e(TAG, "parseChannels json", e)
                    null
                }
            }

            '#' -> parseM3u(string)

            else -> parseTxt(string)
        }
    }

    private fun parseM3u(string: String): List<TV> {
        val lines = string.lines()
        val nameRegex = Regex("""tvg-name="([^"]+)"""")
        val logRegex = Regex("""tvg-logo="([^"]+)"""")
        val numRegex = Regex("""tvg-chno="([^"]+)"""")
        val epgRegex = Regex("""x-tvg-url="([^"]+)"""")
        val groupRegex = Regex("""group-title="([^"]+)"""")

        val l = mutableListOf<TV>()
        val tvMap = LinkedHashMap<String, List<TV>>()

        var tv = TV()
        for (line in lines) {
            val trimmedLine = line.trim()
            if (trimmedLine.isEmpty()) {
                continue
            }
            if (trimmedLine.startsWith("#EXTM3U")) {
                epgUrl = epgRegex.find(trimmedLine)?.groupValues?.get(1)?.trim()
            } else if (trimmedLine.startsWith("#EXTINF")) {
                val key = tv.group + tv.name
                if (key.isNotEmpty()) {
                    tvMap[key] = (tvMap[key] ?: emptyList()) + tv
                }
                tv = TV()
                val info = trimmedLine.split(",")
                tv.title = info.last().trim()
                val name = nameRegex.find(info.first())?.groupValues?.get(1)?.trim()
                tv.name = if (name.isNullOrEmpty()) tv.title else name
                tv.logo = logRegex.find(info.first())?.groupValues?.get(1)?.trim() ?: ""
                tv.number =
                    numRegex.find(info.first())?.groupValues?.get(1)?.trim()?.toIntOrNull() ?: -1
                tv.group = groupRegex.find(info.first())?.groupValues?.get(1)?.trim() ?: ""
            } else if (trimmedLine.startsWith("#EXTVLCOPT:http-")) {
                val keyValue =
                    trimmedLine.substringAfter("#EXTVLCOPT:http-").split("=", limit = 2)
                if (keyValue.size == 2) {
                    tv.headers = (tv.headers?.toMutableMap() ?: mutableMapOf()).apply {
                        this[keyValue[0]] = keyValue[1]
                    }
                }
            } else if (!trimmedLine.startsWith("#")) {
                tv.uris = if (tv.uris.isEmpty()) {
                    listOf(trimmedLine)
                } else {
                    tv.uris.toMutableList().apply {
                        add(trimmedLine)
                    }
                }
            }
        }
        val key = tv.group + tv.name
        if (key.isNotEmpty()) {
            tvMap[key] = (tvMap[key] ?: emptyList()) + tv
        }
        for ((_, tvList) in tvMap) {
            val uris = tvList.flatMap { it.uris }
            val t0 = tvList[0]
            val t1 = TV(
                -1,
                t0.name,
                t0.title,
                "",
                t0.logo,
                "",
                uris,
                0,
                t0.headers,
                t0.group,
                SourceType.UNKNOWN,
                t0.number,
                emptyList(),
            )
            l.add(t1)
        }
        Log.i(TAG, "parse m3u ${l.size}")
        return l
    }

    private fun parseTxt(string: String): List<TV> {
        var group = ""
        val map = LinkedHashMap<String, MutableList<String>>()
        for (line in string.lines()) {
            val trimmedLine = line.trim()
            if (trimmedLine.isEmpty()) {
                continue
            }
            if (trimmedLine.contains("#genre#")) {
                group = trimmedLine.split(',', limit = 2)[0].trim()
                continue
            }
            if (group == "更新时间") {
                continue
            }
            val index = trimmedLine.indexOf(',')
            if (index <= 0) {
                continue
            }
            val title = trimmedLine.substring(0, index).trim()
            if (title.isEmpty() || title == "更新时间") {
                continue
            }
            val rest = trimmedLine.substring(index + 1)
            for (field in rest.split(',')) {
                for (piece in field.split('#')) {
                    val uri = piece.substringBefore('$').trim()
                    if (!uri.contains("://")) {
                        continue
                    }
                    val key = "$group\u0000$title"
                    val uris = map.getOrPut(key) { mutableListOf() }
                    if (uris.contains(uri)) {
                        continue
                    }
                    uris.add(uri)
                }
            }
        }
        val list = mutableListOf<TV>()
        for ((key, uris) in map) {
            if (uris.isEmpty()) {
                continue
            }
            list.add(
                TV(
                    -1,
                    "",
                    key.substringAfter('\u0000'),
                    "",
                    "",
                    "",
                    uris,
                    0,
                    emptyMap(),
                    key.substringBefore('\u0000'),
                    SourceType.UNKNOWN,
                    -1,
                    emptyList(),
                )
            )
        }
        Log.i(TAG, "parse txt ${list.size}")
        return list
    }

    private class MergedChannel(val tv: TV) {
        val uris = LinkedHashSet<String>()
        val groups = LinkedHashSet<String>()
        var number = tv.number
    }

    private fun mergeChannels(lists: List<List<TV>>): List<TV> {
        val map = LinkedHashMap<String, MergedChannel>()
        for (list in lists) {
            for (tv in list) {
                val key = channelKey(tv)
                if (key.isEmpty()) {
                    continue
                }
                val merged = map.getOrPut(key) { MergedChannel(tv) }
                for (uri in tv.uris) {
                    if (!uri.contains("://")) {
                        continue
                    }
                    merged.uris.add(uri)
                }
                if (tv.group.isNotEmpty()) {
                    merged.groups.add(tv.group)
                }
                if (merged.tv.name.isEmpty() && tv.name.isNotEmpty()) {
                    merged.tv.name = tv.name
                }
                if (merged.tv.logo.isEmpty() && tv.logo.isNotEmpty()) {
                    merged.tv.logo = tv.logo
                }
                if (merged.tv.headers.isNullOrEmpty() && !tv.headers.isNullOrEmpty()) {
                    merged.tv.headers = tv.headers
                }
                if (merged.number == -1 && tv.number != -1) {
                    merged.number = tv.number
                }
            }
        }
        val result = mutableListOf<TV>()
        for (merged in map.values) {
            if (merged.uris.isEmpty()) {
                continue
            }
            val tv = merged.tv
            result.add(
                TV(
                    -1,
                    tv.name,
                    tv.title,
                    tv.description,
                    tv.logo,
                    tv.image,
                    merged.uris.toList(),
                    0,
                    tv.headers,
                    classify(merged.groups, tv.title),
                    tv.sourceType,
                    merged.number,
                    emptyList(),
                )
            )
        }
        Log.i(TAG, "merge channels ${result.size}")
        return result
    }

    private fun channelKey(tv: TV): String {
        val name = tv.name.ifEmpty { tv.title }
        return name.uppercase().replace(keyCleanRegex, "")
    }

    private fun channelsToText(list: List<TV>): String {
        val builder = StringBuilder()
        var group = ""
        for (tv in list) {
            val g = tv.group.ifEmpty { GROUP_OTHER }
            if (g != group) {
                group = g
                builder.append(group).append(",#genre#\n")
            }
            builder.append(tv.title)
            for (uri in tv.uris) {
                builder.append(',').append(uri)
            }
            builder.append('\n')
        }
        return builder.toString()
    }

    private fun classify(groups: Collection<String>, title: String): String {
        var best = ""
        var bestScore = -1
        for (group in groups) {
            val name = normalizeGroup(group) ?: continue
            val score = groupScore(name)
            if (score > bestScore) {
                best = name
                bestScore = score
            }
        }
        if (best.isEmpty() || bestScore <= GROUP_SCORE_OTHER) {
            provinceOf(title)?.let {
                return it
            }
        }
        return best.ifEmpty { GROUP_OTHER }
    }

    private fun normalizeGroup(group: String): String? {
        val g = group.trim()
        if (g.isEmpty()) {
            return null
        }
        return when {
            g in PROVINCE_SET -> g
            g == "央视" || g == GROUP_CCTV -> GROUP_CCTV
            g == "卫视" || g == GROUP_SATELLITE -> GROUP_SATELLITE
            g == GROUP_SPORTS || g == "体育频道" -> GROUP_SPORTS
            g == GROUP_CHILD || g == "少儿频道" -> GROUP_CHILD
            g == GROUP_PAY -> GROUP_PAY
            g == GROUP_REPLAY || g == "轮播" || g == "点播" -> GROUP_REPLAY
            g == "港澳台/国际" || g == "港澳台" || g == "国际" || g == "境外" || g == "境外其他" ||
                    g in OVERSEAS_COUNTRIES -> GROUP_INTERNATIONAL

            g in CATCH_ALL_GROUPS -> GROUP_OTHER
            else -> g
        }
    }

    private fun groupScore(group: String): Int {
        return when {
            group == GROUP_CCTV -> 100
            group == GROUP_SATELLITE -> 90
            group in PROVINCE_SET -> 85
            group in THEME_GROUPS -> 80
            group == GROUP_INTERNATIONAL -> 60
            group == GROUP_OTHER -> GROUP_SCORE_OTHER
            else -> 70
        }
    }

    private fun provinceOf(title: String): String? {
        for ((city, province) in CITY_PROVINCE) {
            if (title.contains(city)) {
                return province
            }
        }
        return null
    }

    private fun loadStableNumbers(): LinkedHashMap<String, Int> {
        val map = LinkedHashMap<String, Int>()
        val str = SP.stableChannelNumbers
        if (str.isNullOrEmpty()) {
            return map
        }
        try {
            val saved: Map<String, Int> = gson.fromJson(str, typeChannelNumbers) ?: emptyMap()
            map.putAll(saved)
        } catch (e: Exception) {
            Log.e(TAG, "loadStableNumbers", e)
        }
        return map
    }

    private fun saveStableNumbers(map: Map<String, Int>) {
        try {
            SP.stableChannelNumbers = gson.toJson(map)
        } catch (e: Exception) {
            Log.e(TAG, "saveStableNumbers", e)
        }
    }

    /**
     * 为每个频道分配固定的频道号：已有频道保持原频道号，新增频道分配未使用的新号。
     * 频道号只與頻道名（channelKey）绑定，直播源增减、重新排序或重新分组都不会改变。
     */
    private fun assignStableNumbers(list: List<TV>) {
        val saved = loadStableNumbers()
        val used = HashSet<Int>()
        for (value in saved.values) {
            if (value > 0) {
                used.add(value)
            }
        }
        var maxNumber = used.maxOrNull() ?: 0

        for (tv in list) {
            val key = channelKey(tv)
            if (key.isEmpty()) {
                continue
            }
            val existing = saved[key]
            if (existing != null && existing > 0) {
                tv.number = existing
            }
        }

        var changed = false
        for (tv in list) {
            val key = channelKey(tv)
            if (key.isEmpty()) {
                continue
            }
            val existing = saved[key]
            if (existing != null && existing > 0) {
                continue
            }
            var candidate = tv.number
            if (candidate <= 0 || used.contains(candidate)) {
                candidate = ++maxNumber
                while (used.contains(candidate)) {
                    candidate = ++maxNumber
                }
            } else if (candidate > maxNumber) {
                maxNumber = candidate
            }
            tv.number = candidate
            saved[key] = candidate
            used.add(candidate)
            changed = true
        }

        if (changed) {
            saveStableNumbers(saved)
        }
    }

    private fun applyChannels(list: List<TV>, same: Boolean = false): Boolean {
        if (list.isEmpty()) {
            Log.w(TAG, "channels is empty")
            return false
        }

        // 先分配稳定的频道号，后续 display / 收藏 / 默认频道都使用这个编号
        assignStableNumbers(list)

        groupModel.initTVGroup()

        val map = LinkedHashMap<String, MutableList<TVModel>>()
        for (v in list) {
            val group = v.group.ifEmpty { GROUP_OTHER }
            map.getOrPut(group) { mutableListOf() }.add(TVModel(v))
        }

        val groups = GROUP_ORDER.filter { map.containsKey(it) } +
                map.keys.filter { it !in GROUP_ORDER }
        Log.i(TAG, "groups " + groups.joinToString { "${it}=${map[it]?.size ?: 0}" })

        val listModelNew = mutableListOf<TVModel>()
        var groupIndex = 2
        var id = 0
        for (k in groups) {
            val v = map[k] ?: continue
            val listTVModel = TVListModel(k, groupIndex)
            for ((listIndex, v1) in v.withIndex()) {
                v1.tv.id = id
                v1.setLike(SP.getLike(v1.tv.number))
                v1.setGroupIndex(groupIndex)
                v1.listIndex = listIndex
                listTVModel.addTVModel(v1)
                listModelNew.add(v1)
                id++
            }
            groupModel.addTVListModel(listTVModel)
            groupIndex++
        }

        listModel = listModelNew

        // 全部频道
        groupModel.tvGroupValue[1].setTVListModel(listModel)

        // 收藏原先按列表下標保存，首次升级时迁移到稳定频道号
        if (!SP.isLikeMigrated()) {
            val idToNumber = LinkedHashMap<String, String>()
            for ((index, tvModel) in listModelNew.withIndex()) {
                idToNumber[index.toString()] = tvModel.tv.number.toString()
            }
            SP.migrateLikes(idToNumber)
            for (tvModel in listModelNew) {
                tvModel.setLike(SP.getLike(tvModel.tv.number))
            }
        }

        if (!same) {
            groupModel.initPosition()
        }
        groupModel.setChange()
        return true
    }

    companion object {
        private const val TAG = "MainViewModel"
        const val CACHE_FILE_NAME = "channels.txt"
        const val CACHE_EPG = "epg.xml"

        // 节目单缓存有效期，避免每次启动都重新下载
        private const val EPG_CACHE_VALIDITY = 24 * 60 * 60 * 1000L

        private const val GROUP_CCTV = "央视频道"
        private const val GROUP_SATELLITE = "卫视频道"
        private const val GROUP_SPORTS = "体育"
        private const val GROUP_CHILD = "少儿"
        private const val GROUP_PAY = "数字付费"
        private const val GROUP_REPLAY = "轮播点播"
        private const val GROUP_INTERNATIONAL = "国际频道"
        private const val GROUP_OTHER = "其他频道"
        private const val GROUP_SCORE_OTHER = 10

        private val THEME_GROUPS = setOf(GROUP_SPORTS, GROUP_CHILD, GROUP_PAY, GROUP_REPLAY)

        private val PROVINCES = listOf(
            "北京", "天津", "河北", "山西", "内蒙古", "辽宁", "吉林", "黑龙江",
            "上海", "江苏", "浙江", "安徽", "福建", "江西", "山东", "河南",
            "湖北", "湖南", "广东", "广西", "海南", "重庆", "四川", "贵州",
            "云南", "西藏", "陕西", "甘肃", "青海", "宁夏", "新疆",
            "香港", "澳门", "台湾"
        )
        private val PROVINCE_SET = PROVINCES.toSet()

        private val OVERSEAS_COUNTRIES = setOf(
            "美国", "加拿大", "墨西哥", "巴西", "阿根廷", "智利", "哥伦比亚", "多米尼加",
            "英国", "法国", "德国", "意大利", "西班牙", "荷兰", "葡萄牙", "瑞士",
            "奥地利", "俄罗斯", "乌克兰", "波兰", "捷克", "希腊", "瑞典", "挪威",
            "丹麦", "芬兰", "土耳其", "伊朗", "伊拉克", "以色列", "沙特", "阿联酋",
            "卡塔尔", "印度", "巴基斯坦", "孟加拉", "斯里兰卡", "尼泊尔", "日本", "韩国",
            "朝鲜", "泰国", "越南", "新加坡", "马来西亚", "印度尼西亚", "菲律宾", "柬埔寨",
            "缅甸", "老挝", "蒙古", "哈萨克斯坦", "澳大利亚", "新西兰", "南非", "埃及",
            "尼日利亚", "摩洛哥"
        )

        private val CATCH_ALL_GROUPS = setOf(GROUP_OTHER, "其他", "国内其他", "全国频道")

        private val GROUP_ORDER = listOf(
            GROUP_CCTV, GROUP_SATELLITE, GROUP_SPORTS, GROUP_CHILD, GROUP_PAY, GROUP_REPLAY
        ) + PROVINCES + listOf(GROUP_INTERNATIONAL, GROUP_OTHER)

        private val keyCleanRegex = Regex("[\\s\\-_·•]+")

        // 城市 / 省份 -> 省份，按列表顺序匹配频道名，用于猜测没有分组的频道归属
        private val CITY_PROVINCE: Map<String, String> = linkMapOf(
        "石家庄" to "河北", "唐山" to "河北", "秦皇岛" to "河北", "保定" to "河北", "邯郸" to "河北", "邢台" to "河北",
        "沧州" to "河北", "廊坊" to "河北", "衡水" to "河北", "张家口" to "河北", "承德" to "河北", "太原" to "山西",
        "大同" to "山西", "长治" to "山西", "晋城" to "山西", "临汾" to "山西", "运城" to "山西", "晋中" to "山西",
        "吕梁" to "山西", "呼和浩特" to "内蒙古", "包头" to "内蒙古", "鄂尔多斯" to "内蒙古", "赤峰" to "内蒙古", "通辽" to "内蒙古",
        "呼伦贝尔" to "内蒙古", "沈阳" to "辽宁", "大连" to "辽宁", "鞍山" to "辽宁", "抚顺" to "辽宁", "丹东" to "辽宁",
        "锦州" to "辽宁", "营口" to "辽宁", "盘锦" to "辽宁", "长春" to "吉林", "延边" to "吉林", "珲春" to "吉林",
        "四平" to "吉林", "通化" to "吉林", "松原" to "吉林", "白城" to "吉林", "哈尔滨" to "黑龙江", "齐齐哈尔" to "黑龙江",
        "大庆" to "黑龙江", "牡丹江" to "黑龙江", "佳木斯" to "黑龙江", "绥化" to "黑龙江", "南京" to "江苏", "苏州" to "江苏",
        "无锡" to "江苏", "常州" to "江苏", "南通" to "江苏", "徐州" to "江苏", "扬州" to "江苏", "盐城" to "江苏",
        "泰州" to "江苏", "镇江" to "江苏", "淮安" to "江苏", "连云港" to "江苏", "宿迁" to "江苏", "杭州" to "浙江",
        "宁波" to "浙江", "温州" to "浙江", "绍兴" to "浙江", "嘉兴" to "浙江", "金华" to "浙江", "台州" to "浙江",
        "湖州" to "浙江", "衢州" to "浙江", "丽水" to "浙江", "舟山" to "浙江", "合肥" to "安徽", "芜湖" to "安徽",
        "蚌埠" to "安徽", "安庆" to "安徽", "淮南" to "安徽", "马鞍山" to "安徽", "黄山" to "安徽", "滁州" to "安徽",
        "阜阳" to "安徽", "宿州" to "安徽", "六安" to "安徽", "亳州" to "安徽", "福州" to "福建", "厦门" to "福建",
        "泉州" to "福建", "漳州" to "福建", "莆田" to "福建", "三明" to "福建", "南平" to "福建", "龙岩" to "福建",
        "宁德" to "福建", "南昌" to "江西", "赣州" to "江西", "九江" to "江西", "上饶" to "江西", "宜春" to "江西",
        "吉安" to "江西", "景德镇" to "江西", "萍乡" to "江西", "济南" to "山东", "青岛" to "山东", "烟台" to "山东",
        "潍坊" to "山东", "临沂" to "山东", "淄博" to "山东", "济宁" to "山东", "泰安" to "山东", "威海" to "山东",
        "日照" to "山东", "滨州" to "山东", "德州" to "山东", "聊城" to "山东", "菏泽" to "山东", "枣庄" to "山东",
        "东营" to "山东", "郑州" to "河南", "洛阳" to "河南", "开封" to "河南", "南阳" to "河南", "新乡" to "河南",
        "安阳" to "河南", "商丘" to "河南", "信阳" to "河南", "周口" to "河南", "驻马店" to "河南", "平顶山" to "河南",
        "许昌" to "河南", "焦作" to "河南", "濮阳" to "河南", "三门峡" to "河南", "武汉" to "湖北", "宜昌" to "湖北",
        "襄阳" to "湖北", "荆州" to "湖北", "黄石" to "湖北", "十堰" to "湖北", "孝感" to "湖北", "荆门" to "湖北",
        "黄冈" to "湖北", "咸宁" to "湖北", "恩施" to "湖北", "长沙" to "湖南", "株洲" to "湖南", "湘潭" to "湖南",
        "衡阳" to "湖南", "岳阳" to "湖南", "常德" to "湖南", "郴州" to "湖南", "永州" to "湖南", "邵阳" to "湖南",
        "怀化" to "湖南", "张家界" to "湖南", "益阳" to "湖南", "娄底" to "湖南", "湘西" to "湖南", "广州" to "广东",
        "深圳" to "广东", "珠海" to "广东", "佛山" to "广东", "东莞" to "广东", "中山" to "广东", "惠州" to "广东",
        "汕头" to "广东", "江门" to "广东", "湛江" to "广东", "肇庆" to "广东", "茂名" to "广东", "韶关" to "广东",
        "梅州" to "广东", "汕尾" to "广东", "河源" to "广东", "清远" to "广东", "潮州" to "广东", "揭阳" to "广东",
        "云浮" to "广东", "南宁" to "广西", "桂林" to "广西", "柳州" to "广西", "北海" to "广西", "梧州" to "广西",
        "钦州" to "广西", "玉林" to "广西", "百色" to "广西", "海口" to "海南", "三亚" to "海南", "三沙" to "海南",
        "儋州" to "海南", "琼海" to "海南", "文昌" to "海南", "成都" to "四川", "绵阳" to "四川", "宜宾" to "四川",
        "泸州" to "四川", "乐山" to "四川", "南充" to "四川", "德阳" to "四川", "自贡" to "四川", "攀枝花" to "四川",
        "广元" to "四川", "遂宁" to "四川", "内江" to "四川", "眉山" to "四川", "广安" to "四川", "达州" to "四川",
        "雅安" to "四川", "凉山" to "四川", "甘孜" to "四川", "阿坝" to "四川", "贵阳" to "贵州", "遵义" to "贵州",
        "六盘水" to "贵州", "安顺" to "贵州", "毕节" to "贵州", "铜仁" to "贵州", "黔东南" to "贵州", "黔南" to "贵州",
        "昆明" to "云南", "大理" to "云南", "丽江" to "云南", "曲靖" to "云南", "玉溪" to "云南", "保山" to "云南",
        "昭通" to "云南", "普洱" to "云南", "临沧" to "云南", "楚雄" to "云南", "红河" to "云南", "文山" to "云南",
        "西双版纳" to "云南", "德宏" to "云南", "迪庆" to "云南", "拉萨" to "西藏", "日喀则" to "西藏", "昌都" to "西藏",
        "林芝" to "西藏", "山南" to "西藏", "那曲" to "西藏", "阿里" to "西藏", "西安" to "陕西", "咸阳" to "陕西",
        "宝鸡" to "陕西", "榆林" to "陕西", "渭南" to "陕西", "延安" to "陕西", "汉中" to "陕西", "安康" to "陕西",
        "商洛" to "陕西", "铜川" to "陕西", "兰州" to "甘肃", "天水" to "甘肃", "白银" to "甘肃", "金昌" to "甘肃",
        "酒泉" to "甘肃", "张掖" to "甘肃", "武威" to "甘肃", "庆阳" to "甘肃", "平凉" to "甘肃", "定西" to "甘肃",
        "陇南" to "甘肃", "临夏" to "甘肃", "甘南" to "甘肃", "西宁" to "青海", "海东" to "青海", "海西" to "青海",
        "海北" to "青海", "海南州" to "青海", "黄南" to "青海", "果洛" to "青海", "玉树" to "青海", "银川" to "宁夏",
        "石嘴山" to "宁夏", "吴忠" to "宁夏", "固原" to "宁夏", "中卫" to "宁夏", "乌鲁木齐" to "新疆", "喀什" to "新疆",
        "伊犁" to "新疆", "阿克苏" to "新疆", "哈密" to "新疆", "吐鲁番" to "新疆", "克拉玛依" to "新疆", "库尔勒" to "新疆",
        "昌吉" to "新疆", "石河子" to "新疆", "和田" to "新疆", "塔城" to "新疆", "阿勒泰" to "新疆",
        )

        private fun linkMapOf(vararg pairs: Pair<String, String>): Map<String, String> {
            val map = LinkedHashMap<String, String>()
            for ((key, value) in pairs) {
                map[key] = value
            }
            for (province in PROVINCES) {
                map[province] = province
            }
            return map
        }
    }
}
