package com.asterion.nexus

import android.content.Context
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PushbackInputStream
import java.io.InterruptedIOException
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.LegacyOfficeReader
import org.json.JSONObject

/**
 * Reuse ordinary passive reader grammars. Only structural observations and
 * digests are retained; no readable document content or persistent originals.
 * A declared plain-text extension is not evidence of its genre or semantics.
 */
internal object NexusLegacyContainerObservation {
    val extensions=setOf("doc","xls","rtf","csv","txt","md","cbr","cb7")

    fun inspect(c:Context,account:String,pin:FgCloudRevision.Selection,extension:String,stop:()->Boolean):JSONObject {
        require(extension in extensions&&pin.size>0&&pin.md5!=null)
        val uri=FgTeraboxDocumentsProvider.uriForAccountSelection(account,pin)
        val input=c.contentResolver.openInputStream(uri)?:error("Original document is unavailable")
        return VerifiedInput(input,pin.size,stop).use{source->
            val facts=JSONObject().put("container",extension)
            when(extension){
                "doc","xls","cbr","cb7"->{
                    withExactFile(c,source,pin){file,proof->
                        when(extension){
                            "doc","xls"->{
                                LegacyOfficeReader.project(file,extension){_->source.active()}
                                facts.put("legacyModelCompleted",true)
                            }
                            else->{
                                // Existing archive decoder only inventories
                                // the complete safe member roster. It does not
                                // extract a single payload or claim to decode
                                // image bytes, identify characters or prove
                                // that the enclosed pages form a comic.
                                NexusArchiveSession.openPaged(c,file,{stop()}).use{archive->
                                    val format=archive.plan.format
                                    check(if(extension=="cb7")format=="7z" else format in setOf("rar4","rar4-native","rar5","rar")){
                                        "Actual archive format differs from its extension"
                                    }
                                    var namedImages=0L
                                    for(member in archive.plan.files){
                                        source.active()
                                        if(member.length>0&&NexusRarBook.imageMime(member.originalPath)!=null)
                                            namedImages=Math.addExact(namedImages,1L)
                                    }
                                    check(namedImages>0){"No supported image-named archive members"}
                                    facts.put("archiveRosterVerified",true).put("archiveFormat",format)
                                        .put("archiveFileCount",archive.plan.files.size)
                                        .put("archiveImageNamedMembers",namedImages)
                                        .put("archiveImagePixelsVerified",false)
                                }
                            }
                        }
                        source.active()
                        facts.put("observedOriginalSha256",proof)
                    }
                }
                "rtf"->{
                    // The existing parser verifies balanced root/group,
                    // control/encoding syntax through EOF and ignores active
                    // embedded objects. The decoded text is not retained.
                    var chars=0L
                    NexusRtfTextStream.project(source){text->
                        source.active();chars=Math.addExact(chars,text.length.toLong())
                    }
                    facts.put("passiveRtfCompleted",true).put("decodedUtf16Units",chars)
                }
                "csv"->{
                    // The ordinary strict streaming CSV parser owns its
                    // disposable paged projection. No second grammar and no
                    // archive-sized in-memory cell list are introduced here.
                    NexusSpreadsheetStream.csv(c,source,pin.size).use{table->
                        source.active();facts.put("csvProjectionCompleted",table.count()>0)
                    }
                    check(facts.optBoolean("csvProjectionCompleted"))
                }
                else->{
                    val probed=plainText(source)
                    facts.put("completePlainTextDecode",true).put("decodedUtf16Units",probed.first)
                        .put("textEncoding",probed.second).put("declaredMarkupNotEvaluated",extension=="md")
                }
            }
            val proof=if(facts.has("observedOriginalSha256"))facts.getString("observedOriginalSha256")
                else source.finish(checkNotNull(pin.md5))
            source.active()
            facts.put("observedOriginalSha256",proof).put("fullOriginalMd5Verified",true)
                .put("legacyDocumentStructureObserved",true)
        }
    }
    private fun withExactFile(c:Context,source:VerifiedInput,pin:FgCloudRevision.Selection,inspect:(File,String)->Unit){
        NexusSpreadsheetStream.Scratch(c,"automation-legacy-document").use{scratch->
            check(NexusPhoneBudget.spendable(scratch.directory)>=pin.size){"Not enough temporary inspection space"}
            val file=File(scratch.directory,"legacy-original")
            try{
                FileOutputStream(file).use{out->
                    val buffer=ByteArray(65536)
                    var since=1L shl 20
                    var copied=0L
                    while(true){
                        source.active();val n=source.read(buffer)
                        if(n<0)break
                        if(since>=(1L shl 20)){
                            check(NexusPhoneBudget.spendable(scratch.directory)>=minOf(1L shl 20,pin.size-copied)){
                                "Temporary inspection storage exhausted"
                            }
                            since=0
                        }
                        out.write(buffer,0,n);since+=n.toLong();copied=Math.addExact(copied,n.toLong())
                    }
                    out.fd.sync()
                }
                val proof=source.finish(checkNotNull(pin.md5))
                check(file.length()==pin.size){"Temporary source extent changed"}
                inspect(file,proof)
            }finally{
                if(file.exists())check(file.delete()){"Temporary original cleanup incomplete"}
            }
        }
    }
    private fun plainText(source:VerifiedInput):Pair<Long,String>{
        val prefix=PushbackInputStream(source,3)
        val first=ByteArray(3)
        var length=0
        while(length<first.size){
            val n=prefix.read(first,length,first.size-length)
            if(n<0)break
            length+=n
        }
        var offset=0
        var charset=Charsets.UTF_8
        fun unsigned(i:Int)=first[i].toInt() and 255
        if(length>=3&&unsigned(0)==239&&unsigned(1)==187&&unsigned(2)==191)offset=3
        else if(length>=2&&unsigned(0)==255&&unsigned(1)==254){offset=2;charset=Charsets.UTF_16LE}
        else if(length>=2&&unsigned(0)==254&&unsigned(1)==255){offset=2;charset=Charsets.UTF_16BE}
        prefix.unread(first,offset,length-offset)
        // Consume the complete selected stream; accept strict decoded text,
        // not binary zero/control data merely carrying a named extension.
        val decoder=charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val reader=InputStreamReader(prefix,decoder)
        val buffer=CharArray(8192)
        var count=0L
        while(true){
            source.active()
            val n=reader.read(buffer)
            if(n<0)break
            check(n>0){"Text decoder made no progress"}
            for(i in 0 until n){
                val ch=buffer[i]
                check(!ch.isISOControl()||ch in "\r\n\t\u000c"){"Binary control data is not a plain document"}
            }
            count=Math.addExact(count,n.toLong())
        }
        return count to charset.name()
    }
    internal class VerifiedInput(input:InputStream,private val expected:Long,private val stop:()->Boolean):FilterInputStream(input){
        private val md5=MessageDigest.getInstance("MD5")
        private val sha=MessageDigest.getInstance("SHA-256")
        private var bytes=0L
        private var ended=false
        private var complete:String?=null
        fun active(){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Legacy document inspection paused")}
        private fun counted(n:Int){
            bytes=Math.addExact(bytes,n.toLong())
            check(bytes<=expected){"Source exceeds selected extent"}
        }
        override fun read():Int{
            active();val b=super.read()
            if(b<0)ended=true else {counted(1);md5.update(b.toByte());sha.update(b.toByte())}
            return b
        }
        override fun read(buffer:ByteArray,off:Int,len:Int):Int{
            active()
            if(len==0)return 0
            val n=super.read(buffer,off,len)
            if(n<0)ended=true else {
                check(n>0){"Selected document stream stalled"}
                counted(n);md5.update(buffer,off,n);sha.update(buffer,off,n)
            }
            return n
        }
        override fun skip(count:Long):Long{
            val buffer=ByteArray(8192);var remaining=count
            while(remaining>0){
                val n=read(buffer,0,minOf(remaining,buffer.size.toLong()).toInt())
                if(n<0)break
                remaining-=n
            }
            return count-remaining
        }
        override fun markSupported()=false
        override fun reset(){throw java.io.IOException("Verified source stream cannot reset")}
        fun finish(wanted:String):String{
            active()
            complete?.let{return it}
            check(ended&&bytes==expected){"Incomplete selected document"}
            fun hex(value:ByteArray)=value.joinToString(""){"%02x".format(it.toInt() and 255)}
            check(hex(md5.digest()).equals(wanted,true)){"Selected document checksum changed"}
            val value=hex(sha.digest());complete=value;return value
        }
    }
}
