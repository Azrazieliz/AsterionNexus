package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Host admission and dispatch of the existing native E09 collection. Never
 * reconstruct signed roster decisions, invent evidence rights, or certify K01. */
internal object NexusNativeCharacterCollection {
    private val P=NexusCorpusProtocol
    private val collectionFlags=setOf("executionAuthorized","collectionGrant","constructionGrant",
        "publicationGrant","associationGrant","evidenceHandoffGrant")
    private val collectionFields=collectionFlags+setOf("allocateNamespaces","createSigningKeys","targetHandoffGrant",
        "targetHandoff","schedulerPolicy","stageResources","pageSize","maximumActiveItems","maximumWorkingBytes",
        "maximumPublishedBytes","maximumRetries","operation","completeObligation","obligations","objectiveDefaults",
        "seed","associationRetention")
    private val creatorFields=setOf("executionAuthorized","constructionGrant","maximumCandidateBytes",
        "materializationMemoryBytes","maximumEvidenceBytes","maximumInspectionBytes","maximumTasks",
        "maximumStateBytes","maximumJournalBytes","perCallBudget","evaluator","approvedPlanDigest","protectedGroups")
    data class Queue(val envelope:JSONObject,val renewal:JSONObject?,val pin:String,val taxonomy:JSONObject,val count:Int)
    fun queue(scope:NexusNativeResearchContinuation.Scope,report:JSONObject,expectedPin:String?):Queue{
        scope.check(report)
        require(report.getString("phase")=="admitted"){"Complete separate K07 admission first"}
        val admission=report.getJSONObject("admission")
        val envelope=admission.getJSONObject("constructionQueue")
        val body=envelope.getJSONObject("body")
        require(envelope.optJSONObject("proof")!=null&&body.getString("protocol")=="asterion.research-approved-construction/1"&&
            body.getString("producer")==scope.namespace&&body.getString("revision")==scope.revision&&
            body.getString("run")==scope.run&&body.get("ownerAuthorized")==true&&body.get("independentlyAdmitted")==false){
            "Actual signed native approved construction queue required"
        }
        val pin=P.digest(envelope)
        require(expectedPin==null||pin==expectedPin){"The frozen approved Character queue changed"}
        val identities=body.getJSONArray("identities")
        val ids=(0 until identities.length()).map{identities.getString(it)}
        require(ids.size<=4096&&ids.distinct().size==ids.size&&ids.all{it.isNotBlank()})
        val taxonomy=body.getJSONObject("taxonomy")
        require(P.sha.matches(taxonomy.getString("revision")))
        P.text(taxonomy,"namespace",256)
        return Queue(P.copy(envelope),admission.optJSONObject("constructionGrantRenewal")?.let(P::copy),pin,P.copy(taxonomy),ids.size)
    }
    data class Authority(val pin:String,val raw:JSONObject)
    fun authority(c:Context,uri:Uri,grant:NexusNativeResearch.Grant,signal:CancellationSignal):Authority{
        val value=JSONObject(NexusNativeMigration.readText(c,uri,signal,2*1024*1024))
        require(value.keys().asSequence().toSet()==setOf("protocol","researchGrantPin","producer","producerRevision",
            "taxonomyNamespace","producerKeyFile","dependencies","collection","creator")&&
            value.getString("protocol")=="asterion.nexus.character-collection-authority/1"&&
            value.getString("researchGrantPin")==grant.identity&&value.getString("producer")==grant.namespace&&
            value.getString("producerRevision")==grant.revision&&
            value.getString("taxonomyNamespace")==grant.research.getJSONObject("taxonomy").getString("namespace")){
            "Select the separately authorized construction policy for this exact retained research opening"
        }
        val collection=value.getJSONObject("collection")
        require(collection.keys().asSequence().all{it in collectionFields}&&collectionFlags.all{collection.get(it)==true})
        val creator=value.getJSONObject("creator")
        require(creator.keys().asSequence().toSet()==creatorFields&&creator.get("executionAuthorized")==true&&creator.get("constructionGrant")==true)
        require(P.sha.matches(creator.getString("approvedPlanDigest")))
        val policy=collection.getJSONObject("schedulerPolicy")
        require(policy.getLong("max_store_bytes") in 1..grant.trust.maximumStoreBytes)
        for(resources in listOf(policy.getJSONObject("capacity"),collection.getJSONObject("stageResources"))){
            require(resources.keys().asSequence().toSet()==grant.trust.resources.keys().asSequence().toSet())
            for(field in resources.keys())require(NexusNativeTaskOptions.positiveInteger(resources,field)<=grant.trust.resources.getLong(field)){
                "Collection resource exceeds the retained owner ceiling"
            }
        }
        NexusNativeTaskOptions.checkedSessionBudget(creator.getJSONObject("perCallBudget"),grant.trust)
        for(field in listOf("maximumWorkingBytes","maximumPublishedBytes"))
            require(NexusNativeTaskOptions.positiveInteger(collection,field)<=grant.trust.maximumStoreBytes)
        // These are already retained private files, not paths proposed by E09.
        privateFile(c,value.getString("producerKeyFile"),32)
        privateFile(c,creator.getJSONObject("evaluator").getString("file"))
        val dependencies=value.getJSONArray("dependencies")
        require(dependencies.length()<=256)
        val paths=(0 until dependencies.length()).map{privateFile(c,dependencies.getString(it)).path}
        require(paths.distinct().size==paths.size)
        collection.optJSONObject("targetHandoff")?.let{targets->
            require(targets.length()<=4096)
            for(identity in targets.keys()){
                val target=targets.getJSONObject(identity)
                privateFile(c,target.getString("path"))
                privateFile(c,target.getString("signingKeyFile"),32)
            }
        }
        return Authority(P.digest(value),P.copy(value))
    }
    private fun privateFile(c:Context,path:String,size:Long?=null):File{
        val f=File(path)
        require(f.isAbsolute&&f.canonicalFile==f&&f.isFile&&
            listOf(c.filesDir.canonicalFile,c.noBackupFilesDir.canonicalFile).any{f.path.startsWith(it.path+File.separator)}&&
            (if(size==null)f.length()>0 else f.length()==size)){
            "Stable existing private native file required for restartable Character construction"
        }
        return f
    }
    private fun directory(parent:File,name:String):File{
        val dir=File(parent.canonicalFile,name)
        require(dir.canonicalFile==dir)
        check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        return dir
    }
    data class Opening(val config:JSONObject,val creator:JSONObject,val dependencies:JSONArray,val signer:String){
        fun apply(task:JSONObject,options:JSONObject){
            task.put("collection",config).put("creator",creator)
            options.put("signingKeyFile",signer).put("dependencies",dependencies)
        }
    }
    fun opening(c:Context,source:NexusNativeAcquisitionJobs.ResearchOpening,authority:Authority,queue:Queue,signal:CancellationSignal):Opening{
        val grant=source.grant
        NexusNativeResearch.requireCanonicalAdmissionOpening(c,grant)
        val raw=authority.raw
        val signer=privateFile(c,raw.getString("producerKeyFile"),32)
        // Reuse the exact already selected E09 signer. Do not copy key bytes
        // into a durable job or substitute a new signing identity.
        NexusNativeMigration.pinned(c,source.packageKey,signal,32){selected->
            require(selected.length()==32L)
            val a=selected.readBytes();val b=signer.readBytes()
            try{require(MessageDigest.isEqual(a,b)){"Retained E09 signer differs from the original owner selection"}}
            finally{a.fill(0);b.fill(0)}
        }
        val taxonomy=P.copy(grant.research.getJSONObject("taxonomy"))
        require(taxonomy.getString("namespace")==queue.taxonomy.getString("namespace"))
        taxonomy.put("revision",queue.taxonomy.getString("revision"))
        val root=directory(c.noBackupFilesDir,"nexus-native-character-collection")
        // Keep target ownership and the actual native journal stable for
        // successive approved subsets of the same taxonomy and E09 owner.
        val family=directory(root,P.digest(grant.namespace+":"+taxonomy.getString("namespace")))
        val config=P.copy(raw.getJSONObject("collection"))
            .put("taxonomy",taxonomy).put("approvedResearch",queue.envelope)
            .put("journal",File(family,"journal.sqlite").path)
            .put("workRoot",directory(family,"work").path)
            .put("targetRoot",directory(family,"characters").path)
            .put("keyRoot",directory(family,"keys").path)
            .put("creatorSigningKeyFile",signer.path)
        queue.renewal?.let{config.put("researchConstructionRenewal",it)}
        val deps=raw.getJSONArray("dependencies")
        val bindings=JSONArray()
        for(i in 0 until deps.length())bindings.put(JSONObject().put("path",privateFile(c,deps.getString(i)).path))
        return Opening(config,P.copy(raw.getJSONObject("creator")),bindings,signer.path)
    }
}
