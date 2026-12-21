/*
 * Copyright (c) 2026 XMobile (xrpchange).
 *
 * "Connecting" beeps played in the earpiece while an outgoing call is still waiting for
 * 180 Ringing (OutgoingInit / OutgoingProgress).
 *
 * Context: Flexisip holds the INVITE during an FCM wake (fork-late, see xmobile-flexisip
 * docs/PUSH.md), so 180 Ringing can take up to ~45 s (call-fork-timeout). During that window
 * there was silence in the earpiece.
 *
 * Implementation: this deliberately does NOT use liblinphone's internal player/ring-stream
 * (`Core.playLocal()` / `Core.createLocalPlayer()`): on some devices (e.g. Huawei/AAudio)
 * liblinphone tears the ring stream down after ~1-2 s, so only the first beep is heard.
 * Instead we play our own looping WAV through the platform Android `MediaPlayer` tagged with
 * `USAGE_VOICE_COMMUNICATION`. The call audio route is already in communication mode with the
 * earpiece/headset selected (see CoreContext.preferEarpieceForOutgoingDialTone), so the tone
 * is heard on the call output device. We have full control to stop it the moment the call
 * reaches 180 Ringing / early media / connected / ended.
 */

package org.linphone.core

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.annotation.WorkerThread
import org.linphone.core.tools.Log
import java.io.File

class OutgoingConnectingTone(private val context: Context) {
    private var player: MediaPlayer? = null

    private val toneFile: File by lazy {
        File(context.filesDir, "outgoing_connecting_tone.wav")
    }

    /** Start looping the tone while the call waits for signaling. Core worker thread only. */
    @WorkerThread
    fun start() {
        if (player != null) return
        prepareToneFileIfNeeded()
        if (!toneFile.exists()) return
        try {
            val mediaPlayer = MediaPlayer()
            mediaPlayer.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mediaPlayer.setDataSource(toneFile.absolutePath)
            mediaPlayer.isLooping = true
            mediaPlayer.prepare()
            mediaPlayer.start()
            player = mediaPlayer
            Log.i("$TAG Outgoing connecting tone started (MediaPlayer, VOICE_COMMUNICATION, loop)")
        } catch (e: Exception) {
            Log.e("$TAG Failed to start outgoing connecting tone: $e")
            releasePlayer()
        }
    }

    /** Stop the tone immediately. Core worker thread only. */
    @WorkerThread
    fun stop() {
        if (player == null) return
        Log.i("$TAG Outgoing connecting tone stopped")
        releasePlayer()
    }

    private fun releasePlayer() {
        try {
            player?.stop()
        } catch (e: Exception) {
            Log.w("$TAG Failed to stop outgoing connecting tone player: $e")
        }
        try {
            player?.release()
        } catch (e: Exception) {
            Log.w("$TAG Failed to release outgoing connecting tone player: $e")
        }
        player = null
    }

    private fun prepareToneFileIfNeeded() {
        // Re-copy when the asset changes: keeps the cached file in sync with the tone shipped in
        // the APK (e.g. after an update), instead of keeping an old copy forever.
        val expectedLength = try {
            context.resources.openRawResource(org.linphone.R.raw.outgoing_connecting_tone).use { input ->
                input.available().toLong()
            }
        } catch (e: Exception) {
            Log.e("$TAG Failed to read tone resource length: $e")
            0L
        }
        if (expectedLength > 0 && toneFile.exists() && toneFile.length() == expectedLength) return
        try {
            context.resources.openRawResource(org.linphone.R.raw.outgoing_connecting_tone).use { input ->
                toneFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            Log.i("$TAG Tone file written at [${toneFile.absolutePath}] (${toneFile.length()} bytes)")
        } catch (e: Exception) {
            Log.e("$TAG Failed to prepare outgoing connecting tone file: $e")
        }
    }

    private companion object {
        const val TAG = "[Outgoing Connecting Tone]"
    }
}
