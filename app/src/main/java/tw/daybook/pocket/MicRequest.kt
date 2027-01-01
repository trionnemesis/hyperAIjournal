package tw.daybook.pocket

/** Main-thread only. A callback is valid once, on the same page and for the same mic mode. */
internal class MicRequest {
    private var pendingCheck:Any?=null
    private var liveCode:String?=null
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
    fun ready(ticket:Any,code:String):Boolean {
        if(ticket!==pendingCheck) return false
        pendingCheck=null
        liveCode=code
        return true
    }
    fun takeLive():String?=liveCode.also { liveCode=null }
    fun interruptCheck() { pendingCheck=null }
    fun clear() {
        interruptCheck()
        liveCode=null
        waitingForLocal=false
    }
}
