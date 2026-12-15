package com.azrael.pixivdumpsync

import java.util.Locale

/** Provider exceptions can contain addresses or private paths. Show only a
 * recognized failure family and, where present, the numeric provider code. */
internal object NexusPublicationIssue {
    private val rejection=Regex("""rejected by terabox \(code (-?[0-9]{1,10})\)""")
    /** This identifies an account-recovery affordance, not permission to
     * retry. Provider cooldowns and effective failures are checked again by
     * the outbox when a verified renewal actually commits. */
    fun needsReconnect(reason:String?):Boolean{
        val text=reason?.lowercase(Locale.ROOT)?:return false
        return listOf("session may have expired","expired or the account","renew terabox","signed in",
            "authorization changed","account changed","login error").any{text.contains(it)}
    }
    fun explain(reason:String):String{
        val text=reason.lowercase(Locale.ROOT)
        val code=rejection.find(text)?.groupValues?.get(1)
        fun has(vararg terms:String)=terms.any{text.contains(it)}
        return when{
            needsReconnect(reason)->
                "Reconnect the original TeraBox account, then retry this request."
            has("insufficient temporary","no space","not enough storage","enospc")->
                "Not enough temporary space on this phone. Free space and retry."
            has("quota","storage full")->"TeraBox reports a storage limit. Check available space on the account."
            has("folder","directory","destination")->"The selected folder could not be verified. Check that it is still available."
            has("occupied","same name","different content","already exists")->"Another file uses this name. Check the destination before retrying."
            has("original unavailable","cannot reopen","missing original","cannot read exact upload source","registered original")->
                "The original is missing or could not be read. Check its Library entry before retrying."
            has("checksum","mismatch","integrity","readback","read-after-write","sha-256","verified the exact","original changed",
                "identity changed","revision changed","remote object changed","not verified","hash evidence")->
                "The saved copy could not be matched to the original. Keep the local copy and check the destination."
            has("timeout","timed out","connection","unknownhost","unable to resolve host","network","route required")->
                "The connection was interrupted. Check the network and retry."
            code!=null->"TeraBox rejected this operation (code "+code+"). Check access before retrying."
            has("did not return json","no explicit provider status","upload id","negotiate")->
                "TeraBox did not confirm the upload request. Wait and retry."
            has("upload chunk","upload part")->"A part of the file could not be sent. Retry saving to continue."
            else->"Saving failed. Check the original and its destination, then retry."
        }
    }
}
