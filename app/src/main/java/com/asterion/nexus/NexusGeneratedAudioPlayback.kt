package com.asterion.nexus

import android.content.Context
import android.net.Uri
import java.io.File

/** The existing generated provider still verifies the actual descriptor.
 * Qualify the player URI so a later descriptor open must also match the
 * receipt used to admit this Activity's saved pause/seek state. */
internal object NexusGeneratedAudioPlayback {
    private const val REVISION="audioRevision"
    data class Open(val uri:Uri,val identity:String)

    @JvmStatic fun isSource(context:Context,uri:Uri):Boolean =
        uri.scheme=="content" && uri.authority==context.packageName+".generated-content"

    private fun identity(saved:NexusIntegratedResults.Saved,restored:String?):String {
        require(saved.mime.startsWith("audio/") && (saved.file.endsWith(".wav")||saved.file.endsWith(".flac")))
        return NexusGeneratedAudioBinding(saved.profile,saved.locator,saved.producer,
            saved.revision,saved.sha,saved.bytes).admit(restored)
    }

    private fun uri(context:Context,saved:NexusIntegratedResults.Saved,identity:String)=
        NexusIntegratedResults.uri(context,saved).buildUpon().appendQueryParameter(REVISION,identity).build()

    // Bind the receipt observed at the tap, not a second lookup of its mutable locator.
    private fun pin(context:Context,saved:NexusIntegratedResults.Saved)=uri(context,saved,identity(saved,null))

    fun openUri(context:Context,saved:NexusIntegratedResults.Saved)=
        if(saved.mime in setOf("audio/wav","audio/x-wav","audio/flac","audio/x-flac")&&saved.profile in setOf("E05","E06"))pin(context,saved)
        else NexusIntegratedResults.uri(context,saved)

    fun selected(context:Context,requested:Uri):Pair<NexusIntegratedResults.Saved,File>{
        if(requested.encodedQuery==null)return NexusIntegratedResults.resolve(context,requested)
        val raw=requested.buildUpon().clearQuery().build()
        val result=NexusIntegratedResults.resolve(context,raw)
        val expected=pin(context,result.first)
        require(requested==expected){"The retained audio receipt changed. Reopen it from Results."}
        return result
    }

    @JvmStatic fun resolve(context:Context,requested:Uri,restored:String?):Open{
        val (saved)=selected(context,requested)
        val admitted=identity(saved,restored)
        return Open(uri(context,saved,admitted),admitted)
    }
}
