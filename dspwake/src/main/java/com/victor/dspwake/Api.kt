package com.victor.dspwake

/*
 * Public API of DspWake: custom wake words detected by the phone's low-power audio hardware.
 *
 * The same interfaces are meant to be implemented by one backend per hardware platform
 * (Qualcomm SVA today; Tensor, Exynos, MediaTek… later). Apps only talk to [WakeWordEngine].
 */

/** Hardware family, from the SoC reported by Android. */
enum class Platform(val label: String) {
    QUALCOMM("Qualcomm Snapdragon"),
    GOOGLE_TENSOR("Google Tensor"),
    SAMSUNG_EXYNOS("Samsung Exynos"),
    MEDIATEK("MediaTek Dimensity / Helio"),
    UNISOC("Unisoc"),
    OTHER("Otro / desconocido"),
}

/** One verification done while probing the device. [ok] is null when it could not be checked. */
data class Check(val name: String, val ok: Boolean?, val detail: String)

/** Result of [DspWake.probe]. */
data class DeviceReport(
    val platform: Platform,
    val socManufacturer: String,
    val socModel: String,
    val androidSdk: Int,
    val checks: List<Check>,
    /** Id of the backend that can drive this device, or null. */
    val backendId: String?,
    /** One-line human explanation of the result. */
    val summary: String,
) {
    val compatible get() = backendId != null
}

/** What a backend can do. Lets apps adapt their UI to each platform. */
data class Capabilities(
    /** Words chosen and trained by the user (not only the vendor's fixed words). */
    val customWords: Boolean,
    /** Recordings needed to train one word (16 kHz mono PCM, see [AudioCapture]). */
    val recordingsPerWord: Int,
    /** Detection runs on a low-power audio DSP, with the main CPU asleep. */
    val lowPowerDsp: Boolean,
    /** Needs Shizuku (or root) to reach system-only APIs. */
    val needsShizuku: Boolean,
    /** The app becomes the device's assistant while listening. */
    val becomesAssistant: Boolean,
    /** [WakeWordEngine.start] restarts the app process once. */
    val restartsAppOnStart: Boolean,
)

/** Something the backend needs before it can work. */
data class Requirement(
    val id: String,
    val title: String,
    val satisfied: Boolean,
    val detail: String,
)

/** A trained wake word. */
data class WakeWord(
    val id: String,
    val name: String,
    val enabled: Boolean,
    /** Backend-specific training quality, 0-100 (Qualcomm: user matching score). */
    val quality: Int,
)

enum class EngineState { STOPPED, STARTING, LISTENING }

/** Callbacks. All methods are optional and may run on any thread. */
interface WakeWordListener {
    fun onDetected(word: WakeWord, confidence: Int) {}
    fun onStateChanged(state: EngineState) {}
    fun onLog(message: String) {}
}

class WakeWordException(message: String) : Exception(message)

/**
 * A wake word backend. Get one with [DspWake.engine]. Methods may block: call them off the
 * main thread.
 */
interface WakeWordEngine {
    val id: String
    val displayName: String
    val capabilities: Capabilities

    /** Current requirements, satisfied or not. */
    fun requirements(): List<Requirement>

    val state: EngineState

    /** Starts listening for the enabled words. Returns null on success, else an error. */
    fun start(): String?

    /** Stops listening and releases the hardware (and the assistant role, if taken). */
    fun stop()

    fun words(): List<WakeWord>

    /**
     * Trains a word from the user's recordings ([Capabilities.recordingsPerWord] of them, 16 kHz
     * mono). With [replaceId], retrains an existing word. If listening, the word becomes active
     * at once; otherwise at the next [start].
     */
    @Throws(WakeWordException::class)
    fun addWord(name: String, recordings: List<ShortArray>, replaceId: String? = null): WakeWord

    fun removeWord(id: String)

    fun setEnabled(id: String, enabled: Boolean)

    /** 0-100: higher detects more easily but fires more on similar sounds. */
    var sensitivity: Int
}
