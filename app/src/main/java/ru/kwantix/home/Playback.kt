package ru.kwantix.home

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.UdpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.ArrayList
import java.util.Locale
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Воспроизведение IPTV-потоков: несколько попыток с разными типами потока
 * (HLS / MPEG-TS / авто), User-Agent и HTTP-заголовками из плейлиста, пока
 * канал не откроется. Дополнительно поддерживаются udp:// и rtp:// (через
 * UdpDataSource), а для HTTPS с самоподписанным сертификатом есть резервные
 * попытки с собственным HTTP-источником. Используется в полноэкранном плеере.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class Playback(ctx: Context, private val muted: Boolean = false) {
    companion object {
        const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 13; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        const val VLC_UA = "VLC/3.0.20 LibVLC/3.0.20"
        const val LAVF_UA = "Lavf/60.16.100"
        private const val ATTEMPTS = 9
        private const val STALL_INITIAL_MS = 15_000L
        private const val STALL_REBUFFER_MS = 8_000L
    }

    private data class AttemptSpec(val mime: String?, val ua: String, val relaxed: Boolean)

    private val appContext: Context = ctx.applicationContext ?: ctx

    private var channel: HomeChannel? = null
    private var attempt = 0
    private var loadedUrl: String? = null
    private var stopped = true
    private var exhausted = false
    private var hadReady = false
    private var wrapped = false
    private var readyAttempt = 0
    private var retrySamePending = false
    private var multicastLock: WifiManager.MulticastLock? = null

    /** Последняя понятная причина ошибки (показывается под «Нет сигнала»). */
    var lastErrorText: String? = null
        private set

    /**
     * Вызывается на главном потоке, если все варианты исчерпаны по таймауту
     * (поток завис в буферизации). Плеер к этому моменту уже остановлен.
     */
    var onFatalError: (() -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val retryRunnable = Runnable {
        if (!stopped && channel != null) start()
    }
    private val stallRunnable = Runnable {
        if (stopped || channel == null) return@Runnable
        if (player.playbackState != Player.STATE_BUFFERING) return@Runnable
        if (!player.playWhenReady) return@Runnable
        lastErrorText = "Поток не отвечает"
        if (!advanceAttempt()) {
            exhausted = true
            stopForFatalError()
        } else {
            mainHandler.removeCallbacks(retryRunnable)
            mainHandler.postDelayed(retryRunnable, 140)
        }
    }

    private val mediaSourceFactory: DefaultMediaSourceFactory
    val player: ExoPlayer

    init {
        val extractors = DefaultExtractorsFactory().setTsExtractorFlags(
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
        )
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 50_000, 2_000, 4_000)
            .build()
        mediaSourceFactory = DefaultMediaSourceFactory(ctx, extractors)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(2))
        val renderersFactory = object : DefaultRenderersFactory(ctx) {
            override fun buildAudioRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: AudioSink,
                eventHandler: Handler,
                eventListener: AudioRendererEventListener,
                out: ArrayList<Renderer>
            ) {
                super.buildAudioRenderers(
                    context, extensionRendererMode, mediaCodecSelector,
                    enableDecoderFallback, audioSink, eventHandler, eventListener, out
                )
                // MP2 (Audio Layer II) часто не поддерживается прошивкой ТВ:
                // добавляем программный декодер как резервный аудио-рендерер.
                out.add(Mp2AudioRenderer(eventHandler, eventListener, audioSink))
            }
        }.setEnableDecoderFallback(true)
        // Всегда выбираем максимальное поддерживаемое качество потока, а не
        // стартуем с низкого битрейта и ждём, пока адаптация поднимет уровень.
        val trackSelector = DefaultTrackSelector(
            ctx,
            TrackSelectionParameters.Builder()
                .setForceHighestSupportedBitrate(true)
                .build()
        )
        player = ExoPlayer.Builder(ctx, renderersFactory)
            .setLoadControl(load)
            .setMediaSourceFactory(mediaSourceFactory)
            .setTrackSelector(trackSelector)
            .build()
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        player.setAudioAttributes(attrs, !muted)
        player.setHandleAudioBecomingNoisy(true)
        // Держим CPU и Wi-Fi активными, пока идёт воспроизведение: приставка
        // не должна засыпать, приняв видео за простой приложения.
        player.setWakeMode(C.WAKE_MODE_NETWORK)
        player.volume = if (muted) 0f else 1f
        // Если поток уже успешно играл, при обрыве сначала пробуем тот же
        // вариант, который работал, затем остальные, а после полного круга — ещё один.
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (stopped) return
                when (state) {
                    Player.STATE_READY -> {
                        cancelStall()
                        hadReady = true
                        readyAttempt = attempt.coerceAtLeast(0)
                        retrySamePending = true
                        exhausted = false
                        lastErrorText = null
                    }
                    Player.STATE_BUFFERING -> scheduleStall()
                    else -> {}
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                cancelStall()
            }
        })
    }

    fun play(c: HomeChannel) {
        mainHandler.removeCallbacks(retryRunnable)
        cancelStall()
        if (!stopped && !exhausted && loadedUrl == c.url && channel?.url == c.url) {
            channel = c
            player.playWhenReady = true
            return
        }
        channel = c
        attempt = 0
        loadedUrl = c.url
        stopped = false
        exhausted = false
        hadReady = false
        wrapped = false
        readyAttempt = 0
        retrySamePending = false
        lastErrorText = null
        start()
    }

    fun stop() {
        mainHandler.removeCallbacks(retryRunnable)
        cancelStall()
        try {
            player.stop()
        } catch (_: Exception) {
        }
        stopped = true
        loadedUrl = null
        exhausted = false
        hadReady = false
        wrapped = false
        readyAttempt = 0
        retrySamePending = false
        releaseMulticastLock()
    }

    fun restart() {
        val c = channel ?: return
        mainHandler.removeCallbacks(retryRunnable)
        cancelStall()
        attempt = 0
        stopped = false
        exhausted = false
        hadReady = false
        wrapped = false
        readyAttempt = 0
        retrySamePending = false
        lastErrorText = null
        loadedUrl = c.url
        start()
    }

    /**
     * Пробует следующий вариант открытия канала. false — варианты закончились
     * (или протокол не поддерживается). Перезапуск отложен на главный поток,
     * чтобы не перестраивать плеер внутри onPlayerError.
     */
    fun retry(error: PlaybackException? = null): Boolean {
        if (error != null) {
            lastErrorText = describePlaybackError(error)
            if (causeOf(error, UnsupportedProtocolException::class.java) != null) {
                exhausted = true
                return false
            }
        }
        if (channel == null || stopped) return false
        cancelStall()
        if (!advanceAttempt()) return false
        mainHandler.removeCallbacks(retryRunnable)
        mainHandler.postDelayed(retryRunnable, 140)
        return true
    }

    private fun advanceAttempt(): Boolean {
        if (exhausted) return false
        if (retrySamePending) {
            retrySamePending = false
            attempt = readyAttempt.coerceIn(0, ATTEMPTS - 1)
            return true
        }
        if (attempt + 1 < ATTEMPTS) {
            attempt++
            return true
        }
        // Если поток уже успешно играл, даём всем вариантам ещё один круг
        // (например, после смены сети или временной аварии на сервере).
        if (hadReady && !wrapped) {
            wrapped = true
            attempt = 0
            return true
        }
        exhausted = true
        return false
    }

    private fun scheduleStall() {
        mainHandler.removeCallbacks(stallRunnable)
        val delayMs = if (hadReady) STALL_REBUFFER_MS else STALL_INITIAL_MS
        mainHandler.postDelayed(stallRunnable, delayMs)
    }

    private fun cancelStall() {
        mainHandler.removeCallbacks(stallRunnable)
    }

    private fun stopForFatalError() {
        cancelStall()
        mainHandler.removeCallbacks(retryRunnable)
        try {
            player.stop()
        } catch (_: Exception) {
        }
        val callback = onFatalError
        if (callback != null) mainHandler.post { callback() }
    }

    fun release() {
        mainHandler.removeCallbacks(retryRunnable)
        cancelStall()
        onFatalError = null
        releaseMulticastLock()
        try {
            player.release()
        } catch (_: Exception) {
        }
    }

    private fun start() {
        mainHandler.removeCallbacks(retryRunnable)
        cancelStall()
        val c = channel ?: return
        if (stopped) return
        val scheme = schemeOf(c.url)
        if (scheme == "udp" || scheme == "rtp") acquireMulticastLock() else releaseMulticastLock()
        val spec = attemptSpec(c, attempt)
        val headers = buildHeaders(c, spec.ua)
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(12_000)
            .setUserAgent(spec.ua)
            .setDefaultRequestProperties(headers)
        mediaSourceFactory.setDataSourceFactory(
            SwitchingDataSourceFactory(httpFactory, headers, spec.relaxed)
        )
        val item = MediaItem.Builder().setUri(c.url).apply {
            if (spec.mime != null) setMimeType(spec.mime)
        }.build()
        player.setMediaItem(item)
        player.prepare()
        player.playWhenReady = true
        scheduleStall()
    }

    /**
     * Чередует User-Agent, тип потока и обычный/резервный HTTP-источник.
     * Явный UA из плейлиста пробуется первым, но больше не блокирует
     * остальные попытки: на некоторых серверах (например, с UA «IPTV»)
     * запрос зависает, а с браузерным UA тот же поток открывается сразу.
     */
    private fun attemptSpec(c: HomeChannel, index: Int): AttemptSpec {
        val explicit = playlistUserAgent(c)
        val guessHls = isLikelyHls(c.url)
        val guessMime: String? = if (guessHls) MimeTypes.APPLICATION_M3U8 else null
        val altMime: String = if (guessHls) MimeTypes.VIDEO_MP2T else MimeTypes.APPLICATION_M3U8
        return when (index) {
            0 -> AttemptSpec(guessMime, explicit ?: BROWSER_UA, relaxed = false)
            1 -> AttemptSpec(guessMime, BROWSER_UA, relaxed = false)
            2 -> AttemptSpec(altMime, explicit ?: VLC_UA, relaxed = false)
            3 -> AttemptSpec(altMime, VLC_UA, relaxed = false)
            4 -> AttemptSpec(MimeTypes.APPLICATION_M3U8, explicit ?: BROWSER_UA, relaxed = true)
            5 -> AttemptSpec(MimeTypes.APPLICATION_M3U8, BROWSER_UA, relaxed = true)
            6 -> AttemptSpec(MimeTypes.VIDEO_MP2T, explicit ?: VLC_UA, relaxed = true)
            7 -> AttemptSpec(null, LAVF_UA, relaxed = true)
            else -> AttemptSpec(MimeTypes.APPLICATION_M3U8, LAVF_UA, relaxed = true)
        }
    }

    private fun playlistUserAgent(c: HomeChannel): String? =
        c.userAgent?.takeIf { it.isNotBlank() }
            ?: c.headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                ?.value?.takeIf { it.isNotBlank() }

    private fun buildHeaders(c: HomeChannel, ua: String): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        fun putHeader(name: String, value: String?) {
            val cleanName = name.trim()
            val cleanValue = value?.replace("\r", "")?.replace("\n", "")?.trim().orEmpty()
            if (!isSafeHeaderName(cleanName) || cleanValue.isEmpty()) return
            val existing = out.keys.firstOrNull { it.equals(cleanName, ignoreCase = true) }
            if (existing != null) out.remove(existing)
            out[cleanName] = cleanValue
        }
        putHeader("User-Agent", ua)
        putHeader("Accept", "*/*")
        putHeader("Accept-Encoding", "identity")
        c.headers.forEach { (k, v) ->
            if (!k.equals("User-Agent", ignoreCase = true)) putHeader(k, v)
        }
        putHeader("Referer", c.referer)
        val referer = out.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
        val hasOrigin = out.keys.any { it.equals("Origin", ignoreCase = true) }
        if (!hasOrigin && !referer.isNullOrBlank()) {
            try {
                val u = URI(referer)
                val s = u.scheme
                val h = u.host
                if (!s.isNullOrBlank() && !h.isNullOrBlank()) {
                    val portPart = if (u.port > 0) ":${u.port}" else ""
                    out["Origin"] = "$s://$h$portPart"
                }
            } catch (_: Exception) {
            }
        }
        return out
    }

    private fun acquireMulticastLock() {
        if (multicastLock?.isHeld == true) return
        try {
            val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = wm?.createMulticastLock("kwantix_iptv") ?: return
            lock.setReferenceCounted(false)
            lock.acquire()
            multicastLock = lock
        } catch (_: Exception) {
        }
    }

    private fun releaseMulticastLock() {
        val lock = multicastLock
        multicastLock = null
        try {
            lock?.release()
        } catch (_: Exception) {
        }
    }
}

