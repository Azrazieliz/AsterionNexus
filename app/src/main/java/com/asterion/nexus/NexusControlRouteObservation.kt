package com.asterion.nexus

import android.content.Context
import android.os.SystemClock
import android.net.Network
import android.provider.Settings
import android.util.AtomicFile
import com.azrael.pixivdumpsync.AsterionPeerTrust
import com.openlocal.office.core.FgDownloadNetwork
import org.json.JSONObject
import java.io.File

/**
 * Nexus side of the existing authenticated Control bridge. Android public
 * APIs intentionally redact another app's VPN owner UID. A real Control
 * observation can close that separate evidence gap; it never creates,
 * activates or changes a route, or grants transfer/acquisition authority.
 */
object NexusControlRouteObservation {
    const val ACTION="download.route.observe"
    private const val PACKAGE="com.asterion.control"
    private const val VALIDITY_MS=30_000L
    private fun file(c:Context)=AtomicFile(File(c.noBackupFilesDir,"nexus-control-current-route.json"))
    @Volatile private var observedBoot=-1
    private fun boot(c:Context):Int{
        val cached=observedBoot
        if(cached>=0)return cached // a process cannot survive an Android reboot
        return Settings.Global.getInt(c.contentResolver,"boot_count",-1).also{if(it>=0)observedBoot=it}
    }
    private data class PeerCheck(val uid:Int,val signer:String,val at:Long)
    @Volatile private var lastPeerCheck:PeerCheck?=null
    private fun peerCurrent(c:Context,uid:Int,signer:String):Boolean{
        val at=now()
        val cached=lastPeerCheck
        // Every call still opens the exact current receipt and checks its
        // epoch/expiry. Avoid repeated package/certificate Binder reads for
        // consecutive chunks only during a one-second verification window.
        if(cached!=null&&cached.uid==uid&&cached.signer==signer&&at-cached.at in 0..1000L)return true
        val verified=AsterionPeerTrust.currentApproved(c,PACKAGE,signer)&&
            c.packageManager.getPackagesForUid(uid)?.toList()==listOf(PACKAGE)
        if(verified)lastPeerCheck=PeerCheck(uid,signer,at)
        else lastPeerCheck=null
        return verified
    }
    private fun now()=SystemClock.elapsedRealtime()

    internal fun proofFresh(boot:Int,expectedBoot:Int,observed:Long,now:Long):Boolean =
        NexusControlRoutePolicy.proofFresh(boot,expectedBoot,observed,now,VALIDITY_MS)

    /** Application installs this on every service/worker process. Do not
     * depend on an already-open Control provider or an Activity. */
    @JvmStatic fun install(){
        FgDownloadNetwork.installControlAuthority{context,network->currentEpoch(context,network)}
    }

