package com.asterion.nexus

/** Pure receipt validation for Control-owned route capabilities. The actual
 * peer signature, network handle, full-tunnel coverage, epoch and expiry
 * are independently checked by NexusControlRouteObservation/FgDownloadNetwork. */
internal object NexusControlRoutePolicy {
    private val activation=Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    fun validActivation(value:String)=activation.matches(value)
    fun validTransport(kind:String,transport:String)=
        kind=="wireguard"&&transport=="ip"||kind=="tor"&&transport=="tcp_only"
    fun proofFresh(boot:Int,expected:Int,observed:Long,now:Long,age:Long=30_000L)=
        boot>=0&&boot==expected&&observed>=0&&observed<=now&&now-observed<=age
    enum class Replacement { ACCEPT, IGNORE_STALE_LOSS, REJECT }
    data class Previous(val state:String,val handle:Long,val activation:String,val observed:Long)
    fun replacement(previous:Previous?,state:String,handle:Long,activation:String,observed:Long):Replacement{
        if(previous==null)return Replacement.ACCEPT
        if(state=="lost"&&(previous.handle!=handle||previous.activation!=activation||previous.observed>observed))
            return Replacement.IGNORE_STALE_LOSS
        if(previous.observed>observed)return Replacement.REJECT
        if(state=="active"&&previous.state=="lost"&&previous.activation==activation)return Replacement.REJECT
        if(state=="active"&&previous.observed==observed&&(previous.state!="active"||
            previous.handle!=handle||previous.activation!=activation))return Replacement.REJECT
        return Replacement.ACCEPT
    }
    fun torrentSupported(kind:String,transport:String)=kind=="wireguard"&&transport=="ip"
    fun webViewSupported(systemLockdown:Boolean)=systemLockdown
}
