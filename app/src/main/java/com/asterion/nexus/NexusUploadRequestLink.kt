package com.asterion.nexus

import com.azrael.pixivdumpsync.NduCloudQueue

/** A display locator, not a serialized request or permission. The board
 * follows ordinary progress but never crosses a pause/cancel, replacement,
 * reapproval or destination change. All commands re-read the visible row. */
internal class NexusUploadRequestLink private constructor(
    val ledger:Long,private val revision:Long,private val subject:String
){
    fun marker()="v1:"+ledger+":"+revision+":"+subject

    fun matches(row:NduCloudQueue.NexusPublication,browser:String?):Boolean=
        ledger==row.ledgerId&&row.revision>=revision&&subject==capture(row,browser)?.subject

    companion object{
        fun capture(row:NduCloudQueue.NexusPublication,browser:String?):NexusUploadRequestLink?{
            val destination=row.destination?:return null
            if(row.ledgerId<=0L||row.revision<0L||row.authorityGeneration<=0L||
                browser.isNullOrBlank()||row.scope.isBlank()||row.uri.isBlank()||
                row.name.isBlank()||destination.isBlank()||(row.folderId?:0L)<=0L||
                !row.obligationKey.startsWith("phone-upload:")||row.obligationKey=="phone-upload:")return null
            val fields=listOf(row.ledgerId.toString(),row.authorityGeneration.toString(),row.oneOffEpoch.toString(),
                browser,row.scope,row.obligationKey,row.uri,row.name,row.folderId.toString(),destination,
                row.editionLocation?.toString().orEmpty())
            val subject=NexusCorpusProtocol.digest(buildString{
                append("nexus-phone-upload-display:1|")
                fields.forEach{append(it.length).append(':').append(it)}
            })
            return NexusUploadRequestLink(row.ledgerId,row.revision,subject)
        }

        fun read(marker:String):NexusUploadRequestLink?{
            if(marker.length !in 71..107)return null
            val parts=marker.split(':')
            if(parts.size!=4||parts[0]!="v1"||!NexusCorpusProtocol.sha.matches(parts[3]))return null
            val id=parts[1].toLongOrNull()?.takeIf{it>0L}?:return null
            val revision=parts[2].toLongOrNull()?.takeIf{it>=0L}?:return null
            return NexusUploadRequestLink(id,revision,parts[3]).takeIf{it.marker()==marker}
        }
    }
}
