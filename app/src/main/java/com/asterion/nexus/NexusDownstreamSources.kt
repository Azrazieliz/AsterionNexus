package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Freeze actual retained source identities in the owner's Creator grant.
 * Paths are resolved only by the host; proposals never supply filesystem or
 * execution capabilities. The native reviewer still owns cases and verdicts. */
internal object NexusDownstreamSources {
    private val p=NexusCorpusProtocol
    private val pinFields=setOf("kind","key","namespace","profile","revision","sha256","bytes")
    private fun pin(row:JSONObject):NexusPrivateReviewSource.Binding{
        require(row.keys().asSequence().toSet()==pinFields)
        return NexusPrivateReviewSource.Binding(row.getString("kind"),row.getString("key"),row.getString("namespace"),
            row.getString("profile"),row.getString("revision"),row.getString("sha256"),row.getLong("bytes")).also{
            NexusPrivateReviewSource.validate(it)
            require(it.kind in setOf("integrated","knowledge","first","pack","published")){
                "Choose a retained signed downstream edition"
            }
        }
    }
    fun validate(value:JSONObject,g:NexusNativeAcquisition.Grant,reviewer:String){
        require(value.keys().asSequence().toSet()==setOf("schema","firstMechanismAuthorized","consumers","mechanisms")&&
            value.getString("schema")=="nexus.creator-downstream-sources/1"&&value.get("firstMechanismAuthorized") is Boolean)
        val trust=g.trust.trust.getJSONObject("trustedKeys")
        val consumers=value.getJSONObject("consumers");require(consumers.length()>0)
        for(kind in listOf("consumers","mechanisms")){
            val entries=value.getJSONObject(kind)
            for(id in entries.keys()){
                require(id.isNotBlank()&&id.none{it.isISOControl()})
                val row=entries.getJSONObject(id)
                require(row.keys().asSequence().toSet()==setOf("source","operation","executionAuthorized","dependencies")&&
                    row.get("executionAuthorized")==true)
                p.text(row,"operation",1024)
                val selected=pin(row.getJSONObject("source"))
                require(selected.namespace!=g.namespace&&selected.namespace!=reviewer&&trust.has(selected.namespace)){
                    "Downstream sources need independently enrolled authority"
                }
                if(kind=="consumers")require(selected.profile.matches(Regex("E0[1-9]")))
                val dependencies=row.getJSONArray("dependencies");val namespaces=mutableSetOf(selected.namespace)
                for(i in 0 until dependencies.length()){
                    val dependency=pin(dependencies.getJSONObject(i))
                    require(namespaces.add(dependency.namespace)&&dependency.namespace!=g.namespace&&
                        dependency.namespace!=reviewer&&trust.has(dependency.namespace))
                }
            }
        }
    }
    private fun file(c:Context,row:JSONObject,signal:CancellationSignal):Pair<NexusPrivateReviewSource.Binding,File>{
        val selected=pin(row);val file=NexusPrivateReviewSource.file(c,selected)
        require(file.length()==selected.bytes)
        val digest=MessageDigest.getInstance("SHA-256");var total=0L
        file.inputStream().use{input->
            val block=ByteArray(65536)
            while(true){
                signal.throwIfCanceled();val count=input.read(block);if(count<0)break
                require(count>0&&count.toLong()<=selected.bytes-total)
                digest.update(block,0,count);total+=count
            }
        }
        require(total==selected.bytes&&file.length()==selected.bytes&&p.hex(digest.digest())==selected.sha){
            "The selected downstream edition changed bytes"
        }
        return selected to file
    }
    fun apply(c:Context,value:JSONObject,config:JSONObject,signal:CancellationSignal){
        for((from,to) in listOf("consumers" to "downstreamConsumers","mechanisms" to "downstreamMechanisms")){
            val input=value.getJSONObject(from);val output=JSONObject()
            for(id in input.keys()){
                signal.throwIfCanceled();val row=input.getJSONObject(id)
                val(selected,target)=file(c,row.getJSONObject("source"),signal)
                val dependencies=JSONArray();val given=row.getJSONArray("dependencies")
                for(i in 0 until given.length()){
                    val(pin,path)=file(c,given.getJSONObject(i),signal)
                    dependencies.put(JSONObject().put("namespace",pin.namespace).put("revision",pin.revision).put("path",path.path))
                }
                output.put(id,JSONObject().put("file",target.path).put("namespace",selected.namespace)
                    .put("revision",selected.revision).put("operation",row.getString("operation"))
                    .put("executionAuthorized",true).put("dependencies",dependencies))
            }
            config.put(to,output)
        }
        config.put("downstreamFirstMechanismGrant",value.getBoolean("firstMechanismAuthorized"))
    }
}
