package com.asterion.nexus

import java.io.File
import java.util.Locale
import java.util.zip.ZipFile
import org.jsoup.Jsoup

/** Exact standalone input types for the B04 written conversion only. An
 * HTML catalogue/chapter URL is never itself a downloadable book merely
 * because of its extension. Actual complete reading verification remains
 * the independent private English-stage producer's responsibility. */
internal object NexusDownloadV11WrittenProse {
    const val DOCX="application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    const val ODT="application/vnd.oasis.opendocument.text"
    val mimes=setOf("text/html","application/xhtml+xml",DOCX,ODT)
    val extensions=setOf("html","htm","xhtml","docx","odt")
    fun fromName(name:String)=when(name.substringAfterLast('.',"").lowercase(Locale.ROOT)){
        "html","htm"->"text/html";"xhtml"->"application/xhtml+xml";"docx"->DOCX;"odt"->ODT;else->null
    }
    fun extension(mime:String)=when(mime){"text/html"->"html";"application/xhtml+xml"->"xhtml";DOCX->"docx";ODT->"odt";else->null}
    fun format(mime:String)=when(mime){"text/html","application/xhtml+xml"->"standalone-html";DOCX->"docx-rich-reader-projection";ODT->"odt-native-reader-projection";else->null}
    fun matches(name:String,mime:String)=mime in mimes&&fromName(name)==mime
    fun declaredMime(name:String,locatorName:String,hint:String?):String?{
        val typed=hint?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        val named=fromName(name);val located=fromName(locatorName)
        if(named!=null&&located!=null&&named!=located)return null
        if(typed in mimes&&listOfNotNull(named,located).any{it!=typed})return null
        if(typed in mimes)return typed
        if(!typed.isNullOrBlank()&&typed!="application/octet-stream")return null
        return named?:located
    }
    fun acceptsResponse(mime:String,actual:String?):Boolean{
        val response=actual.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        return response in setOf(mime,"application/octet-stream")||mime in setOf(DOCX,ODT)&&response=="application/zip"
    }
    /** Structural transport preflight only. No raw file is published as
     * English or accepted as a full reading result on this basis. */
    fun verify(file:File,mime:String,stop:()->Boolean){
        require(file.isFile&&file.length()>0&&mime in mimes)
        if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Written source paused")
        if(mime==DOCX||mime==ODT){
            // Exact subtype, not a generic ZIP signature or disguised page.
            ZipFile(file).use{archive->
                val required=if(mime==DOCX)listOf("[Content_Types].xml","_rels/.rels","word/document.xml")else listOf("mimetype","content.xml")
                require(required.all{archive.getEntry(it)?.let{entry->!entry.isDirectory&&entry.size>0L}==true}){"Selected written package subtype is incomplete"}
                if(mime==ODT)require(archive.getInputStream(archive.getEntry("mimetype")).use{String(it.readNBytes(128),Charsets.US_ASCII)}==ODT){"Wrong ODT subtype"}
            }
        }else{
            // The converter performs complete strict decoding, dependency
            // checks and reading coverage. Reject common HTTP-200 access
            // shells before work starts, using the ordinary challenge gate.
            val prefix=file.inputStream().use{it.readNBytes(64*1024)}
            val doc=Jsoup.parse(prefix.inputStream(),null,"")
            val title=doc.title().trim().lowercase(Locale.ROOT)
            val body=doc.body().text().trim().lowercase(Locale.ROOT)
            val errors=setOf("access denied","forbidden","unauthorized","not found","service unavailable","too many requests")
            require(!com.asterion.videoflow.WebDiscovery.accessChallenge(doc)&&title !in errors&&body !in errors&&
                doc.select("form,input[type=password],meta[http-equiv=refresh]").isEmpty()){"Selected written document returned an access page"}
        }
        if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Written source paused")
    }
}
