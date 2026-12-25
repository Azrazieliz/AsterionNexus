package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject

/** Reuse the target owner's signing document after initial construction.
 * E09 is never opened to edit or observe a retained Knowledge file. */
internal object NexusKnowledgeEvolution {
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-knowledge-evolution-keys-v1",Context.MODE_PRIVATE)
    fun key(c:Context,ns:String):Uri?=prefs(c).getString(ns,null)?.let(Uri::parse)?.takeIf{NexusRetainedRead.has(c,it)}
    fun rememberSigner(c:Context,row:JSONObject,uri:Uri){
        require(NexusKnowledgeFiles.binding(row).profile in setOf("K01","K02","K03","K04","K05","K06"))
        NexusRetainedRead.retain(c,uri)
        check(prefs(c).edit().putString(row.getString("namespace"),uri.toString()).commit())
    }
    fun describe(c:Context,row:JSONObject,s:CancellationSignal)=NexusKnowledgeFiles.directEvolution(c,row,
        JSONObject().put("operation","describe"),null,s)
    fun apply(c:Context,row:JSONObject,request:JSONObject,s:CancellationSignal)=
        NexusKnowledgeFiles.directEvolution(c,row,request,
            checkNotNull(key(c,row.getString("namespace"))){"Connect this Knowledge owner's signing document"},s)
    fun learn(c:Context,row:JSONObject,law:String,observation:JSONObject,evidence:String,s:CancellationSignal)=
        apply(c,row,JSONObject().put("operation","learn").put("law",law).put("observations",observation)
            .put("evidence",org.json.JSONArray().put(evidence)),s)
}
