# DspWake

**DspWake** es una librería Android para usar **palabras de activación propias** («hola perra», «oye tú», lo que quieras) detectadas por el **chip de audio de bajo consumo** del móvil, el mismo que usa «OK Google»: escucha con la pantalla apagada y el procesador principal dormido, gastando muy poco.

Cada fabricante de chips hace esto de una forma distinta y, en general, solo lo deja usar a las apps del sistema. La librería pretende ser **universal**: ofrece una única API y, por debajo, una implementación (*backend*) por plataforma de hardware. Al arrancar, detecta el procesador del móvil, comprueba que existen las interfaces y piezas que necesita (con llamadas de prueba que capturan los errores) y elige el backend correspondiente. La app que la usa no cambia de un móvil a otro.

Hoy hay **un backend: Qualcomm Snapdragon**. El resto de plataformas se irán añadiendo; las funciones que cada una permita pueden variar, y la API lo expone con `Capabilities`.

Este repositorio contiene:

| Carpeta | Qué es |
|---|---|
| `dspwake/` | La librería (módulo Android). |
| `app/` | **Palabras DSP**, una app de ejemplo: solo interfaz sobre la librería. |
| `scripts/qualcomm/` | Script que extrae de los APKs de Qualcomm los archivos que necesita su backend y los mete en la librería. |

