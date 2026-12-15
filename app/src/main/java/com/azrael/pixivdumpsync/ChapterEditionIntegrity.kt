package com.azrael.pixivdumpsync

import android.util.JsonReader
import android.util.JsonToken
import com.asterion.nexus.NexusOriginalStore
import com.asterion.nexus.NexusPhoneBudget
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException
import java.util.zip.ZipFile

/** Only for the CBZ just assembled in this lease's private workspace.
 * External archives continue through ArchiveIntegrity and its own limits.
 * These exact counts, uncompressed extent and manifest digest are measured
 * during assembly, not accepted from an untrusted ZIP header. */
internal object ChapterEditionIntegrity {
    private val hash=Regex("[0-9a-f]{64}")
    private val formats=setOf("png","jpg","webp","gif","avif")
    const val MANIFEST="nexus-comic-manifest.json"

    /** Check remaining storage in windows, not one stat per compressed
     * write. Apply to both app-private cache and the edition destination. */
    fun output(file:File,stop:()->Boolean):OutputStream{
        val root=checkNotNull(file.parentFile)
        fun available():Long{
            if(stop())throw CancellationException("Archive paused")
            return NexusPhoneBudget.spendable(root).coerceAtMost(4L*1024*1024)
        }
        val first=available()
        check(first>0){"Free storage to continue assembling the comic"}
        val destination=FileOutputStream(file).buffered(128*1024)
        return object:OutputStream(){
            private var remaining=first
            private fun reserve(bytes:Int){
                if(remaining<bytes)remaining=available()
                check(remaining>=bytes){"Free storage to continue assembling the comic"}
                remaining-=bytes
            }
            override fun write(value:Int){reserve(1);destination.write(value)}
            override fun write(buffer:ByteArray,offset:Int,length:Int){
                reserve(length)
                destination.write(buffer,offset,length)
            }
            override fun close()=destination.close()
            override fun flush()=destination.flush()
        }
    }

    fun verify(file:File,task:ChapterTask,chapters:List<ChapterLink>,expectedPages:Int,
               expectedBytes:Long,manifestBytes:Long,manifestHash:String,stop:()->Boolean){
        require(expectedPages>0&&expectedBytes>0&&manifestBytes>0&&hash.matches(manifestHash))
        ZipFile(file).use{archive->
            check(archive.size()==Math.addExact(expectedPages,1)){"Comic entry count differs from assembly"}
            val entries=archive.entries()
            val manifest=checkNotNull(archive.getEntry(MANIFEST)){"Comic manifest missing"}
            require(!manifest.isDirectory&&manifest.size==manifestBytes)
            check(archive.getInputStream(manifest).use{
                ChapterPageBinding.copyDigest(it,null,manifestBytes,stop)
            }==manifestHash){"Comic manifest changed during assembly"}
            var count=0
            var remaining=expectedBytes
            JsonReader(archive.getInputStream(manifest).bufferedReader(Charsets.UTF_8)).use{json->
                fun field(name:String){check(json.nextName()==name){"Invalid comic manifest fields"}}
                json.beginObject()
                field("version");check(json.nextInt()==1)
                field("title");check(json.nextString()==task.title)
                field("series_source_id");check(json.nextString()==NexusOriginalStore.sourceKey(task.url))
                field("chapters");json.beginArray()
                for((chapterIndex,chapter) in chapters.withIndex()){
                    if(stop())throw CancellationException("Archive paused")
                    json.beginObject()
                    field("chapter");check(json.nextInt()==chapterIndex+1)
                    field("title");check(json.nextString()==chapter.title)
                    field("source_id");check(json.nextString()==NexusOriginalStore.sourceKey(chapter.url))
                    field("pages");json.beginArray()
                    var pageNumber=0
                    while(json.hasNext()){
                        check(count<expectedPages&&entries.hasMoreElements())
                        ++pageNumber
                        json.beginObject()
                        field("page");check(json.nextInt()==pageNumber)
                        field("entry");val name=json.nextString()
                        val entry=entries.nextElement()
                        require(!entry.isDirectory&&name==entry.name&&'/' !in name&&'\\' !in name&&
                            name.substringAfterLast('.') in formats)
                        field("source_id");require(hash.matches(json.nextString()))
                        field("selection_sha256");require(hash.matches(json.nextString()))
                        field("bytes");val length=json.nextLong()
                        require(length in 1L..remaining&&entry.size==length)
                        field("sha256");val expected=json.nextString()
                        check(hash.matches(expected)&&archive.getInputStream(entry).use{
                            ChapterPageBinding.copyDigest(it,null,length,stop)
                        }==expected){"Comic page did not match its selected original on readback"}
                        json.endObject()
                        remaining-=length
                        ++count
                    }
                    require(pageNumber>0&&(chapter.declaredPages==null||pageNumber==chapter.declaredPages))
                    json.endArray()
                    json.endObject()
                }
                json.endArray()
                field("page_count");check(json.nextInt()==count&&count==expectedPages&&remaining==0L)
                json.endObject()
                check(json.peek()==JsonToken.END_DOCUMENT)
            }
            check(entries.hasMoreElements()&&entries.nextElement().name==MANIFEST&&!entries.hasMoreElements())
        }
    }
}
