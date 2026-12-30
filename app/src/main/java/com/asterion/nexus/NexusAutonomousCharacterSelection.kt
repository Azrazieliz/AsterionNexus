package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.AtomicFile
import com.ailm.android.runtime.NexusCharacterNeeds
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Metadata-only complete roster traversal for an unaccepted working K01.
 * The durable cursor never treats an E08 inference as independent identity
 * teaching. Actual original custody and native construction remain separate. */
internal object NexusAutonomousCharacterSelection {
    private val p=NexusCorpusProtocol
    internal data class Selection(val pin:NexusPrivateReviewSource.Binding?,val sources:LinkedHashMap<Uri,NexusCharacterNeeds.Source>,val complete:Boolean)
    private data class Limit(val bytes:Long,val rows:Long,val measuredWork:Long)
    private fun limit(c:Context,pin:NexusPrivateReviewSource.Binding):Limit{
        val admission=NexusIntegratedExecutables.retained(c,pin).admission
        val resources=admission.resources
        val vm=Runtime.getRuntime()
        val free=(vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())).coerceAtLeast(0)
        val bytes=minOf(resources.getLong("read_bytes"),admission.maximumStoreBytes,
            NexusPhoneBudget.spendable(c.noBackupFilesDir)/2,NexusPhoneBudget.spendable(c.cacheDir))
        val hint=NexusDirectCreatorPerception.wholeCharacterWork(c,pin)
        // Same measured work envelope used during actual E09 perception.
        // The direct observation head's maximum observed root-work gives a
        // conservative per-view estimate; no arbitrary 2/16 source count.
        val work=resources.getLong("work")
        val measured=if(hint>0)(work/3/hint).coerceAtLeast(0)else Long.MAX_VALUE
        val rows=NexusSurveyCapacity.capacity("K01",free,minOf(resources.getLong("memory_bytes"),NexusResidentBudget.unclaimed(c)),
            work,resources.getLong("read_bytes"),resources.getLong("output_bytes"),bytes)
        return Limit(bytes,minOf(rows,measured),hint)
    }
    private fun row(s:NexusCharacterNeeds.Source)=JSONObject().put("image",s.image).put("sha",s.sha).put("proof",s.proof)
        .put("ownerConfirmed",s.confirmed).put("fingerprint",s.fingerprint).put("width",s.width).put("height",s.height).put("bytes",s.size)
    private fun priorView(needs:NexusCharacterNeeds,s:NexusCharacterNeeds.Source,prior:JSONArray):Boolean=
        (0 until prior.length()).any{i->val used=prior.getJSONObject(i)
            used.optString("sha")==s.sha||needs.sameView(s,used.optString("fingerprint"),used.optInt("width"),used.optInt("height"))}
    private fun distinct(needs:NexusCharacterNeeds,a:NexusCharacterNeeds.Source,b:NexusCharacterNeeds.Source):Boolean{
        val d=needs.visualDistance(a,b)
        return a.sha!=b.sha&&d!=Int.MAX_VALUE&&d>0&&!needs.sameView(a,b.fingerprint,b.width,b.height)
    }
    private fun fits(rows:Collection<NexusCharacterNeeds.Source>,limit:Limit):Boolean{
        if(rows.size.toLong()>limit.rows)return false
        var bytes=0L
        for(s in rows){if(s.size<=0||s.size>limit.bytes-bytes)return false;bytes+=s.size}
        return true
    }
    /** Prefer actual owner-confirmed custody where available, then distinct
     * measured viewpoints. A new source beyond current resource admission
     * may replace a redundant/less reliable one, not create fake capacity. */
    private fun admit(needs:NexusCharacterNeeds,selected:MutableList<NexusCharacterNeeds.Source>,s:NexusCharacterNeeds.Source,limit:Limit){
        if(s.size<=0||s.size>limit.bytes||limit.rows<=0)return
        val conflicts=selected.filter{!distinct(needs,it,s)}
        if(conflicts.isNotEmpty()){
            if(conflicts.size==1&&s.confirmed&&!conflicts.single().confirmed&&fits(selected.filter{it!=conflicts.single()}+s,limit)){
                selected.remove(conflicts.single());selected.add(s)
            }
            return
        }
        if(fits(selected+s,limit)){selected.add(s);return}
        fun nearest(value:NexusCharacterNeeds.Source,others:List<NexusCharacterNeeds.Source>)=
            others.minOfOrNull{needs.visualDistance(value,it)}?:0
        val replace=selected.filter{old->
            val others=selected.filter{it!=old}
            if(!fits(others+s,limit)||old.confirmed&&!s.confirmed)false
            else (s.confirmed&&!old.confirmed)||nearest(s,others)>nearest(old,others)||
                nearest(s,others)==nearest(old,others)&&s.size<old.size
        }.minWithOrNull(compareBy<NexusCharacterNeeds.Source>{it.confirmed}
            .thenBy{nearest(it,selected.filter{other->other!=it})}.thenByDescending{it.size}.thenBy{it.image})
        if(replace!=null){selected.remove(replace);selected.add(s)}
    }
    fun scan(c:Context,needs:NexusCharacterNeeds,need:NexusCharacterNeeds.Need,prior:JSONArray,signal:CancellationSignal,
             original:(NexusCharacterNeeds.Source)->Uri?):Selection{
        val pin=NexusApprovedCreateEdition.open(c,"E09",null,signal)
        val limit=limit(c,pin)
        require(limit.rows>=2&&limit.bytes>0){"The current real Creator grant cannot admit two distinct working Character reference views"}
        val root=File(c.noBackupFilesDir.canonicalFile,"nexus-k01-reference-selection")
        require(root.canonicalFile==root&&(root.isDirectory||root.mkdirs()||root.isDirectory))
        val file=AtomicFile(File(root,p.digest(need.series+"\u0000"+need.character)+".scan"))
        val authority=JSONObject().put("schema","nexus.k01-autonomous-reference-selection/1")
            .put("series",need.series).put("character",need.character)
            .put("producer",pin.sha).put("revision",pin.revision).put("prior",p.digest(prior.toString()))
            .put("measuredWholeImageWork",limit.measuredWork)
        val vm=Runtime.getRuntime()
        fun maximum()=((vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))/12).coerceIn(1,Int.MAX_VALUE.toLong())
        val old=NexusPhoneReview.load(file,maximumBytes=maximum(),checkCapacity=true)?.takeIf{p.same(it.getJSONObject("authority"),authority)}
        var after=old?.getInt("after")?:0
        var complete=old?.getBoolean("complete")?:false
        val selected=ArrayList<NexusCharacterNeeds.Source>()
        var changed=false
        old?.getJSONArray("sources")?.let{rows->
            for(i in 0 until rows.length()){
                signal.throwIfCanceled();val saved=rows.getJSONObject(i);val live=needs.current(saved.getInt("image"),signal)
                if(live==null||!p.same(row(live),saved)||live.series!=need.series||live.character!=need.character||
                    original(live)==null||priorView(needs,live,prior)){changed=true;break}
                admit(needs,selected,live,limit)
            }
        }
        // Do not discard an in-flight roster traversal merely because
        // unrelated new source observations wake this subject. Reopen all
        // selected source receipts; if a previously completed scan is
        // resumed after a newer event, revisit the current roster.
        if(changed||complete&&old?.optLong("event",-1L)!=need.event){selected.clear();after=0;complete=false}
        // If resources tightened enough to change a previously selected
        // source set, replay metadata from the start against the new actual
        // availability; no source downloads or numerical work are repeated.
        if(old!=null&&selected.size!=old.getJSONArray("sources").length()){selected.clear();after=0;complete=false}
        if(!complete){
            // This is a resumable discovery window, not a source count cap.
            val batch=needs.sources(need,after,128,signal)
            for(s in batch.sortedWith(compareByDescending<NexusCharacterNeeds.Source>{it.confirmed}.thenBy{it.image})){
                signal.throwIfCanceled()
                if(p.sha.matches(s.sha)&&s.width>0&&s.height>0&&original(s)!=null&&!priorView(needs,s,prior))
                    admit(needs,selected,s,limit)
            }
            after=batch.maxOfOrNull{it.image}?:after
            complete=batch.size<128
            val progress=JSONObject().put("authority",authority).put("after",after).put("complete",complete).put("event",need.event)
                .put("sources",JSONArray(selected.map(::row))).put("independentlyAccepted",false)
            NexusPhoneReview.save(file,progress,maximumBytes=maximum().toInt())
        }
        val result=linkedMapOf<Uri,NexusCharacterNeeds.Source>()
        for(s in selected.sortedWith(compareByDescending<NexusCharacterNeeds.Source>{it.confirmed}.thenBy{it.image})){
            signal.throwIfCanceled()
            original(s)?.let{result[it]=s}
        }
        return Selection(pin,result,complete)
    }
}
