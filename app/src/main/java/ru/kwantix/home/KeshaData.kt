package ru.kwantix.home

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

const val KESHA_PAGE = "kesha.html"
const val KESHA_DEFAULT_NAME = "Кеша"
const val KESHA_PLUGIN_NAME = "НейроПомощник: Управление ТВ"

data class KeshaProvider(
    val id: String,
    val title: String,
    val baseUrl: String,
    val models: List<String>,
    val allowEmptyKey: Boolean = false
)

/** Встроенная конфигурация провайдеров и моделей для сайта настройки Кеши. */
val KESHA_PROVIDERS: List<KeshaProvider> = listOf(
    KeshaProvider(
        id = "opencode",
        title = "OpenCode",
        baseUrl = "https://opencode.ai/inference/openai/v1",
        models = listOf(
            "deepseek-v4.1-flash-free",
            "deepseek-v4.1-flash",
            "deepseek-v4.1",
            "kimi-k3.2-flash",
            "MiniMax-M3.1-Flash"
        ),
        allowEmptyKey = true
    ),
    KeshaProvider(
        id = "fastllm",
        title = "FastLLM",
        baseUrl = "https://api.llmfast.top/pro/v1",
        models = listOf(
            "deepseek-v4.1-flash",
            "MiniMax-M3.1-Flash",
            "MiniMax-M4",
            "kimi-k3.2-flash"
        )
    ),
    KeshaProvider(
        id = "custom",
        title = "Свой OpenAI-совместимый",
        baseUrl = "",
        models = emptyList()
    )
)

data class KeshaSettings(
    val providerId: String = "opencode",
    val baseUrl: String = "https://opencode.ai/inference/openai/v1",
    val apiKey: String = "",
    val model: String = "deepseek-v4.1-flash-free",
    val assistantName: String = KESHA_DEFAULT_NAME,
    val userName: String = "",
    val addressForm: String = "ты",
    val customPrompt: String = "",
    val pluginInstalled: Boolean = false
) {
    val configured: Boolean
        get() {
            if (baseUrl.isBlank() || model.isBlank()) return false
            val provider = KESHA_PROVIDERS.firstOrNull { it.id == providerId }
            return apiKey.isNotBlank() || provider?.allowEmptyKey == true
        }

    val displayName: String get() = assistantName.trim().ifBlank { KESHA_DEFAULT_NAME }

    val greeting: String
        get() {
            val user = userName.trim()
            val formal = addressForm == "вы"
            return when {
                user.isNotEmpty() && formal -> "Здравствуйте, $user! Чем могу помочь?"
                user.isNotEmpty() -> "Привет, $user! Чем помочь?"
                formal -> "Здравствуйте! Чем могу помочь?"
                else -> "Привет! Чем помочь?"
            }
        }
}

object KeshaStore {
    private const val PREFS = "kwantix_kesha"
    private const val KEY_PROVIDER = "provider"
    private const val KEY_BASE_URL = "base_url"
    private const val KEY_API_KEY = "api_key"
    private const val KEY_MODEL = "model"
    private const val KEY_ASSISTANT_NAME = "assistant_name"
    private const val KEY_USER_NAME = "user_name"
    private const val KEY_ADDRESS_FORM = "address_form"
    private const val KEY_CUSTOM_PROMPT = "custom_prompt"
    private const val KEY_PLUGIN_INSTALLED = "plugin_installed"

    fun load(context: Context): KeshaSettings {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return KeshaSettings(
            providerId = p.getString(KEY_PROVIDER, "opencode") ?: "opencode",
            baseUrl = p.getString(KEY_BASE_URL, "https://opencode.ai/inference/openai/v1")
                ?: "https://opencode.ai/inference/openai/v1",
            apiKey = p.getString(KEY_API_KEY, "") ?: "",
            model = p.getString(KEY_MODEL, "deepseek-v4.1-flash-free") ?: "deepseek-v4.1-flash-free",
            assistantName = p.getString(KEY_ASSISTANT_NAME, KESHA_DEFAULT_NAME) ?: KESHA_DEFAULT_NAME,
            userName = p.getString(KEY_USER_NAME, "") ?: "",
            addressForm = p.getString(KEY_ADDRESS_FORM, "ты") ?: "ты",
            customPrompt = p.getString(KEY_CUSTOM_PROMPT, "") ?: "",
            pluginInstalled = p.getBoolean(KEY_PLUGIN_INSTALLED, false)
        )
    }

