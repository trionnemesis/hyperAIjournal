package tw.daybook.pocket

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** Decorative connector. Both dated end points and the pivot are separate accessible controls. */
internal class GraphFork(context:Context):View(context) {
    var ink:Int
        get()=pen.color
        set(value){pen.color=value;invalidate()}
    private val density=resources.displayMetrics.density
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth=1.6f*density
        strokeCap=Paint.Cap.ROUND
    }
    private val path=Path()
    override fun onDraw(canvas:Canvas){
        val mid=width*.5f
        val bottom=height-5*density
        val bend=height*.45f
        path.reset()
        path.moveTo(mid,0f)
        path.lineTo(mid,bend)
        for(end in floatArrayOf(width*.25f,width*.75f)){
            path.moveTo(mid,bend)
            val dx=if(end<mid)8*density else -8*density
            path.lineTo(end+dx,bend)
            path.quadTo(end,bend,end,bend+6*density)
            path.lineTo(end,bottom)
        }
        pen.style=Paint.Style.STROKE
        canvas.drawPath(path,pen)
        pen.style=Paint.Style.FILL
        canvas.drawCircle(width*.25f,bottom,3*density,pen)
        canvas.drawCircle(width*.75f,bottom,3*density,pen)
    }
}
