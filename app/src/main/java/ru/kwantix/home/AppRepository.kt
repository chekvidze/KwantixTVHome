package ru.kwantix.home

import android.app.AppOpsManager
import android.app.role.RoleManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.media.tv.TvContract
import android.net.Uri
import android.os.Build
import android.os.Process
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import java.text.Collator
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Служебные IPTV-приложения не показываем в списке «Приложения»: плеер уже встроен в лаунчер. */
private val CHANNEL_APP_PACKAGES = setOf("ru.kwantix.channels", "io.kwantix.iptv")

data class HomeChannel(
    val id: Int,
    val name: String,
    val group: String = "",
    val url: String,
    val logo: String? = null,
    val tvgId: String? = null,
    val currentTitle: String? = null,
    val currentDesc: String? = null,
    val currentStart: Long = 0L,
    val currentEnd: Long = 0L,
    val userAgent: String? = null,
    val referer: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val epgKey: String = iptvChannelKey(url, name)
)

/** Плейлист, добавленный в самом лаунчере (ссылка или файл M3U). */
data class PlaylistInfo(
    val id: String,
    val name: String,
    val url: String? = null,
    val file: Boolean = false,
    val active: Boolean = false
)

/** Карточка в разделе «Рекомендации»: канал TIF, рекомендация Watch Next / Preview или канал встроенного IPTV. */
data class RecommendationChannel(
    val key: String,
    val name: String,
    val subtitle: String? = null,
    val imageUri: String? = null,
    val logoUri: String? = null,
    val packageName: String = "",
    val intentUri: String? = null,
    val directUrl: String? = null,
    val watchNext: WatchNextItem? = null,
    val recommended: Boolean = false
)

/** Группа рекомендаций: приложение (иконка + название) и его каналы. */
data class RecommendationGroup(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap? = null,
    val channels: List<RecommendationChannel> = emptyList()
)
private const val PREFS = "kwantix_home_stats"
private const val KEY_USAGE_PROMPTED = "usage_prompted"
private const val KEY_TV_PROMPTED = "tv_listings_prompted"
private const val KEY_HIDDEN = "hidden_apps"
private const val KEY_GAMES = "game_apps"
private const val KEY_GAMES_EXCLUDED = "game_apps_excluded"
private const val KEY_CUSTOM_LABEL_PREFIX = "custom_label_"
private const val KEY_REC_HIDDEN = "recommendation_hidden_channels"
private const val KEY_HOME_ORDER = "home_app_order"
const val TV_LISTINGS_PERMISSION = "android.permission.READ_TV_LISTINGS"

private const val DEFAULT_ACCENT = 0xFF4C9AFF.toInt()

data class AppItem(
    val packageName: String,
    val label: String,
    val launchIntent: Intent,
    val icon: ImageBitmap?,
    val banner: ImageBitmap?,
    val accentArgb: Int,
    val hasCustomBanner: Boolean = false,
    val originalLabel: String = label,
    val isGame: Boolean = false
)

data class WatchNextItem(
    val id: Long,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val posterUri: String?,
    val intentUri: String?,
    val accentArgb: Int,
    val progress: Float? = null,
    val watchNextType: Int = -1,
    val episodeTitle: String? = null,
    val engagement: Long = 0L
)

data class RankedApp(
    val app: AppItem,
    val usageMs: Long,
    val launches: Int,
    val isLatestToday: Boolean,
    val lastUsedTs: Long = 0L,
    val todayMs: Long = 0L
)

/** One item of the merged "Недавнее" row: either an app or a "Досмотреть" card. */
data class RecentEntry(
    val timestamp: Long = 0L,
    val app: RankedApp? = null,
    val watch: WatchNextItem? = null
)

enum class FeaturedKind { Channels, WatchNext, App }

/** Big hero card on the home screen: a movie from channels, a Watch Next title or an app. */
data class FeaturedItem(
    val kind: FeaturedKind,
    val title: String,
    val description: String? = null,
    val meta: String? = null,
    val badge: String? = null,
    val posterUri: String? = null,
    val accentArgb: Int = DEFAULT_ACCENT,
    val actionLabel: String = "Смотреть",
    val packageName: String? = null,
    val intentUri: String? = null,
    val app: AppItem? = null,
    val watchNext: WatchNextItem? = null
)

data class LauncherData(
    val ranked: List<RankedApp> = emptyList(),
    val usageAccess: Boolean = false,
    val watchNext: List<WatchNextItem> = emptyList(),
    val games: List<RankedApp> = emptyList(),
    val hiddenApps: List<AppItem> = emptyList(),
    val featured: FeaturedItem? = null,
    val recent: List<RecentEntry> = emptyList(),
    val homeOrder: List<String> = emptyList(),
    val recommendations: List<RecommendationGroup> = emptyList(),
    val gamePackages: Set<String> = emptySet(),
    val totalPlayedTodayMs: Long = 0L,
    val gameExcluded: Set<String> = emptySet()
)

data class ChannelsInfo(
    val installed: Boolean = false,
    val label: String = "Kwantix TV",
    val icon: ImageBitmap? = null,
    val packageName: String = "",
    val channels: List<HomeChannel> = emptyList(),
    val playlistLoaded: Boolean = false,
    val playlistCount: Int = 0,
    val activePlaylist: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    // Встроенный IPTV-плеер лаунчера: собственные плейлисты и телепрограмма.
    val playlists: List<PlaylistInfo> = emptyList(),
    val activePlaylistId: String = "",
    val epgUrl: String = "",
    val epgLoading: Boolean = false,
    val epgUpdatedAt: Long = 0L,
    val epgError: String? = null,
    val playlistError: String? = null,
    val needsSync: Boolean = false,
    val syncing: Boolean = false,
    val source: String = ""
)

object AppRepository {
    private data class Visual(val icon: ImageBitmap?, val banner: ImageBitmap?, val accentArgb: Int)
    private data class WatchCandidate(
        val item: WatchNextItem,
        val dedupeKey: String,
        val priority: Int,
        val engagement: Long,
        val order: Int
    )
    private data class LocalStats(val counts: Map<String, Int>, val lastTs: Map<String, Long>)
    private data class SystemUsage(
        val totalMs: Map<String, Long> = emptyMap(),
        val todayMs: Map<String, Long> = emptyMap(),
        val lastToday: Pair<String, Long>? = null,
        val lastUsed: Map<String, Long> = emptyMap()
    )

    private val cache = ConcurrentHashMap<String, Visual>()
    private val cacheStamp = ConcurrentHashMap<String, Long>()
    private val customBannerCache = ConcurrentHashMap<String, ImageBitmap>()

    private val fallbackAccents = intArrayOf(
        0xFF4C9AFF.toInt(), 0xFF3D7BFF.toInt(), 0xFF35B8E8.toInt(),
        0xFF2BC7B4.toInt(), 0xFFFF6B6B.toInt(), 0xFF5C7CFA.toInt(),
        0xFFF2C94C.toInt(), 0xFFFF8A3D.toInt()
    )

    // ---------------------------------------------------------------- prefs

    fun recordLaunch(context: Context, packageName: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prev = prefs.getInt("c_$packageName", 0)
        prefs.edit()
            .putInt("c_$packageName", prev + 1)
            .putLong("t_$packageName", System.currentTimeMillis())
            .apply()
    }

    /** Сбрасывает кэши иконок/баннеров после восстановления резервной копии. */
    fun invalidateCachesAfterRestore() {
        cache.clear()
        cacheStamp.clear()
        customBannerCache.clear()
    }

    fun resetLocalStats(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        prefs.all.keys
            .filter { it.startsWith("c_") || it.startsWith("t_") }
            .forEach { editor.remove(it) }
        editor.apply()
    }

    fun wasUsagePrompted(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_USAGE_PROMPTED, false)

