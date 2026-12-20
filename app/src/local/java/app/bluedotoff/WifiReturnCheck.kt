package app.bluedotoff

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One foreground read per network edge. Never starts the watch or creates a background request. */
internal class WifiReturnCheck {
    @Volatile private var generation=0L
    // A new request (including a pause) invalidates its token. Only an actual
    // link loss revokes a read that was already running before that callback.
    @Volatile var link=0L
        private set
    @Volatile var recoveryPending=false
        private set
    var awaitingEndpoint=false
        private set
    var replayedPort=false
        private set
    private var retriedAdmission=false
    private var interrupted=false
    val trackingEndpoint get()=recoveryPending || interrupted

    // Keep only an unfinished outage and its already-spent budgets during the short
    // release grace. Never retain a job, a valid read token or a transport lease.
    fun stopped(unfinished:Boolean){
        if(!unfinished || !recoveryPending){forget();return}
        invalidate()
        interrupted=true
        recoveryPending=false
    }
    fun resumed(continueVisit:Boolean){
        if(!interrupted)return
        interrupted=false
        if(continueVisit)recoveryPending=true else forget()
    }
    fun linkLost(eligible:Boolean){
        awaitingEndpoint=false
        replayedPort=false
        retriedAdmission=false
        invalidate()
        link++
        recoveryPending=eligible
    }
    fun forget(){
        invalidate()
        recoveryPending=false
        awaitingEndpoint=false
        retriedAdmission=false
        replayedPort=false
    }
    fun mayCheck(tried:Boolean,checked:Boolean)=recoveryPending || !tried && !checked
    fun claimRecovery():Boolean {
        awaitingEndpoint=false
        val claimed=recoveryPending
        recoveryPending=false
        return claimed
    }
    // These limits belong to one real outage. Neither a pause nor another advertisement
    // replenishes them. A superseded read cannot authorize a write, even on the second swap.
    fun replacePort(token:Long,ambiguous:Boolean=false):Boolean {
        if(!current(token))return false
        invalidate()
        recoveryPending=!replayedPort
        replayedPort=true
        // A disappearing endpoint invalidates the old read immediately. Its one
        // replacement waits for one unambiguous port, without polling or rearming.
        awaitingEndpoint=ambiguous && recoveryPending
        return recoveryPending
    }
    fun endpointResolved(){awaitingEndpoint=false}
    fun reserveRetry(token:Long):Boolean {
        if(!current(token) || !recoveryPending || retriedAdmission)return false
        retriedAdmission=true
        return true
    }
    private var pending:Job?=null
    val waiting get()=pending?.isActive==true
    suspend fun awaitPending(){pending?.join()}
    fun token()=generation
    fun current(token:Long)=generation==token

    // Called on the UI thread. A queued wireless lease may read the generation on the IO thread.
    fun invalidate(){
        interrupted=false
        generation++
        pending?.cancel()
        pending=null
    }
    fun request(scope:CoroutineScope,connected:()->Boolean,awaitIdle:suspend ()->Unit,
                allowed:()->Boolean,start:(Long)->Unit,missed:(Long,Boolean)->Unit={_,_->}){
        invalidate()
        val token=generation
        pending=scope.launch {
            if(!awaitLink(connected)){
                if(current(token))missed(token,true)
                return@launch
            }
            if(!current(token))return@launch
            awaitIdle()
            if(!current(token))return@launch
            if(connected()&&allowed())start(token) else missed(token,false)
        }
    }

    companion object {
        // Some callbacks arrive before the getters catch up. Only bridge a loss observed on
        // this screen. A stale positive alone cannot initiate a check. No work after 18 s.
        suspend fun confirmRecovery(pause:suspend (Long)->Unit={delay(it)},connected:()->Boolean):Boolean {
            var sawOffline=false
            for(ms in listOf(250L,750L,2_000L,3_000L,5_000L,7_000L)){
                pause(ms)
                if(!connected())sawOffline=true else if(sawOffline)return true
            }
            return false
        }

        // Android can deliver a connection edge before getters see its link properties.
        suspend fun awaitLink(connected:()->Boolean):Boolean {
            for(ms in listOf(150L,350L,1000L,2000L,3000L,5000L)){
                delay(ms)
                if(connected())return true
            }
            return false
        }
        fun connectedUi(m:UiModel,ready:Boolean)=m.copy(wifiConnected=true,automaticReady=ready,
            compatibility=when{
                m.compatibility!="Wi-Fi에 연결해주세요."->m.compatibility
                ready->"필요할 때 자동으로 연결해요."
                !m.paired->"이 기기를 한 번 페어링해주세요."
                else->"연결 준비"
            })
        fun sameVisit(stoppedAt:Long?,now:Long)=stoppedAt==null || now-stoppedAt in 0L until 2_000L
        fun ready(m:UiModel)=m.gate==Gate.READY && m.autoReapply &&
            m.visibleEntries.any{it.enabled} && !m.journalProblem && !m.pairingExpired &&
            !m.busy && !m.readRetrying && !m.readRetryInterrupted && m.reapplyReview==null &&
            !m.scopePending && !m.scopePreview
    }
}
