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
        if(!URI(url).host.equals("3d.shep.bot",true))return suggested
        val signature=HttpClient(context).open(url).use{stream->
            val header=ByteArray(4)
            java.io.DataInputStream(stream.input).readFully(header)
            detect(header)
        }?:error("The selected model did not return a GLB or ZIP original")
        return CatalogDiscovery.safeFilename(title,signature.lowercase(java.util.Locale.ROOT))
    }

    fun detect(first:ByteArray):String? {
        if(first.size>=4 && first[0]==0x67.toByte() &&
            first[1]==0x6c.toByte() && first[2]==0x54.toByte() &&
            first[3]==0x46.toByte())return "GLB"
        if(first.size>=4 && first[0]==0x50.toByte() &&
            first[1]==0x4b.toByte() &&
            (first[2]==0x03.toByte() || first[2]==0x05.toByte() ||
                first[2]==0x07.toByte()) &&
            (first[3]==0x04.toByte() || first[3]==0x06.toByte() ||
                first[3]==0x08.toByte()))return "ZIP"
        return null
    }
}