    fun markUsagePrompted(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_USAGE_PROMPTED, true).apply()
    }

    fun hiddenPackages(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_HIDDEN, emptySet())?.toSet() ?: emptySet()

    fun hideApp(context: Context, packageName: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = prefs.getStringSet(KEY_HIDDEN, emptySet()).orEmpty().toMutableSet()
        next.add(packageName)
        prefs.edit().putStringSet(KEY_HIDDEN, next).apply()
    }

    fun unhideApp(context: Context, packageName: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = prefs.getStringSet(KEY_HIDDEN, emptySet()).orEmpty().toMutableSet()
        next.remove(packageName)
        prefs.edit().putStringSet(KEY_HIDDEN, next).apply()
    }

    fun customLabel(context: Context, packageName: String): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_LABEL_PREFIX + packageName, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    fun setCustomLabel(context: Context, packageName: String, label: String?) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val clean = label?.trim()?.takeIf { it.isNotEmpty() }
        if (clean == null) {
            prefs.edit().remove(KEY_CUSTOM_LABEL_PREFIX + packageName).apply()
        } else {
            prefs.edit().putString(KEY_CUSTOM_LABEL_PREFIX + packageName, clean).apply()
        }
    }

    fun recommendationHiddenKeys(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_REC_HIDDEN, emptySet())?.toSet() ?: emptySet()

    fun setRecommendationHidden(context: Context, key: String, hidden: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = prefs.getStringSet(KEY_REC_HIDDEN, emptySet()).orEmpty().toMutableSet()
        if (hidden) next.add(key) else next.remove(key)
        prefs.edit().putStringSet(KEY_REC_HIDDEN, next).apply()
    }

    fun clearRecommendationHidden(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_REC_HIDDEN).apply()
    }

    fun gamePackages(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_GAMES, emptySet())?.toSet() ?: emptySet()

    // ------------------------------------------------------ home tile order

    fun homeOrder(context: Context): List<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_HOME_ORDER, null)
            .orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    fun setHomeOrder(context: Context, packages: List<String>) {
        val value = packages
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(",")
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HOME_ORDER, value)
            .apply()
    }

    fun resetHomeOrder(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_HOME_ORDER)
            .apply()
    }

    fun setGame(context: Context, packageName: String, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = prefs.getStringSet(KEY_GAMES, emptySet()).orEmpty().toMutableSet()
        val excluded = prefs.getStringSet(KEY_GAMES_EXCLUDED, emptySet()).orEmpty().toMutableSet()
        if (enabled) {
            next.add(packageName)
            excluded.remove(packageName)
        } else {
            next.remove(packageName)
        }
        prefs.edit()
            .putStringSet(KEY_GAMES, next)
            .putStringSet(KEY_GAMES_EXCLUDED, excluded)
            .apply()
    }

    /** Скрывает/возвращает в раздел «Игры» приложение, которое Android сам помечает как игру. */
    fun setGameExcluded(context: Context, packageName: String, excluded: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = prefs.getStringSet(KEY_GAMES_EXCLUDED, emptySet()).orEmpty().toMutableSet()
        val included = prefs.getStringSet(KEY_GAMES, emptySet()).orEmpty().toMutableSet()
        if (excluded) {
            next.add(packageName)
            included.remove(packageName)
        } else {
            next.remove(packageName)
        }
        prefs.edit()
            .putStringSet(KEY_GAMES_EXCLUDED, next)
            .putStringSet(KEY_GAMES, included)
            .apply()
    }

    fun hasTvListingsAccess(context: Context): Boolean {
        return try {
            context.checkSelfPermission(TV_LISTINGS_PERMISSION) ==
                PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
            false
        }
    }

    fun wasTvListingsPrompted(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_TV_PROMPTED, false)

    fun markTvListingsPrompted(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_TV_PROMPTED, true).apply()
    }

    // ------------------------------------------------------------- launching

    fun launchWatchNext(context: Context, item: WatchNextItem): Boolean {
        val attempts = ArrayList<Intent>(2)
        val uri = item.intentUri?.trim().orEmpty()
        if (uri.isNotEmpty()) {
            try {
                val parsed = Intent.parseUri(uri, Intent.URI_INTENT_SCHEME)
                parsed.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (parsed.getPackage() == null && parsed.component == null &&
                    item.packageName.isNotBlank()
                ) {
                    parsed.setPackage(item.packageName)
                }
                attempts.add(parsed)
            } catch (_: Exception) {
            }
        }
        try {
            val pm = context.packageManager
            val launch = try {
                pm.getLeanbackLaunchIntentForPackage(item.packageName)
            } catch (_: Exception) {
                null
            } ?: try {
                pm.getLaunchIntentForPackage(item.packageName)
            } catch (_: Exception) {
                null
            }
            if (launch != null) {
                attempts.add(
                    Intent(launch).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        } catch (_: Exception) {
        }
        for (intent in attempts) {
            try {
                context.startActivity(intent)
                recordLaunch(context, item.packageName)
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    fun launchFeatured(context: Context, item: FeaturedItem): Boolean {
        when (item.kind) {
            FeaturedKind.App -> {
                item.app?.let { return launchApp(context, it) }
            }
            FeaturedKind.WatchNext -> {
                item.watchNext?.let { return launchWatchNext(context, it) }
            }
            FeaturedKind.Channels -> {
                val uri = item.intentUri?.trim().orEmpty()
                if (uri.isNotEmpty()) {
                    try {
                        val parsed = Intent.parseUri(uri, Intent.URI_INTENT_SCHEME)
                        parsed.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        if (parsed.getPackage() == null && parsed.component == null &&
                            !item.packageName.isNullOrBlank()
                        ) {
                            parsed.setPackage(item.packageName)
                        }
                        context.startActivity(parsed)
                        if (!item.packageName.isNullOrBlank()) {
                            recordLaunch(context, item.packageName!!)
                        }
                        return true
                    } catch (_: Exception) {
                    }
                }
                val pkg = item.packageName?.trim().orEmpty()
                if (pkg.isNotEmpty()) {
                    val launch = try {
                        context.packageManager.getLeanbackLaunchIntentForPackage(pkg)
                    } catch (_: Exception) {
                        null
                    } ?: try {
                        context.packageManager.getLaunchIntentForPackage(pkg)
                    } catch (_: Exception) {
                        null
                    }
                    if (launch != null) {
                        try {
                            context.startActivity(
                                Intent(launch).addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK or
                                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                                )
                            )
                            recordLaunch(context, pkg)
                            return true
                        } catch (_: Exception) {
                        }
                    }
                }
                return false
            }
        }
        return false
    }

    fun launchApp(context: Context, app: AppItem): Boolean {
        // Быстрый путь: интент уже собран при загрузке приложений, с нужными флагами.
        // Копия Intent не создаётся; при сбое пробуем свежий интент из PackageManager.
        val cached = app.launchIntent
        cached.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            context.startActivity(cached)
            recordLaunch(context, app.packageName)
            true
        } catch (_: Exception) {
            try {
                val pm = context.packageManager
                val fresh = (try {
                    pm.getLeanbackLaunchIntentForPackage(app.packageName)
                } catch (_: Exception) {
                    null
                } ?: try {
                    pm.getLaunchIntentForPackage(app.packageName)
                } catch (_: Exception) {
                    null
                }) ?: return false
                fresh.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                context.startActivity(fresh)
                recordLaunch(context, app.packageName)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    fun loadChannelsInfo(context: Context): ChannelsInfo = IptvRepository.loadChannelsInfo(context)

    // ---------------------------------------------------------- custom banner

    private fun bannerDir(context: Context): File =
        File(context.filesDir, "banners").apply { mkdirs() }

    private fun customBannerFile(context: Context, packageName: String): File =
        File(bannerDir(context), "$packageName.jpg")

    fun hasCustomBanner(context: Context, packageName: String): Boolean {
        val f = customBannerFile(context, packageName)
        return f.exists() && f.length() > 0L
    }

    /** Decodes the picked image, resizes it to a reasonable banner size and stores it in filesDir/banners. */
    fun setCustomBanner(context: Context, packageName: String, uri: Uri): Boolean {
        return try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 1024 &&
                bounds.outHeight / (sample * 2) >= 512
            ) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return false

            val maxW = 768
            val scaled = if (decoded.width > maxW) {
                val h = (decoded.height.toLong() * maxW / decoded.width).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, maxW, h, true)
            } else {
                decoded
            }
            // Flatten onto the launcher's dark blue so transparent PNGs don't turn black in JPEG.
            val flat = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(flat)
            canvas.drawColor(android.graphics.Color.rgb(10, 21, 40))
            canvas.drawBitmap(scaled, 0f, 0f, null)

            val dir = bannerDir(context)
            val tmp = File(dir, "$packageName.jpg.tmp")
            FileOutputStream(tmp).use { out ->
                flat.compress(Bitmap.CompressFormat.JPEG, 88, out)
            }
            val target = File(dir, "$packageName.jpg")
            if (target.exists()) target.delete()
            val ok = tmp.renameTo(target)
            if (!ok) {
                tmp.delete()
                return false
            }
            customBannerCache.remove(packageName)
            cache.remove(packageName)
            cacheStamp.remove(packageName)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun clearCustomBanner(context: Context, packageName: String) {
        try {
            customBannerCache.remove(packageName)
            File(bannerDir(context), "$packageName.jpg").delete()
            File(bannerDir(context), "$packageName.jpg.tmp").delete()
            cache.remove(packageName)
            cacheStamp.remove(packageName)
        } catch (_: Throwable) {
        }
    }

    private fun loadCustomBanner(context: Context, packageName: String): ImageBitmap? {
        customBannerCache[packageName]?.let { return it }
        val file = customBannerFile(context, packageName)
        if (!file.exists() || file.length() <= 0L) return null
        return try {
            val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: run {
                file.delete()
                return null
            }
            val image = bmp.asImageBitmap()
            customBannerCache[packageName] = image
            image
        } catch (_: Throwable) {
            null
        }
    }

    // ------------------------------------------------------------- access

    fun hasUsageAccess(context: Context): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    fun isDefaultLauncher(context: Context): Boolean {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rm = context.getSystemService(Context.ROLE_SERVICE) as? RoleManager
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                    return rm.isRoleHeld(RoleManager.ROLE_HOME)
                }
            }
        } catch (_: Exception) {
        }
        return try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            resolved?.activityInfo?.packageName == context.packageName
        } catch (_: Exception) {
            false
        }
    }

    // ---------------------------------------------------------------- load

    suspend fun load(context: Context): LauncherData = coroutineScope {
        val now = System.currentTimeMillis()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val hidden = prefs.getStringSet(KEY_HIDDEN, emptySet())?.toSet() ?: emptySet()
        val gamePkgs = prefs.getStringSet(KEY_GAMES, emptySet())?.toSet() ?: emptySet()
        val gameExcluded = prefs.getStringSet(KEY_GAMES_EXCLUDED, emptySet())?.toSet() ?: emptySet()

        val installed = loadInstalled(context).filterNot { it.packageName in CHANNEL_APP_PACKAGES }
        val visibleInstalled = installed.filter { it.packageName !in hidden }
        val visiblePackages = visibleInstalled.mapTo(HashSet()) { it.packageName }
        val visibleMap = visibleInstalled.associateBy { it.packageName }
        val local = loadLocalStats(context)
        val usageAccess = hasUsageAccess(context)

        val usageJob = async(Dispatchers.IO) {
            if (usageAccess) loadSystemUsage(context, visiblePackages, now) else SystemUsage()
        }
        val watchJob = async(Dispatchers.IO) {
            if (hasTvListingsAccess(context)) {
                try {
                    loadWatchNext(context, visibleMap, hidden)
                } catch (_: Throwable) {
                    emptyList()
                }
            } else {
                emptyList()
            }
        }
        // Рекомендации приложений (RuTube, YouTube, Okko, Wink и др.) для главного экрана.
        val recsJob = async(Dispatchers.IO) {
            if (hasTvListingsAccess(context)) {
                try {
                    loadRecommendations(context, includeIptv = false)
                } catch (_: Throwable) {
                    emptyList()
                }
            } else {
                emptyList()
            }
        }

        val system = usageJob.await()
        val watchNext = watchJob.await()
        val recommendations = recsJob.await()

        val startToday = startOfDay(now)
        var latestPkg: String? = null
        var latestTs = 0L
        system.lastToday?.let { (pkg, ts) ->
            if (pkg in visiblePackages && ts > latestTs && ts >= startToday) {
                latestTs = ts
                latestPkg = pkg
            }
        }
        local.lastTs.forEach { (pkg, ts) ->
            if (pkg in visiblePackages && ts > latestTs && ts >= startToday) {
                latestTs = ts
                latestPkg = pkg
            }
        }

        val lastUsed = HashMap<String, Long>()
        system.lastUsed.forEach { (pkg, ts) ->
            if (pkg in visiblePackages && ts > 0L) lastUsed[pkg] = ts
        }
        local.lastTs.forEach { (pkg, ts) ->
            if (pkg in visiblePackages && ts > (lastUsed[pkg] ?: 0L)) lastUsed[pkg] = ts
        }

        val hasSystemTime = system.totalMs.values.any { it > 0L }
        val collator = Collator.getInstance(Locale("ru"))
        val base = visibleInstalled.map { app ->
            RankedApp(
                app = app,
                usageMs = system.totalMs[app.packageName] ?: 0L,
                launches = local.counts[app.packageName] ?: 0,
                isLatestToday = app.packageName == latestPkg,
                lastUsedTs = lastUsed[app.packageName] ?: 0L,
                todayMs = system.todayMs[app.packageName] ?: 0L
            )
        }
        val comparator = Comparator<RankedApp> { a, b ->
            var c = if (hasSystemTime) b.usageMs.compareTo(a.usageMs) else 0
            if (c == 0) c = b.launches.compareTo(a.launches)
            if (c == 0) c = collator.compare(a.app.label, b.app.label)
            c
        }
        val sorted = base.sortedWith(comparator)
        val ranked = if (latestPkg != null) {
            sorted.sortedBy { if (it.app.packageName == latestPkg) 0 else 1 }
        } else {
            sorted
        }

        val gameComparator = Comparator<RankedApp> { a, b ->
            val c = b.todayMs.compareTo(a.todayMs)
            if (c != 0) c else collator.compare(a.app.label, b.app.label)
        }
        // В разделе «Игры» — все установленные игры (Android помечает их category=GAME),
        // кроме скрытых вручную, плюс приложения, отмеченные вручную.
        val games = base
            .filter {
                val pkg = it.app.packageName
                (it.app.isGame && pkg !in gameExcluded) || pkg in gamePkgs
            }
            .sortedWith(gameComparator)
        val totalPlayedTodayMs = games.sumOf { it.todayMs }

        val hiddenApps = installed
            .filter { it.packageName in hidden }
            .sortedWith { a, b -> collator.compare(a.label, b.label) }

        // «Недавнее» — только приложения. Рекомендации приложений показываются
        // отдельным рядом на главном экране (вместо блока «Досмотреть»).
        val recentRaw = ArrayList<RecentEntry>()
        ranked.forEach { app ->
            recentRaw.add(RecentEntry(timestamp = app.lastUsedTs, app = app))
        }
        recentRaw.sortWith(compareByDescending { it.timestamp })
        val recent = ArrayList<RecentEntry>()
        var appAdded = 0
        for (entry in recentRaw) {
            if (recent.size >= 16) break
            if (entry.app != null && appAdded < 10) {
                recent.add(entry)
                appAdded++
            }
        }

        // Вместо «Досмотреть» (Watch Next) на главной — рекомендации приложений.
        val featured: FeaturedItem? = null

        LauncherData(
            ranked = ranked,
            usageAccess = usageAccess,
            watchNext = watchNext,
            games = games,
            hiddenApps = hiddenApps,
            featured = featured,
            recent = recent,
            homeOrder = homeOrder(context),
            recommendations = recommendations,
            gamePackages = gamePkgs,
            totalPlayedTodayMs = totalPlayedTodayMs,
            gameExcluded = gameExcluded
        )
    }

    private fun pickFeaturedWatchNext(watchNext: List<WatchNextItem>): FeaturedItem? {
        val withPoster = watchNext.filter { !it.posterUri.isNullOrBlank() }
        val pick = withPoster.maxByOrNull { it.engagement } ?: return null
        val ep = pick.episodeTitle?.trim().orEmpty()
        val showEp = ep.isNotEmpty() &&
            !pick.title.lowercase(Locale.ROOT).contains(ep.lowercase(Locale.ROOT))
        val metaParts = ArrayList<String>(3)
        metaParts.add(pick.appLabel)
        if (showEp) metaParts.add(ep)
        metaParts.add("Продолжить просмотр")
        return FeaturedItem(
            kind = FeaturedKind.WatchNext,
            title = pick.title,
            description = "Продолжите просмотр в приложении «${pick.appLabel}» с того места, где остановились.",
            meta = metaParts.joinToString(" · "),
            badge = "ДОСМОТРЕТЬ",
            posterUri = pick.posterUri,
            accentArgb = pick.accentArgb,
            actionLabel = "Смотреть",
            packageName = pick.packageName,
            watchNext = pick
        )
    }

    private fun featuredFromApp(hero: RankedApp): FeaturedItem {
        val description = when {
            hero.isLatestToday -> "Последнее открытое сегодня приложение."
            hero.usageMs >= 60_000L -> "Самое частое приложение — ${formatDuration(hero.usageMs)} за 30 дней."
            hero.launches > 0 -> "Часто открываемое приложение."
            else -> "Запускайте приложения — они появятся здесь."
        }
        val metaParts = ArrayList<String>(3)
        if (hero.isLatestToday) metaParts.add("Открыто сегодня")
        if (hero.usageMs >= 60_000L) metaParts.add("${formatDuration(hero.usageMs)} за 30 дней")
        return FeaturedItem(
            kind = FeaturedKind.App,
            title = hero.app.label,
            description = description,
            meta = metaParts.joinToString(" · ").ifEmpty { "Приложение" },
            badge = if (hero.isLatestToday) "ПОСЛЕДНЕЕ" else "ЧАСТО ИСПОЛЬЗУЕМОЕ",
            posterUri = null,
            accentArgb = hero.app.accentArgb,
            actionLabel = "Открыть",
            packageName = hero.app.packageName,
            app = hero.app
        )
    }

    private fun loadWatchNext(
        context: Context,
        apps: Map<String, AppItem>,
        hidden: Set<String>,
        maxItems: Int = 12,
        includeWatchlist: Boolean = false
    ): List<WatchNextItem> {
        val pm = context.packageManager
        val resolver = context.contentResolver
        val projection = arrayOf(
            "_id",
            "package_name",
            "title",
            "episode_title",
            "season_display_number",
            "episode_display_number",
            "poster_art_uri",
            "thumbnail_uri",
            "intent_uri",
            "watch_next_type",
            "last_engagement_time_utc_millis",
            "duration_millis",
            "last_playback_position_millis",
            "transient"
        )
        val candidates = ArrayList<WatchCandidate>()
        var cursor: Cursor? = null
        try {
            cursor = resolver.query(
                TvContract.WatchNextPrograms.CONTENT_URI,
                projection,
                null,
                null,
                null
            )
            if (cursor != null) {
                val idxId = cursor.getColumnIndex("_id")
                val idxPkg = cursor.getColumnIndex("package_name")
                val idxTitle = cursor.getColumnIndex("title")
                val idxEpisodeTitle = cursor.getColumnIndex("episode_title")
                val idxSeason = cursor.getColumnIndex("season_display_number")
                val idxEpisode = cursor.getColumnIndex("episode_display_number")
                val idxPoster = cursor.getColumnIndex("poster_art_uri")
                val idxThumb = cursor.getColumnIndex("thumbnail_uri")
                val idxIntent = cursor.getColumnIndex("intent_uri")
                val idxType = cursor.getColumnIndex("watch_next_type")
                val idxEngagement = cursor.getColumnIndex("last_engagement_time_utc_millis")
                val idxDuration = cursor.getColumnIndex("duration_millis")
                val idxPosition = cursor.getColumnIndex("last_playback_position_millis")
                val idxTransient = cursor.getColumnIndex("transient")
                val labelCache = HashMap<String, String?>()
                var order = 0
                while (cursor.moveToNext()) {
                    order++
                    if (idxPkg < 0) continue
                    val pkg = cursor.getString(idxPkg)?.takeIf { it.isNotBlank() } ?: continue
                    if (pkg in hidden) continue
                    if (idxTransient >= 0 && !cursor.isNull(idxTransient) &&
                        cursor.getInt(idxTransient) != 0
                    ) {
                        continue
                    }
                    val type = if (idxType >= 0 && !cursor.isNull(idxType)) {
                        cursor.getInt(idxType)
                    } else {
                        -1
                    }
                    // WATCH_NEXT_TYPE_WATCHLIST (3) is a saved item, not "continue watching".
                    if (!includeWatchlist && type == 3) continue
                    val rawTitle = if (idxTitle >= 0) cursor.getString(idxTitle) else null
                    val episodeTitle = if (idxEpisodeTitle >= 0) cursor.getString(idxEpisodeTitle) else null
                    val season = if (idxSeason >= 0) cursor.getString(idxSeason) else null
                    val episode = if (idxEpisode >= 0) cursor.getString(idxEpisode) else null
                    val displayTitle = composeWatchTitle(rawTitle, episodeTitle, season, episode)
                        .ifBlank { "Продолжить просмотр" }

                    val label: String? = if (labelCache.containsKey(pkg)) {
                        labelCache[pkg]
                    } else {
                        val resolved = apps[pkg]?.label ?: try {
                            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                        } catch (_: Exception) {
                            null
                        }
                        labelCache[pkg] = resolved
                        resolved
                    }
                    if (label.isNullOrBlank()) continue

                    val posterUri = (if (idxPoster >= 0) cursor.getString(idxPoster) else null)
                        ?.takeIf { it.isNotBlank() }
                        ?: (if (idxThumb >= 0) cursor.getString(idxThumb) else null)
                            ?.takeIf { it.isNotBlank() }
                    val intentUri = (if (idxIntent >= 0) cursor.getString(idxIntent) else null)
                        ?.takeIf { it.isNotBlank() }
                    val duration = if (idxDuration >= 0 && !cursor.isNull(idxDuration)) {
                        cursor.getLong(idxDuration)
                    } else {
                        0L
                    }
                    val position = if (idxPosition >= 0 && !cursor.isNull(idxPosition)) {
                        cursor.getLong(idxPosition)
                    } else {
                        0L
                    }
                    val progress = if (duration in 1L..172_800_000L && position in 1L until duration) {
                        (position.toFloat() / duration.toFloat()).coerceIn(0.02f, 0.98f)
                    } else {
                        null
                    }
                    val engagement = if (idxEngagement >= 0 && !cursor.isNull(idxEngagement)) {
                        cursor.getLong(idxEngagement)
                    } else {
                        0L
                    }
                    val id = if (idxId >= 0 && !cursor.isNull(idxId)) cursor.getLong(idxId) else order.toLong()
                    val priority = when (type) {
                        0 -> 0 // CONTINUE
                        1 -> 1 // NEXT
                        2 -> 2 // NEW
                        else -> 3
                    }
                    val item = WatchNextItem(
                        id = id,
                        packageName = pkg,
                        appLabel = label,
                        title = displayTitle,
                        posterUri = posterUri,
                        intentUri = intentUri,
                        accentArgb = apps[pkg]?.accentArgb ?: fallbackAccent(pkg),
                        progress = progress,
                        watchNextType = type,
                        episodeTitle = episodeTitle?.trim()?.takeIf { it.isNotEmpty() },
                        engagement = engagement
                    )
                    val dedupeKey = if (!rawTitle.isNullOrBlank()) {
                        pkg + "|" + rawTitle.trim().lowercase(Locale.ROOT)
                    } else {
                        pkg + "|" + (intentUri ?: id.toString())
                    }
                    candidates.add(WatchCandidate(item, dedupeKey, priority, engagement, order))
                }
            }
        } catch (_: Throwable) {
            return emptyList()
        } finally {
            try {
                cursor?.close()
            } catch (_: Exception) {
            }
        }

        if (candidates.isEmpty()) return emptyList()
        candidates.sortWith(
            compareBy<WatchCandidate>({ it.priority }, { -it.engagement }, { it.order })
        )
        val unique = LinkedHashMap<String, WatchNextItem>()
        for (candidate in candidates) {
            if (!unique.containsKey(candidate.dedupeKey)) {
                unique[candidate.dedupeKey] = candidate.item
            }
            if (unique.size >= maxItems) break
        }
        return unique.values.toList()
    }

    private fun composeWatchTitle(
        title: String?,
        episodeTitle: String?,
        seasonNumber: String?,
        episodeNumber: String?
    ): String {
        val base = title?.trim().orEmpty()
        var episodePart = episodeTitle?.trim().orEmpty()
        if (episodePart.isEmpty()) {
            val ep = episodeNumber?.trim().orEmpty()
            val season = seasonNumber?.trim().orEmpty()
            if (ep.isNotEmpty() && ep != "0") {
                val seasonPart = if (season.isNotEmpty() && season != "0") "$season сезон " else ""
                episodePart = "$seasonPart$ep серия"
            }
        }
        if (base.isEmpty()) return episodePart
        if (episodePart.isEmpty()) return base
        return if (base.lowercase(Locale.ROOT).contains(episodePart.lowercase(Locale.ROOT))) {
            base
        } else {
            "$base $episodePart"
        }
    }

    private fun loadLocalStats(context: Context): LocalStats {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val counts = HashMap<String, Int>()
        val lastTs = HashMap<String, Long>()
        prefs.all.forEach { (key, value) ->
            when {
                key.startsWith("c_") -> (value as? Int)?.let { counts[key.removePrefix("c_")] = it }
                key.startsWith("t_") -> (value as? Long)?.let { lastTs[key.removePrefix("t_")] = it }
            }
        }
        return LocalStats(counts, lastTs)
    }

    private fun loadSystemUsage(
        context: Context,
        packages: Set<String>,
        now: Long
    ): SystemUsage {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return SystemUsage()
        val totals = HashMap<String, Long>()
        val lastUsed = HashMap<String, Long>()
        try {
            val start30 = now - 30L * 24L * 60L * 60L * 1000L
            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start30, now)
            stats?.forEach { s ->
                val pkg = s.packageName ?: return@forEach
                if (pkg !in packages) return@forEach
                val t = s.totalTimeInForeground
                if (t > 0L) totals[pkg] = (totals[pkg] ?: 0L) + t
                val lu = s.lastTimeUsed
                if (lu > 0L && lu > (lastUsed[pkg] ?: 0L)) lastUsed[pkg] = lu
            }
        } catch (_: Exception) {
        }

        val today = HashMap<String, Long>()
        val active = HashMap<String, Long>()
        var lastPkg: String? = null
        var lastTs = 0L
        try {
            val startToday = startOfDay(now)
            val events = usm.queryEvents(startToday, now)
            if (events != null) {
                val event = UsageEvents.Event()
                fun addActiveTime(pkg: String, ts: Long) {
                    val start = active.remove(pkg) ?: return
                    val d = (ts - start).coerceAtLeast(0L)
                    if (d > 0L) today[pkg] = (today[pkg] ?: 0L) + d
                }
                fun closeAll(ts: Long) {
                    val it = active.entries.iterator()
                    while (it.hasNext()) {
                        val e = it.next()
                        val d = (ts - e.value).coerceAtLeast(0L)
                        if (d > 0L) today[e.key] = (today[e.key] ?: 0L) + d
                        it.remove()
                    }
                }
                while (events.hasNextEvent()) {
                    events.getNextEvent(event)
                    val pkg = event.packageName ?: continue
                    if (pkg !in packages) continue
                    val ts = event.timeStamp
                    when (event.eventType) {
                        UsageEvents.Event.ACTIVITY_RESUMED -> {
                            if (!active.containsKey(pkg)) active[pkg] = ts
                            if (ts > lastTs) {
                                lastTs = ts
                                lastPkg = pkg
                            }
                            if (ts > (lastUsed[pkg] ?: 0L)) lastUsed[pkg] = ts
                        }
                        UsageEvents.Event.ACTIVITY_PAUSED,
                        UsageEvents.Event.ACTIVITY_STOPPED -> addActiveTime(pkg, ts)
                        UsageEvents.Event.SCREEN_NON_INTERACTIVE,
                        UsageEvents.Event.KEYGUARD_SHOWN,
                        UsageEvents.Event.DEVICE_SHUTDOWN,
                        3 /* END_OF_DAY */ -> closeAll(ts)
                    }
                }
                // Still-running sessions (the app in foreground right now).
                active.forEach { (pkg, start) ->
                    val d = (now - start).coerceIn(0L, 24L * 60L * 60L * 1000L)
                    if (d > 0L) today[pkg] = (today[pkg] ?: 0L) + d
                }
            }
        } catch (_: Exception) {
        }
        return SystemUsage(
            totalMs = totals,
            todayMs = today,
            lastToday = lastPkg?.let { it to lastTs },
            lastUsed = lastUsed
        )
    }

    private fun startOfDay(now: Long): Long = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    // -------------------------------------------------------------- apps

    private suspend fun loadInstalled(context: Context): List<AppItem> = coroutineScope {
        val pm = context.packageManager
        val resolved = LinkedHashMap<String, ResolveInfo>()
        val categories = listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER)
        for (category in categories) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
            val list = try {
                pm.queryIntentActivities(intent, 0)
            } catch (_: Exception) {
                emptyList()
            }
            for (ri in list) {
                val ai = ri.activityInfo ?: continue
                val pkg = ai.packageName ?: continue
                if (pkg == context.packageName) continue
                if (!resolved.containsKey(pkg)) resolved[pkg] = ri
            }
        }
        resolved.values.map { ri ->
            async(Dispatchers.IO) { toAppItem(context, pm, ri) }
        }.awaitAll()
    }

    private fun toAppItem(context: Context, pm: PackageManager, ri: ResolveInfo): AppItem {
        val ai = ri.activityInfo
        val pkg = ai.packageName
        val systemLabel = try {
            ri.loadLabel(pm).toString().trim()
        } catch (_: Exception) {
            ""
        }.ifBlank { pkg }
        val label = customLabel(context, pkg) ?: systemLabel

        val appInfo = try {
            pm.getApplicationInfo(pkg, 0)
        } catch (_: Exception) {
            null
        }
        val stamp = try {
            pm.getPackageInfo(pkg, 0).lastUpdateTime
        } catch (_: Exception) {
            0L
        }
        val cached = cache[pkg]
        val visual = if (cached != null && cacheStamp[pkg] == stamp) {
            cached
        } else {
            loadOrBuildVisual(context, pm, pkg, ri, appInfo, stamp)?.also {
                cache[pkg] = it
                cacheStamp[pkg] = stamp
            } ?: Visual(null, null, fallbackAccent(pkg))
        }

        val customBanner = loadCustomBanner(context, pkg)
        val launchIntent = buildLaunchIntent(pm, pkg, ai.name)
        val isGame = appInfo != null && (
            appInfo.category == ApplicationInfo.CATEGORY_GAME ||
                (appInfo.flags and ApplicationInfo.FLAG_IS_GAME) != 0
            )
        return AppItem(
            packageName = pkg,
            label = label,
            launchIntent = launchIntent,
            icon = visual.icon,
            banner = customBanner ?: visual.banner,
            accentArgb = visual.accentArgb,
            hasCustomBanner = customBanner != null,
            originalLabel = systemLabel,
            isGame = isGame
        )
    }

    private fun visualDir(context: Context): File =
        File(context.filesDir, "visuals").apply { mkdirs() }

    private fun decodeFileSafe(file: File): Bitmap? {
        if (!file.exists() || file.length() <= 0L) return null
        return try {
            BitmapFactory.decodeFile(file.absolutePath)
        } catch (_: Throwable) {
            null
        }
    }

    private fun savePng(bitmap: Bitmap, file: File) {
        try {
            val tmp = File(file.parentFile, file.name + ".tmp")
            FileOutputStream(tmp).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) tmp.delete()
        } catch (_: Throwable) {
        }
    }

    private fun loadOrBuildVisual(
        context: Context,
        pm: PackageManager,
        pkg: String,
        ri: ResolveInfo,
        appInfo: android.content.pm.ApplicationInfo?,
        stamp: Long
    ): Visual? {
        val dir = visualDir(context)
        val iconFile = File(dir, "$pkg@@$stamp@@icon.png")
        val bannerFile = File(dir, "$pkg@@$stamp@@banner.png")
        val accentFile = File(dir, "$pkg@@$stamp@@accent")
        if (iconFile.exists() && iconFile.length() > 0L) {
            val iconBmp = decodeFileSafe(iconFile)
            if (iconBmp != null) {
                val bannerBmp = decodeFileSafe(bannerFile)
                val accent = try {
                    accentFile.readText().trim().toIntOrNull()
                } catch (_: Throwable) {
                    null
                } ?: extractAccent(iconBmp) ?: bannerBmp?.let { extractAccent(it) } ?: fallbackAccent(pkg)
                return Visual(iconBmp.asImageBitmap(), bannerBmp?.asImageBitmap(), accent)
            }
        }

        val drawable: Drawable? = try {
            ri.loadIcon(pm) ?: pm.getApplicationIcon(pkg)
        } catch (_: Exception) {
            try {
                pm.getApplicationIcon(pkg)
            } catch (_: Exception) {
                null
            }
        }
        val bitmap = drawable?.let { renderIcon(it, 256) }

        val bannerRes = try {
            ri.activityInfo?.banner?.takeIf { it != 0 }
                ?: appInfo?.banner?.takeIf { it != 0 }
                ?: 0
        } catch (_: Throwable) {
            0
        }
        val bannerBitmap: Bitmap? = if (bannerRes != 0) {
            val bannerDrawable: Drawable? = try {
                pm.getDrawable(pkg, bannerRes, appInfo)
            } catch (_: Throwable) {
                try {
                    appInfo?.loadBanner(pm)
                } catch (_: Throwable) {
                    null
                }
            }
            bannerDrawable?.let { renderBanner(it) }
        } else {
            null
        }

        val chosen = bitmap?.let { extractAccent(it) }
            ?: bannerBitmap?.let { extractAccent(it) }
            ?: fallbackAccent(pkg)

        try {
            // Remove visuals from older versions of this app.
            val oldPrefix = "$pkg@@"
            val newPrefix = "$pkg@@$stamp@@"
            dir.listFiles()?.forEach { f ->
                if (f.name.startsWith(oldPrefix) && !f.name.startsWith(newPrefix)) {
                    f.delete()
                }
            }
            if (bitmap != null) savePng(bitmap, iconFile)
            if (bannerBitmap != null) savePng(bannerBitmap, bannerFile)
            accentFile.writeText(chosen.toString())
        } catch (_: Throwable) {
        }

        if (bitmap == null && bannerBitmap == null) return null
        return Visual(bitmap?.asImageBitmap(), bannerBitmap?.asImageBitmap(), chosen)
    }

    private fun renderBanner(drawable: Drawable): Bitmap? {
        return try {
            val iw = drawable.intrinsicWidth
            val ih = drawable.intrinsicHeight
            val targetW = 384
            val targetH = if (iw > 0 && ih > 0) {
                (targetW.toLong() * ih / iw).toInt().coerceIn(64, 512)
            } else {
                216
            }
            val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, targetW, targetH)
            drawable.draw(canvas)
            bitmap
        } catch (_: Throwable) {
            null
        }
    }

    private fun renderIcon(drawable: Drawable, size: Int): Bitmap? {
        return try {
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
            bitmap
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractAccent(bitmap: Bitmap): Int? {
        val w = bitmap.width
        val h = bitmap.height
        val step = max(1, minOf(w, h) / 48)
        var sr = 0.0
        var sg = 0.0
        var sb = 0.0
        var sw = 0.0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val c = bitmap.getPixel(x, y)
                val alpha = android.graphics.Color.alpha(c)
                if (alpha >= 160) {
                    val r = android.graphics.Color.red(c)
                    val g = android.graphics.Color.green(c)
                    val b = android.graphics.Color.blue(c)
                    val maxC = maxOf(r, g, b)
                    val minC = minOf(r, g, b)
                    val sat = if (maxC == 0) 0f else (maxC - minC).toFloat() / maxC
                    val v = maxC / 255f
                    if (sat >= 0.28f && v >= 0.22f && minC <= 230) {
                        val weight = sat * sat * (0.4f + v)
                        sr += r * weight
                        sg += g * weight
                        sb += b * weight
                        sw += weight
                    }
                }
                x += step
            }
            y += step
        }
        if (sw < 0.5) return null
        val r = (sr / sw).roundToInt().coerceIn(0, 255)
        val g = (sg / sw).roundToInt().coerceIn(0, 255)
        val b = (sb / sw).roundToInt().coerceIn(0, 255)
        val hsv = FloatArray(3)
        android.graphics.Color.RGBToHSV(r, g, b, hsv)
        hsv[1] = max(hsv[1], 0.58f)
        hsv[2] = hsv[2].coerceIn(0.74f, 0.96f)
        return android.graphics.Color.HSVToColor(hsv)
    }

    private fun fallbackAccent(seed: String): Int {
        val index = (seed.hashCode() and 0x7FFFFFFF) % fallbackAccents.size
        return fallbackAccents[index]
    }

    private fun buildLaunchIntent(pm: PackageManager, pkg: String, activityName: String): Intent {
        val intent = try {
            pm.getLeanbackLaunchIntentForPackage(pkg)
        } catch (_: Exception) {
            null
        } ?: try {
            pm.getLaunchIntentForPackage(pkg)
        } catch (_: Exception) {
            null
        } ?: Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setClassName(pkg, activityName)
        }
        return intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )
    }

    private fun appLabelAndIcon(
        pm: PackageManager,
        packageName: String
    ): Pair<String, ImageBitmap?> {
        return try {
            val appInfo = pm.getApplicationInfo(packageName, 0)
            val label = try {
                pm.getApplicationLabel(appInfo).toString()
            } catch (_: Exception) {
                packageName
            }
            val icon = try {
                renderIcon(pm.getApplicationIcon(appInfo), 128)?.asImageBitmap()
            } catch (_: Exception) {
                null
            }
            label.ifBlank { packageName } to icon
        } catch (_: Exception) {
            packageName to null
        }
    }

    /**
     * «Рекомендации»: группы карточек по приложениям.
     * 1. Watch Next и Preview-программы приложений (Wink, YouTube, VK Video и др.).
     * 2. Каналы из Android TV TIF (TvContract.Channels).
     * 3. Каналы встроенного IPTV-плеера лаунчера (M3U + EPG).
     * Группы с рекомендациями идут первыми, затем по числу карточек и названию.
     */
    fun loadRecommendations(
        context: Context,
        includeHidden: Boolean = false,
        includeIptv: Boolean = true
    ): List<RecommendationGroup> {
        val pm = context.packageManager
        val ownPackage = context.packageName
        val tifByPackage = LinkedHashMap<String, MutableList<RecommendationChannel>>()
        val watchByPackage = LinkedHashMap<String, MutableList<RecommendationChannel>>()
        val previewByPackage = LinkedHashMap<String, MutableList<RecommendationChannel>>()
        var tifCount = 0

        if (hasTvListingsAccess(context)) {
            try {
                val projection = arrayOf(
                    TvContract.Channels._ID,
                    TvContract.Channels.COLUMN_PACKAGE_NAME,
                    TvContract.Channels.COLUMN_DISPLAY_NAME,
                    TvContract.Channels.COLUMN_DISPLAY_NUMBER,
                    TvContract.Channels.COLUMN_DESCRIPTION,
                    TvContract.Channels.COLUMN_APP_LINK_ICON_URI,
                    TvContract.Channels.COLUMN_APP_LINK_POSTER_ART_URI,
                    TvContract.Channels.COLUMN_APP_LINK_INTENT_URI,
                    TvContract.Channels.COLUMN_APP_LINK_TEXT,
                    TvContract.Channels.COLUMN_BROWSABLE,
                    TvContract.Channels.COLUMN_TRANSIENT
                )
                context.contentResolver.query(
                    TvContract.Channels.CONTENT_URI,
                    projection,
                    null,
                    null,
                    null
                )?.use { c ->
                    val idIdx = c.getColumnIndex(TvContract.Channels._ID)
                    val pkgIdx = c.getColumnIndex(TvContract.Channels.COLUMN_PACKAGE_NAME)
                    val nameIdx = c.getColumnIndex(TvContract.Channels.COLUMN_DISPLAY_NAME)
                    val numberIdx = c.getColumnIndex(TvContract.Channels.COLUMN_DISPLAY_NUMBER)
                    val descIdx = c.getColumnIndex(TvContract.Channels.COLUMN_DESCRIPTION)
                    val iconIdx = c.getColumnIndex(TvContract.Channels.COLUMN_APP_LINK_ICON_URI)
                    val posterIdx = c.getColumnIndex(TvContract.Channels.COLUMN_APP_LINK_POSTER_ART_URI)
                    val intentIdx = c.getColumnIndex(TvContract.Channels.COLUMN_APP_LINK_INTENT_URI)
                    val linkTextIdx = c.getColumnIndex(TvContract.Channels.COLUMN_APP_LINK_TEXT)
                    val browsableIdx = c.getColumnIndex(TvContract.Channels.COLUMN_BROWSABLE)
                    val transientIdx = c.getColumnIndex(TvContract.Channels.COLUMN_TRANSIENT)

                    fun textAt(idx: Int): String? =
                        if (idx >= 0 && !c.isNull(idx)) {
                            c.getString(idx)?.trim()?.takeIf { it.isNotEmpty() }
                        } else {
                            null
                        }

                    while (c.moveToNext() && tifCount < 400) {
                        val pkg = textAt(pkgIdx) ?: continue
                        if (pkg == ownPackage) continue
                        if (browsableIdx >= 0 && !c.isNull(browsableIdx) && c.getInt(browsableIdx) == 0) continue
                        if (transientIdx >= 0 && !c.isNull(transientIdx) && c.getInt(transientIdx) != 0) continue
                        val id = if (idIdx >= 0 && !c.isNull(idIdx)) c.getLong(idIdx) else tifCount.toLong()
                        val name = textAt(nameIdx) ?: textAt(numberIdx) ?: "Канал"
                        val description = textAt(descIdx)
                        val appLinkText = textAt(linkTextIdx)
                        val poster = textAt(posterIdx)
                        val appLinkIcon = textAt(iconIdx)
                        val logoUri = try {
                            TvContract.Channels.CONTENT_URI.buildUpon()
                                .appendPath(id.toString())
                                .appendPath(TvContract.Channels.Logo.CONTENT_DIRECTORY)
                                .build()
                                .toString()
                        } catch (_: Exception) {
                            null
                        } ?: appLinkIcon
                        val list = tifByPackage.getOrPut(pkg) { ArrayList() }
                        list += RecommendationChannel(
                            key = "tif:$pkg:$id",
                            name = name,
                            subtitle = description ?: appLinkText,
                            imageUri = poster,
                            logoUri = logoUri,
                            packageName = pkg,
                            intentUri = textAt(intentIdx)
                        )
                        tifCount++
                    }
                }
            } catch (_: Throwable) {
                // Нет разрешения READ_TV_LISTINGS или провайдер недоступен — покажем то, что есть.
            }

            // «Досмотреть» и прочие рекомендации приложений (Watch Next).
            try {
                val watchItems = loadWatchNext(
                    context = context,
                    apps = emptyMap(),
                    hidden = emptySet(),
                    maxItems = 120,
                    includeWatchlist = true
                )
                for (item in watchItems) {
                    watchByPackage.getOrPut(item.packageName) { ArrayList() } += RecommendationChannel(
                        key = "watch:${item.packageName}:${item.id}",
                        name = item.title,
                        subtitle = watchNextSubtitle(item),
                        imageUri = item.posterUri,
                        packageName = item.packageName,
                        intentUri = item.intentUri,
                        watchNext = item,
                        recommended = true
                    )
                }
            } catch (_: Throwable) {
            }

            // Preview-программы — ещё один источник рекомендаций Android TV.
            try {
                for (channel in loadPreviewRecommendations(context, pm)) {
                    previewByPackage.getOrPut(channel.packageName) { ArrayList() } += channel
                }
            } catch (_: Throwable) {
            }
        }

        val packages = LinkedHashSet<String>()
        packages.addAll(tifByPackage.keys)
        packages.addAll(watchByPackage.keys)
        packages.addAll(previewByPackage.keys)

        val groups = ArrayList<RecommendationGroup>()
        for (pkg in packages) {
            if (pkg == ownPackage) continue
            val seenTitles = HashSet<String>()
            val channels = ArrayList<RecommendationChannel>()
            for (channel in watchByPackage[pkg].orEmpty() + previewByPackage[pkg].orEmpty()) {
                val titleKey = channel.name.trim().lowercase(Locale.ROOT)
                if (titleKey.isNotEmpty() && !seenTitles.add(titleKey)) continue
                channels += channel
            }
            tifByPackage[pkg]?.let { channels.addAll(it) }
            if (channels.isEmpty()) continue
            val (label, icon) = appLabelAndIcon(pm, pkg)
            groups += RecommendationGroup(
                packageName = pkg,
                label = label,
                icon = icon,
                channels = channels
            )
        }

        if (includeIptv) {
            try {
                val info = loadChannelsInfo(context)
                if (info.channels.isNotEmpty()) {
                    val pkg = context.packageName
                    groups.removeAll { it.packageName == pkg }
                    val iptvChannels = info.channels.map { channel ->
                        RecommendationChannel(
                            key = "iptv:$pkg:${channel.url}",
                            name = channel.name,
                            subtitle = channel.currentTitle?.takeIf { it.isNotBlank() } ?: "Прямой эфир",
                            imageUri = null,
                            logoUri = channel.logo,
                            packageName = pkg,
                            directUrl = channel.url
                        )
                    }
                    groups += RecommendationGroup(
                        packageName = pkg,
                        label = "Kwantix TV",
                        icon = null,
                        channels = iptvChannels
                    )
                }
            } catch (_: Throwable) {
            }
        }

        val hidden = if (includeHidden) emptySet() else recommendationHiddenKeys(context)
        val visibleGroups = if (hidden.isEmpty()) {
            groups
        } else {
            groups.mapNotNull { group ->
                val channels = group.channels.filterNot { it.key in hidden }
                if (channels.isEmpty()) null else group.copy(channels = channels)
            }
        }

        val collator = Collator.getInstance(Locale("ru"))
        return visibleGroups.sortedWith(
            compareByDescending<RecommendationGroup> { group ->
                group.channels.any { it.recommended }
            }
                .thenByDescending { it.channels.size }
                .thenComparator { a, b -> collator.compare(a.label, b.label) }
        )
    }

    private fun watchNextSubtitle(item: WatchNextItem): String {
        val base = when (item.watchNextType) {
            0 -> "Продолжить просмотр"
            1 -> "Следующая серия"
            2 -> "Новинка"
            3 -> "Из списка просмотра"
            else -> "Рекомендация"
        }
        val percent = item.progress?.let { " · ${(it * 100).toInt()}%" } ?: ""
        return base + percent
    }

    /** Preview-программы (рекомендации Android TV) из приложений. */
    private fun loadPreviewRecommendations(
        context: Context,
        pm: PackageManager
    ): List<RecommendationChannel> {
        val ownPackage = context.packageName
        val out = ArrayList<RecommendationChannel>()
        val seen = HashSet<String>()
        val installed = HashMap<String, Boolean>()

        fun isInstalled(pkg: String): Boolean = installed.getOrPut(pkg) {
            try {
                pm.getApplicationInfo(pkg, 0)
                true
            } catch (_: Exception) {
                false
            }
        }

        val projection = arrayOf(
            "_id",
            "package_name",
            "title",
            "short_description",
            "poster_art_uri",
            "thumbnail_uri",
            "intent_uri",
            "transient",
            "browsable"
        )
        try {
            context.contentResolver.query(
                TvContract.PreviewPrograms.CONTENT_URI,
                projection,
                null,
                null,
                null
            )?.use { c ->
                val idIdx = c.getColumnIndex("_id")
                val pkgIdx = c.getColumnIndex("package_name")
                val titleIdx = c.getColumnIndex("title")
                val descIdx = c.getColumnIndex("short_description")
                val posterIdx = c.getColumnIndex("poster_art_uri")
                val thumbIdx = c.getColumnIndex("thumbnail_uri")
                val intentIdx = c.getColumnIndex("intent_uri")
                val transientIdx = c.getColumnIndex("transient")
                val browsableIdx = c.getColumnIndex("browsable")

                fun textAt(idx: Int): String? =
                    if (idx >= 0 && !c.isNull(idx)) {
                        c.getString(idx)?.trim()?.takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }

                var order = 0
                while (c.moveToNext() && out.size < 120) {
                    order++
                    val pkg = textAt(pkgIdx) ?: continue
                    if (pkg == ownPackage || !isInstalled(pkg)) continue
                    if (transientIdx >= 0 && !c.isNull(transientIdx) && c.getInt(transientIdx) != 0) continue
                    if (browsableIdx >= 0 && !c.isNull(browsableIdx) && c.getInt(browsableIdx) == 0) continue
                    val title = textAt(titleIdx) ?: continue
                    val titleKey = "$pkg|${title.lowercase(Locale.ROOT)}"
                    if (!seen.add(titleKey)) continue
                    val id = if (idIdx >= 0 && !c.isNull(idIdx)) c.getLong(idIdx) else order.toLong()
                    out += RecommendationChannel(
                        key = "preview:$pkg:$id",
                        name = title,
                        subtitle = textAt(descIdx),
                        imageUri = textAt(posterIdx) ?: textAt(thumbIdx),
                        packageName = pkg,
                        intentUri = textAt(intentIdx),
                        recommended = true
                    )
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    /** Открывает карточку из «Рекомендаций»: Watch Next — в приложении, IPTV — в плеере, TIF — по intent. */
    fun openRecommendationChannel(context: Context, channel: RecommendationChannel): Boolean {
        channel.watchNext?.let { item ->
            if (launchWatchNext(context, item)) return true
        }
        val intentUri = channel.intentUri?.takeIf { it.isNotBlank() }
        if (intentUri != null) {
            try {
                val intent = Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                if (channel.packageName.isNotBlank()) recordLaunch(context, channel.packageName)
                return true
            } catch (_: Throwable) {
            }
        }
        if (channel.packageName.isNotBlank()) {
            return RuStoreRepository.openApp(context, channel.packageName)
        }
        return false
    }
}

object PosterLoader {
    private val cache = object : LruCache<String, ImageBitmap>(28 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            value.width * value.height * 4
    }

    fun cached(uri: String): ImageBitmap? = cache.get(uri)

    internal fun posterDir(context: Context): File =
        File(context.filesDir, "posters").apply { mkdirs() }

    internal fun diskFile(context: Context, uri: String): File {
        val name = Integer.toHexString(uri.hashCode()) + "_" + uri.length + ".img"
        return File(posterDir(context), name)
    }

    fun load(context: Context, uri: String): ImageBitmap? {
        cache.get(uri)?.let { return it }
        val file = try {
            diskFile(context, uri)
        } catch (_: Throwable) {
            null
        }
        if (file != null && file.exists() && file.length() > 0L) {
            val diskBytes = try {
                file.readBytes()
            } catch (_: Throwable) {
                null
            }
            if (diskBytes != null && diskBytes.isNotEmpty()) {
                val decoded = decodeSampledBytes(diskBytes)
                if (decoded != null) {
                    val image = decoded.asImageBitmap()
                    cache.put(uri, image)
                    return image
                }
            }
        }
        val bytes = try {
            openBytes(context, uri)
        } catch (_: Throwable) {
            null
        } ?: return null
        if (bytes.isEmpty()) return null
        val bitmap = decodeSampledBytes(bytes) ?: return null
        if (file != null) {
            try {
                val tmp = File(file.parentFile, file.name + ".tmp")
                FileOutputStream(tmp).use { it.write(bytes) }
                if (file.exists()) file.delete()
                if (!tmp.renameTo(file)) tmp.delete()
            } catch (_: Throwable) {
            }
        }
        val image = bitmap.asImageBitmap()
        cache.put(uri, image)
        return image
    }

    internal fun decodeSampledBytes(bytes: ByteArray, maxDim: Int = 0): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return null
            var sample = 1
            if (maxDim > 0) {
                // Для логотипов каналов: минимально достаточный размер (256 px и т.п.),
                // чтобы не держать в памяти полноразмерные картинки.
                while (maxOf(w, h) / (sample * 2) >= maxDim) sample *= 2
            } else {
                while ((w / (sample * 2) >= 640 && h / (sample * 2) >= 360) ||
                    maxOf(w, h) / (sample * 2) >= 1024
                ) {
                    sample *= 2
                }
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inMutable = false
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Throwable) {
            null
        }
    }

    internal fun openBytes(context: Context, uri: String): ByteArray? {
        return when {
            uri.startsWith("content://") || uri.startsWith("android.resource://") ->
                context.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() }

            uri.startsWith("file://") -> {
                val path = Uri.parse(uri).path ?: return null
                FileInputStream(path).use { it.readBytes() }
            }

            uri.startsWith("/") -> FileInputStream(uri).use { it.readBytes() }

            uri.startsWith("http://") || uri.startsWith("https://") ->
                openHttpBytes(context, uri)

            else -> null
        }
    }

    private const val MAX_IMAGE_BYTES = 12 * 1024 * 1024
    private const val MAX_IMAGE_REDIRECTS = 6

    private val relaxedSslSocketFactory: SSLSocketFactory? by lazy {
        try {
            val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            })
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, trustAll, SecureRandom())
            ctx.socketFactory
        } catch (_: Throwable) {
            null
        }
    }

    private fun isTlsFailure(e: Throwable): Boolean {
        var cur: Throwable? = e
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur is javax.net.ssl.SSLException || cur is java.security.cert.CertificateException) return true
            val msg = cur.message.orEmpty().lowercase(Locale.ROOT)
            if (msg.contains("ssl") || msg.contains("certificate") || msg.contains("handshake")) return true
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun readLimitedImage(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > MAX_IMAGE_BYTES) throw IOException("Файл слишком большой")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun openHttpBytes(context: Context, rawUri: String): ByteArray? {
        var current = rawUri
        var redirects = 0
        var relaxedTls = false
        while (true) {
            val proto = current.substringBefore("://", "").lowercase(Locale.ROOT)
            if (proto != "http" && proto != "https") return null
            val conn = try {
                URL(current).openConnection() as? HttpURLConnection
            } catch (_: Throwable) {
                null
            } ?: return null
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", BROWSER_USER_AGENT)
            conn.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            conn.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
            if (conn is HttpsURLConnection) {
                try {
                    if (RuStoreTls.isRuStoreHost(conn.url.host)) RuStoreTls.configure(context, conn)
                    if (relaxedTls) {
                        relaxedSslSocketFactory?.let { conn.sslSocketFactory = it }
                        conn.hostnameVerifier = HostnameVerifier { _, _ -> true }
                    }
                } catch (_: Throwable) {
                }
            }
            val code = try {
                conn.responseCode
            } catch (e: Exception) {
                try {
                    conn.disconnect()
                } catch (_: Exception) {
                }
                if (!relaxedTls && current.startsWith("https://", ignoreCase = true) && isTlsFailure(e)) {
                    relaxedTls = true
                    continue
                }
                return null
            }
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")?.trim().orEmpty()
                try {
                    conn.disconnect()
                } catch (_: Exception) {
                }
                if (location.isEmpty()) return null
                redirects++
                if (redirects > MAX_IMAGE_REDIRECTS) return null
                val next = try {
                    URL(URL(current), location).toString()
                } catch (_: Exception) {
                    return null
                }
                if (!next.startsWith("http://", ignoreCase = true) &&
                    !next.startsWith("https://", ignoreCase = true)
                ) return null
                current = next
                continue
            }
            if (code !in 200..299) {
                try {
                    conn.disconnect()
                } catch (_: Exception) {
                }
                return null
            }
            try {
                val bytes = conn.inputStream.use { readLimitedImage(it) }
                try {
                    conn.disconnect()
                } catch (_: Exception) {
                }
                return bytes
            } catch (e: Exception) {
                try {
                    conn.disconnect()
                } catch (_: Exception) {
                }
                if (!relaxedTls && current.startsWith("https://", ignoreCase = true) && isTlsFailure(e)) {
                    relaxedTls = true
                    continue
                }
                return null
            }
        }
    }
}

