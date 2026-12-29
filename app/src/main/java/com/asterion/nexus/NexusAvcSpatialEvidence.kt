package com.asterion.nexus

import java.io.RandomAccessFile
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Conservative AVC configuration/packet metadata equivalence for a real
 * spatial-resolution comparison. Every admitted non-VCL NAL (including SEI,
 * captions and authored supplementary data) remains byte-for-byte identical.
 * Only progressive 8-bit 4:2:0 AVC with one stable SPS/PPS is admitted. */
internal object NexusAvcSpatialEvidence {
    data class Geometry(val width:Int,val height:Int)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("AVC spatial proof paused")}
    private fun number(d:MessageDigest,v:Long){d.update(ByteBuffer.allocate(8).putLong(v).array())}
    private fun bytes(d:MessageDigest,b:ByteArray){number(d,b.size.toLong());d.update(b)}
    private fun bits(d:MessageDigest,b:Bits,from:Int,to:Int){
        require(from in 0..to&&to<=b.end)
        number(d,(to-from).toLong())
        var packed=0;var n=0
        for(i in from until to){
            packed=(packed shl 1) or b.bit(i);n++
            if(n==8){d.update(packed.toByte());packed=0;n=0}
        }
        if(n!=0)d.update((packed shl (8-n)).toByte())
    }
    private class Bits(val raw:ByteArray) {
        var at=0
        val end:Int
        init{
            require(raw.isNotEmpty())
            var i=raw.size*8-1
            while(i>=0&&bit(i)==0)i--
            require(i>=0);end=i // excludes rbsp_stop_one_bit and padding
        }
        fun bit(index:Int)=(raw[index/8].toInt() ushr (7-index%8)) and 1
        fun read(n:Int):Int{require(n in 0..31&&at<=end-n);var r=0;repeat(n){r=(r shl 1) or bit(at++)};return r}
        fun one()=read(1)
        fun ue():Int{
            var zero=0
            while(one()==0){zero++;require(zero<=30)}
            return Math.addExact((1 shl zero)-1,read(zero))
        }
        fun se():Int{val u=ue();return if(u and 1==1)(u/2)+1 else -(u/2)}
    }
    private fun rbsp(nal:ByteArray):ByteArray{
        require(nal.size>=2&&(nal[0].toInt() and 0x9f)==7)
        val out=ByteArray(nal.size-1);var count=0;var zeros=0;var at=1
        while(at<nal.size){
            val n=nal[at++].toInt() and 255
            if(zeros>=2){
                if(n==3){require(at<nal.size&&(nal[at].toInt() and 255)<=3);zeros=0;continue}
                require(n>2)
            }
            out[count++]=n.toByte();zeros=if(n==0)zeros+1 else 0
        }
        return out.copyOf(count)
    }
    private val extendedProfiles=setOf(100,110,122,244,44)
    private fun sps(sps:ByteArray,d:MessageDigest):Geometry{
        val b=Bits(rbsp(sps));val profile=b.read(8);val constraints=b.read(8);b.read(8)
        require(constraints and 3==0);b.ue()
        if(profile in extendedProfiles){
            require(b.ue()==1&&b.ue()==0&&b.ue()==0) // 4:2:0, both planes 8-bit
            b.one()
            if(b.one()!=0)repeat(8){index->
                if(b.one()!=0){
                    var last=8;var next=8
                    repeat(if(index<6)16 else 64){
                        if(next!=0)next=(last+b.se()).mod(256)
                        if(next!=0)last=next
                    }
                }
            }
        }else require(profile==66||profile==77||profile==88)
        b.ue()
        when(b.ue()){
            0->b.ue()
            1->{b.one();b.se();b.se();val n=b.ue();require(n<=b.end-b.at);repeat(n){b.se()}}
            2->Unit
            else->error("Unsupported AVC picture order")
        }
        b.ue();b.one()
        val prefix=b.at
        val codedWidth=Math.multiplyExact(b.ue()+1L,16L)
        val codedHeight=Math.multiplyExact(b.ue()+1L,16L)
        require(b.one()==1) // progressive, no alternating field geometry
        val direct=b.one()
        var right=0;var bottom=0
        if(b.one()!=0){require(b.ue()==0);right=b.ue();require(b.ue()==0);bottom=b.ue()}
        val suffix=b.at
        val width=Math.toIntExact(codedWidth-2L*right);val height=Math.toIntExact(codedHeight-2L*bottom)
        require(width>0&&height>0&&width%2==0&&height%2==0&&suffix<b.end)
        // VUI, timing, colour/display range, HRD, scaling lists, codec
        // profile, level and all other bits remain exact. Omit only the
        // integer picture sizes and right/bottom padding crop offsets.
        bits(d,b,0,prefix);number(d,direct.toLong());bits(d,b,suffix,b.end)
        return Geometry(width,height)
    }
    fun configuration(raw:ByteArray,d:MessageDigest):Geometry{
        val data=ByteBuffer.wrap(raw)
        require(data.remaining()>=7)
        val prefix=ByteArray(6);data.get(prefix)
        require(prefix[0]==1.toByte()&&(prefix[4].toInt() and 255)==255&&(prefix[5].toInt() and 255)==225)
        bytes(d,prefix)
        val spsSize=data.short.toInt() and 65535;require(spsSize>0&&spsSize<=data.remaining())
        val rawSps=ByteArray(spsSize);data.get(rawSps)
        require(rawSps.size>=4&&rawSps[1]==prefix[1]&&rawSps[2]==prefix[2]&&rawSps[3]==prefix[3])
        val geometry=sps(rawSps,d)
        require(data.get().toInt() and 255==1)
        val ppsSize=data.short.toInt() and 65535;require(ppsSize>1&&ppsSize<=data.remaining())
        val pps=ByteArray(ppsSize);data.get(pps);require((pps[0].toInt() and 0x9f)==8);bytes(d,pps)
        if(data.hasRemaining()){
            require(data.remaining()==4)
            val tail=ByteArray(4);data.get(tail)
            // Standard avcC high profile extension, 4:2:0, 8-bit,
            // no extra sequence parameter sets.
            require((tail[0].toInt() and 255)==253&&(tail[1].toInt() and 255)==248&&
                (tail[2].toInt() and 255)==248&&tail[3]==0.toByte())
            bytes(d,tail)
        }else bytes(d,ByteArray(0))
        return geometry
    }
    /** One complete length-prefixed sample. VCL payload is compared by
     * independent decoding; all other NAL bytes and ordering are retained. */
    fun sample(f:RandomAccessFile,start:Long,size:Long,d:MessageDigest,block:ByteArray,stop:()->Boolean){
        val end=Math.addExact(start,size);require(start>=0&&size>0&&end<=f.length())
        f.seek(start);var vcl=false;var count=0L
        require(block.isNotEmpty())
        number(d,-1L)
        while(f.filePointer<end){
            active(stop);require(end-f.filePointer>=5)
            val n=f.readInt().toLong() and 0xffffffffL
            require(n>0&&n<=end-f.filePointer)
            val header=f.readUnsignedByte();require(header and 128==0)
            val type=header and 31
            number(d,header.toLong());count++
            when(type){
                1,5->{vcl=true;f.seek(f.filePointer+n-1)}
                6,9,10,11,12->{
                    number(d,n)
                    var left=n-1
                    while(left>0){active(stop);val used=minOf(left,block.size.toLong()).toInt();f.readFully(block,0,used);d.update(block,0,used);left-=used}
                }
                else->error("Unqualified AVC metadata or in-band codec configuration")
            }
        }
        require(vcl&&f.filePointer==end);number(d,count);number(d,-2L)
    }
}
