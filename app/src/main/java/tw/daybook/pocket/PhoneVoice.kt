package tw.daybook.pocket

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.*
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*

internal class PhoneVoice(context:Context) {
    private val app=context.applicationContext
    private val asr=MandarinRecognizer(app)
    private val tts=SpeechSession {MeloSynth(app)}
    @Volatile private var synthesizer:MeloSynth?=null
    @Volatile private var track:AudioTrack?=null

    /** Overlap read-only setup with capture. No notes or voice samples are needed. */
    suspend fun prepare()=coroutineScope {
        launch(Dispatchers.IO){try{asr.prepare()}catch(e:CancellationException){throw e}
            catch(_:Exception){}catch(_:LinkageError){}}
        launch(Dispatchers.IO){prepareOutput()}
        Unit
    }
    suspend fun prepareOutput(){
        try{tts.borrow{Unit}}catch(e:CancellationException){throw e}
        catch(_:Exception){}catch(_:LinkageError){}
    }
    fun detach():List<AutoCloseable> = listOfNotNull(asr.detach(),tts.detach())
    suspend fun render(text:String):ShortArray {
        var pending:ShortArray?=null
        try {
            val pcm=tts.borrow {local->
                synthesizer=local
                try{local.synthesize(text).also{pending=it}}finally{synthesizer=null}
            }
            pending=null
            return pcm
        }finally{
            // The session checks cancellation after native inference and before returning.
            pending?.fill(0)
        }
    }

    /** Caller owns and clears the WAV in a finally block. Run on an IO dispatcher. */
    suspend fun reading(wav:ByteArray)=asr.reading(wav)
    suspend fun recognize(wav:ByteArray):String=reading(wav).draft
    fun suggest(raw:String,plan:RecallQuery,notes:List<MemoryNote>,active:()->Unit)=
        asr.suggest(raw,plan,notes,active)

    suspend fun speak(turn:RecallTurn,muted:Boolean=false,onQueued:()->Unit={},onStart:suspend ()->Unit) {
        var pcm:ShortArray?=null
        try {
            withTimeout(65000){
                withContext(Dispatchers.IO){
                    val text=SpeechText.reply(turn)
                    pcm=render(text)
                }
            }
            currentCoroutineContext().ensureActive()
            onStart()
            currentCoroutineContext().ensureActive()
            withContext(Dispatchers.IO){play(requireNotNull(pcm),muted,onQueued)}
        }finally{pcm?.fill(0)}
    }

    /** A second explicit tap can replay already displayed, source-checked extracts. */
    suspend fun replay(turn:RecallTurn,time:StreamClock,verify:suspend (RecallTurn)->Unit,
                       onAudible:()->Unit,muted:Boolean=false)=withContext(Dispatchers.IO){
        require(turn.answers.isNotEmpty())
        SpeechPipe.run({turn},verify,{},{VoiceOnset.tighten(render(it))},promptedReplay=true){read->
            playParts(read,time,muted,onAudible)
        }
    }

    fun interrupt(){
        asr.cancel()
        synthesizer?.cancel()
        track?.let {p->runCatching{p.pause();p.flush()}}
    }

