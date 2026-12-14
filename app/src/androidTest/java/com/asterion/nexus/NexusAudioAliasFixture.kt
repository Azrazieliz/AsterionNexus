package com.asterion.nexus

import android.content.Context
import java.io.File
import java.nio.file.Files

/** Future owner-authorized device fixture: no production, inference,
 * storage provider, account, retained result or original is involved. */
object NexusAudioAliasFixture{
    fun verify(context:Context){
        val root=Files.createTempDirectory(context.noBackupFilesDir.toPath(),"wav-alias-fixture-").toFile()
        val working=File(root,"working.wav")
        val retained=File(root,"published.wav")
        val original=byteArrayOf(42,13,0,59)
        try{
            working.writeBytes(original)
            NexusAudioPublication.beforeWriting(working)
            Files.createLink(retained.toPath(),working.toPath())
            check(runCatching{NexusAudioPublication.beforeWriting(working)}.isFailure)
            NexusAudioPublication.releaseWorkAlias(working)
            check(!working.exists()&&retained.readBytes().contentEquals(original))
            working.writeBytes(byteArrayOf(7))
            NexusAudioPublication.beforeWriting(working)
            check(retained.readBytes().contentEquals(original))
        }finally{
            working.delete();retained.delete();root.delete()
        }
    }
}
