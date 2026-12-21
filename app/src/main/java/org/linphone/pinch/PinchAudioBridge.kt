/*
 * Copyright (c) 2010-2025 Belledonne Communications SARL.
 *
 * This file is part of linphone-android
 * (see https://www.linphone.org).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package org.linphone.pinch

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import androidx.core.content.ContextCompat.checkSelfPermission
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Arrays
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.LinphoneApplication.Companion.corePreferences
import org.linphone.core.tools.Log

/**
 * Audio end of the XMobile Translate sound card (libmsxmtrans.so).
 *
 * The plugin's filters call the static methods below from the mediastreamer2 ticker thread; all of
 * them are non blocking: PCM is exchanged through ring buffers with the threads opened here.
 * Nothing in this class waits for Pinch, so the media graph never stalls.
 *
 *  capture: AudioRecord -> Pinch (outgoing) -> ring -> SDK, i.e. what the other party hears;
 *  playback: SDK -> ring -> (original * mix + translated) -> AudioTrack, i.e. what the user hears.
 *
 * If translation is disabled or unavailable the card keeps working as a plain sound card: the
 * microphone is handed over to the SDK unchanged and the peer's audio is played untouched.
 */
object PinchAudioBridge {
    private const val TAG = "[Pinch Audio]"

    private const val FRAME_MS = 20

    @Volatile private var started = false
    private var sampleRate = PinchClient.INPUT_SAMPLE_RATE
    private var channels = 1

    /** How much of the other party's own voice is kept next to its translation, from the settings. */
    @Volatile private var configuredOriginalMix = 1.0f

    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var echoCanceller: AcousticEchoCanceler? = null
    private var captureThread: Thread? = null
    private var playbackThread: Thread? = null

    private val captureRing = PcmRingBuffer(1 shl 15)
    private val originalRing = PcmRingBuffer(1 shl 16)
    private val translatedRing = PcmRingBuffer(1 shl 16)

    private var micResampler: LinearResampler? = null
    private var peerResampler: LinearResampler? = null

    val isRunning: Boolean get() = started

    private fun frameBytes(): Int = sampleRate / 1000 * FRAME_MS * 2 * channels

