package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

class TorrentWebSeedAuthorityTest{
    private fun encode(value:Any,out:ByteArrayOutputStream){when(value){
        is ByteArray->{out.write((value.size.toString()+":").toByteArray());out.write(value)}
        is String->encode(value.toByteArray(Charsets.UTF_8),out)
        is Number->out.write("i${value}e".toByteArray())
        is List<*>->{out.write('l'.code);value.forEach{encode(requireNotNull(it),out)};out.write('e'.code)}
        is Map<*,*>->{out.write('d'.code);value.keys.map{it as String}.sorted().forEach{encode(it,out);encode(requireNotNull(value[it]),out)};out.write('e'.code)}
        else->error("fixture")
    }}
    private fun descriptor(info:Map<String,Any>,urls:Any="https://files.example.org/library/"):ByteArray=ByteArrayOutputStream().also{encode(mapOf("info" to info,"url-list" to urls),it)}.toByteArray()
    private fun hash(algorithm:String,data:ByteArray)=MessageDigest.getInstance(algorithm).digest(data)
    @Test fun v1ExactPiecesRecoverOnlyVerifiedPrefixAfterInterruption(){
        val data=ByteArray(47){(it*11).toByte()};val hashes=data.toList().chunked(16).map{hash("SHA-1",it.toByteArray())}.reduce{a,b->a+b}
        val bytes=descriptor(mapOf("name" to "work space.bin","length" to data.size,"piece length" to 16,"pieces" to hashes),
            listOf("https://files.example.org/library/?key=a","https://guest@bad.example.org/","http://example.org/no"))
        val manifest=BencodedTorrentManifest.parse(bytes);val authority=BencodedTorrentManifest.webSeedAuthority(bytes,manifest,0)!!
        assertEquals(listOf("https://files.example.org/library/work%20space.bin?key=a"),authority.urls)
        val file=File.createTempFile("web-seed-",".part")
        try{
            file.writeBytes(data.copyOfRange(0,39))
            RandomAccessFile(file,"rw").use{assertEquals(32L,authority.verifiedPrefix(it){})}
            assertEquals(32L,file.length())
            RandomAccessFile(file,"rw").use{it.seek(32);it.write(data.copyOfRange(32,data.size));assertEquals(47L,authority.verifiedPrefix(it){})}
            assertTrue(authority.complete(file){})
            RandomAccessFile(file,"rw").use{it.seek(18);it.write(123);assertEquals(16L,authority.verifiedPrefix(it){})}
            assertFalse(authority.complete(file){})
        }finally{file.delete()}
    }
    @Test fun v1WebSeedAuthorityVerifiesUnalignedMemberWithExactNeighbourPieces(){
        val data=ByteArray(20){it.toByte()}
        val bytes=descriptor(mapOf("name" to "bundle","piece length" to 16,"pieces" to (hash("SHA-1",data.copyOfRange(0,16))+hash("SHA-1",data.copyOfRange(16,20))),
            "files" to listOf(mapOf("path" to listOf("one.bin"),"length" to 11),mapOf("path" to listOf("two.bin"),"length" to 9))))
        val manifest=BencodedTorrentManifest.parse(bytes)
        val one=BencodedTorrentManifest.webSeedAuthority(bytes,manifest,0)!!
        val two=BencodedTorrentManifest.webSeedAuthority(bytes,manifest,1)!!
        assertEquals(5L,one.trailing);assertEquals(11L,two.leading)
        assertEquals(5L,one.boundaries.single().extent)
        assertEquals(0L,one.boundaries.single().offset)
        assertEquals("https://files.example.org/library/bundle/two.bin",one.boundaries.single().urls.single())
        val file=File.createTempFile("boundary-member-",".part")
        val witness=File.createTempFile("boundary-witness-",".part")
        try{
            file.writeBytes(data.copyOfRange(11,20));witness.writeBytes(data.copyOfRange(0,11))
            assertTrue(two.complete(file,witness){})
            assertFalse(two.complete(file){})
            witness.writeBytes(ByteArray(11))
            assertFalse(two.complete(file,witness){})
        }finally{file.delete();witness.delete()}
    }

