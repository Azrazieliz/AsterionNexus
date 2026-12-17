package com.asterion.nexus

import android.app.Instrumentation
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings
import android.util.AtomicFile
import com.asterion.art.creation.DurableWorkspace
import com.azrael.pixivdumpsync.R
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Observes an owner's already-authorized neutral image run. This fixture
 * never seeds a PNG, enrolls an authority, changes a revision or produces. */
internal object NexusRetainedCanvasReadbackFixture {
    internal const val SELECTOR = "nexus_retained_canvas_readback"
    internal val KEYS = setOf(SELECTOR, "nexus_expected_revision", "nexus_canvas_project", "nexus_canvas_profile")
    private const val PROJECT_NAME = "Neutral image output acceptance"
    private const val BRIEF = "A cobalt circle and a warm orange square on a plain light background."
    private val p = NexusCorpusProtocol

    fun run(i:Instrumentation,args:Bundle,status:(String)->Unit) {
        val c=i.targetContext
        val keys=args.keySet().filter{it.startsWith("nexus_")}.toSet()
        check(keys==KEYS&&args.getString(SELECTOR)=="true"&&
            c.packageName=="com.asterion.nexus.testphone1111"&&i.context.packageName==c.packageName+".test"&&
            c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0&&
            Build.HARDWARE in setOf("ranchu","goldfish")&&Build.PRODUCT.startsWith("sdk")&&
            Build.SUPPORTED_ABIS.firstOrNull()=="x86_64")
        val revision=args.getString("nexus_expected_revision").orEmpty()
        check(revision.matches(Regex("[0-9a-f]{40}"))&&c.getString(R.string.nexus_source_revision)==revision)
        val profile=args.getString("nexus_canvas_profile").orEmpty()
        check(profile in setOf("E01","E02"))
        val project=args.getString("nexus_canvas_project").orEmpty()
        check(p.uuid.matches(project))
        val network=checkNotNull(c.getSystemService(ConnectivityManager::class.java))
        fun offline() {
            check(Settings.Global.getInt(c.contentResolver,Settings.Global.AIRPLANE_MODE_ON,0)==1&&
                network.activeNetwork==null&&network.allNetworks.none{
                    network.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)!=false
                }){"Retained Canvas readback must stay offline"}
        }
        offline()
        val workspace=DurableWorkspace(File(c.filesDir,"art-reconstruction-v1"))
        check(workspace.projects().singleOrNull{it.id==project}?.name==PROJECT_NAME){
            "Choose the dedicated neutral acceptance project, not a regular Library or project."
        }
        val listing=NexusResultIndex.page(c,NexusResultIndex.Filter(project=project,mediaOnly=true),limit=2)
        val listed=checkNotNull(listing.items.singleOrNull()?.media){
            "Expected one real Canvas PNG already saved in this neutral project."
        }
        check(!listing.incomplete&&listing.next==null&&listed.profile==profile&&
            listed.project==project&&listed.mime=="image/png"&&listed.file=="output-0.png"){
            "The neutral project does not have exactly one unambiguous Canvas PNG."
        }
        val uri=NexusIntegratedResults.uri(c,listed)
        val (saved,file)=NexusIntegratedResults.resolve(c,uri)
        check(saved==listed)
        val directory=checkNotNull(file.parentFile)
        val receiptFile=File(directory,"receipt.json")
        check(receiptFile.canonicalFile==receiptFile&&receiptFile.isFile&&receiptFile.length() in 1..8L*1024*1024)
        val receipt=JSONObject(receiptFile.readText())
        val record=receipt.getJSONObject("nativeResult")
        val work=record.getString("canvasWork")
        check(receipt.get("qualityAccepted")==false&&receipt.get("knowledgeFile")==false&&
            record.getString("schema")=="nexus.progressive-canvas/6"&&record.get("comparison")==false&&
            record.getString("productionProject")==project&&record.getString("executable")==saved.producer&&
            record.getString("revision")==saved.revision&&record.getString("encodedSha256")==saved.sha&&
            p.sha.matches(work)&&record.getString("brief")==BRIEF&&record.getString("seed")==p.digest("1")&&
            record.getInt("width")==512&&record.getInt("height")==512&&record.getJSONArray("rules").length()==0&&
            record.optString("source").isBlank()&&record.optString("edit").isBlank()&&!record.has("measuredProduction"))
        check(saved.id==UUID.nameUUIDFromBytes(p.utf8("$profile/canvas/${saved.producer}/$work/${saved.sha}")).toString())
        val publicationFile=File(c.noBackupFilesDir.canonicalFile,"nexus-canvas/$work/canvas-publication.signed")
        check(publicationFile.canonicalFile==publicationFile)
        val sealed=checkNotNull(NexusPhoneReview.load(AtomicFile(publicationFile))){"Actual Canvas publication seal is missing"}
        check(sealed.getString("schema")=="nexus.canvas-publication/1"&&sealed.getString("work")==work&&
            sealed.getLong("bytes")==saved.bytes&&p.same(sealed.getJSONObject("record"),record)){
            "This PNG is not the one sealed by the native Canvas run"
        }

