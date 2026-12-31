package com.asterion.nexus

import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Exact K06 screen-state samples have a fixed-size, content-addressed
 * private representation. A movie's duration is no longer its RAM grant.
 * Native integration remains sequential and passes its actual final state
 * between tiles. The completed immutable field can be reused after restart. */
internal object NexusResponsiveMotionPaging{
    private val p=NexusCorpusProtocol
    const val ROW_BYTES=2+16*16
    fun encode(row:Array<DoubleArray?>):ByteArray{
        require(row.size==16)
        val out=ByteBuffer.allocate(ROW_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        var mask=0
        for(i in row.indices)row[i]?.let{point->require(point.size==2&&point.all(Double::isFinite));mask=mask or (1 shl i)}
        out.putShort(mask.toShort())
        for(point in row){out.putDouble(point?.get(0)?:0.0);out.putDouble(point?.get(1)?:0.0)}
        return out.array()
    }
    fun decode(bytes:ByteArray):Array<DoubleArray?>{
        require(bytes.size==ROW_BYTES)
        val input=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);val mask=input.short.toInt() and 65535
        return Array(16){i->
            val x=input.double;val y=input.double
            require(x.isFinite()&&y.isFinite())
            if((mask and (1 shl i))==0){require(x==0.0&&y==0.0);null}else doubleArrayOf(x,y)
        }
    }
    private fun hash(file:File,bytes:Long,signal:CancellationSignal):String{
        require(file.isFile&&file.canonicalFile==file&&file.length()==bytes)
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{stream->val scratch=ByteArray(65536);var left=bytes
            while(left>0){signal.throwIfCanceled();val n=stream.read(scratch,0,minOf(left,scratch.size.toLong()).toInt())
                require(n>0);md.update(scratch,0,n);left-=n}
            require(stream.read()==-1)}
        return p.hex(md.digest())
    }
    private class Rows(private val source:File,override val size:Int):AbstractList<Array<DoubleArray?>>() {
        private var previous=-1;private var cached:Array<DoubleArray?>?=null
        @Synchronized override fun get(index:Int):Array<DoubleArray?>{
            require(index in 0 until size)
            if(previous==index)return checkNotNull(cached)
            val bytes=ByteArray(ROW_BYTES)
            RandomAccessFile(source,"r").use{file->file.seek(index.toLong()*ROW_BYTES);file.readFully(bytes)}
            return decode(bytes).also{previous=index;cached=it}
        }
    }
    private class Writer(private val file:RandomAccessFile,private val maximum:Int):AbstractMutableList<Array<DoubleArray?>>() {
        override var size=0
            private set
        override fun add(index:Int,element:Array<DoubleArray?>){
            require(index==size&&size<maximum);file.write(encode(element));size++
        }
        override fun get(index:Int):Array<DoubleArray?> = error("Native integration writes only new accepted samples")
        override fun set(index:Int,element:Array<DoubleArray?>):Array<DoubleArray?> = error("Immutable accepted state")
        override fun removeAt(index:Int):Array<DoubleArray?> = error("Immutable accepted state")
    }
    fun capture(directory:File,binding:String,frames:Int,signal:CancellationSignal,
                produce:(MutableList<Array<DoubleArray?>>)->NexusResponsiveMotion.Field):NexusResponsiveMotion.Field{
        require(p.sha.matches(binding)&&frames>=2)
        val dir=NexusAnimationTakes.directory(directory,binding)
        val receipt=File(dir,"receipt.json")
        val extent=Math.multiplyExact(frames.toLong(),ROW_BYTES.toLong())
        fun open():NexusResponsiveMotion.Field{
            require(receipt.isFile&&receipt.canonicalFile==receipt)
            val row=JSONObject(receipt.readText())
            require(row.getString("schema")=="e04.paged-native-motion/1"&&row.getString("binding")==binding&&
                row.getInt("frames")==frames&&row.getLong("bytes")==extent)
            val sha=row.getString("sha256");require(p.sha.matches(sha))
            val path=File(dir,sha);require(hash(path,extent,signal)==sha)
            val roster=row.getJSONObject("paths")
            val paths=roster.keys().asSequence().associateWith{id->roster.getInt(id).also{require(it in 0..15)}}
            require(paths.isNotEmpty())
            return NexusResponsiveMotion.Field(Rows(path,frames),paths)
        }
        if(receipt.isFile)return open()
        require(NexusPhoneBudget.spendable(dir)>=extent){"Free storage for the exact native Motion timeline"}
        val temporary=File.createTempFile("motion-",null,dir)
        try{
            val field=RandomAccessFile(temporary,"rw").use{out->
                val rows=Writer(out,frames);val field=produce(rows)
                require(field.positions===rows&&rows.size==frames&&out.length()==extent)
                out.fd.sync();field
            }
            val sha=hash(temporary,extent,signal)
            val path=File(dir,sha)
            NexusAnimationTakes.publishStage(temporary,path){require(hash(path,extent,signal)==sha)}
            val roster=JSONObject();for((id,index) in field.paths)roster.put(id,index)
            val row=JSONObject().put("schema","e04.paged-native-motion/1").put("binding",binding)
                .put("frames",frames).put("bytes",extent).put("sha256",sha).put("paths",roster)
            NexusAnimationTakes.write(receipt,p.utf8(p.canonical(row)))
            return open()
        }finally{temporary.delete()}
    }
}
