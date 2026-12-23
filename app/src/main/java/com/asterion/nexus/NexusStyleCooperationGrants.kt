package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Reuse source-owner-issued native clips. Selecting a file is not signing
 * authority; retain only verified public grants, bound to the exact receiver
 * and source. No private key or new export policy is manufactured here. */
internal object NexusStyleCooperationGrants {
    private const val maxBytes=1024*1024
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_style_native_clips",Context.MODE_PRIVATE)
    private fun key(receiver:NexusPrivateReviewSource.Binding,source:NexusPrivateReviewSource.Binding)=
        receiver.sha+":"+source.sha

    fun read(c:Context,uri:Uri,signal:CancellationSignal):JSONObject{
        val out=ByteArrayOutputStream()
        c.contentResolver.openInputStream(uri)?.use{input->
            val buffer=ByteArray(8192)
            while(true){signal.throwIfCanceled();val n=input.read(buffer);if(n<0)break
                require(n<=maxBytes-out.size()){"Public clip grant exceeds the supported document size"}
                out.write(buffer,0,n)
            }
        }?:error("Could not read the public clip grant")
        return JSONObject(out.toString(Charsets.UTF_8.name()))
    }

    private fun selected(c:Context,uris:List<Uri>)=uris.filter{it.authority==c.packageName+".native-review"}.map{
        NexusPrivateReviewSource.parse(c,it)
    }.filter{it.kind in setOf("integrated","knowledge")}

    private fun exactRequest(raw:JSONObject,receiver:NexusPrivateReviewSource.Binding,source:NexusPrivateReviewSource.Binding):JSONObject{
        require(receiver.profile=="K04"&&receiver.kind=="knowledge"&&source.namespace!=receiver.namespace)
        require(raw.optString("namespace")==source.namespace&&raw.optString("revision")==source.revision)
        val manifest=raw.getString("manifestChunk")
        require(manifest.matches(Regex("[a-f0-9]{64}")))
        val policy=raw.getJSONObject("policy")
        val active=policy.getString("activeLease")
        val chain=policy.getJSONArray("leases")
        require((0 until chain.length()).any{i->
            val lease=chain.getJSONObject(i).getJSONObject("lease")
            lease.optString("id")==active&&lease.optString("caller")==receiver.namespace&&
                lease.optString("namespace")==source.namespace&&lease.optString("revision")==source.revision
        }){"The signed clip does not name this exact Art Style and cooperating source"}
        return JSONObject().put("method","clipAttach").put("namespace",source.namespace).put("revision",source.revision)
            .put("manifestChunk",manifest).put("consumerRevision",receiver.revision).put("policy",policy)
    }

    private fun attach(native:NativePackage,request:JSONObject){
        val result=JSONObject(native.request(request.toString()))
        require(result.getBoolean("attached")&&result.getBoolean("receiverUnchanged")&&
            result.getString("namespace")==request.getString("namespace")&&result.getString("revision")==request.getString("revision"))
    }

    fun enroll(c:Context,native:NativePackage,receiver:NexusPrivateReviewSource.Binding,uris:List<Uri>,raw:JSONObject){
        val source=selected(c,uris).singleOrNull{it.namespace==raw.optString("namespace")&&it.revision==raw.optString("revision")}
            ?:error("Choose the exact cooperating file before enrolling its signed grant")
        val request=exactRequest(raw,receiver,source)
        attach(native,request)
        check(prefs(c).edit().putString(key(receiver,source),request.toString()).commit()){"Could not retain verified public clip"}
    }

    fun restore(c:Context,native:NativePackage,receiver:NexusPrivateReviewSource.Binding,uris:List<Uri>,signal:CancellationSignal):String?{
        var pending=0
        for(source in selected(c,uris)){
            signal.throwIfCanceled()
            val raw=prefs(c).getString(key(receiver,source),null)
            if(raw==null){pending++;continue}
            try{attach(native,exactRequest(JSONObject(raw),receiver,source))}
            catch(failure:Exception){signal.throwIfCanceled();pending++}
        }
        return if(pending==0)null else "$pending cooperating file(s) need an available source-owner clip; local Style studies remain available."
    }
}
