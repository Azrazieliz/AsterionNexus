package com.azrael.pixivdumpsync

import android.content.Context
import com.azrael.galleryflow.HttpClient
import java.net.URI

/** File signatures, not catalog assertions, select the saved model extension.
 * Validated for the existing federated download endpoint, which can legally
 * return a ZIP even when requested using format=glb.
 */
internal object ModelOriginalPayloadFormat {
    fun filename(context:Context,url:String,title:String,suggested:String):String{
        val address=URI(url)
        if(!address.host.equals("3d.shep.bot",true))return suggested
        val chosen=address.rawQuery.orEmpty().split('&').firstOrNull{it.startsWith("format=")}
            ?.substringAfter('=')?.lowercase(java.util.Locale.ROOT)?: "glb"
        val signature=HttpClient(context).open(url).use{stream->
            val first=ByteArray(4)
            java.io.DataInputStream(stream.input).readFully(first)
            // ZIP and GLB can be admitted immediately. Other documented
            // model formats need their own real binary or textual signature.
            detect(first)?:run{
                val prefix=java.io.ByteArrayOutputStream();prefix.write(first)
                val block=ByteArray(4096)
                while(prefix.size()<65536){
                    if(Thread.currentThread().isInterrupted)throw InterruptedException("Model format check stopped")
                    val n=stream.input.read(block,0,minOf(block.size,65536-prefix.size()))
                    if(n<0)break
                    if(n==0)throw java.io.IOException("Model original returned no bytes")
                    prefix.write(block,0,n)
                    detectDeclared(prefix.toByteArray(),chosen)?.let{return@use it}
                }
                detectDeclared(prefix.toByteArray(),chosen)
            }
        }?:error("The selected model did not return a verifiable declared original or ZIP")
        return CatalogDiscovery.safeFilename(title,signature.lowercase(java.util.Locale.ROOT))
    }

    /** The asset server returns a file or a companion ZIP. Never rename an
     * HTML landing page as a mesh. Text formats require a recognizable
     * structure for their exact requested model format. */
    internal fun detectDeclared(bytes:ByteArray,chosen:String):String?{
        detect(bytes)?.let{return it}
        val binary=String(bytes,Charsets.ISO_8859_1)
        if(binary.startsWith("Kaydara FBX Binary  \u0000"))return "FBX"
        if(binary.startsWith("BLENDER"))return "BLEND"
        if(binary.startsWith("PXR-USDC"))return "USD"
        val text=String(bytes,Charsets.UTF_8).trimStart('\uFEFF',' ','\r','\n','\t')
        return when(chosen){
            "gltf"->if(text.startsWith("{")&&Regex("\"asset\"\\s*:\\s*\\{[^{}]{0,2048}\"version\"\\s*:\\s*\"2\\.0\"").containsMatchIn(text))"GLTF" else null
            "fbx"->if((text.startsWith(";")||text.startsWith("FBXHeaderExtension"))&&
                text.contains("FBXHeaderExtension:")&&text.contains("FBXVersion:"))"FBX" else null
            "usd"->if(text.startsWith("#usda "))"USD" else null
            "obj"->if(text.lineSequence().any{it.trimStart().matches(Regex("v\\s+[-+0-9.eE]+\\s+[-+0-9.eE]+\\s+[-+0-9.eE]+.*"))}&&
                text.lineSequence().any{it.trimStart().matches(Regex("(f|vn|vt|o|g)\\s+.+"))})"OBJ" else null
            else->null
        }
    }

    fun detect(first:ByteArray):String? {
        if(first.size>=4 && first[0]==0x67.toByte() &&
            first[1]==0x6c.toByte() && first[2]==0x54.toByte() &&
            first[3]==0x46.toByte())return "GLB"
        if(first.size>=4 && first[0]==0x50.toByte() && first[1]==0x4b.toByte() &&
            ((first[2]==0x03.toByte()&&first[3]==0x04.toByte())||
             (first[2]==0x05.toByte()&&first[3]==0x06.toByte())||
             (first[2]==0x07.toByte()&&first[3]==0x08.toByte())))return "ZIP"
        return null
    }
}
