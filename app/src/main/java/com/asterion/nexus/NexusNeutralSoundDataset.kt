package com.asterion.nexus

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Byte-pinned public-domain music recordings, strictly separate from owner
 * tastes and private Library. Historical editions identify the works, not
 * the edition read by any modern performer. */
internal object NexusNeutralSoundDataset {
    const val KIND="nexus-neutral-sound-laboratory"
    const val ROOT="asterion/neutral-sound/"
    const val SHA="be46009b048bd94f2d08fc17839e950c57749d459d07497e72d88e51d692ca17"
    const val SCHEMA="nexus.neutral-sound-public-corpus/1"
    const val POPULATION="nexus.neutral-sound-population/1"
    private val p=NexusCorpusProtocol
    data class Source(val row:JSONObject,val transport:NexusNeutralVisualDataset.Source){
        val sha get()=transport.sha;val bytes get()=transport.bytes
        fun wire()=p.copy(row)
        fun identity()="neutral-public-sound/1/"+sha
        fun familyGroup()="neutral-sound-family/1/"+p.digest(row.getString("composer")+"\n"+row.getString("performer"))
        fun workGroup()="neutral-sound-work/1/"+p.digest(row.getString("composer")+"\n"+row.getString("work"))
    }
    fun parse(raw:ByteArray):List<Source>{
        require(p.hex(MessageDigest.getInstance("SHA-256").digest(raw))==SHA)
        val doc=JSONObject(String(raw,Charsets.UTF_8));require(doc.getString("schema")==SCHEMA)
        val rows=doc.getJSONArray("files")
        val values=(0 until rows.length()).map{i->val row=rows.getJSONObject(i)
            val file=row.getString("file");val sha=row.getString("sha256");val bytes=row.getLong("bytes")
            require(file.matches(Regex("[a-z0-9-]+[.]ogg"))&&p.sha.matches(sha)&&bytes>0&&row.getString("mime")=="audio/ogg")
            require(row.getString("recordingLicense")=="CC0-1.0"&&row.getBoolean("scoreReferenceOnly")&&row.getInt("scoreEditionYear")<=1931)
            for(field in listOf("recordingSource","recordingUrl","scoreReference"))require(row.getString(field).startsWith("https://"))
            for(field in listOf("composer","performer","work","scoreEdition"))require(row.getString(field).isNotBlank())
            val partRows=row.getJSONArray("parts");val parts=(0 until partRows.length()).map{j->val part=partRows.getJSONObject(j)
                NexusNeutralVisualDataset.Part(part.getString("file"),part.getString("sha256"),part.getLong("bytes")).also{
                    require(it.file==file+".part"+j.toString().padStart(3,'0')&&p.sha.matches(it.sha)&&it.bytes in 1..524288L&&p.same(part,it.wire()))}}
            require(parts.isNotEmpty()&&parts.fold(0L){n,part->Math.addExact(n,part.bytes)}==bytes)
            Source(p.copy(row),NexusNeutralVisualDataset.Source("E05",file,sha,bytes,"audio/ogg",row.getString("composer"),row.getString("work"),row.getString("recordingSource"),"CC0-1.0",parts))
        }
        require(values.size>=3&&values.map{it.sha}.distinct().size==values.size&&values.map{it.familyGroup()}.distinct().size==values.size&&
            values.map{it.row.getString("composer")}.distinct().size==values.size&&values.map{it.row.getString("performer")}.distinct().size==values.size)
        return values
    }
    fun sources(c:Context)=c.assets.open(ROOT+"manifest.json").use{parse(it.readBytes())}
    fun prepare(c:Context,approval:JSONObject,signal:CancellationSignal):JSONObject{
        require(approval.getString("profile")=="E05"&&approval.getString("source")=="local-self-laboratory"&&approval.getString("neutralSoundCorpus")==SHA)
        val rights=p.digest(approval);val registry=NexusRegistry(c);val entries=JSONArray()
        for(source in sources(c)){
            signal.throwIfCanceled()
            val item=registry.findSourceIdentity(KIND,"device",source.identity())?:NexusNeutralVisualDataset.ExactParts(source.transport,{part->c.assets.open(ROOT+part.file)},signal::throwIfCanceled).use{input->
                registry.ingest(input,"Neutral source · "+source.transport.file,"audio/ogg",KIND,"device",source.identity(),source.bytes,source.sha).also{require(input.verified())}}
            require(item.sha256==source.sha&&item.length==source.bytes&&item.mime=="audio/ogg"&&registry.verifyOriginal(item))
            val extractor=MediaExtractor();val proof=try{
                extractor.setDataSource(registry.original(item).path)
                val format=(0 until extractor.trackCount).map{extractor.getTrackFormat(it)}.single{it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true}
                val duration=format.getLong(MediaFormat.KEY_DURATION);val rate=format.getInteger(MediaFormat.KEY_SAMPLE_RATE);val channels=format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                require(duration>0&&rate>0&&channels>0)
                JSONObject().put("source",source.wire()).put("verifiedOriginal",true).put("durationUs",duration).put("sampleRate",rate).put("channels",channels).put("predictedSemanticLabels",false)
            }finally{extractor.release()}
            val test=p.digest(proof)
            NexusCorpusEvidence.retainLaboratorySound(c,item,source.workGroup(),source.familyGroup(),source.wire(),test,rights,signal)
            entries.put(JSONObject().put("sha256",source.sha).put("work",source.workGroup()).put("family",source.familyGroup()).put("test",test).put("location",item.locationId).put("descriptor",source.wire()))
        }
        signal.throwIfCanceled()
        return JSONObject().put("schema",POPULATION).put("profile","E05").put("corpusSha256",SHA).put("approval",rights).put("items",entries)
    }
    fun selection(population:JSONObject):JSONObject{
        require(population.getString("schema")==POPULATION&&population.getString("corpusSha256")==SHA&&population.getString("profile")=="E05")
        val items=population.getJSONArray("items");val roots=(0 until items.length()).map{items.getJSONObject(it).getString("sha256")}
        require(roots.size>=3&&roots.distinct().size==roots.size&&roots.all(p.sha::matches))
        return JSONObject().put("kind","sound-local-laboratory").put("lab",p.digest(population)).put("labOriginals",JSONArray(roots.sorted()))
            .put("originalMimes",JSONArray(NexusNativePreparation.soundMimes)).put("eligibilityPolicy","actual-original-audio-packet-clock").put("publicCorpusSha256",SHA)
    }
    fun matches(c:Context,population:JSONObject):Boolean{
        selection(population);val chosen=sources(c);val rows=population.getJSONArray("items")
        return rows.length()==chosen.size&&chosen.indices.all{i->val row=rows.getJSONObject(i);val source=chosen[i]
            row.getString("sha256")==source.sha&&row.getString("work")==source.workGroup()&&row.getString("family")==source.familyGroup()&&p.same(row.getJSONObject("descriptor"),source.wire())}
    }
}
