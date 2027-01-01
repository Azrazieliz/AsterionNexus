package com.asterion.nexus

import org.json.JSONArray
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Exact interleaved PCM24 and the pause preceding it; neither the WAV header
 * nor another phrase is part of this journal member. */
internal object NexusVoicePhraseAudio {
    private val p=NexusCorpusProtocol

    fun diskDigest(file:RandomAccessFile,start:Long,end:Long,block:ByteArray,check:()->Unit):String?{
        require(start>=44&&end>start&&block.isNotEmpty())
        check()
        if(file.length()<end)return null
        file.seek(start)
        val hash=MessageDigest.getInstance("SHA-256")
        var at=start
        try{
            while(at<end){
                check()
                val n=minOf(block.size.toLong(),end-at).toInt()
                file.readFully(block,0,n)
                hash.update(block,0,n)
                at+=n
            }
        }catch(_:EOFException){return null}
        return p.hex(hash.digest())
    }

    private fun encoded(start:Long,end:Long,silence:Long,samples:JSONArray,block:ByteArray,
                        check:()->Unit,accept:(Int)->Unit):String{
        val count=Math.addExact(silence,samples.length().toLong())
        require(start>=44&&silence>=0&&samples.length()>0&&block.size>=3&&
            end==Math.addExact(start,Math.multiplyExact(3L,count)))
        val hash=MessageDigest.getInstance("SHA-256")
        var at=0L
        while(at<count){
            check()
            val n=minOf((block.size/3).toLong(),count-at).toInt()
            val silent=minOf(n.toLong(),(silence-at).coerceAtLeast(0)).toInt()
            java.util.Arrays.fill(block,0,Math.multiplyExact(silent,3),0.toByte())
            // Silence may be minutes long. Write its actual zero PCM in
            // block operations instead of a per-sample Kotlin loop.
            for(i in silent until n){
                val source=at+i-silence
                val x=samples.getInt(source.toInt())
                require(x in -8388608..8388607)
                for(k in 0..2)block[3*i+k]=(x shr (8*k)).toByte()
            }
            check()
            val bytes=3*n
            hash.update(block,0,bytes)
            accept(bytes)
            at+=n
        }
        return p.hex(hash.digest())
    }

    fun write(file:RandomAccessFile,start:Long,end:Long,silence:Long,samples:JSONArray,block:ByteArray,
              check:()->Unit):String{
        file.seek(start)
        return encoded(start,end,silence,samples,block,check){file.write(block,0,it)}
            .also{require(file.filePointer==end)}
    }

    /** Read actual finalized bytes once, while rejoining every exact native
     * phrase, owner pause and clock. Do not bind a new file hash to stale
     * phrase evidence, even if a changed sample preserves the WAV extent. */
    fun finalizedDigest(file:RandomAccessFile,frames:Int,rate:Int,channels:Int,gap:Long,revision:String,
                        work:String,expectedChain:String,rows:JSONArray,pad:Int,block:ByteArray,
                        check:()->Unit):String=finalizedDigest(file,frames,rate,channels,gap,revision,work,expectedChain,
        rows.length(),rows::getJSONObject,pad,block,check)

