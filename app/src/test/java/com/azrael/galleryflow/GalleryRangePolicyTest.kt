package com.azrael.galleryflow

import org.junit.Assert.*
import org.junit.Test

class GalleryRangePolicyTest{
    @Test fun onlyTheExactEffectiveDestinationCanReceiveResumeHeaders(){
        val target="https://media.example.org/item.jpg?part=2&part=1&sig=A%2FB"
        val pin=GalleryRangePin(17,50,"\"verified\"",GalleryRangePolicy.hash(target))
        assertSame(pin,GalleryRangePolicy.atTarget(pin,target))
        assertNull(GalleryRangePolicy.atTarget(pin,target.replace("media.","www.")))
        assertNull(GalleryRangePolicy.atTarget(pin,target.replace("item.jpg","landing")))
        assertNull(GalleryRangePolicy.atTarget(pin,target.replace("part=2&part=1","part=1&part=2")))
        assertNull(GalleryRangePolicy.atTarget(pin,target.replace("A%2FB","A%2FC")))
        assertNull(GalleryRangePolicy.atTarget(pin.copy(offset=0L),target))
        assertNull(GalleryRangePolicy.atTarget(pin.copy(offset=50L),target))
        assertNull(GalleryRangePolicy.atTarget(pin.copy(etag="W/\"weak\""),target))
        val plain=target.replace("https:","http:")
        assertNull(GalleryRangePolicy.atTarget(pin.copy(urlHash=GalleryRangePolicy.hash(plain)),plain))
    }

    @Test fun replacingTheSamePrivateFileDoesNotRequireTwoFilesOrSpendTheReserve(){
        val floor=512L*1024*1024
        val space=floor+128
        GalleryRangePolicy.requireSpace(space,128)
        GalleryRangePolicy.requireSpace(space,192,64)
        assertThrows(java.io.IOException::class.java){GalleryRangePolicy.requireSpace(space,193,64)}
        assertThrows(java.io.IOException::class.java){GalleryRangePolicy.requireSpace(floor,1)}
        assertThrows(java.io.IOException::class.java){GalleryRangePolicy.requireSpace(space,Long.MAX_VALUE,1)}
        val high=32L shl 30
        val allowed=com.asterion.nexus.NexusPhoneBudget.spendableFrom(high)
        GalleryRangePolicy.requireSpace(high,allowed)
        assertThrows(java.io.IOException::class.java){GalleryRangePolicy.requireSpace(high,allowed+1)}
    }

