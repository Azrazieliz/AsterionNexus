package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.SystemClock
import org.json.JSONObject
import java.io.DataInputStream
import java.security.DigestInputStream
import java.security.MessageDigest

/** Compare actual straight RGBA, including alpha, in the signed original
 * rectangle and its complement. No bitmap or unbounded row is allocated. */
internal object NexusCanvasEditEvidence {
    private val p=NexusCorpusProtocol
    const val POLICY="replace-rect-keep-outside-rgba/1"

    fun crop(record:JSONObject,width:Int,height:Int):NexusCanvasCrop{
        val fields=listOf("left","top","right","bottom")
        require(record.keys().asSequence().toSet()==(fields+"policy").toSet()&&record.get("policy")==POLICY)
        val crop=checkNotNull(NexusCanvasCrop.parse(fields.map{record.get(it) as Int}.joinToString(" "),width,height))
        require(crop.area<width.toLong()*height)
        return crop
    }

    internal class Partition(w:Int,h:Int,val crop:NexusCanvasCrop){
        private val row=w*4L
        private val total=row*h
        private val left=crop.left*4L
        private val right=crop.right*4L
        private var position=0L
        private val area=MessageDigest.getInstance("SHA-256")
        private val outside=MessageDigest.getInstance("SHA-256")

        init{
            require(w>0&&h>0&&crop.left>=0&&crop.top>=0&&crop.right<=w&&crop.bottom<=h&&
                crop.left<crop.right&&crop.top<crop.bottom&&crop.area<w.toLong()*h)
        }

        fun add(bytes:ByteArray,offset:Int,length:Int){
            require(length in 0..bytes.size&&offset in 0..bytes.size-length&&length<=total-position)
            var cursor=offset
            val end=offset+length
            while(cursor<end){
                val x=position%row
                val y=position/row
                val insideRow=y>=crop.top&&y<crop.bottom
                val inside=insideRow&&x>=left&&x<right
                val stop=when{
                    !insideRow||x>=right->row
                    x<left->left
                    else->right
                }
                val n=minOf((end-cursor).toLong(),stop-x).toInt()
                (if(inside)area else outside).update(bytes,cursor,n)
                cursor+=n;position+=n
            }
        }

        fun result():Pair<String,String>{
            require(position==total)
            return p.hex(outside.digest()) to p.hex(area.digest())
        }
    }

    fun verify(c:Context,previous:NexusCreativeMedia.Asset,edited:NexusCreativeMedia.Asset,
               crop:NexusCanvasCrop,signal:CancellationSignal){
        require(previous.mime=="image/png"&&edited.mime=="image/png"&&p.same(previous.format,edited.format)&&
            edited.detail.getString("editedSource")==previous.sha)
        val w=previous.format.getInt("width")
        val h=previous.format.getInt("height")
        var readiness=0L
        fun check(){
            signal.throwIfCanceled()
            val now=SystemClock.elapsedRealtime()
            if(now>=readiness){NexusPhoneBudget.ready(c,signal);readiness=now+750}
        }
        fun scan(asset:NexusCreativeMedia.Asset):Pair<String,String>{
            val partition=Partition(w,h,crop)
            val actual=MessageDigest.getInstance("SHA-256")
            require(asset.file.isFile&&asset.file.canonicalFile==asset.file)
            DataInputStream(DigestInputStream(asset.file.inputStream().buffered(65536),actual)).use{
                NexusCanvasPngProof.decode(it,w,h,partition::add,::check)
                require(it.read()==-1)
            }
            require(p.hex(actual.digest())==asset.sha)
            return partition.result()
        }
        val former=scan(previous)
        val current=scan(edited)
        require(former.first==current.first&&former.second!=current.second){
            "The signed rectangle must change, and every protected pixel must remain exact."
        }
    }
}
