package com.azrael.galleryflow

import org.junit.Assert.*
import org.junit.Test

class GalleryRangePolicyTest{
    @Test fun smallOriginalRequiresTheSamePositiveTransportProof(){
        val url="https://publisher.example/page.png?version=1"
        fun pin(tag:String?="\"rev\"",size:Long=77,encoding:String?=null,range:String?=null)=
            GalleryRangePolicy.newPin(object:GalleryMediaResponse{
                override val input=byteArrayOf().inputStream().buffered()
                override val contentType="image/png"
                override val contentDisposition:String?=null
                override val contentLength=size
                override val finalUrl=url
                override val entityTag=tag
                override val contentEncoding=encoding
                override val contentRange=range
                override fun close(){input.close()}
            },77L)
        assertEquals(GalleryRangePin(0,77,"\"rev\"",GalleryRangePolicy.hash(url)),pin())
        assertNull(pin(tag="W/\"rev\""))
        assertNull(pin(tag=null))
        assertNull(pin(size=-1))
        assertNull(pin(size=78))
        assertNull(pin(encoding="gzip"))
        assertNull(pin(range="bytes 0-76/77"))
    }

    @Test fun exactStrongRangeOnly(){
        val url="https://publisher.example/original.bin?token=a"
        val pin=GalleryRangePin(8,20,"\"revision-a\"",GalleryRangePolicy.hash(url))
        fun match(code:Int=206,tag:String?=pin.etag,target:String=url,range:String?="bytes 8-19/20",
                  length:Long=12,encoding:String?=null)=GalleryRangePolicy.matches(pin,code,tag,target,range,length,encoding)
        assertTrue(match())
        assertFalse(match(code=200))
        assertFalse(match(tag="W/\"revision-a\""))
        assertFalse(match(tag="\"revision-b\""))
        assertFalse(match(target=url.replace("token=a","token=b")))
        assertFalse(match(range="bytes 0-19/20"))
        assertFalse(match(range="bytes 8-18/20"))
        assertFalse(match(range="bytes 8-19/21"))
        assertFalse(match(length=11))
        assertFalse(match(encoding="gzip"))
    }
}
