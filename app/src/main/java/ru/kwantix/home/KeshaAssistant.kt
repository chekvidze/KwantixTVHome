package ru.kwantix.home

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

data class KeshaTvAction(val type: String, val value: String)

data class KeshaReply(
    val text: String,
    val action: KeshaTvAction? = null,
    val error: Boolean = false
)

data class KeshaChatMessage(
    val role: String,
    val text: String,
    val error: Boolean = false,
    val needsPlugin: Boolean = false
)

object KeshaAssistant {
    private const val MAX_HISTORY = 10

    fun buildSystemPrompt(settings: KeshaSettings): String {
        val name = settings.displayName
        val user = settings.userName.trim()
        val form = if (settings.addressForm == "вы") "на «вы»" else "на «ты»"
        val address = if (user.isNotEmpty()) {
            "Пользователя зовут $user. Обращайся к нему $form."
        } else {
            "Обращайся к пользователю $form."
        }
        return buildString {
            append("Ты — $name, дружелюбный ИИ-помощник в лаунчере Kwantix TV Home для Android TV. ")
            append("Отвечай кратко и по-русски. $address\n")
            append("Ты помогаешь искать информацию, советовать фильмы и приложения, отвечать на вопросы и управлять телевизором.\n")
            append("Если пользователь просит выполнить действие на телевизоре (открыть приложение, открыть ссылку, ")
            append("нажать кнопку, изменить громкость, переключить канал, вернуться домой и т.п.), ")
            append("ответь ТОЛЬКО валидным JSON без пояснений и без markdown:\n")
            append("{\"tv\":{\"type\":\"open_app|open_url|key|volume|shell\",\"value\":\"...\"}}\n")
            append("Для key используй value: home, back, up, down, left, right, ok, menu, play_pause, volume_up, volume_down, mute, power. ")
            append("Для open_app — название приложения или пакет; для open_url — URL http/https; ")
            append("для volume — число 0-100 или up/down/mute; для shell — команда adb shell.\n")
            append("Если действие не связано с управлением ТВ — отвечай обычным текстом.\n")
            if (settings.customPrompt.isNotBlank()) {
                append("\nДополнительные инструкции от пользователя:\n")
                append(settings.customPrompt.trim())
                append('\n')
            }
        }
    }

    fun looksLikeTvControl(text: String): Boolean {
        val q = text.lowercase().replace('ё', 'е')
        val verbs = listOf(
            "включи", "выключи", "открой", "запусти", "переключи", "нажми",
            "поставь на паузу", "сделай громче", "сделай тише", "убавь звук",
            "прибавь звук", "увеличь звук", "уменьши звук", "вернись домой",
            "на главную", "вернись назад", "установи приложение", "найди приложение",
            "открой приложение", "запусти приложение", "управляй телевизором",
            "управление телевизором", "выйди из приложения"
        )
        if (verbs.any { q.contains(it) }) return true
        if (Regex("(громкость|звук).*(тише|громче|включ|выключ|убав|прибав|увелич)").containsMatchIn(q)) return true
        if (Regex("(канал).*(переключ|следующ|предыдущ|включ)").containsMatchIn(q)) return true
        return false
    }

    fun ask(
        settings: KeshaSettings,
        history: List<KeshaChatMessage>,
        query: String
    ): KeshaReply {
        if (!settings.configured) {
            return KeshaReply(
                "Кеша ещё не настроен. Откройте «Настройки» → «НейроПомощник „Кеша“» и отсканируйте QR-код, чтобы указать провайдера, API-ключ и модель.",
                error = true
            )
        }
        val endpoint = settings.baseUrl.trimEnd('/') + "/chat/completions"
        val body = JSONObject()
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", buildSystemPrompt(settings)))
        history.filter { !it.error && it.role in listOf("user", "assistant") }
            .takeLast(MAX_HISTORY)
            .forEach { msg ->
                messages.put(JSONObject().put("role", msg.role).put("content", msg.text))
            }
        messages.put(JSONObject().put("role", "user").put("content", query))
        body.put("model", settings.model)
        body.put("messages", messages)
        body.put("stream", false)
        body.put("temperature", 0.4)

        val conn = try {
            (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 90_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "KwantixTVHome/${BuildConfig.VERSION_NAME} Kesha")
                if (settings.apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer ${settings.apiKey}")
                }
            }
        } catch (e: Throwable) {
            return KeshaReply("Не удалось подключиться к API: ${e.message ?: "ошибка сети"}", error = true)
        }

