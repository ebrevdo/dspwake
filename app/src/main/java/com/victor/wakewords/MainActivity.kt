package com.victor.wakewords

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.victor.dspwake.AudioCapture
import com.victor.dspwake.DeviceReport
import com.victor.dspwake.DspWake
import com.victor.dspwake.EngineState
import com.victor.dspwake.Requirement
import com.victor.dspwake.WakeWord
import com.victor.dspwake.WakeWordEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Bg = Color(0xFF101318)
private val Card = Color(0xFF181D25)
private val Dim = Color(0xFF8D97A5)
private val Green = Color(0xFF8BE28B)
private val Red = Color(0xFFFF8A80)
private val Amber = Color(0xFFFFD180)

/** Simple UI over the DspWake library: everything hardware-specific lives in the library. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 1)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize(), color = Bg) { Screen() } } }
    }
}

@Composable
private fun Screen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<DeviceReport?>(null) }
    var engine by remember { mutableStateOf<WakeWordEngine?>(null) }
    var reqs by remember { mutableStateOf<List<Requirement>>(emptyList()) }
    var state by remember { mutableStateOf(EngineState.STOPPED) }
    var words by remember { mutableStateOf<List<WakeWord>>(emptyList()) }
    var log by remember { mutableStateOf<List<String>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    var showChecks by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        withContext(Dispatchers.IO) {
            if (DspWake.Shizuku.granted()) DspWake.Shizuku.connect()
            report = DspWake.probe(ctx)
            engine = DspWake.engine(ctx)
            reqs = engine?.requirements().orEmpty()
        }
    }
    LaunchedEffect(engine) {
        while (true) {
            engine?.let { e -> state = e.state; words = e.words() }
            log = synchronized(App.log) { App.log.toList() }
            delay(700)
        }
    }

    LazyColumn(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Palabras DSP", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(top = 12.dp))
            Text("Tus palabras de activación, escuchadas por el chip de audio de bajo consumo.", fontSize = 13.sp, color = Dim)
        }

        // ---- device
        item {
            CardBox {
                val r = report
                if (r == null) Text("Comprobando el móvil…", color = Dim)
                else {
                    Text(r.platform.label + " · " + r.socModel, color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text(if (engine != null) "Compatible: ${engine!!.displayName}" else r.summary,
                        fontSize = 13.sp, color = if (engine != null) Green else Red)
                    TextButton({ showChecks = !showChecks }) { Text(if (showChecks) "Ocultar comprobaciones" else "Ver comprobaciones") }
                    if (showChecks) r.checks.forEach { c ->
                        Text((when (c.ok) { true -> "✓ "; false -> "✗ "; null -> "? " }) + c.name + ": " + c.detail,
                            fontSize = 12.sp, color = when (c.ok) { true -> Dim; false -> Red; null -> Amber })
                    }
                }
            }
        }

        val e = engine
        if (e != null) {
            // ---- requirements
            if (reqs.any { !it.satisfied }) item { Requirements(e, reqs) { reload++ } }

            // ---- listening switch + sensitivity
            item {
                CardBox {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(when (state) { EngineState.LISTENING -> "Escuchando"; EngineState.STARTING -> "Arrancando…"; else -> "Parado" },
                                fontWeight = FontWeight.SemiBold, fontSize = 18.sp, color = if (state == EngineState.LISTENING) Green else Color.White)
                            Text(if (e.capabilities.becomesAssistant) "Mientras escucha, esta app es el asistente; al invocarlo se abre el tuyo."
                                else "", fontSize = 12.sp, color = Dim)
                        }
                        Switch(state != EngineState.STOPPED, enabled = state != EngineState.STARTING && reqs.all { it.satisfied }, onCheckedChange = { on ->
                            scope.launch(Dispatchers.IO) { if (on) message = e.start() else e.stop() }
                        })
                    }
                    var s by remember { mutableFloatStateOf(e.sensitivity.toFloat()) }
                    Text("Sensibilidad: ${s.toInt()}", color = Color.White, modifier = Modifier.padding(top = 8.dp))
                    Slider(s, { s = it }, valueRange = 0f..100f, steps = 9,
                        onValueChangeFinished = { scope.launch(Dispatchers.IO) { e.sensitivity = s.toInt() } })
                    Text("Más alta: te oye mejor pero salta más con sonidos parecidos.", fontSize = 12.sp, color = Dim)
                }
            }

            // ---- new word
            item { NewWord(e, state) { message = it } }
            message?.let { m -> item { Text(m, color = if (m.startsWith("✓")) Green else Red, fontSize = 13.sp) } }
            items(words, key = { it.id }) { w -> WordCard(e, w) { message = it } }
        }

        item { Text("Actividad", fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.padding(top = 8.dp)) }
        items(log) { l ->
            Text(l, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                color = if ("🎤" in l) Green else if ("rror" in l || "Fallo" in l || "No se pudo" in l) Red else Dim)
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun Requirements(@Suppress("UNUSED_PARAMETER") e: WakeWordEngine, reqs: List<Requirement>, onChanged: () -> Unit) {
    CardBox {
        Text("Antes de empezar", color = Color.White, fontWeight = FontWeight.SemiBold)
        reqs.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                Column(Modifier.weight(1f)) {
                    Text((if (r.satisfied) "✓ " else "✗ ") + r.title, color = if (r.satisfied) Green else Color.White, fontSize = 14.sp)
                    Text(r.detail, fontSize = 12.sp, color = Dim)
                }
                if (!r.satisfied && r.id == "shizuku") TextButton({ DspWake.Shizuku.requestPermission(); onChanged() }) { Text("Permitir") }
            }
        }
        TextButton(onChanged) { Text("Volver a comprobar") }
    }
}

@Composable
private fun NewWord(e: WakeWordEngine, state: EngineState, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var recs by remember { mutableStateOf<List<ShortArray>>(emptyList()) }
    var recording by remember { mutableStateOf(false) }
    var level by remember { mutableFloatStateOf(0f) }
    var creating by remember { mutableStateOf(false) }
    val need = e.capabilities.recordingsPerWord
    CardBox {
        Text("Nueva palabra", color = Color.White, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Palabra o frase corta") })
        Text("Grábala $need veces, en tono normal y desde donde sueles hablarle al móvil.", fontSize = 12.sp, color = Dim,
            modifier = Modifier.padding(top = 6.dp))
        if (recording) LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            FilledTonalButton({
                recording = true
                scope.launch {
                    val pcm = withContext(Dispatchers.IO) { AudioCapture.recordUtterance { level = it } }
                    recording = false
                    if (pcm == null) onMessage("No te he oído. Prueba otra vez.") else recs = (recs + listOf(pcm)).takeLast(need)
                }
            }, enabled = name.isNotBlank() && !recording && !creating) { Text("Grabar ${minOf(recs.size + 1, need)}/$need") }
            Button({
                creating = true
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { e.addWord(name.trim(), recs) }.exceptionOrNull() }
                    creating = false
                    if (r == null) { onMessage("✓ «${name.trim()}» creada"); name = ""; recs = emptyList() }
                    else onMessage(r.message ?: r.toString())
                }
            }, enabled = recs.size == need && !creating && !recording) { Text(if (creating) "Creando…" else "Crear") }
        }
        if (recs.isNotEmpty()) TextButton({ recs = emptyList() }) { Text("Empezar de nuevo") }
        if (state != EngineState.LISTENING) Text("Se activará al empezar a escuchar.", fontSize = 12.sp, color = Dim)
    }
}

@Composable
private fun WordCard(e: WakeWordEngine, w: WakeWord, onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("app", 0) }
    var action by remember(w.id) { mutableStateOf(prefs.getString("action_${w.id}", "").orEmpty()) }
    var saved by remember(w.id) { mutableStateOf(action) }
    var confirm by remember { mutableStateOf(false) }
    var count by remember { mutableIntStateOf(0) }
    LaunchedEffect(w.id) { while (true) { count = prefs.getInt("count_${w.id}", 0); delay(700) } }
    CardBox {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("«${w.name}»", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                Text("calidad ${w.quality} · $count detecciones", fontSize = 12.sp, color = Dim)
            }
            Switch(w.enabled, { on -> scope.launch(Dispatchers.IO) { e.setEnabled(w.id, on) } })
        }
        OutlinedTextField(action, { action = it }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true,
            label = { Text("Comando al detectar (opcional)") },
            placeholder = { Text("input keyevent KEYCODE_MEDIA_PLAY_PAUSE") },
            trailingIcon = { if (action != saved) TextButton({ prefs.edit().putString("action_${w.id}", action).apply(); saved = action }) { Text("Guardar") } })
        TextButton({
            if (!confirm) { confirm = true; return@TextButton }
            scope.launch(Dispatchers.IO) { e.removeWord(w.id); prefs.edit().remove("action_${w.id}").remove("count_${w.id}").apply(); onMessage("Borrada «${w.name}»") }
        }) { Text(if (confirm) "Pulsa otra vez para borrar" else "Borrar", color = Red) }
    }
}

@Composable
private fun CardBox(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Card, RoundedCornerShape(14.dp)).padding(14.dp), content = content)
}
