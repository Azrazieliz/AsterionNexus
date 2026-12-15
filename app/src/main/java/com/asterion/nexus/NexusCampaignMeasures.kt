package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/**
 * Restart boundary for the pre-authorized local workload only. This is not
 * the independent evaluator ledger. It contains completed measurements,
 * never input labels, producer tensors, candidate files or evaluator proofs.
 *
 * The enclosing campaign and producer leases serialize all writers. Each
 * case/seed/side has one signed slot. No prior observation can be reused for
 * a new monitoring pass, qualification, release or changed runtime. A replay
 * has a separate domain bound to the committed release and its one-use grant.
 */
internal class NexusCampaignMeasures(
    private val context:Context,
    private val pin:NexusPrivateReviewSource.Binding,
    private val verified:JSONObject,
    campaign:JSONObject,
    private val signal:CancellationSignal,
    private val replayToken:String?=null,
    acceptedReport:JSONObject?=null
){
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables
    private val profile=pin.profile
    private val baseline=campaign.getJSONObject("origin").getString("baseline")
    private val suite=campaign.getString("comparison")
    private val root=File(context.noBackupFilesDir.canonicalFile,"nexus-improvement/$profile-observations")
    private val grant=NexusCampaignReceipt.grant(campaign)
    private val limit=NexusCampaignReceipt.limit(campaign,grant)
    private val scope:String
    private var cursor=0
    private var used=0L
    private var slots=0
    companion object{
        private const val SCHEMA="nexus.campaign-observation/1"
        internal fun scopeFor(comparison:String,token:String?,report:String?):String{
            val protocol=NexusCorpusProtocol
            require(protocol.sha.matches(comparison))
            if(token==null){require(report==null);return comparison}
            require(protocol.sha.matches(token)&&report!=null&&protocol.sha.matches(report))
            return protocol.digest("nexus.campaign-replay-arm/1/$comparison/$token/$report")
        }
    }
    init{
        val candidate=pin.sha
        val certificate=verified.getString("certificateDigest")
        // Owner changes how work is scheduled, not the frozen workload or
        // measurement authority. Pausing/reenabling must not retire valid arms.
        val immutable=p.copy(campaign).apply{remove("phase");remove("message");remove("background");remove("backgroundStop")}
        require(profile in store.profiles&&
            immutable.getString("trial")==candidate&&immutable.getString("certificate")==certificate&&
            verified.getString("activation")=="whole_revision"&&verified.getString("baselineSha256")==baseline&&
            verified.getString("candidateSha256")==candidate&&listOf(candidate,baseline,certificate,suite).all{p.sha.matches(it)})
        NexusPhoneBudget.ready(context,signal)
        require(root.canonicalFile==root&&(root.isDirectory||root.mkdirs()||root.isDirectory))
        val app=context.packageManager.getPackageInfo(context.packageName,0)
        val old=store.retainedBinding(context,profile,baseline)
        fun policy(member:NexusPrivateReviewSource.Binding)=p.digest(JSONObject()
            .put("opening",store.evidence(context,member).getJSONObject("opening"))
            .put("effectiveTrust",store.retained(context,member).admission.trust))
        require((replayToken==null&&acceptedReport==null&&campaign.getString("phase")=="comparing")||
            (replayToken!=null&&acceptedReport!=null&&campaign.getString("phase")=="monitoring"&&
                replayToken==p.digest(campaign.getString("id")+"/"+candidate+"/"+certificate)&&
                acceptedReport.getString("specification")==suite&&acceptedReport.getString("candidate")==candidate&&
                acceptedReport.getString("state")=="beneficial"&&acceptedReport.getString("baseline")==baseline&&
                p.same(verified,acceptedReport.getJSONObject("qualification").getJSONObject("verification"))))
        val comparison=p.digest(JSONObject().put("schema",SCHEMA).put("profile",profile).put("candidate",candidate)
            .put("campaign",p.digest(immutable)).put("beforePolicy",policy(old)).put("afterPolicy",policy(pin))
            .put("beforeDependencies",verified.getJSONObject("dependenciesBefore"))
            .put("afterDependencies",verified.getJSONObject("dependenciesAfter"))
            .put("evaluationTrust",p.digest(checkNotNull(store.evaluatorTrust(context,profile))))
            .put("baseline",baseline).put("certificate",certificate).put("suite",suite)
            .put("installed",app.lastUpdateTime).put("application",context.applicationInfo.sourceDir)
            .put("platform",android.os.Build.FINGERPRINT))
        scope=scopeFor(comparison,replayToken,acceptedReport?.let{NexusComparisonRecord.digest(it)})
        // Storage is per profile, not per release. Fully owned prior slots
        // can be retired only after the new campaign has an approved pair.
        val head=AtomicFile(File(root,"scope"))
        val previous=NexusPhoneReview.load(head)
        val retire=previous==null||previous.getString("binding")!=scope
        val owned=Regex("[0-9]+[.]arm([.](new|bak))?")
        java.nio.file.Files.newDirectoryStream(root.toPath()).use{paths->
            for(path in paths){
                signal.throwIfCanceled()
                val file=path.toFile()
                require(file.canonicalFile==file&&file.isFile)
                // Under the exclusive writer lease .new is unpublished.
                // Retain every committed slot and recovery backup of this pass.
                if(owned.matches(file.name)&&(retire||file.name.endsWith(".new")))require(file.delete())
            }
        }
        if(retire){
            require(NexusPhoneBudget.spendable(root)>=(grant?.block?:4096L))
            NexusPhoneReview.save(head,JSONObject().put("schema",SCHEMA).put("binding",scope))
        }
        // Count actual retained bytes after a restart. Writes never take
        // the safety reserve even when the previous slot is incomplete.
        java.nio.file.Files.newDirectoryStream(root.toPath()).use{paths->
            for(path in paths){
                signal.throwIfCanceled()
                val file=path.toFile()
                require(file.canonicalFile==file&&file.isFile)
                val occupied=if(grant==null)file.length()else NexusCampaignReceipt.blocks(file.length(),grant.block)
                used=Math.addExact(used,occupied)
            }
        }
        require(used<=limit)
    }

    fun start(spec:JSONObject,arms:Int){
        require(cursor==0&&slots==0&&p.digest(spec)==suite&&arms>0)
        // Open exact pinned Knowledge, including its transitive dependencies,
        // and the embedded E07 checkpoint before using any saved observation.
        val old=store.retainedBinding(context,profile,baseline)
        NexusJointActivation.requirePair(context,profile,JSONObject().put("frozenCases",spec),
            store.evidence(context,old),store.evidence(context,pin),verified,signal)
        slots=arms
    }

    fun observe(side:String,kind:String,revision:NexusPrivateReviewSource.Binding,
                case:JSONObject,seed:String,produce:()->JSONObject):JSONObject{
        signal.throwIfCanceled()
        require(cursor<slots&&side in setOf("before","after")&&(replayToken==null||side=="after")&&p.sha.matches(seed)&&
            revision.kind=="integrated"&&revision.profile==profile&&revision.namespace==pin.namespace&&
            revision.sha==(if(side=="before")baseline else pin.sha))
        val address=cursor++
        val key=p.digest(JSONObject().put("binding",scope).put("side",side).put("kind",kind)
            .put("file",revision.sha).put("revision",revision.revision).put("case",p.digest(case))
            .put("seed",seed).put("slot",address))
        val slot=AtomicFile(File(root,"$address.arm"))
        val existing=if(grant==null)NexusPhoneReview.load(slot)else NexusCampaignReceipt.read(slot,key,grant,signal)
        if(existing!=null){
            require(existing.getString("schema")==SCHEMA&&existing.getString("key")==key){
                "Saved comparison arm differs from the frozen pair."
            }
            val source=when{
                case.has("source")->case.getString("source")
                kind=="canvas"->case.getString("sha256")
                else->null
            }
            if(source!=null)NexusRasterSurvey.original(context,source,signal)
            return existing.getJSONObject("measurement")
        }
        NexusPhoneBudget.ready(context,signal)
        val measurement=produce()
        val row=JSONObject().put("schema",SCHEMA).put("key",key).put("measurement",measurement)
        if(grant!=null){
            used=Math.addExact(used,NexusCampaignReceipt.write(slot,row,grant,limit-used))
            val stored=checkNotNull(NexusCampaignReceipt.read(slot,key,grant,signal))
            require(NexusReviewStatements.same(row,stored))
            return stored.getJSONObject("measurement")
        }
        val maximum=Math.addExact(NexusSymbolicRequest.signed(row).size.toLong(),257L)
        require(maximum<=limit-used&&maximum<=NexusPhoneBudget.spendable(root)){
            "Not enough authorized space for the next measurement checkpoint."
        }
        // Persist an already completed observation even if cancellation
        // arrives between the native return and this durable boundary.
        NexusPhoneReview.save(slot,row)
        val stored=checkNotNull(NexusPhoneReview.load(slot))
        require(p.same(row,stored)&&slot.baseFile.length() in 1L..maximum)
        used=Math.addExact(used,slot.baseFile.length())
        signal.throwIfCanceled()
        return stored.getJSONObject("measurement")
    }
    fun complete(){require(slots>0&&slots==cursor)}
}
