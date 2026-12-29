package com.asterion.nexus

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile
import com.asterion.nexus.NexusDownloadV11Contract.Output

/** B04 publication boundary: source provenance is not reading-edition
 * provenance. Only complete certified English packages reach publication.
 * Derived archive member proofs retain their exact original evidence and
 * actual translated payload separately, so a later append never mistakes
 * translated bytes for an original or redownloads a verified English page. */
internal object NexusDownloadV11EnglishAdmission {
    private val hash=Regex("[0-9a-f]{64}")
    data class SourceProof(val sha256:String,val bytes:Long)
    fun sourceProof(row:JSONObject):SourceProof?{
        val derived=row.optBoolean("englishDerived")
        val sha=row.optString(if(derived)"sourceSha256" else "sha256")
        val bytes=row.optLong(if(derived)"sourceBytes" else "bytes",-1)
        return if(hash.matches(sha)&&bytes>0)SourceProof(sha,bytes)else null
    }
    fun prepare(c:Context,output:Output,sourceSha:String,declaredLanguage:String,dir:File,stop:()->Boolean):
        Pair<Output,String>{
        require(output.module=="Books")
        val suffix=output.name.substringAfterLast('.',"").lowercase(java.util.Locale.ROOT)
        val inputMeta=JSONObject(output.metadata)
        // PDF is not itself a reading-format decision: a precise written
        // or illustrated publisher/owner classification must already exist.
        val pdfFormat=inputMeta.optString("bookFormat").takeIf{it in setOf("written","illustrated")}
        val inputMime=when{
            output.mime=="application/pdf"&&suffix=="pdf"&&pdfFormat!=null&&output.memberIds.size==1->"application/pdf"
            output.mime=="text/plain"&&suffix=="txt"->"text/plain"
            output.mime=="application/epub+zip"||suffix=="epub"->"application/epub+zip"
            output.mime in setOf("application/zip","application/x-cbz","application/vnd.comicbook+zip")||suffix in setOf("zip","cbz")->"application/zip"
            else->throw java.io.IOException("New book acquisition requires a complete English EPUB or illustrated ZIP; source format needs verified conversion")
        }
        val mime=when(inputMime){
            "text/plain"->"application/epub+zip"
            "application/pdf"->if(pdfFormat=="written")"application/epub+zip" else "application/zip"
            else->inputMime
        }
        val pdfMapping=if(pdfFormat=="written")"rendered-written-pdf-pages" else "rendered-pdf-pages"
        require(hash.matches(sourceSha)&&output.file.isFile&&output.file.length()>0)
        // A reclassified source PDF must never reopen the other route's
        // work journal or mistake its certified result for the new route.
        val stage=File(dir,"english-"+sourceSha+(if(inputMime=="application/pdf"&&pdfFormat=="written")"-written" else "")).canonicalFile
        require(stage.parentFile==dir.canonicalFile&&(stage.isDirectory||stage.mkdirs()||stage.isDirectory))
        val certified=when{
            inputMime=="application/pdf"&&pdfFormat=="written"->NexusBookEnglishStaging.prepareWrittenPdf(c,output.file,declaredLanguage,stage,stop)
            inputMime=="application/pdf"->NexusBookEnglishStaging.prepareIllustratedPdf(c,output.file,declaredLanguage,stage,stop)
            else->NexusBookEnglishStaging.prepare(c,output.file,inputMime,declaredLanguage,stage,stop)
        }
        require(certified.sourceSha256==sourceSha&&certified.mime==mime&&certified.file.isFile&&
            certified.bytes==certified.file.length()&&hash.matches(certified.sha256)&&
            (certified.file.canonicalFile==output.file.canonicalFile||certified.file.canonicalFile.toPath().startsWith(stage.toPath())))
        val provenance=certified.provenance
        require(provenance.optString("schema")=="nexus.english-reading-edition/1"&&
            provenance.optBoolean("completeReadingCoverage")&&provenance.optBoolean("independentTechnicalReadiness")&&
            provenance.has("ownerAccepted")&&!provenance.optBoolean("ownerAccepted",true)&&
            provenance.optString("mime")==mime&&provenance.optLong("sourceBytes")==output.file.length()&&
            provenance.optString("language")=="en"&&provenance.optString("sourceSha256")==sourceSha&&
            provenance.optString("outputSha256")==certified.sha256&&provenance.optLong("outputBytes")==certified.bytes&&
            (inputMime!="text/plain"||certified.changed&&provenance.optString("sourceMappingKind")=="decoded-text-sections")&&
            (inputMime!="application/pdf"||certified.changed&&provenance.optString("sourceMappingKind")==pdfMapping&&
                certified.file.canonicalFile!=output.file.canonicalFile&&provenance.optInt("readerUnits")>0))
        if(inputMime=="application/pdf"&&pdfFormat=="written"){
            val pages=provenance.getJSONArray("memberMap")
            require(provenance.optBoolean("pdfWrittenVisualCoverage")&&provenance.optBoolean("pdfWrittenReadingOrderVerified")&&
                pages.length()==provenance.optInt("readerUnits"))
            for(i in 0 until pages.length()){
                val row=pages.getJSONObject(i)
                require(row.optInt("pdfPage")==i+1&&row.optJSONObject("readingEvidence")?.optBoolean("actualReadingCompared")==true&&
                    row.optString("renderedOutputPath").isNotBlank()&&hash.matches(row.optString("renderedOutputSha256"))&&
                    row.optLong("renderedOutputBytes")>0)
            }
        }
        val metadata=JSONObject(output.metadata)
        // Whole PDF provenance is the exact incoming original, not an
        // archive member or a hash of any individual rendered page. Some
        // receiving streams have no preassembled archive roster; preserve
        // their exact single member as well before private source cleanup.
        val rawMembers=metadata.optJSONObject("archiveMembers")?:if(inputMime=="application/pdf")
            JSONObject().put(output.memberIds.single(),JSONObject().put("kind","whole-archive-v1")
                .put("sha256",sourceSha).put("bytes",output.file.length())) else null
        rawMembers?.let{original->
            if(inputMime=="application/pdf"){
                val id=output.memberIds.single();val raw=original.getJSONObject(id)
                require(original.length()==1&&raw.optString("kind")=="whole-archive-v1"&&
                    !raw.optBoolean("englishDerived")&&sourceProof(raw)==SourceProof(sourceSha,output.file.length()))
            }
            metadata.put("sourceArchiveMembers",JSONObject(original.toString()))
            metadata.put("archiveMembers",mappedMembers(original,provenance,certified.file,certified.sha256,certified.bytes,certified.changed))
        }
        metadata.put("englishReading",provenance).put("language","en").put("sourcePackageSha256",sourceSha)
        if(inputMime=="application/pdf")metadata.put("destinationCategory",if(pdfFormat=="written")"books" else "comics")
        val name=output.name.substringBeforeLast('.')+(if(mime=="application/epub+zip")".epub" else ".zip")
        val relative=output.relativePath.substringBeforeLast('/',"").let{if(it.isEmpty())name else "$it/$name"}
        return output.copy(file=certified.file.canonicalFile,name=name,mime=mime,relativePath=relative,metadata=metadata.toString()) to certified.sha256
    }

