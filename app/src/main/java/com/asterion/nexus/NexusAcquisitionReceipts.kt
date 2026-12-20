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

    // A native start is idempotent and actually compares the full signed
    // request digest. A summary/inspect does not expose that digest. The
    // host pin below records which owner request the native start checked;
    // it is not itself a native signature or digest.
    private fun requestPin(g:NexusNativeAcquisition.Grant)=
        P.digest(JSONObject().put("request",g.request).put("preparedBindings",g.bindings))

    private fun scope(g:NexusNativeAcquisition.Grant,dependencies:List<Uri>):String =
        P.digest(JSONObject().put("trust",g.trust.trust).put("resources",g.trust.resources)
            .put("maximumStoreBytes",g.trust.maximumStoreBytes).put("configuration",g.configuration)
            .put("bindings",g.bindings).put("evaluationBindings",g.evaluationBindings).put("request",g.request).put("pageSize",g.pageSize)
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

    private fun write(f:AtomicFile,record:JSONObject,beforeCommit:()->Unit={}){
        val bytes=P.utf8(record.toString())
        require(bytes.size<=MAX_RECORD){"Host acquisition receipt budget exhausted; native work remains authoritative"}
        beforeCommit()
        val out=f.startWrite()
        try{
            out.write(bytes)
            // Serialization/write may outlive the foreground operation. Keep
            // the prior pending intent if the exact live call ended in flight.
            beforeCommit()
            f.finishWrite(out)
        }catch(e:Throwable){f.failWrite(out);throw e}
    }

    /** Guard both sides of native work. Once dispatched, an interrupted or
     * rejected return keeps its intent for signed inspection, not a second
     * implicit advance or a claim that the native computation rolled back. */
    internal fun <Raw> invokeCurrent(requireCurrent:()->Unit,begin:()->String,dispatch:()->Raw,
                                    validate:(Raw)->JSONObject,finish:(String,JSONObject)->Unit,
                                    uncertain:(String,Exception)->Unit):JSONObject{
        requireCurrent()
        val id=begin()
        try{
            requireCurrent()
            val returned=dispatch()
            requireCurrent()
            val checked=validate(returned)
            requireCurrent()
            finish(id,checked)
            return checked
        }catch(e:Exception){
            try{uncertain(id,e)}
            catch(journalError:Exception){if(journalError!==e)e.addSuppressed(journalError)}
            throw e
        }
    }

    /** Fail before expensive admission if this operation is not recoverable. */
    @Synchronized fun checkOperation(c:Context,f:File,g:NexusNativeAcquisition.Grant,dependencies:List<Uri>,operation:String){
        val previous=read(file(c,f,g))
        requireRecoverableOperation(previous,operation)
        requireExactNativeStart(previous,operation,requestPin(g),scope(g,dependencies))
    }
    /** Persist the intent before entering native work. A killed process leaves
     * an uncertain host receipt; only native inspect can establish progress. */
    @Synchronized fun begin(c:Context,f:File,g:NexusNativeAcquisition.Grant,dependencies:List<Uri>,operation:String):String {
        val target=file(c,f,g);val previous=read(target)
        val digest=scope(g,dependencies)
        val requestPin=requestPin(g)
        requireRecoverableOperation(previous,operation)
        requireExactNativeStart(previous,operation,requestPin,digest)
        val id=UUID.randomUUID().toString()
        val record=JSONObject().put("job",g.job).put("sourceRevision",g.revision)
            .put("sourceNamespace",g.namespace).put("scopeDigest",digest)
            .put("requestPin",requestPin).put("operation",operation).put("operationId",id).put("state","pending-native-inspection")
            .put("updated",System.currentTimeMillis())
        if(previous!=null){
            // Preserve the last actual native return even when a new intent
            // was interrupted. It is explicitly historical, not live truth.
            previous.optJSONObject("lastNative")?.let{record.put("lastNative",it)}
            previous.optJSONObject("candidate")?.let{record.put("candidate",it)}
            previous.optJSONObject("privateCandidate")?.let{
                record.put("privateCandidate",it)
                record.put("privateCandidateScope",previous.optString("privateCandidateScope",
                    previous.optJSONObject("candidate")?.optString("scopeDigest").orEmpty()))
            }
            previous.optJSONObject("nativeStartBinding")?.let{record.put("nativeStartBinding",it)}
            previous.optJSONObject("lastSignedSummary")?.let{record.put("lastSignedSummary",it)}
        }
        write(target,record)
        return id
    }

    @Synchronized fun finish(c:Context,f:File,g:NexusNativeAcquisition.Grant,id:String,result:JSONObject,
                             beforeCommit:()->Unit){
        val target=file(c,f,g)
        val record=read(target)?:throw IOException("Retained acquisition operation missing")
        require(record.getString("operationId")==id){"Acquisition operation was superseded"}
        val retained=JSONObject().put("scopeDigest",record.getString("scopeDigest"))
            .put("operation",record.getString("operation")).put("receipt",result)
        val operation=record.getString("operation")
        val requestPin=record.getString("requestPin")
        val scope=record.getString("scopeDigest")
        val summary=result.optString("protocol")=="asterion.native-corpus-acquisition/1"
        // Only a successful native start proves the exact requested objective
        // was admitted by the signed journal. A legacy/foreign inspect cannot.
        if(operation=="start"){
            require(summary){"Native start did not return a signed job summary"}
            record.put("nativeStartBinding",JSONObject().put("requestPin",requestPin).put("scopeDigest",scope))
        }
        if(summary&&matchesStart(record,requestPin,scope)){
            val next=JSONObject().put("requestPin",requestPin)
                .put("sequence",result.getLong("sequence")).put("phase",result.getString("phase"))
            requireMonotonicSummary(record.optJSONObject("lastSignedSummary"),next)
            record.put("lastSignedSummary",next)
        }
        record.put("state","native-returned").put("lastNative",retained).put("updated",System.currentTimeMillis())
        if(operation=="candidate")record.put("candidate",retained)
        result.optJSONObject("privateCandidate")?.let{
            record.put("privateCandidate",it).put("privateCandidateScope",scope)
        }
        write(target,record,beforeCommit)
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
            val selected=scope(g,dependencies)
            put("selectedScopeMatches",optString("scopeDigest")==selected)
            put("authoritativeLiveState",false)
            put("exactNativeStartConfirmed",matchesStart(this,requestPin(g),selected))
            // A candidate under another grant or dependencies is historical,
            // not an export action for this selection. Do not delete it from disk.
            if(optString("privateCandidateScope",optJSONObject("candidate")?.optString("scopeDigest").orEmpty())!=selected)
                remove("privateCandidate")
            if(optJSONObject("candidate")?.optString("scopeDigest")!=selected)remove("candidate")
        }

    internal fun matchesStart(previous:JSONObject?,requestPin:String,scope:String):Boolean{
        val binding=previous?.optJSONObject("nativeStartBinding")?:return false
        return binding.optString("requestPin")==requestPin&&binding.optString("scopeDigest")==scope
    }

    internal fun requireExactNativeStart(previous:JSONObject?,operation:String,requestPin:String,scope:String){
        val binding=previous?.optJSONObject("nativeStartBinding")
        if(operation=="start"&&binding!=null)
            require(binding.optString("requestPin")==requestPin){"This native job already binds a different owner objective or prepared population"}
        if(operation in setOf("advance","candidate","cancel"))
            require(matchesStart(previous,requestPin,scope)){
                "Start or reopen this exact owner request in the native signed journal before advancing, requesting a candidate or cancelling it"
            }
    }

    internal fun requireMonotonicSummary(previous:JSONObject?,next:JSONObject){
        if(previous==null||previous.optString("requestPin")!=next.getString("requestPin"))return
        val old=previous.getLong("sequence");val current=next.getLong("sequence")
        require(current>=old&&(current!=old||previous.getString("phase")==next.getString("phase"))){
            "Native job checkpoint regressed or changed phase without advancing its sequence"
        }
    }

    /** Start is idempotent in the native journal for the exact request;
     * inspect and explicit cancel are also safe after interruption. Never
     * implicitly execute another advancement or handoff after an uncertain return. */
    internal fun requireRecoverableOperation(previous:JSONObject?,operation:String){
        require(operation in setOf("start","advance","inspect","candidate","cancel"))
        require(previous?.optString("state")!="pending-native-inspection"||
            operation in setOf("start","inspect","cancel")){
            "Inspect the native signed job before advancing or requesting a candidate after interruption"
        }
    }

    /** Match the actual upstream E09 result shapes. Index preparation is not
     * a numerical advance. Candidate metadata is not a signed target file;
     * its original projection remains in the upstream signed private work. */
    internal fun validate(result:JSONObject,operation:String,job:String,namespace:String,revision:String,
                          request:JSONObject,bindings:JSONObject,pageSize:Int,
                          providerPackage:String,providerSigner:String):JSONObject {
        require(operation in setOf("start","advance","inspect","candidate","cancel"))
        val derivative=request.getString("derivative")
        val targetNamespace=request.getString("namespace")
        require(result.get("job")==job){"Native acquisition job identity changed"}
        if(result.optString("protocol")=="asterion.nexus-acquisition-index-frontier/1"){
            require(operation=="advance"&&result.get("status")=="source-index-pending"&&
                result.get("sourceNamespace")==namespace&&result.get("sourceRevision")==revision&&
                result.get("nativeAcquisitionAdvanced")==false&&result.get("complete")==false&&
                result.get("originalMediaCopied")==false)
            P.integer(result,"pagesAdvanced",0,32)
            val indexes=result.getJSONArray("indexes")
            // The signed native phase plans only the banks it needs. Each
            // reported index must match its exact owner binding below; an
            // omitted bank is neither admitted here nor marked complete.
            require(indexes.length() in 1..bindings.length())
            val seen=HashSet<String>()
            var incomplete=false
            for(i in 0 until indexes.length()){
                val index=indexes.getJSONObject(i)
                val name=index.getString("corpus")
                require(seen.add(name)&&bindings.has(name)){"Unexpected or repeated native corpus index"}
                val selected=bindings.getJSONObject(name)
                val count=P.integer(index,"count",1,Long.MAX_VALUE)
                val next=P.integer(index,"nextOrdinal",0,count)
                require(index.get("protocol")=="asterion.nexus-acquisition-index/1"&&
                    index.get("canonicalWrite")==false&&index.get("originalMediaCopied")==false&&
                    count==selected.getLong("selectionCount")&&
                    P.integer(index,"pageSize",1,512)==pageSize.toLong())
                val done=index.get("complete")
                require(done is Boolean)
                if(done==true){
                    require(next==count&&P.sha.matches(index.getString("indexDigest")))
                }else{
                    require(index.has("indexDigest")&&index.isNull("indexDigest"))
                    incomplete=true
                }
                val source=index.getJSONObject("source")
                val observed=source.getJSONObject("observedSelection")
                require(source.get("contract")==P.CONTRACT&&source.get("sourceKind")=="NEXUS"&&
                    source.get("providerPackage")==providerPackage&&source.get("providerSigner")==providerSigner&&
                    source.get("snapshotId")==selected.getString("snapshotId")&&
                    source.get("snapshotRevision")==selected.getString("snapshotRevision")&&
                    source.get("transportPurpose")=="library_read"&&source.get("claimsCanonicalTruth")==false&&
                    P.integer(source,"assetCount",1,Long.MAX_VALUE)==count&&
                    P.integer(source,"snapshotAssetCount",count,Long.MAX_VALUE)>=count&&
                    observed.get("inventoryId")==selected.getString("inventoryId")&&
                    P.integer(observed,"count",1,Long.MAX_VALUE)==count&&
                    observed.get("digest")==selected.getString("selectionDigest")){
                    "Native index does not match the admitted source selection"
                }
            }
            require(incomplete){"Index-pending reply contains no incomplete index"}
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
                P.same(result.getJSONObject("constructionObjective"),request.getJSONObject("constructionObjective")))
            val actual=result.getJSONObject("nativeCandidate")
            require(actual.get("namespace")==targetNamespace&&actual.get("derivative")==derivative&&
                actual.get("portableClosure")==true&&actual.getJSONArray("chunks").length()>0){
                "Native candidate differs from the exact selected construction objective"
            }
            // Hash the returned JSON projection, not a purported native
            // signature or final binary. Never persist its private span paths.
            result.put("returnedProjectionSha256",P.digest(actual.toString()))
            result.remove("nativeCandidate")
            return result.put("candidateMaterialized",false)
        }
        require(result.get("protocol")=="asterion.native-corpus-acquisition/1"&&
            result.get("sourceNamespace")==namespace&&result.get("targetNamespace")==targetNamespace)
        val phase=result.getString("phase")
        require(phase in setOf("proposal","acquisition","fitting","assembly","complete","cancelled","rejected")&&
            result.get("candidateReady")== (phase=="complete"))
        P.integer(result,"sequence",0,Long.MAX_VALUE)
        if(operation=="cancel")require(phase=="cancelled"){"Native cancellation did not return a cancelled checkpoint"}
        return result
    }
}
