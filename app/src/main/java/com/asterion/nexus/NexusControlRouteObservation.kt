package com.asterion.nexus

import android.content.Context
import android.os.SystemClock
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
    private fun boot(c:Context)=Settings.Global.getInt(c.contentResolver,"boot_count",-1)
    private fun sameBoot(c:Context,reported:Int)=reported>=0&&reported==boot(c)
    private fun now()=SystemClock.elapsedRealtime()

    @JvmStatic @Synchronized fun record(c:Context,callerUid:Int,raw:String):JSONObject {
        val peer=AsterionPeerTrust.verifiedCaller(c,callerUid)
            ?:throw SecurityException("No authenticated Control peer")
        require(peer.pkg==PACKAGE&&peer.approved&&AsterionPeerTrust.currentApproved(c,peer.pkg,peer.digest)){
            "Control route evidence requires current owner peer approval"
        }
        val value=JSONObject(raw)
        require(value.optInt("version")==1&&value.optInt("owner_uid",-1)==callerUid)
        val state=value.getString("state")
        require(state in setOf("active","lost"))
        val observed=value.getLong("elapsed_realtime_ms")
        val age=now()-observed
        val handle=value.getLong("network_handle")
        require(handle!=0L&&sameBoot(c,value.getInt("boot_count"))&&age in 0..VALIDITY_MS){
            "Control route observation is not current on this boot"
        }
        val atomic=file(c)
        if(state=="lost"){
            val previous=runCatching{JSONObject(atomic.readFully().toString(Charsets.UTF_8))}.getOrNull()
            if(previous!=null&&previous.optLong("network_handle")==handle&&previous.optLong("elapsed_realtime_ms")<=observed)atomic.delete()
            return status(c).put("ok",true).put("status","completed")
        }
        val kind=value.getString("kind")
        require(kind in setOf("wireguard","tor"))
        val network=FgDownloadNetwork.requiredNetwork(c)
        require(network.networkHandle==handle){"Control route does not match the actual full-tunnel network visible to Nexus"}
        val row=JSONObject().put("version",1).put("network_handle",handle)
            .put("boot_count",boot(c)).put("elapsed_realtime_ms",observed)
            .put("owner_uid",callerUid).put("signer",peer.digest).put("kind",kind)
        val previous=runCatching{JSONObject(atomic.readFully().toString(Charsets.UTF_8))}.getOrNull()
        require(previous==null||previous.optInt("boot_count")!=boot(c)||previous.optLong("elapsed_realtime_ms")<=observed){
            "Older route evidence cannot replace a newer observation"
        }
        val out=atomic.startWrite()
        try{out.write(row.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(out)}
        catch(t:Throwable){atomic.failWrite(out);throw t}
        return status(c).put("ok",true).put("status","completed")
    }

    /** Returns only currently matching signed-owner evidence and a separately
     * observed full tunnel. No assertion from a merely installed package. */
    @JvmStatic fun status(c:Context):JSONObject {
        val network=runCatching{FgDownloadNetwork.requiredNetwork(c)}.getOrNull()
            ?:return JSONObject().put("full_tunnel",false).put("control_owner_verified",false)
        val row=runCatching{JSONObject(file(c).readFully().toString(Charsets.UTF_8))}.getOrNull()
        val current=row!=null&&row.optInt("version")==1&&sameBoot(c,row.optInt("boot_count",-1))&&
            row.optLong("network_handle")==network.networkHandle&&
            now()-row.optLong("elapsed_realtime_ms") in 0..VALIDITY_MS&&
            AsterionPeerTrust.currentApproved(c,PACKAGE,row.optString("signer"))&&
            c.packageManager.getPackagesForUid(row.optInt("owner_uid",-1)).orEmpty().contains(PACKAGE)
        return JSONObject().put("full_tunnel",true).put("control_owner_verified",current).apply{
            if(current){
                put("kind",checkNotNull(row).getString("kind"))
                put("proof_authority","authenticated Control observation and the exact Android full-tunnel network")
            }
        }
    }
}
