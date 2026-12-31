package com.asterion.nexus

import com.ailm.android.runtime.NexusAutomationPolicy
import com.ailm.android.runtime.NexusAutomationPolicy.Feature

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import com.openlocal.office.core.BookArchive
import com.openlocal.office.core.FgPermanentStorage
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.zip.ZipFile
import com.asterion.nexus.NexusDownloadV11Contract.Work
import com.asterion.nexus.NexusDownloadV11Contract.Output
import com.asterion.nexus.NexusDownloadV11Contract.Receipt

/** Verified expanded editions. Until the new package, exact Reader mapping,
 * metadata migration and replacement journal are all durable, the prior
 * remote original remains untouched. */
internal object NexusDownloadV11BookReplacement {
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Book replacement paused")}
    private fun digest(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString(""){"%02x".format(it)}
    private fun hash(input:java.io.InputStream,stop:()->Boolean):Pair<String,Long>{
        val d=MessageDigest.getInstance("SHA-256");val b=ByteArray(128*1024);var bytes=0L
        while(true){active(stop);val n=input.read(b);if(n<0)break;require(n>0);d.update(b,0,n);bytes=Math.addExact(bytes,n.toLong())}
        return d.digest().joinToString(""){"%02x".format(it)} to bytes
    }
    private fun root(c:Context)=File(c.noBackupFilesDir,"nexus-book-replacements").canonicalFile.also{require(it.isDirectory||it.mkdirs()||it.isDirectory)}
    private fun journal(c:Context,key:String)=AtomicFile(File(root(c),key+".json")).also{require(key.matches(Regex("[0-9a-f]{64}")))}
    private fun read(c:Context,key:String):JSONObject?{val a=journal(c,key);if(!a.baseFile.exists()&&!File(a.baseFile.path+".bak").exists()){
        val done=File(root(c),key+".settled");return if(done.isFile)JSONObject(done.readText())else null
    };return JSONObject(a.openRead().bufferedReader().use{it.readText()})}
    private fun save(c:Context,key:String,row:JSONObject){val a=journal(c,key);val out=a.startWrite();try{out.write(row.toString().toByteArray());a.finishWrite(out)}catch(t:Throwable){a.failWrite(out);throw t}}
    private fun receipt(r:Receipt)=JSONObject().put("account",r.account).put("path",r.path).put("id",r.remoteId).put("bytes",r.bytes).put("sha256",r.sha256).put("md5",r.checksum)
    private fun receipt(r:JSONObject)=Receipt(r.getString("account"),r.getString("path"),r.getLong("id"),r.getLong("bytes"),r.getString("sha256"),r.getString("md5"))
    private data class ReaderMember(val path:String,val proof:String,val semantics:String){
        fun seal()=digest(path+"\u0000"+proof+"\u0000"+semantics)
    }
    private data class Roster(val reading:List<ReaderMember>,val entries:Map<String,String>,val mode:Int)
    private fun roster(c:Context,file:File,epub:Boolean,stop:()->Boolean):Roster{
        val rows=linkedMapOf<String,String>();val reading=arrayListOf<ReaderMember>()
        ZipFile(file).use{zip->for(entry in zip.entries()){
            active(stop);if(entry.isDirectory)continue
            require(entry.name.isNotBlank()&&!entry.name.startsWith('/')&&entry.name.split('/').none{it==".."}&&entry.name.none{it.code==92})
            val (sha,bytes)=zip.getInputStream(entry).use{hash(it,stop)}
            require(bytes==entry.size&&rows.put(entry.name,"$bytes:$sha")==null)
        }}
        BookArchive(c,Uri.fromFile(file),epub).use{book->
            val n=if(epub)book.chapterCount()else book.imageCount();require(n>0)
            repeat(n){i->active(stop);val member=if(epub)checkNotNull(book.chapterMember(i))else book.imageName(i)
                val evidence=checkNotNull(rows[member]);val semantics=if(epub)book.chapter(i).getBoolean("fixed_layout").toString()+"\u0000"+book.chapterTitle(i)else ""
                reading+=ReaderMember(member,evidence,semantics)
            }
        }
        return Roster(reading,rows,if(epub)0 else 2)
    }
    /** Preserve each previous reading position, including when a missing
     * chapter/page was inserted before it. Written members require exact
     * path and bytes (relative asset links remain authoritative). Illustrated
     * pages may move to new ordinal names only by unambiguous exact bytes;
     * repeated indistinguishable pages must not be assigned guesses.
     * Every retained resource is checked before retirement is admitted. */
    private fun expanded(old:Roster,new:Roster,generated:Boolean,firstVolumePrefix:String):IntArray?{
        if(old.mode!=new.mode||old.reading.size>=new.reading.size)return null
        val pathIndex=new.reading.withIndex().groupBy{it.value.path}
        val proofIndex=if(old.mode==2)new.reading.withIndex().groupBy{it.value.proof} else emptyMap()
        val oldReadingPaths=old.reading.map{it.path}.toHashSet()
        val changing=if(old.mode==0&&generated&&firstVolumePrefix.isEmpty())setOf("package.opf","nav.xhtml")else emptySet()
        if(!old.entries.all{(path,proof)->path in changing||old.mode==2&&path in oldReadingPaths||new.entries[firstVolumePrefix+path]==proof})return null
        val positions=IntArray(old.reading.size)
        var previous=-1
        for((i,member) in old.reading.withIndex()){
            val relocated=member.copy(path=firstVolumePrefix+member.path)
            val named=pathIndex[relocated.path]?.singleOrNull()?.index?.takeIf{new.reading[it]==relocated}
            val target=named?:if(old.mode==2)proofIndex[member.proof]?.singleOrNull()?.index else null
            if(target==null||target<=previous||new.reading[target].proof!=member.proof||new.reading[target].semantics!=member.semantics)return null
            positions[i]=target;previous=target
        }
        return positions
    }
    fun prepare(c:Context,store:NexusDownloadV11Store,w:Work,output:Output,files:Map<String,File>,hashes:Map<File,String>,dir:File,stop:()->Boolean,retainedPages:Map<String,NexusDownloadV11Specialist.RetainedBookPage> = emptyMap(),
                derived:Map<String,NexusDownloadV11Specialist.RetainedEnglishChapter> = emptyMap()):Output{
        val meta=JSONObject(output.metadata)
        if(w.module!="Books"||output.module!="Books"||!w.completeInventory||!meta.optBoolean("completePackage")||output.mime !in setOf("application/zip","application/epub+zip"))return output
        val bytes=output.file.length();require(bytes>0)
        val sha=hashes[output.file.canonicalFile]?:output.file.inputStream().use{hash(it,stop).also{proof->require(proof.second==bytes)}.first}
        require(sha.matches(Regex("[0-9a-f]{64}")))
        val source=JSONArray(w.members.map{m->
            val f=files[m.id];val retained=retainedPages[m.id]
            require((f==null)!=(retained==null)){"Expected one actual source or verified archive page"}
            val english=derived[m.id]
            require(english==null||f?.canonicalFile==english.file.canonicalFile)
            val sourceSha=english?.sourceSha256?:if(f!=null)checkNotNull(hashes[f.canonicalFile])else checkNotNull(retained).sourceSha256
            val sourceBytes=english?.sourceBytes?:f?.length()?:checkNotNull(retained).sourceBytes
            require(sourceSha.matches(Regex("[0-9a-f]{64}"))&&sourceBytes>0&&m.sha256?.let{it.equals(sourceSha,true)}!=false&&m.bytes?.let{it==sourceBytes}!=false)
            JSONObject().put("id",m.id).put("sha256",sourceSha).put("bytes",sourceBytes)
        })
        val generatedJoin=meta.optJSONObject("actualArchiveChapterComparison")==null&&output.mime=="application/epub+zip"&&w.members.size>1&&w.members.all{it.name.endsWith(".epub",true)}
        meta.put("bookGeneratedJoin",generatedJoin)
        meta.put("bookWork",w.id).put("bookIdentity",w.identity).put("bookEdition",w.edition).put("bookSourceRoster",source)
        val predecessors=store.bookPredecessors(w.id).filter{it.receipt.sha256!=sha}
        if(predecessors.isEmpty())return output.copy(metadata=meta.toString())
        // New package must coexist until independently verified; never
        // replace same-name remote bytes in place.
        val name=output.name.substringBeforeLast('.')+" ["+sha.take(16)+"]."+output.name.substringAfterLast('.')
        val prepared=output.copy(name=name,relativePath=output.relativePath.substringBeforeLast('/',"").let{if(it.isEmpty())name else "$it/$name"},metadata=meta.toString())
        val key=digest(w.id+"\n"+w.edition+"\n"+sha)
        if(read(c,key)!=null)return prepared.copy(metadata=meta.put("bookReplacementJournal",key).toString())
        val actual=try{roster(c,output.file,output.mime=="application/epub+zip",stop)}
            catch(e:InterruptedIOException){throw e}
            catch(e:Exception){return prepared.copy(metadata=meta.put("bookReplacementHold","New Reader order unavailable for append proof").toString())}
        // A single proven predecessor only. Other candidate editions or
        // distinct source rosters require deliberate review, not deletion.
        if(predecessors.size!=1)return prepared.copy(metadata=meta.put("bookReplacementHold","Multiple possible predecessors").toString())
        val old=predecessors.single();val previous=JSONObject(old.metadata)
        if(previous.optString("bookWork",w.id)!=w.id||previous.optString("bookIdentity",w.identity)!=w.identity||previous.optString("bookEdition",w.edition)!=w.edition)return prepared
        val oldMime=if(old.receipt.path.endsWith(".epub",true))"application/epub+zip" else if(old.receipt.path.endsWith(".zip",true))"application/zip" else return prepared
        if(oldMime!=output.mime)return prepared
        // Assembly may already have restored this verified old container
        // to recover exact source pages. Reuse that temporary original.
        val existingPrior=File(dir,"prior-"+old.receipt.sha256+".zip")
        val reused=existingPrior.isFile
        val oldFile=(if(reused)existingPrior else File(dir,"replacement-prior-"+old.receipt.sha256+(if(oldMime.endsWith("epub+zip"))".epub" else ".zip"))).canonicalFile
        require(oldFile.parentFile==dir.canonicalFile)
        try{
            if(!oldFile.isFile||oldFile.length()!=old.receipt.bytes||oldFile.inputStream().use{hash(it,stop).first}!=old.receipt.sha256)
                NexusDownloadV11Publication.restore(c,old.receipt,oldFile,stop)
            val prior=roster(c,oldFile,oldMime.endsWith("epub+zip"),stop)
            val generated=generatedJoin&&previous.optBoolean("bookGeneratedJoin")&&prior.entries.containsKey("package.opf")&&prior.entries.containsKey("nav.xhtml")
            // The joiner preserves every source entry under the exact
            // first-volume namespace. This relocation is valid only if
            // the first actual original is the old whole archive itself.
            val ordinal=if(w.members.all{it.method=="novel-chapter"})"chapterOrdinal" else "volumeOrdinal"
            val first=w.members.singleOrNull{JSONObject(it.metadata).optInt(ordinal)==1}
            val firstFile=first?.let{files[it.id]}
            val firstPrefix=if(generatedJoin&&!generated&&old.memberIds.size==1&&first!=null&&firstFile!=null&&
                first.id==old.memberIds.single()&&firstFile.length()==old.receipt.bytes&&hashes[firstFile.canonicalFile]==old.receipt.sha256)"volumes/00001/" else ""
            val positions=expanded(prior,actual,generated,firstPrefix)?:return prepared.copy(metadata=meta.put("bookReplacementHold","No exact retained Reader position and resource mapping").toString())
            val row=JSONObject().put("state","prepared").put("work",w.id).put("identity",w.identity).put("edition",w.edition)
                .put("old",receipt(old.receipt)).put("newSha",sha).put("newBytes",bytes).put("oldCount",prior.reading.size).put("newCount",actual.reading.size)
                .put("mode",actual.mode).put("oldToNewReaderPositions",JSONArray(positions.toList())).put("oldReadingDigest",digest(prior.reading.joinToString("\n"){it.seal()})).put("newReadingDigest",digest(actual.reading.joinToString("\n"){it.seal()}))
                .put("resourceCoverage",true).put("exactReaderPrefix",positions.indices.all{positions[it]==it}).put("initialVolumeNamespace",firstPrefix).put("oldReaderRoster",JSONArray(prior.reading.map{it.seal()})).put("newReaderRoster",JSONArray(actual.reading.map{it.seal()}))
                .put("oldArchiveMembers",JSONObject(prior.entries)).put("newArchiveMembers",JSONObject(actual.entries))
                .put("oldSourceMembers",JSONArray(old.memberIds)).put("newSourceRoster",source)
            save(c,key,row)
            return prepared.copy(metadata=meta.put("bookReplacementJournal",key).toString())
        }catch(e:InterruptedIOException){throw e}
        catch(e:Exception){return prepared.copy(metadata=meta.put("bookReplacementHold","Prior exact Reader proof unavailable").toString())}
        finally{if(!reused&&oldFile.isFile)oldFile.delete()}
    }
    fun complete(c:Context,store:NexusDownloadV11Store,w:Work,published:List<NexusDownloadV11Store.Published>,stop:()->Boolean){
        for(p in published){val key=JSONObject(p.metadata).optString("bookReplacementJournal");if(key.isBlank())continue
            val j=checkNotNull(read(c,key));require(j.getString("work")==w.id&&j.getString("edition")==w.edition&&j.getString("newSha")==p.receipt.sha256&&j.getLong("newBytes")==p.receipt.bytes)
            if(!j.has("new")){j.put("new",receipt(p.receipt)).put("state","published");save(c,key,j)}
            runCatching{settle(c,store,key,j,stop)}.onFailure{if(it is InterruptedIOException)throw it}
        }
    }
    /** Recover only independently verified new bindings, including the
     * process-death gap between recordOutputs and complete(). */
    fun recover(c:Context,stop:()->Boolean){
        NexusDownloadV11Store(c).use{store->for(file in root(c).listFiles().orEmpty().filter{it.name.endsWith(".json")}.sortedBy{it.lastModified()}.take(16)){
            active(stop);val key=file.name.removeSuffix(".json");val row=read(c,key)?:continue
            if(NexusDownloadV11RetirementRecovery.terminal(row.optString("state"))){
                file.renameTo(File(file.parentFile,key+".settled"));continue
            }
            if(!row.has("new")){
                val match=store.bookPredecessors(row.getString("work")).singleOrNull{it.receipt.sha256==row.getString("newSha")&&it.receipt.bytes==row.getLong("newBytes")&&JSONObject(it.metadata).optString("bookReplacementJournal")==key}
                if(match==null){file.setLastModified(System.currentTimeMillis());continue}
                row.put("new",receipt(match.receipt)).put("state","published");save(c,key,row)
            }
            runCatching{settle(c,store,key,row,stop)}.onFailure{if(it is InterruptedIOException)throw it}
            // Rotate unfinished work so an offline predecessor does not
            // starve other independent edition reconciliations.
            if(file.isFile)file.setLastModified(System.currentTimeMillis())
        }}
    }
    private fun settle(c:Context,store:NexusDownloadV11Store,key:String,j:JSONObject,stop:()->Boolean){
        com.openlocal.office.core.FgDownloadNetwork.begin(c).use{network->
        val recovery=NexusDownloadV11RetirementRecovery
        if(recovery.terminal(j.optString("state")))return
        val old=receipt(j.getJSONObject("old"));val newer=receipt(j.getJSONObject("new"));val work=j.getString("work")
        val account=FgPermanentStorage.current(c)?.takeUnless{it.paused||it.expired}?:return
        require(account.browser==old.account&&newer.account==old.account&&old.remoteId!=newer.remoteId)
        val cloud=FgTeraboxClient.forScope(c,old.account);val reg=NexusRegistry(c)
        fun finishLocal(result:NexusDownloadV11RetirementRecovery.Resolution){
            // Commit the exact superior ownership before local catalogue
            // cleanup. Recovery recognizes this immutable CAS regardless
            // of later discovery revisions or successor replacement.
            if(!store.retireBookPredecessor(work,old,newer,result))return
            if(result.path.isNotEmpty()){
                if(reg.retireBookAppendLocation(old.account,old.remoteId,old.sha256,old.bytes,old.checksum,newer.sha256,key,result.path,result.observedAt))
                    FgTeraboxSearchIndex(c,cloud,old.account,null).use{it.noteFileDeparture(old.account,result.path,old.remoteId,old.bytes,old.checksum)}
                else j.put("registryLocationRetained",true)
            }else j.put("registryLocationRetained",true)
            j.put("state",result.cause.terminal);save(c,key,j)
        }
        val already=store.committedBookRetirement(work,old,newer)
        if(already!=null){
            val result=recovery.recoverCommitted(j,old,reg.remote(old.account,old.remoteId)?.path,already.resolution,System.currentTimeMillis());save(c,key,j)
            // No rechecking or re-deleting the old remote object after the
            // store's already committed replacement. Only local cleanup.
            if(result.path.isEmpty())finishLocal(result)else NexusPublicationLock.withFolderLock(c.filesDir,old.account,result.path.substringBeforeLast('/').ifEmpty{"/"},stop){finishLocal(result)}
            return
        }
        val phase=recovery.step(j.getString("state"))
        val priorRequest=phase==NexusDownloadV11RetirementRecovery.Step.CONFIRM_REQUEST_ABSENCE||phase==NexusDownloadV11RetirementRecovery.Step.LOCAL_ONLY
        fun retirementEnabled()=NexusAutomationPolicy.enabled(c,Feature.DUPLICATES)
        // The new independently verified edition is already published.
        // Leave the old original in place while cleanup is disabled. Prior
        // accepted/uncertain operations can still reconcile their receipts.
        if(!priorRequest&&!retirementEnabled())return
        if(NexusReaderActivity.bookReaderActive()||!store.canRetireBookPredecessor(work,old,newer)&&!(priorRequest&&store.pendingBookRetirement(work,old,newer)))return
        val a=reg.remote(old.account,old.remoteId);val b=reg.remote(newer.account,newer.remoteId)?:return
        require(b.sha256==newer.sha256&&b.length==newer.bytes&&b.md5.equals(newer.checksum,true))
        require(NexusDownloadV11Publication.verify(c,newer,stop))
        val recorded=recovery.resolution(j)
        val step=recovery.step(j.getString("state"))
        val path=recorded?.path?:if(step==NexusDownloadV11RetirementRecovery.Step.CONFIRM_REQUEST_ABSENCE)recovery.requestPath(j,old,a?.path)else a?.path
        if(path.isNullOrEmpty())return
        NexusPublicationLock.withFolderLocks(c.filesDir,old.account,listOf(path.substringBeforeLast('/').ifEmpty{"/"},b.path.substringBeforeLast('/').ifEmpty{"/"}),stop){
            active(stop);if(NexusReaderActivity.bookReaderActive()||!store.reserveBookRetirement(work,old,newer)&&!(priorRequest&&store.pendingBookRetirement(work,old,newer)))return@withFolderLocks
            try{
                val newPin=NexusViewerOriginalPin().bind(newer.account,b.path,newer.bytes,null,cloud.selectedFileMetadata(b.path))
                newPin.requireRetained(newer.account,b.path,newer.remoteId,newer.bytes,newer.checksum)
                if(recorded!=null){finishLocal(recorded);return@withFolderLocks}
                if(step==NexusDownloadV11RetirementRecovery.Step.CONFIRM_REQUEST_ABSENCE){
                    if(cloud.confirmedPathAbsent(old.account,path)){
                        val result=recovery.observeAbsence(j,path,System.currentTimeMillis());save(c,key,j);finishLocal(result);return@withFolderLocks
                    }
                    if(j.getString("state")=="delete-accepted")return@withFolderLocks
                }
                // A fresh or retryable request must still positively bind
                // the same selected revision. A move/replacement cannot be
                // mistaken for permission to repeat a destructive action.
                // No new predecessor deletion or re-dispatch while paused.
                // The preceding branch only reconciles an already-issued request.
                if(!retirementEnabled())return@withFolderLocks
                val current=reg.remote(old.account,old.remoteId)?:return@withFolderLocks
                if(current.path!=path||current.sha256!=old.sha256||current.length!=old.bytes||!current.md5.equals(old.checksum,true))return@withFolderLocks
                val oldPin=NexusViewerOriginalPin().bind(old.account,path,old.bytes,null,cloud.selectedFileMetadata(path));oldPin.requireRetained(old.account,path,old.remoteId,old.bytes,old.checksum)
                val revision=oldPin.qualifiedRevision()
                if(step==NexusDownloadV11RetirementRecovery.Step.CONFIRM_REQUEST_ABSENCE&&!recovery.mayRetryPresent(j,revision))return@withFolderLocks
                if(step!=NexusDownloadV11RetirementRecovery.Step.INSPECT_EXACT_OLD&&step!=NexusDownloadV11RetirementRecovery.Step.CONFIRM_REQUEST_ABSENCE)return@withFolderLocks
                if(!store.canRetireBookPredecessor(work,old,newer))return@withFolderLocks
                if(NexusReaderActivity.bookReaderActive())return@withFolderLocks
                val exclusive=com.openlocal.office.core.FgActiveOriginalUse.tryDelete(c,old.account,path,old.remoteId)
                    ?:return@withFolderLocks
                exclusive.use{
                val priorPositions=j.optJSONArray("oldToNewReaderPositions")
                val positions=if(priorPositions==null)IntArray(j.getInt("oldCount")){it}else IntArray(priorPositions.length()){priorPositions.getInt(it)}
                if(!reg.preserveBookAppendState(old.account,old.remoteId,newer.remoteId,old.sha256,newer.sha256,revision,newPin.qualifiedRevision(),j.getInt("oldCount"),j.getInt("newCount"),j.getInt("mode"),key,positions)){
                    // A request already in flight cannot be called a held
                    // untouched original; retain its journal for absence.
                    if(step==NexusDownloadV11RetirementRecovery.Step.INSPECT_EXACT_OLD){j.put("state","held").put("reason","Reader state or related original cannot safely be transferred");save(c,key,j)}
                    return@withFolderLocks
                }
                active(stop);if(NexusReaderActivity.bookReaderActive()||!store.canRetireBookPredecessor(work,old,newer))return@withFolderLocks
                if(!retirementEnabled())return@withFolderLocks
                recovery.request(j,old,revision);save(c,key,j)
                if(!store.markBookRetirementStarted(work,old,newer))return@withFolderLocks
                if(!retirementEnabled())return@withFolderLocks
                cloud.deleteSelectedCloud(old.account,revision,old.checksum)
                j.put("state","delete-accepted");save(c,key,j)
                if(!cloud.confirmedPathAbsent(old.account,path))return@withFolderLocks
                val result=recovery.observeAbsence(j,path,System.currentTimeMillis());save(c,key,j);finishLocal(result)
                }
            }finally{store.releaseBookRetirement(work,old,newer)}
        }
        }
    }
}
