package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import android.util.AtomicFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** Materialization of E09's actual computational output through the existing
 * neutral writer. No profile, mechanism, evidence or missing byte is invented.
 * Incomplete learned constructions stay incomplete; native structural validity
 * and empirical quality acceptance remain separate facts. */
internal object NexusKnowledgeFiles {
    private val p=NexusCorpusProtocol
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-knowledge").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun folder(c:Context,namespace:String):File{
        require(p.uuid.matches(namespace))
        return File(root(c),p.digest(namespace)).also{require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
    }
    private fun read(file:File)=AtomicFile(file).openRead().use{
        require(NexusJournalWire.admitLocal(it.channel.size()))
        JSONObject(it.readBytes().toString(Charsets.UTF_8))
    }
    private fun save(c:Context,file:File,row:JSONObject){
        val atomic=AtomicFile(file);val bytes=p.utf8(row.toString())
        require(NexusJournalWire.admitLocal(bytes.size.toLong())&&NexusPhoneBudget.spendable(checkNotNull(file.parentFile))>=bytes.size.toLong())
        // Metadata commit is the actual issued-revision boundary, not the
        // later rebuildable result index. Write the local archive intent
        // first, with no network or connected storage requirement. The
        // archive worker will not transfer an uncommitted revision.
        val archivePin=if(row.optString("schema")=="nexus.operational-knowledge/1"&&!row.optBoolean("workingK07")&&
            file.name==row.optString("sha256")+".json")binding(row)else null
        if(archivePin!=null)NexusKnowledgeCloudArchive.recordIntent(c,archivePin)
        val out=atomic.startWrite()
        try{out.write(bytes);atomic.finishWrite(out)}catch(failure:Throwable){atomic.failWrite(out);throw failure}
        val fd=android.system.Os.open(checkNotNull(file.parentFile).path,android.system.OsConstants.O_RDONLY,0)
        try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
        if(archivePin!=null)runCatching{NexusKnowledgeCloudArchive.receiptCommitted(c,archivePin)}
    }
    fun metadata(c:Context,pin:NexusPrivateReviewSource.Binding):JSONObject{
        NexusPrivateReviewSource.validate(pin)
        require(pin.kind=="knowledge"&&pin.profile.matches(Regex("K0[1-7]"))&&pin.key==pin.sha)
        val row=read(File(folder(c,pin.namespace),pin.sha+".json"))
        require(row.getString("schema")=="nexus.operational-knowledge/1"&&binding(row)==pin)
        require(!row.optBoolean("workingK07")){"Canonical K07 belongs to the authority review"}
        return row
    }
    /** Disposable capability metadata from a verified exact K02 profile.
     * This never alters the signed Knowledge file or its head revision. */
    internal fun recordWrittenMethodologyInspection(c:Context,pin:NexusPrivateReviewSource.Binding,source:JSONObject?):JSONObject{
        require(pin.profile=="K02")
        val directory=folder(c,pin.namespace)
        RandomAccessFile(File(directory,"write.lock"),"rw").use{handle->
            (handle.channel.tryLock()?:error("Knowledge is already being revised")).use{
                val row=metadata(c,pin)
                if(source!=null){
                    require(listOf("profile","namespace","revision","sha256","manifestChunk").all{source.get(it)==row.get(it)})
                    val digest=source.getString("writtenSourceSha256")
                    val rules=source.getJSONObject("writtenPolicy").getJSONArray("rules").length()
                    require(p.sha.matches(digest)&&p.digest(source.getJSONObject("writtenPolicy").getString("source"))==digest&&rules>0)
                    row.put("writtenSourceSha256",digest).put("writtenRuleCount",rules)
                }
                row.put("writtenPolicyInspected",true)
                save(c,File(directory,pin.sha+".json"),row)
                return row
            }
        }
    }
    /** Recover capability metadata from the immutable, verified Artist file,
     * not the Creator request or an inherited sidecar. No acceptance, signing,
     * head change or reconstruction occurs here. */
    internal fun inspectArtistCapabilities(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject{
        if(row.optString("profile")!="K05"||row.optString("artistCapabilitiesManifest")==row.optString("manifestChunk")&&
            row.has("artistVocalAvailability"))return row
        val pin=binding(row)
        val inspected=NexusVisualKnowledge.read(c,pin,signal){native->
            val closure=JSONObject(native.request("""{"method":"verifyClosure","semanticTables":true}"""))
            val report=closure.getJSONObject("report")
            require(closure.getBoolean("complete")&&report.getString("namespace")==pin.namespace&&
                report.getString("revision")==pin.revision&&report.getString("profile")==pin.profile&&
                report.getString("signedManifestChunk")==row.getString("manifestChunk")&&
                report.getLong("committedBytes")==pin.bytes&&report.getLong("physicalBytes")==pin.bytes&&report.getLong("ignoredTailBytes")==0L)
            val structure=JSONObject(native.request("""{"method":"derivativeValidate"}"""))
            NexusArtistKnowledgeStatus.capabilities(structure,pin.revision,row.getString("manifestChunk"))
        }
        signal.throwIfCanceled()
        val directory=folder(c,pin.namespace)
        RandomAccessFile(File(directory,"write.lock"),"rw").use{handle->
            (handle.channel.tryLock()?:error("Knowledge is already being revised")).use{
                val actual=metadata(c,pin)
                require(actual.getString("manifestChunk")==row.getString("manifestChunk"))
                NexusArtistKnowledgeStatus.merge(actual,inspected)
                save(c,File(directory,pin.sha+".json"),actual)
                return actual
            }
        }
    }
    /** Update only disposable availability derived from the exact signed revision. */
    internal fun recordMotionInspection(c:Context,pin:NexusPrivateReviewSource.Binding,manifest:String,observed:JSONObject):JSONObject{
        require(pin.profile=="K06")
        val directory=folder(c,pin.namespace)
        RandomAccessFile(File(directory,"write.lock"),"rw").use{handle->
            (handle.channel.tryLock()?:error("Knowledge is already being revised")).use{
                val row=metadata(c,pin);require(row.getString("manifestChunk")==manifest)
                NexusMotionAvailability.apply(row,observed)
                save(c,File(directory,pin.sha+".json"),row)
                return row
            }
        }
    }
    /** Recover derived metadata from exact retained bytes, never reconstruct
     * the Knowledge or advance its selected head. The native reader may
     * restore those exact bytes from the existing cloud archive. */
    internal fun recoverSignedCapabilities(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject{
        if(NexusKnowledgeCapabilities.current(row))return row
        val pin=binding(row)
        val summary=NexusVisualKnowledge.read(c,pin,signal){native->
            NexusKnowledgeCapabilities.inspect(native,pin,row.getString("manifestChunk"),signal)
        }
        val directory=folder(c,pin.namespace)
        RandomAccessFile(File(directory,"write.lock"),"rw").use{handle->
            (handle.channel.tryLock()?:error("Knowledge is already being revised")).use{
                val current=metadata(c,pin)
                if(NexusKnowledgeCapabilities.current(current))return current
                signal.throwIfCanceled()
                NexusKnowledgeCapabilities.apply(current,summary)
                save(c,File(directory,pin.sha+".json"),current)
                return current
            }
        }
    }

    /** Worker-side explicit use of a retained revision. Unlike plain
     * metadata this may open native bytes and restore a missing exact file. */
    internal fun operationalMetadata(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject{
        val row=metadata(c,pin)
        if(pin.profile=="K07")return row
        val recovered=recoverSignedCapabilities(c,row,signal)
        return when(pin.profile){
            "K05"->inspectArtistCapabilities(c,recovered,signal)
            "K06"->if(NexusMotionAvailability.current(recovered))recovered else
                recordMotionInspection(c,pin,recovered.getString("manifestChunk"),NexusMotionAvailability.inspect(c,recovered,signal))
            else->recovered
        }
    }

    fun binding(row:JSONObject)=NexusPrivateReviewSource.Binding("knowledge",row.getString("sha256"),
        row.getString("namespace"),row.getString("profile"),row.getString("revision"),row.getString("sha256"),row.getLong("bytes"))
    private fun extent(c:Context,pin:NexusPrivateReviewSource.Binding):File =
        File(folder(c,pin.namespace),pin.sha+".asterion").also{require(it.canonicalFile==it&&it.isFile&&it.length()==pin.bytes)}
    /** Exact retained identity and a restart path; selecting a catalog does
     * not fetch or open every Knowledge original. The actual native opening
     * verifies the signed file and complete SHA when the source is activated. */
    internal fun catalogDescriptor(c:Context,pin:NexusPrivateReviewSource.Binding):JSONObject{
        val row=metadata(c,pin)
        val file=File(folder(c,pin.namespace),pin.sha+".asterion")
        require(file.canonicalFile==file)
        return JSONObject().put("namespace",pin.namespace).put("revision",pin.revision).put("profile",pin.profile)
            .put("path",file.path).put("preservedSha256",pin.sha).put("manifestChunk",row.getString("manifestChunk"))
    }
    fun file(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal?=null):File{
        metadata(c,pin)
        // Metadata and signed native closure still determine admission. A
        // worker opening a missing exact retained file may recover its
        // verified cloud bytes; synchronous UI/index reads never do IO.
        if(signal!=null){
            val target=File(folder(c,pin.namespace),pin.sha+".asterion")
            require(target.canonicalFile==target)
            if(!java.nio.file.Files.exists(target.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)){
                signal.throwIfCanceled();NexusLearningCloudArchive.restore(c,pin,target,signal)
            }
        }
        return extent(c,pin)
    }
    fun admission(c:Context,pin:NexusPrivateReviewSource.Binding)=
        NexusNativeTaskOptions.parse(metadata(c,pin).getJSONObject("opening").toString())
    /** A head is a locator, not a second source of producer, project,
     * dependency or admission metadata. Read the immutable row every time. */
    private fun selected(c:Context,dir:File):JSONObject? {
        val head=File(dir,"head.json")
        val backup=File(head.path+".bak")
        require(head.canonicalFile==head&&backup.canonicalFile==backup)
        if(!head.exists()&&!backup.exists())return null
        val pin=binding(read(head))
        require(p.digest(pin.namespace)==dir.name)
        return metadata(c,pin)
    }

    /** Recover the exact direct-creation head if publication completed before
     * its private job acknowledgement. Never return another revision as the
     * result of a retained request. Reopen its actual signed native closure. */
    internal fun recoverDirectCreation(c:Context,namespace:String,producer:NexusPrivateReviewSource.Binding,
                                       profile:String,project:String,digest:String,completed:String?,
                                       signal:CancellationSignal):JSONObject?{
        val directory=folder(c,namespace)
        val head=selected(c,directory)
        val row=if(completed!=null){
            require(p.sha.matches(completed))
            read(File(directory,completed+".json")).also{require(metadata(c,binding(it)).getString("sha256")==completed)}
        }else head?:return null
        require(row.getString("namespace")==namespace&&row.getString("profile")==profile&&
            row.getString("producerSha256")==producer.sha&&row.getString("producerRevision")==producer.revision&&
            row.optString("project")==project&&row.getString("creationResultSha256")==digest)
        val pin=binding(row);file(c,pin,signal)
        NexusVisualKnowledge.read(c,pin,signal){native->
            val closure=JSONObject(native.request("{\"method\":\"verifyClosure\",\"semanticTables\":true}"))
            val report=closure.getJSONObject("report")
            require(closure.getBoolean("complete")&&report.getString("namespace")==namespace&&
                report.getString("revision")==pin.revision&&report.getString("profile")==profile)
        }
        val recovered=operationalMetadata(c,pin,signal)
        if(head!=null&&binding(head)==pin){
            NexusResultIndex.published(c){listOf(NexusResultIndex.knowledge(recovered))}
            if(profile=="K01")runCatching{NexusK07IntakeQueue.characterChanged(c,recovered)}
        }
        return recovered
    }

    /** A later explicit Create may recreate an intentionally removed result;
     * a half-present or inconsistent retained file is not proof of removal. */
    internal fun directCreationRemoved(c:Context,namespace:String,sha:String):Boolean{
        require(p.sha.matches(sha))
        val directory=folder(c,namespace)
        val metadata=File(directory,sha+".json")
        if(metadata.exists()||File(metadata.path+".bak").exists()||File(directory,sha+".asterion").exists())return false
        return selected(c,directory)?.getString("sha256")!=sha
    }

    /** Resolve just one signed K07 association against K01 history. A newer
     * head or a same-named Character cannot silently replace the revision. */
    internal fun resolveAssociatedCharacter(c:Context,link:NexusKnowledgeQuestions.CharacterLink,
                                            signal:CancellationSignal):JSONObject?{
        require(p.uuid.matches(link.namespace)&&p.sha.matches(link.revision)&&p.sha.matches(link.manifest))
        val directory=File(root(c),p.digest(link.namespace))
        if(!directory.isDirectory||directory.canonicalFile!=directory)return null
        fun matches(row:JSONObject)=row.optString("namespace")==link.namespace&&row.optString("profile")=="K01"&&
            row.optString("revision")==link.revision&&row.optString("manifestChunk")==link.manifest
        val selected=selected(c,directory)
        if(selected!=null&&matches(selected)){if(NexusKnowledgeAutonomy.contradicted(c,selected,signal))return null;file(c,binding(selected));return selected}
        for(entry in directory.listFiles().orEmpty()){
            signal.throwIfCanceled()
            if(!entry.isFile||entry.canonicalFile!=entry||!entry.name.endsWith(".json")||
                !p.sha.matches(entry.name.removeSuffix(".json")))continue
            val row=read(entry)
            if(matches(row)){val exact=metadata(c,binding(row));if(NexusKnowledgeAutonomy.contradicted(c,exact,signal))return null;file(c,binding(exact));return exact}
        }
        return null
    }

    /** Only explicit choices in the study form must still be selected.
     * Inherited dependencies are historical pins and may be off the head. */
    fun requireStudySelection(c:Context,row:JSONObject):NexusPrivateReviewSource.Binding{
        val pin=binding(row)
        NexusPrivateReviewSource.validate(pin)
        val current=selected(c,folder(c,pin.namespace))
        require(current!=null&&binding(current)==pin&&current.opt("manifestChunk")==row.opt("manifestChunk")&&
            current.opt("project")==row.opt("project")){
            "Knowledge selection changed. Refresh the list and review your choices."
        }
        if(current.optBoolean("provisionalUnresolvedCharacter"))
            require(!NexusUnknownCharacterKnowledge.contradicted(c,current,CancellationSignal())){"Unresolved Character sources now have contradictory identities"}
        return pin
    }

    fun currentExact(c:Context,pin:com.ailm.android.runtime.CoreOwnerArtworkAnalysis.KnowledgePin):Boolean =
        runCatching{
            val row=selected(c,folder(c,pin.namespace))?:return@runCatching false
            val exact=binding(row)
            exact.namespace==pin.namespace&&exact.revision==pin.revision&&exact.sha==pin.sha&&extent(c,exact).isFile
        }.getOrDefault(false)

    /** Cheap reusable-condition discovery for independent specialist
     * initiative. No model, original-media or unrelated Artist inspection
     * is needed here; ordinary production reopens each selected closure. */
    internal fun visitReusableInitiativeHeads(c:Context,signal:CancellationSignal,visit:(JSONObject)->Unit){
        val directory=root(c);if(!directory.isDirectory)return
        // Java DirectoryStream does not allocate all namespace paths merely
        // to select one reusable condition. Each exact current head is visited.
        java.nio.file.Files.newDirectoryStream(directory.toPath()).use{entries->
            for(entry in entries){
                signal.throwIfCanceled();val dir=entry.toFile()
                if(!dir.isDirectory||dir.canonicalFile!=dir||!p.sha.matches(dir.name))continue
                val row=try{selected(c,dir)?.takeIf{it.optString("profile") in setOf("K03","K04","K06")&&
                    !it.optBoolean("subordinateStyleStudy")&&!it.optBoolean("workingK07")}}
                catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(stop:java.io.InterruptedIOException){throw stop}
                catch(_:Exception){signal.throwIfCanceled();null}
                row?.let(visit)
            }
        }
    }
    internal fun reusableInitiativeHeads(c:Context,signal:CancellationSignal):List<JSONObject> =
        buildList{visitReusableInitiativeHeads(c,signal){add(it)}}
    /** Metadata-only current K07 discovery for ordinary publisher alias
     * lookup before an E08 edition can be trained. Do not recover every
     * other Executable/Knowledge capability or open retained music. */
    private data class TaxonomyNames(val generation:Long,val rootModified:Long,val namespaces:List<String>)
    private var taxonomyNames:TaxonomyNames?=null
    @Synchronized internal fun canonicalTaxonomyHeads(c:Context,signal:CancellationSignal):List<JSONObject>{
        val directory=root(c)
        val generation=NexusPhoneBudget.generation("K07")
        val modified=directory.lastModified()
        val previous=taxonomyNames
        val names=if(previous!=null&&previous.generation==generation&&previous.rootModified==modified)previous.namespaces else{
            val found=mutableListOf<String>()
            java.nio.file.Files.newDirectoryStream(directory.toPath()).use{dirs->
                for(path in dirs){
                    signal.throwIfCanceled()
                    val child=path.toFile()
                    if(!child.isDirectory||child.canonicalFile!=child||!p.sha.matches(child.name))continue
                    val row=try{selected(c,child)}catch(cancel:android.os.OperationCanceledException){throw cancel}
                        catch(stop:java.io.InterruptedIOException){throw stop}catch(_:Exception){signal.throwIfCanceled();null}
                    if(row?.optString("profile")=="K07")found+=row.getString("namespace")
                }
            }
            found.distinct().sorted().also{taxonomyNames=TaxonomyNames(generation,modified,it)}
        }
        // Re-read each exact head even when directory discovery is cached:
        // a new revision never reuses the previous alias cache key.
        return names.mapNotNull{namespace->signal.throwIfCanceled();selected(c,folder(c,namespace))}
            .filter{it.optString("profile")=="K07"}
    }

    fun entries(c:Context,signal:CancellationSignal=CancellationSignal(),unavailable:()->Unit={}):List<JSONObject> =
        root(c).listFiles().orEmpty().filter{it.isDirectory&&it.canonicalFile==it&&p.sha.matches(it.name)}.mapNotNull{dir->
            signal.throwIfCanceled()
            try { selected(c,dir)?.let { row->
                val retained=if(NexusKnowledgeCapabilities.current(row)||
                    !File(dir,binding(row).sha+".asterion").isFile)row
                else try{recoverSignedCapabilities(c,row,signal)}
                catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(stop:java.io.InterruptedIOException){throw stop}
                catch(_:Exception){signal.throwIfCanceled();unavailable();row}
                if(retained.optString("profile")!="K05"||!File(dir,binding(retained).sha+".asterion").isFile)retained
                else try{inspectArtistCapabilities(c,retained,signal)}
                catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(stop:java.io.InterruptedIOException){throw stop}
                catch(_:Exception){signal.throwIfCanceled();unavailable();p.copy(retained).apply{
                    remove("artistVocalAvailability");put("artistVoiceAvailable",false)}}
            }?.takeUnless{it.optBoolean("subordinateStyleStudy")} }
            catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(stop:java.io.InterruptedIOException){throw stop}
            catch(_:Exception){unavailable();null}
        }
    /** K07's downstream intake is a projection of actual independently
     * saved K01 heads, not a second Character store or a canonical writer.
     * Each row names exact native bytes; selecting a later revision naturally
     * exposes that revision instead of duplicating an older identity. */
    fun pendingIdentification(c:Context,signal:CancellationSignal):List<JSONObject> =
        entries(c,signal).mapNotNull{row->
            signal.throwIfCanceled()
            if(row.optString("profile")!="K01"||row.optBoolean("provisionalUnresolvedCharacter")||
                row.optBoolean("authoredMethodologyDerivative")||
                NexusKnowledgeAutonomy.contradicted(c,row,signal))return@mapNotNull null
            val pin=binding(row)
            if(row.optJSONObject("originalProjectIdentity")?.optBoolean("unnamedOriginal")==true){
                val named=try{NexusK01IdentificationIntake.inspect(c,row,signal)}catch(cancel:android.os.OperationCanceledException){throw cancel}catch(_:Exception){return@mapNotNull null}
                if(!NexusK01IdentificationIntake.nameReady(row,named.getJSONObject("identity")))return@mapNotNull null
            }
            val stored=row.optJSONObject("identificationRegistration")
            val registration=if(stored!=null&&stored.optString("state")=="pending-k07-association"&&
                stored.optString("namespace")==pin.namespace&&stored.optString("revision")==pin.revision&&
                stored.optString("sha256")==pin.sha&&stored.optString("manifestChunk")==row.getString("manifestChunk")&&
                stored.optString("localIdentity")==NexusCharacterReceipt.identity(row))stored
            else try{
                val actual=NexusK01IdentificationIntake.inspect(c,row,signal).getJSONObject("source")
                // Metadata is a recoverable projection of the exact signed
                // source. It is not a new review or a canonical association.
                RandomAccessFile(File(folder(c,pin.namespace),"write.lock"),"rw").use{handle->
                    handle.channel.tryLock()?.use{
                        val retained=metadata(c,pin)
                        if(!retained.has("canonicalIdentity"))retained.put("canonicalIdentity",actual.getString("localIdentity"))
                        retained.put("identificationRegistration",actual)
                        save(c,File(folder(c,pin.namespace),pin.sha+".json"),retained)
                    }
                }
                actual
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(stop:java.io.InterruptedIOException){throw stop}
            catch(_:Exception){signal.throwIfCanceled();return@mapNotNull null}
            p.copy(registration).put("title",NexusCharacterReceipt.name(row))
        }.sortedBy{it.getString("localIdentity")}

    /** Locate an immutable source revision within its own namespace.
     * A derivative must not retarget to the current head. */
    internal fun exactRevision(c:Context,namespace:String,revision:String,profile:String):JSONObject{
        require(p.uuid.matches(namespace)&&p.sha.matches(revision))
        val directory=folder(c,namespace)
        val rows=directory.listFiles().orEmpty().filter{
            it.extension=="json"&&p.sha.matches(it.nameWithoutExtension)&&it.canonicalFile==it
        }.mapNotNull{entry->
            runCatching{binding(read(entry))}.getOrNull()?.takeIf{
                it.namespace==namespace&&it.revision==revision&&it.profile==profile&&it.sha==entry.nameWithoutExtension
            }
        }
        return metadata(c,rows.single())
    }

    /** Each retained file owns its immutable row. Only the selection pointer
     * is mutable. Unselected successors survive cancellation and restart. */
    fun history(c:Context):List<JSONObject> = root(c).listFiles().orEmpty().filter{
        it.isDirectory&&it.canonicalFile==it&&p.sha.matches(it.name)
    }.flatMap{dir->
        val active=runCatching{selected(c,dir)?.let(::binding)}.getOrNull()
        dir.listFiles().orEmpty().filter{it.extension=="json"&&p.sha.matches(it.nameWithoutExtension)&&it.canonicalFile==it}.mapNotNull{entry->
            runCatching{
                val pin=binding(read(entry))
                require(p.digest(pin.namespace)==dir.name&&pin.sha==entry.nameWithoutExtension)
                metadata(c,pin).put("selected",active==pin).put("activeSha",active?.sha?:"")
            }.getOrNull()
        }
    }.sortedWith(compareBy<JSONObject>{it.getString("namespace")}.thenByDescending{it.getBoolean("selected")}.thenByDescending{it.optLong("created")})

    /** Resolve the current selection separately from an immutable locator.
     * A damaged head cannot be presented as an empty or available selection. */
    internal fun reviewRow(c:Context,ref:NexusResultIndex.Ref):JSONObject{
        require(ref.knowledge)
        val row=resolve(c,ref.id,ref.sha)
        require(NexusResultIndex.knowledge(row)==ref)
        val pin=binding(row)
        extent(c,pin)
        row.remove("opening") // UI holds no runtime admission data.
        row.remove("selectionUnavailable")
        // A broken selection cannot hide an intact historical receipt.
        // Never translate failure to an empty head or grant a restore.
        val active=try {
            selected(c,folder(c,ref.id))?.let(::binding)?.also {
                require(it.namespace==pin.namespace&&it.profile==pin.profile)
            }
        } catch(stop:java.io.InterruptedIOException) { throw stop }
        catch(cancel:android.os.OperationCanceledException) { throw cancel }
        catch(_:Exception) {
            row.remove("activeSha")
            return row.put("selectionUnavailable",true).put("selected",false)
        }
        return row.put("selected",active==pin).put("activeSha",active?.sha?:"")
    }

    internal fun visitReceipts(c:Context,visit:(String,()->JSONObject)->Unit){
        java.nio.file.Files.newDirectoryStream(root(c).toPath()).use{dirs->
            for(path in dirs){
                val dir=path.toFile()
                if(!dir.isDirectory||dir.canonicalFile!=dir||!p.sha.matches(dir.name))continue
                java.nio.file.Files.newDirectoryStream(path,"*.json").use{receipts->
                    for(file in receipts){
                        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                        val entry=file.toFile()
                        if(!p.sha.matches(entry.nameWithoutExtension)||entry.canonicalFile!=entry)continue
                        visit(dir.name+"/"+entry.nameWithoutExtension){
                            val pin=binding(read(entry))
                            require(p.digest(pin.namespace)==dir.name&&pin.sha==entry.nameWithoutExtension)
                            metadata(c,pin)
                        }
                    }
                }
            }
        }
    }
    fun select(c:Context,requested:JSONObject,expected:String,signal:CancellationSignal){
        require(!requested.optBoolean("selectionUnavailable")){"Refresh the selected revision before switching."}
        require(!requested.optBoolean("workingK07")){"A working K07 cannot be switched as retained Knowledge"}
        val pin=binding(requested)
        val dir=folder(c,pin.namespace)
        RandomAccessFile(File(dir,"write.lock"),"rw").use{handle->
            (handle.channel.tryLock()?:error("Knowledge is being revised")).use{
                val head=File(dir,"head.json")
                val active=selected(c,dir)?.let(::binding)
                require((active?.sha?:"")==expected){"The selected revision changed. Refresh before switching."}
                val row=metadata(c,pin)
                require(active==null||active.profile==pin.profile)
                if(row.optBoolean("visual"))NexusVisualKnowledge.resolve(c,listOf(row),signal)
                NexusVisualKnowledge.read(c,pin,signal){native->
                    val closure=JSONObject(native.request("""{"method":"verifyClosure","semanticTables":true}"""))
                    val report=closure.getJSONObject("report")
                    require(closure.getBoolean("complete")&&report.getString("signedManifestChunk")==row.getString("manifestChunk")&&
                        report.getString("namespace")==pin.namespace&&report.getString("revision")==pin.revision&&
                        report.getString("profile")==pin.profile&&report.getLong("ignoredTailBytes")==0L&&
                        report.getLong("physicalBytes")==pin.bytes&&report.getLong("committedBytes")==pin.bytes)
                    val structure=JSONObject(native.request("""{"method":"derivativeValidate"}"""))
                    require(structure.getString("state")=="structurally-admissible")
                    if(row.optBoolean("visual"))NexusVisualKnowledge.checkOperation(native,pin.profile)
                    if(pin.profile=="K05"){
                        NexusArtistKnowledgeStatus.merge(row,NexusArtistKnowledgeStatus.capabilities(structure,pin.revision,row.getString("manifestChunk")))
                    }
                    if(pin.profile=="K06"){
                        NexusMotionAvailability.apply(row,NexusMotionAvailability.fromNative(native,pin.namespace,pin.revision,row.getString("manifestChunk")))
                    }
                    if(!NexusKnowledgeCapabilities.current(row)){
                        val summary=NexusKnowledgeCapabilities.fromVerified(native,pin,row.getString("manifestChunk"),signal)
                        NexusKnowledgeCapabilities.apply(row,summary)
                    }
                    save(c,File(dir,pin.sha+".json"),row)
                }
                signal.throwIfCanceled()
                save(c,head,row)
            }
        }
        if(pin.profile=="K01")runCatching{current(c,pin.namespace)?.let{NexusK07IntakeQueue.characterChanged(c,it)}}
    }
    private fun fullEvolutionOpening(admission:NexusNativeTaskOptions.Admission)=p.copy(admission.trust)
        .put("resources",admission.resources).put("maximumStoreBytes",admission.maximumStoreBytes)
        .put("maximumScratchStorageBytes",admission.maximumScratchStorageBytes).put("maximumScratchWriteBytes",admission.maximumScratchWriteBytes)
        .apply{admission.accelerationQualifications?.let{put("accelerationQualifications",it)}}
    private fun evolutionAdmission(row:JSONObject)=NexusNativeTaskOptions.parse(
        (row.optJSONObject("evolutionOpening")?:row.getJSONObject("opening")).toString())
    internal fun studyEvolutionAdmission(c:Context,pin:NexusPrivateReviewSource.Binding)=evolutionAdmission(metadata(c,pin))
    private fun localSignerMatches(c:Context,namespace:String,admission:NexusNativeTaskOptions.Admission):Boolean{
        val local=NexusExecutableKeys.retainedPublicKey(c)?:return false
        val keys=admission.trust.optJSONObject("trustedKeys")?.optJSONArray(namespace)?:return false
        return (0 until keys.length()).any{keys.optString(it)==local}
    }
    internal fun canEvolveLocally(c:Context,row:JSONObject):Boolean=
        runCatching{localSignerMatches(c,row.getString("namespace"),evolutionAdmission(row))||
            NexusKnowledgeEvolution.key(c,row.getString("namespace"))!=null}.getOrDefault(false)
    private fun <T> withOwnerSigner(c:Context,row:JSONObject,key:android.net.Uri?,signal:CancellationSignal,use:(File)->T):T{
        val admission=evolutionAdmission(row)
        if(localSignerMatches(c,row.getString("namespace"),admission))return NexusExecutableKeys.withSigner(c,use)
        val document=checkNotNull(key?:NexusKnowledgeEvolution.key(c,row.getString("namespace"))){"Connect this Knowledge owner's existing signing document once"}
        require(NexusRetainedRead.has(c,document)){"Renew access to this Knowledge owner's signing document"}
        return NexusNativeMigration.pinned(c,document,signal,32){file->require(file.length()==32L);use(file)}
    }
    /** Direct file-owned evolution uses an independent copy of the exact
     * selected revision. Original bytes and their previous locators are
     * never edited or overwritten. The native file itself reconciles and
     * validates the proposed domain change before publication. */
    internal fun current(c:Context,namespace:String):JSONObject?=selected(c,folder(c,namespace))
    internal fun studyBatchResult(c:Context,namespace:String,id:String):JSONObject?{
        require(p.sha.matches(id))
        val dir=folder(c,namespace)
        java.nio.file.Files.newDirectoryStream(dir.toPath(),"*.json").use{paths->
            for(path in paths){
                val file=path.toFile();if(!p.sha.matches(file.nameWithoutExtension)||file.canonicalFile!=file)continue
                val row=read(file)
                if(row.optJSONObject("directStudyEvolution")?.optString("intakeBatch")==id||
                    row.optJSONObject("directEvolution")?.optString("intakeBatch")==id){
                    val pin=binding(row);require(pin.namespace==namespace&&pin.sha==file.nameWithoutExtension)
                    val exact=metadata(c,pin);extent(c,pin)
                    return exact
                }
            }
        }
        return null
    }

    /** Name an independently authored, still unnamed Character. The native
     * constructor derives the one changed signed root from its exact parent;
     * it does not accept a replacement profile or appearance from the host. */
    fun nameAuthoredOriginal(c:Context,selectedRow:JSONObject,name:String,signal:CancellationSignal):JSONObject{
        val pin=binding(selectedRow);val title=name.trim()
        require(pin.profile=="K01"&&title.isNotBlank()&&title.none{Character.isISOControl(it)})
        val dir=folder(c,pin.namespace)
        RandomAccessFile(File(dir,"write.lock"),"rw").use{handle->
            (handle.channel.tryLock()?:error("Knowledge is being revised")).use{
                val actual=requireNotNull(selected(c,dir));require(binding(actual)==pin){"Reopen the current Character revision"}
                val proof=actual.getJSONObject("originalProjectIdentity")
                require(actual.optBoolean("authoredOriginalDesign")&&proof.optBoolean("unnamedOriginal")&&
                    actual.optString("authoredOriginalName").isBlank()&&title!=proof.getString("identity"))
                val currentIdentity=NexusK01IdentificationIntake.inspect(c,actual,signal).getJSONObject("identity")
                require(currentIdentity.getString("canonicalForm")==NexusOriginalCharacterDesign.localIdentity(proof)&&
                    currentIdentity.getString("name")==proof.getString("identity"))
                val source=file(c,pin,signal)
                val admission=evolutionAdmission(actual)
                NexusPhoneBudget.ready(c,signal)
                val maximum=minOf(admission.maximumStoreBytes,NexusPhoneBudget.spendable(dir),
                    NexusNativeTaskOptions.positiveInteger(admission.resources,"output_bytes"))
                require(maximum>=pin.bytes){"Not enough admitted workspace for the existing Character and its new signed name"}
                val stage=File(dir,"name-"+java.util.UUID.randomUUID()+".asterion")
                try{
                    val request=p.copy(admission.trust).put("construct",true).put("edit",true)
                        .put("namespace",pin.namespace).put("profile","K01").put("authorityEpoch",System.currentTimeMillis())
                        .put("maximumCandidateBytes",maximum).put("baseFile",source.path).put("expectedRevision",pin.revision)
                        .put("stagingPath",stage.path).put("path",File(dir,"operative-target.asterion").path)
                        .put("budget",NexusNativeTaskOptions.checkedSessionBudget(NexusNativeTaskOptions.sessionBudget(admission),admission))
                        .put("nameOriginalCharacter",JSONObject().put("identityKey",proof.getString("identityKey")).put("name",title))
                        .put("records",JSONObject().apply{for(table in listOf("objects","assertions","relations","mechanisms"))put(table,JSONObject())})
                        .put("exports",JSONObject()).put("chunks",JSONArray()).put("ownedRoots",JSONArray())
                        .put("evidenceRoots",JSONArray()).put("validationReceipts",JSONArray())
                    NexusResidentBudget.requireOpening(c,request)
                    val result=withOwnerSigner(c,actual,null,signal){signer->
                        NexusFirstFiles.constructIntegrated(p.copy(request).put("signingKeyFile",signer.path).toString(),signal)
                    }
                    val revision=result.getString("revision");val sha=result.getString("candidateSha256")
                    val bytes=result.getLong("candidateBytes");val manifest=result.getString("manifestChunk")
                    require(result.getString("profile")=="K01"&&result.getString("namespace")==pin.namespace&&
                        result.getBoolean("nativeProfileValid")&&result.getBoolean("closureVerified")&&!result.getBoolean("published")&&
                        revision!=pin.revision&&p.sha.matches(revision)&&p.sha.matches(sha)&&p.sha.matches(manifest)&&
                        result.getString("candidateFile")==stage.path&&stage.length()==bytes&&bytes in 1..maximum)
                    val opening=knowledgeOpening(admission,admission.trust,bytes)
                    val nextAdmission=NexusNativeTaskOptions.parse(opening.toString())
                    val options=p.copy(nextAdmission.trust).put("revision",revision).put("preservedBaselineSha256",sha).put("compute",false).put("edit",false)
                    NexusNativeTaskOptions.applyOpeningGrant(options,nextAdmission)
                    NexusResidentBudget.requireOpening(c,options)
                    val nextPin=NexusPrivateReviewSource.Binding("knowledge",sha,pin.namespace,"K01",revision,sha,bytes)
                    val caps=NativePackage.openEmbedded(stage,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
                        signal.setOnCancelListener(native::cancel)
                        try{
                            val info=JSONObject(native.request("""{"method":"inspect"}"""))
                            require(p.same(info.getJSONObject("discovery").getJSONObject("autonomousOriginalCharacter"),proof))
                            val closure=JSONObject(native.request("""{"method":"verifyClosure","semanticTables":true}"""))
                            val report=closure.getJSONObject("report")
                            require(closure.getBoolean("complete")&&report.getString("signedManifestChunk")==manifest&&
                                report.getString("revision")==revision&&report.getString("namespace")==pin.namespace&&
                                report.getLong("physicalBytes")==bytes&&report.getLong("committedBytes")==bytes)
                            require(JSONObject(native.request("""{"method":"derivativeValidate"}""")).getString("state")=="structurally-admissible")
                            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                                .put("namespace",pin.namespace).put("revision",revision)
                            val metadata=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",manifest).toString()))
                            val objectId=metadata.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
                            val identity=JSONObject(native.request(query("get").put("kind","objects").put("id",objectId)
                                .put("pointer","/payload/data/character/identity").put("limit",1).toString()))
                                .getJSONArray("records").getJSONObject(0).getJSONObject("value")
                            require(identity.getString("name")==title&&identity.getString("canonicalForm")==currentIdentity.getString("canonicalForm"))
                            NexusKnowledgeCapabilities.fromVerified(native,nextPin,manifest,signal)
                        }finally{signal.setOnCancelListener(null)}
                    }
                    signal.throwIfCanceled()
                    val row=p.copy(actual).put("title",title).put("authoredOriginalName",title)
                        .put("revision",revision).put("sha256",sha).put("bytes",bytes).put("manifestChunk",manifest)
                        .put("opening",opening).put("evolutionOpening",fullEvolutionOpening(admission))
                        .put("previousRevision",pin.revision).put("previousSha",pin.sha).put("qualityAccepted",false)
                        .put("created",System.currentTimeMillis())
                    for(stale in listOf("identificationRegistration","canonicalAssociation","creatorReviewDigest","knowledgeStatus","missingObligations"))
                        row.remove(stale)
                    NexusKnowledgeCapabilities.apply(row,caps)
                    val target=File(dir,sha+".asterion");require(target.canonicalFile==target)
                    if(!target.exists())require(stage.renameTo(target))else require(target.length()==bytes)
                    save(c,File(dir,sha+".json"),row);save(c,File(dir,"head.json"),row)
                    NexusResultIndex.published(c){listOf(NexusResultIndex.knowledge(row))}
                    runCatching{NexusK07IntakeQueue.characterChanged(c,row)}
                    return row
                }finally{if(stage.exists())stage.delete()}
            }
        }
    }

    fun directEvolution(c:Context,selectedRow:JSONObject,request:JSONObject,key:android.net.Uri?,signal:CancellationSignal,beforeCommit:()->Unit={}):JSONObject{
        val pin=binding(selectedRow)
        require(pin.profile in setOf("K01","K02","K03","K04","K05","K06"))
        val dir=folder(c,pin.namespace)
        val operation=request.getString("operation")
        require(operation in setOf("describe","preview","apply","learn"))
        val writeOperation=operation!="describe"
        RandomAccessFile(File(dir,"write.lock"),"rw").use{handle->
            (handle.channel.tryLock()?:error("Knowledge is being revised")).use{
                val actual=requireNotNull(selected(c,dir))
                require(binding(actual)==pin){"Reopen the current Knowledge revision"}
                val source=extent(c,pin)
                val admission=evolutionAdmission(actual)
                NexusNativeHost.initialize(c)
                val stage=File(dir,"evolve-"+pin.sha+".pending")
                fun invoke(target:File,keyFile:File?):JSONObject{
                    val host=NexusNativeTaskOptions.durable(c,pin.revision,admission)
                        .put("taskGrant",false).put("executionAuthorized",false)
                        .put("knowledgeDirectEvolution",JSONObject().put("namespace",pin.namespace).put("request",request).put("write",writeOperation))
                    val options=p.copy(admission.trust).put("compute",true).put("edit",writeOperation)
                        .put("revision",pin.revision).put("taskRuntime",host)
                    if(keyFile!=null)options.put("signingKeyFile",keyFile.path)
                    NexusNativeHost.configureTrustedCompute(c,options,admission)
                    return NativePackage.openEmbedded(target,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
                        signal.setOnCancelListener(native::cancel)
                        try{
                            val cap=JSONObject(native.request("""{"method":"capabilities"}"""))
                            require(cap.getString("namespace")==pin.namespace&&cap.getString("revision")==pin.revision&&
                                cap.getString("profile")==pin.profile&&cap.getString("authority")=="Authorized")
                            signal.throwIfCanceled()
                            JSONObject(native.request(JSONObject().put("method","nativeKnowledgeDirectEvolution")
                                .put("expected",pin.revision).put("request",request).toString()))
                        }finally{signal.setOnCancelListener(null)}
                    }
                }
                if(!writeOperation){
                    val digest=java.security.MessageDigest.getInstance("SHA-256")
                    source.inputStream().buffered().use{input->
                        val buffer=ByteArray(128*1024);var count=0L
                        while(true){signal.throwIfCanceled();val n=input.read(buffer);if(n<0)break
                            require(n>0&&n.toLong()<=pin.bytes-count);count+=n;digest.update(buffer,0,n)}
                        require(count==pin.bytes&&p.hex(digest.digest())==pin.sha)
                    }
                    return invoke(source,null)
                }
                require(canEvolveLocally(c,actual)||key!=null&&NexusRetainedRead.has(c,key)){"Retain this Knowledge owner's signing document once"}
                require(stage.canonicalFile==stage)
                // Interrupted, never-published work is not a new selected
                // revision. Recover by replaying the same immutable parent.
                if(stage.exists())require(stage.delete())
                require(NexusPhoneBudget.spendable(dir)>=pin.bytes){"Not enough space to preserve the existing Knowledge revision"}
                try{
                    val digest=java.security.MessageDigest.getInstance("SHA-256")
                    source.inputStream().buffered().use{input->stage.outputStream().use{output->
                        val buffer=ByteArray(128*1024);var count=0L
                        while(true){signal.throwIfCanceled();val n=input.read(buffer);if(n<0)break
                            require(n>0&&n.toLong()<=pin.bytes-count);count+=n;digest.update(buffer,0,n);output.write(buffer,0,n)}
                        require(count==pin.bytes&&p.hex(digest.digest())==pin.sha)
                        output.fd.sync()
                    }}
                    val response=withOwnerSigner(c,actual,key,signal){keyFile->invoke(stage,keyFile)}
                    if(operation=="preview"){
                        require(response.getString("state")=="reconciled-preview"&&!response.getBoolean("published"))
                        return response
                    }
                    if(response.optString("state")=="no-change"&&!response.optBoolean("published"))return response
                    require(response.optBoolean("published")&&response.optBoolean("independentKnowledgeEvolution"))
                    val revision=response.getString("revision");require(p.sha.matches(revision)&&revision!=pin.revision)
                    val bytes=stage.length();require(bytes>0)
                    val nextDigest=java.security.MessageDigest.getInstance("SHA-256")
                    stage.inputStream().buffered().use{input->
                        val buffer=ByteArray(128*1024);var count=0L
                        while(true){signal.throwIfCanceled();val n=input.read(buffer);if(n<0)break
                            require(n>0&&n.toLong()<=bytes-count);count+=n;nextDigest.update(buffer,0,n)}
                        require(count==bytes)
                    }
                    val sha=p.hex(nextDigest.digest())
                    val verifiedOptions=p.copy(admission.trust).put("compute",false).put("edit",false).put("revision",revision)
                        .put("preservedBaselineSha256",sha)
                    NexusNativeTaskOptions.applyOpeningGrant(verifiedOptions,admission)
                    NexusResidentBudget.requireOpening(c,verifiedOptions)
                    val verified=NativePackage.openEmbedded(stage,verifiedOptions.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
                        signal.setOnCancelListener(native::cancel)
                        try{
                            val closure=JSONObject(native.request("""{"method":"verifyClosure","semanticTables":true}"""))
                            val report=closure.getJSONObject("report");val manifest=report.getString("signedManifestChunk")
                            require(closure.getBoolean("complete")&&p.sha.matches(manifest)&&report.getString("namespace")==pin.namespace&&
                                report.getString("revision")==revision&&report.getString("profile")==pin.profile&&
                                report.getLong("committedBytes")==bytes&&report.getLong("physicalBytes")==bytes&&report.getLong("ignoredTailBytes")==0L)
                            val structure=JSONObject(native.request("""{"method":"derivativeValidate"}"""))
                            require(structure.getString("state")=="structurally-admissible")
                            val verified=JSONObject().put("manifest",manifest).put("structure",structure)
                            if(pin.profile=="K01"){
                                fun query(op:String)=JSONObject().put("method","nativeQuery").put("operation",op)
                                    .put("namespace",pin.namespace).put("revision",revision)
                                val meta=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",manifest).toString()))
                                val objectId=meta.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
                                val identity=JSONObject(native.request(query("get").put("kind","objects").put("id",objectId)
                                    .put("pointer","/payload/data/character/identity").put("limit",1).toString()))
                                    .getJSONArray("records").getJSONObject(0).getJSONObject("value")
                                verified.put("profileObject",objectId).put("localIdentity",identity.getString("canonicalForm"))
                                    .put("actualIdentityName",identity.optString("name"))
                            }
                            val exactPin=NexusPrivateReviewSource.Binding("knowledge",sha,pin.namespace,pin.profile,revision,sha,bytes)
                            verified.put("signedCapabilities",NexusKnowledgeCapabilities.fromVerified(native,exactPin,manifest,signal))
                            verified
                        }finally{signal.setOnCancelListener(null)}
                    }
                    signal.throwIfCanceled()
                    val row=p.copy(actual).put("revision",revision).put("sha256",sha).put("bytes",bytes)
                        .put("manifestChunk",verified.getString("manifest")).put("opening",knowledgeOpening(admission,admission.trust,bytes))
                        .put("evolutionOpening",fullEvolutionOpening(admission))
                        .put("qualityAccepted",false).put("previousRevision",pin.revision).put("previousSha",pin.sha)
                        .put("created",System.currentTimeMillis()).put("directEvolution",JSONObject().put("parent",pin.revision)
                            .put("patchId",response.getString("patchId")).put("learnedFromOwnedObservation",response.optBoolean("learnedFromOwnedObservation"))
                            .apply{if(operation=="learn"){put("law",request.getString("law"));put("evidence",request.getJSONArray("evidence"))
                                request.optString("intakeBatch").takeIf{p.sha.matches(it)}?.let{put("intakeBatch",it)}}
                                response.optJSONObject("themeImpact")?.let{put("themeImpact",it)}})
                    // The newly signed edition must not inherit the previous
                    // edition's empirical acceptance as if the edit were an
                    // independent production-quality witness.
                    row.remove("creatorReviewDigest")
                    if(pin.profile=="K05"){
                        NexusArtistKnowledgeStatus.merge(row,NexusArtistKnowledgeStatus.capabilities(
                            verified.getJSONObject("structure"),revision,verified.getString("manifest")))
                    }
                    if(pin.profile=="K01"){
                        row.remove("canonicalAssociation")
                        row.remove("knowledgeStatus");row.remove("missingObligations");row.remove("incomplete")
                        val identity=verified.getString("localIdentity")
                        actual.optJSONObject("originalProjectIdentity")?.takeIf{it.optBoolean("unnamedOriginal")}?.let{proof->
                            val named=verified.optString("actualIdentityName").trim()
                            if(identity==NexusOriginalCharacterDesign.localIdentity(proof)&&named.isNotBlank()&&named!=proof.optString("identity"))
                                row.put("title",named).put("authoredOriginalName",named)
                        }
                        // Initial admission remains a fact about the lineage,
                        // but a K07 comparison must attach the new exact head.
                        if(actual.optBoolean("independentCreatorAdmitted")||actual.optBoolean("collectionIndependentlyAdmitted")){
                            row.put("independentCreatorAdmitted",false).put("collectionIndependentlyAdmitted",false)
                            row.put("identificationRegistration",JSONObject().put("state","pending-k07-association")
                                .put("namespace",pin.namespace).put("revision",revision).put("object",verified.getString("profileObject"))
                                .put("manifestChunk",verified.getString("manifest")).put("sha256",sha).put("localIdentity",identity))
                        }
                    }
                    NexusKnowledgeCapabilities.apply(row,verified.getJSONObject("signedCapabilities"))
                    val target=File(dir,sha+".asterion");require(target.canonicalFile==target)
                    beforeCommit()
                    if(!target.exists())require(stage.renameTo(target))
                    else require(target.length()==bytes)
                    save(c,File(dir,sha+".json"),row)
                    save(c,File(dir,"head.json"),row)
                    NexusResultIndex.published(c){listOf(NexusResultIndex.knowledge(row))}
                    if(pin.profile=="K01")runCatching{NexusK07IntakeQueue.characterChanged(c,row)}
                    return JSONObject().put("state","evolved").put("row",row).put("qualityAccepted",false).apply{
                        response.optJSONObject("themeImpact")?.let{put("themeImpact",it)}
                    }
                }finally{if(stage.exists())stage.delete()}
            }
        }
    }
    fun opening(c:Context,row:JSONObject):Intent{
        val pin=binding(row)
        val exact=metadata(c,pin)
        require(exact.opt("project")==row.opt("project")&&exact.opt("manifestChunk")==row.opt("manifestChunk"))
        // The worker opening validates (or restores) exact bytes. Do not
        // reject an archived revision merely because it is not resident.
        if(pin.profile=="K07")return NexusKnowledgeQuestionsActivity.intent(c,pin)
        return Intent(c,NexusNativeAsterionActivity::class.java).setData(NexusPrivateReviewSource.uri(c,pin))
            .putExtra("title",NexusInitialBaselines.profiles.getValue(pin.profile)+" Knowledge")
    }
    fun export(c:Context,row:JSONObject,destination:android.net.Uri,signal:CancellationSignal=CancellationSignal(),
               progress:(String)->Unit={}){
        val pin=binding(row)
        NexusNativeOutputGrant.export(c,file(c,pin),pin.bytes,pin.sha,destination,signal,progress)
    }
    /** Producer results contain handles. Read the actual retained semantic
     * object through the pinned native session, never a UI projection. */
    fun retain(c:Context,producer:NexusPrivateReviewSource.Binding,native:NativePackage,raw:String,signal:CancellationSignal,
               delivery:NexusIntegratedResults.Delivery){
        try{retainChecked(c,producer,native,raw,signal,delivery)}
        catch(failure:Exception){throw java.io.IOException("Knowledge construction remains incomplete: "+failure.message,failure)}
    }
    private fun retainChecked(c:Context,producer:NexusPrivateReviewSource.Binding,native:NativePackage,raw:String,signal:CancellationSignal,
                              delivery:NexusIntegratedResults.Delivery){
        require(producer.profile=="E09"&&producer.kind=="integrated")
        // A native result arrives as one JNI string, but neither an
        // eight-MiB descriptor ceiling nor a 256-proposal quota is needed.
        // Validate the complete JSON first; then retain exact handles one
        // at a time without building an additional DOM of the handle roster.
        val resultDigest=NexusJournalWire.utf8Digest(raw,signal::throwIfCanceled)
        android.util.JsonReader(java.io.StringReader(raw)).use{reader->
            reader.beginObject();var objectsSeen=false
            while(reader.hasNext()){
                signal.throwIfCanceled()
                if(reader.nextName()=="objects"){require(!objectsSeen);objectsSeen=true}
                reader.skipValue()
            }
            reader.endObject();require(reader.peek()==android.util.JsonToken.END_DOCUMENT)
        }
        android.util.JsonReader(java.io.StringReader(raw)).use{reader->
            reader.beginObject()
            while(reader.hasNext()){
                signal.throwIfCanceled()
                if(reader.nextName()!="objects"||reader.peek()!=android.util.JsonToken.BEGIN_ARRAY){reader.skipValue();continue}
                reader.beginArray();var ordinal=0
                while(reader.hasNext()){
                    signal.throwIfCanceled();val handle=JSONObject()
                    reader.beginObject()
                    while(reader.hasNext())when(val name=reader.nextName()){
                        "object","namespace","revision"->{require(!handle.has(name));handle.put(name,reader.nextString())}
                        "hostView","outputView"->{require(!handle.has(name));handle.put(name,reader.nextBoolean())}
                        else->reader.skipValue()
                    }
                    reader.endObject()
                    val i=ordinal;ordinal=Math.incrementExact(ordinal)
                    val query=JSONObject().put("method","nativeQuery").put("operation","get").put("kind","objects")
                        .put("id",handle.getString("object")).put("namespace",handle.getString("namespace"))
                        .put("revision",handle.getString("revision")).put("limit",1)
                    for(flag in listOf("hostView","outputView"))if(handle.has(flag))query.put(flag,handle.get(flag))
                    val reply=native.request(query.toString())
                    require(NexusJournalWire.admitLocal(NexusJournalWire.utf8Extent(reply,signal::throwIfCanceled)))
                    val literal=Json.parseToJsonElement(reply).jsonObject["records"] as? kotlinx.serialization.json.JsonArray?:continue
                    val record=literal.singleOrNull()?.jsonObject?:continue
                    require(record["id"]==kotlinx.serialization.json.JsonPrimitive(handle.getString("object")))
                    val payload=record["payload"]?.jsonObject?:continue
                    val value=payload["proposedKnowledge"] as? JsonObject?:continue
                    val candidate=value["nativeCandidate"] as? JsonObject?:value
                    // Partial symbolic plans are never converted to descriptive files.
                    if(!candidate.containsKey("records")||!candidate.containsKey("exports"))continue
                    materialize(c,producer,candidate,raw,signal,delivery=delivery,
                        proposal=ProposalSpan(i,p.digest(record.toString()),resultDigest,delivery.ordinaryGeneration?.getString("digest")))
                }
                reader.endArray()
            }
            reader.endObject()
        }
    }

    fun resolve(c:Context,namespace:String,sha:String):JSONObject{
        require(p.sha.matches(sha))
        val row=read(File(folder(c,namespace),"$sha.json"))
        require(row.getString("namespace")==namespace&&row.getString("sha256")==sha)
        return metadata(c,binding(row))
    }
    // The writer uses the producer's approved stage budget. A new Knowledge
    // file gets only its own namespace/key and ordinary operating ceilings;
    // a large output allowance must not silently expand its scratch, compute
    // or signing authority. Readback scales with the file, never past E09.
    private fun knowledgeOpening(creator:NexusNativeTaskOptions.Admission,trust:JSONObject,size:Long,methodology:Boolean=false):JSONObject{
        // A complete K02 is itself an operative user-authored file, not a
        // small static inspection profile. Preserve its checked owner grant
        // across retention/import rather than narrowing it to unrelated
        // default operation memory, work or journal ceilings.
        val defaults=NexusNativeTaskOptions.defaultResources()
        val limits=if(methodology)p.copy(creator.resources) else defaults
        val standard=defaults.getLong("output_bytes")
        val reads=Math.multiplyExact(size,4L)
        limits.put("read_bytes",maxOf(limits.getLong("read_bytes"),reads))
        // Whole byte preservation, signed closure, semantic traversal and
        // readback are charged separately. Derive this from actual retained
        // bytes only; never convert an output ceiling into extra work.
        limits.put("work",maxOf(limits.getLong("work"),Math.addExact(Math.multiplyExact(reads,2L),100_000_000L)))
        for(field in limits.keys().asSequence().toList()){
            limits.put(field,minOf(limits.getLong(field),creator.resources.getLong(field)))
        }
        // The preserved reader charges a read and one work unit for each
        // physical byte, in addition to the signed opening and closure.
        // Leave those independent limits in force; never convert a large
        // output grant into extra computational work.
        require(size<limits.getLong("work")&&size<limits.getLong("read_bytes")){
            "The Knowledge revision exceeds the separate signed-readback work or read allowance"
        }
        return p.copy(trust).put("resources",limits).put("maximumStoreBytes",if(methodology)creator.maximumStoreBytes else maxOf(1L shl 20,size))
            .put("maximumScratchStorageBytes",if(methodology)creator.maximumScratchStorageBytes else minOf(standard,creator.maximumScratchStorageBytes))
            .put("maximumScratchWriteBytes",if(methodology)creator.maximumScratchWriteBytes else minOf(standard,creator.maximumScratchWriteBytes))
    }
    /** A complete signed K02 may be authored externally. Verify the actual
     * immutable Methods, original closure and publisher before placing it in
     * the same Knowledge catalogue. It is not an E09 production receipt and
     * does not claim independent empirical acceptance on import. */
    fun importMethodology(c:Context,uri:android.net.Uri,admission:NexusNativeTaskOptions.Admission,
                          signal:CancellationSignal):JSONObject=
        NexusSignedCarrierStage.stageWithAdmission(c,uri,admission,setOf("K02"),signal).use{stage->
            retainMethodologyCarrier(c,stage,admission,signal,null)
        }

    internal fun ownerMethodologyHead(c:Context,namespace:String):JSONObject?=selected(c,folder(c,namespace))

    /** Exact immutable bundle revision; never identify by a title or a current head. */
    internal fun ownerMethodologySource(c:Context,namespace:String,sourceSha:String):JSONObject?{
        require(p.sha.matches(sourceSha))
        val directory=folder(c,namespace)
        val current=selected(c,directory)
        if(current!=null&&current.optString("bundledSourceSha256")==sourceSha){
            require(current.getString("profile")=="K02");return current
        }
        val files=checkNotNull(directory.listFiles()){"Cannot inspect retained owner Methodology receipts"}
        var retained:JSONObject?=null
        for(name in NexusOwnerMethodologyRecovery.committedReceiptNames(files.filter{it.isFile}.map{it.name})){
            val file=File(directory,name);require(file.canonicalFile==file&&listOf(".bak",".new").all{suffix->
                val sibling=File(file.path+suffix);sibling.canonicalFile==sibling})
            // AtomicFile itself owns backup recovery. The bounded read and
            // exact immutable receipt are required, not a second unsigned
            // raw read or a swallowed pressure/integrity failure.
            val row=AtomicFile(file).openRead().use{input->
                if(!NexusJournalWire.admitLocal(input.channel.size()))throw NexusResidentBudget.MemoryPressure()
                JSONObject(input.readBytes().toString(Charsets.UTF_8))
            }
            require(row.getString("namespace")==namespace&&row.getString("sha256")==name.removeSuffix(".json"))
            if(row.optString("bundledSourceSha256")!=sourceSha)continue
            val exact=metadata(c,NexusPrivateReviewSource.Binding("knowledge",row.getString("sha256"),namespace,"K02",
                row.getString("revision"),row.getString("sha256"),row.getLong("bytes")))
            check(retained==null){"Multiple retained signed carriers for the exact Methodology source; preserve their identities without choosing a historical head."}
            retained=exact
        }
        return retained
    }

    /** Recover the exact predecessor-to-bundle head swap after a crash.
     * A newer owner-authored or evolved head never changes implicitly. */
    internal fun recoverOwnerMethodologyPromotion(c:Context,namespace:String,sourceSha:String,previousSourceSha:String?):JSONObject?{
        require((previousSourceSha==null||p.sha.matches(previousSourceSha))&&p.sha.matches(sourceSha))
        val directory=folder(c,namespace)
        RandomAccessFile(File(directory,"write.lock"),"rw").use{handle->
            (handle.channel.tryLock()?:error("Knowledge is already being revised")).use{
                val previous=selected(c,directory)?:return null
                val retained=ownerMethodologySource(c,namespace,sourceSha)?:return previous
                val promote=previousSourceSha!=null&&previous.optString("bundledSourceSha256")==previousSourceSha
                if(promote)save(c,File(directory,"head.json"),retained)
                // Receipt indexing is repeatable and publication keyed to the
                // exact immutable carrier, not a mutable head locator.
                NexusResultIndex.published(c){listOf(NexusResultIndex.knowledge(retained))}
                return if(promote)retained else previous
            }
        }
    }

    internal fun importOwnerMethodology(c:Context,file:File,namespace:String,sourceSha:String,admission:NexusNativeTaskOptions.Admission,
                               signal:CancellationSignal,previousSourceSha:String?=null):JSONObject{
        require(p.sha.matches(sourceSha))
        require(previousSourceSha==null||p.sha.matches(previousSourceSha))
        return NexusSignedCarrierStage.bundledMethodology(c,file,admission,signal).use{stage->
            require(stage.descriptor().getString("namespace")==namespace)
            retainMethodologyCarrier(c,stage,admission,signal,sourceSha,previousSourceSha)
        }
    }

    private fun retainMethodologyCarrier(c:Context,stage:NexusSignedCarrierStage,admission:NexusNativeTaskOptions.Admission,
                                signal:CancellationSignal,bundledSourceSha:String?,previousSourceSha:String?=null):JSONObject=run{
            stage.requireCurrent(c)
            val source=stage.file();val descriptor=stage.descriptor()
            val namespace=descriptor.getString("namespace");val revision=descriptor.getString("revision")
            val sha=descriptor.getString("sha256");val bytes=descriptor.getLong("bytes")
            val manifest=descriptor.getString("manifestChunk")
            val opening=knowledgeOpening(admission,admission.trust,bytes,methodology=true)
            val retainedAdmission=NexusNativeTaskOptions.parse(opening.toString())
            val observed=NexusSignedCarrierStage.open(c,source,retainedAdmission,signal,revision,sha,methodology=true){native->
                val valid=JSONObject(native.request("""{"method":"derivativeValidate"}"""))
                require(valid.getString("state")=="structurally-admissible"){"The signed K02 structure is incomplete"}
                fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                    .put("namespace",namespace).put("revision",revision)
                val closure=JSONObject(native.request("""{"method":"verifyClosure","semanticTables":true}"""))
                val report=closure.getJSONObject("report")
                require(closure.getBoolean("complete")&&report.getString("signedManifestChunk")==manifest&&
                    report.getString("namespace")==namespace&&report.getString("revision")==revision&&
                    report.getString("profile")=="K02"&&report.getLong("physicalBytes")==bytes&&
                    report.getLong("committedBytes")==bytes&&report.getLong("ignoredTailBytes")==0L)
                val metadata=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",manifest).toString()))
                require(metadata.getBoolean("complete")&&metadata.getString("profile")=="K02"&&
                    metadata.getString("namespace")==namespace&&metadata.getString("revision")==revision&&metadata.getString("manifestChunk")==manifest)
                val exports=metadata.getJSONObject("exports")
                require(listOf("methodology.construct","methodology.validate","methodology.produce-task").all{exports.has(it)}){
                    "This is not a complete operative Methodology. It can still be opened as its original study."
                }
                val root=exports.getJSONObject("asterion.profile").getString("object")
                val result=JSONObject(native.request(query("get").put("kind","objects").put("id",root)
                    .put("pointer","/payload/data/methodology/purpose").put("limit",1).toString()))
                val rows=result.getJSONArray("records")
                require(result.getBoolean("complete")&&rows.length()==1&&rows.getJSONObject(0).getString("id")==root&&rows.getJSONObject(0).getBoolean("present"))
                val purpose=rows.getJSONObject(0).get("value")
                val title=when(purpose){
                    is JSONObject->purpose.optString("title").ifBlank{"Methodology"}
                    is String->purpose.ifBlank{"Methodology"}
                    else->"Methodology"
                }
                val exactPin=NexusPrivateReviewSource.Binding("knowledge",sha,namespace,"K02",revision,sha,bytes)
                JSONObject().put("title",title).put("dependencies",metadata.getJSONArray("dependencies"))
                    .put("signedCapabilities",NexusKnowledgeCapabilities.fromVerified(native,exactPin,manifest,signal)).apply{
                    val draw=JSONObject(native.request(query("get").put("kind","objects").put("id",root)
                        .put("pointer","/payload/data/methodology/themeInterpretation/automaticDraw").put("limit",1).toString()))
                    val drawRows=draw.getJSONArray("records")
                    require(draw.getBoolean("complete")&&drawRows.length()==1&&drawRows.getJSONObject(0).getString("id")==root)
                    drawRows.getJSONObject(0).takeIf{it.getBoolean("present")}?.optJSONObject("value")?.let{policy->
                        require(policy.getInt("minimumAtoms")>0&&policy.getInt("maximumAtoms")>=policy.getInt("minimumAtoms")&&policy.getInt("population")>0)
                        put("themeAutomaticDraw",policy)
                    }
                    // A separately imported signed written K02 is useful
                    // directly to E07, without E09 or a visual-study proxy.
                    if(exports.has("methodology.evaluate-written")){
                        val policyResult=JSONObject(native.request(query("get").put("kind","objects").put("id",root)
                            .put("pointer","/payload/data/methodology/writtenPolicy").put("limit",1).toString()))
                        val policyRows=policyResult.getJSONArray("records")
                        val policy=policyRows.optJSONObject(0)?.takeIf{it.optBoolean("present")}?.optJSONObject("value")
                        val source=policy?.optString("source").orEmpty()
                        val rules=policy?.optJSONArray("rules")
                        if(policyResult.optBoolean("complete")&&source.isNotBlank()&&(rules?.length()?:0)>0){
                            put("writtenSourceSha256",p.digest(source));put("writtenRuleCount",rules!!.length())
                        }
                    }
                }
            }
            stage.requireCurrent(c);signal.throwIfCanceled()
            val directory=folder(c,namespace)
            RandomAccessFile(File(directory,"write.lock"),"rw").use{handle->
                (handle.channel.tryLock()?:error("Knowledge is already being revised")).use{
                    val pin=NexusPrivateReviewSource.Binding("knowledge",sha,namespace,"K02",revision,sha,bytes)
                    val target=File(directory,sha+".asterion")
                    val rowFile=File(directory,sha+".json")
                    require(target.canonicalFile==target&&rowFile.canonicalFile==rowFile)
                    val previous=selected(c,directory)
                    require(previous==null||previous.getString("profile")=="K02")
                    val promoteBundle=bundledSourceSha!=null&&previousSourceSha!=null&&
                        previous?.optString("bundledSourceSha256")==previousSourceSha
                    if(bundledSourceSha!=null){
                        ownerMethodologySource(c,namespace,bundledSourceSha)?.let{retained->
                            if(previous==null||promoteBundle)save(c,File(directory,"head.json"),retained)
                            NexusResultIndex.published(c){listOf(NexusResultIndex.knowledge(retained))}
                            return@run retained
                        }
                    }
                    val existing=if(rowFile.exists())metadata(c,pin).also{
                        require(it.getString("manifestChunk")==manifest)
                    }else null
                    var linked=false
                    try{
                        if(!target.exists()){
                            java.nio.file.Files.createLink(target.toPath(),source.toPath());linked=true
                        }
                        // A recovered orphan must be the same original, not
                        // a same-length leftover from another transfer.
                        val digest=java.security.MessageDigest.getInstance("SHA-256")
                        target.inputStream().buffered().use{input->
                            val block=ByteArray(128*1024);var total=0L
                            while(true){signal.throwIfCanceled();val n=input.read(block);if(n<0)break
                                require(n>0&&n.toLong()<=bytes-total);digest.update(block,0,n);total+=n}
                            require(total==bytes&&p.hex(digest.digest())==sha)
                        }
                        val row=existing?:JSONObject().put("schema","nexus.operational-knowledge/1").put("profile","K02")
                            .put("namespace",namespace).put("revision",revision).put("sha256",sha).put("bytes",bytes)
                            .put("opening",opening).put("manifestChunk",manifest).put("title",observed.getString("title"))
                            .put("signedDependencies",observed.getJSONArray("dependencies")).put("project","")
                            .put("externalMethodology",bundledSourceSha==null).put("publisherNamespace",namespace)
                            .put("qualityAccepted",false).put("previousRevision",previous?.optString("revision")?:JSONObject.NULL)
                            .put("previousSha",previous?.optString("sha256")?:"").put("created",System.currentTimeMillis())
                        observed.optString("writtenSourceSha256").takeIf(p.sha::matches)?.let{
                            row.put("writtenSourceSha256",it).put("writtenRuleCount",observed.getInt("writtenRuleCount"))
                        }
                        row.put("writtenPolicyInspected",true)
                        observed.optJSONObject("themeAutomaticDraw")?.let{row.put("themeAutomaticDraw",it)}
                        bundledSourceSha?.let{row.put("bundledOwnerMethodology",true).put("bundledSourceSha256",it)}
                        NexusKnowledgeCapabilities.apply(row,observed.getJSONObject("signedCapabilities"))
                        signal.throwIfCanceled()
                        save(c,rowFile,row)
                        if(previous==null||promoteBundle)save(c,File(directory,"head.json"),row)
                        NexusResultIndex.published(c){listOf(NexusResultIndex.knowledge(row))}
                        row
                    }catch(failure:Throwable){
                        if(linked&&!rowFile.exists())target.delete()
                        throw failure
                    }
                }
            }
        }

    /** The independent E09 Creator can publish K01 before any K07 entry
     * exists. Reopen the exact reviewed native file and retain it in the
     * ordinary Knowledge library. Identification registration is a separate
     * downstream obligation; it is not evidence that Character creation ran.
     * This does not alter the native creator, its review, or canonical writes. */
    fun retainIndependentCreatorCharacter(c:Context,original:File,g:NexusNativeAcquisition.Grant,
            grant:NexusNativeCreator.Grant,receipt:JSONObject,signal:CancellationSignal):JSONObject{
        require(grant.profile=="K01")
        return retainIndependentCreatorKnowledge(c,original,g,grant,receipt,signal)
    }

    /** Reopen independently reviewed E09 output before committing it to the
     * ordinary Knowledge library. A written K02 has its own actual signed
     * source and executable policy, not an image-comparison substitute. */
    fun retainIndependentCreatorKnowledge(c:Context,original:File,g:NexusNativeAcquisition.Grant,
            grant:NexusNativeCreator.Grant,receipt:JSONObject,signal:CancellationSignal):JSONObject{
        val derivative=grant.profile
        require(derivative in setOf("K01","K02","K03","K04","K05","K06")&&receipt.getString("derivative")==derivative&&
            receipt.getString("producerNamespace")==g.namespace&&receipt.getString("producerRevision")==g.revision&&
            receipt.getString("job")==grant.job&&receipt.getBoolean("published")&&receipt.getBoolean("publicationReadbackVerified")&&
            receipt.getString("phase")=="complete")
        NexusNativeCreator.checkReview(receipt,grant)
        val sha=receipt.getString("publishedSha256");val bytes=receipt.getLong("publishedBytes")
        val revision=receipt.getString("revision");val namespace=grant.namespace
        require(p.sha.matches(sha)&&p.sha.matches(revision)&&p.uuid.matches(namespace)&&
            sha==receipt.getJSONObject("verification").getString("candidateSha256")&&
            bytes in 1..grant.limits.getLong("maximumCandidateBytes"))
        require(original.isFile&&original.canonicalFile==original&&
            original.path.startsWith(c.noBackupFilesDir.canonicalPath+File.separator))
        val directory=folder(c,namespace)
        RandomAccessFile(File(directory,"write.lock"),"rw").use{handle->
            (handle.channel.tryLock()?:error("Knowledge retention is already active")).use{
                signal.throwIfCanceled()
                val target=File(directory,sha+".asterion");val stage=File(directory,"retaining-creator-"+sha+".asterion")
                require(target.canonicalFile==target&&stage.canonicalFile==stage)
                if(!target.exists()&&!stage.exists())java.nio.file.Files.createLink(stage.toPath(),original.toPath())
                try{
                    val exact=if(target.exists())target else stage
                    require(exact.isFile&&exact.length()==bytes)
                    val digest=java.security.MessageDigest.getInstance("SHA-256")
                    exact.inputStream().buffered().use{input->
                        val buffer=ByteArray(128*1024);var total=0L
                        while(true){signal.throwIfCanceled();val n=input.read(buffer);if(n<0)break
                            require(n in 1..buffer.size&&n.toLong()<=bytes-total)
                            digest.update(buffer,0,n);total+=n}
                        require(total==bytes&&exact.length()==bytes&&p.hex(digest.digest())==sha)
                    }
                    val opening=knowledgeOpening(g.trust,g.trust.trust,bytes,methodology=derivative=="K02")
                    if(derivative in setOf("K02","K03","K04","K05","K06"))opening.put("maximumStoreBytes",g.trust.maximumStoreBytes)
                    val options=p.copy(g.trust.trust).put("revision",revision).put("edit",false)
                        .put("preservedBaselineSha256",sha).put("compute",false)
                    val retainedAdmission=NexusNativeTaskOptions.parse(opening.toString())
                    if(derivative=="K02")options.put("budget",NexusNativeTaskOptions.acquisitionBudget(retainedAdmission))
                    NexusNativeTaskOptions.applyOpeningGrant(options,retainedAdmission)
                    NexusResidentBudget.requireOpening(c,options)
                    val observed=NativePackage.openEmbedded(exact,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
                        signal.setOnCancelListener(native::cancel)
                        try{
                            val caps=JSONObject(native.request("""{"method":"capabilities"}"""))
                            require(caps.getString("namespace")==namespace&&caps.getString("revision")==revision&&
                                caps.getString("profile")==derivative&&caps.getString("authority")=="Authorized"&&
                                caps.getString("preservedBaselineSha256")==sha)
                            val closure=JSONObject(native.request("""{"method":"verifyClosure","semanticTables":true}"""))
                            val report=closure.getJSONObject("report");val manifest=report.getString("signedManifestChunk")
                            require(closure.getBoolean("complete")&&p.sha.matches(manifest)&&report.getString("namespace")==namespace&&
                                report.getString("revision")==revision&&report.getString("profile")==derivative&&
                                report.getLong("physicalBytes")==bytes&&report.getLong("committedBytes")==bytes&&report.getLong("ignoredTailBytes")==0L)
                            val structure=JSONObject(native.request("""{"method":"derivativeValidate"}"""))
                            require(structure.getString("state")=="structurally-admissible")
                            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                                .put("namespace",namespace).put("revision",revision)
                            val metadata=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",manifest).toString()))
                            require(metadata.getBoolean("complete")&&metadata.getString("profile")==derivative&&
                                metadata.getString("namespace")==namespace&&metadata.getString("revision")==revision&&metadata.getString("manifestChunk")==manifest)
                            val profile=metadata.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
                            fun member(pointer:String):Any{
                                val result=JSONObject(native.request(query("get").put("kind","objects").put("id",profile)
                                    .put("pointer",pointer).put("limit",1).toString()))
                                val rows=result.getJSONArray("records")
                                require(result.getBoolean("complete")&&rows.length()==1&&rows.getJSONObject(0).getString("id")==profile&&
                                    rows.getJSONObject(0).getBoolean("present"))
                                return rows.getJSONObject(0).get("value")
                            }
                            val observed=JSONObject().put("manifestChunk",manifest).put("object",profile)
                                .put("dependencies",metadata.getJSONArray("dependencies"))
                            if(derivative=="K01"){
                                val identity=member("/payload/data/character/identity") as JSONObject
                                val form=identity.getString("canonicalForm");require(form.isNotBlank())
                                require(form==grant.request.getString("identity")){"The actual retained K01 identity differs from its E09 objective"}
                                observed.put("identity",form).put("title",(identity.opt("name") as? String)?.takeIf{it.isNotBlank()}?:form)
                            }else if(derivative=="K03"){
                                val exports=metadata.getJSONObject("exports")
                                require(listOf("theme.resolve","theme.construct","theme.construct-task","theme.produce","theme.study").all{exports.has(it)})
                                val versions=member("/payload/content/theme.versions") as org.json.JSONArray
                                val identity=member("/payload/content/theme.identity") as org.json.JSONArray
                                require(versions.length()>0&&identity.length()==1)
                                val titleResult=JSONObject(native.request(query("get").put("kind","objects")
                                    .put("id",identity.getString(0)).put("pointer","/payload/title").put("limit",1).toString()))
                                val titleRows=titleResult.getJSONArray("records")
                                require(titleResult.getBoolean("complete")&&titleRows.length()==1&&
                                    titleRows.getJSONObject(0).getString("id")==identity.getString(0)&&titleRows.getJSONObject(0).getBoolean("present"))
                                observed.put("title",titleRows.getJSONObject(0).getString("value").ifBlank{grant.request.getString("identity")})
                                    .put("themeVersionCount",versions.length())
                            }else if(derivative=="K04"){
                                val exports=metadata.getJSONObject("exports")
                                require(listOf("style.apply","style.construct-passes","style.study").all{exports.has(it)})
                                val identity=member("/payload/data/style/identity") as JSONObject
                                val grammar=member("/payload/content/style.grammar") as org.json.JSONArray
                                val illustrations=member("/payload/content/style.illustrations") as org.json.JSONArray
                                observed.put("title",identity.optString("title").ifBlank{grant.request.getString("identity")})
                                    .put("styleGrammarCount",grammar.length()).put("styleIllustrationCount",illustrations.length())
                            }else if(derivative=="K05"){
                                val exports=metadata.getJSONObject("exports")
                                require(listOf("artist.compose","artist.develop","artist.articulate","artist.audition").all{exports.has(it)})
                                val identity=member("/payload/data/artist/identity") as JSONObject
                                val eras=member("/payload/data/artist/eras") as JSONObject
                                observed.put("title",identity.optString("title").ifBlank{
                                    identity.optString("name").ifBlank{grant.request.getString("identity")}})
                                    .put("artistEraCount",eras.length()).put("artistVoiceAvailable",exports.has("artist.voice")&&
                                        structure.getJSONObject("vocalAvailability").getBoolean("identityRealizationAvailable"))
                                    .put("artistVocalAvailability",structure.getJSONObject("vocalAvailability"))
                                    .put("artistIncompleteCapabilities",structure.getJSONArray("incompleteCapabilities"))
                            }else if(derivative=="K06"){
                                val exports=metadata.getJSONObject("exports")
                                require(listOf("motion.evaluate","motion.sample-fields","motion.sample-timeline",
                                    "motion.sample-observed-interval","motion.respond","motion.sample-authored-timeline","motion.sample-rig-cycle","motion.sample-rig-finite").any{exports.has(it)})
                                val identity=member("/payload/data/motion/identity") as JSONObject
                                observed.put("title",identity.optString("title").ifBlank{
                                    identity.optString("name").ifBlank{grant.request.getString("identity")}})
                                    .put("motionAvailability",NexusMotionAvailability.fromNative(native,namespace,revision,manifest))
                            }else{
                                val exports=metadata.getJSONObject("exports")
                                // A Methodology must own the real constructor,
                                // validation and Laboratory operations in its
                                // verified manifest, not just explanatory text.
                                require(listOf("methodology.construct","methodology.validate","methodology.produce-task").all{exports.has(it)})
                                val purpose=member("/payload/data/methodology/purpose")
                                val title=when(purpose){
                                    is String->purpose.takeIf{it.isNotBlank()}
                                    is JSONObject->(purpose.opt("title") as? String)?.takeIf{it.isNotBlank()}
                                    else->null
                                }
                                observed.put("title",title?:grant.request.getString("identity"))
                                val goals=grant.request.optJSONObject("objective")?.optJSONObject("goals")
                                if(goals?.optBoolean("writtenMethodology")==true){
                                    val policy=member("/payload/data/methodology/writtenPolicy") as JSONObject
                                    val source=policy.getString("source")
                                    val expected=goals.getString("authoredDocumentSha256")
                                    require(p.sha.matches(expected)&&p.digest(source)==expected&&policy.getJSONArray("rules").length()>0){
                                        "The saved Methodology must retain its exact authored document and executable rules"
                                    }
                                    observed.put("writtenSourceSha256",expected)
                                        .put("writtenRuleCount",policy.getJSONArray("rules").length())
                                }
                            }
                            val pin=NexusPrivateReviewSource.Binding("knowledge",sha,namespace,derivative,revision,sha,bytes)
                            observed.put("signedCapabilities",NexusKnowledgeCapabilities.fromVerified(native,pin,manifest,signal))
                            observed
                        }finally{signal.setOnCancelListener(null)}
                    }
                    signal.throwIfCanceled()
                    val rowFile=File(directory,sha+".json");val previous=selected(c,directory)
                    val pin=NexusPrivateReviewSource.Binding("knowledge",sha,namespace,derivative,revision,sha,bytes)
                    val row=if(rowFile.exists())metadata(c,pin)else JSONObject().put("schema","nexus.operational-knowledge/1")
                        .put("namespace",namespace).put("profile",derivative).put("revision",revision).put("sha256",sha)
                        .put("bytes",bytes).put("opening",opening).put("manifestChunk",observed.getString("manifestChunk"))
                        .put("title",observed.getString("title"))
                        .put("producer",g.namespace).put("producerRevision",g.revision).put("project","")
                        .put("signedDependencies",observed.getJSONArray("dependencies")).put("qualityAccepted",false)
                        .put("previousRevision",previous?.optString("revision")?:JSONObject.NULL)
                        .put("previousSha",previous?.optString("sha256")?:"").put("created",System.currentTimeMillis())
                    require(row.getString("manifestChunk")==observed.getString("manifestChunk"))
                    row.put("independentCreatorAdmitted",true).put("creatorReviewDigest",p.digest(receipt.getJSONObject("verification")))
                    row.put("evolutionOpening",fullEvolutionOpening(g.trust))
                    if(derivative=="K01"){
                        val existing=NexusCharacterReceipt.identity(row)
                        require(existing==null||existing==observed.getString("identity"))
                        if(existing==null)row.put("canonicalIdentity",observed.getString("identity"))
                        if(!row.optBoolean("collectionIndependentlyAdmitted")&&!row.has("canonicalAssociation")){
                            row.put("identificationRegistration",JSONObject().put("state","pending-k07-association")
                                .put("namespace",namespace).put("revision",revision).put("object",observed.getString("object"))
                                .put("manifestChunk",observed.getString("manifestChunk")).put("sha256",sha)
                                .put("localIdentity",observed.getString("identity")))
                        }
                    }else if(derivative=="K03"){
                        row.put("themeVersionCount",observed.getInt("themeVersionCount"))
                    }else if(derivative=="K04"){
                        row.put("styleGrammarCount",observed.getInt("styleGrammarCount"))
                            .put("styleIllustrationCount",observed.getInt("styleIllustrationCount"))
                    }else if(derivative=="K05"){
                        row.put("artistEraCount",observed.getInt("artistEraCount"))
                            .put("artistVoiceAvailable",observed.getBoolean("artistVoiceAvailable"))
                            .put("artistVocalAvailability",observed.getJSONObject("artistVocalAvailability"))
                            .put("artistIncompleteCapabilities",observed.getJSONArray("artistIncompleteCapabilities"))
                            .put("artistCapabilitiesManifest",observed.getString("manifestChunk"))
                    }else if(derivative=="K06"){
                        NexusMotionAvailability.apply(row,observed.getJSONObject("motionAvailability"))
                    }else if(observed.has("writtenSourceSha256")){
                        row.put("writtenSourceSha256",observed.getString("writtenSourceSha256"))
                            .put("writtenRuleCount",observed.getInt("writtenRuleCount"))
                    }
                    NexusKnowledgeCapabilities.apply(row,observed.getJSONObject("signedCapabilities"))
                    if(exact==stage&&!target.exists())java.nio.file.Files.createLink(target.toPath(),stage.toPath())
                    save(c,rowFile,row)
                    if(previous==null)save(c,File(directory,"head.json"),row)
                    NexusResultIndex.published(c){listOf(NexusResultIndex.knowledge(row))}
                    return row
                }finally{stage.delete()}
            }
        }
    }

    /** Adopt the exact independently admitted K01 returned by the native
     * collection journal. This uses the ordinary immutable Knowledge index,
     * not a second library or a fresh construction grant. The private target
     * is never moved; native publication replaces its directory entry, so an
     * exact hard link preserves the published revision without duplicating it.
     * Native closure, bytes, owner and revision are all reopened before the
     * new result is indexed. */
    fun retainPublishedCharacter(c:Context,receipt:JSONObject,signal:CancellationSignal):JSONObject{
        require(receipt.getString("protocol")=="asterion.native-collection/1"&&receipt.getBoolean("independentlyAdmitted")&&!receipt.optBoolean("populationComplete"))
        val result=receipt.getJSONObject("targetFile")
        val view=receipt.getJSONObject("publishedView")
        val identity=receipt.getString("identity")
        require(view.getBoolean("published")&&view.getBoolean("readOnly")&&!view.getBoolean("privateCandidate")&&
            view.getBoolean("independentFile")&&view.getString("profile")=="K01"&&result.getString("verifiedCharacterIdentity")==identity)
        for(field in listOf("namespace","revision","object"))require(view.getString(field)==result.getString(field))
        val namespace=view.getString("namespace");val revision=view.getString("revision");val manifest=result.getString("manifestChunk")
        val expectedSha=receipt.getString("candidateSha256");val expectedBytes=p.integer(receipt,"candidateBytes",1,Long.MAX_VALUE)
        require(p.uuid.matches(namespace)&&p.sha.matches(revision)&&p.sha.matches(manifest)&&p.sha.matches(expectedSha))
        val original=File(view.getString("path"))
        require(original.isAbsolute&&original.canonicalFile==original&&original.isFile&&
            listOf(c.filesDir.canonicalFile,c.noBackupFilesDir.canonicalFile).any{original.path.startsWith(it.path+File.separator)}){
            "The published Character is not an exact private native file."
        }
        val directory=folder(c,namespace)
        RandomAccessFile(File(directory,"write.lock"),"rw").use{handle->(handle.channel.tryLock()?:error("Character publication is already being retained")).use{
            val stage=File(directory,"retaining-"+revision+".asterion")
            require(stage.canonicalFile==stage)
            signal.throwIfCanceled()
            if(!stage.exists())java.nio.file.Files.createLink(stage.toPath(),original.toPath())
            try{
                val bytes=stage.length();require(bytes==expectedBytes&&stage.isFile){"The actual Character extent differs from its independent admission receipt."}
                val host=view.getJSONObject("hostOptions")
                require(host.get("edit")==false&&host.getString("revision")==revision)
                val trust=JSONObject().apply{for(field in listOf("trustedKeys","revokedKeys","minimumEpochs"))if(host.has(field))put(field,host.get(field))}
                val budget=host.getJSONObject("budget")
                val resources=NexusNativeTaskOptions.defaultResources().apply{for(field in listOf("work","read_bytes","output_bytes","memory_bytes"))put(field,budget.get(field))}
                val admission=NexusNativeTaskOptions.parse(p.copy(trust).put("resources",resources)
                    .put("maximumStoreBytes",maxOf(1L shl 20,bytes)).toString())
                val opening=knowledgeOpening(admission,trust,bytes)
                val digest=java.security.MessageDigest.getInstance("SHA-256")
                stage.inputStream().buffered().use{input->
                    val buffer=ByteArray(128*1024);var total=0L
                    while(true){
                        signal.throwIfCanceled();val count=input.read(buffer);if(count<0)break
                        require(count in 1..buffer.size&&count.toLong()<=bytes-total){"Published Character bytes changed"}
                        digest.update(buffer,0,count);total+=count
                    }
                    require(total==bytes&&stage.length()==bytes)
                }
                val sha=p.hex(digest.digest());require(sha==expectedSha){"The published Character differs from its independently reviewed bytes."}
                val target=File(directory,sha+".asterion")
                require(target.canonicalFile==target)
                val candidate=if(target.exists())target else stage
                require(candidate.isFile&&candidate.length()==bytes)
                val options=p.copy(admission.trust).put("revision",revision)
                    .put("preservedBaselineSha256",sha).put("compute",host.getBoolean("compute")).put("edit",false)
                NexusNativeTaskOptions.applyOpeningGrant(options,NexusNativeTaskOptions.parse(opening.toString()))
                NexusResidentBudget.requireOpening(c,options)
                val (closure,nativeManifest)=NativePackage.openEmbedded(candidate,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
                    signal.setOnCancelListener(native::cancel)
                    try{
                        signal.throwIfCanceled()
                        val caps=JSONObject(native.request("""{"method":"capabilities"}"""))
                        require(caps.getString("namespace")==namespace&&caps.getString("revision")==revision&&caps.getString("profile")=="K01"&&
                            caps.getString("authority")=="Authorized"&&caps.getString("preservedBaselineSha256")==sha)
                        require(JSONObject(native.request("""{"method":"derivativeValidate"}""")).getString("state")=="structurally-admissible")
                        val closure=JSONObject(native.request("""{"method":"verifyClosure","semanticTables":true}"""))
                        val queried=JSONObject().put("method","nativeQuery").put("operation","manifestMetadata")
                            .put("namespace",namespace).put("revision",revision).put("manifestChunk",manifest)
                        val actual=JSONObject(native.request(queried.toString()))
                        require(actual.getBoolean("complete")&&actual.getString("profile")=="K01"&&actual.getString("namespace")==namespace&&
                            actual.getString("revision")==revision&&actual.getString("manifestChunk")==manifest)
                        closure to actual
                    }finally{signal.setOnCancelListener(null)}
                }
                val report=closure.getJSONObject("report")
                require(closure.getBoolean("complete")&&report.getString("namespace")==namespace&&report.getString("revision")==revision&&
                    report.getString("profile")=="K01"&&report.getString("signedManifestChunk")==manifest&&
                    report.getLong("physicalBytes")==bytes&&report.getLong("committedBytes")==bytes&&report.getLong("ignoredTailBytes")==0L)
                val old=selected(c,directory)
                val rowFile=File(directory,sha+".json")
                signal.throwIfCanceled()
                if(rowFile.exists()){
                    val retained=metadata(c,NexusPrivateReviewSource.Binding("knowledge",sha,namespace,"K01",revision,sha,bytes))
                    val exact=if(retained.optBoolean("collectionIndependentlyAdmitted"))
                        NexusCharacterReceipt.withAdmission(retained,receipt) else retained
                    require(exact.getString("manifestChunk")==manifest)
                    if(candidate==stage)java.nio.file.Files.createLink(target.toPath(),stage.toPath())
                    if(exact!==retained)save(c,rowFile,exact)
                    if(old==null)save(c,File(directory,"head.json"),exact)
                    NexusResultIndex.published(c){listOf(NexusResultIndex.knowledge(exact))}
                    if(old==null)runCatching{NexusK07IntakeQueue.characterChanged(c,exact)}
                    return exact
                }
                val missing=receipt.optJSONArray("missingObligations")
                val complete=receipt.optBoolean("obligationsComplete")&&receipt.optString("knowledgeStatus")=="independently_admitted"&&missing!=null&&missing.length()==0
                val row=NexusCharacterReceipt.withAdmission(JSONObject().put("schema","nexus.operational-knowledge/1").put("namespace",namespace).put("profile","K01")
                    .put("revision",revision).put("sha256",sha).put("bytes",bytes).put("opening",opening).put("manifestChunk",manifest)
                    .put("title",receipt.optString("canonicalName").takeIf{it.isNotBlank()&&it!="null"}?:identity)
                    .put("canonicalIdentity",identity).put("seriesCode",receipt.opt("seriesCode")?:JSONObject.NULL)
                    .put("producer",receipt.getString("producer")).put("producerRevision",receipt.getString("producerRevision"))
                    .put("collectionRun",receipt.getString("run")).put("collectionIndependentlyAdmitted",true)
                    .put("incomplete",!complete).put("knowledgeStatus",receipt.optString("knowledgeStatus","unverified"))
                    .put("missingObligations",missing?:JSONArray()).put("signedDependencies",nativeManifest.getJSONArray("dependencies"))
                    .put("project","").put("qualityAccepted",false).put("previousRevision",old?.optString("revision")?:JSONObject.NULL)
                    .put("previousSha",old?.optString("sha256")?:"").put("created",System.currentTimeMillis()),receipt)
                if(candidate==stage)java.nio.file.Files.createLink(target.toPath(),stage.toPath())
                save(c,rowFile,row)
                // Keep an existing deliberately selected revision. New
                // independently admitted Character files have an exact head.
                if(old==null)save(c,File(directory,"head.json"),row)
                NexusResultIndex.published(c){listOf(NexusResultIndex.knowledge(row))}
                if(old==null)runCatching{NexusK07IntakeQueue.characterChanged(c,row)}
                return row
            }finally{stage.delete()}
        }}
    }
    data class ProposalSpan(val ordinal:Int,val digest:String,val resultDigest:String,val generationDigest:String?=null){
        val key get()=p.digest("$ordinal:$digest:${generationDigest?:resultDigest}")
    }
    fun materialize(c:Context,producer:NexusPrivateReviewSource.Binding,literal:JsonObject,receipt:String,
                    signal:CancellationSignal=CancellationSignal(),parents:JSONArray?=null,
                    delivery:NexusIntegratedResults.Delivery=NexusIntegratedResults.Delivery(producer),
                    proposal:ProposalSpan?=null,artist:NexusArtistOriginals?=null,
                    studyBase:NexusPrivateReviewSource.Binding?=null,
                    signedCreator:NexusSignedCreatorTask.Authority?=null,
                    writtenSource:NexusDirectWrittenCreator.Source?=null,
                    conceptSource:NexusDirectWrittenCreator.Source?=null,
                    referenceSources:NexusDirectReferenceCreator.Sources?=null,beforeCommit:()->Unit={},autonomousStudy:JSONObject?=null,writtenStudySources:NexusWrittenStudySources?=null,motionSources:NexusOriginalMotionRasters?=null,themeSurveySources:NexusThemeSurveyRoster?=null):JSONObject{
        require(studyBase==null||parents!=null)
        if(autonomousStudy!=null)require(parents!=null&&producer.profile=="E09"&&
            autonomousStudy.optString("schema")=="nexus.observed-knowledge-study/1")
        if(proposal!=null)require(parents==null&&proposal.ordinal>=0&&p.sha.matches(proposal.digest)&&p.sha.matches(proposal.resultDigest))
        val receiptDigest=proposal?.resultDigest?:NexusJournalWire.utf8Digest(receipt,signal::throwIfCanceled)
        val independent=producer.kind=="knowledge"
        require(independent||producer.kind=="integrated"&&producer.profile=="E09")
        val candidate=JSONObject(literal.toString())
        val namespace=candidate.getString("namespace");val profile=candidate.getString("derivative")
        require(p.uuid.matches(namespace)&&profile.matches(Regex("K0[1-6]")))
        if(independent){
            require(namespace==producer.namespace&&profile==producer.profile&&studyBase==producer&&parents!=null&&
                signedCreator==null&&proposal==null&&delivery.reviewedStudy==null&&candidate.optString("expectedRevision")==producer.revision&&
                candidate.getJSONObject("comparison").getJSONObject("independentEvolution").getString("parent")==producer.revision)
        }else require(namespace!=producer.namespace)
        val advanceIndependent=independent&&candidate.getJSONObject("comparison").getJSONObject("independentEvolution")
            .optBoolean("selectedByMeasuredComparison")&&(profile!="K01"||candidate.getJSONObject("comparison").optJSONObject("characterVariationComparison")?.let{
                it.optString("schema")=="asterion.k01-confirmed-appearance-comparison/1"&&it.optBoolean("selectedByMeasuredComparison")&&
                    it.optBoolean("noRegression")&&it.optBoolean("independentPositiveGain")&&it.optBoolean("retainedPrimaryGraph")
            }==true)
        val route=delivery.reviewedStudy
        if(signedCreator!=null){
            val exact=signedCreator.task
            require(route==null&&proposal==null&&studyBase==null&&parents?.length()==0&&
                producer==exact.receiver&&delivery.project.orEmpty()==exact.project&&profile==exact.derivative&&
                profile in setOf("K02","K03","K04","K05","K06")&&!candidate.has("expectedRevision")&&
                candidate.getJSONArray("dependencies").length()==0)
            signedCreator.verify(c,signal)
        }
        if(route!=null){
            require(route.pin==producer&&profile=="K03"&&parents?.length()==0&&proposal==null&&
                !candidate.has("expectedRevision")&&candidate.getJSONArray("dependencies").length()==0)
            route.check(c)
        }
        val records=candidate.getJSONObject("records")
        require(records.keys().asSequence().toSet()==setOf("objects","assertions","relations","mechanisms"))
        val extension=parents!=null&&profile=="K01"
        val actual=if(extension){
            require(candidate.getJSONObject("exports").keys().asSequence().toSet()==setOf("character.appearance","character.compare","character.observations"))
            JSONObject()
        }else{
            val profileId=candidate.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            records.getJSONObject("objects").getJSONObject(profileId).also{
                require(it.getString("type")=="asterion:profile"&&it.getJSONObject("payload").getJSONObject("operations").length()>0)
            }
        }
        if(conceptSource!=null){
            require(profile in setOf("K03","K06")&&writtenSource==null&&!independent&&parents==null&&route==null&&signedCreator==null&&proposal==null)
            val operation=if(profile=="K03")"theme.construct" else "motion.evaluate"
            require(candidate.getJSONObject("exports").has(operation)&&
                actual.getJSONObject("payload").getJSONObject("data").has(if(profile=="K03")"theme" else "motion"))
            require(p.digest(conceptSource.text)==conceptSource.sha)
        }
        if(referenceSources!=null){
            require(profile==referenceSources.profile&&profile in setOf("K01","K03","K04","K05")&&
                writtenSource==null&&conceptSource==null&&!independent&&parents==null&&route==null&&
                signedCreator==null&&proposal==null&&artist==null)
            val exports=candidate.getJSONObject("exports")
            val payload=actual.getJSONObject("payload")
            val kind=when(profile){"K01"->"character";"K03"->"theme";"K04"->"style";else->"artist"}
            require(payload.getJSONObject("data").has(kind))
            when(profile){
                "K01"->{
                    val identity=payload.getJSONObject("data").getJSONObject("character").getJSONObject("identity")
                    require(identity.getString("canonicalForm")==referenceSources.identity){"The constructed Character identity differs from the selected identity"}
                    referenceSources.unknownObservation?.let{proof->
                        require(referenceSources.identity==NexusUnknownCharacterKnowledge.identity(proof)&&
                            referenceSources.series==NexusUnknownCharacterKnowledge.series()&&referenceSources.title==NexusUnknownCharacterKnowledge.title(proof)&&
                            referenceSources.evidence.map{it.sha}.toSet()==NexusUnknownCharacterKnowledge.roots(proof)&&
                            exports.has("character.appearance")&&exports.has("character.compare")&&exports.has("character.observations")){
                            "Unresolved Character requires actual operative appearance, not an empty named profile"
                        }
                    }
                    referenceSources.publicRosterProof?.let{proof->
                        require(proof.getString("schema")=="nexus.autonomous-public-roster-character/1"&&
                            proof.getString("character")==referenceSources.identity&&
                            proof.get("independentlyAccepted")==false&&proof.get("personalApproval")==false&&
                            referenceSources.evidence.size==2&&(referenceSources.evidence.any{it.publicProof!=null}||
                                (NexusPublicCharacterEvidence.attributedLibraryPair(proof)&&
                                    NexusDepictionIndependence.separated(proof.getJSONArray("sources").getJSONObject(0).getString("depictionSignature"),
                                        proof.getJSONArray("sources").getJSONObject(1).getString("depictionSignature"))))&&
                            exports.has("character.appearance")&&exports.has("character.compare")&&proof.getJSONArray("sources").length()==2&&
                            (0 until proof.getJSONArray("sources").length()).map{proof.getJSONArray("sources").getJSONObject(it).getString("sha256")}.toSet()==
                                referenceSources.evidence.map{it.sha}.toSet())
                    }
                    if(referenceSources.originalDesign!=null||referenceSources.publicRosterProof!=null||referenceSources.derivedDesign!=null){
                        val declared=identity.opt("series")
                        val series=when(declared){
                            is String->declared
                            is JSONObject->listOf("name","canonicalId","code").map{declared.optString(it)}.firstOrNull{it.isNotBlank()}
                            else->null
                        }
                        require(identity.optString("name")==referenceSources.title&&
                            (series==referenceSources.series||referenceSources.publicRosterProof?.let{it.getString("series")==series}==true)){
                            "Native Character must preserve the declared name and series"
                        }
                    }
                }
                "K03"->require(exports.has("theme.construct")){"The constructed Theme has no executable scene realization."}
                "K04"->require(listOf("style.apply","style.construct-passes","style.study").all{exports.has(it)})
                "K05"->{
                    require(listOf("artist.compose","artist.develop","artist.articulate","artist.audition","artist.voice").all{exports.has(it)})
                    referenceSources.originalArtist?.let{proof->
                        NexusOriginalArtistVoice.validateProof(proof)
                        val definition=proof.getJSONObject("definition")
                        require(definition.getString("project")==delivery.project&&definition.getString("identity")==referenceSources.identity&&
                            definition.getString("name")==referenceSources.title&&referenceSources.evidence.size==3)
                        val expected=proof.getJSONArray("sources").let{a->(0 until a.length()).map{a.getJSONObject(it).getJSONObject("source").getString("sha")}.toSet()}
                        require(expected==referenceSources.evidence.map{it.sha}.toSet())
                    }
                }
            }
        }
        if(writtenSource!=null){
            require(profile=="K02"&&!independent&&parents==null&&route==null&&signedCreator==null&&proposal==null)
            val policy=actual.getJSONObject("payload").getJSONObject("data").getJSONObject("methodology").getJSONObject("writtenPolicy")
            require(policy.getString("source")==writtenSource.text&&p.digest(writtenSource.text)==writtenSource.sha)
            val exports=candidate.getJSONObject("exports")
            require(setOf("methodology.construct","methodology.validate","methodology.evaluate-written","methodology.produce-task").all{exports.has(it)})
            require(policy.getJSONArray("rules").length()>0)
        }
        val directory=folder(c,namespace)
        RandomAccessFile(File(directory,"write.lock"),"rw").use{handle->(handle.channel.tryLock()?:error("Knowledge revision already in progress")).use{
            val head=File(directory,"head.json")
            val old=selected(c,directory)
            if(proposal!=null){
                // Resume an exact interrupted multi-proposal publication.
                // A previously issued span remains usable, never republish
                // or replace the head merely because an earlier call
                // reached its native commit before later spans failed.
                var recovered:JSONObject?=null
                java.nio.file.Files.newDirectoryStream(directory.toPath()).use{paths->
                    for(path in paths){
                        signal.throwIfCanceled();val meta=path.toFile()
                        if(meta.extension!="json"||!p.sha.matches(meta.nameWithoutExtension)||meta.canonicalFile!=meta)continue
                        val prior=read(meta)
                        if(prior.optString("proposalId")!=delivery.outputId||prior.optInt("proposalOrdinal",-1)!=proposal.ordinal)continue
                        require(prior.getString("proposalSha256")==proposal.digest&&
                            (if(proposal.generationDigest!=null)prior.optString("proposalGenerationDigest")==proposal.generationDigest
                            else prior.getString("resultSha256")==receiptDigest)&&
                            prior.getString("producerSha256")==producer.sha&&prior.getString("producerRevision")==producer.revision&&
                            prior.getString("producer")==producer.namespace&&prior.getString("namespace")==namespace&&prior.getString("profile")==profile&&
                            prior.optString("project")==delivery.project.orEmpty()&&recovered==null){"The retained proposal span changed"}
                        val pin=binding(prior);require(pin.sha==meta.nameWithoutExtension&&metadata(c,pin).getString("proposalSha256")==proposal.digest)
                        file(c,pin,signal)
                        NexusVisualKnowledge.read(c,pin,signal){native->
                            val closure=JSONObject(native.request("{\"method\":\"verifyClosure\",\"semanticTables\":true}"))
                            val report=closure.getJSONObject("report")
                            require(closure.getBoolean("complete")&&report.getString("namespace")==namespace&&
                                report.getString("revision")==pin.revision&&report.getString("profile")==profile)
                        }
                        recovered=prior
                    }
                }
                recovered?.let{retained->
                    val pin=binding(retained)
                    delivery.charge(c,producer,pin.bytes,proposalKey=proposal.key)
                    NexusResultIndex.published(c){listOf(NexusResultIndex.knowledge(retained))}
                    return retained
                }
            }
            val expected=candidate.optString("expectedRevision").takeIf{it.isNotBlank()&&it!="null"}
            require((old==null&&expected==null)||(old!=null&&expected==old.getString("revision"))) {
                "Knowledge changed; reconstruct against its exact current revision"
            }
            require(old==null||old.getString("profile")==profile)
            // A study may spend considerable time on originals. Under the
            // namespace writer lock compare its exact file again, not just
            // the revision string, before using that file as a signing base.
            if(parents!=null)require(old?.let(::binding)==studyBase){
                "The selected Knowledge file changed during the study. Refresh and review it before retrying."
            }
            NexusPhoneBudget.ready(c,signal)
            val creator=if(independent)evolutionAdmission(checkNotNull(old))else NexusIntegratedExecutables.retained(c,producer).admission
            val durableReferences=referenceSources!=null&&signedCreator==null&&route==null&&parents==null&&proposal==null&&!independent
            val remaining=if(independent)minOf(NexusCreatorSpans.STORAGE_LIMIT,NexusNativeTaskOptions.positiveInteger(creator.resources,"output_bytes"))
                else delivery.remaining(c,producer,durableReferences)
            // The native writer stages and hard-links one private inode.
            // Existing editions are already reflected in usable space. Leave
            // room for the immutable metadata and atomic selection update.
            val maximum=minOf(remaining,NexusPhoneBudget.spendable(directory)-(4L shl 20))
            require(maximum>0){"Not enough approved output or free space for this Knowledge revision"}
            // The local signed writer may stream exact owner-selected
            // originals to disk under the retained durable storage grant.
            // No numerical invocation, readback or model authority is enlarged.
            val writer=if(durableReferences)creator.copy(resources=p.copy(creator.resources).put("output_bytes",remaining))else creator
            val budget=(if(profile=="K02")NexusNativeTaskOptions.acquisitionBudget(writer) else NexusNativeTaskOptions.sessionBudget(writer)).put("output_bytes",remaining)
            val trust=if(independent)p.copy(creator.trust)
                else JSONObject().put("trustedKeys",JSONObject().put(namespace,JSONArray().put(NexusExecutableKeys.publicKey(c))))
            val stage=File(directory,"candidate-"+java.util.UUID.randomUUID()+".asterion")
            try{
                val permitted=setOf("records","exports","chunks","ownedRoots","evidenceRoots","dependencies")
                val request=p.copy(trust).apply{
                    put("construct",true);put("edit",true);put("namespace",namespace);put("profile",profile)
                    put("authorityEpoch",System.currentTimeMillis());put("maximumCandidateBytes",maximum)
                    put("budget",NexusNativeTaskOptions.checkedSessionBudget(budget,writer));put("stagingPath",stage.path)
                    put("path",File(directory,"operative-target.asterion").path)
                    val discovery=JSONObject().put("knowledgeProducer",JSONObject().put("namespace",producer.namespace)
                        .put("revision",producer.revision).put("sha256",producer.sha).put("resultSha256",receiptDigest))
                    referenceSources?.takeIf{profile=="K01"&&it.observedLibrary}?.let{source->
                        discovery.put("autonomousLibraryCharacter",JSONObject().put("schema","nexus.autonomous-library-character/1")
                            .put("canonicalIdentity",source.identity).put("sourceOriginals",JSONArray(source.evidence.map{it.sha}))
                            .put("independentlyAccepted",false))
                    }
                    referenceSources?.publicRosterProof?.let{proof->
                        require(profile=="K01"&&proof.get("independentlyAccepted")==false&&proof.get("personalApproval")==false)
                        discovery.put("autonomousPublicRosterCharacter",p.copy(proof))
                    }
                    referenceSources?.unknownObservation?.let{proof->
                        require(profile=="K01"&&NexusUnknownCharacterKnowledge.roots(proof).isNotEmpty())
                        discovery.put("autonomousUnresolvedCharacter",p.copy(proof))
                    }
                    referenceSources?.originalDesign?.let{proof->
                        require(profile=="K01"&&!proof.getBoolean("ownerAccepted")&&!proof.getBoolean("independentIdentityAccepted"))
                        discovery.put("autonomousOriginalCharacter",p.copy(proof))
                    }
                    referenceSources?.derivedDesign?.let{proof->
                        require(profile=="K01"&&proof.getString("schema")==NexusMethodologyDerivative.SCHEMA&&
                            !proof.getBoolean("ownerAccepted")&&!proof.getBoolean("independentIdentityAccepted")&&!proof.getBoolean("canonicalMutation"))
                        discovery.put("authoredMethodologyDerivative",p.copy(proof))
                    }
                    route?.mark(discovery)
                    signedCreator?.let{discovery.put("signedCreator",it.task.receipt())}
                    if(!independent)put("discovery",discovery)
                }
                if(extension){
                    require(old!=null&&old.has("title"))
                    request.remove("discovery")
                    request.put("characterObservation",true)
                }
                if(old!=null)request.put("baseFile",file(c,binding(old)).path).put("expectedRevision",expected)
                // Generated Knowledge can supply bytes, never host files or keys.
                // The separate host-only Artist capability admits contiguous
                // exact ranges from the approved WAVs. No path from an E09
                // response or a prior edition is ever passed to the writer.
                val supplied=if(referenceSources!=null){
                    referenceSources.bind(candidate,maximum,signal)
                }else if(themeSurveySources!=null){
                    require(profile=="K03"&&parents!=null&&proposal==null&&artist==null&&writtenStudySources==null&&motionSources==null)
                    themeSurveySources.bind(candidate,actual.getJSONObject("payload").getJSONObject("data").getJSONObject("visualStudy"),maximum,signal)
                }else if(motionSources!=null){
                    require(profile=="K06"&&parents!=null&&parents.length()==0&&proposal==null&&artist==null&&writtenStudySources==null)
                    motionSources.bind(candidate,maximum,signal)
                }else if(writtenStudySources!=null){
                    require(profile in setOf("K02","K03")&&parents!=null&&proposal==null&&artist==null)
                    val study=actual.getJSONObject("payload").getJSONObject("data").getJSONObject("visualStudy")
                    writtenStudySources.bind(producer,candidate,study,maximum,signal)
                }else if(artist!=null){
                    require(profile=="K05"&&parents!=null&&parents.length()==0&&proposal==null)
                    val study=actual.getJSONObject("payload").getJSONObject("data").getJSONObject("visualStudy")
                    artist.bind(producer,candidate,study,maximum,signal)
                }else{
                    val chunks=candidate.getJSONArray("chunks");require(chunks.length()<=100000)
                    var extent=0L
                    for(i in 0 until chunks.length()){
                        val chunk=chunks.getJSONObject(i)
                        require(!chunk.has("path")&&!chunk.has("offset")&&!chunk.has("sourcePack")&&!chunk.has("artistOriginal"))
                        val length=if(chunk.has("motionHex")){
                            require(profile=="K06"&&parents!=null&&parents.length()==0&&proposal==null)
                            NexusMotionCapacity.checkInline(chunk,maximum-extent,signal)
                        }else chunk.getJSONArray("bytes").length().toLong()
                        extent=Math.addExact(extent,length)
                        require(extent<=maximum)
                        require(chunk.getInt("kind") in 1..7&&p.sha.matches(chunk.getString("expectedDigest"))&&
                            p.sha.matches(chunk.getString("expectedSha256")))
                    }
                    null
                }
                val deps=candidate.getJSONArray("dependencies")
                if(parents==null)require(deps.length()==0){"Unresolved native dependencies"}
                else NexusVisualKnowledge.checkPins(deps,parents)
                val base=Json.parseToJsonElement(request.toString()).jsonObject.toMutableMap()
                for(field in permitted)base[field]=literal.getValue(field)
                if(supplied!=null)base["chunks"]=Json.parseToJsonElement(supplied.toString())
                NexusResidentBudget.requireOpening(c,request)
                val writeSigned:(File)->JSONObject={signer->
                    val frame=Json.parseToJsonElement(JSONObject().put("signingKeyFile",signer.path).toString()).jsonObject
                    val result=NexusFirstFiles.constructIntegrated(JsonObject(base+frame).toString(),signal)
                    require(result.getString("profile")==profile&&result.getString("namespace")==namespace&&
                        result.getBoolean("nativeProfileValid")&&result.getBoolean("closureVerified")&&!result.getBoolean("published"))
                    val sha=result.getString("candidateSha256");require(p.sha.matches(sha))
                    val bytes=p.integer(result,"candidateBytes",1,maximum)
                    require(result.getString("candidateFile")==stage.path&&stage.canonicalFile==stage&&stage.isFile&&stage.length()==bytes)
                    val target=File(directory,sha+".asterion")
                    val checked=if(target.exists())target else stage
                    require(checked.canonicalFile==checked&&checked.isFile&&checked.length()==bytes)
                    val opening=knowledgeOpening(creator,trust,bytes,methodology=profile=="K02")
                    val admission=NexusNativeTaskOptions.parse(opening.toString())
                    val options=p.copy(admission.trust).put("revision",result.getString("revision"))
                        .put("preservedBaselineSha256",sha).put("compute",parents!=null||writtenSource!=null||referenceSources?.unknownObservation!=null).put("edit",false)
                    if(profile=="K02")options.put("budget",NexusNativeTaskOptions.acquisitionBudget(admission))
                    NexusNativeTaskOptions.applyOpeningGrant(options,admission)
                    NexusResidentBudget.requireOpening(c,options)
                    signal.throwIfCanceled()
                    var motionAvailability:JSONObject?=null
                    var signedCapabilities:JSONObject?=null
                    var motionPhaseIntent=false
                    var artistReferenceDynamics=false
                    var artistAcquiredDescriptions=false
                    var artistCapabilities:JSONObject?=null
                    val manifest=NativePackage.openEmbedded(checked,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{reopened->
                        signal.setOnCancelListener(reopened::cancel)
                        try{
                            signal.throwIfCanceled()
                            val caps=JSONObject(reopened.request("""{"method":"capabilities"}"""))
                            require(caps.getString("preservedBaselineSha256")==sha)
                            val structure=JSONObject(reopened.request("""{"method":"derivativeValidate"}"""))
                            require(structure.getString("state")=="structurally-admissible")
                            if(profile=="K05"){
                                artistCapabilities=NexusArtistKnowledgeStatus.capabilities(structure,result.getString("revision"),result.getString("manifestChunk"))
                            }
                            val closure=JSONObject(reopened.request("""{"method":"verifyClosure","semanticTables":true}"""))
                            require(closure.getBoolean("complete"))
                            referenceSources?.verifyReopened(reopened,candidate,signal)
                            // An opaque working subject is only useful if
                            // the reopened signed native appearance and
                            // comparison actually execute. This is private
                            // functional admission, never identity approval.
                            if(referenceSources?.unknownObservation!=null)NexusVisualKnowledge.checkOperation(reopened,"K01")
                            if(parents!=null){
                                if(profile=="K06"&&autonomousStudy?.has("observedRigCycle")==true){
                                    val motion=autonomousStudy.getJSONObject("observedRigCycle").getJSONObject("nativeObservation")
                                    if(motion.getString("state")=="observed-finite-local-motion")
                                        NexusSignedRigMotion.checkFinite(reopened,namespace,result.getString("revision"),candidate.getJSONObject("exports"))
                                    else NexusSignedRigMotion.checkPeriodic(reopened,namespace,result.getString("revision"),candidate.getJSONObject("exports"))
                                }else NexusVisualKnowledge.checkOperation(reopened,profile)
                            }
                            if(writtenSource!=null){
                                val root=candidate.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
                                val response=JSONObject(reopened.request(JSONObject().put("method","nativeQuery").put("operation","get")
                                    .put("kind","objects").put("id",root).toString()))
                                val records=response.getJSONArray("records")
                                require(records.length()==1&&records.getJSONObject(0).getString("id")==root)
                                val policy=records.getJSONObject(0).getJSONObject("payload").getJSONObject("data")
                                    .getJSONObject("methodology").getJSONObject("writtenPolicy")
                                require(policy.getString("source")==writtenSource.text)
                                val actual=JSONObject(reopened.request(JSONObject().put("method","nativeInvoke").put("operation","methodology.evaluate-written")
                                    .put("inputs",JSONObject().put("native",JSONObject()).put("context",JSONObject())).toString())).getJSONObject("result")
                                require(actual.getString("schema")=="asterion.written-method-evaluation/1"&&
                                    actual.getJSONArray("trace").length()==policy.getJSONArray("rules").length())
                            }
                            if(profile=="K05"&&referenceSources!=null){
                                val root=candidate.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
                                val response=JSONObject(reopened.request(JSONObject().put("method","nativeQuery").put("operation","get")
                                    .put("kind","objects").put("id",root).put("pointer","/payload/data/artistReferenceDynamics").put("limit",1).toString()))
                                val entries=response.getJSONArray("records")
                                if(response.getBoolean("complete")&&entries.length()==1&&entries.getJSONObject(0).getString("id")==root&&entries.getJSONObject(0).getBoolean("present")){
                                    val report=entries.getJSONObject(0).optJSONObject("value")
                                    artistReferenceDynamics=NexusArtistReferenceDynamics.compact(report,referenceSources.evidence.map{it.sha}.toSet())!=null
                                    if(candidate.getJSONObject("exports").has("artist.acoustic-dynamics")){
                                        require(artistReferenceDynamics&&report!=null)
                                        val active=checkNotNull(NexusArtistReferenceDynamics.operative(reopened,namespace,result.getString("revision"),
                                            report,candidate.getJSONObject("exports")))
                                        require(active.getString("artistIdentity")==referenceSources.identity)
                                        val initial=report.getJSONArray("metrics")
                                        val measured=active.getJSONArray("metrics")
                                        require(initial.length()==measured.length()&&(0 until initial.length()).all{i->
                                            initial.getJSONObject(i).getString("metric")==measured.getJSONObject(i).getString("metric")&&
                                                kotlin.math.abs(initial.getJSONObject(i).getDouble("fitMedian")-
                                                    measured.getJSONObject(i).getDouble("estimate"))<=1e-12
                                        }){"Native reopened Artist estimate differs from its original measured teaching fit"}
                                    }
                                }else require(!candidate.getJSONObject("exports").has("artist.acoustic-dynamics"))

                                val semantic=JSONObject(reopened.request(JSONObject().put("method","nativeQuery").put("operation","get")
                                    .put("kind","objects").put("id",root).put("pointer","/payload/data/artistAcquiredDescriptions").put("limit",1).toString()))
                                val semanticRows=semantic.getJSONArray("records")
                                if(semantic.getBoolean("complete")&&semanticRows.length()==1&&semanticRows.getJSONObject(0).getString("id")==root&&semanticRows.getJSONObject(0).getBoolean("present"))
                                    artistAcquiredDescriptions=NexusArtistReferenceDynamics.compactDescriptions(semanticRows.getJSONObject(0).optJSONObject("value"),referenceSources.evidence.map{it.sha}.toSet())!=null
                            }
                            if(profile=="K06"&&conceptSource!=null){
                                val root=candidate.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
                                val response=JSONObject(reopened.request(JSONObject().put("method","nativeQuery").put("operation","get")
                                    .put("kind","objects").put("id",root).put("pointer","/payload/data/motionPhaseIntent").put("limit",1).toString()))
                                val entry=response.getJSONArray("records")
                                if(response.getBoolean("complete")&&entry.length()==1&&entry.getJSONObject(0).getString("id")==root&&entry.getJSONObject(0).getBoolean("present"))
                                    motionPhaseIntent=NexusMotionPhaseCooperation.validated(entry.getJSONObject(0).optJSONObject("value"),conceptSource.sha)
                            }
                            val report=closure.getJSONObject("report")
                            require(report.getString("namespace")==namespace&&report.getString("profile")==profile&&
                                report.getString("revision")==result.getString("revision")&&report.getLong("ignoredTailBytes")==0L&&
                                report.getLong("physicalBytes")==bytes&&report.getLong("committedBytes")==bytes)
                            report.getString("signedManifestChunk").also{manifest->
                                require(p.sha.matches(manifest)&&manifest==result.getString("manifestChunk"))
                                if(profile=="K06")motionAvailability=NexusMotionAvailability.fromNative(reopened,namespace,result.getString("revision"),manifest)
                                val pin=NexusPrivateReviewSource.Binding("knowledge",sha,namespace,profile,
                                    result.getString("revision"),sha,bytes)
                                signedCapabilities=NexusKnowledgeCapabilities.fromVerified(reopened,pin,manifest,signal)
                            }
                        }finally{signal.setOnCancelListener(null)}
                    }
                    val row=(if(independent)p.copy(checkNotNull(old))else JSONObject())
                        .put("schema","nexus.operational-knowledge/1").put("namespace",namespace).put("profile",profile)
                        .put("revision",result.getString("revision")).put("sha256",sha).put("bytes",bytes)
                        .put("opening",opening)
                        .put("producer",producer.namespace).put("producerRevision",producer.revision)
                        .put("project",delivery.project.orEmpty())
                        .put("qualityAccepted",false).put("previousRevision",expected?:JSONObject.NULL)
                    row.put("manifestChunk",manifest).put("producerSha256",producer.sha)
                        .put("evolutionOpening",fullEvolutionOpening(creator).put("trustedKeys",trust.getJSONObject("trustedKeys")))
                    artistCapabilities?.let{NexusArtistKnowledgeStatus.merge(row,it)}
                    if(independent){
                        val sourceRow=checkNotNull(old)
                        sourceRow.optString("producer").takeIf{it.isNotBlank()}?.let{row.put("producer",it)}
                        sourceRow.optString("producerRevision").takeIf{it.isNotBlank()}?.let{row.put("producerRevision",it)}
                        if(sourceRow.has("producerSha256"))row.put("producerSha256",sourceRow.getString("producerSha256"))
                        row.put("directStudyEvolution",JSONObject().put("parent",producer.revision).put("evidenceResultSha256",receiptDigest)
                            .put("scope","measured-domain-refit").put("selectedByMeasuredComparison",advanceIndependent)
                            .put("intakeBatch",candidate.getJSONObject("comparison").getJSONObject("independentEvolution").opt("intakeBatch")))
                        row.remove("creatorReviewDigest");row.remove("canonicalAssociation")
                        if(profile=="K01"){
                            row.remove("knowledgeStatus");row.remove("missingObligations");row.remove("incomplete")
                            row.put("independentCreatorAdmitted",false).put("collectionIndependentlyAdmitted",false)
                            val registration=sourceRow.optJSONObject("identificationRegistration")?.let{p.copy(it)}
                            if(registration!=null){
                                registration.put("state","pending-k07-association").put("revision",result.getString("revision"))
                                    .put("manifestChunk",manifest).put("sha256",sha)
                                row.put("identificationRegistration",registration).put("collectionIndependentlyAdmitted",false).put("independentCreatorAdmitted",false)
                            }
                        }
                    }
                    autonomousStudy?.let{
                        require(it.getString("namespace")==namespace&&it.getString("profile")==profile)
                        row.put("autonomousStudy",p.copy(it)).put("personalApproval",false)
                        if(it.has("subordinateStyle"))row.put("subordinateStyleStudy",true)
                    }
                    if(!independent&&candidate.optBoolean("portableClosure"))
                        row.put("creationResultSha256",receiptDigest)
                    signedCreator?.let{row.put("signedCreator",it.task.receipt())}
                    writtenSource?.let{row.put("title",it.name).put("writtenSourceSha256",it.sha)
                        .put("authoredWrittenMethodology",true).put("writtenPolicyInspected",true)}
                    conceptSource?.let{
                        row.put("title",it.name).put("conceptSourceSha256",it.sha).put("conceptAuthored",true)
                        it.originalReceipt?.let{proof->row.put("conceptAuthorship","native-autonomous").put("conceptSourceReceipt",proof).put("personalApproval",false)}
                        if(motionPhaseIntent)row.put("motionPhaseIntent",true)
                    }
                    referenceSources?.let{source->
                        row.put("title",source.title).put("referenceConstruction",true)
                            .put("referenceCount",source.evidence.size)
                        if(source.observedLibrary)row.put("autonomousLibrarySource",true)
                            .put("sourceOriginals",JSONArray(source.evidence.map{it.sha}))
                        source.unknownObservation?.let{proof->
                            row.put("provisionalUnresolvedCharacter",true).put("unresolvedCharacterProof",p.copy(proof))
                                .put("sourceOriginals",JSONArray(source.evidence.map{it.sha})).put("personalApproval",false).put("visual",true)
                                .put("independentCreatorAdmitted",false).put("collectionIndependentlyAdmitted",false)
                        }
                        source.publicRosterProof?.let{proof->
                            row.put("autonomousPublicRosterSource",true).put("publicRosterProof",p.copy(proof))
                                .put("sourceOriginals",JSONArray(source.evidence.map{it.sha})).put("personalApproval",false)
                        }
                        source.originalArtist?.let{proof->
                            row.put("authoredOriginalVoice",true).put("originalArtistIdentity",p.copy(proof))
                                .put("sourceOriginals",JSONArray(source.evidence.map{it.sha})).put("personalApproval",false)
                        }
                        source.originalDesign?.let{proof->
                            row.put("authoredOriginalDesign",true).put("originalProjectIdentity",p.copy(proof))
                                .put("sourceOriginals",JSONArray(source.evidence.map{it.sha})).put("personalApproval",false)
                        }
                        source.derivedDesign?.let{proof->
                            row.put("authoredMethodologyDerivative",true).put("methodologyDerivativeLineage",p.copy(proof))
                                .put("sourceOriginals",JSONArray(source.evidence.map{it.sha})).put("personalApproval",false)
                                .put("independentCreatorAdmitted",false).put("collectionIndependentlyAdmitted",false)
                                .remove("identificationRegistration")
                        }
                        if(artistReferenceDynamics)row.put("artistReferenceDynamics",true)
                        if(artistAcquiredDescriptions)row.put("artistAcquiredDescriptions",true)
                        source.identity?.let{row.put("directReferenceIdentity",it)}
                        source.series?.let{row.put("directReferenceSeries",it)}
                        // This is a structurally reopened native candidate,
                        // not independent Character/Artist quality acceptance.
                    }
                    if(route!=null){
                        route.mark(row)
                        row.put("resultSha256",receiptDigest)
                    }
                    if(proposal!=null)row.put("proposalId",delivery.outputId).put("proposalOrdinal",proposal.ordinal)
                        .put("proposalSha256",proposal.digest).put("resultSha256",receiptDigest)
                    proposal?.generationDigest?.let{row.put("proposalGenerationDigest",it)}
                    if(extension){
                        val source=checkNotNull(old)
                        row.put("title",source.getString("title")).put("vocalEvidence",source.optBoolean("vocalEvidence"))
                            .put("visual",true).put("comparison",candidate.getJSONObject("comparison"))
                    }else if(profile=="K01"){
                        val payload=actual.getJSONObject("payload")
                        val name=payload.optJSONObject("data")?.optJSONObject("character")?.optJSONObject("identity")?.optString("canonicalForm")
                        if(!name.isNullOrBlank())row.put("title",if(referenceSources?.originalDesign?.optBoolean("unnamedOriginal")==true)"Unnamed original" else referenceSources?.title?:name).put("vocalEvidence",
                            (payload.optJSONObject("content")?.optJSONArray("character.voice.samples")?.length()?:0)>=2&&deps.length()==0)
                        if(!name.isNullOrBlank()){
                            row.put("canonicalIdentity",name)
                            val objectId=candidate.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
                            if(!row.optBoolean("provisionalUnresolvedCharacter"))row.put("identificationRegistration",JSONObject().put("state","pending-k07-association")
                                .put("namespace",namespace).put("revision",result.getString("revision")).put("object",objectId)
                                .put("manifestChunk",manifest).put("sha256",sha).put("localIdentity",name))
                        }
                    }
                    if(parents!=null&&!extension){
                        val study=actual.getJSONObject("payload").getJSONObject("data").getJSONObject("visualStudy")
                        if(profile=="K05")row.put("artist",study.getJSONArray("originals").getJSONObject(1).getString("attribution"))
                            .put("artistPairs",study.getJSONArray("originals").length()/2)
                        row.put("visual",true).put("title",study.getString("instruction")).put("comparison",study.getJSONObject("evaluation"))
                    }
                    // Listings, history, dependency pins and selection all
                    // reopen the same immutable signed record. Avoid saving
                    // full comparison graphs twice more as control records.
                    val comparison=if(parents!=null)row.getJSONObject("comparison") else null
                    if(comparison!=null){
                        row.remove("comparison")
                        val graph=comparison.optJSONObject("relations")
                        row.put("writingRelations",NexusVisualKnowledge.writingRelations(graph))
                            .put("writtenCount",graph?.optJSONArray("originals")?.length()?:0)
                        if(profile=="K06"&&autonomousStudy?.has("observedRigCycle")==true){
                            val proof=autonomousStudy.getJSONObject("observedRigCycle")
                            val measured=proof.getJSONObject("nativeObservation")
                            val finite=measured.getString("state")=="observed-finite-local-motion"
                            val schema=if(finite)"asterion.measured-rig-finite-study/1" else "asterion.measured-rig-cycle-study/1"
                            require(comparison.getString("schema")==schema&&p.same(comparison.getJSONObject("observation"),measured)&&
                                comparison.getString("sourceSha256")==proof.getString("clipSha256")&&comparison.get("independentlyAccepted")==false)
                            row.put("clockHz",measured.getInt("fps")).put("motionFrames",if(finite)measured.getInt("frames") else measured.getJSONObject("phaseEvidence").getInt("periodFrames"))
                                .put("motionCycle",!finite).put("motionEvidence",schema)
                        }else if(profile=="K06"){
                            val motion=comparison.getJSONObject("motion")
                            row.put("clockHz",motion.getInt("clockHz")).put("motionFrames",if(motion.has("phaseFrames"))motion.getInt("phaseFrames")else motion.getJSONArray("phase").length())
                                .put("motionRegions",motion.optInt("regionMask",65535))
                                .put("motionCycle",motion.optJSONObject("cycle")?.optBoolean("allDriversPeriodic")==true)
                            if(motion.optJSONObject("correspondence")?.optString("schema")==NexusOriginalMotionRasters.TRANSPORT)
                                row.put("motionEvidence",NexusOriginalMotionRasters.TRANSPORT)
                        }
                        if(profile=="K02")comparison.optJSONObject("proportions")?.let{shape->
                            row.put("meshPairs",shape.getInt("pairCount"))
                                .put("meshSelector",shape.getInt("selectorOrdinal"))
                        }
                    }
                    motionAvailability?.let{NexusMotionAvailability.apply(row,it)}
                    signal.throwIfCanceled()
                    row.put("created",System.currentTimeMillis()).put("previousSha",old?.getString("sha256")?:"")
                    row.put("pins",JSONArray().apply{
                        for(i in 0 until deps.length()){
                            val dep=deps.getJSONObject(i)
                            put(JSONObject().put("namespace",dep.getString("namespace")).put("revision",dep.getString("revision"))
                                .put("profile",dep.getJSONObject("policy").getString("profile")).put("sha256",dep.getJSONObject("policy").getString("sha256")))
                        }
                    })
                    NexusKnowledgeCapabilities.apply(row,checkNotNull(signedCapabilities))
                    signal.throwIfCanceled()
                    require(NexusPhoneBudget.spendable(directory)>=(4L shl 20)){"Free space for the retained Knowledge receipts"}
                    if(route!=null)route.check(c)
                    else if(!independent&&parents!=null&&signedCreator==null)NexusIntegratedExecutables.creatorStudyPin(c,producer)
                    if(!independent)delivery.charge(c,producer,bytes,durableReferences,proposal?.key)
                    // The native preserved reader checked the SHA, signed
                    // manifest, exact namespace, closure and file extent. Do
                    // not expose a new file under its stable name before that.
                    fun retainExact(){
                        beforeCommit()
                        referenceSources?.recheck?.invoke()
                        if(checked==stage)java.nio.file.Files.createLink(target.toPath(),stage.toPath())
                        save(c,File(directory,sha+".json"),row)
                        if(old==null||advanceIndependent)save(c,head,row)
                    }
                    if(signedCreator==null)retainExact()
                    else signedCreator.commit(c,producer,delivery.project,signal,::retainExact)
                    NexusResultIndex.published(c){listOf(NexusResultIndex.knowledge(row))}
                    if(!independent&&producer.profile=="E09"){
                        // Teach from the exact complete proposal only after its
                        // independent file was signed, reopened and retained.
                        // A failed feedback write cannot undo a verified creation.
                        runCatching{NexusCreatorLabFeedback.retainConstruction(c,row,literal,signal)}
                        runCatching{NexusCreatorLabFeedback.enqueue(c,binding(row))}
                    }
                    row.put("selected",old==null||advanceIndependent)
                    if(profile=="K01"&&(old==null||advanceIndependent))runCatching{NexusK07IntakeQueue.characterChanged(c,row)}
                    if(comparison!=null)row.put("comparison",comparison)
                    row
                }
                return if(independent)withOwnerSigner(c,checkNotNull(old),null,signal,writeSigned)
                    else NexusExecutableKeys.withSigner(c,writeSigned)
            }finally{stage.delete()}
        }}
    }
}
