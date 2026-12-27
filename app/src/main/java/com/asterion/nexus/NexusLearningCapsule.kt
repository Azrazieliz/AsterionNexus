package com.asterion.nexus

import android.os.CancellationSignal
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Versioned encrypted transport, independent of package/enrollment authority.
 * Each bounded frame is authenticated before exposing plaintext. The mandatory
 * final empty frame binds the entire ordered stream and rejects truncation.
 * No provider is asked to buffer a multi-gigabyte GCM message. */
internal object NexusLearningCapsule {
    private val magic="ASTERION-LEARNING-CAPSULE\u0000".toByteArray(Charsets.US_ASCII)
    private const val VERSION=2
    private const val LEGACY_VERSION=1
    private const val ITERATIONS=600_000
    private const val CHUNK=65_536
    // Native storage plus bounded signed metadata and per-span framing.
    private const val MAX_PLAIN=0xffff_ffffL * CHUNK // reserve the final nonce for authentication
    private data class Header(val bytes:ByteArray,val salt:ByteArray,val nonce:ByteArray,val version:Int)

    private fun header(salt:ByteArray,nonce:ByteArray,version:Int=VERSION):Header {
        require(salt.size==16&&nonce.size==8&&version in LEGACY_VERSION..VERSION)
        val raw=ByteArrayOutputStream().apply {
            DataOutputStream(this).apply { write(magic);writeInt(version);writeInt(ITERATIONS)
                writeInt(CHUNK);write(salt);write(nonce);flush() }
        }.toByteArray()
        return Header(raw,salt,nonce,version)
    }
    private fun readHeader(input:DataInputStream):Header {
        val marker=ByteArray(magic.size).also(input::readFully)
        val version=input.readInt()
        require(marker.contentEquals(magic)&&version in LEGACY_VERSION..VERSION&&input.readInt()==ITERATIONS&&
            input.readInt()==CHUNK){"Unsupported encrypted learning checkpoint format"}
        return header(ByteArray(16).also(input::readFully),ByteArray(8).also(input::readFully),version)
    }
    private fun key(password:CharArray,header:Header,signal:CancellationSignal):SecretKeySpec {
        require(password.size in 12..1024){"Use a checkpoint passphrase of at least 12 characters"}
        signal.throwIfCanceled()
        val spec=PBEKeySpec(password,header.salt,ITERATIONS,256)
        try {
            val raw=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            try { signal.throwIfCanceled();return SecretKeySpec(raw,"AES") }
            finally { raw.fill(0) }
        } finally { spec.clearPassword() }
    }
    private fun cipher(mode:Int,key:SecretKeySpec,header:Header,index:Long,total:Long,length:Int,stored:Int=length):Cipher {
        require(index in 0..0xffff_ffffL&&total in 0..MAX_PLAIN&&length in 0..CHUNK&&stored in 0..length)
        val nonce=ByteBuffer.allocate(12).put(header.nonce).putInt(index.toInt()).array()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode,key,GCMParameterSpec(128,nonce));updateAAD(header.bytes)
            // V1 authenticates the original exact header/length contract.
            // V2 authenticates both extents before decoding any compressed bytes.
            val aad=ByteBuffer.allocate(if(header.version==LEGACY_VERSION)20 else 24).putLong(index).putLong(total).putInt(length)
            if(header.version!=LEGACY_VERSION)aad.putInt(stored)
            updateAAD(aad.array())
        }
    }
    private class Encrypted(val out:DataOutputStream,val key:SecretKeySpec,val header:Header,
                            val signal:CancellationSignal):OutputStream() {
        private val buffer=ByteArray(CHUNK)
        private val packed=ByteArray(CHUNK)
        private val compressor=java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED,true)
        private var size=0
        private var index=0L
        private var total=0L
        private var done=false
        private fun frame(final:Boolean=false) {
            signal.throwIfCanceled();check(!done)
            if(size==0&&!final)return
            require(total<=MAX_PLAIN-size)
            var stored=size;var data=buffer
            // Exact lossless independent blocks keep bounded memory, recover
            // zeros/similar optimizer bytes, and bypass incompressible data.
            // The signed inner tensor roster still authenticates raw bytes.
            if(header.version!=LEGACY_VERSION&&size>0){
                compressor.reset();compressor.setInput(buffer,0,size);compressor.finish()
                val count=compressor.deflate(packed,0,size)
                if(compressor.finished()&&count in 1 until size){stored=count;data=packed}
                signal.throwIfCanceled()
            }
            val result=cipher(Cipher.ENCRYPT_MODE,key,header,index,total,size,stored).doFinal(data,0,stored)
            out.writeInt(size);if(header.version!=LEGACY_VERSION)out.writeInt(stored)
            out.write(result);total+=size;index++
            buffer.fill(0,0,size);size=0
            if(final)done=true
        }
        override fun write(value:Int) { check(!done);buffer[size++]=value.toByte();if(size==CHUNK)frame() }
        override fun write(bytes:ByteArray,offset:Int,length:Int) {
            if(offset<0||length<0||offset>bytes.size-length)throw IndexOutOfBoundsException()
            check(!done);var pos=offset;var left=length
            while(left>0){signal.throwIfCanceled();val n=minOf(left,CHUNK-size)
                bytes.copyInto(buffer,size,pos,pos+n);size+=n;pos+=n;left-=n
                if(size==CHUNK)frame()}
        }
        fun finish() { frame();frame(final=true);out.flush() }
        fun discard() { buffer.fill(0);packed.fill(0);compressor.end() }
    }
    private class Decrypted(val input:DataInputStream,val key:SecretKeySpec,val header:Header,
                            val signal:CancellationSignal):InputStream() {
        private var buffer=ByteArray(0)
        private var at=0
        private var index=0L
        private var total=0L
        private var done=false
        private fun fill():Boolean {
            if(at<buffer.size)return true
            if(done)return false
            signal.throwIfCanceled();buffer.fill(0)
            val count=input.readInt();require(count in 0..CHUNK&&total<=MAX_PLAIN-count){"Invalid encrypted checkpoint extent"}
            val stored=if(header.version==LEGACY_VERSION)count else input.readInt()
            require(if(count==0)stored==0 else stored in 1..count){"Invalid compressed checkpoint extent"}
            val sealed=ByteArray(stored+16).also(input::readFully)
            val clear=cipher(Cipher.DECRYPT_MODE,key,header,index,total,count,stored).doFinal(sealed)
            require(clear.size==stored)
            buffer=if(stored==count)clear else{
                val decoded=ByteArray(count);val inflater=java.util.zip.Inflater(true)
                try{
                    inflater.setInput(clear);var written=0
                    while(written<count&&!inflater.finished()){
                        signal.throwIfCanceled();val n=inflater.inflate(decoded,written,count-written)
                        require(n>0){"Incomplete compressed checkpoint frame"};written+=n
                    }
                    require(written==count&&inflater.finished()&&inflater.remaining==0){"Compressed checkpoint frame differs from its authenticated extent"}
                    decoded
                }finally{clear.fill(0);inflater.end()}
            }
            at=0;total+=count;index++
            if(count==0){require(input.read()==-1){"Data follows the authenticated checkpoint terminator"};done=true;return false}
            return true
        }
        override fun read():Int=if(fill())buffer[at++].toInt() and 255 else -1
        override fun read(bytes:ByteArray,offset:Int,length:Int):Int {
            if(offset<0||length<0||offset>bytes.size-length)throw IndexOutOfBoundsException()
            if(length==0)return 0
            if(!fill())return -1
            val n=minOf(length,buffer.size-at);buffer.copyInto(bytes,offset,at,at+n);at+=n;return n
        }
        fun finish(){require(read()==-1){"Unexpected encrypted checkpoint entries"};check(done)}
        fun discard(){buffer.fill(0)}
    }
    fun <T> encrypt(output:OutputStream,password:CharArray,signal:CancellationSignal,version:Int=VERSION,write:(DataOutputStream)->T):T {
        val random=SecureRandom();val header=header(ByteArray(16).also(random::nextBytes),ByteArray(8).also(random::nextBytes),version)
        val key=key(password,header,signal);val out=DataOutputStream(output);out.write(header.bytes)
        val stream=Encrypted(out,key,header,signal)
        try { val value=write(DataOutputStream(stream));stream.finish();return value }
        finally { stream.discard() }
    }
    fun <T> decrypt(input:InputStream,password:CharArray,signal:CancellationSignal,read:(DataInputStream)->T):T {
        val source=DataInputStream(input);val header=readHeader(source);val key=key(password,header,signal)
        val stream=Decrypted(source,key,header,signal)
        try { val value=read(DataInputStream(stream));stream.finish();return value }
        finally { stream.discard() }
    }
}
