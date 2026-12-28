package com.klara.guia

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.mentra.bluetoothsdk.ButtonPressEvent
import com.mentra.bluetoothsdk.Device
import com.mentra.bluetoothsdk.DeviceModel
import com.mentra.bluetoothsdk.GlassesRuntimeState
import com.mentra.bluetoothsdk.MentraBluetoothSdk
import com.mentra.bluetoothsdk.MentraBluetoothSdkCallback
import com.mentra.bluetoothsdk.MentraBluetoothScanCallback
import com.mentra.bluetoothsdk.PhotoCompression
import com.mentra.bluetoothsdk.PhotoRequest
import com.mentra.bluetoothsdk.PhotoResponse
import com.mentra.bluetoothsdk.PhotoSize
import com.mentra.bluetoothsdk.ScanSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

data class HistoryItem(val id: Long, val text: String, val time: Long)

data class DownloadState(
    val active: Boolean = false,
    val bytes: Long = 0,
    val total: Long = 0,
    val done: Boolean = false,
    val error: String? = null,
)

data class GuideState(
    val connected: Boolean = false,
    val deviceName: String = "Mentra Live",
    val battery: Int? = null,
    val scanning: Boolean = false,
    val devices: List<Device> = emptyList(),
    val busy: Boolean = false,
    val current: String? = null,
    val history: List<HistoryItem> = emptyList(),
    val continuous: Boolean = false,
    val error: String? = null,
    val engineLabel: String = "",
    val download: DownloadState = DownloadState(),
    val voices: List<VoiceOption> = emptyList(),
    val login: DeviceLoginState = DeviceLoginState(),
    val voiceCommands: Boolean = false,
    val localLoading: Boolean = false,
    val localReady: Boolean = false,
    /** Bumped whenever prefs the UI reads directly change (forces recomposition). */
    val rev: Int = 0,
)