        return try {
            conn.outputStream.use { out ->
                out.write(body.toString().toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                return KeshaReply(httpErrorMessage(code, raw), error = true)
            }
            val root = try {
                JSONObject(raw)
            } catch (_: Exception) {
                return KeshaReply("API вернул некорректный ответ", error = true)
            }
            val choices = root.optJSONArray("choices")
            if (choices == null || choices.length() == 0) {
                val err = root.optJSONObject("error")?.optString("message").orEmpty()
                return KeshaReply(err.ifBlank { "Модель не вернула ответ" }, error = true)
            }
            val message = choices.optJSONObject(0)?.optJSONObject("message")
            var content = extractContent(message?.opt("content"))
            if (content.isBlank()) content = extractContent(message?.opt("reasoning_content"))
            if (content.isBlank()) content = choices.optJSONObject(0)?.optString("text").orEmpty()
            if (content.isBlank()) return KeshaReply("Модель вернула пустой ответ", error = true)
            parseReply(content)
        } catch (e: Throwable) {
            KeshaReply("Не удалось получить ответ от API: ${e.message ?: "ошибка сети"}", error = true)
        } finally {
            conn.disconnect()
        }
    }

    private fun extractContent(value: Any?): String {
        return when (value) {
            null -> ""
            is String -> value
            is JSONArray -> buildString {
                for (i in 0 until value.length()) {
                    val part = value.optJSONObject(i)
                    if (part != null) append(part.optString("text"))
                }
            }
            is JSONObject -> value.optString("text")
            else -> value.toString()
        }
    }

    private fun httpErrorMessage(code: Int, raw: String): String {
        val errText = try {
            val root = JSONObject(raw)
            val err = root.opt("error")
            when (err) {
                is JSONObject -> err.optString("message").ifBlank { err.toString() }
                is String -> err
                else -> root.optString("message")
            }
        } catch (_: Exception) {
            ""
        }
        val detail = errText.ifBlank { raw.take(200) }
        return when {
            code == 401 || code == 403 ->
                "API отклонил ключ (HTTP $code). Проверьте API-ключ и провайдера в настройках Кеши."
            code == 429 && detail.contains("Free", ignoreCase = true) ->
                "Бесплатная модель OpenCode работает только внутри OpenCode. Укажите API-ключ OpenCode Go/Console или другого провайдера в настройках Кеши."
            code == 429 -> "Слишком много запросов (HTTP 429). Попробуйте чуть позже."
            else -> "API вернул ошибку HTTP $code" + if (detail.isNotBlank()) ": $detail" else ""
        }
    }