    @JvmStatic @Synchronized fun record(c:Context,callerUid:Int,raw:String):JSONObject {
        val peer=AsterionPeerTrust.verifiedCaller(c,callerUid)
            ?:throw SecurityException("No authenticated Control peer")
        require(peer.pkg==PACKAGE&&peer.approved&&c.packageManager.getPackagesForUid(callerUid)?.toList()==listOf(PACKAGE)&&
            AsterionPeerTrust.currentApproved(c,peer.pkg,peer.digest)){
            "Control route evidence requires current owner peer approval"
        }
        val value=JSONObject(raw)
        require(value.optInt("version")==1&&value.optInt("owner_uid",-1)==callerUid)
        val state=value.getString("state")
        require(state in setOf("active","lost"))
        val observed=value.getLong("elapsed_realtime_ms")
        val handle=value.getLong("network_handle")
        val activation=value.getString("activation_id")
        val kind=value.getString("kind")
        val transport=value.getString("transport")
        val lockdown=value.opt("system_lockdown")
        val dnsMode=value.optString("dns_mode","ordinary_ip")
        require(NexusControlRoutePolicy.validActivation(activation)&&lockdown is Boolean&&
            NexusControlRoutePolicy.validTransport(kind,transport)&&NexusControlRoutePolicy.validDnsMode(kind,transport,dnsMode)){"Invalid Control route capabilities"}
        require(handle!=0L&&proofFresh(value.getInt("boot_count"),boot(c),observed,now())){
            "Control route observation is not current on this boot"
        }
        val atomic=file(c)
        val previous=runCatching{JSONObject(atomic.readFully().toString(Charsets.UTF_8))}.getOrNull()
        val previousOnBoot=previous?.takeIf{it.optInt("boot_count",-1)==boot(c)}
        val previousTime=previousOnBoot?.optLong("elapsed_realtime_ms",-1)?:-1L
        val prior=previousOnBoot?.let{NexusControlRoutePolicy.Previous(it.optString("state"),it.optLong("network_handle"),
            it.optString("activation_id"),previousTime)}
        when(NexusControlRoutePolicy.replacement(prior,state,handle,activation,observed)){
            NexusControlRoutePolicy.Replacement.IGNORE_STALE_LOSS->return status(c).put("ok",true).put("status","completed")
            NexusControlRoutePolicy.Replacement.REJECT->throw SecurityException("Stale or lost Control activation cannot replace current authority")
            NexusControlRoutePolicy.Replacement.ACCEPT->Unit
        }
        if(state=="active"&&previousTime==observed){
            require(previousOnBoot!=null&&previousOnBoot.optString("state","active")=="active"&&
                previousOnBoot.optLong("network_handle")==handle&&
                previousOnBoot.optString("signer")==peer.digest&&previousOnBoot.optString("activation_id")==activation&&
                previousOnBoot.optString("transport")==transport&&previousOnBoot.optString("dns_mode","ordinary_ip")==dnsMode&&previousOnBoot.optBoolean("system_lockdown")==lockdown){
                "An active observation cannot resurrect a lost or different route"
            }
        }
        if(state=="active"){
            require(kind in setOf("wireguard","tor"))
            // This observes transport only; requiring a receipt before recording
            // the first receipt would create an admission deadlock.
            val network=FgDownloadNetwork.observedFullTunnel(c)
            require(network.networkHandle==handle){"Control route does not match the actual full-tunnel network visible to Nexus"}
            require(NexusControlRoutePolicy.dnsWitnessCurrent(kind,transport,dnsMode){mapDnsEndpoint(c,network)}){
                "Control DNS does not match the current Android route"
            }
        }
        // Keep a loss tombstone through the receipt validity period, rather than
        // deleting the row and permitting a delayed active replay.
        val wasCurrent=previousOnBoot!=null&&previousOnBoot.optString("state","active")=="active"&&
            previousOnBoot.optLong("network_handle")==handle&&
            previousOnBoot.optString("signer")==peer.digest&&previousOnBoot.optString("activation_id")==activation&&
            previousOnBoot.optString("transport")==transport&&previousOnBoot.optString("dns_mode","ordinary_ip")==dnsMode&&previousOnBoot.optBoolean("system_lockdown")==lockdown&&
            proofFresh(previousOnBoot.optInt("boot_count"),boot(c),previousTime,now())
        val epoch=when{
            state!="active"->""
            wasCurrent->epochOf(checkNotNull(previousOnBoot))
            else->java.util.UUID.randomUUID().toString()
        }
        val row=JSONObject().put("version",1).put("state",state).put("network_handle",handle)
            .put("boot_count",boot(c)).put("elapsed_realtime_ms",observed)
            .put("owner_uid",callerUid).put("signer",peer.digest).put("kind",kind).put("authority_epoch",epoch)
            .put("activation_id",activation).put("transport",transport).put("system_lockdown",lockdown).put("dns_mode",dnsMode)
        val out=atomic.startWrite()
        try{out.write(row.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(out)}
        catch(t:Throwable){atomic.failWrite(out);throw t}
        // Wake existing independent agents only when authority is restored,
        // not every heartbeat. Runtime retains pause/backoff and app-power rules.
        if(state=="active"&&!wasCurrent)runCatching{NexusDownloadV11Runtime.kick(c.applicationContext)}
        return status(c).put("ok",true).put("status","completed")
    }

    private fun currentRow(c:Context,network:Network):JSONObject? {
        val row=runCatching{JSONObject(file(c).readFully().toString(Charsets.UTF_8))}.getOrNull()
            ?:return null
        return row.takeIf{it.optInt("version")==1&&it.optString("state","active")=="active"&&
            proofFresh(it.optInt("boot_count",-1),boot(c),it.optLong("elapsed_realtime_ms",-1),now())&&
            it.optLong("network_handle")==network.networkHandle&&
            NexusControlRoutePolicy.validActivation(it.optString("activation_id"))&&
            NexusControlRoutePolicy.validTransport(it.optString("kind"),it.optString("transport"))&&
            it.opt("system_lockdown") is Boolean&&
            NexusControlRoutePolicy.dnsWitnessCurrent(it.optString("kind"),it.optString("transport"),
                it.optString("dns_mode","ordinary_ip")){mapDnsEndpoint(c,network)}&&
            peerCurrent(c,it.optInt("owner_uid",-1),it.optString("signer"))}
    }
    // Historical active records had no epoch. Derive a stable read-only
    // activation identifier until the next successful Control heartbeat.
    private fun epochOf(row:JSONObject):String=row.optString("authority_epoch").ifBlank{
        listOf(row.getInt("boot_count"),row.getLong("network_handle"),
            row.getLong("elapsed_realtime_ms"),row.getString("signer")).joinToString(":")
    }
    @JvmStatic fun currentEpoch(c:Context,network:Network):String?=currentRow(c,network)?.let(::epochOf)
    private fun mapDnsEndpoint(c:Context,network:Network):Boolean=runCatching{
        val manager=c.getSystemService(android.net.ConnectivityManager::class.java)?:return@runCatching false
        val dns=manager.getLinkProperties(network)?.dnsServers?:return@runCatching false
        dns.size==1&&dns.single().hostAddress=="198.18.0.2"
    }.getOrDefault(false)
    /** Reserved 240/4 is ONLY an opaque hostname token when the currently
     * authenticated Control Tor route and actual Android LinkProperties both
     * prove the signed map-DNS path. Never allow these addresses as literals,
     * on generic VPNs, or after a route replacement. */
    internal fun mapDnsCurrent(c:Context,network:Network,epoch:String):Boolean{
        val row=currentRow(c,network)?:return false
        return epochOf(row)==epoch&&row.optString("kind")=="tor"&&row.optString("transport")=="tcp_only"&&
            row.optString("dns_mode")=="tor_mapdns_v1"&&mapDnsEndpoint(c,network)
    }
    /** A native BitTorrent peer stack cannot be transported by the current
     * account-free TCP-only Tor relay. Do not start JNI discovery, UDP DHT,
     * or peer sockets on it. Prepared metadata and pieces remain retained. */
    internal fun requireTorrent(c:Context,network:Network){
        val row=currentRow(c,network)?:throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE)
        if(!NexusControlRoutePolicy.torrentSupported(row.optString("kind"),row.optString("transport")))
            throw NexusDownloadBlocked(NexusDownloadRequirement.TORRENT_ROUTE)
    }
    /** The authenticated X/Pixiv WebViews use Chromium's own default
     * sockets (including POST and service worker traffic). Until an exact
     * routed proxy contract exists, only a current Control observation of
     * Android's always-on block-without-VPN policy can admit them. */
    internal fun requireLockedWebView(c:Context,network:Network){
        val row=currentRow(c,network)?:throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE)
        if(!NexusControlRoutePolicy.webViewSupported(row.optBoolean("system_lockdown",false)))
            throw NexusDownloadBlocked(NexusDownloadRequirement.WEBVIEW_ROUTE)
    }

    /** Explicit local owner revocation invalidates shared worker-process
     * receipts immediately, independent of cached peer preferences. */
    @JvmStatic @Synchronized fun revoke(c:Context){
        lastPeerCheck=null
        val atomic=file(c)
        val previous=runCatching{JSONObject(atomic.readFully().toString(Charsets.UTF_8))}.getOrNull()
            ?:return
        if(previous.optInt("boot_count",-1)!=boot(c))return
        previous.put("state","lost").put("elapsed_realtime_ms",now()).put("authority_epoch","")
        val out=atomic.startWrite()
        try{out.write(previous.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(out)}
        catch(t:Throwable){atomic.failWrite(out);throw t}
    }

    /** Independent status: do not call the guarded acquisition path from the
     * receipt verifier, and do not claim that a generic VPN is Control. */
    @JvmStatic fun status(c:Context):JSONObject {
        val network=runCatching{FgDownloadNetwork.observedFullTunnel(c)}.getOrNull()
            ?:return JSONObject().put("full_tunnel",false).put("control_owner_verified",false)
        val row=currentRow(c,network)
        return JSONObject().put("full_tunnel",true).put("control_owner_verified",row!=null).apply{
            if(row!=null){
                put("network_handle",row.getLong("network_handle"))
                put("activation_id",row.getString("activation_id"))
                put("observation_elapsed_realtime_ms",row.getLong("elapsed_realtime_ms"))
                put("kind",row.getString("kind"))
                put("transport",row.getString("transport"))
                put("system_lockdown",row.getBoolean("system_lockdown"))
                put("dns_mode",row.optString("dns_mode","ordinary_ip"))
                put("proof_authority","authenticated Control observation and the exact Android full-tunnel network")
            }
        }
    }
}
