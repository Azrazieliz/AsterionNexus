package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Reopen one exact original TXT manuscript through its ordinary publication,
 * never reconstruct it from an EPUB, another draft or matching generic SHA.
 * This is only evidence inspection, not a writable native editing master. */
internal object NexusGeneratedWritingSource {
    private val p=NexusCorpusProtocol
    fun open(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):NexusGeneratedResultLease{
        require(saved.profile=="E07"&&saved.mime=="text/plain"&&saved.file.endsWith(".txt"))
        return NexusGeneratedResultLease.acquire(c,NexusIntegratedResults.uri(c,saved),saved,signal)
    }
    fun <T> inspect(c:Context,saved:NexusIntegratedResults.Saved,lease:NexusGeneratedResultLease,
                    signal:CancellationSignal,block:(File,()->Unit)->T):T{
        require(lease.saved==saved&&saved.profile=="E07"&&saved.mime=="text/plain")
        return lease.inspect(c,NexusIntegratedResults.uri(c,saved),signal,block)
    }
    /** Same retained producer and immutable receipt verification as the
     * original evolution path. Only its exact sole TXT output may use the
     * already verified scoped lease. Multi-output receipts retain the old
     * full-master validation path; no companion artifact is silently skipped. */
    fun receipt(c:Context,saved:NexusIntegratedResults.Saved,receiptSha:String,lease:NexusGeneratedResultLease,
                signal:CancellationSignal):JSONObject{
        require(lease.saved==saved&&p.sha.matches(receiptSha))
        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,saved.id))
        require(p.hex(MessageDigest.getInstance("SHA-256").digest(raw))==receiptSha){"Production observation changed"}
        val row=JSONObject(raw.toString(Charsets.UTF_8));val files=row.getJSONArray("files")
        if(files.length()!=1)return NexusIntegratedResults.evolutionReceipt(c,saved.id,receiptSha,signal)
        val file=files.getJSONObject(0)
        require(row.getString("schema")=="nexus.generated-content/1"&&row.getString("id")==saved.id&&
            row.getString("profile")==saved.profile&&row.getString("executableSha256")==saved.producer&&
            row.getString("namespace")==saved.namespace&&row.getString("revision")==saved.revision&&
            row.getString("project")==saved.project&&file.getString("file")==saved.file&&
            file.getString("name")==saved.name&&file.getString("mime")==saved.mime&&
            file.getLong("bytes")==saved.bytes&&file.getString("sha256")==saved.sha)
        val producer=NexusIntegratedExecutables.retainedBinding(c,saved.profile,saved.producer)
        require(producer.namespace==saved.namespace&&producer.revision==saved.revision)
        inspect(c,saved,lease,signal){_,current->current()}
        return row
    }
}
