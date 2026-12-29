package com.asterion.nexus

import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** Exact UTF-8 literal and scalar-span verification for native-authored
 * semantic receipts, independent of any Android UI or owner preference. */
internal object NexusOriginalLiteralWitness {
    private val p=NexusCorpusProtocol
    private data class Span(val claim:JSONObject,val start:Long,val end:Long,val digest:MessageDigest=MessageDigest.getInstance("SHA-256"))
    /** Verify native scalar offsets against actual retained UTF-8 bytes,
     * including surrogate pairs, without loading a chapter into memory. */
    fun verified(file:File,offset:Long,bytes:Long,literalSha:String,claims:List<JSONObject>,check:()->Unit):List<JSONObject>{
        require(offset>=0&&bytes>0&&offset<=file.length()-bytes&&p.sha.matches(literalSha))
        if(claims.isEmpty())return emptyList()
        val spans=claims.map{claim->
            val range=claim.getJSONArray("span");require(range.length()==2)
            val a=range.getLong(0);val b=range.getLong(1);require(a>=0&&b>a&&p.sha.matches(claim.getString("spanSha256")))
            Span(claim,a,b)
        }.sortedBy{it.start}
        var index=0L;var next=0;val active=mutableListOf<Span>()
        RandomAccessFile(file,"r").use{source->
            source.seek(offset)
            val literal=MessageDigest.getInstance("SHA-256")
            val bounded=object:InputStream(){
                var remaining=bytes
                override fun read():Int {if(remaining==0L)return -1;val n=source.read();require(n>=0);remaining--;literal.update(n.toByte());return n}
                override fun read(buffer:ByteArray,off:Int,len:Int):Int{
                    if(len==0)return 0
                    if(remaining==0L)return -1
                    val n=source.read(buffer,off,minOf(len.toLong(),remaining).toInt())
                    require(n>0);remaining-=n;literal.update(buffer,off,n);return n
                }
            }
            val decoder=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            InputStreamReader(bounded,decoder).buffered().use{reader->
                while(true){
                    if(index%1024==0L)check()
                    val first=reader.read();if(first<0)break
                    val ch=first.toChar()
                    val cp=if(ch.isHighSurrogate()){val low=reader.read();require(low>=0&&low.toChar().isLowSurrogate());Character.toCodePoint(ch,low.toChar())}
                        else{require(!ch.isLowSurrogate());first}
                    while(next<spans.size&&spans[next].start==index){active.add(spans[next]);next++}
                    if(active.isNotEmpty()){
                        val bytes=p.utf8(String(Character.toChars(cp)))
                        active.forEach{it.digest.update(bytes)}
                    }
                    index++
                    val iterator=active.iterator()
                    while(iterator.hasNext()){
                        val span=iterator.next()
                        if(span.end==index){require(p.hex(span.digest.digest())==span.claim.getString("spanSha256")){"Native story claim differs from retained manuscript span"};iterator.remove()}
                    }
                }
            }
            require(p.hex(literal.digest())==literalSha){"Retained chapter differs from native literal digest"}
        }
        require(next==spans.size&&active.isEmpty()){"Native story claim exceeds exact chapter"}
        return spans.map{it.claim}
    }
}
