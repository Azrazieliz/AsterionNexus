package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.ErrnoException
import android.system.OsConstants
import org.asterion.runtime.FusionArchiveMigration
import org.asterion.runtime.NativePackage
import org.asterion.runtime.NexusCorpusClient
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** An owner-selected host grant, not an intelligence format or a second
 * taxonomy. The original signed K07 runtime validates every source member,
 * projection page, namespace and counter. No activation grant is issued here. */
internal object NexusNativeMigration {
    private const val JSON_LIMIT=8*1024*1024
    private val digest=Regex("[0-9a-f]{64}")
    data class Grant(val trust:NexusNativeTaskOptions.Admission,val namespace:String,val baseline:String,
                     val source:JSONObject,val header:JSONObject,val maximumArchiveBytes:Long)
    fun readText(c:Context,uri:Uri,signal:CancellationSignal,limit:Int=JSON_LIMIT):String{
        require(uri.scheme=="content")
        val bytes=ByteArrayOutputStream()
        val fd=c.contentResolver.openFileDescriptor(uri,"r",signal)?:throw IOException("Selected input unavailable")
        ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
            val block=ByteArray(64*1024)
            while(true){
                signal.throwIfCanceled()
                val n=input.read(block)
                if(n<0)break
                require(n>0&&n<=limit-bytes.size()){"Selected JSON exceeds the admitted native page bound"}
                bytes.write(block,0,n)
            }
        }
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
    }
    fun parse(text:String):Grant{
        val value=JSONObject(text)
        require(value.keys().asSequence().toSet()==setOf("trust","namespace","baseline","source","header","maximumArchiveBytes")){
            "Select the exact owner migration grant: trust, namespace, baseline, source, header and maximumArchiveBytes"
        }
        val trust=NexusNativeTaskOptions.parse(value.getJSONObject("trust").toString())
        val namespace=value.getString("namespace")
        val baseline=value.getString("baseline")
        val source=value.getJSONObject("source")
        val header=value.getJSONObject("header")
        require(namespace.isNotBlank()&&namespace.length<=256&&digest.matches(baseline))
        require(source.getString("contract")=="asterion.fusion-legacy-json/1"&&source.getBoolean("completeEnumeration")&&NexusNativeTaskOptions.positiveInteger(source,"entryCount")>0)
        for(field in listOf("archiveSha256","headerDigest","projectionChain"))require(digest.matches(source.getString(field)))
        val members=header.getJSONObject("legacyMembers")
        require(members.length() in 1..100000)
        require(members.keys().asSequence().all{key->
            key.length in 1..1024&&!key.contains('\\')&&!key.contains('\u0000')&&
                key.split('/').none{it.isEmpty()||it=="."||it==".."}
        })
        val max=NexusNativeTaskOptions.positiveInteger(value,"maximumArchiveBytes")
        return Grant(trust,namespace,baseline,source,header,max)
    }

    private fun root(c:Context)=File(c.filesDir,"asterion-documents").canonicalFile
    fun workingPackages(c:Context):List<File>{
        val dir=root(c)
        return dir.listFiles()?.filter{it.isFile&&it.canonicalFile.parentFile==dir&&it.name.endsWith(".asterion",true)}
            ?.sortedBy{it.name.lowercase()}?:emptyList()
    }
    private fun local(c:Context,file:File):File=file.canonicalFile.also{
        require(it.parentFile==root(c)&&it.isFile&&it.name.endsWith(".asterion",true)){
            "Migration writes only to the owner's selected local native working package"
        }
    }

    /** Explicitly adopt one portable native K07 file as a working package.
     * The original provider file is unchanged. This is not a copy of the
     * media corpus. The verified signed baseline is checked before publish. */
    fun importWorking(c:Context,uri:Uri,grant:Grant,signal:CancellationSignal):File =
        importWorkingPackage(c,uri,"K07",grant.namespace,grant.baseline,grant.trust,signal)

    internal fun requireBaseline(actual:JSONObject,profile:String,namespace:String,baseline:String){
        require(actual.getString("profile")==profile&&actual.getString("namespace")==namespace&&
            actual.getString("revision")==baseline&&actual.getString("authority")=="Authorized"&&
            !actual.getBoolean("edit")){
            "Selected working file is not the independently authorized exact signed baseline"
        }
    }

    private fun inspectBaseline(c:Context,file:File,profile:String,namespace:String,baseline:String,
                                trust:NexusNativeTaskOptions.Admission,signal:CancellationSignal){
        signal.throwIfCanceled()
        require(file.isFile&&file.canonicalFile==file&&file.parentFile==root(c)){
            "Native working file must be a regular private package"
        }
        NexusNativeHost.initialize(c)
        NexusCorpusClient.embedded(c).use{client->
            NativePackage.openEmbedded(file,trust.trust.toString(),client).use{runtime->
                signal.setOnCancelListener(runtime::cancel)
                try{
                    signal.throwIfCanceled()
                    requireBaseline(JSONObject(runtime.request("{\"method\":\"capabilities\"}")),profile,namespace,baseline)
                    signal.throwIfCanceled()
                }finally{signal.setOnCancelListener(null)}
            }
        }
    }

    internal fun exactWorkingName(profile:String,revision:String):String{
        require(profile in setOf("K07","E09")&&digest.matches(revision))
        return profile+"-"+revision+".asterion"
    }
    /** Existing private files can be selected automatically only after the
     * actual native signature, profile, namespace and revision are verified. */
    internal fun retainedBaseline(c:Context,profile:String,namespace:String,revision:String,
                                 trust:NexusNativeTaskOptions.Admission,signal:CancellationSignal):File?{
        val target=File(root(c),exactWorkingName(profile,revision))
        if(!target.exists())return null
        inspectBaseline(c,target,profile,namespace,revision,trust,signal)
        return target
    }

    internal fun importWorkingPackage(c:Context,uri:Uri,profile:String,namespace:String,baseline:String,
                                      trust:NexusNativeTaskOptions.Admission,signal:CancellationSignal):File{
        require(profile in setOf("K07","E09")&&digest.matches(baseline))
        require(uri.scheme=="content")
        val dir=root(c)
        check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        val dest=File(dir,exactWorkingName(profile,baseline))
        // Recover an interrupted publication only when the retained file
        // is still the exact independently authorized baseline. A working
        // file with a later signed head must be selected through its own
        // continuation, never replaced or presented as the old baseline.
        if(dest.exists()){
            inspectBaseline(c,dest,profile,namespace,baseline,trust,signal)
            return dest
        }
        val tmp=File.createTempFile("native-"+profile.lowercase()+"-", ".part",dir)
        try{
            val max=dir.usableSpace/2
            require(max>0){"Insufficient working-package space"}
            val fd=c.contentResolver.openFileDescriptor(uri,"r",signal)?:throw IOException("Selected native package unavailable")
            ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
                tmp.outputStream().use{output->
                    val block=ByteArray(128*1024)
                    var total=0L
                    while(true){
                        signal.throwIfCanceled()
                        val n=input.read(block)
                        if(n<0)break
                        require(n>0&&n<=max-total){"Working package exceeds available storage allowance"}
                        output.write(block,0,n);total+=n
                    }
                    output.fd.sync()
                }
            }
            inspectBaseline(c,tmp,profile,namespace,baseline,trust,signal)
            signal.throwIfCanceled()
            // An exclusive hard link publishes the already fsynced package
            // in the same private directory without a check-then-rename
            // race. Never replace another continuation's working file.
            try{
                Os.link(tmp.path,dest.path)
            }catch(e:ErrnoException){
                if(e.errno!=OsConstants.EEXIST)throw IOException("Could not publish native working package without replacement",e)
                inspectBaseline(c,dest,profile,namespace,baseline,trust,signal)
            }
            return dest
        }finally{if(tmp.exists())tmp.delete()}
    }

    internal fun <T> pinned(c:Context,uri:Uri,signal:CancellationSignal,max:Long,block:(File)->T):T{
        require(uri.scheme=="content")
        return (c.contentResolver.openFileDescriptor(uri,"r",signal)?:throw IOException("Selected original unavailable")).use{fd->
            val stat=Os.fstat(fd.fileDescriptor)
            require(OsConstants.S_ISREG(stat.st_mode)&&stat.st_size in 1..max){"Selected source must expose an admitted seekable original"}
            Os.lseek(fd.fileDescriptor,0L,OsConstants.SEEK_CUR)
            signal.throwIfCanceled()
            block(File("/proc/self/fd/"+fd.fd))
        }
    }

    /** Reopen the actual current signed head on each bounded operation. The
     * native writer checks expected revision under its own publication lock.
     * No private signing key is copied, persisted in preferences or logged. */
    @Synchronized private fun <T> session(c:Context,file:File,grant:Grant,key:Uri,signal:CancellationSignal,
                            block:(NativePackage,JSONObject)->T):T{
        val target=local(c,file)
        NexusNativeHost.initialize(c)
        return pinned(c,key,signal,32){keyPath->
            require(keyPath.length()==32L){"Select the exact owner 32-byte signing key"}
            val host=NexusNativeTaskOptions.durable(c,grant.baseline,grant.trust)
                .put("taskGrant",false).put("executionAuthorized",false)
                .put("canonicalMigration",JSONObject().put("migrationGrant",true)
                    .put("namespace",grant.namespace).put("baseline",grant.baseline).put("source",grant.source))
            val options=JSONObject(grant.trust.trust.toString()).put("edit",true).put("compute",true)
                .put("signingKeyFile",keyPath.path).put("taskRuntime",host)
            NexusNativeHost.configureTrustedCompute(c,options,grant.trust)
            NexusCorpusClient.embedded(c).use{client->
                NativePackage.openEmbedded(target,options.toString(),client).use{runtime->
                    val actual=JSONObject(runtime.request("{\"method\":\"capabilities\"}"))
                    require(actual.getString("profile")=="K07"&&actual.getString("namespace")==grant.namespace&&
                        actual.getBoolean("edit")&&actual.getString("authority")=="Authorized"){"Exact authorized writable K07 required"}
                    val status=FusionArchiveMigration.status(runtime)
                    require(status.getString("namespace")==grant.namespace&&digest.matches(status.getString("revision")))
                    if(!status.isNull("pending"))require(NexusMigrationFrontier.sourceMatches(status,grant.source)){
                        "The selected signed migration stage belongs to a different source grant"
                    }
                    signal.throwIfCanceled()
                    signal.setOnCancelListener(runtime::cancel)
                    try{block(runtime,status)}finally{signal.setOnCancelListener(null)}
                }
            }
        }
    }
    fun status(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal)=session(c,file,g,key,s){_,status->status}
    fun begin(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal)=session(c,file,g,key,s){runtime,status->
        require(status.isNull("pending")&&status.isNull("nativeMigration")&&status.getString("revision")==g.baseline){
            "A different or completed migration exists, or the approved baseline changed"
        }
        FusionArchiveMigration.begin(runtime,g.baseline,g.source,g.header)
    }
    private fun cursorKey(file:File,g:Grant)="archive:"+file.name+":"+g.baseline+":"+g.source.getString("headerDigest")
    fun retainArchive(c:Context,file:File,g:Grant,key:Uri,archive:Uri,s:CancellationSignal)=session(c,file,g,key,s){runtime,status->
        val pending=status.getJSONObject("pending")
        require(pending.getString("phase")=="receiving"&&pending.getLong("nextOrdinal")==0L)
        val prefs=c.getSharedPreferences("native_k07_migration_frontiers",Context.MODE_PRIVATE)
        val k=cursorKey(file,g)
        val members=g.header.getJSONObject("legacyMembers")
        val order=NexusMigrationFrontier.order(members)
        require(order.isNotEmpty())
        val sourceDigest=NexusCorpusProtocol.digest(g.source)
        val head=status.getString("revision")
        val count=pending.getLong("legacySourceCount")
        require(count in 0L..members.length().toLong())
        val old=prefs.getString(k,null)?.let{runCatching{JSONObject(it)}.getOrNull()}
        val frontier=NexusMigrationFrontier.usable(old,g.namespace,g.baseline,sourceDigest,order,count,head){revision->
            // Corrections and signed partial progress can advance the head.
            // Use an actual signed ancestry witness, not a local count guess.
            s.throwIfCanceled()
            try{NexusMigrationFrontier.ancestor(JSONObject(runtime.request(
                "{\"method\":\"history\",\"limit\":256}")),head,revision)}
            catch(e:IOException){s.throwIfCanceled();false}
        }
        if(frontier?.optBoolean("complete")==true)
            return@session JSONObject().put("status","Original ZIP frontier already retained; inspect native member and correction counts")
                .put("revision",head).put("complete",true).put("authorityActivated",false)
        val after=frontier?.getString("after")
        // If a crash loses the receipt, the native retain-member operation
        // independently rechecks original bytes and is idempotent.
        val receipt=pinned(c,archive,s,g.maximumArchiveBytes){path->
            FusionArchiveMigration.retainMembers(runtime,path,g.source,members,head,after,16,g.maximumArchiveBytes,s)
        }
        val bound=NexusMigrationFrontier.bind(receipt,g.namespace,g.baseline,sourceDigest,order,after,16)
        check(prefs.edit().putString(k,bound.toString()).commit()){"Native commit retained; reopen and resume the exact member inventory"}
        receipt
    }
    /** Explicit foreground continuation. Reopen each actual committed
     * signed head and use the exact retained original-member frontier.
     * An interrupted request never advances a host-only counter. */
    @Synchronized fun retainArchiveAll(c:Context,file:File,g:Grant,key:Uri,archive:Uri,s:CancellationSignal,
                                       progress:(JSONObject)->Unit):JSONObject{
        val order=NexusMigrationFrontier.order(g.header.getJSONObject("legacyMembers"))
        var last=-1
        var live=status(c,file,g,key,s)
        progress(live)
        while(true){
            s.throwIfCanceled()
            val pending=live.getJSONObject("pending")
            require(pending.getString("phase")=="receiving"&&pending.getLong("nextOrdinal")==0L)
            val receipt=retainArchive(c,file,g,key,archive,s)
            val next=status(c,file,g,key,s)
            NexusMigrationFrontier.retentionStep(live,next,g.source,receipt.getString("revision"))
            progress(next)
            if(receipt.getBoolean("complete"))return next
            val index=order.indexOf(receipt.getString("after"))
            require(index>last){"Native archive member frontier did not advance; inspect signed status"}
            last=index;live=next
        }
    }

    /** Corrections remain separately selected original files. Native K07
     * independently validates each exact member under the immutable grant. */
    @Synchronized fun retainSelectedCorrections(c:Context,file:File,g:Grant,key:Uri,selected:Map<String,Uri>,
                                                s:CancellationSignal,progress:(JSONObject)->Unit):JSONObject{
        val members=g.header.getJSONObject("legacyMembers")
        require(selected.isNotEmpty()&&selected.keys.all{members.optJSONObject(it)?.optString("container")=="correction-file"})
        var live=status(c,file,g,key,s);progress(live)
        for(member in selected.keys.sorted()){
            s.throwIfCanceled()
            val receipt=retainCorrection(c,file,g,key,member,selected.getValue(member),s)
            val next=status(c,file,g,key,s)
            NexusMigrationFrontier.retentionStep(live,next,g.source,receipt.getString("revision"))
            live=next;progress(live)
        }
        return live
    }
    fun retainCorrection(c:Context,file:File,g:Grant,key:Uri,member:String,correction:Uri,s:CancellationSignal)=
        session(c,file,g,key,s){runtime,status->
            val manifest=g.header.getJSONObject("legacyMembers")
            val entry=manifest.getJSONObject(member)
            require(entry.getString("container")=="correction-file")
            val pending=status.getJSONObject("pending")
            require(pending.getString("phase")=="receiving"&&pending.getLong("nextOrdinal")==0L)
            pinned(c,correction,s,entry.getLong("bytes")){path->
                FusionArchiveMigration.retainCorrection(runtime,path,g.source,manifest,member,status.getString("revision"),s)
            }
        }
    fun page(c:Context,file:File,g:Grant,key:Uri,uri:Uri,s:CancellationSignal)=session(c,file,g,key,s){runtime,status->
        val pending=status.getJSONObject("pending")
        require(pending.getString("phase")=="receiving")
        require(pending.getLong("legacySourceCount")==g.header.getJSONObject("legacyMembers").length().toLong()){
            "Retain every exact original and correction member before projection"
        }
        val ordinal=pending.getLong("nextOrdinal")
        FusionArchiveMigration.projectionPage(runtime,status.getString("revision"),g.source,ordinal,readText(c,uri,s))
    }
    /** Reject only an unactivated native staging branch. The native signed
     * history and original Fusion source are preserved; never activate here. */
    fun abort(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal)=session(c,file,g,key,s){runtime,status->
        require(status.isNull("nativeMigration")&&NexusMigrationFrontier.sourceMatches(status,g.source)){
            "Only the matching unactivated staging operation may be rejected here"
        }
        val receipt=FusionArchiveMigration.abort(runtime,status.getString("revision"),g.source)
        check(c.getSharedPreferences("native_k07_migration_frontiers",Context.MODE_PRIVATE).edit()
            .remove(cursorKey(file,g)).commit()){"Native rejection retained; reopen to inspect signed status"}
        receipt
    }
    fun verify(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal)=session(c,file,g,key,s){runtime,status->
        require(NexusMigrationFrontier.canVerify(status,g.source,g.header.getJSONObject("legacyMembers").length().toLong())){
            "Retain the complete declared original population and projection before native verification"
        }
        FusionArchiveMigration.verify(runtime,status.getString("revision"),g.source,64)
    }
    @Synchronized fun verifyAll(c:Context,file:File,g:Grant,key:Uri,s:CancellationSignal,progress:(JSONObject)->Unit):JSONObject{
        var live=status(c,file,g,key,s);progress(live)
        val count=g.header.getJSONObject("legacyMembers").length().toLong()
        while(live.optJSONObject("pending")?.optString("phase")!="ready"){
            s.throwIfCanceled()
            require(NexusMigrationFrontier.canVerify(live,g.source,count)){"Native stage is not ready for verification"}
            val receipt=verify(c,file,g,key,s)
            val next=status(c,file,g,key,s)
            NexusMigrationFrontier.verificationStep(live,next,g.source,count,receipt.getString("revision"))
            live=next;progress(live)
        }
        // Ready means staging verified by the native runtime, never activated.
        require(live.isNull("nativeMigration")&&NexusMigrationFrontier.sourceMatches(live,g.source))
        return live
    }
}
