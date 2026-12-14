package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** Exact-input locator only. The actual WAV, native record and current
 * route still have to pass the ordinary signed publication readback. */
internal object NexusSoundArrangementLookup{
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.sound-publication-locator/1"
    fun basis(inputs:JSONObject,project:String?,search:Boolean,limit:Long):String =
        p.digest(JSONObject().put("inputs",inputs).put("project",project.orEmpty())
            .put("search",search).put("maximumWaveBytes",limit))
    private fun file(c:Context,basis:String):AtomicFile{
        require(p.sha.matches(basis))
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-arrangement-publications")
        require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
        val path=File(dir,basis+".signed")
        require(path.canonicalFile==path)
        return AtomicFile(path)
    }
    fun read(c:Context,basis:String):String?{
        val row=NexusPhoneReview.load(file(c,basis))?:return null
        require(row.getString("schema")==SCHEMA&&row.getString("basis")==basis)
        return row.getString("work").also{require(p.sha.matches(it))}
    }
    fun retain(c:Context,basis:String,work:String,signal:CancellationSignal){
        require(p.sha.matches(work))
        signal.throwIfCanceled()
        NexusPhoneReview.save(file(c,basis),JSONObject().put("schema",SCHEMA).put("basis",basis).put("work",work))
    }
}
