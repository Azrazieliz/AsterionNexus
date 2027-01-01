package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Reuse source-owner-issued native clips. Selecting a file is not signing
 * authority; retain only verified public grants bound to the exact receiver
 * and source. Artist's producer callbacks also keep their own signed clips. */
internal object NexusStyleCooperationGrants {
    private const val maxBytes=1024*1024
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_style_native_clips",Context.MODE_PRIVATE)
    private fun key(root:NexusPrivateReviewSource.Binding,receiver:NexusPrivateReviewSource.Binding,source:NexusPrivateReviewSource.Binding)=
        if(root==receiver)root.sha+":"+source.sha else root.sha+":"+receiver.sha+":"+source.sha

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

    private fun exactRequest(raw:JSONObject,root:NexusPrivateReviewSource.Binding,receiver:NexusPrivateReviewSource.Binding,
                             source:NexusPrivateReviewSource.Binding):JSONObject{
        val ordinaryVoice=root.kind=="integrated"&&root.profile=="E06"&&root==receiver&&source.kind=="knowledge"&&source.profile in setOf("K01","K05")
        require((ordinaryVoice||root.profile in setOf("K04","K05","K06")&&root.kind=="knowledge")&&source.namespace!=receiver.namespace)
        require(root==receiver||root.profile=="K05")
        require(raw.optString("namespace")==source.namespace&&raw.optString("revision")==source.revision)
        if(root!=receiver){
            val target=raw.getJSONObject("recipient")
            require(target.getString("namespace")==receiver.namespace&&target.getString("revision")==receiver.revision)
        }else raw.optJSONObject("recipient")?.let{require(it.getString("namespace")==root.namespace&&it.getString("revision")==root.revision)}
        val manifest=raw.getString("manifestChunk")
        require(manifest.matches(Regex("[a-f0-9]{64}")))
        val policy=raw.getJSONObject("policy")
        val active=policy.getString("activeLease")
        val chain=policy.getJSONArray("leases")
        require((0 until chain.length()).any{i->
            val lease=chain.getJSONObject(i).getJSONObject("lease")
            lease.optString("id")==active&&lease.optString("caller")==receiver.namespace&&
                lease.optString("namespace")==source.namespace&&lease.optString("revision")==source.revision
        }){"The signed clip does not name this exact Knowledge receiver and cooperating source"}
        return JSONObject().put("method","clipAttach").put("namespace",source.namespace).put("revision",source.revision)
            .put("manifestChunk",manifest).put("consumerRevision",root.revision).put("policy",policy).also{
                if(root!=receiver)it.put("recipient",JSONObject().put("namespace",receiver.namespace).put("revision",receiver.revision))
            }
    }

    private fun attach(native:NativePackage,request:JSONObject){
        val result=JSONObject(native.request(request.toString()))
        require(result.getBoolean("attached")&&result.getBoolean("receiverUnchanged")&&
            result.getString("namespace")==request.getString("namespace")&&result.getString("revision")==request.getString("revision"))
    }

    private fun bind(raw:JSONObject,pins:List<NexusPrivateReviewSource.Binding>,root:NexusPrivateReviewSource.Binding):
        Pair<NexusPrivateReviewSource.Binding,NexusPrivateReviewSource.Binding>{
        val source=pins.singleOrNull{it.namespace==raw.optString("namespace")&&it.revision==raw.optString("revision")}
            ?:error("Choose the exact cooperating file before enrolling its signed grant")
        val recipient=raw.optJSONObject("recipient")
        val receiver=if(recipient==null)root else pins.singleOrNull{
            it.namespace==recipient.optString("namespace")&&it.revision==recipient.optString("revision")
        }?:error("The callback recipient is not an exact selected source")
        return receiver to source
    }

    fun enroll(c:Context,native:NativePackage,receiver:NexusPrivateReviewSource.Binding,uris:List<Uri>,raw:JSONObject){
        val (recipient,source)=bind(raw,(selected(c,uris)+receiver).distinct(),receiver)
        val request=exactRequest(raw,receiver,recipient,source)
        attach(native,request)
        check(prefs(c).edit().putString(key(receiver,recipient,source),request.toString()).commit()){"Could not retain verified public clip"}
    }

    /** Only previously enrolled exact root grants are catalogued. Their
     * actual signed lease is checked natively at activation; no grant is
     * inferred from possession and no unrelated source becomes available. */
    fun catalogGrants(c:Context,receiver:NexusPrivateReviewSource.Binding,uris:List<Uri>,signal:CancellationSignal):JSONArray{
        val pins=selected(c,uris).associateBy{it.namespace to it.revision}
        val grants=JSONArray()
        for((name,raw) in prefs(c).all){
            signal.throwIfCanceled()
            if(!name.startsWith(receiver.sha+":")||raw !is String)continue
            val grant=runCatching{JSONObject(raw)}.getOrNull()?:continue
            val source=pins[grant.optString("namespace") to grant.optString("revision")]?:continue
            val target=grant.optJSONObject("recipient")
            if(target!=null&&(target.optString("namespace")!=receiver.namespace||target.optString("revision")!=receiver.revision))continue
            if(name!=key(receiver,receiver,source))continue
            val exact=runCatching{exactRequest(grant,receiver,receiver,source)}.getOrNull()?:continue
            grants.put(JSONObject().put("namespace",source.namespace).put("revision",source.revision)
                .put("manifestChunk",exact.getString("manifestChunk")).put("policy",exact.getJSONObject("policy"))
                .put("recipient",JSONObject().put("namespace",receiver.namespace).put("revision",receiver.revision)))
        }
        return grants
    }
    fun restore(c:Context,native:NativePackage,receiver:NexusPrivateReviewSource.Binding,uris:List<Uri>,signal:CancellationSignal):String?{
        val sources=selected(c,uris).distinct().filter{it.namespace!=receiver.namespace}
        val pins=(sources+receiver).distinct()
        val restored=mutableSetOf<String>()
        var unavailable=0
        for((name,raw) in prefs(c).all){
            if(!name.startsWith(receiver.sha+":")||raw !is String)continue
            signal.throwIfCanceled()
            try{
                val grant=JSONObject(raw)
                val (recipient,source)=bind(grant,pins,receiver)
                if(name!=key(receiver,recipient,source))continue
                attach(native,exactRequest(grant,receiver,recipient,source))
                restored+=name
            }catch(failure:Exception){signal.throwIfCanceled();unavailable++}
        }
        // The selected file may already have a source-owner grant pinned in
        // the receiving file. Reuse that exact native policy rather than
        // asking the owner to export and re-import its JSON representation.
        // Selection does not create, extend or re-sign any authority.
        for(source in sources){
            signal.throwIfCanceled()
            val name=key(receiver,receiver,source)
            if(name in restored)continue
            try{
                val request=JSONObject().put("method","nativeContextClips").put("operation","select")
                    .put("expected",receiver.revision).put("sourceNamespace",source.namespace).put("sourceRevision",source.revision)
                val result=JSONObject(native.request(request.toString()))
                val recipient=result.getJSONObject("recipient")
                require(result.getBoolean("attached")&&result.getBoolean("receiverUnchanged")&&
                    result.getString("namespace")==source.namespace&&result.getString("revision")==source.revision&&
                    recipient.getString("namespace")==receiver.namespace&&recipient.getString("revision")==receiver.revision)
                restored+=name
            }catch(failure:Exception){signal.throwIfCanceled()}
        }
        val pending=sources.count{key(receiver,receiver,it) !in restored}
        return if(pending==0&&unavailable==0)null else "$pending cooperating file(s) need an available source-owner clip; local Knowledge remains available."
    }
}
