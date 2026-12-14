package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import java.io.File
import java.util.UUID

/** Source fixture for later authorized device qualification. No evaluator
 * key, campaign, model, permission, original document or provider is used. */
internal object NexusReviewDraftVaultFixture{
    fun verify(c:Context){
        val profile="E01"
        val namespace=UUID.randomUUID().toString()
        val digest=NexusCorpusProtocol.digest(namespace+"/trial")
        val old=NexusCorpusProtocol.digest(namespace+"/old")
        val trial=NexusPrivateReviewSource.Binding("integrated",digest,namespace,profile,"1".repeat(64),digest,128)
        val before=trial.copy(key=old,sha=old,revision="2".repeat(64))
        val dir=File(c.noBackupFilesDir,"test-review-$namespace").canonicalFile
        check(dir.mkdir())
        val vault=NexusReviewDraftVault.Owner(dir,trial,before,namespace)
        val draft=NexusReviewDraft()
        val source=NexusReviewDraft.Source("sealed.png",Uri.parse("content://fixture/never-open"),"3".repeat(64))
        val signal=CancellationSignal()
        try{
            draft.answers=mapOf("brief" to "A folded crane","family" to "Unopened example")
            draft.sources=mapOf("after" to source)
            draft.add(NexusReviewQuestionnaire(profile,false),"Image")
            val sealed=NexusReviewDraftVault.Saved(false,draft.cases)
            vault.save(sealed,signal)
            draft.wipe()
            check(runCatching{NexusReviewDraftVault.Owner(dir,trial,before.copy(revision="4".repeat(64)),namespace).load(signal)}.isFailure)
            check(runCatching{NexusReviewDraftVault.Owner(dir,trial,before,"other").load(signal)}.isFailure)
            draft.open(vault.load(signal))
            check(draft.missing.single().uri==Uri.EMPTY&&draft.submission().files.isEmpty())
            check(runCatching{draft.reconnect(listOf(source.copy(sha="5".repeat(64))))}.isFailure)
            check(runCatching{draft.reconnect(listOf(source.copy(name="different.png")))}.isFailure)
            draft.reconnect(listOf(source))
            check(draft.missing.isEmpty()&&draft.submission().files.single()==source.uri)
            val file=File(dir,"$digest.preparation")
            val blob=file.readBytes()
            file.writeBytes(blob.copyOf().also{it[it.lastIndex]=(it.last().toInt() xor 1).toByte()})
            check(runCatching{vault.load(signal)}.isFailure)
            NexusReviewDraftVault.erase(dir,digest)
            file.writeBytes(blob)
            check(runCatching{vault.load(signal)}.isFailure)
        }finally{
            NexusReviewDraftVault.erase(dir,digest)
            dir.delete()
        }
    }
}
