package tw.daybook.pocket

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.math.abs

/** Single foreground capture. Audio never goes through WebView, SpeechRecognizer or a file. */
internal class OfflineMic {
    @Volatile private var done=false
    fun finish() { done=true }

    suspend fun capture(context:Context, meter:(Int,Int)->Unit):ByteArray {
        if(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)
            throw SecurityException()
        val rate=Dictation.RATE
        val min=AudioRecord.getMinBufferSize(rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
        require(min>0)
        val pcm=ShortArray(Dictation.MAX_SAMPLES)
        val recorder=AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(min*2,rate)).build()
        try {
            check(recorder.state==AudioRecord.STATE_INITIALIZED)
            currentCoroutineContext().ensureActive()
            recorder.startRecording()
            check(recorder.recordingState==AudioRecord.RECORDSTATE_RECORDING)
            val start=SystemClock.elapsedRealtime()
            var count=0
            var lastUpdate=-100L
            var peak=0
            while(!done && count<pcm.size) {
                currentCoroutineContext().ensureActive()
                val now=SystemClock.elapsedRealtime()-start
                if(now>=Dictation.MAX_SECONDS*1000L) break
                val n=recorder.read(pcm,count,minOf(4096,pcm.size-count),AudioRecord.READ_NON_BLOCKING)
                check(n>=0)
                for(i in count until count+n) peak=maxOf(peak,abs(pcm[i].toInt()))
                count+=n
                if(now-lastUpdate>=100) {
                    meter((now/1000).toInt(),(peak/110).coerceIn(0,100))
                    peak=0
                    lastUpdate=now
                }
                delay(24)
            }
            recorder.stop()
            currentCoroutineContext().ensureActive()
            return Dictation.wave(pcm,count)
        } finally {
            pcm.fill(0)
            if(recorder.recordingState==AudioRecord.RECORDSTATE_RECORDING) runCatching { recorder.stop() }
            recorder.release()
        }
    }
}