    /** Retain direct pages and deterministic chapter containers with a
     * per-entry actual English proof; whole-archive reuse has its exact
     * outer receipt. Never leave a stale original CRC/hash after translation. */
    internal fun mappedMembers(original:JSONObject,provenance:JSONObject,english:File,outputSha:String,
                               outputBytes:Long,changed:Boolean):JSONObject{
        val members=provenance.getJSONArray("memberMap")
        val map=(0 until members.length()).map(members::getJSONObject).associateBy{it.getString("sourcePath")}
        require(map.size==members.length())
        val result=JSONObject()
        ZipFile(english).use{zip->
            for(id in original.keys()){
                val row=original.getJSONObject(id)
                val proof=sourceProof(row)?:continue
                val kind=row.optString("kind")
                val actual=JSONObject(row.toString())
                when{
                    kind.isBlank()->{
                        val oldPath=row.getString("path")
                        val translated=map[oldPath]?:continue
                        require(translated.getString("sourceSha256")==row.getString("sha256")&&translated.getLong("sourceBytes")==row.getLong("bytes"))
                        val newPath=translated.getString("outputPath")
                        val bytes=translated.getLong("outputBytes")
                        require(zip.getEntry(newPath)?.let{!it.isDirectory&&it.size==bytes}==true)
                        actual.put("path",newPath).put("sha256",translated.getString("outputSha256")).put("bytes",bytes)
                        if(row.optBoolean("englishDerived")||translated.optBoolean("changed")||row.getString("sha256")!=translated.getString("outputSha256"))
                            actual.put("englishDerived",true).put("sourceSha256",proof.sha256).put("sourceBytes",proof.bytes)
                    }
                    kind in setOf("whole-archive-v1","english-whole-archive-v1")->{
                        if(changed||row.optBoolean("englishDerived"))
                            actual.put("kind","english-whole-archive-v1").put("englishDerived",true)
                                .put("sourceSha256",proof.sha256).put("sourceBytes",proof.bytes)
                                .put("sha256",outputSha).put("bytes",outputBytes)
                    }
                    kind in setOf("chapter-epub-v1","english-chapter-epub-v1")->{
                        val prefix=row.getString("prefix")
                        val prior=row.getJSONArray("entries")
                        val entries=org.json.JSONArray()
                        var transformed=row.optBoolean("englishDerived")||row.optBoolean("retainedVolumeResourceRoster")
                        for(i in 0 until prior.length()){
                            val before=prior.getJSONObject(i);val path=prefix+before.getString("name")
                            val mapped=map[path]?:throw java.io.IOException("English chapter resource mapping is incomplete")
                            val after=mapped.getString("outputPath")
                            require(after.startsWith(prefix)&&after.removePrefix(prefix)==before.getString("name"))
                            val entry=checkNotNull(zip.getEntry(after));require(!entry.isDirectory&&entry.size==mapped.getLong("outputBytes"))
                            entries.put(JSONObject().put("name",before.getString("name")).put("method",entry.method)
                                .put("bytes",entry.size).put("crc",entry.crc).put("sha256",mapped.getString("outputSha256")))
                            transformed=transformed||mapped.optBoolean("changed")||before.optLong("bytes")!=entry.size||before.optLong("crc")!=entry.crc
                        }
                        if(transformed)actual.put("kind","english-chapter-epub-v1").put("englishDerived",true)
                            .put("sourceSha256",proof.sha256).put("sourceBytes",proof.bytes).put("entries",entries)
                            .remove("sha256")
                        if(transformed)actual.remove("bytes")
                    }
                    else->continue
                }
                result.put(id,actual)
            }
        }
        return result
    }
}