    @Test fun onlyALiveReplacementWithTheExpectedBodyCanSupersedeAPrefix(){
        val image=byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte())+ByteArray(1024)
        val archive=byteArrayOf(0x50,0x4b,0x03,0x04)+ByteArray(256*1024)
        for((raw,kind) in listOf(image to MediaKind.IMAGE,archive to MediaKind.ARCHIVE)){
            val input=raw.inputStream().buffered(31)
            assertEquals(minOf(raw.size,AdaptiveProviderTransport.PROBE_BYTES),
                GalleryRangePolicy.replacementPrefix(input,raw.size.toLong(),kind,null){})
            assertArrayEquals(raw,input.readBytes())
        }
        val pdf=("%PDF-1.7\n"+"0".repeat(58)).toByteArray()
        val source=pdf.inputStream().buffered()
        assertEquals(pdf.size,GalleryRangePolicy.replacementPrefix(source,-1L,MediaKind.FILE,AdaptiveFileFormat.PDF){})
        assertArrayEquals(pdf,source.readBytes())
        assertThrows(java.io.IOException::class.java){
            GalleryRangePolicy.replacementPrefix(image.inputStream().buffered(),image.size+1L,MediaKind.IMAGE,null){}
        }
        assertThrows(java.io.IOException::class.java){
            GalleryRangePolicy.replacementPrefix(image.inputStream().buffered(),image.size-1L,MediaKind.IMAGE,null){}
        }
        assertThrows(AdapterException::class.java){
            GalleryRangePolicy.replacementPrefix(image.inputStream().buffered(),-1L,MediaKind.FILE,AdaptiveFileFormat.PDF){}
        }
        assertThrows(InterruptedException::class.java){
            GalleryRangePolicy.replacementPrefix(image.inputStream().buffered(),-1L,MediaKind.IMAGE,null){
                throw InterruptedException()
            }
        }
    }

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
    @Test fun v11BoundedWindowsAdvanceOnlyOnExactResourceValidatorAndInterval(){
        val url="https://publisher.example/original.bin?token=a"
        val pin=GalleryV11RangePin(8L,20L,"\"revision-a\"",GalleryRangePolicy.hash(url),null)
        fun interval(code:Int=206,tag:String?=pin.etag,target:String=url,range:String?="bytes 8-11/20",
                     length:Long=4L,encoding:String?=null)=GalleryV11RangePolicy.window(pin,code,tag,target,range,length,encoding)
        assertEquals(GalleryV11RangeWindow(8L,12L,20L),interval())
        assertEquals(GalleryV11RangeWindow(8L,12L,20L),interval(length=-1L))
        assertEquals(GalleryV11RangeWindow(8L,20L,20L),interval(range="bytes 8-19/20",length=12L))
        assertNull(interval(code=200));assertNull(interval(tag="\"different\""));assertNull(interval(tag=null))
        assertNull(interval(target=url.replace("token=a","token=b")));assertNull(interval(encoding="gzip"))
        assertNull(interval(range="bytes 7-11/20"));assertNull(interval(range="bytes 8-7/20"))
        assertNull(interval(range="bytes 8-20/20"));assertNull(interval(range="bytes 8-11/21"));assertNull(interval(length=3L))
        // The original Gallery full-suffix contract stays unchanged.
        val legacy=GalleryRangePin(8,20,checkNotNull(pin.etag),pin.urlHash)
        assertFalse(GalleryRangePolicy.matches(legacy,206,pin.etag,url,"bytes 8-11/20",4L,null))
    }

    @Test fun v11DigestAuthorityAllowsNoValidatorButNeverAnUnboundOrUnknownRepresentation(){
        val url="https://publisher.example/original.bin"
        val sha="a".repeat(64)
        val pinned=GalleryV11RangePin(8L,20L,null,GalleryRangePolicy.hash(url),sha)
        assertTrue(GalleryV11RangePolicy.valid(pinned))
        assertEquals(pinned,GalleryV11RangePolicy.atTarget(pinned,url))
        assertNull(GalleryV11RangePolicy.atTarget(pinned.copy(wholeSha256=null),url))
        assertNull(GalleryV11RangePolicy.atTarget(pinned.copy(wholeSha256="bad"),url))
        assertNull(GalleryV11RangePolicy.atTarget(pinned.copy(etag="W/\"weak\""),url))
        assertNull(GalleryV11RangePolicy.atTarget(pinned.copy(offset=0),url))
        assertNull(GalleryV11RangePolicy.atTarget(pinned.copy(offset=20),url))
        assertEquals(GalleryV11RangeWindow(8L,12L,20L),GalleryV11RangePolicy.window(pinned,206,null,url,"bytes 8-11/20",4L,null))
        assertNull(GalleryV11RangePolicy.window(pinned,206,null,url,"bytes 8-11/*",4L,null))
        fun initial(tag:String?,length:Long,exactSha:String?)=GalleryV11RangePolicy.newPin(object:GalleryMediaResponse{
            override val input=byteArrayOf().inputStream().buffered()
            override val contentType="application/octet-stream"
            override val contentDisposition:String?=null
            override val contentLength=length
            override val finalUrl=url
            override val entityTag=tag
            override fun close(){input.close()}
        },20L,exactSha)
        assertNull(initial(null,20L,null));assertNull(initial(null,-1L,null))
        assertNull(initial("W/\"weak\"",20L,null));assertNull(initial(null,19L,sha))
        assertEquals(pinned.copy(offset=0),initial(null,-1L,sha))
        assertEquals(pinned.copy(offset=0),initial("W/\"weak\"",20L,sha))
        assertEquals(pinned.copy(offset=0,etag="\"revision-a\"",wholeSha256=null),initial("\"revision-a\"",20L,null))
    }
    @Test fun expiredSourceCanRebindOnlyAnExactWholeDigestAndExtent(){
        val old="https://publisher.example/edition.bin?token=a"
        val next="https://publisher.example/edition.bin?token=b"
        val bytes=ByteArray(20){it.toByte()}
        val hash=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        val prefix=bytes.copyOfRange(0,8)
        val pin=GalleryV11RangePin(8L,20L,"\"old\"",GalleryRangePolicy.hash(old),hash)
        val rebound=checkNotNull(GalleryV11RangePolicy.rebindVerifiedExact(pin,next,hash,20L,"\"new\""))
        assertEquals(8L,rebound.offset);assertEquals("\"new\"",rebound.etag)
        assertNull(GalleryV11RangePolicy.atTarget(rebound,old))
        assertEquals(GalleryV11RangeWindow(8L,20L,20L),GalleryV11RangePolicy.window(rebound,206,rebound.etag,next,"bytes 8-19/20",12L,null))
        assertNull(GalleryV11RangePolicy.window(rebound,206,"\"old\"",next,"bytes 8-19/20",12L,null))
        assertNull(GalleryV11RangePolicy.window(rebound,206,rebound.etag,next,"bytes 7-19/20",13L,null))
        assertNull(GalleryV11RangePolicy.rebindVerifiedExact(pin.copy(wholeSha256=null),next,hash,20L,null))
        assertNull(GalleryV11RangePolicy.rebindVerifiedExact(pin,next,"b".repeat(64),20L,null))
        assertNull(GalleryV11RangePolicy.rebindVerifiedExact(pin,next,hash,21L,null))
        assertNull(GalleryV11RangePolicy.rebindVerifiedExact(pin,"http://publisher.example/file",hash,20L,null))
        assertNull(GalleryV11RangePolicy.rebindVerifiedExact(pin,next+"#other",hash,20L,null))
        val digestOnly=checkNotNull(GalleryV11RangePolicy.rebindVerifiedExact(pin,next,hash,20L,null))
        assertNull(digestOnly.etag);assertNotNull(GalleryV11RangePolicy.window(digestOnly,206,null,next,"bytes 8-19/20",12L,null))
        fun sha(b:ByteArray)=java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString(""){"%02x".format(it)}
        assertEquals(hash,sha(prefix+bytes.copyOfRange(8,20)))
        assertNotEquals(hash,sha(prefix+bytes.copyOfRange(8,20).apply{this[0]=0}))
    }

}
