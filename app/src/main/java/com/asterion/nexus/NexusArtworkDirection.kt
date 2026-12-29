package com.asterion.nexus

import org.json.JSONObject
import java.security.MessageDigest

/** Verify that the actual signed visual context course covered the entire
 * literal direction. Context pages are evidence of execution, not evidence
 * that every described concept was recognized or artistically realized. */
internal object NexusArtworkDirection{
    const val SCHEMA="asterion.artwork-complete-direction/1"
    private val p=NexusCorpusProtocol
    private fun hash(bytes:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    fun verify(instruction:String,answer:JSONObject):JSONObject{
        val proof=answer.getJSONObject("artworkCompleteDirection")
        require(proof.getString("schema")==SCHEMA&&proof.getString("suppliedInstructionSha256")==p.digest(instruction)&&
            p.sha.matches(proof.getString("sourceSha256"))&&!proof.getBoolean("inventedText")&&!proof.getBoolean("truncated")&&proof.getBoolean("actualLiteralFlowExecuted"))
        val sourceBytes=proof.getLong("sourceBytes")
        require(sourceBytes>=0)
        val ordinary=proof.getBoolean("ordinaryKnowledgeDirection")
        if(ordinary)require(instruction=="Original anime illustration"||instruction=="Original realistic photograph")
        val literal=if(ordinary)null else p.utf8(instruction).also{bytes->
            require(bytes.size.toLong()==sourceBytes&&proof.getString("sourceSha256")==hash(bytes))
        }
        val pages=proof.getJSONArray("pages");var covered=0L;var disjoint=0L;var bridges=0L
        val boundaries=mutableSetOf<Long>();val overlap=mutableListOf<Pair<Long,Long>>()
        for(i in 0 until pages.length()){
            val row=pages.getJSONObject(i);val start=row.getLong("startByte");val end=row.getLong("endByte")
            require(start in 0..sourceBytes&&end in start..sourceBytes&&row.getLong("tokenCount")>=2&&p.sha.matches(row.getString("literalSha256")))
            literal?.let{bytes->
                fun boundary(at:Long)=at==0L||at==bytes.size.toLong()||(bytes[at.toInt()].toInt() and 0xc0)!=0x80
                require(boundary(start)&&boundary(end)&&row.getString("literalSha256")==hash(bytes.copyOfRange(start.toInt(),end.toInt())))
            }
            if(row.getBoolean("bridge")){require(start<end);overlap.add(start to end);bridges++}
            else{require(start==covered&&(start<end||sourceBytes==0L&&disjoint==0L));covered=end;boundaries.add(end);disjoint++}
        }
        require(disjoint>0&&covered==sourceBytes&&bridges==proof.getLong("bridgePages")&&disjoint==proof.getLong("disjointPages")&&
            disjoint+bridges==proof.getLong("actualAcquiredEncoderPages")&&overlap.all{(a,z)->boundaries.any{it>a&&it<z}})
        val aux=proof.getLong("auxiliaryGlobalPages");val roster=proof.getLong("completeContextRosterPages")
        require(aux>=0&&roster>0&&(pages.length()==1&&aux==0L||pages.length()>1&&aux in (pages.length()-1).toLong()..pages.length().toLong()))
        answer.optJSONObject("artworkRelationalContext")?.let{
            require(it.optLong("literalDirectionAuxiliaryPages")==aux&&Math.addExact(it.getLong("totalPages"),aux)==roster)
        }
        return p.copy(proof)
    }
    fun completeContextPages(answer:JSONObject):Long{
        val relation=answer.getJSONObject("artworkRelationalContext")
        return Math.addExact(relation.getLong("totalPages"),relation.optLong("literalDirectionAuxiliaryPages",0L))
    }
}
