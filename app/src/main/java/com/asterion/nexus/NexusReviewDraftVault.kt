package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Optional private preparation, outside the immutable evaluator ledger.
 * Protect labels, not a second set of originals. Never persist document
 * paths or keep provider read grants. Restoring labels cannot approve a
 * run or substitute a new file under a previously selected filename. */
internal object NexusReviewDraftVault {
    private const val SCHEMA="nexus.independent-preparation/1"
    private val p=NexusCorpusProtocol
    data class Saved(val edition:Boolean,val cases:List<NexusReviewDraft.Case>)
    class Owner(root:File,private val pin:NexusPrivateReviewSource.Binding,base:NexusPrivateReviewSource.Binding,issuer:String){
        private val file=location(root,pin.sha)
        private val binding=p.utf8(listOf(SCHEMA,issuer,pin.profile,pin.namespace,base.sha,base.revision,pin.sha,pin.revision).joinToString("/"))
        fun save(snapshot:Saved,signal:CancellationSignal){
            require(snapshot.cases.isNotEmpty())
            val editor=NexusReviewQuestionnaire(pin.profile,snapshot.edition)
            val entries=JSONArray()
            val budget=allowance()
            var used=0L
            for(case in snapshot.cases){
                signal.throwIfCanceled()
                val answers=JSONObject()
                for((key,value) in case.answers)answers.put(key,value)
                val sources=JSONArray()
                for((token,source) in case.sources){
                    require(p.sha.matches(source.sha)&&source.name.isNotBlank())
                    sources.put(JSONObject().put("token",token).put("name",source.name).put("digest",source.sha))
                }
                val encoded=editor.encode(case.mode,case.answers+case.sources.mapValues{it.value.name}).joinToString("\t")
                require(encoded==case.row){"A case changed. Reopen the entry before saving."}
                val entry=JSONObject().put("mode",case.mode).put("answers",answers).put("files",sources).put("row",p.digest(encoded))
                used=Math.addExact(used,p.utf8(entry.toString()).size.toLong()+1)
                require(used<=budget){"Not enough free memory to protect the draft."}
                entries.put(entry)
            }
            val plain=p.utf8(JSONObject().put("schema",SCHEMA).put("edition",snapshot.edition).put("entries",entries).toString())
            try{
                require(plain.size<=budget&&NexusPhoneBudget.spendable(file.baseFile.parentFile!!)>plain.size.toLong()+4096){
                    "Make room for the private draft and try again."
                }
                val cipher=Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE,key(pin.sha,true))
                require(cipher.iv.size==12)
                cipher.updateAAD(binding)
                val sealed=cipher.doFinal(plain)
                signal.throwIfCanceled()
                val out=file.startWrite()
                try{
                    out.write(cipher.iv);out.write(sealed);out.fd.sync()
                    signal.throwIfCanceled()
                    file.finishWrite(out)
                }catch(error:Throwable){file.failWrite(out);throw error}
                sync(file)
            }finally{plain.fill(0)}
        }
        fun load(signal:CancellationSignal):Saved{
            signal.throwIfCanceled()
            val bytes=file.openRead().use{stream->
                val size=stream.channel.size()
                require(size in 29..allowance()){"Not enough free memory to open the entire protected case list."}
                ByteArray(size.toInt()).also{java.io.DataInputStream(stream).readFully(it)}
            }
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,key(pin.sha,false),GCMParameterSpec(128,bytes,0,12))
            cipher.updateAAD(binding)
            val plaintext=cipher.doFinal(bytes,12,bytes.size-12)
            val record=try{JSONObject(String(plaintext,Charsets.UTF_8))}finally{plaintext.fill(0)}
            require(record.getString("schema")==SCHEMA)
            val edition=record.getBoolean("edition")
            val form=NexusReviewQuestionnaire(pin.profile,edition)
            val rows=record.getJSONArray("entries")
            val names=mutableSetOf<String>()
            val digests=mutableSetOf<String>()
            val seen=mutableSetOf<String>()
            val cases=List(rows.length()){i->
                signal.throwIfCanceled()
                val row=rows.getJSONObject(i)
                val mode=row.getString("mode")
                val fields=row.getJSONObject("answers")
                val answers=fields.keys().asSequence().associateWith{fields.getString(it)}
                val choices=row.getJSONArray("files")
                val sources=linkedMapOf<String,NexusReviewDraft.Source>()
                for(j in 0 until choices.length()){
                    val choice=choices.getJSONObject(j)
                    val sha=choice.getString("digest")
                    val name=choice.getString("name")
                    val token=choice.getString("token")
                    require(p.sha.matches(sha)&&digests.add(sha)&&names.add(name)&&token !in sources)
                    sources[token]=NexusReviewDraft.Source(name,Uri.EMPTY,sha)
                }
                val encoded=form.encode(mode,answers+sources.mapValues{it.value.name}).joinToString("\t")
                require(row.getString("row")==p.digest(encoded)&&seen.add(encoded)){
                    "The case format changed. Do not reuse these labels under a different meaning."
                }
                NexusReviewDraft.Case(mode,answers,sources,encoded)
            }
            require(cases.isNotEmpty())
            return Saved(edition,cases)
        }
    }

    private fun allowance():Long{
        val runtime=Runtime.getRuntime()
        return minOf(Int.MAX_VALUE.toLong()-32,(runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())).coerceAtLeast(0)/16)
    }
    private fun store()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
    private fun alias(sha:String)="nexus.private-review-draft.1."+sha.also{require(p.sha.matches(it))}
    private fun key(sha:String,create:Boolean):SecretKey{
        val id=alias(sha)
        val keys=store()
        (keys.getKey(id,null) as? SecretKey)?.let{return it}
        check(create&&!keys.containsAlias(id)){"This draft is no longer available on this phone."}
        val spec=KeyGenParameterSpec.Builder(id,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run{init(spec);generateKey()}
    }
    private fun location(root:File,sha:String):AtomicFile{
        require(p.sha.matches(sha))
        val file=File(root,"$sha.preparation")
        require(file.canonicalFile==file)
        return AtomicFile(file)
    }
    private fun sync(file:AtomicFile){
        val fd=Os.open(checkNotNull(file.baseFile.parent),OsConstants.O_RDONLY,0)
        try{Os.fsync(fd)}finally{Os.close(fd)}
    }
    // Called under the same per-profile learning lease as draft recovery
    // and the FIRST evaluator observation. Erase the key first. A crash
    // cannot leave a readable backup of a retired answer sheet.
    fun erase(root:File,sha:String){
        val file=location(root,sha)
        val id=alias(sha)
        val keys=store()
        if(keys.containsAlias(id))keys.deleteEntry(id)
        check(!keys.containsAlias(id)){"Could not retire the private draft key. No evaluation started."}
        file.delete()
        sync(file)
        check(listOf("",".bak",".new").none{File(file.baseFile.path+it).exists()}){
            "Private draft cleanup is incomplete. Retry before starting review."
        }
    }
}
