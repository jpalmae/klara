package com.klara.guia

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Paleta de marca KLARA (manual de identidad, alto contraste WCAG sobre Azul Noche)
private val Bg = Color(0xFF0F172A)         // Azul Noche
private val Card = Color(0xFF1E293B)       // superficie oscura
private val Primary = Color(0xFF1D4ED8)    // Azul Principal (botones primarios)
private val Accent = Color(0xFF06B6D4)     // Cyan Eléctrico (acentos, indicadores)
private val Ok = Color(0xFF14B8A6)         // Teal (estados correctos; versión clara de #0D9488)
private val Muted = Color(0xFF94A3B8)
private val Danger = Color(0xFFFF6B6B)
private val Line = Color(0xFF334155)

private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

private fun fmtTime(ms: Long): String = timeFmt.format(Date(ms))

@Composable
fun KlaraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            onPrimary = Color.Black,
            background = Bg,
            onBackground = Color.White,
            surface = Card,
            onSurface = Color.White,
            surfaceVariant = Color(0xFF263449),
            onSurfaceVariant = Color(0xFFCBD5E1),
            error = Danger,
        ),
        content = content,
    )
}

@Composable
fun GuideApp(controller: GuideController) {
    val state by controller.state.collectAsState()
    var showSettings by remember { mutableStateOf(false) }
    KlaraTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = Bg) {
            if (showSettings) {
                SettingsScreen(controller, state) { showSettings = false }
            } else {
                MainScreen(controller, state) { showSettings = true }
            }
        }
    }
}

