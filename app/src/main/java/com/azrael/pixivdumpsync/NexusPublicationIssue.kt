package com.azrael.pixivdumpsync

import java.util.Locale

/** Provider exceptions can contain addresses or private paths. Show only a
 * recognized failure family and, where present, the numeric provider code. */
internal object NexusPublicationIssue {
    private val rejection=Regex("""rejected by terabox \(code (-?[0-9]{1,10})\)""")
    private val sessionFailure=Regex("""(?:File metadata|Upload part|Finalize upload|Precreate|Check directory) rejected by TeraBox \(code (?:-6|-9|2)\)""")
    private val metadataFailure=Regex("""TeraBox (?:directory listing|file metadata|login) error code (?:-6|-9|2) \(session may have expired\)""")
    private val rejectedSession=Regex("""TeraBox session rejected \(code (?:-6|-9|2)\)""")
    private const val RENEW="Renew TeraBox access for this destination"
    private const val MAPPING="Download destination: mapping required"
    private const val AUTH_HINT="Review TeraBox sign-in"
    private const val SOURCE="Waiting for source authorization"
    private enum class Issue(val message:String){
        SPACE("Not enough temporary space on this phone. Free space and retry."),
        QUOTA("TeraBox reports a storage limit. Check available space on the account."),
        OCCUPIED("Another file uses this name. Choose a different name or folder to send a separate copy."),
        FOLDER("The selected folder could not be verified. Check that it is still available."),
        ORIGINAL("The original is missing or could not be read. Check its Library entry before retrying."),
        PROOF("The saved copy could not be matched to the original. Keep the local copy and check the destination."),
        NETWORK("The connection was interrupted. Check the network and retry."),
        NEGOTIATION("TeraBox did not confirm the upload request. Wait and retry."),
        BOOTSTRAP("TeraBox accepted the account but did not make uploads available. Try saving again later."),
        PART("A part of the file could not be sent. Retry saving to continue."),
        OTHER("Saving failed. Check the original and its destination, then retry.")
    }
    /** This identifies an account-recovery affordance, not permission to
     * retry. Provider cooldowns and effective failures are checked again by
     * the outbox when a verified renewal actually commits. */
    fun needsReconnect(reason:String?):Boolean{
        if(reason==AUTH_HINT||reason!=null&&(sessionFailure.matches(reason)||rejectedSession.matches(reason)))return true
        val text=reason?.lowercase(Locale.ROOT)?:return false
        return listOf("session may have expired","expired or the account","renew terabox","signed in",
            "authorization changed","account changed","login error").any{text.contains(it)}
    }
    /** Account renewal is independent of cooldown or per-file approval. */
    fun mayReconnectPublication(boundAccount:Boolean,storedState:String,reason:String?):Boolean=
        boundAccount&&(storedState=="PENDING"||storedState=="VERIFY_PENDING")&&needsReconnect(reason)

    /** The durable outbox and cleanup ledger need a failure family, never
     * exception text containing a document URI, private path or signed URL.
     * Only the known account failures use the resettable renewal marker. */
    fun storable(reason:String):String{
        if(NduCloudQueue.reviewRequired(reason))return reason
        if(reason==SOURCE)return SOURCE
        if(reason.startsWith("Download destination:"))return MAPPING
        if(reason==RENEW||reason.startsWith("NDUS is expired or the account is not signed in on ")||
            sessionFailure.matches(reason)||metadataFailure.matches(reason)||rejectedSession.matches(reason))return RENEW
        if(needsReconnect(reason))return AUTH_HINT
        if(Issue.values().any{it.message==reason})return reason
        val text=reason.lowercase(Locale.ROOT)
        val code=rejection.find(text)?.groupValues?.get(1)
        if(code!=null)return "Operation rejected by TeraBox (code "+code+")"
        fun has(vararg terms:String)=terms.any{text.contains(it)}
        return when{
            has("insufficient temporary","no space","not enough storage","enospc")->Issue.SPACE
            has("quota","storage full")->Issue.QUOTA
            has("occupied","occupies","same name","different content","already exists",
                "existing cloud path is not the selected original")->Issue.OCCUPIED
            has("original unavailable","cannot reopen","missing original","cannot read exact upload source",
                "selected phone original is no longer available","reopen the selected local original")->Issue.ORIGINAL
            has("checksum","mismatch","integrity","readback","read-after-write","sha-256","verified the exact","original changed",
                "identity changed","revision changed","remote object changed","not verified","hash evidence",
                "hash proof","remote hash","bytes differ","bytes no longer match")->Issue.PROOF
            has("timeout","timed out","connection","unknownhost","unable to resolve host","network","route required")->Issue.NETWORK
            has("folder","directory","destination")->Issue.FOLDER
            has("accepted account access but its upload session is unavailable")->Issue.BOOTSTRAP
            has("did not return json","no explicit provider status","upload id","negotiate","cloud path observation")->Issue.NEGOTIATION
            has("upload chunk","upload part")->Issue.PART
            else->Issue.OTHER
        }.message
    }
    fun explain(reason:String):String{
        return when(val safe=storable(reason)){
            RENEW,AUTH_HINT->"Waiting for storage access. The original destination is retained."
            MAPPING->"Choose an existing TeraBox folder for this category."
            SOURCE->"This source is paused or no longer authorized."
            NduCloudQueue.EDITION_HOLD->"Check the selected Library original, finished MP4 or approved Translation edition. Raw drafts stay local."
            NduCloudQueue.PHONE_NAME_HOLD->"A different file uses this name. Nothing was overwritten. Retry only after moving that file, or start a separate upload with a new name."
            else->rejection.find(safe.lowercase(Locale.ROOT))?.let{
                "TeraBox rejected this operation (code "+it.groupValues[1]+"). Check access before retrying."
            }?:safe
        }
    }
}
