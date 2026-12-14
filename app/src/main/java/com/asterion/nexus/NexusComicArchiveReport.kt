package com.asterion.nexus

import android.util.AtomicFile
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.*
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipFile

/** Existing format 2, but one retained page proof at a time, including
 * final readback and review. Legacy embedded reports remain readable. */
internal object NexusComicArchiveReport {
    private const val LIMIT=32L*1024*1024
    private val digest=Regex("[0-9a-f]{64}")
    data class Page(val number:Int,val width:Int,val height:Int,val image:String,val receipt:String)
    data class Summary(val source:String,val revision:String,val count:Int,val replaced:Int,val unresolved:Int)

    private fun active(stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Comic review paused")
    }

    /** Return the uncompressed page/receipt bytes for storage admission. */
    fun write(file:File,source:String,revision:String,count:Int,stop:()->Boolean,
              proof:(Int)->org.json.JSONObject?):Long {
        require(count>0&&count*2L+1<=250000&&digest.matches(source)&&revision.isNotBlank())
        val work=checkNotNull(file.parentFile)
        require(NexusPhoneBudget.spendable(work)>=minOf(LIMIT,count*320L+65536L)){"No room for the page index"}
        val target=AtomicFile(file)
        val stream=target.startWrite()
        try{
            val writer=JsonWriter(BufferedWriter(OutputStreamWriter(stream,Charsets.UTF_8)))
            writer.beginObject().name("status").value("visual_review_required")
                .name("source").value(source).name("revision").value(revision)
                .name("receipt_format").value(2L).name("page_count").value(count.toLong())
                .name("pages").beginArray()
            var changed=0L;var unknown=0L;var bytes=0L
            for(i in 0 until count){
                active(stop)
                val page=proof(i)?:throw NexusTranslationCheckpoint.Invalid(i,"Missing verified lettering page")
                val png=File(work,"comic-"+i+".png")
                val receipt=File(work,"comic-"+i+".json")
                val sha=receipt.inputStream().use{NexusTranslationCheckpoint.sha(it,stop)}
                writer.beginObject().name("page").value(i.toLong())
                    .name("width").value(page.getLong("width")).name("height").value(page.getLong("height"))
                    .name("page_sha256").value(page.getString("sha256")).name("receipt_sha256").value(sha).endObject()
                changed+=page.getJSONArray("replaced").length()
                unknown+=page.getJSONArray("unresolved").length()
                bytes=Math.addExact(bytes,Math.addExact(png.length(),receipt.length()))
                check(stream.channel.position()<=LIMIT){"Page index exceeds reader allowance"}
            }
            writer.endArray().name("replaced_bubbles").value(changed).name("unresolved").value(unknown)
                .endObject().flush()
            check(stream.channel.position() in 1..LIMIT)
            active(stop)
            target.finishWrite(stream)
            return bytes
        }catch(e:Throwable){target.failWrite(stream);throw e}
    }

    private fun parsePage(reader:JsonReader,index:Int):Page? {
        var number=-1;var width=0;var height=0
        var image="";var receipt=""
        val fields=hashSetOf<String>()
        reader.beginObject()
        while(reader.hasNext()){
            val key=reader.nextName()
            require(fields.add(key)){"Ambiguous page evidence"}
            when(key){
                "page"->number=reader.nextInt()
                "width"->width=reader.nextInt()
                "height"->height=reader.nextInt()
                "page_sha256"->image=reader.nextString()
                "receipt_sha256"->receipt=reader.nextString()
                else->reader.skipValue()
            }
        }
        reader.endObject()
        if(image.isEmpty()&&receipt.isEmpty())return null // earlier embedded receipt
        require(number==index&&width>0&&height>0&&digest.matches(image)&&digest.matches(receipt))
        return Page(number,width,height,image,receipt)
    }

    fun read(zip:ZipFile,stop:()->Boolean,visit:(Page)->Unit={}):Summary? {
        val entry=zip.getEntry("nexus-review.json")?:throw IOException("Missing comic review index")
        require(entry.size in 1..LIMIT)
        val bounded=object:FilterInputStream(zip.getInputStream(entry)) {
            var bytes=0L
            override fun read():Int {
                val byte=super.read()
                if(byte>=0)check(++bytes<=entry.size)
                return byte
            }
            override fun read(b:ByteArray,off:Int,len:Int):Int {
                val n=super.read(b,off,len)
                if(n>0){bytes+=n;check(bytes<=entry.size)}
                return n
            }
        }
        JsonReader(InputStreamReader(bounded,Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT))).use { reader->
            var source="";var revision="";var status=""
            var count=-1;var format=0;var changed=-1;var unresolved=-1
            var rows=0;var receipts=0
            val fields=hashSetOf<String>()
            reader.beginObject()
            while(reader.hasNext()){
                active(stop)
                val key=reader.nextName()
                require(fields.add(key)){"Ambiguous comic review index"}
                when(key){
                    "status"->status=reader.nextString()
                    "source"->source=reader.nextString()
                    "revision"->revision=reader.nextString()
                    "receipt_format"->format=reader.nextInt()
                    "page_count"->count=reader.nextInt()
                    "replaced_bubbles"->changed=reader.nextInt()
                    "unresolved"->unresolved=reader.nextInt()
                    "pages"->{
                        reader.beginArray()
                        while(reader.hasNext()){
                            active(stop)
                            require(rows*2L+3<=250000)
                            val page=parsePage(reader,rows++)
                            if(page!=null){visit(page);receipts++}
                        }
                        reader.endArray()
                    }
                    else->reader.skipValue()
                }
            }
            reader.endObject()
            check(reader.peek()==JsonToken.END_DOCUMENT&&bounded.bytes==entry.size)
            if(format in 0..1&&receipts==0)return null
            require(format==2&&count>0&&count==rows&&rows==receipts&&changed>=0&&unresolved>=0&&
                status=="visual_review_required"&&digest.matches(source)&&revision.isNotBlank()){"Incomplete comic review index"}
            return Summary(source,revision,count,changed,unresolved)
        }
    }
}
