package com.asterion.nexus

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** An unresolved proposal is a private, independently addressable literal,
 * never an effective published section. Only exact receipt and scratch bytes
 * can be rendered. Local editing of the scratch invalidates its read lease. */
internal object NexusWritingProposal {
    private const val PAGE=2048L
    data class Page(val text:String,val part:Long,val parts:Long)
    class Retained internal constructor(private val file:File,val sha:String,val bytes:Long){
        private val stamp=file.lastModified()
        fun read(part:Long,check:()->Unit):Page{
            fun current(){check();require(file.canonicalFile==file&&file.isFile&&file.length()==bytes&&file.lastModified()==stamp)}
            current()
            val page=RandomAccessFile(file,"r").use{input->
                fun edge(wanted:Long):Long{
                    var at=minOf(wanted,bytes)
                    while(at<bytes){input.seek(at);if((input.readUnsignedByte() and 0xc0)!=0x80)break;at++}
                    require(at-minOf(wanted,bytes)<=3L);return at
                }
                val nominal=(bytes-1)/PAGE+1
                val parts=if(nominal>1&&edge(Math.multiplyExact(nominal-1,PAGE))==bytes)nominal-1 else nominal
                require(part in 0 until parts)
                val first=edge(Math.multiplyExact(part,PAGE));val last=edge(Math.multiplyExact(part+1,PAGE))
                val extent=Math.toIntExact(last-first);require(extent in 1..(PAGE+3).toInt())
                val raw=ByteArray(extent);input.seek(first);input.readFully(raw)
                val text=String(raw,Charsets.UTF_8);require(text.toByteArray(Charsets.UTF_8).contentEquals(raw))
                Page(text,part,parts)
            }
            current();return page
        }
    }
    fun sources(record:JSONObject):Map<Int,JSONObject>{
        val changes=record.optJSONArray("propagatedSections")?:return emptyMap()
        val seen=hashSetOf<Int>();val proposals=linkedMapOf<Int,JSONObject>()
        for(i in 0 until changes.length()){
            val row=changes.getJSONObject(i);val section=row.getInt("section")-1
            require(section>=0&&seen.add(section))
            val candidate=row.optJSONObject("pendingDraft")?:continue
            val impact=row.getJSONObject("impact")
            require(impact.getString("schema")=="nexus.writing-impact/2"&&impact.getString("decision")=="unresolved"&&
                !impact.getBoolean("independentlyVerified")&&impact.getBoolean("draftEligible"))
            require(NexusCorpusProtocol.sha.matches(candidate.getString("literalSha256"))&&candidate.getLong("bytes")>0)
            proposals[section]=NexusCorpusProtocol.copy(candidate)
        }
        return proposals
    }
    fun source(record:JSONObject,section:Int)=sources(record)[section]
    fun open(base:File,source:JSONObject,check:()->Unit):Retained{
        require(base.isDirectory&&base.canonicalFile==base)
        val sha=source.getString("literalSha256");val extent=source.getLong("bytes")
        require(NexusWritingSectionScratch.retained(base,source,check)){"The exact retained proposal bytes are unavailable."}
        return Retained(NexusWritingSectionScratch.location(base,sha),sha,extent)
    }
}
