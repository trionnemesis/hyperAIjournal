package tw.daybook.pocket

import android.content.Context
import android.graphics.*
import android.view.View
import androidx.core.graphics.toColorInt
import kotlin.math.sin
import kotlin.random.Random

/** Procedural woodcut landscape. All coordinates are proportions of this banner. */
class Landscape(context: Context) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun ink(color: String) { p.color = color.toColorInt(); p.style=Paint.Style.FILL }
    private val scene = Picture()
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        if (w>0 && h>0) {
            paintScene(scene.beginRecording(w,h))
            scene.endRecording()
        }
    }
    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        c.drawPicture(scene)
    }
    private fun paintScene(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w < 1 || h < 1) return
        val s = minOf(w/370f,h/180f)
        val r = Random(57)
        p.shader = LinearGradient(0f,0f,0f,h,intArrayOf(0xfff8f7f0.toInt(),0xfff9ebd8.toInt(),0xfff1c1a1.toInt()),
            floatArrayOf(0f,.64f,1f),Shader.TileMode.CLAMP)
        c.drawRect(0f,0f,w,h,p)
        p.shader=null
        val sx=.788f*w
        ink("#F08054")
        c.drawCircle(sx,.57f*h,29*s,p)
        ink("#8AFFF1D7")
        repeat(12) {
            val x = w*(.4f+r.nextFloat()*.6f)
            val y = h*(.34f+r.nextFloat()*.36f)
            c.drawOval(x,y,x+r.nextFloat()*w*.28f,y+s*(.6f+r.nextFloat()*1.4f),p)
        }
        fun ridge(color:String, points:List<Float>, bottom:Float, noise:Float) {
            val path=Path().apply { moveTo(0f,bottom*h) }
            for (j in 0..300) {
                val t = j / 300f * (points.size-1)
                val left=t.toInt().coerceAtMost(points.size-2)
                val f=t-left
                val y=points[left]*(1-f)+points[left+1]*f
                val offset=(sin(j*.20f)*1.1f+sin(j*.07f)*1.7f+r.nextFloat()*1.5f)*noise
                path.lineTo(w*j/300f,h*y+s*offset)
            }
            path.lineTo(w,h*bottom)
            path.close()
            ink(color)
            c.drawPath(path,p)
        }
        ridge("#B7C4AF",listOf(.57f,.60f,.55f,.68f,.59f,.64f,.57f,.68f,.63f,.55f,.49f),1f,.7f)
        ridge("#709B8C",listOf(.57f,.66f,.64f,.72f,.68f,.77f,.71f,.78f,.71f,.66f,.59f),1f,.85f)
        ink("#D0D9C5")
        c.drawRect(0f,.762f*h,w,h,p)
        repeat(120) {
            val y = (.77f+.23f*r.nextFloat())*h
            val x = if(it%3==0) sx+(r.nextFloat()-.5f)*55*s else r.nextFloat()*w
            ink(if(it%3==0) "#FFF2D3" else "#86B4B3A2")
            c.drawRect(x,y,x+r.nextFloat()*20*s,y+s*r.nextFloat()*1.5f,p)
        }
        ridge("#367769",listOf(.52f,.61f,.72f,.77f,.86f,.89f,.94f,1.1f,1.1f,.82f,.67f),1f,.55f)
        ridge("#174C46",listOf(.64f,.75f,.82f,.81f,.91f,.98f,1.09f,1.1f,1.01f,.91f,.79f),1f,.7f)
        repeat(48) {
            val side=it%2==0
            val dist=r.nextFloat()
            val x=if(side) .33f*w*dist else w-.13f*w*dist
            val y=if(side) h*(.7f+.17f*dist) else h*(.83f+.17f*dist)
            val ht=(8f+r.nextFloat()*19)*(1-.6f*dist)*s
            val leaf=Path()
            for(j in 0..2) {
                val base=y-ht*j*.22f
                val half=ht*(.16f-j*.03f)
                leaf.moveTo(x-half,base)
                leaf.lineTo(x,base-.55f*ht)
                leaf.lineTo(x+half,base)
                leaf.close()
            }
            c.drawPath(leaf,p)
        }
        p.style=Paint.Style.STROKE
        p.strokeWidth=1.35f*s
        p.strokeCap=Paint.Cap.ROUND
        for (i in 0..2) {
            val x=w*(.60f+i*.046f)
            val y=h*listOf(.43f,.36f,.415f)[i]
            c.drawPath(Path().apply {
                moveTo(x-5*s,y-2*s); quadTo(x-1*s,y-2*s,x,y+s)
                quadTo(x+s,y-3*s,x+5*s,y-4*s)
            },p)
        }
    }
}