/**
 * Облегчённый загрузчик логотипов каналов: уменьшенное декодирование (до 256 px),
 * отдельный LRU-кэш и лимит параллельных загрузок, чтобы быстрая прокрутка сетки
 * «Каналов» не упиралась в декодирование и сеть.
 */
object LogoLoader {
    private const val MAX_DIM = 256
    private val cache = object : LruCache<String, ImageBitmap>(18 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            value.width * value.height * 4
    }
    private val limiter = Semaphore(3)

    fun cached(uri: String): ImageBitmap? = cache.get(uri)

    suspend fun load(context: Context, uri: String): ImageBitmap? {
        cache.get(uri)?.let { return it }
        return limiter.withPermit {
            cache.get(uri)?.let { return@withPermit it }
            val image = withContext(Dispatchers.IO) {
                loadBlocking(context.applicationContext, uri)
            }
            if (image != null) cache.put(uri, image)
            image
        }
    }

    private fun loadBlocking(context: Context, uri: String): ImageBitmap? {
        val file = try {
            PosterLoader.diskFile(context, uri)
        } catch (_: Throwable) {
            null
        }
        if (file != null && file.exists() && file.length() > 0L) {
            val diskBytes = try {
                file.readBytes()
            } catch (_: Throwable) {
                null
            }
            if (diskBytes != null && diskBytes.isNotEmpty()) {
                PosterLoader.decodeSampledBytes(diskBytes, MAX_DIM)?.let {
                    return it.asImageBitmap()
                }
            }
        }
        val bytes = try {
            PosterLoader.openBytes(context, uri)
        } catch (_: Throwable) {
            null
        } ?: return null
        if (bytes.isEmpty()) return null
        val bitmap = PosterLoader.decodeSampledBytes(bytes, MAX_DIM) ?: return null
        if (file != null) {
            try {
                val tmp = File(file.parentFile, file.name + ".tmp")
                FileOutputStream(tmp).use { it.write(bytes) }
                if (file.exists()) file.delete()
                if (!tmp.renameTo(file)) tmp.delete()
            } catch (_: Throwable) {
            }
        }
        return bitmap.asImageBitmap()
    }
}