        val signal=CancellationSignal()
        offline()
        val pin=NexusIntegratedExecutables.retainedBinding(c,profile,saved.producer)
        val state=NexusIntegratedExecutables.firstUse(c,profile)
        check(pin.revision==saved.revision&&pin.namespace==saved.namespace&&state.edition&&!state.trial&&
            !NexusIntegratedExecutables.retained(c,pin).candidate&&
            NexusIntegratedExecutables.preparationHead(c,profile)==pin)
        check(NexusMeasuredProduction.current(c,pin,null)==null)

        fun terminal(role:String,journal:JSONObject):NexusGenesisInput {
            offline()
            check(journal.getBoolean("complete")&&journal.getString("profile")==role)
            val source=checkNotNull(NexusCreatorTraining.fullTerminal(c,journal.getString("job"),role,signal)){
                "$role has no authenticated terminal learning journal"
            }
            check(source.requestSha==journal.getString("requestSha256")&&source.checkpointSha==journal.getString("checkpointSha256")&&
                source.approval==journal.getString("approvalBinding"))
            return source
        }
        val visual=NexusIntegratedExecutables.evidence(c,pin).getJSONObject("journal")
        terminal(profile,visual)
        val writing=terminal("E07",checkNotNull(NexusIntegratedExecutables.operationalJournal(c,"E07")))
        check(visual.getString("resolverCheckpoint")==writing.checkpointSha)
        status("VISUAL_RETAINED_OUTPUT_SIGNED_LEARNING_AND_WRITING_LINK_READ_BACK")

        // Inspect the actual signed producer's Canvas contract. No operation
        // such as base, refine, render, production or training is submitted.
        offline()
        val window=record.getJSONObject("window")
        NexusVisualKnowledge.read(c,pin,signal){native->
            val actual=JSONObject(native.request(JSONObject().put("method","nativeCanvas")
                .put("mode","inspect").put("expected",pin.revision).toString()))
            check(actual.getString("revision")==pin.revision&&actual.getInt("width")==window.getInt("width")&&
                actual.getInt("height")==window.getInt("height"))
        }
        offline()
        val proof=record.getJSONObject("progressivePng")
        val raster=proof.getString("rgbaSha256")
        NexusCanvasPngProof.verify(proof,512,512,raster,saved.sha,saved.bytes)
        val reopened=NexusCanvasPngProof.read(file,512,512,raster,saved.sha,signal)
        check(p.same(reopened,proof)&&NexusIntegratedResults.resolve(c,uri).first==saved)
        offline()
        status("VISUAL_RETAINED_OUTPUT_ONE_FULL_PNG_READ_BACK_NO_PRODUCTION_IN_FIXTURE")
    }
}