    fun save(context: Context, settings: KeshaSettings) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PROVIDER, settings.providerId)
            .putString(KEY_BASE_URL, settings.baseUrl)
            .putString(KEY_API_KEY, settings.apiKey)
            .putString(KEY_MODEL, settings.model)
            .putString(KEY_ASSISTANT_NAME, settings.assistantName)
            .putString(KEY_USER_NAME, settings.userName)
            .putString(KEY_ADDRESS_FORM, settings.addressForm)
            .putString(KEY_CUSTOM_PROMPT, settings.customPrompt)
            .putBoolean(KEY_PLUGIN_INSTALLED, settings.pluginInstalled)
            .apply()
    }

    fun setPluginInstalled(context: Context, installed: Boolean): KeshaSettings {
        val updated = load(context).copy(pluginInstalled = installed)
        save(context, updated)
        return updated
    }

    fun provider(settings: KeshaSettings): KeshaProvider? =
        KESHA_PROVIDERS.firstOrNull { it.id == settings.providerId }

    fun providersJson(): JSONArray {
        val arr = JSONArray()
        for (p in KESHA_PROVIDERS) {
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("title", p.title)
                    .put("baseUrl", p.baseUrl)
                    .put("models", JSONArray(p.models))
                    .put("allowEmptyKey", p.allowEmptyKey)
            )
        }
        return arr
    }

    fun stateJson(context: Context): String {
        val s = load(context)
        val o = JSONObject()
            .put("providerId", s.providerId)
            .put("baseUrl", s.baseUrl)
            .put("model", s.model)
            .put("hasKey", s.apiKey.isNotBlank())
            .put("assistantName", s.assistantName)
            .put("userName", s.userName)
            .put("addressForm", s.addressForm)
            .put("customPrompt", s.customPrompt)
            .put("configured", s.configured)
            .put("pluginInstalled", s.pluginInstalled)
            .put("pluginName", KESHA_PLUGIN_NAME)
            .put("providers", providersJson())
        return o.toString()
    }

    /** Сохраняет настройки из JSON локального сайта. Пустой apiKey не стирает уже сохранённый ключ. */
    fun saveFromJson(context: Context, body: String): String {
        val o = try {
            JSONObject(body)
        } catch (_: Exception) {
            throw IllegalArgumentException("Некорректные данные настроек")
        }
        val current = load(context)
        val providerId = o.optString("providerId", current.providerId).trim().ifEmpty { current.providerId }
        val provider = KESHA_PROVIDERS.firstOrNull { it.id == providerId }
            ?: throw IllegalArgumentException("Неизвестный провайдер")
        val baseUrl = o.optString("baseUrl", "").trim().ifEmpty { provider.baseUrl }.trimEnd('/')
        if (!baseUrl.startsWith("https://") && !baseUrl.startsWith("http://")) {
            throw IllegalArgumentException("Адрес API должен начинаться с https:// или http://")
        }
        val model = o.optString("model", "").trim().ifEmpty { provider.models.firstOrNull().orEmpty() }
        if (model.isEmpty()) throw IllegalArgumentException("Укажите модель")
        val incomingKey = o.optString("apiKey", "").trim()
        val clearKey = o.optBoolean("clearKey", false)
        val apiKey = when {
            clearKey -> ""
            incomingKey.isNotEmpty() -> incomingKey
            else -> current.apiKey
        }
        val assistantName = o.optString("assistantName", KESHA_DEFAULT_NAME).trim()
            .ifEmpty { KESHA_DEFAULT_NAME }.take(40)
        val userName = o.optString("userName", "").trim().take(60)
        val addressForm = if (o.optString("addressForm", "ты").trim() == "вы") "вы" else "ты"
        val customPrompt = o.optString("customPrompt", "").trim().take(4000)
        val updated = KeshaSettings(
            providerId = providerId,
            baseUrl = baseUrl,
            apiKey = apiKey.take(300),
            model = model.take(120),
            assistantName = assistantName,
            userName = userName,
            addressForm = addressForm,
            customPrompt = customPrompt,
            pluginInstalled = current.pluginInstalled
        )
        save(context, updated)
        return stateJson(context)
    }
}
