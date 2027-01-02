package tw.daybook.pocket

internal class LiveLaunch(val code:String,val quick:Boolean,val skills:Set<LiveSkill>)

/** Main-thread only. A callback is valid once, on the same page and for the same mic mode. */
internal class MicRequest {
    private var pendingCheck:Any?=null
    private var launch:LiveLaunch?=null
    var waitingForLocal=false
        private set

    fun askLocal() {
        clear()
        waitingForLocal=true
    }
    fun takeLocal():Boolean=waitingForLocal.also { waitingForLocal=false }

    fun checkLive():Any {
        clear()
        return Any().also { pendingCheck=it }
    }
    fun ready(ticket:Any,code:String,quick:Boolean=false,skills:Set<LiveSkill> = emptySet()):Boolean {
        if(ticket!==pendingCheck) return false
        pendingCheck=null
        launch=LiveLaunch(code,quick,skills.toSet())
        return true
    }
    fun takeLaunch():LiveLaunch?=launch.also { launch=null }
    fun takeLive():String?=takeLaunch()?.code
    fun interruptCheck() { pendingCheck=null }
    fun clear() {
        interruptCheck()
        launch=null
        waitingForLocal=false
    }
}
