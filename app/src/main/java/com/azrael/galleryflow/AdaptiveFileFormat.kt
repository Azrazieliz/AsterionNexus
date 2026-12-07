package com.azrael.galleryflow

import java.io.File
import java.io.RandomAccessFile
import java.net.URI
import java.util.Locale
import java.util.zip.ZipFile

/** Typed specialist originals. A ZIP signature alone cannot establish
 * whether a file is a book, comic, game or other package. */
internal enum class AdaptiveFileFormat(val extension:String,val mime:String,val area:String,val category:String) {
    PDF("pdf","application/pdf","BOOKS","books"),
    EPUB("epub","application/epub+zip","BOOKS","books"),
    CBZ("cbz","application/vnd.comicbook+zip","COMICS","comics"),
    APK("apk","application/vnd.android.package-archive","GAMES","games"),
    GLB("glb","model/gltf-binary","ASSETS","assets"),
    MP3("mp3","audio/mpeg","AUDIO","audio"),
    FLAC("flac","audio/flac","AUDIO","audio"),
    WAV("wav","audio/wav","AUDIO","audio"),
    OGG("ogg","audio/ogg","AUDIO","audio");

    private fun ascii(bytes:ByteArray,offset:Int,value:String):Boolean =
        offset>=0&&bytes.size>=offset+value.length&&
            value.indices.all{(bytes[offset+it].toInt() and 255)==value[it].code}
    private fun first(bytes:ByteArray,vararg values:Int):Boolean =
        bytes.size>=values.size&&values.indices.all{(bytes[it].toInt() and 255)==values[it]}
    private fun littleInt(bytes:ByteArray,offset:Int):Long =
        (0..3).fold(0L){n,i->n or ((bytes[offset+i].toLong() and 255L) shl (i*8))}

    fun matchesPrefix(bytes:ByteArray):Boolean=when(this){
        PDF->ascii(bytes,0,"%PDF-")
        EPUB,CBZ,APK->first(bytes,0x50,0x4b,0x03,0x04)
        GLB->bytes.size>=20&&ascii(bytes,0,"glTF")&&littleInt(bytes,4)==2L&&
            littleInt(bytes,8)>=20L&&ascii(bytes,16,"JSON")
        MP3->ascii(bytes,0,"ID3")||bytes.size>=4&&first(bytes,255)&&
            (bytes[1].toInt() and 0xe0)==0xe0&&(bytes[1].toInt() and 0x06)!=0
        FLAC->ascii(bytes,0,"fLaC")
        WAV->ascii(bytes,0,"RIFF")&&ascii(bytes,8,"WAVE")
        OGG->ascii(bytes,0,"OggS")
    }

    /** Validate the complete staged container. Never unpack arbitrary
     * packages into the owner's library. */
    fun verifyFile(file:File){
        val bytes=file.inputStream().use{it.readNBytes(64)}
        check(file.length()>=64&&matchesPrefix(bytes)){"Selected original does not match "+extension.uppercase(Locale.ROOT)}
        when(this){
            EPUB,CBZ,APK->ZipFile(file).use{archive->
                when(this){
                    EPUB->{
                        val mimeEntry=archive.getEntry("mimetype")?:error("EPUB mimetype missing")
                        check(mimeEntry.size==20L&&archive.getInputStream(mimeEntry).use{
                            String(it.readNBytes(21),Charsets.US_ASCII)=="application/epub+zip"
                        }&&archive.getEntry("META-INF/container.xml")!=null){"Invalid EPUB container"}
                    }
                    CBZ->check(archive.getEntry("mimetype")==null&&
                        archive.getEntry("AndroidManifest.xml")==null&&archive.entries().asSequence().any{
                            !it.isDirectory&&it.name.substringAfterLast('.',"").lowercase(Locale.ROOT) in
                                setOf("png","jpg","jpeg","webp","gif","avif")
                        }){"Comic archive contains no image pages"}
                    APK->check(archive.getEntry("AndroidManifest.xml")?.size?.let{it>0}==true){"APK manifest missing"}
                    else->error("Unsupported ZIP subtype")
                }
            }
            PDF->RandomAccessFile(file,"r").use{input->
                val length=minOf(4096L,input.length()).toInt()
                val tail=ByteArray(length)
                input.seek(input.length()-length);input.readFully(tail)
                check(String(tail,Charsets.ISO_8859_1).trimEnd().endsWith("%%EOF")){"PDF trailer missing"}
            }
            GLB->RandomAccessFile(file,"r").use{input->
                check(littleInt(bytes,8)==input.length()){"GLB declared length mismatch"}
                var offset=12L
                var firstChunk=true
                while(offset<input.length()){
                    check(input.length()-offset>=8){"Incomplete GLB chunk"}
                    input.seek(offset)
                    val header=ByteArray(8);input.readFully(header)
                    val length=littleInt(header,0)
                    check(length>0&&length%4==0L&&length<=input.length()-offset-8){"Invalid GLB chunk length"}
                    if(firstChunk)check(ascii(header,4,"JSON")){"GLB JSON chunk missing"}
                    firstChunk=false;offset+=8+length
                }
                check(!firstChunk&&offset==input.length()){"Incomplete GLB"}
            }
            MP3,FLAC,WAV,OGG->{
                if(this==WAV)check(littleInt(bytes,4)+8==file.length()){"WAV declared length mismatch"}
                val info=android.media.MediaMetadataRetriever()
                try{
                    info.setDataSource(file.path)
                    check((info.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()?:0)>0&&
                        info.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)=="yes"&&
                        info.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)!="yes"){"Original has no audio-only track"}
                }finally{info.release()}
            }
        }
    }

    companion object {
        fun fromMime(raw:String?):AdaptiveFileFormat?{
            val mime=raw.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
            return entries.firstOrNull{it.mime==mime}?:when(mime){
                "application/x-cbz"->CBZ
                "audio/x-wav","audio/wave"->WAV
                "audio/x-flac"->FLAC
                else->null
            }
        }
        fun fromName(name:String?):AdaptiveFileFormat?{
            val ext=name.orEmpty().substringBefore('?').substringBefore('#').substringAfterLast('.',"").lowercase(Locale.ROOT)
            return entries.firstOrNull{it.extension==ext}
        }
        fun fromUrl(url:String):AdaptiveFileFormat?=runCatching{fromName(URI(url).path)}.getOrNull()
        fun evidenceFormat(expected:AdaptiveFileFormat?,headerMime:String?,name:String?,prefix:ByteArray):AdaptiveFileFormat?{
            val declared=listOfNotNull(expected,fromMime(headerMime),fromName(name)).distinct()
            if(declared.size>1)return null
            val selected=declared.singleOrNull()?:entries.filter{
                it !in setOf(EPUB,CBZ,APK)&&it.matchesPrefix(prefix)
            }.singleOrNull()?:return null
            return selected.takeIf{it.matchesPrefix(prefix)}
        }
        val areas:Set<String> get()=entries.map{it.area}.toSet()
    }
}
