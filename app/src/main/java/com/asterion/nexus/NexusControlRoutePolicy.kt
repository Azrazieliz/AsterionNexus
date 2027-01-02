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
    fun validDnsMode(kind:String,transport:String,mode:String)=mode=="ordinary_ip"||
        kind=="tor"&&transport=="tcp_only"&&mode=="tor_mapdns_v1"
    /** A live map-DNS observation is a property of the current Android
     * route, not a thirty-second promise from an earlier receipt. */
    fun dnsWitnessCurrent(kind:String,transport:String,mode:String,mapDnsPresent:()->Boolean)=
        validTransport(kind,transport)&&validDnsMode(kind,transport,mode)&&(mode!="tor_mapdns_v1"||mapDnsPresent())
    fun mappedDnsAddress(address:ByteArray,verifiedMode:Boolean):Boolean{
        if(!verifiedMode||address.size!=4)return false
        val parts=address.map{it.toInt() and 255}
        return parts[0] in 240..255&&parts!=listOf(240,0,0,0)&&parts!=listOf(255,255,255,255)
    }
    fun torrentSupported(kind:String,transport:String)=kind=="wireguard"&&transport=="ip"
    fun webViewSupported(systemLockdown:Boolean)=systemLockdown
}
