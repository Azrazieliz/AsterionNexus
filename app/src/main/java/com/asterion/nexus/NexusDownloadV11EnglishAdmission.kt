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
            pdfFormat=="written"&&output.memberIds.size==1&&NexusDownloadV11WrittenProse.matches(output.name,output.mime)->output.mime
            output.mime=="application/epub+zip"||suffix=="epub"->"application/epub+zip"
            output.mime in setOf("application/zip","application/x-cbz","application/vnd.comicbook+zip")||suffix in setOf("zip","cbz")->"application/zip"
            else->throw java.io.IOException("New book acquisition requires a complete English EPUB or illustrated ZIP; source format needs verified conversion")
        }
        val standalone=inputMime in NexusDownloadV11WrittenProse.mimes
        val mime=when(inputMime){
            "text/plain",in NexusDownloadV11WrittenProse.mimes->"application/epub+zip"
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
            standalone->NexusBookEnglishStaging.prepareStandaloneProse(c,output.file,inputMime,declaredLanguage,stage,stop)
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
        if(provenance.optBoolean("languageNeutralReading")){
            require(mime=="application/zip"&&NexusBookEnglishStaging.visualNeutralReading(provenance.getJSONObject("englishLanguageAuthority"),
                provenance.optJSONArray("memberMap"),provenance.optInt("readerUnits")))
        }
        // A source whose language was unclassified at discovery can reveal
        // itself to be English during exact reader verification. That is
        // not proof of original-title coverage. Keep the exact private
        // stage and make subsequent ordinary discovery actively seek the
        // reciprocal original inventory instead of publishing it as complete.
        if(inputMeta.optString("bookPublisherOriginAudit")=="source-language-unresolved"&&!provenance.optBoolean("languageNeutralReading")&&
            inputMeta.optJSONObject("englishSourceVariant")==null&&!NexusDownloadV11BookOrigin.originalEnglish(inputMeta)){
            val languages=provenance.optJSONArray("actualSourceLanguages")?.let{a->
                (0 until a.length()).map{a.optString(it)}.filter(String::isNotBlank).toSet()
            }.orEmpty()
            if(languages==setOf("en")&&com.azrael.galleryflow.GalleryListing.retainable(inputMeta.optString("workUrl"))){
                NexusDownloadV11BookOrigin.noteEnglishObservation(c,inputMeta,sourceSha,output.file.length())
                throw java.io.IOException("Actual English reading source still requires its original publisher inventory")
            }
        }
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
        if(standalone){
            val projection=provenance.getJSONObject("standaloneSourceProjection")
            require(certified.changed&&certified.file.canonicalFile!=output.file.canonicalFile&&
                provenance.optString("sourceMappingKind")=="standalone-prose-projection"&&provenance.optInt("readerUnits")>0&&
                projection.optString("sourceProjectionSchema")=="nexus.standalone-prose/1"&&projection.optString("sourceMime")==inputMime&&
                projection.optString("sourceFormat")==NexusDownloadV11WrittenProse.format(inputMime)&&
                projection.optString("exactOuterSourceSha256")==sourceSha&&projection.optLong("exactOuterSourceBytes")==output.file.length()&&
                projection.optBoolean("readingMarkupPreserved")&&projection.has("ownerAccepted")&&!projection.optBoolean("ownerAccepted",true)&&
                hash.matches(projection.optString("sourceProjectionSha256"))&&projection.optLong("sourceProjectionBytes")>0L)
            verifyStandaloneMapping(c,projection,provenance,certified.file,stop)
        }
        val metadata=JSONObject(output.metadata)
        // Whole document provenance is the exact incoming original, not
        // a hash of any generated reading member or rendered page. Some
        // receiving streams have no preassembled archive roster; preserve
        // their exact single member as well before private source cleanup.
        val rawMembers=metadata.optJSONObject("archiveMembers")?:if(inputMime=="application/pdf"||standalone)
            JSONObject().put(output.memberIds.single(),JSONObject().put("kind","whole-archive-v1")
                .put("sha256",sourceSha).put("bytes",output.file.length())) else null
        rawMembers?.let{original->
            if(inputMime=="application/pdf"||standalone){
                val id=output.memberIds.single();val raw=original.getJSONObject(id)
                require(original.length()==1&&raw.optString("kind")=="whole-archive-v1"&&
                    !raw.optBoolean("englishDerived")&&sourceProof(raw)==SourceProof(sourceSha,output.file.length()))
            }
            metadata.put("sourceArchiveMembers",JSONObject(original.toString()))
            metadata.put("archiveMembers",mappedMembers(c,original,provenance,certified.file,certified.sha256,certified.bytes,certified.changed,stop))
        }
        metadata.put("englishReading",provenance).put("language","en").put("sourcePackageSha256",sourceSha)
        if(inputMime=="application/pdf"||standalone)metadata.put("destinationCategory",if(pdfFormat=="written")"books" else "comics")
        val name=output.name.substringBeforeLast('.')+(if(mime=="application/epub+zip")".epub" else ".zip")
        val relative=output.relativePath.substringBeforeLast('/',"").let{if(it.isEmpty())name else "$it/$name"}
        return output.copy(file=certified.file.canonicalFile,name=name,mime=mime,relativePath=relative,metadata=metadata.toString()) to certified.sha256
    }

    private data class ReadingEntry(val size:Long,val method:Int,val crc:Long)
    /** New exact indexes use the same paged archive roster as translation;
     * no giant map or ZipFile central-directory list is materialized. Legacy
     * inline certificates (including PDF/comic) retain their old semantics. */
    private fun <T> withMapping(c:Context?,provenance:JSONObject,english:File,stop:()->Boolean,
                                use:(find:(String)->JSONObject?,count:Int,entry:(String)->ReadingEntry?)->T):T{
        if(provenance.has("memberMapIndex")){
            val context=requireNotNull(c){"Indexed English proof needs its authenticated application storage context"}
            NexusEnglishMemberProofs.open(context,provenance,stop).use{index->
                NexusZipExtraction.openPaged(context,english){stop()}.use{archive->
                    require(archive.roster.fileCount()==index.count)
                    return use(index::find,index.count){path->
                        archive.roster.find(path)?.let{ReadingEntry(it.length(),it.method(),it.crc())}
                    }
                }
            }
        }
        val members=provenance.getJSONArray("memberMap")
        val map=(0 until members.length()).map(members::getJSONObject).associateBy{it.getString("sourcePath")}
        require(map.size==members.length())
        ZipFile(english).use{archive->
            return use(map::get,map.size){path->
                archive.getEntry(path)?.takeUnless{it.isDirectory}?.let{ReadingEntry(it.size,it.method,it.crc)}
            }
        }
    }

    /** The generated canonical source EPUB's intermediate member hashes
     * are not the raw document hashes. Each actual reading member must
     * independently correspond to its certified final reading member. */
    internal fun verifyStandaloneMapping(c:Context?,projection:JSONObject,provenance:JSONObject,english:File,stop:()->Boolean){
        val generated=projection.getJSONArray("generatedSourceMembers")
        require(generated.length()>0)
        val seen=hashSetOf<String>();val outputs=hashSetOf<String>()
        withMapping(c,provenance,english,stop){find,_,entry->
            for(i in 0 until generated.length()){
                if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("English source mapping paused")
                val source=generated.getJSONObject(i);val path=source.getString("path")
                val row=find(path)?:throw java.io.IOException("A generated reading member lacks exact English provenance")
                val target=row.getString("outputPath")
                require(seen.add(path)&&outputs.add(target)&&hash.matches(source.getString("sha256"))&&source.getLong("bytes")>0L&&
                    row.getString("sourceSha256")==source.getString("sha256")&&row.getLong("sourceBytes")==source.getLong("bytes")&&
                    hash.matches(row.getString("outputSha256"))&&entry(target)?.size==row.getLong("outputBytes"))
            }
        }
        require("EPUB/reading.xhtml" in seen)
    }

    /** Retain direct pages and deterministic chapter containers with a
     * per-entry actual English proof; whole-archive reuse has its exact
     * outer receipt. Never leave a stale original CRC/hash after translation. */
    internal fun mappedMembers(c:Context?,original:JSONObject,provenance:JSONObject,english:File,outputSha:String,
                               outputBytes:Long,changed:Boolean,stop:()->Boolean):JSONObject{
        val result=JSONObject()
        withMapping(c,provenance,english,stop){find,_,entryFor->
            for(id in original.keys()){
                if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("English publication mapping paused")
                val row=original.getJSONObject(id)
                val proof=sourceProof(row)?:continue
                val kind=row.optString("kind")
                val actual=JSONObject(row.toString())
                when{
                    kind.isBlank()->{
                        val oldPath=row.getString("path")
                        val translated=find(oldPath)?:continue
                        require(translated.getString("sourceSha256")==row.getString("sha256")&&translated.getLong("sourceBytes")==row.getLong("bytes"))
                        val newPath=translated.getString("outputPath")
                        val bytes=translated.getLong("outputBytes")
                        require(entryFor(newPath)?.size==bytes)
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
                            if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("English chapter mapping paused")
                            val before=prior.getJSONObject(i);val path=prefix+before.getString("name")
                            val mapped=find(path)?:throw java.io.IOException("English chapter resource mapping is incomplete")
                            val after=mapped.getString("outputPath")
                            require(after.startsWith(prefix)&&after.removePrefix(prefix)==before.getString("name"))
                            val entry=checkNotNull(entryFor(after));require(entry.size==mapped.getLong("outputBytes"))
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
