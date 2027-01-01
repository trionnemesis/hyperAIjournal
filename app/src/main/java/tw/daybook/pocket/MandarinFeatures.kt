package tw.daybook.pocket

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

internal enum class ClipPadding(val leading:Int,val trailing:Int){
    NONE(0,0),STANDARD(16,24),SHIFTED(10,30),RESCUE(19,21);
    companion object {
        /** Absolute cap of three alignments. Silence, malformed audio and cancellation propagate. */
        fun read(infer:(ClipPadding)->String):String{
            try{return infer(STANDARD)}catch(_:ByteCtc.Incomplete){}
            try{return infer(SHIFTED)}catch(_:ByteCtc.Incomplete){}
            return infer(RESCUE)
        }
    }
}

/** 16 kHz, 25 ms Povey window, 10 ms hop, 80 log-mel bands. No dither or file input. */
internal object MandarinFeatures {
    private const val FFT=512
    private const val WINDOW=400
    private const val HOP=160
    const val DIM=80
    private val window=DoubleArray(WINDOW){(.5-.5*cos(2*PI*it/(WINDOW-1))).pow(.85)}
    private val re=DoubleArray(FFT/2){cos(2*PI*it/FFT)}
    private val im=DoubleArray(FFT/2){-sin(2*PI*it/FFT)}
    private val order=IntArray(FFT){Integer.reverse(it) ushr (32-9)}
    private data class Band(val offset:Int,val weights:DoubleArray)
    private fun mel(hz:Double)=1127*ln(1+hz/700)
    private val bands=Array(DIM){i->
        val step=(mel(7600.0)-mel(20.0))/(DIM+1)
        val center=mel(20.0)+(i+1)*step
        val weights=DoubleArray(FFT/2){k->max(0.0,1-abs(mel(k*16000.0/FFT)-center)/step)}
        val begin=weights.indexOfFirst {it>0}
        Band(begin,weights.copyOfRange(begin,weights.indexOfLast {it>0}+1))
    }
    private fun power(a:DoubleArray,b:DoubleArray){
        var half=1
        while(half<FFT){
            val stride=FFT/(2*half)
            for(start in 0 until FFT step 2*half){
                for(i in 0 until half){
                    val j=start+i
                    val k=j+half
                    val at=i*stride
                    val r=a[k]*re[at]-b[k]*im[at]
                    val z=a[k]*im[at]+b[k]*re[at]
                    a[k]=a[j]-r
                    b[k]=b[j]-z
                    a[j]+=r
                    b[j]+=z
                }
            }
            half*=2
        }
        for(i in 0 until FFT/2)a[i]=a[i]*a[i]+b[i]*b[i]
    }
    fun extract(wav:ByteArray,padding:ClipPadding=ClipPadding.NONE,check:()->Unit={}):FloatArray{
        // Only accept the fixed header emitted by Dictation.wave. This is not a general WAV reader.
        require(wav.size in 16044..(Dictation.MAX_SAMPLES*2+44) && wav.size%2==0)
        val buf=ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        require(buf.getInt(0)==0x46464952 && buf.getInt(4)==wav.size-8 && buf.getInt(8)==0x45564157 &&
            buf.getInt(12)==0x20746d66 && buf.getInt(16)==16 && buf.getInt(20)==0x00010001 &&
            buf.getInt(24)==16000 && buf.getInt(28)==32000 && buf.getInt(32)==0x00100002 &&
            buf.getInt(36)==0x61746164 && buf.getInt(40)==wav.size-44)
        val samples=(wav.size-44)/2
        // A stopped push-to-talk clip can end on a consonant. Supply real silence on both sides.
        val pad=padding!=ClipPadding.NONE
        val leading=padding.leading
        val n=(samples+HOP/2)/HOP+leading+padding.trailing
        val x=DoubleArray(FFT)
        val y=DoubleArray(FFT)
        val frame=DoubleArray(WINDOW)
        val output=FloatArray(n*DIM)
        var done=false
        try{
            for(i in 0 until n){
                if(i%8==0)check()
                val start=(i-leading)*HOP+(HOP-WINDOW)/2
                var sum=0.0
                for(k in frame.indices){
                    val j=start+k
                    val index=when{j<0->-1-j;j>=samples->2*samples-j-1;else->j}
                    frame[k]=if(pad && j !in 0 until samples)0.0 else buf.getShort(44+2*index)/32768.0
                    sum+=frame[k]
                }
                val mean=sum/WINDOW
                x.fill(0.0)
                y.fill(0.0)
                var last=frame[0]-mean
                for(k in frame.indices){
                    val value=frame[k]-mean
                    x[order[k]]=(value-.97*last)*window[k]
                    last=value
                }
                power(x,y)
                for(m in bands.indices){
                    val band=bands[m]
                    var energy=0.0
                    for(k in band.weights.indices)energy+=band.weights[k]*x[band.offset+k]
                    output[i*DIM+m]=ln(max(energy,1.1920928955078125e-7)).toFloat()
                }
            }
            done=true
            return output
        }finally{
            frame.fill(0.0)
            x.fill(0.0)
            y.fill(0.0)
            if(!done)output.fill(0f)
        }
    }
}
