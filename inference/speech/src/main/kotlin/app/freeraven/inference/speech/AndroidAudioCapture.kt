package app.freeraven.inference.speech

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Microphone capture with [AudioRecord]: VOICE_RECOGNITION source (the platform's
 * tuning for ASR, no AGC), 16 kHz mono PCM16, emitted as float frames of
 * [VoiceActivityDetector.FRAME_SAMPLES] samples. The recorder exists only while the
 * flow is collected and is released when collection ends or is cancelled.
 *
 * Needs the RECORD_AUDIO runtime permission; collecting without it throws
 * [SecurityException]. Device-only (not unit-tested).
 */
@Singleton
class AndroidAudioCapture @Inject constructor(
    @ApplicationContext private val context: Context,
) : AudioCapture {

    @SuppressLint("MissingPermission") // checked explicitly below
    override fun frames(): Flow<FloatArray> = flow {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("RECORD_AUDIO permission not granted")
        }
        val minBytes = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
        if (minBytes <= 0) throw IllegalStateException("16 kHz mono PCM16 capture not supported ($minBytes)")
        // Room for ~0.5 s in the platform buffer so a slow collector does not drop audio.
        val bufferBytes = maxOf(minBytes, SAMPLE_RATE / 2 * BYTES_PER_SAMPLE)
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, CHANNEL, ENCODING, bufferBytes)
        try {
            if (recorder.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("AudioRecord could not be initialised")
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("Microphone is busy (recording did not start)")
            }
            val assembler = FrameAssembler(VoiceActivityDetector.FRAME_SAMPLES)
            val buffer = ShortArray(VoiceActivityDetector.FRAME_SAMPLES)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = recorder.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                if (n < 0) throw IllegalStateException("AudioRecord.read failed ($n)")
                for (frame in assembler.push(buffer, n)) emit(frame)
            }
        } finally {
            if (recorder.state == AudioRecord.STATE_INITIALIZED) runCatching { recorder.stop() }
            recorder.release()
        }
    }.flowOn(Dispatchers.IO)

    private companion object {
        const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val BYTES_PER_SAMPLE = 2
    }
}
