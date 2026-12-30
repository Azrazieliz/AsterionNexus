package com.asterion.nexus

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.charset.CodingErrorAction
import kotlin.math.*

/** Pinned multilingual Whisper-small translated decoding. No network,
 * microphone, guessed dialogue or synthetic subtitle timestamp fallback.
 * The caller owns authenticated source PCM, model asset custody and jobs. */
internal class NexusWhisperOfflineEngine private constructor(
    private val encoder:OrtSession,private val decoder:OrtSession,
    private val vocab:Array<String?>,private val languageIds:Map<Int,String>,private val suppressed:IntArray,
    private val maxInitial:Int, private val maxTokens:Int
):Closeable{
    data class Cue(val fromSample:Int,val untilSample:Int,val text:String,val confidence:Double)
    data class Decoded(val cues:List<Cue>,val consumedSamples:Int,val language:String,val noSpeech:Boolean,val confidence:Double)
    private val env=OrtEnvironment.getEnvironment()
    private val cacheNames=decoder.inputNames.filter{it.startsWith("past_key_values.")}.sorted()
    private val emptyCache=OnnxTensor.createTensor(env,FloatBuffer.allocate(0),longArrayOf(1,12,0,64))
    private val frontend=Frontend()
    private val byteMap=IntArray(512){-1}.also{map->
        val direct=(33..126).toSet()+(161..172).toSet()+(174..255).toSet()
        var omitted=0
        for(b in 0..255){val code=if(b in direct)b else 256+omitted++;map[code]=b}
    }
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Offline subtitle generation interrupted")}
    private fun decodeText(ids:List<Int>):String {
        val bytes=ByteArrayOutputStream()
        for(id in ids){
            val token=checkNotNull(vocab[id]){"Unknown Whisper text token"}
            for(c in token){val value=byteMap.getOrElse(c.code){-1};require(value>=0){"Unsupported tokenizer byte escape"};bytes.write(value)}
        }
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString().trim()
    }
    private fun tensor(result:OrtSession.Result,name:String)=result.get(name).orElseThrow{IllegalStateException("Whisper output absent: $name")} as OnnxTensor
    private fun logits(result:OrtSession.Result):FloatArray{
        val value=tensor(result,"logits").floatBuffer
        require(value.limit()>=VOCAB&&value.limit()%VOCAB==0)
        val out=FloatArray(VOCAB);value.position(value.limit()-VOCAB);value.get(out)
        require(out.all{it.isFinite()}){"Non-finite Whisper logits"}
        return out
    }
    private fun call(ids:LongArray,hidden:OnnxTensor,previous:OrtSession.Result?,cross:OrtSession.Result?,
                     stop:()->Boolean):OrtSession.Result{
        active(stop)
        OnnxTensor.createTensor(env,arrayOf(ids)).use{tokens->
            OnnxTensor.createTensor(env,booleanArrayOf(previous!=null)).use{branch->
                val feed=HashMap<String,OnnxTensor>(51)
                feed["input_ids"]=tokens;feed["encoder_hidden_states"]=hidden;feed["use_cache_branch"]=branch
                for(key in cacheNames){
                    val cache=if(key.contains(".encoder."))cross else previous
                    feed[key]=if(cache==null)emptyCache else tensor(cache,key.replace("past_key_values.","present."))
                }
                return decoder.run(feed)
            }
        }
    }
    private fun logsum(values:FloatArray,from:Int,until:Int):Double{
        var high=Double.NEGATIVE_INFINITY
        for(i in from until until)high=max(high,values[i].toDouble())
        if(!high.isFinite())return high
        var sum=0.0
        for(i in from until until)sum+=exp(values[i]-high)
        return high+ln(sum)
    }
    private fun mask(values:FloatArray,from:Int,until:Int){java.util.Arrays.fill(values,from.coerceIn(0,VOCAB),until.coerceIn(0,VOCAB),Float.NEGATIVE_INFINITY)}
    /** Timestamp logits follow Whisper's paired-boundary grammar. The
     * source's actual final sample bounds the model's padded context. */
    private fun select(raw:FloatArray,seq:List<Int>,actualSamples:Int):Int{
        val l=raw.clone()
        for(id in suppressed)if(id in l.indices)l[id]=Float.NEGATIVE_INFINITY
        l[NO_TIMESTAMPS]=Float.NEGATIVE_INFINITY
        val lastAllowed=TS+actualSamples/320
        mask(l,lastAllowed+1,VOCAB)
        if(seq.isEmpty()){
            mask(l,0,TS)
            mask(l,TS+maxInitial+1,VOCAB)
        }else{
            val last=seq.last()>=TS
            val penultimate=seq.size<2||seq[seq.lastIndex-1]>=TS
            if(last){
                if(penultimate)mask(l,TS,VOCAB)else mask(l,0,EOT)
            }
            val recent=seq.lastOrNull{it>=TS}
            if(recent!=null){
                val lower=if(last&&!penultimate)recent else recent+1
                mask(l,TS,lower)
            }
            var maxText=Double.NEGATIVE_INFINITY
            for(i in 0 until TS)maxText=max(maxText,l[i].toDouble())
            if(logsum(l,TS,VOCAB)>maxText)mask(l,0,TS)
        }
        var best=-1;var high=Float.NEGATIVE_INFINITY
        for(i in l.indices)if(l[i]>high){high=l[i];best=i}
        require(best>=0&&high.isFinite()){"Whisper produced no valid timestamped next token"}
        return best
    }
    @Synchronized fun recognize(samples:FloatArray,stop:()->Boolean):Decoded{
        require(samples.isNotEmpty()&&samples.size<=480000&&samples.all{it.isFinite()&&it in -1.001f..1.001f})
        active(stop)
        // Independently observed digital silence: there is no speech to
        // transcribe and no invented cue. Do not silently drop noisy audio.
        if(samples.all{abs(it)<=1f/32768f})return Decoded(emptyList(),samples.size,"und",true,1.0)
        val mel=frontend.transform(samples,stop)
        OnnxTensor.createTensor(env,FloatBuffer.wrap(mel),longArrayOf(1,80,3000)).use{features->
            encoder.run(mapOf("input_features" to features)).use{enc->
                active(stop)
                val hidden=tensor(enc,"last_hidden_state")
                val language:String;val languageId:Int;val noSpeech:Double
                call(longArrayOf(SOT.toLong()),hidden,null,null,stop).use{first->
                    val l=logits(first)
                    languageId=languageIds.keys.maxByOrNull{l[it]}?:error("Whisper language inventory absent")
                    language=checkNotNull(languageIds[languageId])
                    noSpeech=exp(l[NO_SPEECH]-logsum(l,0,VOCAB))
                }
                val rms=sqrt(samples.sumOf{it.toDouble()*it}/samples.size)
                if(noSpeech>0.95&&rms<0.003)
                    return Decoded(emptyList(),samples.size,language,true,noSpeech)
                var cross:OrtSession.Result?=null
                var current:OrtSession.Result?=null
                try{
                    // The initial result owns the fixed cross-attention cache
                    // for this exact input. Subsequent result objects own only
                    // the advancing self cache; close immediately after use.
                    cross=call(longArrayOf(SOT.toLong(),languageId.toLong(),TRANSLATE.toLong()),hidden,null,null,stop)
                    current=cross
                    val sequence=ArrayList<Int>()
                    val probabilities=ArrayList<Double>()
                    for(i in 0 until maxTokens-3){
                        active(stop)
                        val l=logits(checkNotNull(current))
                        val token=select(l,sequence,samples.size)
                        sequence.add(token)
                        probabilities.add(exp(l[token]-logsum(l,0,VOCAB)))
                        if(token==EOT)break
                        val next=call(longArrayOf(token.toLong()),hidden,current,cross,stop)
                        if(current!==cross)current?.close()
                        current=next
                    }
                    val result=ArrayList<Cue>();val words=ArrayList<Int>();val scores=ArrayList<Double>()
                    var start:Int?=null
                    var consumed=0
                    for(i in sequence.indices){
                        val id=sequence[i]
                        when{
                            id==EOT->break
                            id>=TS->{
                                val point=Math.multiplyExact(id-TS,320)
                                require(point in 0..samples.size)
                                if(start==null){require(point>=consumed);start=point}
                                else{
                                    require(words.isNotEmpty()&&point>start){"Whisper emitted incomplete or non-increasing cue timestamps"}
                                    val text=decodeText(words)
                                    require(text.isNotBlank()&&text.none{it.isISOControl()&&it!='\n'&&it!='\t'}){"Unreadable Whisper output"}
                                    val confidence=exp(scores.sumOf{ln(it.coerceAtLeast(1e-300))}/scores.size)
                                    require(confidence.isFinite()&&confidence>0){"Invalid Whisper confidence"}
                                    result.add(Cue(start,point,text,confidence))
                                    consumed=point;words.clear();scores.clear();start=null
                                }
                            }
                            id<EOT->{require(start!=null){"Whisper text has no observed start timestamp"};words.add(id);scores.add(probabilities[i])}
                            else->error("Unsupported Whisper control token in dialogue")
                        }
                    }
                    // If the model reaches its true token/context boundary,
                    // return only the complete timestamped prefix. The caller
                    // advances by that exact extent and decodes the remainder.
                    require(result.isNotEmpty()&&consumed>0){"No complete timestamped English dialogue recognized"}
                    val confidence=exp(result.sumOf{ln(it.confidence.coerceAtLeast(1e-300))}/result.size)
                    return Decoded(result,consumed,language,false,confidence)
                }finally{
                    if(current!==cross)current?.close()
                    cross?.close()
                }
            }
        }
    }
    override fun close(){try{emptyCache.close()}finally{try{decoder.close()}finally{encoder.close()}}}

    /** Actual Whisper frontend: 16kHz, 400-sample periodic Hann, 160
     * hop, reflected 30-second padded audio, Slaney-normalized log-Mel
     * filters, dynamic-range normalization. 400-point mixed-radix
     * DFT decomposes into sixteen 25-point transforms and recombination. */
    private class Frontend {
        private val window=FloatArray(400){i->(0.5-0.5*cos(2*PI*i/400)).toFloat()}
        private val cos25=FloatArray(25*25){i->cos(-2*PI*(i/25)*(i%25)/25).toFloat()}
        private val sin25=FloatArray(25*25){i->sin(-2*PI*(i/25)*(i%25)/25).toFloat()}
        private val cosMix=FloatArray(201*16){i->cos(-2*PI*(i/16)*(i%16)/400).toFloat()}
        private val sinMix=FloatArray(201*16){i->sin(-2*PI*(i/16)*(i%16)/400).toFloat()}
        private data class Band(val first:Int,val weights:FloatArray)
        private fun mel(f:Double)=if(f<1000)f/(200.0/3) else 15+ln(f/1000)/(ln(6.4)/27)
        private fun hz(m:Double)=if(m<15)m*(200.0/3) else 1000*exp(ln(6.4)/27*(m-15))
        private val bands=Array(80){i->
            val edges=DoubleArray(82){j->hz(mel(8000.0)*j/81)}
            val all=FloatArray(201){k->
                val f=k*40.0
                (max(0.0,min((f-edges[i])/(edges[i+1]-edges[i]),(edges[i+2]-f)/(edges[i+2]-edges[i+1])))*
                    (2/(edges[i+2]-edges[i]))).toFloat()
            }
            val first=all.indexOfFirst{it>0f};val last=all.indexOfLast{it>0f}
            require(first>=0);Band(first,all.copyOfRange(first,last+1))
        }
        fun transform(audio:FloatArray,stop:()->Boolean):FloatArray{
            val result=FloatArray(80*3000)
            val frame=FloatArray(400);val re=FloatArray(16*25);val im=FloatArray(16*25);val power=FloatArray(201)
            var high=Float.NEGATIVE_INFINITY
            for(t in 0 until 3000){
                if(t%16==0&&(stop()||Thread.currentThread().isInterrupted))throw InterruptedIOException("Subtitle spectral acquisition interrupted")
                for(i in 0 until 400){
                    val raw=t*160+i-200
                    val reflect=if(raw<0)-raw else if(raw>=480000)959998-raw else raw
                    frame[i]=(if(reflect<audio.size)audio[reflect]else 0f)*window[i]
                }
                for(n in 0 until 16)for(k in 0 until 25){
                    var a=0f;var b=0f;val at=k*25
                    for(j in 0 until 25){val x=frame[n+16*j];a+=x*cos25[at+j];b+=x*sin25[at+j]}
                    re[n*25+k]=a;im[n*25+k]=b
                }
                for(k in 0..200){
                    var a=0f;var b=0f;val at=k*16;val rem=k%25
                    for(n in 0 until 16){
                        val r=re[n*25+rem];val q=im[n*25+rem];val u=cosMix[at+n];val v=sinMix[at+n]
                        a+=r*u-q*v;b+=r*v+q*u
                    }
                    power[k]=a*a+b*b
                }
                for(m in bands.indices){
                    val band=bands[m];var value=0f
                    for(i in band.weights.indices)value+=power[band.first+i]*band.weights[i]
                    val log=log10(max(value,1e-10f));result[m*3000+t]=log;high=max(high,log)
                }
            }
            require(high.isFinite())
            for(i in result.indices)result[i]=(max(result[i],high-8f)+4f)/4f
            return result
        }
    }
    companion object{
        private const val EOT=50257
        private const val SOT=50258
        private const val TRANSLATE=50358
        private const val NO_SPEECH=50362
        private const val NO_TIMESTAMPS=50363
        private const val TS=50364
        private const val VOCAB=51865
        fun open(directory:File,stop:()->Boolean):NexusWhisperOfflineEngine{
            fun active(){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Subtitle model opening interrupted")}
            active()
            val config=JSONObject(File(directory,"config.json").readText(Charsets.UTF_8))
            val generation=JSONObject(File(directory,"generation_config.json").readText(Charsets.UTF_8))
            val pre=JSONObject(File(directory,"preprocessor_config.json").readText(Charsets.UTF_8))
            require(config.getString("model_type")=="whisper"&&config.getInt("vocab_size")==VOCAB&&
                config.getInt("decoder_layers")==12&&config.getInt("decoder_attention_heads")==12&&
                config.getInt("d_model")==768&&config.getInt("num_mel_bins")==80&&
                pre.getInt("sampling_rate")==16000&&pre.getInt("n_fft")==400&&pre.getInt("hop_length")==160)
            val tokenizer=JSONObject(File(directory,"tokenizer.json").readText(Charsets.UTF_8))
            val tokens=tokenizer.getJSONObject("model").getJSONObject("vocab")
            val vocab=arrayOfNulls<String>(VOCAB)
            for(token in tokens.keys()){val id=tokens.getInt(token);require(id in 0 until VOCAB&&vocab[id]==null);vocab[id]=token}
            val languages=generation.getJSONObject("lang_to_id")
            val lang=languages.keys().asSequence().associate{languages.getInt(it) to it.removePrefix("<|").removeSuffix("|>")}
            val suppress=generation.getJSONArray("suppress_tokens").let{a->IntArray(a.length()){a.getInt(it)}}
            require(lang.isNotEmpty()&&lang.keys.all{it in SOT+1 until TRANSLATE}&&generation.getInt("eos_token_id")==EOT&&
                generation.getJSONObject("task_to_id").getInt("translate")==TRANSLATE)
            var encoder:OrtSession?=null;var decoder:OrtSession?=null
            try{
                OrtSession.SessionOptions().use{options->
                    options.setIntraOpNumThreads(3);options.setInterOpNumThreads(1)
                    val env=OrtEnvironment.getEnvironment()
                    encoder=env.createSession(File(directory,"encoder.onnx").absolutePath,options);active()
                    decoder=env.createSession(File(directory,"decoder.onnx").absolutePath,options);active()
                }
                val enc=checkNotNull(encoder);val dec=checkNotNull(decoder)
                val expected=mutableSetOf("input_ids","encoder_hidden_states","use_cache_branch")
                val outputs=mutableSetOf("logits")
                for(layer in 0 until 12)for(branch in listOf("decoder","encoder"))for(kind in listOf("key","value")){
                    expected.add("past_key_values.$layer.$branch.$kind");outputs.add("present.$layer.$branch.$kind")
                }
                require(enc.inputNames==setOf("input_features")&&enc.outputNames==setOf("last_hidden_state")&&
                    dec.inputNames==expected&&dec.outputNames==outputs){"Pinned Whisper graph contract differs"}
                return NexusWhisperOfflineEngine(enc,dec,vocab,lang,suppress,generation.getInt("max_initial_timestamp_index"),generation.getInt("max_length"))
            }catch(t:Throwable){runCatching{decoder?.close()};runCatching{encoder?.close()};throw t}
        }
    }
}
