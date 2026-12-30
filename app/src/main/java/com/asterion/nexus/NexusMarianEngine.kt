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
        val maximum=((sourcePrefix.size+input.size+1)*4+32).coerceIn(48,384)
        return completeTokens(input,targetPrefix,maximum,stop,all)
    }
    /** Same native beam search, with the prior English supplied only as a
     * fixed decoder prefix. Its tokens never enter the returned wording
     * or the continuation score. No guessed split of a joint translation. */
    private fun completeTokens(input:LongArray,decoderPrefix:List<Long>,maximum:Int,
                               stop:()->Boolean,all:Boolean=true):List<Candidate>{
        require(input.size in 1..224&&input.none{it==unknown}&&decoderPrefix.size>=targetPrefix.size&&
            decoderPrefix.take(targetPrefix.size)==targetPrefix&&maximum>0)
        val tokens=sourcePrefix+input+eos
        OnnxTensor.createTensor(env,arrayOf(tokens)).use{sourceIds->
            OnnxTensor.createTensor(env,arrayOf(LongArray(tokens.size){1L})).use{mask->
                encoder.run(mapOf("input_ids" to sourceIds,"attention_mask" to mask),setOf("last_hidden_state")).use{encoded->
                    val hidden=encoded[0] as OnnxTensor
                    data class Beam(val ids:List<Long>,val total:Double){
                        val rank:Double get()=total/(ids.size-decoderPrefix.size).coerceAtLeast(1)
                    }
                    val width=4
                    var beams=listOf(Beam(decoderPrefix,0.0))
                    var completed=emptyList<Beam>()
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
                                        if(!value.isFinite()||id in suppressed||(beam.ids.size==decoderPrefix.size&&id==eos))continue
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
                        val targetIds=beam.ids.drop(decoderPrefix.size).dropLast(1)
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
        val prior=window.prior;val next=window.following?.original
        var mode="standalone"
        var scores:List<Double>?=null
        if(eligible.size>1&&prior!=null&&next!=null){
            scores=compareWindow(app,text,prior,next,eligible,stop)
            if(scores!=null)mode="preceding-and-following"
        }
        if(eligible.size>1&&scores==null&&prior!=null){
            scores=compareWindow(app,text,prior,null,eligible,stop)
            if(scores!=null)mode="preceding"
        }
        if(eligible.size>1&&scores==null&&next!=null){
            scores=compareWindow(app,text,null,next,eligible,stop)
            if(scores!=null)mode="following"
        }
        val context=scores
        // Several overlapping source anchors can corroborate the same
        // literal English phrase. One resulting wording must not receive
        // several votes from that duplicated target.
        val hints=window.learned.distinctBy{it.english}
        fun learnedCount(candidate:Candidate)=hints.count{hint->
            try{NexusLorePolicy.targetPattern(hint.english).containsMatchIn(candidate.english)}catch(_:Exception){false}
        }
        fun learnedBonus(candidate:Candidate)=0.08*learnedCount(candidate).coerceAtMost(4)
        // Learned exact recurrent aligned phrases are weak evidence. They
        // never override required owner terminology or prohibit alternatives.
        val baseline=eligible.indices.maxBy{i->eligible[i].rank+(context?.get(i)?:0.0)}
        var best=eligible.indices.maxBy{i->eligible[i].rank+(context?.get(i)?:0.0)+learnedBonus(eligible[i])}
        var applied=if(best!=baseline&&learnedCount(eligible[best])>0)learnedCount(eligible[best]) else 0
        val establishedLocal=best
        val history=if(prior==null)emptyList()else window.history.takeIf{it.size>1&&fitsHistory(it,text)}.orEmpty()
        // Retain the immediate evidence as an independent nonregression
        // check. A longer window may prefer a different exact completed
        // wording, but cannot win by merely forgetting the previous line.
        if(history.isNotEmpty()&&context!=null&&mode.startsWith("preceding")&&eligible.size>1){
            var extended=if(next==null)null else compareHistory(app,text,history,next,eligible,stop)
            var extendedMode="preceding-and-following-history"
            if(extended==null){extended=compareHistory(app,text,history,null,eligible,stop);extendedMode="preceding-history"}
            val longer=extended
            if(longer!=null){
                fun combined(i:Int)=eligible[i].rank+context[i]+longer[i]
                val candidates=eligible.indices.filter{i->
                    context[i]+1e-9>=context[establishedLocal]&&longer[i]>longer[establishedLocal]+1e-9&&
                        combined(i)>combined(establishedLocal)+1e-9&&
                        combined(i)+learnedBonus(eligible[i])>combined(establishedLocal)+learnedBonus(eligible[establishedLocal])+1e-9
                }
                val chosen=candidates.maxByOrNull{i->combined(i)+learnedBonus(eligible[i])}
                if(chosen!=null){
                    best=chosen;mode=extendedMode
                    val raw=candidates.maxByOrNull(::combined)
                    applied=if(raw!=best)learnedCount(eligible[best])else 0
                }
            }
        }
        val established=NexusProseContext.Pick(eligible[best].english,if(context!=null&&eligible.size>1)eligible.size else 0,mode,applied)
        if(prior==null)return established
        val direct=eligible[best]
        // The immediate current-source comparison remains compulsory for
        // conditional candidates, including candidates generated with a
        // genuinely extended target prefix from several previous passages.
        if((context==null||!mode.startsWith("preceding"))&&
            compareWindow(app,text,prior,null,listOf(direct),stop)==null)return established
        fun challenger(prefixHistory:List<NexusProseContext.Prior>,requireLong:Boolean):NexusProseContext.Pick?{
            val preceding=encodedHistory(prefixHistory)?:return null
            fun binds(candidate:Candidate)=decode(preceding.tokens+candidate.tokens)==preceding.text+" "+candidate.english
            if(!binds(direct))return null
            if(requireLong&&compareHistory(app,text,prefixHistory,null,listOf(direct),stop)==null)return null
            val generated=try{conditionalContinuations(app,text,prefixHistory,stop)}
                catch(_:ai.onnxruntime.OrtException){
                    if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException();return null
                }
            val novel=generated.filter{candidate->
                candidate.english.isNotBlank()&&candidate.english!=text.trim()&&
                    candidate.english.none{it.isISOControl()}&&candidate.english !in eligible.map{it.english}&&
                    // No older exact wording by itself can discharge a
                    // different current original occurrence.
                    prefixHistory.none{candidate.english==it.english&&text!=it.original}&&admissible(candidate.english)&&
                    try{NexusLorePolicy.checked(text,candidate.english,terms);true}catch(_:IllegalArgumentException){false}
            }.distinctBy{it.english}
            if(novel.isEmpty())return null
            val immediate=encodedTarget(prior.english)?:return null
            fun bindsImmediate(candidate:Candidate)=decode(immediate+candidate.tokens)==prior.english+" "+candidate.english
            if(!bindsImmediate(direct))return null
            val choices=buildList{
                add(direct)
                eligible.firstOrNull{it.english!=direct.english&&binds(it)&&bindsImmediate(it)}?.let{add(it)}
                addAll(novel.filter(::bindsImmediate).take(2))
            }
            if(choices.none{it in novel})return null
            val standalone=compareWindow(app,text,null,null,choices,stop,standalone=true)?:return null
            var local=if(next!=null)compareWindow(app,text,prior,next,choices,stop)else null
            var generatedMode="preceding-and-following-generated"
            if(local==null){local=compareWindow(app,text,prior,null,choices,stop);generatedMode="preceding-generated"}
            val conditional=local?:return null
            var longer:List<Double>?=null
            if(requireLong){
                longer=if(next==null)null else compareHistory(app,text,prefixHistory,next,choices,stop)
                generatedMode="preceding-and-following-history-generated"
                if(longer==null){
                    longer=compareHistory(app,text,prefixHistory,null,choices,stop)
                    generatedMode="preceding-history-generated"
                }
                if(longer==null)return null
            }
            val soloFloor=minOf(standalone[0],eligible.minOf{it.rank})
            val longScores=longer
            fun value(i:Int)=standalone[i]+conditional[i]+(longScores?.get(i)?:0.0)
            val supported=choices.indices.filter{i->
                choices[i] in novel&&standalone[i]+1e-9>=soloFloor&&
                    (if(longScores!=null)conditional[i]+1e-9>=conditional[0]&&longScores[i]>longScores[0]+1e-9
                        else conditional[i]>conditional[0]+1e-9)&&value(i)>value(0)+1e-9
            }
            val candidates=supported.filter{i->value(i)+learnedBonus(choices[i])>
                value(0)+learnedBonus(choices[0])+1e-9}
            val winner=candidates.maxByOrNull{value(it)+learnedBonus(choices[it])}?:return null
            val plain=supported.maxByOrNull(::value)
            return NexusProseContext.Pick(choices[winner].english,choices.size,generatedMode,
                if(plain!=winner)learnedCount(choices[winner])else 0)
        }
        // Try the genuinely longer continuous source only when admitted.
        // An unsupported/ambiguous long window cannot disable the existing
        // exact immediate-prefix generation route.
        if(history.isNotEmpty()){
            challenger(history,true)?.let{return it}
            // An established longer-context selection must not be
            // displaced by a candidate evaluated only in shorter context.
            if(mode.endsWith("-history"))return established
        }
        return challenger(listOf(prior),false)?:established
    }

    private data class EncodedHistory(val text:String,val tokens:List<Long>)
    private fun sourceContext(chunks:List<String>):LongArray?{
        if(chunks.isEmpty())return null
        val joined=ids(chunks.joinToString(" "))
        if(joined.size !in 1..224||joined.any{it==unknown})return null
        val exact=chunks.fold(LongArray(0)){sum,part->
            val tokens=ids(part)
            if(tokens.isEmpty()||tokens.any{it==unknown})return null
            sum+tokens
        }
        return joined.takeIf{it.contentEquals(exact)}
    }
    private fun encodedHistory(history:List<NexusProseContext.Prior>):EncodedHistory?{
        if(history.isEmpty())return EncodedHistory("",emptyList())
        val text=history.joinToString(" "){it.english}
        val whole=encodedTarget(text)?:return null
        val parts=history.flatMap{encodedTarget(it.english)?:return null}
        return EncodedHistory(text,whole).takeIf{whole==parts}
    }
    /** Prior retention and selection are governed by actual tokenizer
     * source positions and exact target-prefix positions. No document-size
     * cap, fixed sentence count or guessed identity summary. */
    fun fitsHistory(history:List<NexusProseContext.Prior>,current:String?=null):Boolean{
        if(history.isEmpty())return true
        val input=sourceContext(history.map{it.original}+listOfNotNull(current))?:return false
        val preceding=encodedHistory(history)?:return false
        val max=((sourcePrefix.size+input.size+1)*4+32).coerceIn(48,384)
        return targetPrefix.size+preceding.tokens.size+1<max
    }
    /** Generate an EOS-complete continuation of exactly the admitted
     * preceding source spans and current original. The previous English
     * stays a fixed decoder prefix with exact round-tripped boundaries.
     * Future source is only eligible for independent scoring, not guessing
     * where to cut a jointly translated future continuation. */
    private fun conditionalContinuations(app:Context,text:String,history:List<NexusProseContext.Prior>,
                                         stop:()->Boolean):List<Candidate>{
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
        if(history.isEmpty())return emptyList()
        val current=ids(text)
        val pair=sourceContext(history.map{it.original}+text)?:return emptyList()
        if(current.isEmpty())return emptyList()
        val preceding=encodedHistory(history)?:return emptyList()
        val prefix=targetPrefix+preceding.tokens
        val jointMaximum=((sourcePrefix.size+pair.size+1)*4+32).coerceIn(48,384)
        val currentMaximum=((sourcePrefix.size+current.size+1)*4+32).coerceIn(48,384)
        val admittedRows=admittedDecoderRows(app,jointMaximum)
        val steps=minOf(currentMaximum,jointMaximum-prefix.size,admittedRows-prefix.size+1)
        if(steps<=0)return emptyList()
        val completed=try{completeTokens(pair,prefix,steps,stop)}
            catch(_:NexusProseWording.Missing){return emptyList()}
        return completed.filter{candidate->
            decode(preceding.tokens+candidate.tokens)==preceding.text+" "+candidate.english&&
                encodedTarget(candidate.english)==candidate.tokens
        }
    }
    private fun encodedTarget(text:String):List<Long>?{
        val tokens=NexusSentencePiece.encode(target,text.toByteArray(Charsets.UTF_8))
            .map{vocabulary[String(it,Charsets.UTF_8)]?:unknown}
        return tokens.takeIf{it.isNotEmpty()&&it.none{token->token==unknown||token==eos||token in suppressed}&&decode(it)==text}
    }

    /** Complete vocabulary-time matrices must fit actual memory available
     * to the process, and thermal pressure may suspend this optional extra
     * native search. Model position limits bound a context window, never
     * the number of source spans in a book. */
    private fun admittedDecoderRows(app:Context,upper:Int):Int{
        val memory=android.app.ActivityManager.MemoryInfo()
        (app.getSystemService(android.app.ActivityManager::class.java)?:return 0).getMemoryInfo(memory)
        val r=Runtime.getRuntime()
        val room=NexusComicResources.available(r.maxMemory(),(r.totalMemory()-r.freeMemory()).coerceAtLeast(0L),
            memory.availMem,memory.threshold)
        if(memory.lowMemory||vocabulary.isEmpty())return 0
        if(android.os.Build.VERSION.SDK_INT>=29 && (app.getSystemService(android.os.PowerManager::class.java)
            ?.currentThermalStatus?:return 0)>=android.os.PowerManager.THERMAL_STATUS_SEVERE)return 0
        return minOf(upper.toLong(),room/(vocabulary.size*12L)).coerceAtLeast(0L).toInt()
    }

    private fun compare(app:Context,text:String,prior:NexusProseContext.Prior,
                        choices:List<Candidate>,stop:()->Boolean):List<Double>? =
        compareWindow(app,text,prior,null,choices,stop)
    private fun compareWindow(app:Context,text:String,prior:NexusProseContext.Prior?,following:String?,
                        choices:List<Candidate>,stop:()->Boolean,standalone:Boolean=false):List<Double>? =
        compareHistory(app,text,listOfNotNull(prior),following,choices,stop,standalone)
    private fun compareHistory(app:Context,text:String,history:List<NexusProseContext.Prior>,following:String?,
                               choices:List<Candidate>,stop:()->Boolean,standalone:Boolean=false):List<Double>?{
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
        if(history.isEmpty()&&following==null&&!standalone)return null
        val pair=sourceContext(history.map{it.original}+listOfNotNull(text,following))?:return null
        val preceding=encodedHistory(history)?:return null
        val prefix=targetPrefix+preceding.tokens
        val tokens=sourcePrefix+pair+eos
        val rows=prefix.size+choices.maxOf{it.tokens.size}
        if(rows>(tokens.size*4+32).coerceIn(48,384) ||
            history.isNotEmpty()&&choices.any{decode(preceding.tokens+it.tokens)!=preceding.text+" "+it.english})return null

        if(admittedDecoderRows(app,rows)<rows)return null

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
            "ko" to "d9fa1ac6008242100fecb4fff9b0a5917a1be81f",
            // Same M2M100 repository; exact published artifacts and host reference smoke
            // independently verified. open() still checks installed graph bytes.
            "zh" to "9c374f0b7aca709787cea97b047bfbbd1559d177")
        internal fun expectedIdentity(language:String):String?{
            val revision=revisions[language]?:return null
            val multilingual=language=="zh"
            val precision=if(language=="ko")"fp32" else "int8"
            val policy=if(multilingual)"beam4-m2m100-v1" else "beam4-v1"
            return (if(multilingual)"m2m100-" else "marian-")+language+"-"+revision+"-"+policy+"-"+precision
        }
        private fun descriptor(context:Context,language:String):JSONObject{
            val revision=revisions[language]?:error("Unsupported source language")
            val multilingual=language=="zh"
            val precision=if(language=="ko")"fp32" else "int8"
            val policy=if(multilingual)"beam4-m2m100-v1" else "beam4-v1"
            val base="translation-models/"+language
            val manifest=context.assets.open(base+"/manifest.json").bufferedReader(Charsets.UTF_8).use{JSONObject(it.readText())}
            check(manifest.getString("revision")==revision&&manifest.getString("language")==language&&manifest.getBoolean("reference_smoke_passed")&&manifest.optString("decode_policy")==policy&&manifest.optString("precision")==precision){"Unvalidated model bundle"}
            if(multilingual)check(manifest.optString("repo")=="Xenova/m2m100_418M"&&manifest.optString("license")=="MIT"&&
                manifest.has("quality_certified")){"Unexpected required Chinese model provenance"}
            val hashes=manifest.getJSONObject("sha256")
            check(files.all{hashes.optString(it).matches(Regex("[a-f0-9]{64}"))}){"Incomplete model artifact digest roster"}
            if(multilingual)check(mapOf(
                "encoder.onnx" to "13a94e354a9140764eb81102d77d3ec6952d796e6f113c651eeb3c3443da0386",
                "decoder.onnx" to "6015e31c8976659aedb06058c4dadf0f400d087a3f9830f838e68f220d79bcb6",
                "source.spm" to "d8f7c76ed2a5e0822be39f0a4f95a55eb19c78f4593ce609e2edbc2aea4d380a",
                "target.spm" to "d8f7c76ed2a5e0822be39f0a4f95a55eb19c78f4593ce609e2edbc2aea4d380a",
                "vocab.json" to "baafe1df0018fd2f821b34532a38ce67e44d38b63c9c671f727fe51479a72993",
                "config.json" to "a64d6af06e3a433f50c7ea6922d8e5427404a8534445ad2ffc68c577954aa396"
            ).all{(name,expected)->hashes.optString(name)==expected}){"Chinese model artifact does not match the independently smoked release"}
            return manifest
        }
        @Volatile private var chineseAvailable:Boolean?=null
        /** APK assets are immutable for the lifetime of this process. This
         * is only an availability hint; open() still checks every
         * actual artifact digest and native graph before translation. */
        internal fun chineseModelAvailable(context:Context):Boolean{
            chineseAvailable?.let{return it}
            return synchronized(this){
                chineseAvailable?:runCatching{
                    descriptor(context,"zh")
                    val names=context.assets.list("translation-models/zh")?.toSet().orEmpty()
                    files.all{it in names}
                }.getOrDefault(false).also{chineseAvailable=it}
            }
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
            if(multilingual)check(chineseModelAvailable(context)){"Required verified Chinese translator is not packaged"}
            val manifest=descriptor(context,language)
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
                check(manifest.optString("repo")=="Xenova/m2m100_418M"&&config.optString("model_type")=="m2m_100"&&
                    config.optString("nexus_architecture")=="m2m100"&&config.getLong("nexus_decoder_start")==start)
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
