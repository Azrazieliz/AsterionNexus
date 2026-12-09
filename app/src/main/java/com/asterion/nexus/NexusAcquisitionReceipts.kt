package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/** Host recovery receipts only. The signed E09 journal remains the authority;
 * a returned summary is not a competence result or publication permission.
 * The journal contains no signing key, URI grants or owner grant plaintext. */
internal object NexusAcquisitionReceipts {
    private val P=NexusCorpusProtocol
    private const val MAX_RECORD=16*1024*1024

    internal fun identity(namespace:String,revision:String,job:String,workingName:String):String =
        P.digest(JSONObject().put("namespace",namespace).put("revision",revision)
            .put("job",job).put("workingName",workingName))

    private fun scope(g:NexusNativeAcquisition.Grant,dependencies:List<Uri>):String =
        P.digest(JSONObject().put("trust",g.trust.trust).put("resources",g.trust.resources)
            .put("maximumStoreBytes",g.trust.maximumStoreBytes).put("configuration",g.configuration)
            .put("bindings",g.bindings).put("request",g.request).put("pageSize",g.pageSize)
            .put("chunkBytes",g.chunkBytes).put("cacheBytes",g.cacheBytes).put("readWork",g.readWork)
            .put("originals",g.originals).put("dependencySelection",JSONArray(dependencies.map{P.digest(it.toString())})))

    private fun file(c:Context,f:File,g:NexusNativeAcquisition.Grant):AtomicFile {
        val root=File(c.noBackupFilesDir,"nexus-e09-host-receipts")
        check(root.isDirectory||root.mkdirs()||root.isDirectory)
        return AtomicFile(File(root,identity(g.namespace,g.revision,g.job,f.name)+".json"))
    }

    private fun read(f:AtomicFile):JSONObject? {
        return try{
            f.openRead().use{input->
                val out=java.io.ByteArrayOutputStream()
                val block=ByteArray(32*1024)
                while(true){
                    val n=input.read(block);if(n<0)break
                    require(n>0&&n<=MAX_RECORD-out.size()){"Retained acquisition receipt exceeds admitted extent"}
                    out.write(block,0,n)
                }
                JSONObject(out.toString("UTF-8"))
            }
        }catch(e:java.io.FileNotFoundException){
            if(f.baseFile.exists())throw e
            null
        }
    }

    private fun write(f:AtomicFile,record:JSONObject){
        val bytes=P.utf8(record.toString())
        require(bytes.size<=MAX_RECORD){"Host acquisition receipt budget exhausted; native work remains authoritative"}
        val out=f.startWrite()
        try{
            out.write(bytes);f.finishWrite(out)
        }catch(e:Throwable){f.failWrite(out);throw e}
    }

    /** Persist the intent before entering native work. A killed process leaves
     * an uncertain host receipt; only native inspect can establish progress. */
    @Synchronized fun begin(c:Context,f:File,g:NexusNativeAcquisition.Grant,dependencies:List<Uri>,operation:String):String {
        val target=file(c,f,g);val previous=read(target)
        val digest=scope(g,dependencies)
        val id=UUID.randomUUID().toString()
        val record=JSONObject().put("job",g.job).put("sourceRevision",g.revision)
            .put("sourceNamespace",g.namespace).put("scopeDigest",digest)
            .put("operation",operation).put("operationId",id).put("state","pending-native-inspection")
            .put("updated",System.currentTimeMillis())
        if(previous!=null){
            // Preserve the last actual native return even when a new intent
            // was interrupted. It is explicitly historical, not live truth.
            previous.optJSONObject("lastNative")?.let{record.put("lastNative",it)}
            previous.optJSONObject("candidate")?.let{record.put("candidate",it)}
        }
        write(target,record)
        return id
    }

    @Synchronized fun finish(c:Context,f:File,g:NexusNativeAcquisition.Grant,id:String,result:JSONObject){
        val target=file(c,f,g)
        val record=read(target)?:throw IOException("Retained acquisition operation missing")
        require(record.getString("operationId")==id){"Acquisition operation was superseded"}
        val retained=JSONObject().put("scopeDigest",record.getString("scopeDigest"))
            .put("operation",record.getString("operation")).put("receipt",result)
        record.put("state","native-returned").put("lastNative",retained).put("updated",System.currentTimeMillis())
        if(record.getString("operation")=="candidate")record.put("candidate",retained)
        write(target,record)
    }

    @Synchronized fun uncertain(c:Context,f:File,g:NexusNativeAcquisition.Grant,id:String,error:Throwable){
        val target=file(c,f,g);val record=read(target)?:return
        if(record.optString("operationId")!=id)return
        val code=if(error is NexusCorpusProtocol.Denied)error.code else
            Regex("^E_[A-Z_]+").find(error.message.orEmpty())?.value?:"INTERRUPTED_OR_UNAVAILABLE"
        record.put("state","pending-native-inspection").put("errorCode",code)
            .put("updated",System.currentTimeMillis())
        write(target,record)
    }

    @Synchronized fun retained(c:Context,f:File,g:NexusNativeAcquisition.Grant,dependencies:List<Uri>):JSONObject? =
        read(file(c,f,g))?.apply{
            put("selectedScopeMatches",optString("scopeDigest")==scope(g,dependencies))
            put("authoritativeLiveState",false)
        }

    /** Match the actual upstream E09 result shapes. Index preparation is not
     * a numerical advance. Candidate metadata is not a signed target file;
     * its original projection remains in the upstream signed private work. */
    internal fun validate(result:JSONObject,operation:String,job:String,namespace:String,revision:String,
                          derivative:String,targetNamespace:String):JSONObject {
        require(result.get("job")==job){"Native acquisition job identity changed"}
        if(result.optString("protocol")=="asterion.nexus-acquisition-index-frontier/1"){
            require(operation=="advance"&&result.get("status")=="source-index-pending"&&
                result.get("nativeAcquisitionAdvanced")==false&&result.get("complete")==false&&
                result.get("originalMediaCopied")==false&&result.getJSONArray("indexes").length()>0)
            return result
        }
        require(result.get("sourceRevision")==revision&&result.get("derivative")==derivative&&
            result.get("accepted")==false&&result.get("canonicalWrite")==false&&
            result.get("qualityVerified")==false&&result.get("sealedTruthConsumed")==false){
            "Native result is not the selected unaccepted acquisition scope"
        }
        if(operation=="candidate"){
            require(result.get("state")=="unaccepted-native-closure"&&result.get("acquisitionPerformed")==true&&
                P.sha.matches(result.getString("requestDigest"))&&
                result.getJSONObject("constructionObjective").get("namespace")==targetNamespace)
            val actual=result.getJSONObject("nativeCandidate")
            // Hash the returned JSON projection, not a purported native
            // signature or final binary. Never persist its private span paths.
            result.put("returnedProjectionSha256",P.digest(actual.toString()))
            result.remove("nativeCandidate")
            return result.put("candidateMaterialized",false)
        }
        require(result.get("protocol")=="asterion.native-corpus-acquisition/1"&&
            result.get("sourceNamespace")==namespace&&result.get("targetNamespace")==targetNamespace)
        val phase=result.getString("phase")
        require(phase.isNotBlank()&&result.get("candidateReady")== (phase=="complete"))
        P.integer(result,"sequence",0,Long.MAX_VALUE)
        if(operation=="cancel")require(phase=="cancelled"){"Native cancellation did not return a cancelled checkpoint"}
        return result
    }
}