private fun schemeOf(url: String): String =
    url.substringBefore("://", "").trim().lowercase(Locale.ROOT)

private fun isLikelyHls(url: String): Boolean {
    val u = url.lowercase(Locale.ROOT)
    return u.contains(".m3u8") || u.contains("m3u8") ||
        u.contains("format=hls") || u.contains("type=hls") ||
        u.contains("manifest_type=hls") || u.contains("/hls/")
}

private val RESTRICTED_HEADERS = setOf(
    "host", "content-length", "connection", "transfer-encoding",
    "upgrade", "keep-alive", "proxy-connection", "te", "trailer", "expect"
)

private fun isSafeHeaderName(name: String): Boolean {
    if (name.isEmpty()) return false
    if (name.lowercase(Locale.ROOT) in RESTRICTED_HEADERS) return false
    return name.all { ch ->
        val c = ch.code
        c in 48..57 || c in 65..90 || c in 97..122 || ch == '-' || ch == '_'
    }
}

private fun <T : Throwable> causeOf(error: Throwable?, type: Class<T>): T? {
    var cur = error
    var depth = 0
    while (cur != null && depth < 12) {
        if (type.isInstance(cur)) return type.cast(cur)
        cur = cur.cause
        depth++
    }
    return null
}

private fun httpStatusText(code: Int): String = when (code) {
    401 -> "Требуется авторизация (HTTP 401)"
    403 -> "Доступ запрещён (HTTP 403)"
    404, 410 -> "Поток не найден (HTTP $code)"
    429 -> "Слишком много запросов (HTTP 429)"
    in 500..599 -> "Ошибка сервера (HTTP $code)"
    else -> "Сервер отклонил запрос (HTTP $code)"
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun describePlaybackError(error: PlaybackException): String {
    causeOf(error, UnsupportedProtocolException::class.java)?.let {
        return "Протокол ${it.protocol} не поддерживается"
    }
    causeOf(error, HttpStatusException::class.java)?.let {
        return httpStatusText(it.code)
    }
    causeOf(error, HttpDataSource.InvalidResponseCodeException::class.java)?.let {
        return httpStatusText(it.responseCode)
    }
    return when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
            "Сервер недоступен или не отвечает"
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
            "Сервер отклонил запрос"
        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE ->
            "Сервер вернул неверный тип потока"
        PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED ->
            "Передача по HTTP запрещена"
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
            "Поток не найден"
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION ->
            "Нет доступа к потоку"
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
            "Формат потока не поддерживается или повреждён"
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
            "Кодек не поддерживается устройством"
        else -> {
            val io = causeOf(error, IOException::class.java)?.message?.trim().orEmpty()
            if (io.isNotEmpty()) "Ошибка потока: $io" else "Не удалось открыть поток"
        }
    }
}

