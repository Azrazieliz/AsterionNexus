package com.asterion.nexus

import org.json.JSONObject

/** The native journal owns construction, independent acceptance, publication,
 * association and the final exact census. This is only a bounded dispatcher. */
internal object NexusNativeCollectionContinuation {
    private const val PROTOCOL="asterion.native-collection/1"
    data class Scope(val run:String,val producer:String,val revision:String,val taxonomy:JSONObject,val count:Int){
        fun request(operation:String)=JSONObject().put("method","nativeCollection").put("operation",operation).put("run",run)
        fun check(value:JSONObject){
            require(value.getString("protocol")==PROTOCOL&&value.getString("run")==run){"Native collection receipt changed scope"}
            require(!value.optBoolean("populationComplete")){"A roster subset cannot certify the entire Character database"}
        }
        fun inspect(value:JSONObject):JSONObject{
            check(value)
            require(value.getString("producer")==producer&&value.getString("producerRevision")==revision&&
                NexusCorpusProtocol.same(value.getJSONObject("taxonomy"),taxonomy))
            require(value.getString("status") in setOf("active","paused","cancelled"))
            val entries=value.getLong("entries")
            require(entries in 0..count.toLong()&&(!value.getBoolean("enumerated")||entries==count.toLong()))
            if(!value.isNull("expected"))require(value.getLong("expected")==count.toLong())
            require(value.get("approvedSubsetComplete") is Boolean)
            val counts=value.getJSONObject("counts")
            var total=0L
            for(key in counts.keys()){
                val n=counts.getLong(key);require(n>=0);total=Math.addExact(total,n)
            }
            require(total==entries)
            return value
        }
    }
    fun run(scope:Scope,cancel:Boolean,hasTime:()->Boolean,invoke:(JSONObject)->JSONObject,
            persist:(JSONObject)->Boolean):NexusNativeContinuation.Outcome{
        fun call(op:String)=invoke(scope.request(op)).also(scope::check)
        var latest=scope.inspect(call("inspect"))
        fun finish(end:NexusNativeContinuation.End)=NexusNativeContinuation.Outcome(end,latest)
        fun save()=persist(latest)
        if(!save())return finish(NexusNativeContinuation.End.PAUSED)
        if(cancel){
            if(latest.getString("status")!="cancelled")latest=scope.inspect(call("cancel"))
            if(!save())return finish(NexusNativeContinuation.End.PAUSED)
            return finish(if(latest.getString("status")=="cancelled")NexusNativeContinuation.End.CANCELLED else NexusNativeContinuation.End.BOUNDARY)
        }
        if(latest.getString("status")=="cancelled")return finish(NexusNativeContinuation.End.CANCELLED)
        if(latest.getBoolean("approvedSubsetComplete"))return finish(NexusNativeContinuation.End.BOUNDARY)
        if(latest.getString("status")=="paused"){
            latest=scope.inspect(call("resume"))
            if(!save())return finish(NexusNativeContinuation.End.PAUSED)
        }
        // Recover interrupted native tasks before advancing. Recovery itself
        // is not a new task and cannot certify a missing original.
        if(!hasTime())return finish(NexusNativeContinuation.End.CONTINUE)
        if(latest.getJSONObject("counts").optLong("active")>0){
            call("recover")
            latest=scope.inspect(call("inspect"))
            if(!save())return finish(NexusNativeContinuation.End.PAUSED)
        }
        repeat(12){
            if(!hasTime())return finish(NexusNativeContinuation.End.CONTINUE)
            if(!latest.getBoolean("enumerated")){
                val previous=latest.getLong("entries")
                latest=scope.inspect(call("enumerate"))
                require(latest.getLong("entries")>=previous)
                if(!save())return finish(NexusNativeContinuation.End.PAUSED)
                if(!latest.getBoolean("enumerated")&&latest.getLong("entries")==previous)
                    return finish(NexusNativeContinuation.End.WAITING)
            }else{
                val counts=latest.getJSONObject("counts")
                if(counts.optLong("pending")>0||counts.optLong("active")>0){
                    val advanced=call("advance")
                    latest=scope.inspect(call("inspect"))
                    advanced.optString("reason").takeIf{it.isNotBlank()}?.let{latest.put("lastNativeReason",it)}
                    advanced.optString("identity").takeIf{it.isNotBlank()}?.let{latest.put("lastNativeIdentity",it)}
                    if(!save())return finish(NexusNativeContinuation.End.PAUSED)
                    if(!advanced.getBoolean("advanced"))return finish(NexusNativeContinuation.End.WAITING)
                }else{
                    val sweep=call("sweep")
                    latest=scope.inspect(call("inspect"))
                    sweep.optJSONObject("sweep")?.let{latest.put("sweep",it)}
                    if(!save())return finish(NexusNativeContinuation.End.PAUSED)
                    if(latest.getBoolean("approvedSubsetComplete"))return finish(NexusNativeContinuation.End.BOUNDARY)
                    if(sweep.optString("status")=="maintenance-required"||sweep.optBoolean("maintenanceRequired")||
                        sweep.optJSONObject("sweep")?.optBoolean("traversed")==true){
                        latest.put("incomplete",true).put("lastNativeReason",sweep.optString("reason","Native final sweep did not verify every approved identity"))
                        if(!save())return finish(NexusNativeContinuation.End.PAUSED)
                        return finish(NexusNativeContinuation.End.BOUNDARY)
                    }
                }
            }
        }
        return finish(NexusNativeContinuation.End.CONTINUE)
    }
}
