package com.azrael.galleryflow

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

/** Only in-memory metadata. The response is never dispatched. */
class AdaptiveMetadataTest {
    private val feed="https://publisher.example/catalog"
    private fun document(bytes:ByteArray,type:String="text/html",status:Int=200,
                         extra:List<Pair<String,String>> = emptyList()) =
        Response.Builder().request(Request.Builder().url(feed).build())
            .protocol(Protocol.HTTP_1_1).message("Fixture").code(status)
            .header("Content-Type",type).body(bytes.toResponseBody(type.toMediaType()))
            .apply{extra.forEach{(key,value)->addHeader(key,value)}}
            .build().use{AdaptiveProviderTransport.checkedDocument(it)}

    @Test fun declaredEncodingKeepsLocalizedPublisherTitlesAndNextControls(){
        val page="<title>写真集</title><a href='?page=2'>次のページへ</a>"
        val encoding=charset("Shift_JIS")
        for(doc in listOf(
                document(("<meta charset='Shift_JIS'>"+page).toByteArray(encoding)),
                document(page.toByteArray(encoding),"text/html; charset=Shift_JIS"),
                document(byteArrayOf(0xef.toByte(),0xbb.toByte(),0xbf.toByte())+page.toByteArray()))){
            assertEquals("写真集",doc.title())
            assertEquals(feed,doc.location())
            assertEquals(feed+"?page=2",AdaptiveProviderEngine.continuation(
                doc,true,{AdaptiveProviderUrl.sameProvider(feed,it)}).address)
        }
    }

    @Test fun aParsedPrefixIsNotACompletePageEvenUnderStatus200(){
        val raw="<main><a href='/album/1'>First</a></main>".toByteArray()
        val length="Content-Length" to raw.size.toString()
        assertEquals("First",document(raw,extra=listOf(length)).selectFirst("a")?.text())
        for(headers in listOf(
            listOf("Content-Range" to "bytes 0-40/900"),
            listOf("Content-Length" to "900"),
            listOf(length,length),
            listOf("Content-Encoding" to "gzip"))){
            assertThrows(AdapterException::class.java){document(raw,extra=headers)}
        }
        assertThrows(AdapterException::class.java){document(raw,status=206)}
        assertThrows(AdapterException::class.java){document(ByteArray(0))}
        // The entire large page, not an arbitrary two-MiB prefix, is read.
        val large=("<main><p>"+"a".repeat(2*1024*1024)+"</p><a href='?page=2'>End</a></main>").toByteArray()
        assertEquals("End",document(large).selectFirst("a")?.text())
    }
}