    /** One AudioTrack, one focus request, bounded writes. Start on the first validated
     * utterance. The clock passes the first voiced analysis window, not just write(). */
    suspend fun playParts(
        read:suspend ()->VoicedPart?, time:StreamClock, muted:Boolean,
        onAudible:()->Unit={}, probe:((SpokenPart,ShortArray)->Unit)?=null
    ) {
        var next:VoicedPart?=read() ?: return
        try{
            val initial=VoiceOnset.frame(requireNotNull(next).samples)
            require(initial>0)
            time.onsetFrame=initial
            output(muted){p->
                val rate=MeloSynth.RATE
                val base=p.underrunCount
                val target=minOf(rate/20,p.bufferSizeInFrames)
                check(p.setStartThresholdInFrames(target)>0)
                var sent=0
                fun advance(){
                    val head=p.playbackHeadPosition
                    if(head>0 && time.headMs<0)time.headMs=time.elapsed()
                    if(head>=initial && time.onsetMs<0){
                        time.onsetMs=time.elapsed()
                        onAudible()
                    }
                }
                var started=false
                while(true){
                    val packet=next ?: break
                    val pcm=packet.samples
                    require(pcm.isNotEmpty() && pcm.size<=rate*70-sent)
                    var at=0
                    while(at<pcm.size){
                        currentCoroutineContext().ensureActive()
                        val count=p.write(pcm,at,minOf(4096,pcm.size-at),AudioTrack.WRITE_NON_BLOCKING)
                        check(count>=0)
                        if(count>0 && sent==0)time.queuedMs=time.elapsed()
                        if(!started && count>0 && sent+count>=minOf(target,pcm.size)){
                            currentCoroutineContext().ensureActive()
                            p.play()
                            started=true
                        }
                        at+=count
                        sent+=count
                        advance()
                        if(count==0)delay(if(time.onsetMs<0)5 else 12)
                    }
                    // If a very short first part fits the buffer, do not block on the next
                    // synthesis before observing the first voiced sample on the playback head.
                    if(time.onsetMs<0 && sent>=target)withTimeout(4000){
                        while(time.onsetMs<0){ensureActive();advance();delay(5)}
                    }
                    time.starvation=p.underrunCount-base
                    time.finalWriteMs=time.elapsed()
                    probe?.invoke(packet.part,pcm)
                    packet.clear()
                    time.segments++
                    time.frames=sent
                    next=read()
                }
                withTimeout(6000){
                    while(p.playbackHeadPosition<sent){ensureActive();advance();delay(10)}
                }
                advance()
                time.played=p.playbackHeadPosition
                time.underruns=p.underrunCount-base
                check(time.played>=sent && time.onsetMs>=time.queuedMs && time.queuedMs>=0)
            }
        }finally{next?.clear()}
    }

    /** Lab sets the track gain to zero before play. No system volume or route is changed. */
    suspend fun play(pcm:ShortArray,muted:Boolean=false,onQueued:()->Unit={}):Int {
        require(pcm.isNotEmpty() && pcm.size<=MeloSynth.RATE*70)
        val rate=MeloSynth.RATE
        return output(muted){p->
            p.play()
            withTimeout(6500+pcm.size*1000L/rate){
                var sent=0
                while(sent<pcm.size){
                    ensureActive()
                    val written=p.write(pcm,sent,minOf(8192,pcm.size-sent),AudioTrack.WRITE_NON_BLOCKING)
                    check(written>=0)
                    if(written>0 && sent==0)onQueued()
                    sent+=written
                    if(written==0)delay(14)
                }
                while(p.playbackHeadPosition<sent){ensureActive();delay(15)}
                p.playbackHeadPosition
            }
        }
    }

    private suspend fun <T> output(muted:Boolean,consume:suspend (AudioTrack)->T):T {
        val audio=app.getSystemService(AudioManager::class.java)
        val attributes=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val job=currentCoroutineContext().job
        val receiver=object:BroadcastReceiver(){
            override fun onReceive(context:Context?,intent:Intent?) {
                if(job.isActive && intent?.action==AudioManager.ACTION_AUDIO_BECOMING_NOISY){job.cancel();interrupt()}
            }
        }
        val focus=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes).setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener {change->if(job.isActive && change<0){job.cancel();interrupt()}}.build()
        var registered=false
        var focused=false
        var player:AudioTrack?=null
        try {
            if(!muted){
                ContextCompat.registerReceiver(app,receiver,IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                    ContextCompat.RECEIVER_NOT_EXPORTED)
                registered=true
                focused=audio.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                check(focused)
            }
            job.ensureActive()
            val rate=MeloSynth.RATE
            val format=AudioFormat.Builder().setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val minimum=AudioTrack.getMinBufferSize(rate,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT)
            require(minimum>0)
            val p=AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(minimum,rate/3*2)).build()
            player=p
            track=p
            check(p.state==AudioTrack.STATE_INITIALIZED)
            if(muted)check(p.setVolume(0f)==AudioTrack.SUCCESS)
            job.ensureActive()
            return consume(p)
        }finally{
            track=null
            player?.let {p->runCatching{p.pause();p.flush()};p.release()}
            if(focused)audio.abandonAudioFocusRequest(focus)
            if(registered)app.unregisterReceiver(receiver)
        }
    }
}
