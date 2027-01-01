package com.asterion.nexus

import java.io.EOFException
import java.io.File
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Compare complete Layer III elementary streams, not duration, title or
 * perceptual similarity. ID3 metadata must be retained byte-for-byte, apart
 * from verified zero padding. A source may yield to a richer metadata copy;
 * differing tags, unknown trailers, malformed frames and re-encodes abstain.
 * No recording is synthesized or decoded to PCM in this proof lane. */
internal object NexusMp3EditionEvidence {
    data class Source(val digest:String,val frames:Long,val samples:Long,val rate:Int,val channels:Int,
                      val id3v2:String?,val id3v1:String?,val bytes:Long){
        val durationUs:Long get()=Math.addExact(Math.multiplyExact(samples/rate,1_000_000L),(samples%rate)*1_000_000L/rate)
    }
    data class Proof(val donorFirst:Boolean,val prior:Source,val survivor:Source)
    private val v1=intArrayOf(0,32,40,48,56,64,80,96,112,128,160,192,224,256,320,0)
    private val v2=intArrayOf(0,8,16,24,32,40,48,56,64,80,96,112,128,144,160,0)
    private val rates=intArrayOf(44100,48000,32000)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("MP3 comparison paused")}
    private fun u(v:Byte)=v.toInt()and 255
    private fun MessageDigest.hex()=digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun safe(bytes:ByteArray,at:Int):Long{
        var n=0L
        repeat(4){val b=u(bytes[at+it]);require(b<128);n=n*128+b}
        return n
    }
    private fun big(bytes:ByteArray,at:Int,count:Int):Long{
        var n=0L
        repeat(count){n=n*256+u(bytes[at+it])}
        return n
    }
    private fun read(f:RandomAccessFile,at:Long,count:Int):ByteArray {
        require(at>=0L&&count>=0&&at<=f.length()-count);f.seek(at)
        return ByteArray(count).also(f::readFully)
    }
    private fun tag(f:RandomAccessFile,stop:()->Boolean):Pair<Long,String?>{
        if(f.length()<10L)return 0L to null
        val h=read(f,0,10)
        if(!h.copyOfRange(0,3).contentEquals(byteArrayOf(73,68,51)))return 0L to null
        val major=u(h[3]);require(major in 2..4&&u(h[4])==0&&u(h[5])==0)
        val end=Math.addExact(10L,safe(h,6));require(end<=f.length())
        val header=if(major==2)6 else 10
        val idSize=if(major==2)3 else 4
        val digest=MessageDigest.getInstance("SHA-256")
        digest.update(major.toByte())
        val scratch=ByteArray(32*1024)
        var at=10L;var frames=0L
        while(at<end){
            active(stop)
            val chunk=read(f,at,minOf(header.toLong(),end-at).toInt())
            if(chunk.isEmpty()||chunk[0].toInt()==0){
                f.seek(at);var remaining=end-at
                while(remaining>0){
                    active(stop)
                    val n=minOf(remaining,scratch.size.toLong()).toInt();f.readFully(scratch,0,n)
                    require((0 until n).all{scratch[it].toInt()==0});remaining-=n
                }
                break
            }
            require(chunk.size==header&&(0 until idSize).all{u(chunk[it]) in 65..90||u(chunk[it]) in 48..57})
            val length=when(major){2->big(chunk,3,3);3->big(chunk,4,4);else->safe(chunk,4)}
            require(length>0&&length<=end-at-header)
            digest.update(chunk)
            f.seek(at+header);var remaining=length
            while(remaining>0){
                active(stop)
                val n=minOf(remaining,scratch.size.toLong()).toInt();f.readFully(scratch,0,n);digest.update(scratch,0,n);remaining-=n
            }
            frames++;at+=header+length
        }
        // Padding is not authored metadata. Preserve every complete frame
        // including unknown frame types, flags, artwork and comments.
        return end to if(frames==0L)null else digest.hex()
    }
    fun inspect(file:File,stop:()->Boolean):Source?=try{
        RandomAccessFile(file,"r").use{f->
            active(stop)
            val (start,id3v2)=tag(f,stop)
            var end=f.length()
            val id3v1=if(end-start>=128L&&read(f,end-128L,3).contentEquals(byteArrayOf(84,65,71))){
                end-=128L
                MessageDigest.getInstance("SHA-256").also{it.update(read(f,end,128))}.hex()
            }else null
            val framesDigest=MessageDigest.getInstance("SHA-256")
            val payload=ByteArray(4096)
            var at=start;var frames=0L;var samples=0L;var version=-1;var rate=0;var channels=0
            while(at<end){
                active(stop)
                require(end-at>=4)
                val h=read(f,at,4);val word=big(h,0,4)
                val ver=((word shr 19)and 3).toInt();val layer=((word shr 17)and 3).toInt()
                val bitrate=((word shr 12)and 15).toInt();val sr=((word shr 10)and 3).toInt()
                require((word and 0xffe00000L)==0xffe00000L&&ver!=1&&layer==1&&bitrate in 1..14&&sr<3&&(word and 3L)!=2L)
                val hz=rates[sr]/when(ver){3->1;2->2;else->4}
                val ch=if(((word shr 6)and 3L)==3L)1 else 2
                val count=(if(ver==3)144000*v1[bitrate] else 72000*v2[bitrate])/hz+((word shr 9)and 1L).toInt()
                val minimum=4+(if(((word shr 16) and 1L)==0L)2 else 0)+if(ver==3){if(ch==1)17 else 32}else{if(ch==1)9 else 17}
                require(count>=minimum&&count<=payload.size&&count.toLong()<=end-at)
                if(frames==0L){version=ver;rate=hz;channels=ch}else require(version==ver&&rate==hz&&channels==ch)
                f.seek(at);f.readFully(payload,0,count)
                framesDigest.update(payload,0,count)
                samples=Math.addExact(samples,if(ver==3)1152L else 576L);frames++;at+=count
            }
            require(at==end&&frames>0L&&rate>0)
            Source(framesDigest.hex(),frames,samples,rate,channels,id3v2,id3v1,f.length())
        }
    }catch(_:IllegalArgumentException){null}catch(_:EOFException){null}
    private fun retains(a:Source,b:Source)=
        (a.id3v2==null||a.id3v2==b.id3v2)&&(a.id3v1==null||a.id3v1==b.id3v1)
    fun improvement(a:Source,b:Source):Proof?{
        if(a.digest!=b.digest||a.frames!=b.frames||a.samples!=b.samples||a.rate!=b.rate||a.channels!=b.channels)return null
        val forward=retains(a,b);val reverse=retains(b,a)
        val donorFirst=when{
            forward&&!reverse->true
            reverse&&!forward->false
            forward&&reverse&&a.bytes>b.bytes->true
            forward&&reverse&&b.bytes>a.bytes->false
            // Equal extent/metadata and frame payload retain both unless
            // byte-exact SHA comparison already established equivalence.
            else->return null
        }
        return Proof(donorFirst,if(donorFirst)a else b,if(donorFirst)b else a)
    }
    fun compare(a:File,b:File,stop:()->Boolean):Proof?{
        val left=inspect(a,stop)?:return null
        val right=inspect(b,stop)?:return null
        return improvement(left,right)
    }
}
