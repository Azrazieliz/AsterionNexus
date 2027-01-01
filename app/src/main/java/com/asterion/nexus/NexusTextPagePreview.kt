package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.text.Html
import com.openlocal.office.core.*
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/** The normal Reader's native text projection, rendered as a document page.
 * Do not substitute generic cover artwork or scrape search-match snippets. */
internal object NexusTextPagePreview{
    private class AbsentText:IOException()
    fun supports(name:String)=FgTextPagePreview.supported(name)
    fun supports(name:String,mime:String)=supports(name)||NexusSpreadsheet.xls(mime,name)
    private fun indexed(c:Context,item:NexusRegistry.Item?,cloud:NexusRegistry.RemoteLocation?):String?{
        if(item==null)return null
        val registry=NexusRegistry(c)
        val current=registry.findLocation(item.locationId,item.sha256)?:return null
        if(current.accountKey!=item.accountKey||current.sourceKind!=item.sourceKind||current.length!=item.length)return null
        val location=if(cloud!=null){
            val actual=registry.exactVerifiedCloudLocation(current)?:return null
            if(actual.account!=cloud.account||actual.fsId!=cloud.fsId||actual.path!=cloud.path||actual.md5!=cloud.md5||actual.length!=cloud.length||actual.sha256!=cloud.sha256)return null
            item.locationId
        }else{
            if(!registry.localPresent(current)||current.sourceKind=="cloud-verified")return null
            0L
        }
        val index=NexusBookIndex(c)
        // The ordinary private document index binds its native projection to
        // this exact selected location/account/extent. Reuse an issued
        // first logical page instead of parsing another large original.
        val projected=index.completedDocumentPages(current)
        if(projected>0)return index.completedDocumentPage(current,projected,0)
        // A binary ebook or XML FictionBook must never inherit an older
        // generic text/plain preview just because the provider MIME was weak.
        if(NexusOfficeDocuments.kind(current.mime,current.displayName) in setOf("mobi","fb2"))return null
        if(current.mime.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document",true))
            return index.completedWordPreview(current,FgTextPagePreview.PAGE_CHARS)
        if(!current.mime.equals("text/plain",true))return null
        val count=index.completedPlainPages(item.sha256,location)
        if(count==0)return null
        return index.completedPlainPage(item.sha256,location,count,0)
    }
    fun extract(c:Context,uri:Uri,name:String,mime:String,length:Long,item:NexusRegistry.Item?=null,remote:NexusRegistry.RemoteLocation?=null,expectedMd5:String?=null,stream:(()->InputStream)?=null):Bitmap?{
        if(!supports(name,mime))return null
        val resolved=NexusFileOpen.resolveMime(mime,name)
        val kind=when{
            NexusSpreadsheet.ods(resolved,name)->"ods"
            resolved=="text/csv"||name.endsWith(".csv",true)->"csv"
            resolved==NexusSpreadsheet.XLSX||name.endsWith(".xlsx",true)->"xlsx"
            NexusSpreadsheet.xls(resolved,name)->"xls"
            else->NexusOfficeDocuments.kind(resolved,name)
        }
        // Stored text-index postings (including old BIFF TSV) are not
        // spreadsheet cover art. Draw the same actual grid as the Reader.
        if(kind !in setOf("xls","xlsx","csv","ods"))indexed(c,item,remote)?.let{return FgTextPagePreview.render(it)}
        if(length==0L)return null
        fun input():InputStream=stream?.invoke()?:c.contentResolver.openInputStream(uri)?:throw IOException("Selected document unavailable")
        fun verifyDigest(digest:ByteArray){
            if(expectedMd5!=null&&digest.joinToString(""){"%02x".format(it.toInt() and 255)}!=expectedMd5)
                throw IOException("Complete document checksum differs")
        }
        val page=when{
            kind in setOf("txt","md")->FgTextPagePreview.firstText(input())
            kind=="fb2"->{
                val digest=java.security.MessageDigest.getInstance("MD5")
                val selected=java.security.DigestInputStream(input(),digest)
                try{
                    NexusOfficeTextStream.raw(c,{selected},length,item?.sha256,"fb2").use{
                        verifyDigest(digest.digest())
                        return FgTextPagePreview.render(it.page(0),it.firstSourceText())
                    }
                }finally{selected.close()}
            }
            kind=="mobi"->{
                NexusOfficeTextStream.mobiReader(c,{input()},length,item?.sha256,expectedMd5).use{
                    return FgTextPagePreview.render(it.page(0),it.firstSourceText())
                }
            }
            kind in setOf("html","htm","xhtml","rtf")->{
                // A selected cloud stream is enclosed by independent exact
                // revision checks in prepareCloud. Local immutable Library
                // entries use their whole SHA before any durable preview.
                NexusOfficeTextStream.previewRaw({input()},length,item?.sha256,expectedMd5,
                    expectedMd5!=null&&stream!=null,kind)
            }
            kind=="doc"->{
                // The ordinary file-backed POI reader handles genuine legacy
                // OLE documents according to actual stream and heap admission.
                // Avoid the old whole-document byte-array preview ceiling.
                val digest=java.security.MessageDigest.getInstance("MD5")
                val selected=java.security.DigestInputStream(input(),digest)
                try{
                    NexusOfficeTextStream.legacy(c,{selected},length,item?.sha256,kind).use{
                        verifyDigest(digest.digest())
                        it.page(0)
                    }
                }finally{selected.close()}
            }
            kind=="csv"->{
                val digest=java.security.MessageDigest.getInstance("MD5")
                val selected=java.security.DigestInputStream(input(),digest)
                NexusSpreadsheetStream.csv(c,selected,length).use{
                    verifyDigest(digest.digest())
                    return it.firstPreview()
                }
            }
            kind=="xls"->NexusSpreadsheetStream.xls(c,{input()},length,item?.sha256,expectedMd5).use{return it.firstPreview()}
            kind=="xlsx"->NexusSpreadsheetStream.workbook(c,c.contentResolver.openFileDescriptor(uri,"r"),length){input()}.use{return it.firstPreview()}
            kind=="ods"->{
                try{
                    NexusOdsGrid.open(c,c.contentResolver.openFileDescriptor(uri,"r"),length){input()}.use{return it.firstPreview()}
                }catch(_:NexusOdsGrid.UnsupportedLayout){
                    NexusOfficeTextStream.open(c,c.contentResolver.openFileDescriptor(uri,"r"),length,{input()},"ods").use{
                        val first=it.firstSourceText()
                        return if(first<0)null else FgTextPagePreview.render(it.page(0),first)
                    }
                }
            }
            NexusOfficeTextStream.supported(kind)->{
                NexusOfficeTextStream.open(c,c.contentResolver.openFileDescriptor(uri,"r"),length,{input()},kind).use{
                    val first=it.firstSourceText()
                    return if(first<0)null else FgTextPagePreview.render(it.page(0),first)
                }
            }
            kind=="docx"->{
                val scratch=NexusSpreadsheetStream.Scratch(c,"word-preview-sessions")
                var handed=false
                try{
                    val original=NexusSpreadsheetStream.seekableArchive(scratch,c.contentResolver.openFileDescriptor(uri,"r"),length){input()}
                    handed=true
                    PagedDocxPreview.open(original.descriptor(),original.expected(),scratch.directory,scratch,AtomicBoolean()).use{word->
                        val blocks=org.json.JSONArray(word.window(0,RichDocxPreview.BLOCKS_PER_PAGE))
                        val text=StringBuilder()
                        for(i in 0 until blocks.length()){
                            text.append(Html.fromHtml(blocks.getJSONArray(i).getString(1),Html.FROM_HTML_MODE_COMPACT)).append('\n')
                            if(text.length>=FgTextPagePreview.PAGE_CHARS)break
                        }
                        text.toString().replace("\uFFFC","")
                    }
                }finally{if(!handed)scratch.close()}
            }
            else->{
                // Only legacy complete byte-array parsers need this actual
                // measured heap admission. Never preview a truncated RTF/HTML.
                val r=Runtime.getRuntime()
                val room=(r.maxMemory()-(r.totalMemory()-r.freeMemory()))/12
                if(length<=0||length>minOf(room,Int.MAX_VALUE.toLong()))throw IOException("Legacy document parser workspace unavailable")
                val bytes=input().use{src->
                    val raw=src.readNBytes(length.toInt())
                    if(raw.size.toLong()!=length||src.read()!=-1)throw IOException("Document extent changed")
                    raw
                }
                verifyDigest(java.security.MessageDigest.getInstance("MD5").digest(bytes))
                NexusOfficeDocuments.text(bytes,mime,name)
            }
        }
        return FgTextPagePreview.render(page)
    }
    fun prepareCloud(c:Context,client:FgTeraboxClient,path:String,name:String,size:Long,modified:Long,id:String,md5:String?):Bitmap?{
        val scope=client.metadataScope();client.requireScope(scope)
        val checksum=md5?.takeIf{it.matches(Regex("[0-9a-f]{32}"))}?:throw IOException("Document source checksum unavailable")
        val selection=FgCloudRevision.Selection(path,id.toLong(),size,modified,checksum)
        val key=FgDerivedPreviewCache.cloudPreparedIdentity(scope,path,id,size,modified,FgTextPagePreview.KIND,checksum)
        val uri=FgTeraboxDocumentsProvider.uriForAccountSelection(scope,selection)
        return try{
            FgDerivedPreviewCache.load(c,key){
                client.requireScope(scope);selection.requireDetails(client.selectedFileMetadata(path))
                val registry=NexusRegistry(c)
                val item=registry.findSourceIdentity("cloud-verified",scope,"terabox:$scope:$id")
                val remote=item?.let{registry.exactVerifiedCloudLocation(it)}?.takeIf{it.account==scope&&it.path==path&&it.fsId==selection.objectId&&it.length==size&&it.md5==checksum}
                val page=extract(c,uri,name,FgTeraboxClient.mime(name),size,item?.takeIf{remote!=null},remote,checksum){
                    try{client.openRangeStream(path,0,size,selection)}catch(_:FgCloudRevision.IncompleteInitialRange){client.openCompleteVerificationStream(path,selection)}
                }
                try{
                    client.requireScope(scope);selection.requireDetails(client.selectedFileMetadata(path))
                    if(page==null)throw AbsentText()
                    FgDerivedPreviewCache.Produced(page,true)
                }catch(e:Exception){page?.recycle();throw e}
            }
        }catch(_:AbsentText){null}
    }
}