> **Aviso.** La librería usa APIs ocultas de Android y librerías propietarias del fabricante, a las que se llega con los privilegios de [Shizuku](https://shizuku.rikka.app/). No es una API estable: una actualización del sistema puede romperla. Úsala bajo tu responsabilidad.

## Compatibilidad

| Plataforma | Ejemplos | Estado | Notas |
|---|---|---|---|
| **Qualcomm Snapdragon** | Snapdragon 8 Elite (SM8750), 8 Gen 3/2/1 | ✅ **Soportado** (probado en SM8750, Android 17) | Palabras propias en el DSP con Qualcomm SVA (UDK). Requiere Shizuku y archivos de Qualcomm. Ver [abajo](#plataforma-qualcomm-snapdragon). Otros Snapdragon recientes probablemente funcionen; sin probar. |
| Google Tensor | Pixel 6–10 (GS101, Tensor G2–G5) | ❌ Sin soporte | Sound Trigger propio de Google; por lo visto solo con sus modelos. Por investigar. |
| Samsung Exynos | Exynos 2400/2500 | ❌ Sin soporte | Sound Trigger con el motor de Samsung (Bixby). Por investigar. |
| MediaTek | Dimensity, Helio | ❌ Sin soporte | Algunos chips tienen detección de voz de bajo consumo; por investigar. |
| Unisoc | T6xx, T7xx | ❌ Sin soporte | — |
| Sin chip de bajo consumo / otros | — | ❌ No posible | Sin hardware dedicado, la escucha continua tendría que hacerla el procesador principal (alto consumo), lo que la librería no hace. |

La compatibilidad real de un móvil se averigua en tiempo de ejecución con `DspWake.probe()`.

## Instalación

La librería es un módulo Gradle. Cópialo a tu proyecto.

**Antes de compilar**, ejecuta el script de cada plataforma que quieras soportar para meter en la librería los archivos del fabricante (no se distribuyen porque son propietarios). Para Qualcomm, ver [Archivos de Qualcomm](#archivos-de-qualcomm). Si una compilación no los incluye, la librería lo indica en `engine.requirements()`.

```kotlin
// settings.gradle.kts
include(":app", ":dspwake")

// app/build.gradle.kts
dependencies {
    implementation(project(":dspwake"))
}
```

- `minSdk` 31 (Android 12) o superior.
- La librería **añade a tu app** (por *manifest merge*) el permiso `RECORD_AUDIO`, el proveedor de Shizuku, un `VoiceInteractionService` y una instrumentación. Los necesita para hacerse asistente mientras escucha (ver Qualcomm).
- Si usas R8, las reglas necesarias vienen en `consumer-rules.pro`.
- Tu app tiene que pedir `RECORD_AUDIO` al usuario si va a grabar palabras con `AudioCapture`.

### Inicialización obligatoria

Algunos backends (Qualcomm) arrancan el motor de escucha **en un proceso nuevo** de tu app. Por eso hay que crear el motor y registrar los listeners en `Application.onCreate`, no en una actividad:

```kotlin
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        DspWake.addListener(object : WakeWordListener {
            override fun onDetected(word: WakeWord, confidence: Int) {
                // Se ha dicho la palabra. Haz lo que quieras: abrir una pantalla, lanzar un comando…
            }
        })
        Thread { DspWake.engine(this) }.start()
    }
}
```

## Ejemplo de uso

```kotlin
// 1. ¿Es compatible este móvil?
val report = DspWake.probe(context)          // no cambia nada en el móvil
if (!report.compatible) { show(report.summary); return }
val engine = DspWake.engine(context)!!

// 2. Requisitos (Shizuku, archivos del fabricante incluidos en la compilación…)
for (r in engine.requirements().filter { !it.satisfied }) {
    // r.id == "shizuku": DspWake.Shizuku.requestPermission()
    // el resto: muestra r.title y r.detail
}

// 3. Crear una palabra con las grabaciones del usuario (bloqueante: fuera del hilo principal)
val recordings = List(engine.capabilities.recordingsPerWord) {
    AudioCapture.recordUtterance() ?: error("no se oyó nada")
}
val word = engine.addWord("hola perra", recordings)

// 4. Escuchar
engine.start()        // en Qualcomm la app se reinicia una vez; las detecciones llegan al listener
engine.sensitivity = 60
// …
engine.stop()         // libera el chip y devuelve el asistente al que tenía el usuario
```

La app `app/` es un ejemplo completo con interfaz (Compose).

## API

Todo está en el paquete `com.victor.dspwake`.

### `DspWake`

| Miembro | Descripción |
|---|---|
| `probe(context): DeviceReport` | Detecta el procesador y ejecuta las comprobaciones del backend que le corresponde. No cambia nada en el móvil. |
| `engine(context): WakeWordEngine?` | El motor de este móvil (uno por proceso) o `null` si la plataforma no tiene backend. |
| `addListener(l)` / `removeListener(l)` | Escucha detecciones, cambios de estado y mensajes de registro. |
| `DspWake.Shizuku.running()` / `granted()` / `requestPermission()` / `connect()` / `connected()` | Estado de Shizuku para los backends que lo necesitan. |
| `DspWake.Shizuku.run(cmd): String?` | Ejecuta un comando con los privilegios de Shizuku (útil para acciones al detectar). |

### `DeviceReport`

`platform` (`Platform`), `socManufacturer`, `socModel`, `androidSdk`, `checks` (lista de `Check(name, ok, detail)`; `ok == null` significa que no se pudo comprobar, por ejemplo sin Shizuku), `backendId`, `summary`, `compatible`.

### `WakeWordEngine`

| Miembro | Descripción |
|---|---|
| `id`, `displayName` | Identificador y nombre del backend. |
| `capabilities: Capabilities` | Qué permite esta plataforma (ver abajo). |
| `requirements(): List<Requirement>` | Lo que hace falta para funcionar y si está cumplido. |
| `state: EngineState` | `STOPPED`, `STARTING`, `LISTENING`. |
| `start(): String?` / `stop()` | Empieza o deja de escuchar las palabras activadas. |
| `words(): List<WakeWord>` | Palabras creadas (`id`, `name`, `enabled`, `quality` 0–100). |
| `addWord(name, recordings, replaceId?)` | Crea (o vuelve a entrenar) una palabra con `capabilities.recordingsPerWord` grabaciones PCM de 16 kHz mono. Lanza `WakeWordException`. |
| `removeWord(id)`, `setEnabled(id, enabled)` | Borra o activa/desactiva una palabra. |
| `sensitivity: Int` | 0–100. Más alto: detecta con más facilidad y salta más con sonidos parecidos. |

Los métodos pueden bloquear: llámalos fuera del hilo principal.

### `Capabilities`

| Campo | Significado |
|---|---|
| `customWords` | Se pueden crear palabras propias (y no solo las del fabricante). |
| `recordingsPerWord` | Grabaciones necesarias por palabra. |
| `lowPowerDsp` | La detección la hace un DSP de bajo consumo. |
| `needsShizuku` | Hace falta Shizuku (o root). |
| `becomesAssistant` | La app pasa a ser el asistente del sistema mientras escucha. |
| `restartsAppOnStart` | `start()` reinicia el proceso de la app una vez. |

### `WakeWordListener`

`onDetected(word, confidence)`, `onStateChanged(state)`, `onLog(message)`. Pueden llegar desde cualquier hilo.

### `AudioCapture`

`recordUtterance(level): ShortArray?` graba una vez la palabra (espera a que hables y corta tras ~0,6 s de silencio, máximo 4 s), a 16 kHz mono. `level` recibe 0–1 para un vúmetro. Necesita `RECORD_AUDIO`.

### Añadir una plataforma

1. Crea un paquete `com.victor.dspwake.<plataforma>` con un objeto que implemente `DspWake.Backend` (`id`, `platform`, `checks()`, `create()`) y una clase que implemente `WakeWordEngine`.
2. Añádelo a la lista `backends` de `DspWake`.
3. Si hace falta, amplía la detección de `DspWake.platformOf`.

La app no necesita cambios.

---

# Plataforma: Qualcomm Snapdragon

*Todo lo que sigue es específico del backend `qualcomm-sva-udk`.*

## Cómo funciona

Los Snapdragon tienen un DSP de audio (Hexagon) con una zona que funciona sola mientras el resto del móvil duerme. Android lo controla con la pila **Sound Trigger** (`SoundTriggerService` → `soundtrigger_middleware` → Sound Trigger HAL de Qualcomm). Qualcomm añade **SVA** (*Snapdragon Voice Activation*) y una función para crear modelos de palabras propias a partir de grabaciones: **UDK** (*user-defined keyword*).

El backend combina cuatro piezas:

1. **Shizuku.** La librería registra un servicio de Shizuku (`ShellService`) que corre como el usuario `shell`, que sí tiene los permisos de sistema necesarios (`CAPTURE_AUDIO_HOTWORD`, `MANAGE_VOICE_KEYPHRASES`, `MANAGE_ROLE_HOLDERS`…).
2. **Crear el modelo** (`QualcommTool`, procesos desechables como `shell`):
   - La librería del sistema `liblistenjni.qti.so` crea el modelo UDK a partir de 5 grabaciones y del modelo de idioma `default.lm`. Se carga con `BOOTCLASSPATH` para saltarse el aislamiento de librerías de Android.
   - Con **Qualcomm Voice Assist**, `SoundModelCodec` convierte el modelo UDK a la primera fase que carga el chip. Si se omite ese APK al compilar o el dispositivo carece de soporte ARM64, la librería extrae directamente la entrada SVA GMM de un modelo SML v3. Este modo requiere una única entrada de ese tipo.
   - Esos archivos van dentro de la librería (`assets/dspwake/qualcomm/`). Como el usuario `shell` no puede leer los assets ni los datos privados de la app, la primera vez que se crea una palabra se copian a la carpeta externa de la app (`Android/data/<paquete>/files/dspwake/qualcomm/`).
3. **Hacerse asistente.** Android solo deja registrar modelos de palabra clave y cargarlos en el chip al **asistente activo**. El servicio de Shizuku lanza el motor (`QualcommEngine`) con `am instrument`. Dentro del proceso de la app, este adopta los permisos de `shell` con `UiAutomation` y convierte la app en asistente (rol `ASSISTANT` + `voice_interaction_service`).
4. **Escuchar.** Con la sesión `IVoiceInteractionManagerService.createSoundTriggerSessionAsOriginator`, el motor:
   - Registra cada modelo con `updateKeyphraseSoundModel` y vendor UUID `68ab2d40-e860-11e3-95ef-0002a5d5c51b`.
   - Lo arranca con `startRecognition` y la configuración opaca de Qualcomm (umbral de confianza e historial de audio).
   - Vuelve a activar la escucha tras cada detección, porque el chip se para después de cada una.

Al parar (`stop()`, o si el motor muere), el asistente vuelve a quien lo tenía antes.

### APIs ocultas que usa

`ServiceManager`, `IVoiceInteractionManagerService`, `IVoiceInteractionSoundTriggerSession`, `IHotwordRecognitionStatusCallback`, `android.media.permission.Identity`, `SoundTrigger.*`, los ajustes `voice_interaction_service` y el rol `ASSISTANT`, y `UiAutomation.adoptShellPermissionIdentity`. Se compilan contra `dspwake/libs/hidden-stubs.jar`, que tiene esbozos escritos a mano y solo se usa para compilar. `probe()` comprueba por reflexión, como `shell`, que existen los métodos exactos que se usan.

### Un fallo de Android que hay que evitar

Si la sesión de Sound Trigger del asistente se queda **desconectada** pero Android la sigue teniendo en su lista (`mLoadedKeyphraseIds`), el siguiente cambio de asistente o la siguiente actualización de la app **tumba `system_server`** (`IllegalStateException: SoundTriggerHelper has been detached`) y Android se reinicia. Lo evita así:

- El *token* de la sesión pertenece al proceso de Shizuku, no a la app. Si la app muere, la sesión sigue conectada.
- Al parar, primero se devuelve el asistente con la sesión todavía conectada, para que Android descargue los modelos a través de ella. Nunca se llama a `detach()`.
- Un vigilante en el servicio de Shizuku devuelve el asistente si la app lo tiene sin motor en marcha.
- **No instales una versión nueva de tu app mientras está escuchando.** Primero `stop()`, o devuelve el asistente: `cmd role add-role-holder --user 0 android.app.role.ASSISTANT <asistente> 0` y `settings delete secure voice_interaction_service`.

## Requisitos

| Requisito | Detalle |
|---|---|
| Snapdragon con SVA y UDK | `liblistenjni.qti.so` en `/system_ext/lib64` o `/system_ext/lib`, el proceso Android de la misma arquitectura y el motor UDK del DSP. `probe()` comprueba la carga de la librería. |
| Android 12+ | Probado en Android 17 (SDK 37). |
| Shizuku | En marcha (modo ADB o root) y con permiso para la app. Hay que volver a arrancarlo tras cada reinicio del móvil. |
| Archivos de Qualcomm | El desarrollador los mete en la librería antes de compilar. Ver la siguiente sección. |

La prueba y el entrenamiento usan `app_process64` si está disponible con su librería y, en su defecto, `app_process32` con la suya. El adaptador admite los nombres JNI antiguos sin prefijo y los actuales con prefijo `native`. El conversor de Qualcomm Voice Assist 6.1.3 sigue necesitando ARM64. En un dispositivo de 32 bits, el modelo debe ser compatible con el extractor SML v3.

## Archivos de Qualcomm

Son propietarios, así que no se distribuyen con la librería. Antes de compilar, **el desarrollador** ejecuta el script que extrae los archivos de uno o dos APK de Qualcomm, comprueba su SHA-256 y los deja en `dspwake/src/main/assets/dspwake/qualcomm/`. A partir de ahí van dentro de la librería y de cada APK que la use: el usuario final no tiene que hacer nada.

### 1. Qualcomm Voice Activation 5.0: modelo de idioma UDK

- Paquete `com.qualcomm.qti.sva`, versión **5.0** (versionCode 5). Se encuentra en APKMirror como «Voice Activation 5.0» (firmado por ONYX).
- Se extrae `assets/default.lm` (2 913 234 bytes, empieza por los bytes `LMFORUDK`).

| Archivo | SHA-256 |
|---|---|
| `default.lm` | `6444e99f5442ce5ee0dcf0dde96850255130180aeb00b4dc3b77bfa601b01ccd` |

### 2. Qualcomm Voice Assist 6.1.3: conversor de modelos opcional

- Paquete `com.quicinc.voice.activation`, versión **6.1.3** (versionCode 601003). Se encuentra en APKPure como «Qualcomm Voice Assist».
- Se extraen su `classes.dex` (como `codec.dex`, por el conversor `SoundModelCodec`) y sus librerías `lib/arm64-v8a/`.

| Archivo | SHA-256 |
|---|---|
| `codec.dex` (`classes.dex` del APK) | `9d241b2017e10e78e83325f54c8363c0cee31a85dea6e4f5adc05f6988699be5` |
| `lib/libtensorflowlite_c.so` | `e0ee5e63a62b44730bdbbce620b73642f17c2b989a8eebb442d2ffe47c99a61d` |
| `lib/libVoiceSdk.so` | `011c68c4d00916ddd7fb70271da228f5266dc59155cd3798a4550cd5d5696f6d` |
| `lib/libeai_floating.so` | `5744a3cf0ab7a262277fa10ebb50b12b0f16010f860e17e6c4478c024d20b683` |
| `lib/libqvasml.so` | `f6c2a99e301ad63046c80681f72f475f6ace4a4b49e1ec0b2ce7bfd2e3881d77` |
| `lib/libqvapdk.so` | `eaf0351d37b5d5108dcecb54f694112b5720d05212390e8c54c3315f0f6c18b3` |
| `lib/libqvapdkxs.so` | `85796c9f06a465f2abac401cbabe6eb0d6fb9a4425273abfa99cdd59793bc499` |
| `lib/libqvauv.so` | `96394fdf0ff3006680ee2f8ce70fe81361d156348e9ec9d022ee6ea4df052410` |
| `lib/libqvajni.so` | `79e46e4c14ed07817bd5e8c96124bdeba8fa74f5ecf904b247b8a905ad7de9c4` |

### Cómo meterlos en la librería

En tu ordenador (Linux o macOS; necesita `unzip` y `sha256sum` o `shasum`):

```sh
sh scripts/qualcomm/extract-qualcomm-files.sh VoiceActivation-5.0.apk QualcommVoiceAssist-6.1.3.apk
```

Si el móvil genera modelos SML v3 compatibles, puedes omitir el conversor y sus ocho librerías nativas. Este comando deja solo `default.lm` en la carpeta de destino.

```sh
sh scripts/qualcomm/extract-qualcomm-files.sh VoiceActivation-5.0.apk
```

Si algún archivo no coincide con su hash, el script se para sin tocar nada. Con ambos APK se obtiene lo siguiente.

```
dspwake/src/main/assets/dspwake/qualcomm/
├── default.lm
├── codec.dex
└── lib/  libtensorflowlite_c.so libVoiceSdk.so libeai_floating.so libqvasml.so
          libqvapdk.so libqvapdkxs.so libqvauv.so libqvajni.so
```

Esa carpeta está en `.gitignore`: **no la subas a un repositorio público**. Con el conversor, añade unos 12 MB al APK. Si compilas sin ella, la librería funciona pero `engine.requirements()` marca «Archivos de Qualcomm» como no cumplido y no deja empezar.

## Entrenar palabras: consejos

- 5 grabaciones por palabra, en tono normal y desde donde sueles hablarle al móvil (las grabaciones muy de cerca dan peores modelos).
- Palabras de 2–4 sílabas, poco comunes en una conversación.
- La «calidad» (0–100) es la coincidencia entre grabaciones que da Qualcomm. Por encima de ~70 funciona bien.
- Si una palabra salta sola, baja la `sensitivity`. Si no te oye, súbela. La sensibilidad 0–100 se traduce en un umbral del chip de 90–40 (40 → 70, el valor probado).
- Si Qualcomm dice que no oye voz en alguna grabación, repítela un poco más alto.

## Limitaciones conocidas

- Solo se carga la primera fase del modelo, no la verificación de que eres tú: puede saltar con voces parecidas.
- Mientras escucha, tu app es el asistente del sistema. Si el usuario lo invoca, se abre su asistente anterior.
- `start()` reinicia el proceso de la app una vez (por `am instrument`).
- Las detecciones se pausan mientras otra app usa el micrófono (el chip no permite escuchar a la vez).
- Probado solo en un OnePlus con Snapdragon 8 Elite (SM8750) y Android 17.

## Créditos

La técnica de crear y cargar modelos UDK, el formato de las grabaciones y la configuración opaca de Qualcomm vienen de [JPInert/android-dsp-wakeword](https://github.com/JPInert/android-dsp-wakeword).
