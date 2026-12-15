package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.security.MessageDigest

/** The local comparison's operator proof predates the typed native proof.
 * Keep those two encodings separate. References and evaluator evidence are
 * not needed to replay the already accepted local measurements. */
internal object NexusComparisonRecord {
    private val p=NexusCorpusProtocol
    internal const val PROJECTED_ARM=4096L

    /** Equivalent to p.digest(report), or for a detached operator signature
     * p.digest(p.copy(report).apply{remove("proof")}). No copy of the entire
     * signed tree, canonical String or UTF-8 buffer is made. Android's old
     * copy round-trip can normalize a numeric scalar (notably negative zero).
     * Retain it on this path only, never in the evaluator statement itself. */
    fun digest(report:JSONObject,detached:Boolean=false):String{
        val sha=MessageDigest.getInstance("SHA-256")
        val sink=object:OutputStream(){
            override fun write(value:Int){sha.update(value.toByte())}
            override fun write(bytes:ByteArray,offset:Int,length:Int){sha.update(bytes,offset,length)}
        }
        OutputStreamWriter(sink,Charsets.UTF_8).buffered().use{out->
            fun emit(value:Any,depth:Int){
                require(depth<=128)
                when(value){
                    is JSONObject->{
                        out.append('{')
                        var first=true
                        for(k in value.keys().asSequence().toList().sorted()){
                            if(detached&&depth==0&&k=="proof")continue
                            if(!first)out.append(',')
                            first=false
                            out.append(JSONObject.quote(k)).append(':')
                            emit(value.get(k),depth+1)
                        }
                        out.append('}')
                    }
                    is JSONArray->{
                        out.append('[')
                        for(i in 0 until value.length()){
                            if(i>0)out.append(',')
                            emit(value.get(i),depth+1)
                        }
                        out.append(']')
                    }
                    is Number->{
                        val normalized=if(detached&&value !is Int&&value !is Long)
                            p.copy(JSONObject().put("n",value)).get("n") else value
                        out.append(p.canonical(normalized))
                    }
                    else->out.append(p.canonical(value))
                }
            }
            emit(report,0)
        }
        return p.hex(sha.digest())
    }

    /** Price the actual retained case representation before accepting a new
     * row. Keep space for continued identity metadata and a domain-specific
     * number of observation slots. Exact output and signed campaign limits
     * are still enforced on every receipt, never increased by this estimate. */
    fun admit(spec:JSONObject,profile:String){
        val cases=spec.getJSONArray("cases")
        val visual=profile=="E01"||profile=="E02"
        var arms=0L
        for(i in 0 until cases.length()){
            val row=cases.getJSONObject(i)
            val steps=when{
                !visual->Math.multiplyExact(2L,NexusPairedDecision.streams(profile).toLong())
                row.getString("purpose")=="diagnostic"->16L // eight actual swaps, two seeds
                row.has("width")->8L // original grid and final canvas on each side
                else->4L
            }
            arms=Math.addExact(arms,steps)
        }
        var extent=0L
        val destination=object:OutputStream(){
            override fun write(n:Int){extent=Math.addExact(extent,1L)}
            override fun write(buffer:ByteArray,offset:Int,length:Int){extent=Math.addExact(extent,length.toLong())}
        }
        NexusIntegratedControl.write(destination,spec)
        val growth=Math.multiplyExact(cases.length().toLong(),if(visual)204L else 136L)
        val retained=Math.addExact(extent,growth) // sha256 identities that cannot be reused as novel
        val measurements=Math.multiplyExact(arms,PROJECTED_ARM)
        require(retained<=NexusJournalWire.request/2L&&
            Math.addExact(retained,measurements)<=NexusReviewStatements.window().toLong()){
            "The complete protected set and projected measurements no longer fit this phone’s review journals. Existing protections were kept."
        }
    }

    /** Only measurement objects are mutated by replay and raster audit.
     * Each retains the old copy normalization and independent ownership. */
    fun measurements(report:JSONObject):JSONObject{
        val rows=report.getJSONArray("measurements")
        val data=JSONArray()
        for(i in 0 until rows.length())data.put(p.copy(rows.getJSONObject(i)))
        return JSONObject().put("measurements",data).apply{
            for(key in listOf("beforeRevision","afterRevision"))if(report.has(key))put(key,report.getString(key))
            report.optJSONObject("capacityMigration")?.let{put("capacityMigration",p.copy(it))}
        }
    }
}
