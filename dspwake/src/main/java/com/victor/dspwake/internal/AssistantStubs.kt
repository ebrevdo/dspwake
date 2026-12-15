package com.victor.dspwake.internal

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import java.io.File

/** The host app is the assistant only while listening; nothing else runs here. */
class DspWakeVis : VoiceInteractionService()

/** If the user invokes the assistant while we hold the role, open their previous assistant. */
class DspWakeSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?) = object : VoiceInteractionSession(this) {
        override fun onShow(args: Bundle?, showFlags: Int) {
            super.onShow(args, showFlags)
            val prev = Assistant.previous(context.packageName,
                runCatching { File(Assistant.prevFile(context.packageName)).readText() }.getOrNull())
            if (prev.isNotEmpty()) {
                val i = Intent(Intent.ACTION_ASSIST).setPackage(prev).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { startAssistantActivity(i) }.onFailure {
                    context.packageManager.getLaunchIntentForPackage(prev)?.let { li ->
                        runCatching { context.startActivity(li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                }
            }
            hide()
        }
    }
}

class DspWakeRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {}
    override fun onCancel(listener: Callback?) {}
    override fun onStopListening(listener: Callback?) {}
}
