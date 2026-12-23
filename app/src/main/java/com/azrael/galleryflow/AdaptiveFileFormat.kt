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
    GLTF("gltf","model/gltf+json","ASSETS","assets"),
    BLEND("blend","application/x-blender","ASSETS","assets"),
    FBX("fbx","application/vnd.autodesk.fbx","ASSETS","assets"),
    OBJ("obj","model/obj","ASSETS","assets"),
    STL("stl","model/stl","ASSETS","assets"),
    UNITY_PACKAGE("unitypackage","application/vnd.unity","ASSETS","assets"),
    MP3("mp3","audio/mpeg","AUDIO","audio"),
    FLAC("flac","audio/flac","AUDIO","audio"),
    WAV("wav","audio/wav","AUDIO","audio"),
    OGG("ogg","audio/ogg","AUDIO","audio"),
    OPUS("opus","audio/opus","AUDIO","audio"),
    M4A("m4a","audio/mp4","AUDIO","audio");

    private fun ascii(bytes:ByteArray,offset:Int,value:String):Boolean =
        offset>=0&&bytes.size>=offset+value.length&&
            value.indices.all{(bytes[offset+it].toInt() and 255)==value[it].code}
    private fun first(bytes:ByteArray,vararg values:Int):Boolean =
        bytes.size>=values.size&&values.indices.all{(bytes[it].toInt() and 255)==values[it]}
    private fun littleInt(bytes:ByteArray,offset:Int):Long =
        (0..3).fold(0L){n,i->n or ((bytes[offset+i].toLong() and 255L) shl (i*8))}

    private fun textPrefix(bytes:ByteArray)=String(bytes,Charsets.UTF_8)
        .trimStart('\uFEFF',' ','\r','\n','\t')
    private fun opusHeader(bytes:ByteArray):Boolean =
        bytes.size>=28&&ascii(bytes,0,"OggS")&&
            ascii(bytes,27+(bytes[26].toInt() and 255),"OpusHead")

    fun matchesPrefix(bytes:ByteArray):Boolean=when(this){
        PDF->ascii(bytes,0,"%PDF-")
        EPUB,CBZ,APK->first(bytes,0x50,0x4b,0x03,0x04)
        GLB->bytes.size>=20&&ascii(bytes,0,"glTF")&&littleInt(bytes,4)==2L&&
            littleInt(bytes,8)>=20L&&ascii(bytes,16,"JSON")
        GLTF->textPrefix(bytes).startsWith("{")
        BLEND->bytes.size>=12&&ascii(bytes,0,"BLENDER")&&
            bytes[7].toInt().toChar() in setOf('_','-')&&
            bytes[8].toInt().toChar() in setOf('v','V')&&
            (9..11).all{bytes[it].toInt().toChar() in '0'..'9'}
        FBX->bytes.size>=27&&ascii(bytes,0,"Kaydara FBX Binary  ")&&
            bytes[20].toInt()==0&&bytes[21].toInt()==26&&bytes[22].toInt()==0
        OBJ->textPrefix(bytes).lineSequence().any{it.trimStart().matches(Regex("""v\s+[-+0-9.eE]+\s+[-+0-9.eE]+\s+[-+0-9.eE]+(?:\s+.*)?"""))}
        STL->textPrefix(bytes).startsWith("solid ",true)||
            bytes.size>=84&&littleInt(bytes,80) in 1L..100_000_000L
        UNITY_PACKAGE->UnityPackageOriginal.matchesPrefix(bytes)
        MP3->ascii(bytes,0,"ID3")||bytes.size>=4&&first(bytes,255)&&
            (bytes[1].toInt() and 0xe0)==0xe0&&(bytes[1].toInt() and 0x06)!=0
        FLAC->ascii(bytes,0,"fLaC")
        WAV->ascii(bytes,0,"RIFF")&&ascii(bytes,8,"WAVE")
        OGG->ascii(bytes,0,"OggS")
        OPUS->opusHeader(bytes)
        M4A->bytes.size>=12&&ascii(bytes,4,"ftyp")
    }

    /** Validate the complete staged container. Never unpack arbitrary
     * packages into the owner's library. */
    fun verifyFile(file:File){
        val bytes=file.inputStream().use{it.readNBytes(192*1024)}
        check(file.length()>=32&&matchesPrefix(bytes)){"Selected original does not match "+extension.uppercase(Locale.ROOT)}
        if(this==EPUB||this==CBZ){
            // Central-directory structure alone is insufficient: use the
            // existing streaming CRC and required-member verification.
            file.inputStream().use{com.azrael.pixivdumpsync.ArchiveIntegrity.inspect(
                it,if(this==EPUB)"EPUB" else "ZIP",stop={Thread.currentThread().isInterrupted})}
        }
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
            GLTF->verifyGltf(file)
            BLEND->verifyBlend(file,bytes)
            FBX->verifyBinaryFbx(file,bytes)
            OBJ->verifyObj(file)
            STL->verifyStl(file,bytes)
            UNITY_PACKAGE->UnityPackageOriginal.verify(file)
            MP3,FLAC,WAV,OGG,OPUS,M4A->{
                if(this==WAV)check(littleInt(bytes,4)+8==file.length()){"WAV declared length mismatch"}
                val info=android.media.MediaMetadataRetriever()
                try{
                    // Passing a descriptor also works for the OS-owned
                    // private staging file; no media-service path guessing.
                    file.inputStream().use{info.setDataSource(it.fd)}
                    check((info.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()?:0)>0&&
                        info.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)=="yes"&&
                        info.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)!="yes"){"Original has no audio-only track"}
                }finally{info.release()}
            }
        }
    }

    /** Parse actual Blender block boundaries through the ENDB record.
     * Compressed Blender containers need their own decompressor and are
     * deliberately not admitted from a gzip/zstd signature alone. */
    private fun verifyBlend(file:File,header:ByteArray){
        val width=if(header[7].toInt().toChar()=='_')20 else 24
        val order=if(header[8].toInt().toChar()=='v')java.nio.ByteOrder.LITTLE_ENDIAN
            else java.nio.ByteOrder.BIG_ENDIAN
        RandomAccessFile(file,"r").use{input->
            var offset=12L
            var dataBlocks=0
            while(offset<input.length()){
                check(input.length()-offset>=width){"Truncated Blender block"}
                input.seek(offset)
                val block=ByteArray(width);input.readFully(block)
                val size=java.nio.ByteBuffer.wrap(block).order(order).getInt(4).toLong() and 0xffffffffL
                val end=offset+width+size
                check(end<=input.length()){"Blender block exceeds file length"}
                if(ascii(block,0,"ENDB")){
                    check(size==0L&&end==input.length()&&dataBlocks>0){"Invalid Blender end block"}
                    return
                }
                dataBlocks++;offset=end
            }
            error("Blender end block missing")
        }
    }

    /** Binary FBX top-level node offsets and the terminating null record
     * must be consistent with the complete original. No model import or
     * script execution occurs during receipt validation. */
    private fun verifyBinaryFbx(file:File,header:ByteArray){
        val version=littleInt(header,23)
        check(version in 6000L..9999L){"Unsupported binary FBX version"}
        val wide=version>=7500
        val width=if(wide)25 else 13
        RandomAccessFile(file,"r").use{input->
            var offset=27L
            var nodes=0
            while(offset<input.length()){
                check(input.length()-offset>=width){"Truncated FBX node"}
                input.seek(offset)
                val record=ByteArray(width);input.readFully(record)
                if(record.all{it.toInt()==0}){
                    check(nodes>0&&input.length()-offset-width>=16){"Incomplete FBX footer"}
                    return
                }
                val data=java.nio.ByteBuffer.wrap(record).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                val end=if(wide)data.getLong(0) else littleInt(record,0)
                val propertyCount=if(wide)data.getLong(8) else littleInt(record,4)
                val propertySize=if(wide)data.getLong(16) else littleInt(record,8)
                val nameSize=record.last().toInt() and 255
                check(nameSize>0&&propertyCount>=0&&propertySize>=0&&
                    end>offset+width&&end<=input.length()&&
                    nameSize<=end-offset-width&&propertySize<=end-offset-width-nameSize){"Invalid FBX node boundary"}
                nodes++;offset=end
            }
            error("FBX terminating record missing")
        }
    }

    private fun verifyGltf(file:File){
        // A manifest with external buffers is not a complete standalone
        // asset. Require the publisher's packaged variant for those cases.
        check(file.length()<=32L*1024*1024){"GLTF manifest exceeds standalone inspection limit"}
        val tokenizer=org.json.JSONTokener(file.readText(Charsets.UTF_8).trimStart('\uFEFF'))
        val root=tokenizer.nextValue() as? org.json.JSONObject?:error("Invalid GLTF JSON")
        check(tokenizer.nextClean()=='\u0000'&&root.optJSONObject("asset")?.optString("version")=="2.0"){
            "Invalid GLTF asset version or trailing content"
        }
        check(listOf("scenes","meshes","nodes","animations","materials").any{
            (root.optJSONArray(it)?.length()?:0)>0
        }){"GLTF contains no asset records"}
        for(name in listOf("buffers","images")){
            val records=root.optJSONArray(name)?:continue
            for(i in 0 until records.length()){
                val row=records.getJSONObject(i)
                val uri=row.optString("uri")
                check(uri.startsWith("data:",true)||(name=="images"&&uri.isBlank()&&row.has("bufferView"))){
                    "GLTF requires external dependencies; select the complete asset package"
                }
            }
        }
    }

    private fun verifyObj(file:File){
        var vertices=0L
        var primitives=0L
        fun finite(token:String)=token.toDoubleOrNull()?.isFinite()==true
        file.bufferedReader(Charsets.UTF_8).useLines{lines->
            for(raw in lines){
                val line=raw.substringBefore('#').trim()
                if(line.isEmpty())continue
                val parts=line.split(Regex("\\s+"))
                when(parts.first()){
                    "v"->{check(parts.size>=4&&parts.drop(1).all(::finite)){"Invalid OBJ vertex"};vertices++}
                    "vn","vt","vp"->check(parts.size>=2&&parts.drop(1).all(::finite)){"Invalid OBJ vector"}
                    "f","l","p"->{
                        val minimum=when(parts.first()){"f"->4;"l"->3;else->2}
                        check(parts.size>=minimum&&parts.drop(1).all{
                            val index=it.substringBefore('/').toLongOrNull()?:0L
                            index!=0L&&index<=vertices&&index>=-vertices
                        }){"Invalid OBJ primitive index"}
                        primitives++
                    }
                    "o","g","s","usemtl","mtllib","bevel","c_interp","d_interp"->Unit
                    else->error("Unsupported or invalid OBJ record")
                }
            }
        }
        check(vertices>0&&primitives>0){"OBJ contains no geometry"}
    }

    private fun verifyStl(file:File,bytes:ByteArray){
        // Binary STL may begin with "solid", so use its exact length first.
        if(bytes.size>=84){
            val triangles=littleInt(bytes,80)
            if(triangles>0&&84L+50L*triangles==file.length())return
        }
        var state=0
        var triangles=0L
        var vertices=0
        fun vector(parts:List<String>,start:Int)=parts.size==start+3&&
            parts.drop(start).all{it.toDoubleOrNull()?.isFinite()==true}
        file.bufferedReader(Charsets.US_ASCII).useLines{lines->
            for(raw in lines){
                val text=raw.trim()
                if(text.isEmpty())continue
                val parts=text.split(Regex("\\s+"))
                when(state){
                    0->{check(parts.first()=="solid"){"Invalid STL header"};state=1}
                    1->if(parts.first()=="endsolid")state=0 else{
                        check(parts.take(2)==listOf("facet","normal")&&vector(parts,2)){"Invalid STL facet"}
                        state=2
                    }
                    2->{check(parts==listOf("outer","loop")){"STL loop missing"};vertices=0;state=3}
                    3->{check(parts.first()=="vertex"&&vector(parts,1)){"Invalid STL vertex"}
                        if(++vertices==3)state=4}
                    4->{check(parts==listOf("endloop")){"Invalid STL endloop"};state=5}
                    5->{check(parts==listOf("endfacet")){"Invalid STL endfacet"};triangles++;state=1}
                }
            }
        }
        check(state==0&&triangles>0){"Incomplete STL geometry"}
    }

    companion object {
        fun fromMime(raw:String?):AdaptiveFileFormat?{
            val mime=raw.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
            return entries.firstOrNull{it.mime==mime}?:when(mime){
                "application/x-cbz"->CBZ
                "application/x-unitypackage"->UNITY_PACKAGE
                "audio/x-wav","audio/wave"->WAV
                "audio/x-flac"->FLAC
                "audio/x-m4a","audio/m4a"->M4A
                "application/x-fbx"->FBX
                "application/sla"->STL
                "text/x-wavefront-obj"->OBJ
                else->null
            }
        }
        fun fromName(name:String?):AdaptiveFileFormat?{
            val ext=name.orEmpty().substringBefore('?').substringBefore('#').substringAfterLast('.',"").lowercase(Locale.ROOT)
            return entries.firstOrNull{it.extension==ext}
        }
        fun fromUrl(url:String):AdaptiveFileFormat?=runCatching{fromName(URI(url).path)}.getOrNull()
        fun declarations(named:List<AdaptiveFileFormat>, rawMime:String?):List<AdaptiveFileFormat>{
            val mime = fromMime(rawMime).let { if (it == OGG && OPUS in named) OPUS else it }
            return (named + listOfNotNull(mime)).distinct()
        }
        fun evidenceFormat(expected:AdaptiveFileFormat?,headerMime:String?,name:String?,prefix:ByteArray):AdaptiveFileFormat?{
            val mime=headerMime.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
            val named=fromName(name)
            val declared=declarations(listOfNotNull(expected,named),mime)
            if(declared.size>1)return null
            val selected=declared.singleOrNull()?:entries.filter{
                // Ambiguous containers and generic JSON/text have no
                // unambiguous magic. Require a publisher declaration.
                it !in setOf(EPUB,CBZ,APK,GLTF,OBJ,STL,UNITY_PACKAGE,M4A,OGG)&&it.matchesPrefix(prefix)
            }.singleOrNull()?:if(declared.isEmpty()&&OGG.matchesPrefix(prefix))OGG else return null
            if(mime.startsWith("text/")&&!(mime in setOf("text/plain","text/x-wavefront-obj")&&
                    selected in setOf(OBJ,STL,GLTF)))return null
            if(mime.contains("json")&&selected!=GLTF)return null
            if(mime.contains("xml")||mime.startsWith("image/"))return null
            if(mime.startsWith("video/")&&selected!=M4A)return null
            return selected.takeIf{it.matchesPrefix(prefix)}
        }
        val areas:Set<String> get()=entries.map{it.area}.toSet()
    }
}
