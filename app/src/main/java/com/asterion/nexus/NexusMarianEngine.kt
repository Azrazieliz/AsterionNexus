package com.asterion.nexus

import com.asterion.nexus.NexusProseContext.Candidate
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

internal object NexusSentencePiece{
    init{System.loadLibrary("nexus_sentencepiece")}
    external fun open(path:ByteArray):Long
    external fun encode(handle:Long,input:ByteArray):Array<ByteArray>
    external fun decode(handle:Long,input:Array<ByteArray>):ByteArray
    external fun close(handle:Long)
}
internal class NexusMarianEngine private constructor(
    private val source:Long,private val target:Long,
    private val encoder:OrtSession,private val decoder:OrtSession,
    private val vocabulary:Map<String,Long>,private val reverse:Map<Long,String>,
    private val eos:Long,private val unknown:Long,
    private val sourcePrefix:LongArray,private val targetPrefix:List<Long>,private val suppressed:Set<Long>,
    val identity:String
):Closeable{
    private val env=OrtEnvironment.getEnvironment()
    private fun ids(text:String):LongArray=NexusSentencePiece.encode(source,text.toByteArray(Charsets.UTF_8))
        .map{vocabulary[String(it,Charsets.UTF_8)]?:unknown}.toLongArray()
    fun fitsContext(text: String): Boolean = ids(text).size in 1..224
    // A contextual acquisition span is not a permanent source limit: leave
    // room for the previous source/English and following exact source.
    fun fitsEditionSpan(text:String):Boolean=ids(text).size in 1..96
    fun fitsLookahead(text:String):Boolean=ids(text).size in 1..32
    fun translate(text:String,stop:()->Boolean):String{
        if(text.isBlank())return text
        val translated=completed(text,stop,all=false).first().english
        check(translated.isNotBlank()&&translated!=text.trim()){"Empty or unchanged translation"}
        return translated
    }
    private fun decode(tokens:List<Long>):String{
        val pieces=tokens.map{reverse[it]?.toByteArray(Charsets.UTF_8)?:error("Unknown output token")}
        return String(NexusSentencePiece.decode(target,pieces.toTypedArray()),Charsets.UTF_8).trim()
    }
    private fun completed(text:String,stop:()->Boolean,all:Boolean=true):List<Candidate>{
        val input=ids(text)
        require(input.isNotEmpty()&&input.size<=224){"Translation segment exceeds model input budget"}
        // Do not decode a passage with missing input or publish a truncated
        // beam. Only the aligned prose route can stop at an exact occurrence
        // and obtain owner wording; other callers still fail closed.
        if(all && input.any{it==unknown})throw NexusProseWording.Missing("")
        require(input.none{it==unknown}){"Translation would discard unknown source tokens"}
        val tokens=sourcePrefix+input+eos
        OnnxTensor.createTensor(env,arrayOf(tokens)).use{sourceIds->
            OnnxTensor.createTensor(env,arrayOf(LongArray(tokens.size){1L})).use{mask->
                encoder.run(mapOf("input_ids" to sourceIds,"attention_mask" to mask),setOf("last_hidden_state")).use{encoded->
                    val hidden=encoded[0] as OnnxTensor
                    data class Beam(val ids:List<Long>,val total:Double){
                        val rank:Double get()=total/(ids.size-targetPrefix.size).coerceAtLeast(1)
                    }
                    val width=4
                    var beams=listOf(Beam(targetPrefix,0.0))
                    var completed=emptyList<Beam>()
                    val maximum=(tokens.size*4+32).coerceIn(48,384)
                    for(step in 0 until maximum){
                        val candidates=ArrayList<Beam>()
                        val finished=ArrayList<Beam>(completed)
                        for(beam in beams){
                            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException("Translation paused")
                            OnnxTensor.createTensor(env,arrayOf(beam.ids.toLongArray())).use{prefix->
                                decoder.run(mapOf("input_ids" to prefix,"encoder_hidden_states" to hidden,
                                    "encoder_attention_mask" to mask),setOf("logits")).use{decoded->
                                    val logits=(decoded[0] as OnnxTensor).floatBuffer
                                    val dimensions=(decoded[0].info as ai.onnxruntime.TensorInfo).shape
                                    val vocabSize=dimensions.last().toInt()
                                    require(vocabSize>0&&vocabSize<=500000&&logits.limit()>=vocabSize)
                                    val start=logits.limit()-vocabSize
                                    var peak=Double.NEGATIVE_INFINITY
                                    for(i in 0 until vocabSize)peak=maxOf(peak,logits.get(start+i).toDouble())
                                    check(peak.isFinite()){"Model produced no finite target scores"}
                                    var sum=0.0
                                    val top=ArrayList<Pair<Long,Double>>()
                                    for(i in 0 until vocabSize){
                                        val value=logits.get(start+i).toDouble()
                                        sum+=kotlin.math.exp(value-peak)
                                        val id=i.toLong()
                                        if(!value.isFinite()||id in suppressed||(beam.ids.size==targetPrefix.size&&id==eos))continue
                                        if(top.size<width||value>top.last().second){
                                            top.add(id to value)
                                            top.sortWith(compareByDescending<Pair<Long,Double>>{it.second}.thenBy{it.first})
                                            if(top.size>width)top.removeAt(top.lastIndex)
                                        }
                                    }
                                    val normalizer=peak+kotlin.math.ln(sum)
                                    check(normalizer.isFinite())
                                    for((id,value) in top){
                                        val candidate=Beam(beam.ids+id,beam.total+value-normalizer)
                                        if(id==eos)finished.add(candidate)else candidates.add(candidate)
                                    }
                                }
                            }
                        }
                        completed=finished.sortedByDescending{it.rank}.take(width)
                        beams=candidates.sortedByDescending{it.total}.take(width)
                        if(beams.isEmpty()||(completed.size>=width&&beams.maxOf{it.rank}<=completed.last().rank))break
                    }
                    if(all && completed.isEmpty())throw NexusProseWording.Missing("")
                    check(completed.isNotEmpty()){"Model did not complete within bounded generation budget"}
                    return (if(all)completed else completed.take(1)).map { beam->
                        val targetIds=beam.ids.drop(targetPrefix.size).dropLast(1)
                        check(targetIds.isNotEmpty()){"Model produced no translation"}
                        Candidate(decode(targetIds),targetIds,beam.rank)
                    }
                }
            }
        }
    }

    /** Base generation and its admitted tokenizer, beam size and EOS policy
     * are unchanged. Only completed standalone hypotheses can be selected. */
    fun translatePassage(app:Context,text:String,terms:Map<String,String>,prior:NexusProseContext.Prior?,
                         stop:()->Boolean):NexusProseContext.Pick {
        val alternatives=completed(text,stop)
        return NexusProseContext.select(text,terms,alternatives){ choices->
            if(prior==null)null else compare(app,text,prior,choices,stop)
        }
    }

    /** Re-rank actual completed alternatives under independent exact
     * source-literal admission, not a separately generated answer. */
    internal fun translateCertifiedPassage(app:Context,text:String,terms:Map<String,String>,prior:NexusProseContext.Prior?,
                                           stop:()->Boolean,admissible:(String)->Boolean):NexusProseContext.Pick {
        val alternatives=completed(text,stop)
        return NexusProseContext.select(text,terms,alternatives,admissible){ choices->
            if(prior==null)null else compare(app,text,prior,choices,stop)
        }
    }

    /** Re-rank actual completed alternatives with a source lookahead
     * only where the tokenizer admits exact concatenation. When following
     * source is present, score the current wording prefix, not its EOS:
     * the decoder is legitimately expected to continue beyond this span. */
    fun translateWindow(app:Context,text:String,terms:Map<String,String>,window:NexusProseContext.Window,
                        stop:()->Boolean,admissible:(String)->Boolean={true}):NexusProseContext.Pick{
        val alternatives=completed(text,stop)
        val eligible=alternatives.filter{choice->
            choice.english.isNotBlank()&&choice.english!=text.trim()&&choice.english.none{it.isISOControl()}&&admissible(choice.english)&&
                try{NexusLorePolicy.checked(text,choice.english,terms);true}catch(_:IllegalArgumentException){false}
        }.distinctBy{it.english}
        if(eligible.isEmpty())throw NexusProseWording.Missing(alternatives.first().english)
        if(eligible.size==1)return NexusProseContext.Pick(eligible.first().english)
        val prior=window.prior;val next=window.following?.original
        var mode="standalone"
        var scores:List<Double>?=null
        if(prior!=null&&next!=null){
            scores=compareWindow(app,text,prior,next,eligible,stop)
            if(scores!=null)mode="preceding-and-following"
        }
        if(scores==null&&prior!=null){
            scores=compareWindow(app,text,prior,null,eligible,stop)
            if(scores!=null)mode="preceding"
        }
        if(scores==null&&next!=null){
            scores=compareWindow(app,text,null,next,eligible,stop)
            if(scores!=null)mode="following"
        }
        val context=scores
        val learned=eligible.map{candidate->window.learned.count{hint->
            try{NexusLorePolicy.targetPattern(hint.english).containsMatchIn(candidate.english)}catch(_:Exception){false}
        }}
        // Learned exact recurrent aligned phrases are weak evidence. They
        // never override required owner terminology or prohibit alternatives.
        val baseline=eligible.indices.maxBy{i->eligible[i].rank+(context?.get(i)?:0.0)}
        val best=eligible.indices.maxBy{i->eligible[i].rank+(context?.get(i)?:0.0)+0.08*learned[i].coerceAtMost(4)}
        val applied=if(best!=baseline&&learned[best]>0)learned[best] else 0
        return NexusProseContext.Pick(eligible[best].english,if(context!=null)eligible.size else 0,mode,applied)
    }

    private fun compare(app:Context,text:String,prior:NexusProseContext.Prior,
                        choices:List<Candidate>,stop:()->Boolean):List<Double>? =
        compareWindow(app,text,prior,null,choices,stop)
    private fun compareWindow(app:Context,text:String,prior:NexusProseContext.Prior?,following:String?,
                        choices:List<Candidate>,stop:()->Boolean):List<Double>? {
        if(stop())throw InterruptedException()
        if(prior==null&&following==null)return null
        val chunks=listOfNotNull(prior?.original,text,following)
        val pair=ids(chunks.joinToString(" "))
        val exact=chunks.fold(LongArray(0)){sum,part->sum+ids(part)}
        if(pair.size !in 1..224 || pair.any{it==unknown} || !pair.contentEquals(exact))return null
        val preceding=if(prior==null)emptyList() else NexusSentencePiece.encode(target,prior.english.toByteArray(Charsets.UTF_8))
            .map { vocabulary[String(it,Charsets.UTF_8)]?:unknown }
        if(prior!=null&&(preceding.isEmpty() || preceding.any{it==eos || it in suppressed} ||
            decode(preceding)!=prior.english))return null
        val prefix=targetPrefix+preceding
        val tokens=sourcePrefix+pair+eos
        val rows=prefix.size+choices.maxOf{it.tokens.size}
        if(rows>(tokens.size*4+32).coerceIn(48,384) ||
            prior!=null&&choices.any{decode(preceding+it.tokens)!=prior.english+" "+it.english})return null

        // One decoder at a time. Budget the complete vocabulary-time matrix
        // and a copy plus working space; never increase the generation window.
        val memory=android.app.ActivityManager.MemoryInfo()
        (app.getSystemService(android.app.ActivityManager::class.java)?:return null).getMemoryInfo(memory)
        val r=Runtime.getRuntime()
        val room=NexusComicResources.available(r.maxMemory(),(r.totalMemory()-r.freeMemory()).coerceAtLeast(0L),
            memory.availMem,memory.threshold)
        if(memory.lowMemory || rows.toLong()*vocabulary.size*12L>room)return null
        if(android.os.Build.VERSION.SDK_INT>=29 && (app.getSystemService(android.os.PowerManager::class.java)
            ?.currentThermalStatus?:return null)>=android.os.PowerManager.THERMAL_STATUS_SEVERE)return null

        OnnxTensor.createTensor(env,arrayOf(tokens)).use{input->
            OnnxTensor.createTensor(env,arrayOf(LongArray(tokens.size){1L})).use{mask->
                encoder.run(mapOf("input_ids" to input,"attention_mask" to mask),setOf("last_hidden_state")).use{encoded->
                    val hidden=encoded[0] as OnnxTensor
                    return choices.map { choice->
                        if(stop())throw InterruptedException()
                        val decoderIds=prefix+choice.tokens
                        OnnxTensor.createTensor(env,arrayOf(decoderIds.toLongArray())).use{given->
                            decoder.run(mapOf("input_ids" to given,"encoder_hidden_states" to hidden,
                                "encoder_attention_mask" to mask),setOf("logits")).use{decoded->
                                val tensor=decoded[0] as OnnxTensor
                                val shape=(tensor.info as ai.onnxruntime.TensorInfo).shape
                                if(shape.size!=3 || shape[0]!=1L || shape[1]!=decoderIds.size.toLong() ||
                                    shape[2]!=vocabulary.size.toLong())return null
                                NexusProseContext.score(tensor.floatBuffer,vocabulary.size,prefix.size,
                                    if(following==null)choice.tokens+eos else choice.tokens,stop,followingSource=following!=null)?:return null
                            }
                        }
                    }
                }
            }
        }
    }
    override fun close(){try{encoder.close()}finally{try{decoder.close()}finally{
        NexusSentencePiece.close(source);NexusSentencePiece.close(target)
    }}}
    class StoragePressure:java.io.IOException("Not enough private storage to prepare translation.")
    companion object{
        private val files=listOf("encoder.onnx","decoder.onnx","source.spm","target.spm","vocab.json","config.json")
        private val revisions=mapOf("ja" to "1a906cfaaf7c8f4193f67f5885c082aa6dbd9d16",
            "ko" to "d9fa1ac6008242100fecb4fff9b0a5917a1be81f")
        internal fun expectedIdentity(language:String):String?{
            val revision=revisions[language]?:return null
            val multilingual=language=="zh"
            val precision=if(language=="ko")"fp32" else "int8"
            val policy=if(multilingual)"beam4-m2m100-v1" else "beam4-v1"
            return (if(multilingual)"m2m100-" else "marian-")+language+"-"+revision+"-"+policy+"-"+precision
        }
        private fun active(stop:()->Boolean){
            if(Thread.currentThread().isInterrupted || stop())throw InterruptedException("Translation paused")
        }
        private fun digest(file:File,stop:()->Boolean):String{
            val md=MessageDigest.getInstance("SHA-256")
            file.inputStream().use{stream->
                val b=ByteArray(131072)
                while(true){
                    active(stop)
                    val n=stream.read(b)
                    if(n<0)break
                    check(n>0)
                    md.update(b,0,n)
                }
            }
            return md.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
        }
        fun open(context:Context,language:String,stop:()->Boolean={false}):NexusMarianEngine{
            active(stop)
            val revision=revisions[language]?:error("Unsupported source language")
            val base="translation-models/"+language
            val multilingual=language=="zh"
            val precision=if(language=="ko")"fp32" else "int8"
            val policy=if(multilingual)"beam4-m2m100-v1" else "beam4-v1"
            val manifest=context.assets.open(base+"/manifest.json").bufferedReader(Charsets.UTF_8).use{JSONObject(it.readText())}
            check(manifest.getString("revision")==revision&&manifest.getString("language")==language&&manifest.getBoolean("reference_smoke_passed")&&manifest.optString("decode_policy")==policy&&manifest.optString("precision")==precision){"Unvalidated model bundle"}
            val hashes=manifest.getJSONObject("sha256")
            val directory=File(context.noBackupFilesDir,"translation-models/"+revision+"-"+precision).apply{check(isDirectory||mkdirs()||isDirectory)}
            for(name in files){
                val expected=hashes.getString(name)
                require(expected.matches(Regex("[a-f0-9]{64}")))
                val dest=File(directory,name)
                active(stop)
                if(!dest.isFile||digest(dest,stop)!=expected){
                    val temp=File.createTempFile("install-",null,directory)
                    try{
                        context.assets.open(base+"/"+name).use{input->temp.outputStream().use{output->
                            val bytes=ByteArray(131072)
                            var room=0L
                            while(true){
                                active(stop)
                                val n=input.read(bytes)
                                if(n<0)break
                                check(n>0)
                                if(n>room)room=minOf(1024L*1024L,NexusPhoneBudget.spendable(directory))
                                if(n>room)throw StoragePressure()
                                output.write(bytes,0,n)
                                room-=n
                            }
                            output.fd.sync()
                        }}
                        check(digest(temp,stop)==expected){"Translation model digest mismatch"}
                        active(stop)
                        check(temp.renameTo(dest)){"Model install failed"}
                    }finally{temp.delete()}
                }
            }
            active(stop)
            val config=JSONObject(File(directory,"config.json").readText(Charsets.UTF_8))
            val data=JSONObject(File(directory,"vocab.json").readText(Charsets.UTF_8))
            val vocabulary=data.keys().asSequence().associateWith{data.getLong(it)}
            val reverse=vocabulary.entries.associate{it.value to it.key}
            val eos=config.getLong("eos_token_id");val start=config.getLong("decoder_start_token_id")
            val unknown=vocabulary["<unk>"]?:error("Missing unknown token")
            fun ids(key:String):List<Long>{val a=config.optJSONArray(key)?:return emptyList();return (0 until a.length()).map{a.getLong(it)}}
            val sourcePrefix=if(multilingual)ids("nexus_source_prefix") else emptyList()
            val targetPrefix=listOf(start)+(if(multilingual)ids("nexus_target_prefix") else emptyList())
            val suppressed=if(multilingual)ids("nexus_suppressed_ids").toSet()+unknown else setOf(start,unknown)
            if(multilingual){
                check(manifest.optString("repo")=="Xenova/m2m100_418M"&&config.optString("model_type")=="m2m_100")
                check(sourcePrefix==listOf(vocabulary.getValue("__zh__"))&&targetPrefix==listOf(start,vocabulary.getValue("__en__")))
                check(eos !in suppressed&&suppressed.contains(unknown)&&suppressed.contains(config.getLong("nexus_pad")))
            }
            check((sourcePrefix+targetPrefix+suppressed+eos).all{it in reverse})
            var source=0L;var target=0L;var encoder:OrtSession?=null;var decoder:OrtSession?=null
            try{
                source=NexusSentencePiece.open(File(directory,"source.spm").absolutePath.toByteArray(StandardCharsets.UTF_8))
                target=NexusSentencePiece.open(File(directory,"target.spm").absolutePath.toByteArray(StandardCharsets.UTF_8))
                OrtSession.SessionOptions().use{options->
                    options.setIntraOpNumThreads(3);options.setInterOpNumThreads(1)
                    val env=OrtEnvironment.getEnvironment()
                    active(stop)
                    encoder=env.createSession(File(directory,"encoder.onnx").absolutePath,options)
                    active(stop)
                    decoder=env.createSession(File(directory,"decoder.onnx").absolutePath,options)
                    active(stop)
                }
                check(encoder!!.inputNames==setOf("input_ids","attention_mask"))
                check(decoder!!.inputNames==setOf("input_ids","encoder_attention_mask","encoder_hidden_states"))
                return NexusMarianEngine(source,target,encoder!!,decoder!!,vocabulary,reverse,eos,unknown,sourcePrefix.toLongArray(),targetPrefix,suppressed,checkNotNull(expectedIdentity(language)))
            }catch(t:Throwable){
                runCatching{encoder?.close()};runCatching{decoder?.close()}
                if(source!=0L)NexusSentencePiece.close(source)
                if(target!=0L)NexusSentencePiece.close(target)
                throw t
            }
        }
    }
}