    /**
     * Opens the audio devices the first time the sound card actually carries audio, when the
     * negotiated sample rate is known.
     */
    @Synchronized
    private fun ensureStarted(rate: Int, channelCount: Int) {
        if (started) return

        val context = coreContext.context
        if (checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.e("$TAG RECORD_AUDIO is not granted, the XMobile Translate card cannot capture")
            return
        }

        sampleRate = if (rate > 0) rate else PinchClient.INPUT_SAMPLE_RATE
        channels = if (channelCount > 0) channelCount else 1
        configuredOriginalMix = corePreferences.pinchOriginalVoiceMixPercent / 100f

        val minRecord = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minRecord <= 0) {
            Log.e("$TAG AudioRecord does not support $sampleRate Hz mono PCM16")
            return
        }
        record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minRecord, frameBytes() * 4)
        )
        if (record?.state != AudioRecord.STATE_INITIALIZED) {
            Log.e("$TAG Could not initialize AudioRecord at $sampleRate Hz")
            closeAudio()
            return
        }
        enableEchoCanceller()
        record?.startRecording()

        val minTrack = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minTrack, frameBytes() * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track?.state != AudioTrack.STATE_INITIALIZED) {
            Log.e("$TAG Could not initialize AudioTrack at $sampleRate Hz")
            closeAudio()
            return
        }
        track?.play()

        micResampler = LinearResampler(sampleRate, PinchClient.INPUT_SAMPLE_RATE)
        peerResampler = LinearResampler(sampleRate, PinchClient.INPUT_SAMPLE_RATE)

        started = true
        PinchTranslator.start(sampleRate)
        startThreads()
        Log.i("$TAG Started (rate=$sampleRate, channels=$channels, frame=${frameBytes()} bytes)")
    }

    /**
     * The SDK would run its own echo canceller on top of ours; the microphone is captured with
     * VOICE_COMMUNICATION and the platform AEC, so the SDK's one is not needed anymore.
     */
    private fun enableEchoCanceller() {
        val audioSessionId = record?.audioSessionId ?: return
        if (!AcousticEchoCanceler.isAvailable()) {
            Log.w("$TAG AcousticEchoCanceler is not available on this device")
            return
        }
        echoCanceller = AcousticEchoCanceler.create(audioSessionId)?.apply { enabled = true }
        Log.i("$TAG AcousticEchoCanceler enabled: ${echoCanceller != null}")
    }

    private fun startThreads() {
        captureThread = Thread({ captureLoop() }, "Pinch capture").apply {
            isDaemon = true
            start()
        }
        playbackThread = Thread({ playbackLoop() }, "Pinch playback").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Reads the microphone and feeds Pinch. While the outgoing translation is not active (disabled,
     * missing API key, session not ready, error) the raw microphone is what the SDK receives, so
     * the call is never muted by a translation problem.
     */
    private fun captureLoop() {
        val frame = frameBytes()
        val buffer = ByteArray(frame)
        while (started) {
            val audioRecord = record ?: break
            val read = try {
                audioRecord.read(buffer, 0, frame)
            } catch (exception: Exception) {
                Log.e("$TAG AudioRecord read failed: ${exception.message}")
                break
            }
            if (read <= 0) {
                Thread.sleep(FRAME_MS.toLong())
                continue
            }
            if (PinchTranslator.isTranslatingOutgoing) {
                val pcm16k = micResampler?.resample(buffer.copyOf(read)) ?: continue
                PinchTranslator.sendOutgoingPcm16k(pcm16k)
                // captureRing is filled by PinchTranslator.onTranslatedOutgoingPcm()
            } else {
                captureRing.write(buffer, read)
            }
        }
    }

    /** Mixes the peer's audio with its translation and pushes the result to the speaker. */
    private fun playbackLoop() {
        val frame = frameBytes()
        val original = ShortArray(frame / 2)
        val translated = ShortArray(frame / 2)
        val pcm = ByteArray(frame)
        while (started) {
            val audioTrack = track ?: break
            Arrays.fill(original, 0)
            Arrays.fill(translated, 0)
            originalRing.readShorts(original)
            translatedRing.readShorts(translated)

            // The configured mix only applies while the incoming translation is really running (its
            // session is ready): while it is off, starting or has given up, the other party must be
            // heard at full volume instead of staying attenuated by a translation that is not coming.
            val originalMix = if (PinchTranslator.isTranslatingIncoming) configuredOriginalMix else 1.0f

            val out = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            for (index in original.indices) {
                val value = original[index] * originalMix + translated[index]
                out.put(index, value.coerceIn(-32768f, 32767f).toInt().toShort())
            }
            audioTrack.write(pcm, 0, frame)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Entry points called by libmsxmtrans.so (org.linphone.pinch.PinchAudioBridge in the plugin).
    // They run on the mediastreamer2 ticker thread and must never block.
    // ---------------------------------------------------------------------------------------

    /** Fills [buffer] with the PCM the SDK sends to the other party; returns how many bytes. */
    @JvmStatic
    fun capturePcm(buffer: ByteArray, sampleRate: Int, channels: Int): Int {
        ensureStarted(sampleRate, channels)
        if (!started) return 0
        return captureRing.read(buffer, buffer.size)
    }

    /** Audio decoded from the other party: played as is and sent to Pinch when translating. */
    @JvmStatic
    fun playPcm(buffer: ByteArray, length: Int, sampleRate: Int, channels: Int) {
        ensureStarted(sampleRate, channels)
        if (!started) return
        val size = length.coerceIn(0, buffer.size)
        if (size == 0) return
        originalRing.write(buffer, size)
        if (PinchTranslator.isTranslatingIncoming) {
            val pcm16k = peerResampler?.resample(buffer.copyOf(size)) ?: return
            PinchTranslator.sendIncomingPcm16k(pcm16k)
        }
    }

    /** The capture (reader) filter of the sound card is gone: tear the whole bridge down. */
    @JvmStatic
    fun stopCapture() {
        stop()
    }

    /** The playback (writer) filter of the sound card is gone: tear the whole bridge down. */
    @JvmStatic
    fun stopPlayback() {
        stop()
    }

    /** Translated microphone coming back from Pinch: this is what the other party will hear. */
    fun onTranslatedOutgoingPcm(pcm: ByteArray) {
        if (!started) return
        captureRing.write(pcm, pcm.size)
    }

    /** Translated voice of the other party, mixed into the playback by [playbackLoop]. */
    fun onTranslatedIncomingPcm(pcm: ByteArray) {
        if (!started) return
        translatedRing.write(pcm, pcm.size)
    }

    /**
     * Applies a new level of original voice to the mix without restarting the card: the settings can be
     * changed while a call is going on, and the next played frames must use the new level.
     */
    fun setOriginalVoiceMixPercent(percent: Int) {
        configuredOriginalMix = percent / 100f
    }

    @Synchronized
    fun stop() {
        if (!started && record == null && track == null) return
        started = false
        captureThread?.interrupt()
        captureThread = null
        playbackThread?.interrupt()
        playbackThread = null
        closeAudio()
        PinchTranslator.stop()
        Log.i("$TAG Stopped")
    }

    private fun closeAudio() {
        echoCanceller?.let {
            try {
                it.enabled = false
                it.release()
            } catch (exception: Exception) {
                Log.w("$TAG Releasing the echo canceller failed: ${exception.message}")
            }
        }
        echoCanceller = null
        record?.let {
            try {
                it.stop()
            } catch (exception: Exception) {
                Log.w("$TAG Stopping AudioRecord failed: ${exception.message}")
            }
            it.release()
        }
        record = null
        track?.let {
            try {
                it.stop()
            } catch (exception: Exception) {
                Log.w("$TAG Stopping AudioTrack failed: ${exception.message}")
            }
            it.release()
        }
        track = null
    }
}

/**
 * Tiny byte ring buffer between the mediastreamer2 ticker thread and the audio threads. On
 * overflow the oldest audio is dropped, which keeps the latency bounded instead of growing.
 */
internal class PcmRingBuffer(capacityBytes: Int) {
    private val buffer = ByteArray(capacityBytes)
    private var readIndex = 0
    private var available = 0

    @Synchronized
    fun write(source: ByteArray, length: Int) {
        var offset = 0
        var remaining = length.coerceIn(0, source.size)
        if (remaining > buffer.size) {
            offset = remaining - buffer.size
            remaining = buffer.size
        }
        val overflow = available + remaining - buffer.size
        if (overflow > 0) {
            readIndex = (readIndex + overflow) % buffer.size
            available -= overflow
        }
        var writeIndex = (readIndex + available) % buffer.size
        while (remaining > 0) {
            val chunk = minOf(remaining, buffer.size - writeIndex)
            System.arraycopy(source, offset, buffer, writeIndex, chunk)
            writeIndex = (writeIndex + chunk) % buffer.size
            offset += chunk
            remaining -= chunk
            available += chunk
        }
    }

    /** Returns how many bytes were copied into [destination]. */
    @Synchronized
    fun read(destination: ByteArray, maxLength: Int): Int {
        val length = minOf(maxLength, available)
        var index = readIndex
        var offset = 0
        var remaining = length
        while (remaining > 0) {
            val chunk = minOf(remaining, buffer.size - index)
            System.arraycopy(buffer, index, destination, offset, chunk)
            index = (index + chunk) % buffer.size
            offset += chunk
            remaining -= chunk
        }
        readIndex = (readIndex + length) % buffer.size
        available -= length
        return length
    }

    /** Reads up to [destination].size samples; the caller must zero fill [destination] first. */
    @Synchronized
    fun readShorts(destination: ShortArray) {
        val bytes = ByteArray(destination.size * 2)
        val read = read(bytes, bytes.size)
        if (read <= 0) return
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(destination, 0, read / 2)
    }
}

/**
 * Straight linear resampler for mono 16 bit PCM. The quality is enough for voice, and more
 * importantly it never blocks and its state stays bounded.
 */
internal class LinearResampler(private val inputRate: Int, private val outputRate: Int) {
    private var position = 0.0

    fun resample(input: ByteArray): ByteArray {
        if (inputRate == outputRate) return input
        val count = input.size / 2
        if (count < 2) return ByteArray(0)

        val samples = ShortArray(count)
        ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)

        val step = inputRate.toDouble() / outputRate.toDouble()
        val output = ByteBuffer.allocate(((count / step).toInt() + 2) * 2).order(ByteOrder.LITTLE_ENDIAN)
        var index = position
        while (index < count - 1) {
            val base = index.toInt()
            val fraction = index - base
            val start = samples[base].toDouble()
            val end = samples[base + 1].toDouble()
            val value = start + (end - start) * fraction
            output.putShort(value.coerceIn(-32768.0, 32767.0).toInt().toShort())
            index += step
        }
        position = (index - count).coerceAtLeast(0.0)

        val result = ByteArray(output.position())
        output.rewind()
        output.get(result)
        return result
    }
}
