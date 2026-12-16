package com.asterion.nexus

import android.content.Context
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Checks selection of a late review receipt without loading every page object. */
object NexusComicArchiveReportFixture {
    fun verify(context:Context){
        descriptorCustody(context)
        release(context)
        val zip=File.createTempFile("comic-proof-", ".zip",context.cacheDir)
        val hash="1".repeat(64)
        try{
            fun write(duplicate:Boolean) {
                ZipOutputStream(zip.outputStream()).use{out->
                    out.putNextEntry(ZipEntry("nexus-review.json"))
                    fun put(s:String)=out.write(s.toByteArray())
                    put("""{"status":"visual_review_required","source":"$hash","revision":"r","receipt_format":2,"page_count":3002,"pages":[""")
                    for(i in 0..3001){
                        if(i!=0)put(",")
                        val page=if(i==3001 && duplicate)3000 else i
                        put("""{"page":$page,"width":200,"height":300,"page_sha256":"$hash","receipt_sha256":"$hash"}""")
                    }
                    put("""],"unresolved":2,"replaced_bubbles":0}""")
                    out.closeEntry()
                }
            }
            write(false)
            var selected:NexusComicArchiveReport.Page?=null
            ZipFile(zip).use{file->
                val summary=checkNotNull(NexusComicArchiveReport.read(file,{false}){row->if(row.number==3001)selected=row})
                check(summary.replaced==0&&summary.unresolved==2&&selected?.width==200)
                check(runCatching{NexusComicArchiveReport.read(file,{true})}.isFailure)
            }
            write(true)
            ZipFile(zip).use{file->check(runCatching{NexusComicArchiveReport.read(file,{false})}.isFailure)}
        }finally{zip.delete()}
    }

    private fun descriptorCustody(context:Context){
        val first=File.createTempFile("review-bound-",".bin",context.cacheDir)
        val replacement=File.createTempFile("review-new-",".bin",context.cacheDir)
        try{
            first.writeBytes(byteArrayOf(1,2,3))
            replacement.writeBytes(byteArrayOf(1,2,3))
            val input=first.inputStream()
            val before=NexusComicReviewFiles.Stamp(android.system.Os.fstat(input.fd))
            input.use{
                check(before.current(input,first))
                check(!before.current(input,replacement))
                check(!before.copy(changedNs=before.changedNs+1L).current(input,first))
                android.system.Os.rename(replacement.path,first.path)
                check(!before.current(input,first))
            }
            check(!before.current(input,first))
        }finally{first.delete();replacement.delete()}
    }

    /** Exercise the real projector without a provider, global Registry,
     * owner decisions or a model. Hidden fields must not cross the cut. */
    private fun release(context:Context){
        val raw=File.createTempFile("comic-review-", ".cbz",context.cacheDir)
        val clean=File.createTempFile("comic-release-", ".cbz",context.cacheDir)
        try{
            val text="PRIVATE_DRAFT_DIALOGUE"
            val bitmap=android.graphics.Bitmap.createBitmap(1,1,android.graphics.Bitmap.Config.ARGB_8888)
            val image=java.io.ByteArrayOutputStream().use{out->
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out));out.toByteArray()
            }
            bitmap.recycle()
            val sha=NexusTranslationCheckpoint.sha(image.inputStream()){false}
            val secret="""{"original":"$text"}""".toByteArray()
            val receipt=NexusTranslationCheckpoint.sha(secret.inputStream()){false}
            val source="2".repeat(64)
            val expected=NexusComicArchiveReport.Summary(source,"rev",1,1,0)
            val sequence=NexusComicAcceptance.Sequence().apply{add(0,receipt)}.finish()
            fun draft(hash:String){
                ZipOutputStream(raw.outputStream()).use{zip->
                    zip.setComment(text)
                    zip.putNextEntry(ZipEntry("00001.png").apply{
                        method=ZipEntry.STORED;size=image.size.toLong();compressedSize=size
                        crc=java.util.zip.CRC32().apply{update(image)}.value;comment=text
                    })
                    zip.write(image);zip.closeEntry()
                    zip.putNextEntry(ZipEntry("nexus-review/pages/00001.json"))
                    zip.write(secret);zip.closeEntry()
                    zip.putNextEntry(ZipEntry("nexus-review.json"))
                    zip.write("""{"status":"visual_review_required","source":"$source","revision":"rev",
                      "receipt_format":2,"page_count":1,"pages":[{"page":0,"width":1,"height":1,
                      "page_sha256":"$hash","receipt_sha256":"$receipt"}],"unresolved":0,"replaced_bubbles":1}""".toByteArray())
                    zip.closeEntry()
                }
            }
            draft(sha)
            ZipFile(raw).use{input->
                val proof=clean.outputStream().use{NexusComicRelease.project(input,expected,sequence,it){false}}
                check(proof.bytes==clean.length() && proof.sha==NexusTranslationCheckpoint.sha(clean.inputStream()){false})
                check(NexusComicRelease.project(input,expected,sequence,null){false}==proof)
                check(text !in String(clean.readBytes(),Charsets.ISO_8859_1))
                ZipFile(clean).use{out->
                    NexusComicRelease.readback(input,out,expected){false}
                    check(out.getEntry("nexus-review.json")==null && out.getEntry("nexus-review/pages/00001.json")==null)
                    out.getInputStream(out.getEntry("00001.png")).use{check(it.readBytes().contentEquals(image))}
                }
                check(runCatching{NexusComicRelease.project(input,expected,source,null){false}}.isFailure)
                check(runCatching{NexusComicRelease.project(input,expected.copy(unresolved=1),sequence,null){false}}.isFailure)
                check(runCatching{NexusComicRelease.project(input,expected,sequence,null){true}}.isFailure)
            }
            draft("0".repeat(64))
            ZipFile(raw).use{input->
                check(runCatching{NexusComicRelease.project(input,expected,sequence,null){false}}.isFailure)
            }
        }finally{raw.delete();clean.delete()}
    }
}