class GuideController(context: Context) {
    private val app = context.applicationContext
    val prefs = Prefs(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tts = TtsNarrator(app).also { it.rate = prefs.speechRate }
    private val receiver = PhotoReceiver { id, jpeg -> onPhotoReceived(id, jpeg) }
    private val pending = ConcurrentHashMap<String, CompletableDeferred<ByteArray>>()
    private val _state = MutableStateFlow(GuideState(voiceCommands = prefs.voiceCommands))
    val state: StateFlow<GuideState> = _state.asStateFlow()

    private val callback = object : MentraBluetoothSdkCallback() {
        override fun onGlassesChanged(glasses: GlassesRuntimeState) {
            val was = _state.value.connected
            val now = glasses.connected
            val info = glasses as? GlassesRuntimeState.Connected
            val name = info?.device?.bluetoothName?.takeIf { it.isNotBlank() } ?: "Mentra Live"
            val battery = info?.battery?.level
            _state.update {
                it.copy(
                    connected = now,
                    deviceName = name.ifBlank { "Mentra Live" },
                    battery = battery,
                    error = if (now) null else it.error,
                )
            }
            if (now && !was) tts.speak("Gafas conectadas") else if (!now && was) tts.speak("Gafas desconectadas")
        }

        override fun onButtonPress(event: ButtonPressEvent) {
            scope.launch { runDescribe("botón de las gafas") }
        }

        override fun onDefaultDeviceChanged(device: Device?) {
            if (device != null) saveLastDevice(device)
        }
    }

    private val sdk: MentraBluetoothSdk = MentraBluetoothSdk.create(app, callback)
    private var scanSession: ScanSession? = null
    private var continuousJob: Job? = null
    private var localEngine: LocalVlmEngine? = null
    private var localSpec: Triple<String, Boolean, Long>? = null
    private val nousAuth = NousAuth(prefs)
    private val codexAuth = CodexAuth(prefs)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var loginJob: Job? = null

    @Volatile
    private var loginCancelled = false

    @Volatile
    private var speakingNow = false
    private val voiceCommands by lazy {
        VoiceCommands(
            app,
            onDescribe = { voiceDescribe() },
            onContinuous = { voiceContinuous() },
            onDeactivate = { voiceDeactivate() },
            onHelp = { voiceHelp() },
        )
    }

    init {
        _state.update { it.copy(engineLabel = currentEngineLabel()) }
        // TTS initializes asynchronously: refresh the voice list and apply the saved voice once ready.
        val onTtsReady = {
            val saved = prefs.ttsVoice
            if (saved.isNotBlank()) tts.setVoice(saved)
            _state.update { it.copy(voices = tts.spanishVoices()) }
        }
        tts.onReady = onTtsReady
        onTtsReady()
        // Hands-free commands: while the TTS speaks, pause the microphone so we don't hear ourselves.
        tts.onSpeaking = { speaking ->
            main.post {
                speakingNow = speaking
                if (speaking) {
                    voiceCommands.setPaused(true)
                } else {
                    // Short tail so the speaker echo dies out before we listen again.
                    main.postDelayed({ if (!speakingNow) voiceCommands.setPaused(false) }, 350)
                }
            }
        }
    }

    // ------------------------------------------------------------- lifecycle --

    fun start() {
        _state.update { it.copy(engineLabel = currentEngineLabel()) }
        connectSaved()
        // First run with no saved glasses: start scanning right away so the device shows up.
        if (prefs.lastDeviceName.isBlank()) startScan()
        if (prefs.engine == "local") preloadLocalModel()
        if (prefs.voiceCommands) main.post { voiceCommands.start() }
        // Restore the continuous-mode choice from last time.
        if (prefs.continuous && !_state.value.continuous) setContinuous(true)
    }

    fun shutdown() {
        continuousJob?.cancel()
        main.post {
            try {
                voiceCommands.stop()
            } catch (_: Exception) {
            }
        }
        scope.cancel()
        receiver.stop()
        localEngine?.closeEngine()
        tts.shutdown()
        try {
            sdk.close()
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------- glasses ----

    fun startScan() {
        try {
            scanSession?.stop()
        } catch (_: Exception) {
        }
        _state.update { it.copy(scanning = true, devices = emptyList(), error = null) }
        try {
            scanSession = sdk.scan(
                model = DeviceModel.MENTRA_LIVE,
                timeoutMs = 12_000L,
                callback = object : MentraBluetoothScanCallback() {
                    override fun onResults(devices: List<Device>) {
                        _state.update { it.copy(devices = devices, scanning = false) }
                    }
                },
            )
            scope.launch {
                delay(12_500)
                _state.update { if (it.scanning) it.copy(scanning = false) else it }
            }
        } catch (e: Exception) {
            _state.update { it.copy(scanning = false, error = "No se pudo buscar gafas: ${e.message}") }
        }
    }

    fun connect(device: Device) {
        try {
            sdk.connect(device)
            saveLastDevice(device)
            _state.update { it.copy(devices = emptyList(), scanning = false) }
        } catch (e: Exception) {
            _state.update { it.copy(error = "No se pudo conectar: ${e.message}") }
        }
    }

    /**
     * Reconnects to the last glasses. The SDK forgets its default device across restarts,
     * so the saved record is restored with setDefaultDevice() first.
     */
    fun connectSaved() {
        try {
            val model = prefs.lastDeviceModel
            val name = prefs.lastDeviceName
            if (model.isNotBlank() && name.isNotBlank()) {
                val address = prefs.lastDeviceAddress.takeIf { it.isNotBlank() }
                sdk.setDefaultDevice(
                    Device(model = DeviceModel.fromDeviceType(model), name = name, address = address)
                )
            }
            sdk.connectDefault()
        } catch (_: Exception) {
        }
    }

    private fun saveLastDevice(device: Device) {
        try {
            prefs.lastDeviceModel = device.model.deviceType
            prefs.lastDeviceName = device.name
            prefs.lastDeviceAddress = device.address.orEmpty()
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------- describe ---

    fun describeNow() {
        scope.launch { runDescribe("manual") }
    }

    private suspend fun runDescribe(trigger: String) {
        if (_state.value.busy) return
        if (!_state.value.connected) {
            if (trigger != "continuous") tts.speak("No hay gafas conectadas")
            return
        }
        _state.update { it.copy(busy = true, error = null) }
        vibrate()
        try {
            val jpeg = capturePhoto()
            val engine = engineForRequest()
            val text = engine.describe(jpeg, DEFAULT_QUESTION, _state.value.current)
            if (text.isBlank()) throw IOException("respuesta vacía")
            val cur = _state.value.current
            val same = cur != null && similarity(cur, text) >= 0.72
            val now = System.currentTimeMillis()
            _state.update { st ->
                val hist = if (same) st.history else (listOf(HistoryItem(now, text, now)) + st.history).take(40)
                st.copy(busy = false, current = text, history = hist, error = null)
            }
            if (!same || trigger != "continuous") tts.speak(text)
        } catch (e: CancellationException) {
            _state.update { it.copy(busy = false) }
            throw e
        } catch (e: Exception) {
            val msg = friendlyError(e)
            _state.update { it.copy(busy = false, error = msg) }
            if (trigger != "continuous") tts.speak("No pude ver. $msg")
        }
    }

    private suspend fun capturePhoto(): ByteArray {
        val url = ensureReceiverUrl()
        val requestId = "guide-${System.currentTimeMillis()}"
        val deferred = CompletableDeferred<ByteArray>()
        pending[requestId] = deferred
        try {
            return withTimeout(40_000) {
                withContext(Dispatchers.IO) {
                    val event = sdk.uploadPhoto(
                        PhotoRequest(
                            requestId = requestId,
                            size = PhotoSize.AUTO,
                            webhookUrl = url,
                            compress = PhotoCompression.MEDIUM,
                            save = false,
                            sound = false,
                            exposureTimeNs = null,
                            iso = null,
                        )
                    )
                    val response = event.response
                    if (response is PhotoResponse.Error) {
                        throw IOException(response.errorCode ?: response.errorMessage ?: "la cámara de las gafas falló")
                    }
                    normalizeJpeg(deferred.await())
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw IOException("la foto tardó demasiado")
        } finally {
            pending.remove(requestId)
        }
    }

    private fun onPhotoReceived(requestId: String?, jpeg: ByteArray) {
        val target = requestId?.let { pending[it] } ?: pending.values.firstOrNull { !it.isCompleted }
        target?.complete(jpeg)
    }

    /** Shrinks the glasses JPEG (up to 1280×960) to <= 768 px so cloud/local VLMs stay fast. */
    private fun normalizeJpeg(jpeg: ByteArray, maxDim: Int = 768): ByteArray {
        return try {
            val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return jpeg
            val w = bmp.width
            val h = bmp.height
            val scale = minOf(1f, maxDim.toFloat() / maxOf(w, h).toFloat())
            val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (w * scale).toInt(), (h * scale).toInt(), true) else bmp
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, baos)
            if (scaled !== bmp) scaled.recycle()
            bmp.recycle()
            baos.toByteArray()
        } catch (_: Exception) {
            jpeg
        }
    }

    private fun ensureReceiverUrl(): String {
        val ip = bestLocalIpv4() ?: throw IOException("sin Wi-Fi en el teléfono")
        if (!receiver.running) receiver.start()
        return "http://$ip:${receiver.port}/upload"
    }

    private fun bestLocalIpv4(): String? {
        val nics = try {
            Collections.list(NetworkInterface.getNetworkInterfaces())
        } catch (_: Exception) {
            return null
        }
        val candidates = ArrayList<Pair<String?, String>>()
        for (nic in nics) {
            try {
                if (!nic.isUp || nic.isLoopback) continue
                val addrs = Collections.list(nic.inetAddresses)
                    .filterIsInstance<Inet4Address>()
                    .filter { it.isSiteLocalAddress }
                for (a in addrs) {
                    val host = a.hostAddress ?: continue
                    candidates.add(nic.name to host)
                }
            } catch (_: Exception) {
            }
        }
        if (candidates.isEmpty()) return null
        candidates.firstOrNull { it.first?.startsWith("wlan") == true }?.let { return it.second }
        return candidates.first().second
    }

    // ------------------------------------------------------------- engines ----

    private fun modelDisplayName(fileName: String): String {
        val base = fileName.substringBeforeLast('.').removeSuffix("-it")
        return base.split('-', '_', ' ').filter { it.isNotBlank() }.joinToString(" ") { part ->
            if (part.length <= 4 && part.any { ch -> ch.isDigit() }) part.uppercase()
            else part.replaceFirstChar { ch -> ch.uppercaseChar() }
        }
    }

    private fun currentEngineLabel(): String {
        if (prefs.engine == "local") {
            val path = prefs.localModelPath.ifBlank { prefs.defaultModelPath(app) }
            val f = File(path)
            if (!f.isFile) return "Local · sin modelo (Ajustes)"
            val name = modelDisplayName(f.name)
            val st = _state.value
            return when {
                st.localLoading -> "Local · $name · cargando…"
                st.localReady -> "Local · $name · listo"
                else -> "Local · $name"
            }
        }
        val p = providerById(prefs.cloudProvider)
        return "Nube · " + if (p.id == "custom") "Personalizado" else p.label
    }

    private suspend fun engineForRequest(): VlmEngine {
        if (prefs.engine == "local") return localEngineFor(prefs.localModelPath, prefs.localUseGpu)
        val p = providerById(prefs.cloudProvider)
        if (p.id == "nous" && prefs.nousAuthMode == "oauth") {
            val token = nousAuth.accessToken().orEmpty().trim()
            if (token.isBlank()) throw IOException("inicia sesión con tu cuenta Nous en Ajustes")
            return CloudVlmEngine(
                prefs.cloudUrl.ifBlank { NousAuth.INFERENCE + "/chat/completions" }.trim(),
                prefs.cloudModel.ifBlank { "google/gemini-3.5-flash-lite" }.trim(),
                token,
            )
        }
        if (p.id == "openai" && prefs.openaiAuthMode == "oauth") {
            return CodexVlmEngine(codexAuth, prefs.cloudModel.ifBlank { "gpt-6-sol" }.trim())
        }
        return CloudVlmEngine(
            prefs.cloudUrl.ifBlank { p.url }.trim(),
            prefs.cloudModel.ifBlank { p.model }.trim(),
            prefs.providerKey(p.id).trim(),
        )
    }

    private fun localEngineFor(path: String, gpu: Boolean): LocalVlmEngine {
        var p = path
        if (p.isBlank()) {
            val def = prefs.defaultModelPath(app)
            if (File(def).isFile) {
                prefs.localModelPath = def
                p = def
            } else {
                throw IOException("falta descargar el modelo local en Ajustes")
            }
        }
        val spec = Triple(p, gpu, File(p).length())
        localEngine?.let { if (localSpec == spec) return it }
        localEngine?.closeEngine()
        val cache = File(app.cacheDir, "litertlm").apply { mkdirs() }.path
        return LocalVlmEngine(p, gpu, cache).also {
            localEngine = it
            localSpec = spec
        }
    }

    // ------------------------------------------------------------- settings ---

    fun setEngine(value: String) {
        prefs.engine = value
        refreshLabel()
        // Choosing local loads the model right now instead of waiting for the first "describe".
        if (value == "local") preloadLocalModel()
    }

    private var preloadJob: Job? = null

    /** Loads the local model into memory right away (when "Local" is picked or the app opens). */
    fun preloadLocalModel() {
        if (_state.value.localLoading) return
        preloadJob?.cancel()
        preloadJob = scope.launch {
            val path = prefs.localModelPath.ifBlank { prefs.defaultModelPath(app) }
            if (!File(path).isFile) {
                _state.update { it.copy(localLoading = false, localReady = false) }
                refreshLabel()
                return@launch
            }
            prefs.localModelPath = path
            _state.update { it.copy(localLoading = true, localReady = false) }
            refreshLabel()
            try {
                localEngineFor(path, prefs.localUseGpu).warmUp()
                _state.update { it.copy(localLoading = false, localReady = true) }
            } catch (e: CancellationException) {
                _state.update { it.copy(localLoading = false) }
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(localLoading = false, localReady = false, error = "No se pudo cargar el modelo local: ${friendlyError(e)}")
                }
            }
            refreshLabel()
        }
    }

    fun refreshLabel() {
        _state.update { it.copy(engineLabel = currentEngineLabel(), rev = it.rev + 1) }
    }

    fun setSpeechRate(rate: Float) {
        prefs.speechRate = rate
        tts.rate = rate
    }

    /** name = "" -> automatic (Latin American Spanish preferred). */
    fun setVoice(name: String) {
        prefs.ttsVoice = name
        tts.setVoice(name.ifBlank { null })
    }

    /** Selects a cloud provider preset and pre-fills its endpoint + default model. */
    fun setProvider(id: String) {
        val p = providerById(id)
        prefs.cloudProvider = p.id
        if (p.id != "custom") {
            prefs.cloudUrl = p.url
            prefs.cloudModel = if (p.id == "openai" && prefs.openaiAuthMode == "oauth") "gpt-6-sol" else p.model
        }
        _state.update { it.copy(login = DeviceLoginState(), engineLabel = currentEngineLabel(), rev = it.rev + 1) }
    }

    fun setProviderKey(id: String, value: String) {
        prefs.setProviderKey(id, value)
    }

    // -------------------------------------------------- subscription login ----

    fun setAuthMode(provider: String, mode: String) {
        when (provider) {
            "nous" -> {
                prefs.nousAuthMode = mode
                if (mode == "oauth") prefs.cloudUrl = NousAuth.INFERENCE + "/chat/completions"
            }
            "openai" -> {
                prefs.openaiAuthMode = mode
                if (mode == "oauth") {
                    prefs.cloudUrl = CodexAuth.API_BASE + "/responses"
                    prefs.cloudModel = "gpt-6-sol"
                } else {
                    prefs.cloudUrl = "https://api.openai.com/v1/chat/completions"
                    prefs.cloudModel = "gpt-5.4-mini"
                }
            }
        }
        _state.update { it.copy(login = DeviceLoginState(), engineLabel = currentEngineLabel(), rev = it.rev + 1) }
    }

    /** Device-code login for "nous" (Portal) or "openai" (ChatGPT subscription). */
    fun startLogin(provider: String) {
        loginJob?.cancel()
        loginCancelled = false
        _state.update { it.copy(login = DeviceLoginState(active = true, provider = provider)) }
        loginJob = scope.launch {
            try {
                when (provider) {
                    "nous" -> {
                        val dc = nousAuth.startDevice()
                        _state.update {
                            it.copy(login = DeviceLoginState(active = true, provider = provider, userCode = dc.userCode, url = dc.url))
                        }
                        nousAuth.poll(dc) { loginCancelled }
                        prefs.nousAuthMode = "oauth"
                        _state.update {
                            it.copy(login = DeviceLoginState(provider = provider, done = true), engineLabel = currentEngineLabel())
                        }
                        tts.speak("Sesión iniciada en Nous")
                    }
                    "openai" -> {
                        val dc = codexAuth.startDevice()
                        _state.update {
                            it.copy(login = DeviceLoginState(active = true, provider = provider, userCode = dc.userCode, url = CodexAuth.DEVICE_PAGE))
                        }
                        codexAuth.pollAndExchange(dc) { loginCancelled }
                        prefs.openaiAuthMode = "oauth"
                        if (prefs.cloudModel.isBlank() || prefs.cloudModel == "gpt-5.4-mini") prefs.cloudModel = "gpt-6-sol"
                        _state.update {
                            it.copy(login = DeviceLoginState(provider = provider, done = true), engineLabel = currentEngineLabel())
                        }
                        tts.speak("Sesión iniciada en OpenAI")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(login = DeviceLoginState(provider = provider, error = e.message ?: "Error de inicio de sesión"))
                }
            }
        }
    }

    fun cancelLogin() {
        loginCancelled = true
        loginJob?.cancel()
        loginJob = null
        _state.update { it.copy(login = DeviceLoginState(error = "Inicio de sesión cancelado")) }
    }

    fun logout(provider: String) {
        when (provider) {
            "nous" -> {
                prefs.nousAccess = ""
                prefs.nousRefresh = ""
                prefs.nousExpiresAt = 0L
                prefs.nousAuthMode = "key"
            }
            "openai" -> {
                prefs.codexAccess = ""
                prefs.codexRefresh = ""
                prefs.codexExpiresAt = 0L
                prefs.openaiAuthMode = "key"
                prefs.cloudModel = "gpt-5.4-mini"
                prefs.cloudUrl = "https://api.openai.com/v1/chat/completions"
            }
        }
        _state.update { it.copy(login = DeviceLoginState(), engineLabel = currentEngineLabel(), rev = it.rev + 1) }
        tts.speak("Sesión cerrada")
    }

    // ------------------------------------------------------- voice commands ----

    fun setVoiceCommands(on: Boolean) {
        prefs.voiceCommands = on
        _state.update { it.copy(voiceCommands = on) }
        if (on) main.post { voiceCommands.start() } else main.post { voiceCommands.stop() }
        tts.speak(
            if (on) "Comandos de voz activados. Di Klara mira para una descripción puntual, Klara continuo para el modo continuo, Klara ayuda para escuchar los comandos."
            else "Comandos de voz desactivados"
        )
    }

    /** «Klara, mira» -> one-shot description; doesn't turn continuous mode on. */
    private fun voiceDescribe() {
        describeNow()
    }

    /** «Klara, continuo» -> turns continuous mode on (or refreshes right away if already on). */
    private fun voiceContinuous() {
        if (_state.value.continuous) describeNow() else setContinuous(true)
    }

    private fun voiceDeactivate() {
        if (_state.value.continuous) {
            setContinuous(false)
        } else {
            // Nothing is running: stay silent (an old "Sin narración" reply made stray words noisy).
            tts.stop()
        }
    }

    private fun voiceHelp() {
        tts.speak(
            "Puedes decir: Klara, mira, para una descripción puntual. Klara, continuo, para el modo continuo. " +
                "Klara, para o Klara, detente, para desactivarlo. Y Klara, ayuda, para escuchar esta lista."
        )
    }

    fun deleteLocalModel() {
        val path = prefs.localModelPath.ifBlank { prefs.defaultModelPath(app) }
        localEngine?.closeEngine()
        localEngine = null
        localSpec = null
        try {
            val f = File(path)
            if (f.isFile) f.delete()
        } catch (_: Exception) {
        }
        if (path.startsWith(app.filesDir.path)) prefs.localModelPath = ""
        _state.update { it.copy(download = DownloadState(), localReady = false, localLoading = false, engineLabel = currentEngineLabel()) }
    }

    fun setIntervalSec(sec: Int) {
        prefs.intervalSec = sec.coerceIn(2, 15)
    }

    fun setLocalGpu(useGpu: Boolean) {
        prefs.localUseGpu = useGpu
        if (prefs.engine == "local") preloadLocalModel()
    }

    fun stopSpeaking() {
        tts.stop()
    }

    fun speakSample() {
        tts.speak("Hola. Soy Klara, tu guía. Cuando quieras, pulsa el botón y te digo lo que hay delante.")
    }

    fun setContinuous(on: Boolean) {
        prefs.continuous = on
        _state.update { it.copy(continuous = on) }
        continuousJob?.cancel()
        continuousJob = null
        if (!on) {
            tts.speak("Modo continuo desactivado")
            return
        }
        continuousJob = scope.launch {
            tts.speak("Modo continuo activado")
            while (isActive) {
                if (_state.value.connected && !_state.value.busy) runDescribe("continuous")
                delay(prefs.intervalSec.coerceIn(2, 15) * 1000L)
            }
        }
    }

    // ------------------------------------------------------------- models -----

    fun downloadModel(url: String = Prefs.MODEL_URL) {
        if (_state.value.download.active) return
        scope.launch(Dispatchers.IO) { downloadModelInternal(url) }
    }

    private fun downloadModelInternal(url: String) {
        val dir = File(app.filesDir, "models").apply { mkdirs() }
        val target = File(dir, Prefs.MODEL_FILENAME)
        val part = File(dir, Prefs.MODEL_FILENAME + ".part")
        _state.update { it.copy(download = DownloadState(active = true)) }
        var conn: HttpURLConnection? = null
        try {
            var current = URL(url)
            var redirects = 0
            while (true) {
                conn = (current.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 20_000
                    readTimeout = 30_000
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: throw IOException("redirección sin destino (HTTP $code)")
                    conn.disconnect()
                    current = URL(current, loc)
                    if (++redirects > 8) throw IOException("demasiadas redirecciones")
                    continue
                }
                break
            }
            val c = conn!!
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            val total = c.contentLengthLong
            var acc = 0L
            var last = 0L
            c.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        acc += n
                        val now = System.currentTimeMillis()
                        if (now - last > 350) {
                            last = now
                            _state.update {
                                it.copy(download = DownloadState(active = true, bytes = acc, total = if (total > 0) total else 0))
                            }
                        }
                    }
                }
            }
            c.disconnect()
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) throw IOException("no se pudo guardar el modelo")
            prefs.localModelPath = target.path
            prefs.engine = "local"
            _state.update {
                it.copy(
                    download = DownloadState(done = true, bytes = target.length(), total = target.length()),
                    engineLabel = currentEngineLabel(),
                )
            }
            tts.speak("Modelo local descargado")
            preloadLocalModel()
        } catch (e: Exception) {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
            _state.update { it.copy(download = DownloadState(error = friendlyError(e))) }
        }
    }

    fun importModel(uri: Uri) {
        if (_state.value.download.active) return
        scope.launch(Dispatchers.IO) {
            val dir = File(app.filesDir, "models").apply { mkdirs() }
            val target = File(dir, Prefs.MODEL_FILENAME)
            val part = File(dir, Prefs.MODEL_FILENAME + ".part")
            _state.update { it.copy(download = DownloadState(active = true)) }
            try {
                val input = app.contentResolver.openInputStream(uri) ?: throw IOException("no se pudo abrir el archivo")
                var acc = 0L
                var last = 0L
                input.use { ins ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            acc += n
                            val now = System.currentTimeMillis()
                            if (now - last > 350) {
                                last = now
                                _state.update { it.copy(download = DownloadState(active = true, bytes = acc, total = 0)) }
                            }
                        }
                    }
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) throw IOException("no se pudo guardar el modelo")
                prefs.localModelPath = target.path
                prefs.engine = "local"
                _state.update {
                    it.copy(
                        download = DownloadState(done = true, bytes = target.length(), total = target.length()),
                        engineLabel = currentEngineLabel(),
                    )
                }
                tts.speak("Modelo local listo")
                preloadLocalModel()
            } catch (e: Exception) {
                _state.update { it.copy(download = DownloadState(error = friendlyError(e))) }
            }
        }
    }

    // ------------------------------------------------------------- helpers ----

    private fun friendlyError(e: Exception): String = when (e) {
        is UnknownHostException -> "sin conexión a internet"
        is SocketTimeoutException -> "el servidor no respondió"
        else -> (e.message ?: e.javaClass.simpleName).take(140)
    }

    private fun vibrate() {
        try {
            val v: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                app.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v?.vibrate(VibrationEffect.createOneShot(45, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v?.vibrate(45)
            }
        } catch (_: Exception) {
        }
    }
}
