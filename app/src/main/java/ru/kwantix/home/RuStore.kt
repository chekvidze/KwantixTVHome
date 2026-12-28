package ru.kwantix.home

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * TLS для хостов RuStore. Загрузки и часть иконок отдаются с *.rustore.ru, чей сертификат
 * выпущен российским «Russian Trusted Root CA» — его может не быть в системном хранилище
 * Android TV. Доверяем системным корням и дополнительно этому корню только для rustore.ru.
 */
object RuStoreTls {
    fun isRuStoreHost(host: String): Boolean =
        host.equals("rustore.ru", ignoreCase = true) ||
            host.endsWith(".rustore.ru", ignoreCase = true)

    @Volatile
    private var cached: SSLSocketFactory? = null

    fun socketFactory(context: Context): SSLSocketFactory {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val created = build(context.applicationContext)
            cached = created
            return created
        }
    }

    private fun build(context: Context): SSLSocketFactory {
        val pem = context.resources.openRawResource(R.raw.russian_trusted_root_ca)
            .use { it.readBytes() }
        val cf = CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(ByteArrayInputStream(pem)) as X509Certificate
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("rustore-root", cert)
        }
        val extraTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore)
        }
        val defaultTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(null as KeyStore?)
        }
        val extra = extraTmf.trustManagers.filterIsInstance<X509TrustManager>().first()
        val system = defaultTmf.trustManagers.filterIsInstance<X509TrustManager>().first()
        val combined = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {
                // Клиентские сертификаты не используются.
            }

            override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {
                try {
                    system.checkServerTrusted(chain, authType)
                } catch (e: CertificateException) {
                    extra.checkServerTrusted(chain, authType)
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> =
                system.acceptedIssuers + extra.acceptedIssuers
        }
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf<TrustManager>(combined), null)
        return sslContext.socketFactory
    }

    /** Включает доверие сертификатам RuStore для указанного соединения (если хост — rustore.ru). */
    fun configure(context: Context, conn: HttpsURLConnection) {
        try {
            if (isRuStoreHost(conn.url.host)) {
                conn.sslSocketFactory = socketFactory(context)
            }
        } catch (_: Throwable) {
        }
    }
}

data class StoreApp(
    val appId: Long,
    val packageName: String,
    val name: String,
    val shortDescription: String = "",
    val iconUrl: String? = null,
    val versionCode: Long = 0L,
    val versionName: String? = null,
    val rating: Double? = null,
    val downloadsText: String? = null,
    val sizeBytes: Long = 0L,
    val company: String? = null,
    val categories: List<String> = emptyList(),
    val fullDescription: String? = null,
    val whatsNew: String? = null,
    val appType: String? = null,
    val age: String? = null,
    val minSdk: Int = 0,
    val screenshots: List<String> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("appId", appId)
        put("packageName", packageName)
        put("name", name)
        put("shortDescription", shortDescription)
        if (iconUrl != null) put("iconUrl", iconUrl)
        put("versionCode", versionCode)
        if (versionName != null) put("versionName", versionName)
        if (rating != null) put("rating", rating)
        if (downloadsText != null) put("downloadsText", downloadsText)
        put("sizeBytes", sizeBytes)
        if (company != null) put("company", company)
        if (categories.isNotEmpty()) put("categories", JSONArray(categories))
        if (fullDescription != null) put("fullDescription", fullDescription)
        if (whatsNew != null) put("whatsNew", whatsNew)
        if (appType != null) put("appType", appType)
        if (age != null) put("age", age)
        put("minSdk", minSdk)
        if (screenshots.isNotEmpty()) put("screenshots", JSONArray(screenshots))
    }

    companion object {
        fun fromJson(o: JSONObject): StoreApp {
            val cats = ArrayList<String>()
            o.optJSONArray("categories")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { cats.add(it) }
                }
            }
            val shots = ArrayList<String>()
            o.optJSONArray("screenshots")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { shots.add(it) }
                }
            }
            return StoreApp(
                appId = o.optLong("appId"),
                packageName = o.optString("packageName"),
                name = o.optString("name"),
                shortDescription = o.optString("shortDescription"),
                iconUrl = optStringOrNull(o, "iconUrl"),
                versionCode = o.optLong("versionCode"),
                versionName = optStringOrNull(o, "versionName"),
                rating = if (o.has("rating") && !o.isNull("rating")) o.optDouble("rating") else null,
                downloadsText = optStringOrNull(o, "downloadsText"),
                sizeBytes = o.optLong("sizeBytes"),
                company = optStringOrNull(o, "company"),
                categories = cats,
                fullDescription = optStringOrNull(o, "fullDescription"),
                whatsNew = optStringOrNull(o, "whatsNew"),
                appType = optStringOrNull(o, "appType"),
                age = optStringOrNull(o, "age"),
                minSdk = o.optInt("minSdk"),
                screenshots = shots
            )
        }
    }
}

