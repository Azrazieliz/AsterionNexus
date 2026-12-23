package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import org.json.JSONObject
import java.security.MessageDigest

/** The writing is a normal owner-selected source. It identifies exactly an
 * existing approved E09 objective; it never grants source rights or replaces
 * a retained acquisition, reviewer, signature, or native observation. */
internal object NexusWrittenMethodologySource {
    data class Selection(val name:String,val bytes:Long,val sha256:String)

    fun select(c:Context,uri:Uri,signal:CancellationSignal):Selection{
        require(uri.scheme=="content")
        val digest=MessageDigest.getInstance("SHA-256")
        var count=0L
        val fd=checkNotNull(c.contentResolver.openFileDescriptor(uri,"r",signal)){"Written original is unavailable"}
        android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
            val block=ByteArray(64*1024)
            while(true){
                signal.throwIfCanceled()
                val n=input.read(block)
                if(n<0)break
                check(n>0){"Written original did not return bytes"}
                count=Math.addExact(count,n.toLong());digest.update(block,0,n)
            }
        }
        require(count>0){"Select a nonempty written Methodology"}
        val name=c.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null,signal)?.use{
            if(it.moveToFirst())it.getString(0) else null
        }?.takeIf{it.isNotBlank()}?:"Written Methodology"
        return Selection(name,count,NexusCorpusProtocol.hex(digest.digest()))
    }

    private fun authoredHash(g:NexusNativeAcquisition.Grant):String?{
        if(g.request.optString("derivative")!="K02")return null
        val goals=g.request.optJSONObject("constructionObjective")?.optJSONObject("goals")?:return null
        if(goals.opt("writtenMethodology")!=true)return null
        return goals.optString("authoredDocumentSha256").takeIf{it.matches(Regex("[a-f0-9]{64}"))}
    }

    fun requireExact(g:NexusNativeAcquisition.Grant,source:Selection){
        require(authoredHash(g)==source.sha256){"This E09 approval does not name the selected writing. Its authority and objective were not changed."}
    }

    fun retainedMatches(c:Context,source:Selection,signal:CancellationSignal):List<JSONObject>{
        val rows=NexusNativeAcquisitionSetups.distinct(NexusNativeAcquisitionJobs.displayRecords(c))
            .filter{it.optString("targetDerivative")=="K02"}
        // Old retained jobs need no migration or cached, unverified SHA field.
        val checked=mutableMapOf<Pair<String,String>,Boolean>()
        return rows.filter{row->
            signal.throwIfCanceled()
            val key=row.getString("grantUri") to row.getString("grantPin")
            checked.getOrPut(key){
                try{
                    val g=NexusNativeAcquisition.parse(NexusNativeMigration.readText(c,Uri.parse(key.first),signal))
                    NexusNativeAcquisitionJobs.grantPin(g)==key.second&&authoredHash(g)==source.sha256
                }catch(e:android.os.OperationCanceledException){throw e}
                catch(_:Exception){signal.throwIfCanceled();false}
            }
        }
    }
}