    @Test fun spanningMemberTransferFetchesOnlyBoundaryFragmentsAndReopens(){
        val data=ByteArray(53){(it*11+43).toByte()}
        val entries=listOf("left.bin" to 7,"selected.bin" to 31,"right.bin" to 15)
        val bytes=descriptor(mapOf("name" to "bundle","piece length" to 16,
            "pieces" to data.toList().chunked(16).map{hash("SHA-1",it.toByteArray())}.reduce{a,b->a+b},
            "files" to entries.map{(name,n)->mapOf("path" to listOf(name),"length" to n)}))
        val manifest=BencodedTorrentManifest.parse(bytes);val authority=BencodedTorrentManifest.webSeedAuthority(bytes,manifest,1)!!
        assertEquals(7L,authority.leading);assertEquals(10L,authority.trailing)
        val originals=mapOf("left.bin" to data.copyOfRange(0,7),"selected.bin" to data.copyOfRange(7,38),"right.bin" to data.copyOfRange(38,53))
        val directory=kotlin.io.path.createTempDirectory("web-seed-boundary-").toFile()
        val stage=File(directory,"selected.part").canonicalFile
        val calls=mutableListOf<Triple<String,Long,Long>>()
        fun bind(url:String)=object: TorrentWebSeedTransfer.Route{
            override fun checkCurrent()=Unit
            override fun open(address:String,offset:Long)=respond(address,offset,originals.getValue(address.substringAfterLast('/')).lastIndex.toLong())
            override fun openBounded(address:String,offset:Long,endInclusive:Long)=respond(address,offset,endInclusive)
            private fun respond(address:String,offset:Long,end:Long):TorrentWebSeedTransfer.Response{
                val name=address.substringAfterLast('/');calls+=Triple(name,offset,end)
                val original=originals.getValue(name);val slice=original.copyOfRange(offset.toInt(),end.toInt()+1)
                return object:TorrentWebSeedTransfer.Response{
                    override val code=206
                    override fun header(name:String)=if(name=="Content-Range")"bytes $offset-$end/${original.size}" else null
                    override fun length()=slice.size.toLong()
                    override fun stream()=slice.inputStream()
                    override fun close()=Unit
                }
            }
        }
        try{
            TorrentWebSeedTransfer.retrieve(authority,stage,{false},{Long.MAX_VALUE},{false},::bind)
            val witness=TorrentWebSeedTransfer.witnessFile(stage)
            assertArrayEquals(originals.getValue("selected.bin"),stage.readBytes())
            assertEquals(listOf(Triple("left.bin",0L,6L),Triple("right.bin",0L,9L),Triple("selected.bin",0L,30L)),calls)
            assertTrue(authority.complete(stage,witness){})
            calls.clear()
            // An unverified selected tail is truncated at the actual global
            // piece boundary, not the member-local offset.
            RandomAccessFile(stage,"rw").use{it.setLength(28)}
            TorrentWebSeedTransfer.retrieve(authority,stage,{false},{Long.MAX_VALUE},{false},::bind)
            assertEquals(listOf(Triple("selected.bin",25L,30L)),calls)
            assertTrue(authority.complete(stage,witness){})
        }finally{directory.deleteRecursively()}
    }
    @Test fun v2ShortLastPieceUsesExactMerkleLeafWidth(){
        val data=ByteArray(20000){(it*19).toByte()}
        val first=hash("SHA-256",data.copyOfRange(0,16384));val last=hash("SHA-256",data.copyOfRange(16384,data.size))
        val root=hash("SHA-256",first+last)
        val info=mapOf("name" to "demo","meta version" to 2,"piece length" to 32768,
            "file tree" to mapOf("work.bin" to mapOf("" to mapOf("length" to data.size,"pieces root" to root))))
        val bytes=ByteArrayOutputStream().also{encode(mapOf("info" to info,"piece layers" to emptyMap<String,Any>(),"url-list" to "https://files.example.org/"),it)}.toByteArray()
        val manifest=BencodedTorrentManifest.parse(bytes);val authority=BencodedTorrentManifest.webSeedAuthority(bytes,manifest,0)!!
        val file=File.createTempFile("web-seed-v2-",".part")
        try{file.writeBytes(data);assertTrue(authority.complete(file){})}finally{file.delete()}
    }
}