@Composable
private fun MainScreen(controller: GuideController, state: GuideState, onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painter = painterResource(R.drawable.ic_logo_isotipo),
                contentDescription = null,
                modifier = Modifier.height(42.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text("KLARA", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Black, letterSpacing = 3.sp)
            Spacer(Modifier.width(8.dp))
            Text("guía por voz", color = Muted, fontSize = 12.sp)
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Box(
                Modifier
                    .size(12.dp)
                    .background(if (state.connected) Ok else Color(0xFF6B6B6B), RoundedCornerShape(6.dp))
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (state.connected) {
                        state.deviceName + " conectada" + (state.battery?.let { " · $it %" } ?: "")
                    } else {
                        "Sin gafas conectadas"
                    },
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(state.engineLabel, color = Muted, fontSize = 13.sp)
            }
            OutlinedButton(
                onClick = onOpenSettings,
                modifier = Modifier.height(52.dp),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, Line),
            ) {
                Text("Ajustes", color = Color.White, fontSize = 16.sp)
            }
        }

        if (!state.connected) {
            Spacer(Modifier.height(12.dp))
            ConnectCard(controller, state)
        }

        Spacer(Modifier.height(12.dp))

        Button(
            onClick = { controller.describeNow() },
            enabled = state.connected && !state.busy,
            modifier = Modifier
                .fillMaxWidth()
                .height(112.dp)
                .semantics { contentDescription = "Qué hay delante. Toca para escuchar una descripción" },
            shape = RoundedCornerShape(28.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Primary,
                contentColor = Color.White,
                disabledContainerColor = Color(0xFF334155),
                disabledContentColor = Color(0xFF94A3B8),
            ),
        ) {
            Text(
                if (state.busy) "MIRANDO…" else "¿QUÉ HAY DELANTE?",
                fontSize = 27.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.sp,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text("También puedes pulsar el botón de las gafas.", color = Muted, fontSize = 14.sp)

        Spacer(Modifier.height(10.dp))

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(64.dp)
                    .background(Card, RoundedCornerShape(18.dp))
                    .clickable(enabled = state.connected) { controller.setContinuous(!state.continuous) }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Modo continuo", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (state.continuous) "Describe cada ${controller.prefs.intervalSec} s" else "Desactivado",
                        color = Muted,
                        fontSize = 12.sp,
                    )
                }
                Switch(
                    checked = state.continuous,
                    onCheckedChange = { controller.setContinuous(it) },
                    enabled = state.connected,
                )
            }
            OutlinedButton(
                onClick = { controller.stopSpeaking() },
                modifier = Modifier.height(64.dp),
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, Line),
            ) {
                Text("Silenciar", color = Color.White, fontSize = 16.sp)
            }
        }

        Spacer(Modifier.height(12.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Card, RoundedCornerShape(22.dp))
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text("ÚLTIMA DESCRIPCIÓN", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
            Spacer(Modifier.height(8.dp))
            if (state.current == null) {
                Text(
                    if (state.connected) "Aún no has pedido ninguna descripción."
                    else "Conecta las gafas y pulsa el botón azul o el de las gafas.",
                    color = Muted,
                    fontSize = 18.sp,
                )
            } else {
                Text(
                    state.current,
                    color = Color.White,
                    fontSize = 24.sp,
                    lineHeight = 32.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
                Spacer(Modifier.height(10.dp))
                Text("A las ${fmtTime(state.history.firstOrNull()?.time ?: System.currentTimeMillis())}", color = Muted, fontSize = 12.sp)
            }
            if (state.error != null) {
                Spacer(Modifier.height(10.dp))
                Text("Error: ${state.error}", color = Danger, fontSize = 15.sp)
            }
            if (state.history.size > 1) {
                Spacer(Modifier.height(16.dp))
                Text("ANTES", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
                Spacer(Modifier.height(6.dp))
                state.history.drop(1).take(12).forEach { h ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text(fmtTime(h.time), color = Color(0xFF7A7F87), fontSize = 12.sp, modifier = Modifier.width(70.dp))
                        Text(h.text, color = Color(0xFFC9CCD1), fontSize = 15.sp, lineHeight = 20.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectCard(controller: GuideController, state: GuideState) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Card, RoundedCornerShape(22.dp))
            .padding(16.dp),
    ) {
        Text("Conecta tus gafas Mentra Live", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text("Enciéndelas y acerca el teléfono.", color = Muted, fontSize = 14.sp)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { controller.startScan() },
                enabled = !state.scanning,
                modifier = Modifier.weight(1f).height(60.dp),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2C2F36), contentColor = Color.White),
            ) {
                Text(if (state.scanning) "Buscando…" else "Buscar gafas", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = { controller.connectSaved() },
                modifier = Modifier.height(60.dp),
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, Line),
            ) {
                Text("Últimas", color = Color.White, fontSize = 16.sp)
            }
        }
        state.devices.forEach { d ->
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { controller.connect(d) },
                modifier = Modifier.fillMaxWidth().height(60.dp),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1F3A2B), contentColor = Color.White),
            ) {
                Text("Conectar a ${d.name}", fontSize = 17.sp)
            }
        }
        if (state.scanning) {
            Spacer(Modifier.height(8.dp))
            Text("Buscando gafas Mentra Live por Bluetooth…", color = Muted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun SettingsScreen(controller: GuideController, state: GuideState, onBack: () -> Unit) {
    val prefs = controller.prefs
    val ctx = LocalContext.current
    var interval by remember { mutableStateOf(prefs.intervalSec.toFloat()) }
    var rate by remember { mutableStateOf(prefs.speechRate) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) controller.importModel(uri)
    }

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier.height(52.dp),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, Line),
            ) {
                Text("Volver", color = Color.White, fontSize = 16.sp)
            }
            Spacer(Modifier.width(12.dp))
            Text("Ajustes", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }

        Spacer(Modifier.height(18.dp))
        SectionTitle("Motor de descripción")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            EngineButton("Nube", "Internet, más preciso", prefs.engine == "cloud", Modifier.weight(1f)) {
                controller.setEngine("cloud")
            }
            EngineButton("Local", "En el teléfono, sin internet", prefs.engine == "local", Modifier.weight(1f)) {
                controller.setEngine("local")
            }
        }

        if (prefs.engine == "cloud") {
            Spacer(Modifier.height(14.dp))
            Text("Proveedor", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            CLOUD_PROVIDERS.chunked(2).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rowItems.forEach { p ->
                        ProviderChip(p.label, prefs.cloudProvider == p.id, Modifier.weight(1f)) {
                            controller.setProvider(p.id)
                        }
                    }
                    repeat(2 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            val provider = providerById(prefs.cloudProvider)
            val authKey = when (provider.id) {
                "nous" -> prefs.nousAuthMode
                "openai" -> prefs.openaiAuthMode
                else -> ""
            }
            var url by remember(provider.id, authKey) { mutableStateOf(prefs.cloudUrl) }
            var model by remember(provider.id, authKey) { mutableStateOf(prefs.cloudModel) }
            var key by remember(provider.id, authKey) { mutableStateOf(prefs.providerKey(provider.id)) }
            if (provider.id == "custom") {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it; prefs.cloudUrl = it; controller.refreshLabel() },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("URL (…/chat/completions)") },
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
            } else {
                Text(
                    when {
                        provider.id == "openai" && prefs.openaiAuthMode == "oauth" -> CodexAuth.API_BASE + "/responses"
                        provider.id == "nous" && prefs.nousAuthMode == "oauth" -> NousAuth.INFERENCE + "/chat/completions"
                        else -> provider.url
                    },
                    color = Muted,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(8.dp))
            }
            OutlinedTextField(
                value = model,
                onValueChange = { model = it; prefs.cloudModel = it; controller.refreshLabel() },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Modelo") },
                singleLine = true,
            )
            val isNous = provider.id == "nous"
            val isOpenAi = provider.id == "openai"
            val authMode = when {
                isNous -> prefs.nousAuthMode
                isOpenAi -> prefs.openaiAuthMode
                else -> "key"
            }
            val hasSession = when {
                isNous -> prefs.nousRefresh.isNotBlank()
                isOpenAi -> prefs.codexRefresh.isNotBlank()
                else -> false
            }
            val usesOAuth = (isNous || isOpenAi) && authMode == "oauth"
            if (!usesOAuth) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it; controller.setProviderKey(provider.id, it) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Clave API (Bearer)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
                Spacer(Modifier.height(6.dp))
                Text(provider.keyHint, color = Muted, fontSize = 12.sp)
            }
            if (isNous || isOpenAi) {
                Spacer(Modifier.height(12.dp))
                Text("Autenticación", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    ProviderChip("Clave API", authMode == "key", Modifier.weight(1f)) {
                        controller.setAuthMode(provider.id, "key")
                    }
                    ProviderChip(if (isNous) "Cuenta Nous" else "Cuenta ChatGPT", authMode == "oauth", Modifier.weight(1f)) {
                        controller.setAuthMode(provider.id, "oauth")
                    }
                }
                if (usesOAuth) {
                    Spacer(Modifier.height(10.dp))
                    val login = state.login
                    if (login.active && login.provider == provider.id) {
                        Text("1) Abre esta página y aprueba el acceso:", color = Muted, fontSize = 13.sp)
                        Text(login.url, color = Accent, fontSize = 13.sp)
                        Spacer(Modifier.height(8.dp))
                        Text("2) Ingresa este código:", color = Muted, fontSize = 13.sp)
                        Text(login.userCode, color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.Black, letterSpacing = 6.sp)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { openUrl(ctx, login.url) },
                                modifier = Modifier.weight(1f).height(54.dp),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = Color.White),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) {
                                Text("Abrir navegador", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = { controller.cancelLogin() },
                                modifier = Modifier.weight(1f).height(54.dp),
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, Line),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) {
                                Text("Cancelar", color = Color.White, fontSize = 14.sp)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text("Esperando confirmación…", color = Muted, fontSize = 13.sp)
                    } else if (hasSession) {
                        Text("Sesión iniciada. El token se renueva solo.", color = Ok, fontSize = 14.sp)
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { controller.logout(provider.id) },
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, Line),
                        ) {
                            Text("Cerrar sesión", color = Color.White, fontSize = 15.sp)
                        }
                    } else {
                        Button(
                            onClick = { controller.startLogin(provider.id) },
                            modifier = Modifier.fillMaxWidth().height(56.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = Color.White),
                        ) {
                            Text(if (isNous) "Iniciar sesión con Nous" else "Iniciar sesión con ChatGPT", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }
                        login.error?.takeIf { login.provider == provider.id }?.let {
                            Spacer(Modifier.height(6.dp))
                            Text("Error: $it", color = Danger, fontSize = 13.sp)
                        }
                    }
                }
            }
        } else {
            Spacer(Modifier.height(14.dp))
            val ctx = LocalContext.current
            val path = prefs.localModelPath.ifBlank { prefs.defaultModelPath(ctx) }
            val f = File(path)
            val hasModel = f.isFile
            Text(
                if (hasModel) "Modelo listo: ${f.name} (${"%.1f".format(f.length() / 1e9)} GB)"
                else "Sin modelo local todavía",
                color = if (hasModel) Ok else Accent,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            val dl = state.download
            if (dl.active) {
                val frac = if (dl.total > 0) (dl.bytes.toFloat() / dl.total).coerceIn(0f, 1f) else 0f
                LinearProgressIndicator(
                    progress = { frac },
                    modifier = Modifier.fillMaxWidth().height(10.dp),
                    color = Accent,
                    trackColor = Color(0xFF2A2C31),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (dl.total > 0) "Descargando… ${"%.0f".format(dl.bytes / 1e6)} de ${"%.0f".format(dl.total / 1e6)} MB"
                    else "Copiando… ${"%.0f".format(dl.bytes / 1e6)} MB",
                    color = Muted,
                    fontSize = 13.sp,
                )
            }
            dl.error?.let {
                Text("Error: $it", color = Danger, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
            }
            if (!hasModel) {
                Button(
                    onClick = { controller.downloadModel() },
                    enabled = !dl.active,
                    modifier = Modifier.fillMaxWidth().height(60.dp),
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = Color.White),
                ) {
                    Text("Descargar Gemma 4 E2B (2,5 GB)", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { picker.launch(arrayOf("*/*")) },
                    enabled = !dl.active,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, Line),
                ) {
                    Text("Elegir archivo .litertlm", color = Color.White, fontSize = 16.sp)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { picker.launch(arrayOf("*/*")) },
                        enabled = !dl.active,
                        modifier = Modifier.weight(1f).height(54.dp),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, Line),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("Cambiar archivo", color = Color.White, fontSize = 13.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { controller.deleteLocalModel() },
                        enabled = !dl.active,
                        modifier = Modifier.weight(1f).height(54.dp),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, Line),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("Borrar modelo", color = Color.White, fontSize = 13.sp, maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Aceleración por GPU", color = Color.White, fontSize = 16.sp)
                    Text("Más rápido en teléfonos compatibles", color = Muted, fontSize = 12.sp)
                }
                Switch(checked = prefs.localUseGpu, onCheckedChange = { controller.setLocalGpu(it) })
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "Recomendado: 8 GB de RAM o más. La primera carga del modelo tarda unos segundos. Se usa Gemma 4 E2B (.litertlm) con LiteRT-LM.",
                color = Muted,
                fontSize = 12.sp,
            )
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("Modo continuo")
        Text("Cada ${interval.toInt()} segundos", color = Color.White, fontSize = 15.sp)
        Slider(
            value = interval,
            onValueChange = { interval = it; controller.setIntervalSec(it.toInt()) },
            valueRange = 2f..12f,
            steps = 9,
        )

        SectionTitle("Voz")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Velocidad: ${"%.1f".format(rate)}×", color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { controller.speakSample() }) {
                Text("Probar voz", color = Accent, fontSize = 15.sp)
            }
        }
        Slider(
            value = rate,
            onValueChange = { rate = it; controller.setSpeechRate(it) },
            valueRange = 0.6f..1.6f,
            steps = 9,
        )

        Spacer(Modifier.height(6.dp))
        Text("Acento de la voz", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        VoiceRow("Automática (latinoamericano primero)", prefs.ttsVoice.isBlank()) {
            controller.setVoice("")
            controller.speakSample()
        }
        state.voices.forEach { v ->
            VoiceRow(v.label, prefs.ttsVoice == v.name) {
                controller.setVoice(v.name)
                controller.speakSample()
            }
        }
        if (state.voices.isEmpty()) {
            Text("Cargando voces del sistema…", color = Muted, fontSize = 13.sp)
        }
        SectionTitle("Comandos de voz")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Escuchar «Klara, mira» y «Klara, para»", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Di «Klara, mira» para una descripción puntual, «Klara, continuo» para el modo continuo, «Klara, para» o «detente» para desactivarlo, y «Klara, ayuda» para escuchar esta lista. Escucha con el micrófono del teléfono mientras la app está abierta.",
                    color = Muted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
            Switch(checked = state.voiceCommands, onCheckedChange = { controller.setVoiceCommands(it) })
        }
        Spacer(Modifier.height(28.dp))
    }
}

private fun openUrl(ctx: android.content.Context, url: String) {
    try {
        ctx.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: Exception) {
    }
}

@Composable
private fun ProviderChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .height(50.dp)
            .background(if (selected) Primary else Card, RoundedCornerShape(14.dp))
            .border(1.dp, if (selected) Primary else Line, RoundedCornerShape(14.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun VoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Text(label, color = Color.White, fontSize = 16.sp)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text.uppercase(),
        color = Muted,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.4.sp,
        modifier = Modifier.padding(top = 6.dp, bottom = 8.dp),
    )
}

@Composable
private fun EngineButton(
    title: String,
    subtitle: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier
            .heightIn(min = 86.dp)
            .background(if (selected) Primary else Card, RoundedCornerShape(18.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            title,
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(subtitle, color = if (selected) Color(0xFFDBEAFE) else Muted, fontSize = 12.sp, lineHeight = 15.sp)
    }
}
