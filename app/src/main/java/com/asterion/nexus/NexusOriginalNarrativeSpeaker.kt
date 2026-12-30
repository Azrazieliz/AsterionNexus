package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** An actual originally authored story's acquired quotation observation
 * may attribute a fictional speaker. Do not equate reported speech, a free
 * label, mere spelling, or a guessed narrator with a voiced character. */
internal object NexusOriginalNarrativeSpeaker {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.original-narrative-utterance/1"
    /** Only full explicit script turns or a fully delimited direct quote
     * whose native consensus claim already identifies the speaker. */
    internal fun direct(span:String,speaker:String):String?{
        if(span.isBlank()||speaker.isBlank())return null
        val literal=span.trim()
        val prefix="$speaker:"
        var text=if(literal.startsWith(prefix))literal.removePrefix(prefix).trim()else literal
        val paired=when{
            text.startsWith('"')&&text.endsWith('"')&&text.length>2->'"'
            text.startsWith('“')&&text.endsWith('”')&&text.length>2->'”'
            else->null
        }
        if(paired!=null){text=text.substring(1,text.length-1);if(text.contains('"')||text.contains('“')||text.contains('”'))return null}
        else if(!literal.startsWith(prefix)||text.contains('"')||text.contains('“')||text.contains('”'))return null
        return text.takeIf{it.isNotBlank()&&it==it.trim()&&!it.contains('\n')&&!it.contains('\r')}
    }
    private fun saved(c:Context,source:JSONObject):NexusIntegratedResults.Saved{
        require(source.getString("profile")=="E07"&&source.getString("mime")=="text/plain")
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content").appendPath("E07")
            .appendPath(source.getString("id")).appendPath(source.getString("file")).build()
        val item=NexusGeneratedCloudResult.metadata(c,uri)
        require(item.sha==source.getString("sha")&&item.bytes==source.getLong("bytes")&&item.project!=null&&
            item.producer==source.getString("producer")&&item.namespace==source.getString("namespace")&&item.revision==source.getString("revision"))
        return item
    }
    /** Read actual selected UTF-8 bytes and one scalar-span with the same
     * source offset semantics as native Writing. Memory is limited to the
     * direct quote, not the complete novel or even its chapter. */
    internal fun literal(file:File,section:E04Writing.Passage,claim:JSONObject,check:()->Unit):String{
        val range=claim.getJSONArray("span");require(range.length()==2)
        val a=range.getLong(0);val z=range.getLong(1);require(a>=0&&z>a&&p.sha.matches(claim.getString("spanSha256")))
        require(section.offset>=0&&section.bytes>0&&section.offset<=file.length()-section.bytes)
        var scalar=0L;val span=StringBuilder();val digest=MessageDigest.getInstance("SHA-256")
        RandomAccessFile(file,"r").use{source->
            source.seek(section.offset)
            val bounded=object:InputStream(){var remaining=section.bytes
                override fun read():Int{if(remaining==0L)return -1;val n=source.read();require(n>=0);remaining--;digest.update(n.toByte());return n}
                override fun read(b:ByteArray,off:Int,len:Int):Int{if(len==0)return 0;if(remaining==0L)return -1;val n=source.read(b,off,minOf(len.toLong(),remaining).toInt());require(n>0);remaining-=n;digest.update(b,off,n);return n}
            }
            val decoder=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            InputStreamReader(bounded,decoder).buffered().use{reader->while(true){
                if(scalar%1024==0L)check()
                val c=reader.read();if(c<0)break
                val ch=c.toChar();val cp=if(ch.isHighSurrogate()){val low=reader.read();require(low>=0&&low.toChar().isLowSurrogate());Character.toCodePoint(ch,low.toChar())}else{require(!ch.isLowSurrogate());c}
                if(scalar in a until z){
                    if(span.length%1024==0)require(NexusJournalWire.admitLocal(Math.multiplyExact(span.length.toLong()+1L,4L),4))
                    span.appendCodePoint(cp)
                }
                scalar++
            }}
        }
        val text=span.toString();require(scalar>=z&&p.hex(digest.digest())==section.sha&&p.digest(text)==claim.getString("spanSha256"))
        return text
    }
    fun identity(project:String,speaker:String,scope:String):String=p.digest(JSONObject().put("project",project).put("identity",speaker).put("scope",scope))
    private fun resolveActor(c:Context,project:String,speaker:String,scope:String,parser:String,signal:CancellationSignal):JSONObject?{
        val key=identity(project,speaker,scope)
        val row=NexusOriginalCharacterDesign.workingKnowledge(c,project,key,signal)?:return null
        val proof=row.getJSONObject("originalProjectIdentity")
        require(proof.getString("identity")==speaker&&proof.getString("scope")==scope&&proof.getString("parser")==parser&&proof.getString("identityKey")==key)
        val exact=NexusKnowledgeFiles.requireStudySelection(c,row)
        return JSONObject().put("identityKey",key).put("speaker",speaker).put("scope",scope).put("parser",parser)
            .put("namespace",exact.namespace).put("revision",exact.revision).put("sha256",exact.sha).put("manifest",row.getString("manifestChunk"))
    }
    fun validate(value:JSONObject){
        val project=value.getString("project");val actor=value.getJSONObject("character");val take=value.getJSONObject("source")
        val claim=value.getJSONObject("quote");val speaker=actor.getString("speaker");val scope=actor.getString("scope");val parser=actor.getString("parser")
        require(value.getString("schema")==SCHEMA&&p.uuid.matches(project)&&p.uuid.matches(value.getString("storyWork"))&&
            value.get("ownerAccepted")==false&&value.get("independentIdentityAccepted")==false&&
            p.sha.matches(value.getString("receiptSha256"))&&p.sha.matches(take.getString("sha"))&&take.getString("profile")=="E07"&&
            p.uuid.matches(actor.getString("namespace"))&&listOf("revision","sha256","manifest").all{p.sha.matches(actor.getString(it))}&&p.sha.matches(parser)&&
            speaker.isNotBlank()&&scope.isNotBlank()&&actor.getString("identityKey")==identity(project,speaker,scope)&&claim.getString("commitment")=="quoted"&&claim.getString("speaker")==speaker&&
            claim.getJSONObject("atom").getString("scope")==scope&&p.digest(value.getString("span"))==claim.getString("spanSha256")&&
            direct(value.getString("span"),speaker)==value.getString("literal")&&p.digest(value.getString("literal"))==value.getString("literalSha256")&&
            p.sha.matches(value.getString("assertedIdentityWitness"))&&value.getInt("section")>0)
        require(value.getString("utteranceKey")==key(project,take.getString("sha"),value.getInt("section"),claim,actor.getString("identityKey")))
    }
    private fun key(project:String,source:String,section:Int,claim:JSONObject,identity:String)=p.digest(JSONObject().put("project",project).put("source",source)
        .put("section",section).put("span",claim.getJSONArray("span")).put("spanSha256",claim.getString("spanSha256")).put("identity",identity))
    /** One exact native-authored utterance at a time. Existing source-span
     * reservations are checked before reading its literal or K01. */
    fun candidate(c:Context,project:String,storyWork:String,source:JSONObject,signal:CancellationSignal,unused:(String)->Boolean):JSONObject?{
        val item=saved(c,source);require(item.project==project)
        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,item.id));val digest=p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
        // Metadata-only candidate traversal, never an accepted source.
        // Before reservation the caller reopens the exact complete native
        // receipt and original. Avoid hashing whole completed novels again
        // just to skip previously scheduled or unsupported utterances.
        val receipt=JSONObject(raw.toString(Charsets.UTF_8));require(receipt.getString("id")==item.id&&receipt.getString("profile")=="E07"&&
            receipt.getString("project")==project&&receipt.getString("executableSha256")==item.producer&&receipt.getString("revision")==item.revision)
        val record=receipt.getJSONObject("nativeResult")
        require(record.getBoolean("complete"));val sections=NexusWritingSequence.effectiveSections(record)
        val index=NexusAnimationWriting.index(record,item).getJSONArray("sections")
        require(sections.size==index.length())
        val actorCache=HashMap<String,Pair<JSONObject,JSONObject>?>()
        var lease:NexusGeneratedResultLease?=null
        try{for(i in sections.indices){
            signal.throwIfCanceled()
            val part=E04Writing.Passage.read(index.getJSONObject(i));val observation=sections[i].optJSONObject("narrativeObservation")?:continue
            if(observation.getString("schema")!="asterion.writing-narrative-observation/1"||observation.getString("literalSha256")!=part.sha||
                observation.getBoolean("canonicalWrite")||observation.getBoolean("independentAcceptance"))continue
            val parser=observation.getString("parserProgramDigest");val claims=observation.getJSONArray("claims")
            for(j in 0 until claims.length()){
                signal.throwIfCanceled()
                val claim=claims.getJSONObject(j);if(claim.optString("commitment")!="quoted")continue
                val speaker=claim.optString("speaker");val scope=claim.optJSONObject("atom")?.optString("scope").orEmpty()
                if(speaker.isBlank()||scope.isBlank()||!p.sha.matches(parser))continue
                val id=identity(project,speaker,scope);val key=key(project,item.sha,i+1,claim,id)
                if(!unused(key))continue
                // Conflicting native direct speaker attributions over the
                // same scalar interval are unresolved, not a choice by name.
                if((0 until claims.length()).any{k->val other=claims.getJSONObject(k);other.optString("commitment")=="quoted"&&
                    other.optJSONArray("span")?.let{range->range.length()==2&&range.getLong(0)<claim.getJSONArray("span").getLong(1)&&
                        range.getLong(1)>claim.getJSONArray("span").getLong(0)}==true&&other.optString("speaker")!=speaker})continue
                val cacheKey=p.digest(id+"/"+parser)
                if(!actorCache.containsKey(cacheKey)){
                    val assertion=NexusOriginalStoryState.witnesses(c,project,item.sha,speaker,scope,parser,0,1).singleOrNull()
                    val actor=if(assertion==null)null else try{resolveActor(c,project,speaker,scope,parser,signal)}catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();null}
                    actorCache[cacheKey]=if(actor==null||assertion==null)null else actor to assertion
                }
                val (actor,assertion)=actorCache[cacheKey]?:continue
                val held=lease?:NexusGeneratedWritingSource.open(c,item,signal).also{lease=it}
                val text=NexusGeneratedWritingSource.inspect(c,item,held,signal){file,_->
                    literal(file,part,claim,signal::throwIfCanceled)
                }
                val utterance=direct(text,speaker)?:continue
                return JSONObject().put("schema",SCHEMA).put("project",project).put("storyWork",storyWork).put("source",source)
                    .put("receiptSha256",digest).put("section",i+1).put("quote",claim).put("span",text).put("literal",utterance)
                    .put("literalSha256",p.digest(utterance)).put("utteranceKey",key).put("character",actor)
                    .put("assertedIdentityWitness",p.digest(assertion)).put("ownerAccepted",false).put("independentIdentityAccepted",false).also(::validate)
            }
        }
        return null
        }finally{lease?.close()}
    }
    fun current(c:Context,value:JSONObject){
        validate(value);val item=saved(c,value.getJSONObject("source"));require(item.project==value.getString("project"))
        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,item.id))
        require(p.hex(MessageDigest.getInstance("SHA-256").digest(raw))==value.getString("receiptSha256"))
    }
    /** Verify exact native consensus again, plus the same signed local K01
     * identity. A current K01 revision may evolve without renaming this
     * fictional identity; the original observation retains its exact pin. */
    fun reopen(c:Context,value:JSONObject,signal:CancellationSignal){
        validate(value);val project=value.getString("project");val actor=value.getJSONObject("character")
        val item=saved(c,value.getJSONObject("source"));require(item.project==project)
        NexusGeneratedWritingSource.open(c,item,signal).use{lease->
        val receipt=NexusGeneratedWritingSource.receipt(c,item,value.getString("receiptSha256"),lease,signal).getJSONObject("nativeResult")
        require(receipt.getBoolean("complete"))
        val at=value.getInt("section")-1;val sections=NexusWritingSequence.effectiveSections(receipt)
        val part=E04Writing.Passage.read(NexusAnimationWriting.index(receipt,item).getJSONArray("sections").getJSONObject(at))
        val observed=sections[at].getJSONObject("narrativeObservation")
        require(observed.getString("schema")=="asterion.writing-narrative-observation/1"&&observed.getString("literalSha256")==part.sha&&
            observed.getString("parserProgramDigest")==actor.getString("parser")&&!observed.getBoolean("canonicalWrite")&&!observed.getBoolean("independentAcceptance"))
        val claims=observed.getJSONArray("claims");val exact=value.getJSONObject("quote")
        require((0 until claims.length()).any{p.same(claims.getJSONObject(it),exact)})
        val span=NexusGeneratedWritingSource.inspect(c,item,lease,signal){file,_->
            literal(file,part,exact,signal::throwIfCanceled)
        }
        require(span==value.getString("span"))
        }
        val assertion=NexusOriginalStoryState.witnesses(c,project,item.sha,actor.getString("speaker"),actor.getString("scope"),actor.getString("parser"),0,1).single()
        require(p.digest(assertion)==value.getString("assertedIdentityWitness"))
        val current=checkNotNull(resolveActor(c,project,actor.getString("speaker"),actor.getString("scope"),actor.getString("parser"),signal))
        require(current.getString("identityKey")==actor.getString("identityKey")&&current.getString("namespace")==actor.getString("namespace"))
        val retained=NexusKnowledgeFiles.resolve(c,actor.getString("namespace"),actor.getString("sha256"))
        val pin=NexusKnowledgeFiles.binding(retained)
        require(pin.profile=="K01"&&pin.revision==actor.getString("revision")&&retained.getString("manifestChunk")==actor.getString("manifest"))
        NexusVisualKnowledge.read(c,pin,signal){native->
            val info=JSONObject(native.request("{\"method\":\"inspect\"}"))
            val original=info.getJSONObject("discovery").getJSONObject("autonomousOriginalCharacter")
            require(info.getString("namespace")==pin.namespace&&info.getString("revision")==pin.revision&&
                original.getString("identityKey")==actor.getString("identityKey")&&original.getString("project")==project&&
                original.getString("identity")==actor.getString("speaker")&&original.getString("scope")==actor.getString("scope")&&original.getString("parser")==actor.getString("parser"))
        }
    }
}
