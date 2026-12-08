package com.azrael.galleryflow

import org.junit.Assert.*
import org.junit.Test

class GalleryRangePolicyTest{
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
