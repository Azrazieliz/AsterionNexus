package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.asterion.runtime.NexusCorpusClient
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** Append-only K07 history is the byte store. Retain small exact commit
 * addresses, not a duplicate catalog for every admitted E09 identity.
 * Called under the transfer lock. No stored value grants a read or write. */
internal object NexusK07Catalog {
    private val p=NexusCorpusProtocol
    private const val LIMIT=16*1024
    private fun store(c:Context,kind:String,key:String):AtomicFile{
        require(p.sha.matches(key)&&kind in setOf("address","research","revision"))
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-k07-pins")
        require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdir()||dir.isDirectory))
        val file=File(dir,"$kind-$key.json")
        require(file.canonicalFile==file)
        return AtomicFile(file)
    }
    private fun read(file:AtomicFile):JSONObject?=try{
        file.openRead().use{input->
            require(input.channel.size() in 1..LIMIT.toLong())
            val row=JSONObject(input.readBytes().toString(Charsets.UTF_8))
            val pin=row.getJSONObject("pin")
            require(p.digest(pin)==row.getString("digest")){"Stored K07 address changed"}
            pin
        }
    }catch(e:FileNotFoundException){
        if(file.baseFile.exists()||File(file.baseFile.path+".bak").exists())throw e
        null
    }
    private fun keep(file:AtomicFile,pin:JSONObject){
        read(file)?.let{existing->
            require(p.same(existing,pin)){"That exact canonical binding changed. Review the current K07 instead."}
            return
        }
        val bytes=p.utf8(JSONObject().put("pin",pin).put("digest",p.digest(pin)).toString())
        require(bytes.size in 1..LIMIT)
        val out=file.startWrite()
        try{out.write(bytes);out.fd.sync();file.finishWrite(out)}
        catch(e:Throwable){file.failWrite(out);throw e}
        require(p.same(checkNotNull(read(file)),pin))
    }
    private fun source(state:JSONObject)=p.digest(JSONObject().put("owner",state.getJSONObject("owner"))
        .put("freeze",state.getString("freeze")).put("review",state.getString("review")).put("ready",state.getString("ready")))
    internal fun address(state:JSONObject,row:JSONObject):JSONObject{
        require(row.get("workingK07")==true&&row.getString("profile")=="K07"&&
            row.getString("namespace")==state.getJSONObject("owner").getString("namespace")&&
            p.sha.matches(row.getString("sha256"))&&p.sha.matches(row.getString("revision"))&&row.getLong("bytes")>0L)
        return JSONObject().put("schema","nexus-k07-retained-prefix/1").put("source",source(state))
            .put("revision",row.getString("revision")).put("sha256",row.getString("sha256")).put("bytes",row.getLong("bytes"))
    }
    fun remember(c:Context,state:JSONObject,row:JSONObject){
        val exact=address(state,row)
        keep(store(c,"address",row.getString("sha256")),exact)
        keep(store(c,"revision",row.getString("revision")),exact)
    }
    /** Old retained task handles contain a revision rather than a full
     * byte-commit digest. Resolve only the already remembered signed prefix.
     * Old address-only journals are indexed once without rescanning the K07. */
    fun selectedRevision(c:Context,state:JSONObject,revision:String):JSONObject?{
        val current=state.getJSONObject("catalog");if(current.getString("revision")==revision)return p.copy(current)
        val index=store(c,"revision",revision)
        read(index)?.let{require(it.getString("revision")==revision);return restore(state,it.getString("sha256"),it)}
        val directory=checkNotNull(index.baseFile.parentFile);val candidates=linkedMapOf<String,JSONObject>()
        java.nio.file.Files.newDirectoryStream(directory.toPath(),"address-*.json").use{files->for(path in files){
            val file=path.toFile();if(file.canonicalFile!=file||!file.name.matches(Regex("address-[a-f0-9]{64}\\.json")))continue
            val row=runCatching{read(AtomicFile(file))}.getOrNull()?:continue
            if(row.optString("revision")==revision&&row.optString("source")==source(state))candidates[row.getString("sha256")]=row
        }}
        require(candidates.size<=1){"Ambiguous retained K07 revision address"}
        return candidates.values.singleOrNull()?.let{keep(index,it);restore(state,it.getString("sha256"),it)}
    }
    internal fun restore(state:JSONObject,sha:String,pin:JSONObject):JSONObject{
        val current=state.getJSONObject("catalog")
        val restored=p.copy(current).put("sha256",sha).put("revision",pin.getString("revision")).put("bytes",pin.getLong("bytes"))
        require(p.same(pin,address(state,restored))){"The retained K07 revision belongs to a different transfer"}
        return restored
    }
    fun selected(c:Context,state:JSONObject,sha:String):JSONObject?{
        val current=state.getJSONObject("catalog")
        if(current.getString("sha256")==sha)return p.copy(current)
        return read(store(c,"address",sha))?.let{restore(state,sha,it)}
    }
    internal fun updated(state:JSONObject,prior:JSONObject,observed:JSONObject):JSONObject{
        val owner=state.getJSONObject("owner")
        require(observed.getString("schema")=="asterion.k07-transfer-binding/1"&&observed.get("ownerWrite")==false&&
            observed.getString("namespace")==owner.getString("namespace")&&observed.getString("baseline")==owner.getString("baseline")&&
            observed.getString("issuer")==owner.getString("reviewer")&&observed.getString("freezeReceipt")==state.getString("freeze")&&
            observed.getString("reviewDigest")==state.getString("review")&&observed.getString("readyRevision")==state.getString("ready")&&
            ((observed.isNull("reconciliation")&&state.isNull("reconciliation"))||
                (!observed.isNull("reconciliation")&&observed.getString("reconciliation")==state.optString("reconciliation")))&&
            observed.getLong("bytes")>=prior.optLong("bytes",0L)){
            "Verify the new signed authority in the K07 transfer pane. No reference was substituted."
        }
        val row=p.copy(prior).put("revision",observed.getString("revision")).put("bytes",observed.getLong("bytes"))
            .put("sha256",observed.getString("sha256"))
        address(state,row)
        return row
    }
    /** Use native verification, including the whole committed byte extent,
     * on the same locked handle. Never trust a changed length as a revision. */
    fun latest(c:Context,file:File,state:JSONObject,prior:JSONObject,signal:CancellationSignal):JSONObject{
        NexusPhoneBudget.ready(c,signal)
        val grant=NexusNativeTaskOptions.parse(prior.getJSONObject("opening").toString())
        val options=p.copy(grant.trust).put("compute",false).put("edit",false)
            .put("canonicalRead",JSONObject().put("mode","head"))
        NexusNativeTaskOptions.applyOpeningGrant(options,grant)
        NexusNativeHost.initialize(c)
        return NexusCorpusClient.embedded(c).use{client->
            NativePackage.openEmbedded(file,options.toString(),client).use{reader->
                signal.setOnCancelListener(reader::cancel)
                try{
                    signal.throwIfCanceled()
                    val actual=JSONObject(reader.request("{\"method\":\"capabilities\"}"))
                    val revision=actual.getString("revision")
                    NexusNativeMigration.requireBaseline(actual,"K07",prior.getString("namespace"),revision)
                    require(!actual.getBoolean("compute")&&p.sha.matches(revision))
                    val request=JSONObject().put("method","nativeQuery").put("operation","canonicalCatalog")
                        .put("namespace",prior.getString("namespace")).put("revision",revision).put("mode","transfer-binding")
                    val result=updated(state,prior,JSONObject(reader.request(request.toString())))
                    require(result.getString("revision")==revision&&file.length()==result.getLong("bytes"))
                    signal.throwIfCanceled()
                    result
                }finally{signal.setOnCancelListener(null)}
            }
        }
    }

    /** The selected authorization contains the exact *reviewed* K07 head;
     * the working filename continues to identify the immutable baseline.
     * A prior research opening can resume after its own roster allocations
     * only in the same writer epoch. Native admission compares its original
     * and current alternatives on every change, with CAS at publication. */
    internal fun scope(state:JSONObject,taxonomy:JSONObject):JSONObject{
        val owner=state.getJSONObject("owner")
        require(state.getString("phase")=="local-k07"&&owner.getString("namespace")==taxonomy.getString("namespace")&&
            p.sha.matches(taxonomy.getString("revision")))
        return JSONObject().put("schema","nexus-k07-research-writer/1").put("namespace",owner.getString("namespace"))
            .put("baseline",owner.getString("baseline")).put("reviewer",owner.getString("reviewer"))
            .put("reviewDigest",state.getString("review")).put("freezeReceipt",state.getString("freeze"))
            .put("reconciliation",state.opt("reconciliation")?:JSONObject.NULL)
            .put("researchRevision",taxonomy.getString("revision")).put("source",source(state))
    }
    internal fun checkPublisher(namespace:String,original:JSONObject,selected:JSONObject){
        fun keys(source:JSONObject):Set<String>{
            val entries=source.getJSONObject("trustedKeys").getJSONArray(namespace)
            return (0 until entries.length()).map{entries.getString(it).lowercase()}.toSet()
        }
        fun denied(source:JSONObject):Set<String>{
            val entries=source.optJSONArray("revokedKeys")?:return emptySet()
            return (0 until entries.length()).map{entries.getString(it).lowercase()}.toSet()
        }
        val selectedKeys=keys(selected)
        val oldKeys=keys(original)
        val revoked=denied(selected)
        fun epoch(source:JSONObject)=source.optJSONObject("minimumEpochs")?.optLong(namespace,0L)?:0L
        require(selectedKeys.isNotEmpty()&&oldKeys.containsAll(selectedKeys)&&
            selectedKeys.any{it !in revoked}&&selectedKeys.intersect(denied(original)).all{it in revoked}&&
            epoch(selected)>=epoch(original)){"Research cannot expand the active catalog's publisher trust or bypass a revocation"}
    }
    fun research(c:Context,state:JSONObject,g:NexusNativeResearch.Grant,file:File):JSONObject{
        val wanted=scope(state,g.research.getJSONObject("taxonomy"))
        checkPublisher(wanted.getString("namespace"),state.getJSONObject("catalog").getJSONObject("opening"),g.trust.trust)
        val record=store(c,"research",g.identity)
        val previous=read(record)
        if(previous==null){
            val row=state.getJSONObject("catalog")
            require(wanted.getString("researchRevision")==row.getString("revision")&&
                row.getString("revision")==state.getString("head")&&file.length()==row.getLong("bytes")){
                "Open the current K07 revision and approve research against that exact catalog."
            }
            keep(record,wanted)
        }else require(p.same(previous,wanted)){"This grant belongs to a previous K07 writer. Review the current revision."}
        return wanted
    }
}