private class HttpStatusException(val code: Int) : IOException("HTTP $code")

private class UnsupportedProtocolException(val protocol: String) :
    IOException("Протокол $protocol не поддерживается")

@androidx.annotation.OptIn(UnstableApi::class)
private class SwitchingDataSourceFactory(
    private val httpFactory: DefaultHttpDataSource.Factory,
    private val headers: Map<String, String>,
    private val relaxedTls: Boolean
) : DataSource.Factory {
    override fun createDataSource(): DataSource =
        SwitchingDataSource(httpFactory, headers, relaxedTls)
}

@androidx.annotation.OptIn(UnstableApi::class)
private class SwitchingDataSource(
    private val httpFactory: DefaultHttpDataSource.Factory,
    private val headers: Map<String, String>,
    private val relaxedTls: Boolean
) : DataSource {
    private val listeners = ArrayList<TransferListener>()
    private var delegate: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        if (!listeners.contains(transferListener)) listeners.add(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        close()
        val scheme = dataSpec.uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        val source: DataSource = when (scheme) {
            "udp", "rtp" -> UdpDataSource(64 * 1024, 15_000)
            "rtsp", "rtsps", "rtmp", "rtmps", "rtmpe", "rtmpt", "rtmpte" ->
                throw UnsupportedProtocolException(scheme.uppercase(Locale.ROOT))
            "http", "https" ->
                if (relaxedTls) RelaxedHttpDataSource(headers) else httpFactory.createDataSource()
            else -> httpFactory.createDataSource()
        }
        for (listener in listeners) source.addTransferListener(listener)
        delegate = source
        val spec = if (scheme == "udp" || scheme == "rtp") normalizeUdpSpec(dataSpec) else dataSpec
        return try {
            source.open(spec)
        } catch (e: Exception) {
            delegate = null
            try {
                source.close()
            } catch (_: Exception) {
            }
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        (delegate ?: throw IOException("Источник не открыт")).read(buffer, offset, length)

    override fun getUri(): Uri? = delegate?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        delegate?.responseHeaders ?: emptyMap()

    override fun close() {
        val d = delegate
        delegate = null
        try {
            d?.close()
        } catch (_: Exception) {
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun normalizeUdpSpec(dataSpec: DataSpec): DataSpec {
    val uri = dataSpec.uri
    val rawHost = uri.host
        ?: uri.authority?.substringAfterLast('@')?.substringBefore(':')
    if (rawHost.isNullOrBlank()) return dataSpec
    val host = rawHost.trim('[', ']')
    val port = if (uri.port > 0) uri.port else 1234
    val hostPart = if (host.contains(':')) "[$host]" else host
    val builder = Uri.Builder().scheme("udp").encodedAuthority("$hostPart:$port")
    val path = uri.encodedPath
    if (!path.isNullOrEmpty() && path != "/") builder.encodedPath(path)
    val normalized = builder.build()
    return dataSpec.buildUpon().setUri(normalized).build()
}

private val relaxedSslSocketFactory: SSLSocketFactory? by lazy {
    try {
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        val context = SSLContext.getInstance("TLS")
        context.init(null, trustAll, SecureRandom())
        context.socketFactory
    } catch (_: Exception) {
        null
    }
}

/**
 * Резервный HTTP-источник для потоков, которые не открываются стандартным
 * DefaultHttpDataSource: принимает самоподписанные/просроченные сертификаты
 * HTTPS, вручную проходит цепочки перенаправлений (включая смену http/https)
 * и транслирует поток байтами, как обычный DataSource.
 */
@androidx.annotation.OptIn(UnstableApi::class)
private class RelaxedHttpDataSource(
    private val requestHeaders: Map<String, String>
) : BaseDataSource(true) {
    private var connection: HttpURLConnection? = null
    private var input: InputStream? = null
    private var currentUri: Uri? = null
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var opened = false
    private var responseHeaders: Map<String, List<String>> = emptyMap()

    override fun open(dataSpec: DataSpec): Long {
        currentUri = dataSpec.uri
        transferInitializing(dataSpec)
        val position = dataSpec.position.coerceAtLeast(0L)
        val length = dataSpec.length
        var url = URL(dataSpec.uri.toString())
        var redirects = 0
        var conn: HttpURLConnection? = null

        while (true) {
            val c = url.openConnection() as? HttpURLConnection
                ?: throw IOException("Неподдерживаемый адрес потока")
            c.instanceFollowRedirects = false
            c.connectTimeout = 12_000
            c.readTimeout = 20_000
            c.useCaches = false
            var hasUserAgent = false
            for ((name, value) in requestHeaders) {
                if (name.equals("Accept-Encoding", ignoreCase = true)) continue
                if (name.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
                try {
                    c.setRequestProperty(name, value)
                } catch (_: Exception) {
                }
            }
            if (!hasUserAgent) {
                try {
                    c.setRequestProperty("User-Agent", Playback.BROWSER_UA)
                } catch (_: Exception) {
                }
            }
            try {
                c.setRequestProperty("Accept-Encoding", "identity")
            } catch (_: Exception) {
            }
            if (position > 0L || length != C.LENGTH_UNSET.toLong()) {
                val rangeEnd = if (length == C.LENGTH_UNSET.toLong()) "" else (position + length - 1).toString()
                try {
                    c.setRequestProperty("Range", "bytes=$position-$rangeEnd")
                } catch (_: Exception) {
                }
            }
            if (c is HttpsURLConnection) {
                try {
                    relaxedSslSocketFactory?.let { c.sslSocketFactory = it }
                    c.hostnameVerifier = HostnameVerifier { _, _ -> true }
                } catch (_: Exception) {
                }
            }
            val code = try {
                c.responseCode
            } catch (e: IOException) {
                try {
                    c.disconnect()
                } catch (_: Exception) {
                }
                throw e
            }
            if (code in 300..399) {
                val location = c.getHeaderField("Location")
                try {
                    c.disconnect()
                } catch (_: Exception) {
                }
                if (location.isNullOrBlank()) throw HttpStatusException(code)
                redirects++
                if (redirects > 10) throw IOException("Слишком много перенаправлений")
                url = URL(url, location)
                continue
            }
            conn = c
            break
        }

        val active = conn ?: throw IOException("Не удалось открыть соединение")
        connection = active
        val code = try {
            active.responseCode
        } catch (e: IOException) {
            try {
                active.disconnect()
            } catch (_: Exception) {
            }
            connection = null
            throw e
        }
        if (code != HttpURLConnection.HTTP_OK && code != 206) {
            try {
                active.disconnect()
            } catch (_: Exception) {
            }
            connection = null
            throw HttpStatusException(code)
        }

        val hdrs = HashMap<String, List<String>>()
        for ((k, v) in active.headerFields) {
            if (k != null && v != null) hdrs[k] = ArrayList(v)
        }
        responseHeaders = hdrs

        var skip = if (position > 0L && code == HttpURLConnection.HTTP_OK) position else 0L
        var stream: InputStream = try {
            active.inputStream
        } catch (e: IOException) {
            try {
                active.disconnect()
            } catch (_: Exception) {
            }
            connection = null
            throw e
        }
        try {
            while (skip > 0L) {
                val skipped = stream.skip(skip)
                if (skipped > 0L) {
                    skip -= skipped
                } else {
                    if (stream.read() < 0) break
                    skip--
                }
            }
        } catch (e: IOException) {
            try {
                stream.close()
            } catch (_: Exception) {
            }
            try {
                active.disconnect()
            } catch (_: Exception) {
            }
            connection = null
            throw e
        }
        input = stream
        val contentLength = active.contentLengthLong
        bytesRemaining = when {
            length != C.LENGTH_UNSET.toLong() -> length
            contentLength >= 0L ->
                (contentLength - (if (code == HttpURLConnection.HTTP_OK) position else 0L)).coerceAtLeast(0L)
            else -> C.LENGTH_UNSET.toLong()
        }
        currentUri = Uri.parse(url.toString())
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val remaining = bytesRemaining
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val toRead = if (remaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), remaining).toInt()
        }
        val stream = input ?: return C.RESULT_END_OF_INPUT
        val n = stream.read(buffer, offset, toRead)
        if (n == C.RESULT_END_OF_INPUT) return C.RESULT_END_OF_INPUT
        if (remaining != C.LENGTH_UNSET.toLong()) bytesRemaining = remaining - n
        if (n > 0) bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = currentUri

    override fun getResponseHeaders(): Map<String, List<String>> = responseHeaders

    override fun close() {
        val stream = input
        input = null
        try {
            stream?.close()
        } catch (_: Exception) {
        }
        val conn = connection
        connection = null
        try {
            conn?.disconnect()
        } catch (_: Exception) {
        }
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}