internal fun optStringOrNull(o: JSONObject, key: String): String? {
    if (!o.has(key) || o.isNull(key)) return null
    val value = o.optString(key).trim()
    return value.takeIf { it.isNotEmpty() && it != "null" }
}

/** Клиент публичного каталога RuStore (backapi.rustore.ru), тот же, что использует RuStore TV. */
object RuStoreApi {
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    const val RU_STORE_VER_CODE = "1105001"
    private const val BASE = "https://backapi.rustore.ru/applicationData"

    private fun open(context: Context, url: String, deviceType: String = "TV"): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        if (conn is HttpsURLConnection) RuStoreTls.configure(context, conn)
        conn.connectTimeout = 12_000
        conn.readTimeout = 25_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
        conn.setRequestProperty("ruStoreVerCode", RU_STORE_VER_CODE)
        // Без этого заголовка RuStore отдаёт каталог для смартфонов и не находит TV-версии приложений.
        conn.setRequestProperty("deviceType", deviceType)
        return conn
    }

    private fun readJson(conn: HttpURLConnection): JSONObject {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        if (code !in 200..299) throw IOException("HTTP $code: ${text.take(180)}")
        return JSONObject(text)
    }

    fun search(context: Context, query: String, pageSize: Int = 20): List<StoreApp> {
        val url = "$BASE/apps?query=${URLEncoder.encode(query, "UTF-8")}" +
            "&pageNumber=0&pageSize=${pageSize.coerceIn(1, 50)}"
        val conn = open(context, url)
        try {
            val root = readJson(conn)
            if (root.optString("code") != "OK") {
                throw IOException(root.optString("message").ifBlank { "RuStore search error" })
            }
            return parseSearch(root.optJSONObject("body"))
        } finally {
            conn.disconnect()
        }
    }

    /** Возвращает null, если приложения нет в RuStore (404); сетевые ошибки бросает исключением. */
    fun details(context: Context, packageName: String): StoreApp? {
        val tv = fetchDetails(context, packageName, "TV") ?: return null
        if (tv.screenshots.isNotEmpty()) return tv
        // У некоторых TV-приложений в ответе для ТВ нет кадров — добираем скриншоты из мобильной карточки.
        val mobile = try {
            fetchDetails(context, packageName, "MOBILE")
        } catch (_: Throwable) {
            null
        }
        val shots = mobile?.screenshots.orEmpty()
        return if (shots.isNotEmpty()) tv.copy(screenshots = shots) else tv
    }

    private fun fetchDetails(context: Context, packageName: String, deviceType: String): StoreApp? {
        val url = "$BASE/overallInfo/${URLEncoder.encode(packageName, "UTF-8")}"
        val conn = open(context, url, deviceType)
        try {
            if (conn.responseCode == 404) return null
            val root = readJson(conn)
            if (root.optString("code") != "OK") return null
            val body = root.optJSONObject("body") ?: return null
            return parseDetails(body)
        } finally {
            conn.disconnect()
        }
    }

    /** POST /v2/download-link: отдаёт прямую ссылку на zip с APK (или сам APK). */
    fun downloadLink(context: Context, appId: Long, versionCode: Long): String? {
        val conn = open(context, "$BASE/v2/download-link")
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        val payload = JSONObject().apply {
            put("appId", appId)
            if (versionCode > 0L) put("versionCode", versionCode)
        }.toString()
        try {
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val root = readJson(conn)
            if (root.optString("code") != "OK") {
                throw IOException(root.optString("message").ifBlank { "RuStore download-link error" })
            }
            val urls = root.optJSONObject("body")?.optJSONArray("downloadUrls") ?: return null
            val first = urls.optJSONObject(0) ?: return null
            return optStringOrNull(first, "url")
        } finally {
            conn.disconnect()
        }
    }

    private fun parseSearch(body: JSONObject?): List<StoreApp> {
        val arr = body?.optJSONArray("content") ?: return emptyList()
        val list = ArrayList<StoreApp>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val pkg = optStringOrNull(o, "packageName") ?: continue
            val rating = if (o.has("averageUserRating") && !o.isNull("averageUserRating")) {
                o.optDouble("averageUserRating").takeIf { !it.isNaN() }
            } else {
                null
            }
            list.add(
                StoreApp(
                    appId = o.optLong("appId"),
                    packageName = pkg,
                    name = optStringOrNull(o, "appName") ?: pkg,
                    shortDescription = optStringOrNull(o, "shortDescription").orEmpty(),
                    iconUrl = optStringOrNull(o, "iconUrl"),
                    versionCode = o.optLong("versionCode"),
                    rating = rating,
                    downloadsText = optStringOrNull(o, "roundedDownloadsText"),
                    appType = optStringOrNull(o, "appType"),
                    minSdk = o.optInt("minSdkVersion")
                )
            )
        }
        return list
    }

    private fun parseDetails(o: JSONObject): StoreApp {
        val rating = o.optJSONObject("rating")?.let { r ->
            if (r.has("average") && !r.isNull("average")) r.optDouble("average") else null
        } ?: if (o.has("averageUserRating") && !o.isNull("averageUserRating")) {
            o.optDouble("averageUserRating")
        } else {
            null
        }
        val categories = ArrayList<String>()
        o.optJSONArray("categories")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let { categories.add(it) }
            }
        }
        val age = optStringOrNull(o.optJSONObject("ageRestriction") ?: JSONObject(), "category")
        val screenshots = parseScreenshots(o.optJSONArray("fileUrls"))
        val pkg = optStringOrNull(o, "packageName") ?: ""
        return StoreApp(
            appId = o.optLong("appId"),
            packageName = pkg,
            name = optStringOrNull(o, "appName") ?: pkg,
            shortDescription = optStringOrNull(o, "shortDescription").orEmpty(),
            iconUrl = optStringOrNull(o, "iconUrl"),
            versionCode = o.optLong("versionCode"),
            versionName = optStringOrNull(o, "versionName"),
            rating = rating,
            downloadsText = optStringOrNull(o, "roundedDownloadsText"),
            sizeBytes = o.optLong("fileSize"),
            company = optStringOrNull(o, "companyName"),
            categories = categories,
            fullDescription = optStringOrNull(o, "fullDescription"),
            whatsNew = optStringOrNull(o, "whatsNew"),
            appType = optStringOrNull(o, "appType"),
            age = age,
            minSdk = o.optInt("minSdkVersion"),
            screenshots = screenshots
        )
    }

    private data class StoreScreenshot(
        val url: String,
        val type: String,
        val ordinal: Int,
        val index: Int
    )

    private fun parseScreenshots(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val all = ArrayList<StoreScreenshot>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val url = optStringOrNull(item, "fileUrl") ?: continue
            val type = optStringOrNull(item, "type")?.uppercase(Locale.ROOT).orEmpty()
            if (!type.contains("SCREENSHOT")) continue
            all.add(StoreScreenshot(url, type, item.optInt("ordinal", i), i))
        }
        fun pick(filter: (StoreScreenshot) -> Boolean): List<String> = all
            .filter(filter)
            .sortedWith(compareBy<StoreScreenshot> { it.ordinal }.thenBy { it.index })
            .map { it.url }
            .distinct()
        val tvShots = pick { it.type.contains("TV_SCREENSHOT") }
        if (tvShots.isNotEmpty()) return tvShots.take(MAX_SCREENSHOTS)
        val phoneShots = pick { it.type == "SCREENSHOT" }
        if (phoneShots.isNotEmpty()) return phoneShots.take(MAX_SCREENSHOTS)
        return pick { it.type.contains("SCREENSHOT") }.take(MAX_SCREENSHOTS)
    }

    private const val MAX_SCREENSHOTS = 10
}