    fun finalizedDigest(file:RandomAccessFile,frames:Int,rate:Int,channels:Int,gap:Long,revision:String,
                        work:String,expectedChain:String,count:Int,readRow:(Int)->org.json.JSONObject,pad:Int,block:ByteArray,
                        check:()->Unit,exactPause:((Int,Long)->Long)?=null):String{
        require(gap>=0L&&p.sha.matches(revision)&&p.sha.matches(work)&&p.sha.matches(expectedChain)&&
            count>0&&block.isNotEmpty())
        check()
        val left=NexusSoundWaveContainer.requireSavedExtent(frames.toLong(),channels,file.length(),pad.takeIf{it!=0})
        require(left==pad)
        val header=NexusSoundWaveContainer.expectedHeader(NexusArrangement.header(frames,rate,channels),pad)
        val whole=MessageDigest.getInstance("SHA-256")
        file.seek(0)
        val read=ByteArray(header.size).also(file::readFully)
        require(read.contentEquals(header)){"The final Voice WAV header changed."}
        whole.update(read)
        val stride=3L*channels
        var end=0L
        var chain=work
        for(i in 0 until count){
            check()
            val row=readRow(i)
            val silence=exactPause?.invoke(i,gap)?:if(i==0)0L else gap
            require(silence>=0L)
            val start=Math.addExact(end,silence)
            val n=p.integer(row.getJSONObject("timeline"),"end",1L,frames.toLong())
            require(row.get("revision")==revision&&row.getInt("channels")==channels&&row.getInt("sampleRate")==rate&&
                row.get("previous")==chain&&p.sha.matches(row.getString("request"))&&
                row.getLong("offset")==file.filePointer&&file.filePointer==44L+end*stride&&
                row.getLong("startFrame")==start&&start<=frames-n){
                "The final Voice phrase clock differs from its retained render."
            }
            val piece=MessageDigest.getInstance("SHA-256")
            val artist=row.optJSONObject("artistVoiceEnvelopeObservation")
            val dialogue=row.has("speaker")&&row.has("turn")
            val phraseOnly=if(artist==null&&!dialogue)null else MessageDigest.getInstance("SHA-256")
            fun range(bytes:Long,silent:Boolean){
                var missing=bytes
                while(missing>0L){
                    check()
                    val count=minOf(missing,block.size.toLong()).toInt()
                    file.readFully(block,0,count)
                    if(silent)for(k in 0 until count)require(block[k]==0.toByte()){
                        "The final Voice pause changed. Resume the same take to restore it."
                    }
                    whole.update(block,0,count)
                    piece.update(block,0,count)
                    if(!silent)phraseOnly?.update(block,0,count)
                    missing-=count
                }
            }
            range(silence*stride,true)
            range(n*stride,false)
            require(p.hex(piece.digest())==row.getString("pcmDigest")){
                "The final Voice samples changed. Resume the same take to restore the phrase."
            }
            val actualPhrase=phraseOnly?.let{p.hex(it.digest())}
            if(dialogue)require(actualPhrase==row.getJSONObject("voiceContinuity").getJSONObject("body").getString("lastPcmSha256")){
                "The dialogue speaker's native acoustic state differs from its actual delivered samples."
            }
            if(artist!=null){
                require(artist.getString("policy")==NexusVoiceArtistEnvelope.POLICY&&artist.getString("wavSha256")==row.getString("wavSha256")&&
                    artist.getLong("frames")==n&&artist.getInt("channels")==channels&&artist.getInt("sampleRate")==rate&&
                    actualPhrase==artist.getString("pcmSha256")){
                    "The delivered Artist voice observation no longer matches the exact selected phrase PCM."
                }
            }
            end=start+n
            chain=p.digest(row)
        }
        check()
        require(end==frames.toLong()&&chain==expectedChain&&file.filePointer==44L+end*stride)
        if(pad!=0){
            require(file.readUnsignedByte()==0){"The final Voice WAV pad changed."}
            whole.update(0.toByte())
        }
        require(file.filePointer==NexusSoundWaveContainer.alignedBytes(frames.toLong(),channels)&&file.read()==-1)
        check()
        return p.hex(whole.digest())
    }

    /** A legacy signed prefix can be interrupted while replacing its
     * unchanged sample-clock header; both exact representations still
     * identify the same PCM. No other header can adopt that journal. */
    fun resumeHeader(file:RandomAccessFile,header:ByteArray,legacy:ByteArray?,check:()->Unit){
        require(header.size==44&&(legacy==null||legacy.size==44))
        file.seek(0)
        val found=ByteArray(header.size).also(file::readFully)
        if(found.contentEquals(header))return
        require(legacy!=null&&found.contentEquals(legacy)){"The saved Voice edit has a different WAV clock."}
        check()
        file.seek(0);file.write(header)
    }

    /** A RIFF header change is not a changed performance. Compare only
     * the admitted sample ranges, excluding both takes' pauses and pad. */
    fun differs(a:File,at:Long,b:File,bt:Long,count:Long,check:()->Unit):Boolean{
        require(at>=44L&&bt>=44L&&count>0L)
        val left=ByteArray(32768)
        val right=ByteArray(left.size)
        RandomAccessFile(a,"r").use{first->
            RandomAccessFile(b,"r").use{second->
                require(at<=first.length()-count&&bt<=second.length()-count)
                first.seek(at);second.seek(bt)
                var remaining=count
                while(remaining>0){
                    check()
                    val n=minOf(remaining,left.size.toLong()).toInt()
                    first.readFully(left,0,n);second.readFully(right,0,n)
                    check()
                    if(!java.util.Arrays.equals(left,0,n,right,0,n))return true
                    remaining-=n
                }
            }
        }
        return false
    }

    fun restore(file:RandomAccessFile,start:Long,end:Long,silence:Long,samples:JSONArray,block:ByteArray,
                expected:String,check:()->Unit,authorize:()->Unit){
        require(p.sha.matches(expected))
        // Do not write anything if the native replay differs. The existing
        // checkpoint and any good neighbouring phrases remain authoritative.
        require(encoded(start,end,silence,samples,block,check){}==expected){
            "The original Voice samples could not be reproduced. The saved progress was kept."
        }
        authorize()
        check()
        require(write(file,start,end,silence,samples,block,check)==expected)
        file.fd.sync()
        require(diskDigest(file,start,end,block,check)==expected){
            "The restored phrase could not be verified on disk. Resume the same take."
        }
    }
}
