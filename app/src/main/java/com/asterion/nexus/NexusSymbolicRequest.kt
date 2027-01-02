package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Initial V2 manifests and signed E04 teaching labels. JSONObject.numberToString silently changes a
 * symbolic 1000.0 into integer 1000. The independent graph verifier binds
 * those kinds separately. Keep sorted keys and preserve the original numeric
 * kind without rewriting grants, older signed requests, or legacy samples.
 */
internal object NexusSymbolicRequest {
    /** Preserve numeric kinds for an independently reconstructed graph. */
    fun value(value:JSONObject):ByteArray=exact(value,NexusJournalWire.request)
    fun encode(staged: JSONObject): ByteArray {
        require(staged.getString("schema") == NexusCreatorSpans.SCHEMA)
        val rows = staged.getJSONArray("samples")
        require(rows.length() in 1..4096)
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            require(!row.has("fields") && NexusCorpusProtocol.sha.matches(row.getString("sampleSha256")))
        }
        return exact(staged,NexusJournalWire.request)
    }

    /** Fresh private studio Voice admission binds the authored graph's
     * exact typed literals, just like the already typed Writer/visual
     * enrollments. Do not recode historical signed frames: callers only
     * use this when creating a brand-new enrollment. */
    fun studioVoiceComponent(request:JSONObject):Boolean {
        val source=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        return request.getString("profile")=="E06"&&source.optString("purpose")=="private-component-study"&&
            source.optString("task")=="voice.waveform-continuation"&&source.optString("voiceCapacityEdition")=="nexus.voice.studio48k.v3"
    }
    fun encodeComponent(staged:JSONObject,typedTasks:Set<String>):ByteArray {
        val source=staged.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        return if(staged.getString("schema")==NexusCreatorSpans.SCHEMA&&(studioVoiceComponent(staged)||source.optString("task") in typedTasks))
            encode(staged) else NexusCorpusProtocol.utf8(NexusCorpusProtocol.canonical(staged))
    }

    /** Files compares E04 typed construction and correction records directly
     * to the untouched annotation document. Keep integral floats as floats
     * on those pages, both at staging and during independent resume replay. */
    private fun typedSample(request: JSONObject, row: JSONObject):Boolean {
        val fields=row.optJSONObject("fields")?:return false
        val assets=request.optJSONObject("proposal")?.optJSONObject("architecture")?.optJSONObject("source")
            ?.optJSONObject("ownedAssets")
        return when(request.opt("profile")){
            "E09"->assets?.optJSONObject("initialCreator")!=null
            "E04"->(fields.has("adjacency")||fields.has("editable"))&&assets?.optJSONObject("initialAnimation")!=null
            else->false
        }
    }

    data class Sample(val bytes:Int,val sha:String)

    /** Derive a descriptor without creating the page. The identical writer
     * is used for new pages only; every resume re-derives the byte identity
     * independently. Preserve canonical numeric formatting on legacy rows. */
    fun sample(request:JSONObject,row:JSONObject,remaining:Long=NexusJournalWire.SAMPLE.toLong(),
               output:OutputStream?=null,check:()->Unit={}):Sample {
        require(remaining>0L)
        val maximum=minOf(remaining,NexusJournalWire.SAMPLE.toLong()).toInt()
        val digest=MessageDigest.getInstance("SHA-256")
        var size=0
        var tokens=0
        val measured=object:OutputStream(){
            override fun write(value:Int)=write(byteArrayOf(value.toByte()),0,1)
            override fun write(data:ByteArray,offset:Int,length:Int){
                check()
                require(length in 0..(maximum-size)){"An observation exceeds the signed sample storage or Files wire limit"}
                output?.write(data,offset,length)
                digest.update(data,offset,length);size+=length
            }
            override fun flush(){output?.flush()}
        }
        emitObject(row,measured,typedSample(request,row),true){_,chars->
            if((tokens++ and 1023)==0)check()
            require(chars<=maximum){"An observation exceeds the signed sample storage or Files wire limit"}
        }
        check()
        require(size in 1..maximum)
        return Sample(size,NexusCorpusProtocol.hex(digest.digest()))
    }

    fun signed(value:JSONObject,maximum:Int=8 shl 20)=exact(value,maximum)
    private fun exact(staged: JSONObject,maximum:Int): ByteArray {
        // Count actual UTF-8 before extending the buffer. Do not keep a
        // request-sized StringBuilder, String and encoded copy all at once.
        val encoded = object : ByteArrayOutputStream() {
            override fun write(value: Int) {
                require(size() < maximum)
                super.write(value)
            }
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                require(length in 0..(maximum - size()))
                super.write(bytes, offset, length)
            }
        }
        stream(staged,encoded)
        NexusJournalWire.admit(encoded.size(), maximum)
        return encoded.toByteArray()
    }

    /** Same exact UTF-8 and typed numbers for an already bounded sink.
     * The caller owns the destination, cancellation and durability. */
    internal fun stream(staged: JSONObject,output:OutputStream,meter:((Int,Int)->Unit)?=null) {
        emitObject(staged,output,true,false,meter)
    }

    private fun emitObject(staged:JSONObject,output:OutputStream,typed:Boolean,sample:Boolean,
                           meter:((Int,Int)->Unit)?) {
        val text = OutputStreamWriter(output, Charsets.UTF_8).buffered()
        fun emit(x: Any, depth: Int) {
            require(depth <= 128)
            meter?.invoke(depth,if(x is String)x.length else 0)
            when (x) {
                is JSONObject -> {
                    text.append('{')
                    for ((i, key) in x.keys().asSequence().toList().sorted().withIndex()) {
                        meter?.invoke(depth,key.length)
                        if (i != 0) text.append(',')
                        text.append(JSONObject.quote(key)).append(':')
                        emit(x.get(key), depth + 1)
                    }
                    text.append('}')
                }
                is JSONArray -> {
                    text.append('[')
                    for (i in 0 until x.length()) {
                        if (i != 0) text.append(',')
                        emit(x.get(i), depth + 1)
                    }
                    text.append(']')
                }
                is Number -> {
                    if(typed)require(x.toDouble().isFinite() && (x is Long || x is Int || x is Double || x is Float ||
                        x is java.math.BigDecimal || x is java.math.BigInteger))
                    text.append(if(typed)x.toString()else JSONObject.numberToString(x))
                }
                is String -> {
                    // Quoting a multi-megabyte WAVE or image as one escaped
                    // string would allocate another complete payload. Lowercase
                    // hex never requires escaping, including on Android.
                    if(sample&&x.length>8192&&x.all{it in '0'..'9'||it in 'a'..'f'}){
                        text.append('"')
                        for(at in x.indices step 8192)text.write(x,at,minOf(8192,x.length-at))
                        text.append('"')
                    }else{
                        if(sample&&x.length>8192)NexusJournalWire.admit(x.length,NexusJournalWire.SAMPLE,16)
                        text.append(JSONObject.quote(x))
                    }
                }
                else -> text.append(NexusCorpusProtocol.canonical(x))
            }
        }
        emit(staged,0)
        text.flush()
    }
}
