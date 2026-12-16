package com.asterion.nexus

import android.content.Context
import android.os.ParcelFileDescriptor
import com.openlocal.office.core.SeekableDocxPreview
import org.json.JSONArray
import org.jsoup.Jsoup
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A large illustration package, no real provider, no translation model. */
object NexusWordFlowFixture {
    fun verify(context:Context){
        val file=File.createTempFile("word-flow-",".docx",context.cacheDir)
        val bytes=byteArrayOf(1,2,3,4,5)
        val w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        val stop=AtomicBoolean()
        fun open(images:Boolean,length:Long=file.length())=SeekableDocxPreview.open(
            ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY),length,images,stop)
        try{
            ZipOutputStream(file.outputStream().buffered()).use{zip->
                fun part(name:String,value:ByteArray){
                    zip.putNextEntry(ZipEntry(name));zip.write(value);zip.closeEntry()
                }
                val rows=buildString{
                    for(i in 1..37){
                        append("""<w:p><w:pPr><w:numPr><w:numId w:val="2"/></w:numPr></w:pPr><w:r><w:t>第${i}章</w:t>""")
                        if(i==1)append("""<w:drawing><a:blip r:embed="r1"/><a:blip r:embed="r2"/></w:drawing>""")
                        append("</w:r></w:p>")
                    }
                    append("<w:tbl><w:tr><w:tc><w:p><w:r><w:t>마지막</w:t></w:r></w:p></w:tc></w:tr></w:tbl>")
                }
                part("word/document.xml","""<w:document xmlns:w="$w"
                    xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                    xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                    <w:body>$rows</w:body></w:document>""".toByteArray())
                part("word/numbering.xml","""<w:numbering xmlns:w="$w">
                    <w:abstractNum w:abstractNumId="7"><w:lvl w:ilvl="0"><w:numFmt w:val="decimal"/></w:lvl></w:abstractNum>
                    <w:num w:numId="2"><w:abstractNumId w:val="7"/></w:num></w:numbering>""".toByteArray())
                part("word/_rels/document.xml.rels","""<Relationships>
                    <Relationship Id="r1" Target="media/a.png"/>
                    <Relationship Id="r2" Target="https://unused.invalid/foo" TargetMode="External"/>
                    </Relationships>""".toByteArray())
                part("word/media/a.png",bytes)
                val chunk=ByteArray(65536)
                val parts=24*16
                val digest=CRC32().apply{repeat(parts){update(chunk)}}
                zip.putNextEntry(ZipEntry("word/media/b.png").apply{
                    method=ZipEntry.STORED;size=chunk.size.toLong()*parts;compressedSize=size;crc=digest.value
                })
                repeat(parts){zip.write(chunk)}
                zip.closeEntry()
            }
            check(file.length()>24L*1024*1024)
            check(runCatching{open(true,file.length()-1).close()}.exceptionOrNull() is IOException)
            val token=open(true).use{reader->
                check(reader.blockCount()==38)
                val last=JSONArray(reader.window(36,36))
                check(last.length()==2&&last.getJSONArray(0).getInt(0)==36)
                check(last.getJSONArray(0).getString(1).contains(">37.</span>"))
                check(last.getJSONArray(1).getString(1).contains("마지막"))
                val markup=JSONArray(reader.window(0,36)).getJSONArray(0).getString(1)
                val image=Jsoup.parseBodyFragment(markup).select("img").single()
                check(!markup.contains("unused.invalid")&&!markup.contains("base64"))
                val path=android.net.Uri.parse(image.attr("src")).encodedPath!!
                check(path.startsWith("/word/")&&reader.response("/word/media/a.png")==null)
                check(checkNotNull(reader.response(path).data).use{it.readBytes()}.contentEquals(bytes))
                check(JSONArray(reader.window(36,36)).toString()==last.toString())
                path
            }
            open(false).use{index->
                check(index.blockCount()==38&&index.response(token)==null)
                check(!index.window(0,36).contains("<img"))
                stop.set(true)
                check(runCatching{index.window(36,36)}.exceptionOrNull() is IOException)
            }
            stop.set(false)
            RandomAccessFile(file,"rw").use{it.seek(30);it.write('X'.code)}
            check(runCatching{open(false).close()}.exceptionOrNull() is IOException)
        }finally{file.delete()}
    }
}
