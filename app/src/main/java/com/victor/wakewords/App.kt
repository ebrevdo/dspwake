package com.victor.wakewords

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.VibrationEffect
import android.os.VibratorManager
import com.victor.dspwake.DspWake
import com.victor.dspwake.WakeWord
import com.victor.dspwake.WakeWordListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Creates the engine at process start: the Qualcomm backend's listening engine comes up in a
 * fresh process (started by Shizuku), so the library must be initialised before any activity.
 * Detections are handled here (vibration, notification, counter, optional shell command).
 */
class App : Application() {
    companion object {
        val log = ArrayDeque<String>()
        @Volatile var logVersion = 0
        fun addLog(m: String) {
            synchronized(log) {
                log.addFirst(SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date()) + "  " + m)
                while (log.size > 100) log.removeLast()
            }
            logVersion++
        }
    }

    override fun onCreate() {
        super.onCreate()
        DspWake.addListener(object : WakeWordListener {
            override fun onLog(message: String) = addLog(message)
            override fun onDetected(word: WakeWord, confidence: Int) = detected(word, confidence)
        })
        Thread { DspWake.engine(this)?.let { migrateOldWords(it) } }.start()
    }

    /** Version 1 kept 5 raw recordings per word in files/words/<dir>: rebuild them with the library. */
    private fun migrateOldWords(e: com.victor.dspwake.WakeWordEngine) {
        val old = java.io.File(filesDir, "words")
        if (!old.isDirectory || !DspWake.Shizuku.granted()) return
        for (d in old.listFiles().orEmpty().filter { it.isDirectory }) {
            val name = runCatching { org.json.JSONObject(java.io.File(d, "meta.json").readText()).getString("name") }.getOrNull() ?: continue
            val recs = d.listFiles { f -> f.name.endsWith(".pcm") }.orEmpty().sortedBy { it.name }.takeLast(5).map { f ->
                val b = f.readBytes()
                ShortArray(b.size / 2).also { java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
            }
            if (recs.size == 5 && runCatching { e.addWord(name, recs) }.onFailure { addLog("No se pudo migrar «$name»: ${it.message}") }.isSuccess)
                d.deleteRecursively()
        }
        if (old.listFiles().isNullOrEmpty()) old.delete()
    }

    private fun detected(word: WakeWord, confidence: Int) {
        val prefs = getSharedPreferences("app", 0)
        val n = prefs.getInt("count_${word.id}", 0) + 1
        prefs.edit().putInt("count_${word.id}", n).apply()
        addLog("🎤 «${word.name}»" + (if (confidence >= 0) " (confianza $confidence)" else "") + " · #$n")
        getSystemService(VibratorManager::class.java)?.defaultVibrator
            ?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 60, 80, 60), -1))
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("det", "Detecciones", NotificationManager.IMPORTANCE_HIGH))
        nm.notify(1, Notification.Builder(this, "det").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("«${word.name}»").setContentText("Detectada en el chip · #$n")
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true).setTimeoutAfter(10000).build())
        val cmd = prefs.getString("action_${word.id}", "").orEmpty()
        if (cmd.isNotBlank()) Thread {
            val out = runCatching { DspWake.Shizuku.run(cmd) }.getOrElse { it.toString() }
            addLog("Comando: " + (out?.trim()?.ifEmpty { "ok" } ?: "Shizuku no conectado"))
        }.start()
    }
}
