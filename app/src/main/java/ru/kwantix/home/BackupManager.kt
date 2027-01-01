package ru.kwantix.home

import android.content.Context
import android.net.Uri
import android.util.Base64
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Резервная копия настроек лаунчера в одном JSON-файле через SAF:
 * все SharedPreferences (с типами значений), локальные IPTV-плейлисты и
 * пользовательские баннеры. Тяжёлый кэш телепрограммы не копируется.
 */
object BackupManager {
    private const val FORMAT = "kwantix-backup"
    private const val FORMAT_VERSION = 1
    private val SKIP_PREFS = setOf("kwantix_sleep_timer")

    data class BackupResult(val ok: Boolean, val message: String)

    fun suggestedFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        return "KwantixTVHome-backup-$stamp.json"
    }

    fun export(context: Context, uri: Uri): BackupResult = try {
        val app = context.applicationContext ?: context
        val root = JSONObject()
        root.put("format", FORMAT)
        root.put("version", FORMAT_VERSION)
        root.put("created_at", System.currentTimeMillis())
        root.put("app_version", BuildConfig.VERSION_NAME)

        // ---- SharedPreferences
        val prefsDir = File(app.applicationInfo.dataDir, "shared_prefs")
        val names = sortedSetOf<String>()
        prefsDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".xml")) names.add(f.name.removeSuffix(".xml"))
        }
        val prefsJson = JSONObject()
        var prefsCount = 0
        for (name in names) {
            if (name in SKIP_PREFS) continue
            val all = try {
                app.getSharedPreferences(name, Context.MODE_PRIVATE).all
            } catch (_: Throwable) {
                emptyMap()
            }
            if (all.isEmpty()) continue
            val obj = JSONObject()
            for ((key, value) in all) {
                val entry = encodePref(value) ?: continue
                obj.put(key, entry)
            }
            if (obj.length() > 0) {
                prefsJson.put(name, obj)
                prefsCount++
            }
        }
        root.put("prefs", prefsJson)

        // ---- IPTV playlists
        val iptvJson = JSONObject()
        var playlistCount = 0
        val iptvDir = File(app.filesDir, "iptv")
        iptvDir.listFiles()?.forEach { f ->
            if (!f.isFile) return@forEach
            val n = f.name
            val allowed = (n.startsWith("pl_") || n.startsWith("cache_")) && n.endsWith(".m3u")
            if (allowed) {
                iptvJson.put(n, Base64.encodeToString(f.readBytes(), Base64.NO_WRAP))
                playlistCount++
            }
        }
        root.put("iptv", iptvJson)

        // ---- Custom banners
        val bannersJson = JSONObject()
        var bannerCount = 0
        val bannersDir = File(app.filesDir, "banners")
        bannersDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".jpg") && f.length() > 0L) {
                bannersJson.put(f.name, Base64.encodeToString(f.readBytes(), Base64.NO_WRAP))
                bannerCount++
            }
        }
        root.put("banners", bannersJson)

        val bytes = root.toString(2).toByteArray(Charsets.UTF_8)
        val out = app.contentResolver.openOutputStream(uri, "wt")
            ?: return BackupResult(false, "Не удалось открыть файл для записи")
        out.use { it.write(bytes) }
        BackupResult(
            true,
            "Копия сохранена: настроек $prefsCount, плейлистов $playlistCount, баннеров $bannerCount"
        )
    } catch (e: Throwable) {
        BackupResult(false, "Не удалось сохранить копию: ${e.message ?: "ошибка"}")
    }

    fun restore(context: Context, uri: Uri): BackupResult = try {
        val app = context.applicationContext ?: context
        val text = app.contentResolver.openInputStream(uri)?.use {
            it.readBytes().toString(Charsets.UTF_8)
        } ?: return BackupResult(false, "Не удалось прочитать файл")
        if (text.length > 80 * 1024 * 1024) {
            return BackupResult(false, "Файл резервной копии слишком большой")
        }
        val root = JSONObject(text)
        if (root.optString("format") != FORMAT) {
            return BackupResult(false, "Это не файл резервной копии Kwantix TV Home")
        }
        if (root.optInt("version", 0) > FORMAT_VERSION) {
            return BackupResult(false, "Копия создана более новой версией приложения")
        }

        // ---- SharedPreferences: очищаем существующие и записываем из копии
        val backupPrefs = root.optJSONObject("prefs") ?: JSONObject()
        val existing = sortedSetOf<String>()
        val prefsDir = File(app.applicationInfo.dataDir, "shared_prefs")
        prefsDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".xml")) existing.add(f.name.removeSuffix(".xml"))
        }
        val allNames = sortedSetOf<String>()
        allNames.addAll(existing)
        allNames.addAll(backupPrefs.keys().asSequence().toList())
        prefsDir.mkdirs()
        for (name in allNames) {
            if (name in SKIP_PREFS) continue
            val editor = app.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            editor.clear()
            val obj = backupPrefs.optJSONObject(name)
            if (obj != null) {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val entry = obj.optJSONObject(key) ?: continue
                    decodePref(editor, key, entry)
                }
            }
            editor.commit()
        }
        // Таймер сна не восстанавливаем, чтобы не сработал сразу после запуска.
        app.getSharedPreferences("kwantix_sleep_timer", Context.MODE_PRIVATE)
            .edit().clear().commit()

        // ---- IPTV files
        val iptvDir = File(app.filesDir, "iptv").apply { mkdirs() }
        iptvDir.listFiles()?.forEach { f ->
            val n = f.name
            if (n.startsWith("pl_") || n.startsWith("cache_") || n.startsWith("epg_cache.json")) {
                f.delete()
            }
        }
        var playlistCount = 0
        val iptvJson = root.optJSONObject("iptv") ?: JSONObject()
        val iptvKeys = iptvJson.keys()
        while (iptvKeys.hasNext()) {
            val name = iptvKeys.next()
            val safe = (name.startsWith("pl_") || name.startsWith("cache_")) &&
                name.endsWith(".m3u") && !name.contains('/') && !name.contains('\\')
            if (!safe) continue
            val bytes = try {
                Base64.decode(iptvJson.optString(name), Base64.DEFAULT)
            } catch (_: Throwable) {
                continue
            }
            if (bytes.isNotEmpty()) {
                File(iptvDir, name).writeBytes(bytes)
                playlistCount++
            }
        }

        // ---- Banners
        val bannersDir = File(app.filesDir, "banners").apply { mkdirs() }
        bannersDir.listFiles()?.forEach { it.delete() }
        var bannerCount = 0
        val bannersJson = root.optJSONObject("banners") ?: JSONObject()
        val bannerKeys = bannersJson.keys()
        while (bannerKeys.hasNext()) {
            val name = bannerKeys.next()
            val safe = name.endsWith(".jpg") && !name.contains('/') && !name.contains('\\')
            if (!safe) continue
            val bytes = try {
                Base64.decode(bannersJson.optString(name), Base64.DEFAULT)
            } catch (_: Throwable) {
                continue
            }
            if (bytes.isNotEmpty()) {
                File(bannersDir, name).writeBytes(bytes)
                bannerCount++
            }
        }

        // Сбрасываем кэши, чтобы интерфейс и IPTV подхватили восстановленные данные.
        AppRepository.invalidateCachesAfterRestore()
        IptvRepository.clearCaches(app)
        BackupResult(
            true,
            "Восстановлено: настроек ${backupPrefs.length()}, плейлистов $playlistCount, баннеров $bannerCount"
        )
    } catch (e: Throwable) {
        BackupResult(false, "Не удалось восстановить копию: ${e.message ?: "ошибка"}")
    }

    private fun encodePref(value: Any?): JSONObject? = when (value) {
        is String -> JSONObject().put("t", "s").put("v", value)
        is Int -> JSONObject().put("t", "i").put("v", value)
        is Long -> JSONObject().put("t", "l").put("v", value)
        is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
        is Boolean -> JSONObject().put("t", "b").put("v", value)
        is Set<*> -> {
            val arr = JSONArray()
            value.forEach { item -> if (item != null) arr.put(item.toString()) }
            JSONObject().put("t", "ss").put("v", arr)
        }
        else -> null
    }

    @Suppress("DEPRECATION")
    private fun decodePref(
        editor: android.content.SharedPreferences.Editor,
        key: String,
        entry: JSONObject
    ) {
        when (entry.optString("t")) {
            "s" -> editor.putString(key, entry.optString("v", ""))
            "i" -> editor.putInt(key, entry.optInt("v", 0))
            "l" -> editor.putLong(key, entry.optLong("v", 0L))
            "f" -> editor.putFloat(key, entry.optDouble("v", 0.0).toFloat())
            "b" -> editor.putBoolean(key, entry.optBoolean("v", false))
            "ss" -> {
                val arr = entry.optJSONArray("v") ?: JSONArray()
                val set = HashSet<String>()
                for (i in 0 until arr.length()) set.add(arr.optString(i))
                editor.putStringSet(key, set)
            }
        }
    }
}