    private fun parseReply(content: String): KeshaReply {
        val trimmed = content.trim()
        val jsonCandidate = extractJsonObject(trimmed)
        if (jsonCandidate != null) {
            try {
                val obj = JSONObject(jsonCandidate)
                val tv = obj.optJSONObject("tv")
                if (tv != null) {
                    val type = tv.optString("type").trim()
                    val value = tv.optString("value").trim()
                    if (type.isNotEmpty()) {
                        val before = trimmed.replace(jsonCandidate, "").trim()
                        return KeshaReply(
                            text = before.ifBlank { "Выполняю…" },
                            action = KeshaTvAction(type, value)
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }
        return KeshaReply(trimmed)
    }

    private fun extractJsonObject(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null
        val end = text.lastIndexOf('}')
        if (end <= start) return null
        return text.substring(start, end + 1)
    }
}

object KeshaTvControl {
    fun execute(context: Context, action: KeshaTvAction): String {
        val app = context.applicationContext ?: context
        val value = action.value.trim()
        return when (action.type.lowercase()) {
            "open_app" -> openApp(app, value)
            "open_url" -> openUrl(app, value)
            "key" -> sendKey(app, value.lowercase())
            "volume" -> setVolume(app, value.lowercase())
            "shell" -> runShell(app, value)
            else -> "Неизвестное действие: ${action.type}"
        }
    }

    private fun openApp(context: Context, query: String): String {
        if (query.isBlank()) return "Не указано приложение"
        val pm = context.packageManager
        var packageName: String? = null
        var label: String? = null
        try {
            val intent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
            @Suppress("DEPRECATION")
            val resolved = pm.queryIntentActivities(intent, 0)
            val normalized = query.lowercase().replace('ё', 'е')
            val candidates = resolved.mapNotNull { ri ->
                val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                val name = try { ri.loadLabel(pm).toString() } catch (_: Throwable) { pkg }
                Triple(pkg, name, ri)
            }
            val match = candidates.firstOrNull { (pkg, name, _) ->
                pkg.equals(query, ignoreCase = true) || name.equals(query, ignoreCase = true)
            } ?: candidates.firstOrNull { (pkg, name, _) ->
                val n = name.lowercase().replace('ё', 'е')
                n.contains(normalized) || normalized.contains(n) || pkg.lowercase().contains(normalized)
            }
            if (match != null) {
                packageName = match.first
                label = match.second
            }
        } catch (_: Throwable) {
        }
        if (packageName != null) {
            val launch = context.packageManager.getLaunchIntentForPackage(packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                return try {
                    context.startActivity(launch)
                    "Открываю «${label ?: packageName}»"
                } catch (e: Throwable) {
                    "Не удалось открыть «${label ?: packageName}»: ${e.message}"
                }
            }
        }
        if (Regex("^[A-Za-z0-9_.]+$").matches(query)) {
            val out = AdbInstaller.shell(context, "monkey -p $query -c android.intent.category.LAUNCHER 1")
            if (out != null && !out.contains("No activities found", ignoreCase = true)) {
                return "Запускаю $query"
            }
        }
        return "Приложение «$query» не найдено на телевизоре"
    }

    private fun openUrl(context: Context, url: String): String {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return "Ссылка должна начинаться с http:// или https://"
        }
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Открываю ссылку"
        } catch (e: Throwable) {
            "Не удалось открыть ссылку: ${e.message}"
        }
    }

    private fun sendKey(context: Context, key: String): String {
        if (key == "home") {
            return try {
                val home = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(home)
                "Открываю главный экран"
            } catch (_: Throwable) {
                adbKey(context, "KEYCODE_HOME") ?: "Не удалось вернуться на главный экран"
            }
        }
        if (key == "volume_up" || key == "volume_down" || key == "mute") {
            return setVolume(context, key)
        }
        val code = when (key) {
            "back" -> "KEYCODE_BACK"
            "up" -> "KEYCODE_DPAD_UP"
            "down" -> "KEYCODE_DPAD_DOWN"
            "left" -> "KEYCODE_DPAD_LEFT"
            "right" -> "KEYCODE_DPAD_RIGHT"
            "ok", "select", "enter" -> "KEYCODE_DPAD_CENTER"
            "menu" -> "KEYCODE_MENU"
            "play_pause" -> "KEYCODE_MEDIA_PLAY_PAUSE"
            "play" -> "KEYCODE_MEDIA_PLAY"
            "pause" -> "KEYCODE_MEDIA_PAUSE"
            "power" -> "KEYCODE_POWER"
            else -> key.uppercase()
        }
        if (!Regex("^[A-Z0-9_]+$").matches(code)) return "Неизвестная кнопка: $key"
        return adbKey(context, code) ?: "Не удалось нажать «$key»: нужно разрешение ADB (включите отладку по сети в настройках ТВ)"
    }

    private fun adbKey(context: Context, code: String): String? {
        val out = AdbInstaller.shell(context, "input keyevent $code")
        return if (out != null) "Нажимаю кнопку" else null
    }

    @Suppress("DEPRECATION")
    private fun setVolume(context: Context, value: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return "Не удалось получить доступ к звуку"
        return try {
            when (value) {
                "up" -> {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    "Делаю громче"
                }
                "down" -> {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    "Делаю тише"
                }
                "mute" -> {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                    "Выключаю звук"
                }
                else -> {
                    val level = value.toIntOrNull()?.coerceIn(0, 100)
                        ?: return "Укажите громкость числом от 0 до 100"
                    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val target = ((level * max) / 100f).toInt().coerceIn(0, max)
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
                    "Громкость: $level%"
                }
            }
        } catch (e: Throwable) {
            "Не удалось изменить громкость: ${e.message}"
        }
    }

    private fun runShell(context: Context, command: String): String {
        if (command.isBlank()) return "Пустая команда"
        if (command.length > 400) return "Команда слишком длинная"
        val out = AdbInstaller.shell(context, command)
        return if (out != null) {
            if (out.isBlank()) "Команда выполнена" else "Команда выполнена: ${out.take(200)}"
        } else {
            "Не удалось выполнить команду: нужно разрешение ADB (включите отладку по сети в настройках ТВ)"
        }
    }
}
