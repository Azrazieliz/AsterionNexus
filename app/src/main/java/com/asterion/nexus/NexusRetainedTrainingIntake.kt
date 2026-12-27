package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Private pointer to an existing construction intake. Not a teaching
 * dataset, request, UI selection or grant. Each role restores through its
 * original scope compiler and currently authorized source. */
internal object NexusRetainedTrainingIntake {
    const val SCHEMA="nexus.retained-training-intake/1"
    val supported=setOf("E01","E02","E03","E04","E05","E06","E07","E08","E09")
    private val p=NexusCorpusProtocol

    fun locator(intake:NexusForegroundIntake,documents:List<Uri>,context:String):JSONObject{
        require(intake.profile in supported&&documents.size in 1..16&&documents.distinct().size==documents.size)
        return JSONObject().put("schema",SCHEMA).put("profile",intake.profile)
            .put("job",intake.job).put("binding",intake.binding).put("maximum",intake.maximumStorageBytes)
            .put("references",JSONArray(documents.map{it.toString()})).put("context",context)
    }

    fun documents(c:Context,row:JSONObject,signal:CancellationSignal):List<Uri>{
        val values=row.getJSONArray("references")
        require(values.length() in 1..16)
        return List(values.length()){i->
            signal.throwIfCanceled()
            val raw=values.getString(i)
            val uri=Uri.parse(raw)
            val privateE08=row.getString("profile")=="E08"&&((i%2==1&&NexusPrivateRecognitionObservations.owns(c,uri))||
                (i%2==0&&NexusE08SemanticBootstrap.ownsOriginal(c,uri)))
            val permitted=privateE08||if(row.getString("profile")=="E06")NexusVoiceLibrarySource.permitted(c,uri)else NexusCreatorWriting.local(c,uri)
            require(uri.toString()==raw&&permitted&&(privateE08||NexusRetainedRead.has(c,uri))){
                "Restore the exact original's authorized read in the app before resuming."
            }
            uri
        }.also{require(it.distinct().size==it.size)}
    }

    /** E07's distinct request and journal remain owned by NexusCreatorWriting. */
    fun restore(c:Context,row:JSONObject,signal:CancellationSignal):NexusForegroundIntake{
        val profile=row.getString("profile")
        require(profile in supported)
        val source=if(profile in setOf("E01","E02"))NexusVisualForeground.restore(c,row,signal)else{
            require(row.get("schema")==SCHEMA&&p.uuid.matches(row.getString("job"))&&p.sha.matches(row.getString("binding")))
            val refs=documents(c,row,signal)
            val context=row.getString("context")
            when(profile){
                "E03","E04"->NexusSpatialForeground.restore(c,profile,refs,context,signal)
                "E05"->NexusSoundForeground.restore(c,refs,context,signal)
                "E06"->NexusVoiceForeground.restore(c,refs,context,signal,row.optJSONObject("acousticParent")?.let(NexusVoiceIntake.Parent::read))
                "E08"->NexusRecognitionForeground.restore(c,refs,context,row.getLong("maximum"),signal,row.optString("recognitionCapacityTier","historic"))
                "E09"->NexusCreatorForeground.restore(c,refs,context,signal)
                else->error("The exact foreground intake is required.")
            }
        }
        require(source.profile==profile&&p.same(source.continuation(),row)){"Retained construction scope changed."}
        source.recheck(c,signal)
        return source
    }
}
