package tw.daybook.pocket

import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.*
import android.view.*
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import android.widget.LinearLayout.LayoutParams as Row
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.net.toUri

abstract class BookActivity : ComponentActivity() {
    protected lateinit var root: FrameLayout
    protected lateinit var scroll: ScrollView
    protected lateinit var page: LinearLayout
    protected val paper = Color.rgb(248,247,240)
    protected val white = Color.rgb(255,254,250)
    protected val teal = Color.rgb(19,87,76)
    protected val dark = Color.rgb(25,55,47)
    protected val muted = Color.rgb(81,104,94)
    protected val mist = Color.rgb(225,237,226)
    protected val border = Color.rgb(218,226,214)
    protected val clay = Color.rgb(155,65,33)

    protected fun dp(size: Int) = (resources.displayMetrics.density*size+.5f).toInt()
    protected fun box(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1),it) }
    }
    protected fun Column() = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    protected fun LinearLayout.add(v: View, height: Int=WRAP_CONTENT, top: Int=0, weight: Float=0f, gap: Int=0) {
        addView(v,Row(if (weight>0) 0 else MATCH_PARENT,if(height<0) height else dp(height),weight).apply {
            topMargin=dp(top); marginStart=dp(gap)
        })
    }
    protected fun label(value:String,size:Int=15,color:Int=dark,bold:Boolean=false) = TextView(this).apply {
        text=value; textSize=size.toFloat(); setTextColor(color)
        if (bold) typeface=Typeface.create("sans-serif-medium",Typeface.BOLD)
        includeFontPadding=false
        setLineSpacing(dp(3).toFloat(),1f)
    }
    protected fun button(title:String, fill:Int=teal, ink:Int=Color.WHITE, action:()->Unit):Button =
        Button(this).apply {
            isAllCaps=false; text=title; textSize=15f; setTextColor(ink)
            stateListAnimator=null
            typeface=Typeface.create("sans-serif-medium",Typeface.BOLD)
            minWidth=0; minimumWidth=0; minHeight=dp(48); setPadding(dp(8),dp(5),dp(8),dp(5))
            background=RippleDrawable(ColorStateList.valueOf(0x24000000),box(fill,16),box(Color.WHITE,16))
            setOnClickListener { action() }
        }
    protected fun secondary(title:String, action:()->Unit) = button(title,mist,teal,action)
    protected fun iconButton(title:String, icon:Int, action:()->Unit) = secondary(title,action).apply {
        setCompoundDrawablesRelativeWithIntrinsicBounds(icon,0,0,0)
        setPadding(dp(14),dp(6),dp(14),dp(6))
        compoundDrawablePadding=dp(4)
    }
    protected fun link(title:String,action:()->Unit) = button(title,Color.TRANSPARENT,teal,action)
    protected fun field(value:String,hintValue:String,lines:Int,change:(String)->Unit) = EditText(this).apply {
        hint=hintValue; setHintTextColor(Color.rgb(102,119,110)); setTextColor(dark)
        textSize=17f; setLineSpacing(dp(5).toFloat(),1f)
        gravity=Gravity.TOP or Gravity.START
        minLines=lines; maxLines=maxOf(lines,8); isVerticalScrollBarEnabled=true
        inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions=android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled=false
        background=null; setPadding(0,dp(5),0,dp(4)); setText(value)
        addTextChangedListener(object:TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) {}
            override fun afterTextChanged(s:Editable?) = change(s.toString())
        })
    }
    protected fun card() = Column().apply {
        background=box(white,20,border); setPadding(dp(17),dp(15),dp(17),dp(15))
    }
    protected fun body() = Column().also {
        it.setPadding(dp(21),0,dp(21),dp(24)); page.add(it)
    }
    protected fun banner(title:String,subtitle:String,compact:Boolean=false) {
        val hero=FrameLayout(this)
        hero.addView(Landscape(this))
        val stack=Column().apply{
            setPadding(dp(23),dp(7),0,0)
            add(label(subtitle,13,muted,true).apply {letterSpacing=.04f})
            add(label(title,25,dark,true),top=6)
        }
        hero.addView(stack)
        page.add(hero,if(compact)110 else if(resources.configuration.screenHeightDp<900)168 else 186)
    }
    protected fun confirm(title:String, message:String, ok:String, action:()->Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("取消",null)
            .setPositiveButton(ok){_,_-> action()}.create().also {
                it.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                it.show()
            }
    }
    protected fun toast(s:String) = Toast.makeText(this,s,Toast.LENGTH_LONG).show()

    protected fun openNote(link:String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW,link.toUri()).setPackage("md.obsidian")) }
            .onFailure { toast("無法開啟 Obsidian，日記已儲存。") }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val barStyle=SystemBarStyle.light(Color.TRANSPARENT, paper)
        enableEdgeToEdge(statusBarStyle=barStyle, navigationBarStyle=barStyle)
        root=FrameLayout(this).apply {
            isFocusableInTouchMode=true
            setBackgroundColor(paper)
            setOnApplyWindowInsetsListener { v,insets ->
                val area = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
                v.setPadding(area.left,area.top,area.right,area.bottom)
                insets
            }
        }
        page=Column()
        scroll=ScrollView(this).apply { isFillViewport=true; addView(page) }
        root.addView(scroll)
        setContentView(root)
    }
}