data class StoreFeed(val title: String, val apps: List<StoreApp>)

data class StoreUpdate(
    val app: StoreApp,
    val installedVersionCode: Long,
    val installedVersionName: String?
)

/** Каталог, проверка обновлений и кэш сведений о приложениях RuStore. */
object RuStoreRepository {
    const val RU_STORE_PACKAGE = "ru.vk.store.tv"

    private const val DETAIL_TTL_MS = 6 * 60 * 60 * 1000L
    private const val FEED_TTL_MS = 10 * 60 * 1000L
    private const val UPDATES_TTL_MS = 60 * 1000L

    private val FEED_QUERIES = listOf(
        "тв", "кино", "видео", "кинотеатр", "браузер",
        "игры", "музыка", "радио", "погода", "файловый менеджер"
    )

    private data class InstalledVer(val versionCode: Long, val versionName: String?)

    private val detailMemory = ConcurrentHashMap<String, Pair<Long, StoreApp?>>()

    @Volatile
    private var diskLoaded = false

    @Volatile
    private var feedCache: Pair<Long, List<StoreFeed>>? = null

    @Volatile
    private var updatesCache: Pair<Long, List<StoreUpdate>>? = null

    fun isRuStoreInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(RU_STORE_PACKAGE, 0)
        true
    } catch (_: Exception) {
        false
    }

    private fun installedPackageMap(context: Context): Map<String, InstalledVer> {
        val pm = context.packageManager
        val pkgs = LinkedHashSet<String>()
        for (category in listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER)) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
            try {
                pm.queryIntentActivities(intent, 0).forEach { ri ->
                    ri.activityInfo?.packageName?.let { pkgs.add(it) }
                }
            } catch (_: Exception) {
            }
        }
        pkgs.add(RU_STORE_PACKAGE)
        pkgs.remove(context.packageName)
        val out = HashMap<String, InstalledVer>()
        for (pkg in pkgs) {
            try {
                val pi = pm.getPackageInfo(pkg, 0)
                val vc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pi.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    pi.versionCode.toLong()
                }
                out[pkg] = InstalledVer(vc, pi.versionName)
            } catch (_: Exception) {
            }
        }
        return out
    }

    fun installedVersions(context: Context): Map<String, Long> =
        installedPackageMap(context).mapValues { it.value.versionCode }

    fun installedVersionCode(context: Context, packageName: String): Long? =
        installedPackageMap(context)[packageName]?.versionCode

    fun installedVersionName(context: Context, packageName: String): String? =
        installedPackageMap(context)[packageName]?.versionName

    fun openApp(context: Context, packageName: String): Boolean {
        val pm = context.packageManager
        val intent = try {
            pm.getLeanbackLaunchIntentForPackage(packageName)
        } catch (_: Exception) {
            null
        } ?: try {
            pm.getLaunchIntentForPackage(packageName)
        } catch (_: Exception) {
            null
        } ?: return false
        return try {
            context.startActivity(
                Intent(intent).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                )
            )
            AppRepository.recordLaunch(context, packageName)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Открывает карточку приложения в приложении RuStore по deep-link
     * (rustore://apps.rustore.ru/app/<package>), а не на сайте. Если RuStore не установлен
     * или не принял ссылку — открывает сайт как запасной вариант.
     */
    fun openInRuStore(context: Context, packageName: String): Boolean {
        val pm = context.packageManager
        fun tryStart(intent: Intent): Boolean = try {
            context.startActivity(
                Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        } catch (_: Throwable) {
            false
        }
        if (isRuStoreInstalled(context)) {
            val deepLink = Intent(Intent.ACTION_VIEW, Uri.parse("rustore://apps.rustore.ru/app/$packageName"))
                .setPackage(RU_STORE_PACKAGE)
            if (tryStart(deepLink)) return true
            val launch = try {
                pm.getLaunchIntentForPackage(RU_STORE_PACKAGE)
            } catch (_: Exception) {
                null
            }
            if (launch != null && tryStart(launch)) return true
        }
        return tryStart(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.rustore.ru/catalog/app/$packageName"))
        )
    }

    // ------------------------------------------------------------- disk cache

    private fun cacheFile(context: Context): File =
        File(context.applicationContext.filesDir, "store_details_cache_v2.json")

    private fun ensureDiskLoaded(context: Context) {
        if (diskLoaded) return
        synchronized(this) {
            if (diskLoaded) return
            try {
                val file = cacheFile(context)
                if (file.exists() && file.length() > 0L) {
                    val root = JSONObject(file.readText())
                    val now = System.currentTimeMillis()
                    val keys = root.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val entry = root.optJSONObject(key) ?: continue
                        val ts = entry.optLong("ts")
                        if (ts <= 0L || now - ts > DETAIL_TTL_MS) continue
                        val app = entry.optJSONObject("app")?.let { StoreApp.fromJson(it) }
                        detailMemory[key] = ts to app
                    }
                }
            } catch (_: Throwable) {
            }
            diskLoaded = true
        }
    }

    private fun saveDisk(context: Context) {
        try {
            val file = cacheFile(context)
            val root = JSONObject()
            val now = System.currentTimeMillis()
            detailMemory.forEach { (pkg, pair) ->
                if (now - pair.first <= DETAIL_TTL_MS) {
                    val entry = JSONObject().put("ts", pair.first)
                    pair.second?.let { entry.put("app", it.toJson()) }
                    root.put(pkg, entry)
                }
            }
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(root.toString())
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) tmp.delete()
        } catch (_: Throwable) {
        }
    }

    fun cachedFeed(): List<StoreFeed> =
        feedCache?.takeIf { System.currentTimeMillis() - it.first <= FEED_TTL_MS }?.second.orEmpty()

    fun cachedUpdates(): List<StoreUpdate> =
        updatesCache?.takeIf { System.currentTimeMillis() - it.first <= UPDATES_TTL_MS }?.second.orEmpty()

    fun cachedDetails(context: Context, packageName: String): StoreApp? {
        ensureDiskLoaded(context)
        return detailMemory[packageName]?.second
    }

    private sealed class DetailsResult {
        data class Ok(val app: StoreApp?) : DetailsResult()
        object Error : DetailsResult()
    }

    private fun fetchDetails(context: Context, packageName: String): DetailsResult {
        return try {
            DetailsResult.Ok(RuStoreApi.details(context, packageName))
        } catch (_: Throwable) {
            DetailsResult.Error
        }
    }

    suspend fun details(context: Context, packageName: String, force: Boolean = false): StoreApp? =
        withContext(Dispatchers.IO) {
            ensureDiskLoaded(context)
            val now = System.currentTimeMillis()
            if (!force) {
                detailMemory[packageName]?.let { (ts, app) ->
                    if (now - ts <= DETAIL_TTL_MS) return@withContext app
                }
            }
            when (val result = fetchDetails(context, packageName)) {
                is DetailsResult.Ok -> {
                    detailMemory[packageName] = now to result.app
                    saveDisk(context)
                    result.app
                }
                DetailsResult.Error -> detailMemory[packageName]?.second
            }
        }

    suspend fun loadFeed(context: Context, force: Boolean = false): List<StoreFeed> =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            if (!force) {
                feedCache?.let { (ts, feed) ->
                    if (now - ts <= FEED_TTL_MS && feed.isNotEmpty()) return@withContext feed
                }
            }
            val result = buildFeed(context)
            if (result.isNotEmpty()) feedCache = now to result
            result
        }

    private suspend fun buildFeed(context: Context): List<StoreFeed> = coroutineScope {
        val deferred = FEED_QUERIES.associateWith { q ->
            async {
                try {
                    RuStoreApi.search(context, q, pageSize = 12)
                } catch (_: Throwable) {
                    emptyList()
                }
            }
        }
        val byQuery = deferred.mapValues { (_, d) -> d.await() }
        val allLists = FEED_QUERIES.map { byQuery[it].orEmpty() }
        val all = mergeStoreApps(allLists, limit = 240)
        val popularPool = all.filter { (it.rating ?: 0.0) >= 4.0 }.ifEmpty { all }
        val popular = popularPool
            .sortedWith(
                compareByDescending<StoreApp> { it.rating ?: 0.0 }
                    .thenByDescending { it.downloadsText?.length ?: 0 }
            )
            .take(18)

        val rows = ArrayList<StoreFeed>()
        if (popular.isNotEmpty()) rows.add(StoreFeed("ПОПУЛЯРНОЕ В RUSTORE", popular))
        fun addRow(title: String, vararg queries: String, limit: Int = 14) {
            val apps = mergeStoreApps(queries.map { byQuery[it].orEmpty() }, limit = limit)
            if (apps.isNotEmpty()) rows.add(StoreFeed(title, apps))
        }
        addRow("КИНО И ТВ", "кино", "тв", limit = 16)
        addRow("ВИДЕО И КИНОТЕАТРЫ", "видео", "кинотеатр")
        addRow("БРАУЗЕРЫ", "браузер", limit = 10)
        addRow("ИГРЫ", "игры")
        addRow("МУЗЫКА И РАДИО", "музыка", "радио", limit = 12)
        addRow("ПОЛЕЗНОЕ", "погода", "файловый менеджер", limit = 10)
        rows
    }

    private fun mergeStoreApps(lists: List<List<StoreApp>>, limit: Int): List<StoreApp> {
        val seen = LinkedHashMap<String, StoreApp>()
        for (list in lists) {
            for (app in list) {
                val old = seen[app.packageName]
                if (old == null) {
                    seen[app.packageName] = app
                } else {
                    seen[app.packageName] = old.copy(
                        rating = old.rating ?: app.rating,
                        iconUrl = old.iconUrl ?: app.iconUrl,
                        downloadsText = old.downloadsText ?: app.downloadsText,
                        shortDescription = old.shortDescription.ifBlank { app.shortDescription },
                        screenshots = old.screenshots.ifEmpty { app.screenshots }
                    )
                }
                if (seen.size >= limit) return seen.values.toList()
            }
        }
        return seen.values.toList()
    }

    suspend fun checkUpdates(context: Context, force: Boolean = false): List<StoreUpdate> =
        withContext(Dispatchers.IO) {
            ensureDiskLoaded(context)
            val now = System.currentTimeMillis()
            if (!force) {
                updatesCache?.let { (ts, updates) ->
                    if (now - ts <= UPDATES_TTL_MS) return@withContext updates
                }
            }
            val installed = installedPackageMap(context)
            val semaphore = Semaphore(6)
            val updates = coroutineScope {
                installed.entries.map { (pkg, ver) ->
                    async {
                        semaphore.withPermit {
                            val cached = detailMemory[pkg]
                            val fresh = cached != null && now - cached.first <= DETAIL_TTL_MS
                            val app: StoreApp? = if (fresh) {
                                cached!!.second
                            } else {
                                when (val result = fetchDetails(context, pkg)) {
                                    is DetailsResult.Ok -> {
                                        detailMemory[pkg] = now to result.app
                                        result.app
                                    }
                                    DetailsResult.Error -> cached?.second
                                }
                            }
                            if (app != null && app.appId > 0L && app.versionCode > ver.versionCode &&
                                (app.minSdk <= 0 || app.minSdk <= Build.VERSION.SDK_INT)
                            ) {
                                StoreUpdate(app, ver.versionCode, ver.versionName)
                            } else {
                                null
                            }
                        }
                    }
                }.awaitAll().filterNotNull().sortedBy { it.app.name.lowercase(Locale.ROOT) }
            }
            saveDisk(context)
            updatesCache = now to updates
            updates
        }

    fun invalidateUpdates() {
        updatesCache = null
    }
}
