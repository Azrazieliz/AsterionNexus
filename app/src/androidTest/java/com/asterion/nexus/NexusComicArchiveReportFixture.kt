package com.asterion.nexus

import android.content.Context
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Checks selection of a late review receipt without loading every page object. */
object NexusComicArchiveReportFixture {
    fun verify(context:Context){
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
}
