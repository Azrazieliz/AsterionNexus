package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.ServiceInfo
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.work.*
import com.asterion.art.creation.DurableWorkspace
import com.azrael.pixivdumpsync.AppPower
import java.io.Closeable
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Original authored work, not preference evidence. The journal binds every
 * plan, edition, project and delivery. Ordinary native jobs remain responsible
 * for production; independent work is not blocked behind a pending job. */
internal object NexusOriginalInitiative {
    private val p=NexusCorpusProtocol
    private val profiles=listOf("E07","E01","E05","E03","E02","E04","E06")
    private val terminal=setOf("finished","unfinished","withdrawn")
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus-original-initiative.db",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE work(id TEXT PRIMARY KEY,profile TEXT NOT NULL,project TEXT,phase TEXT NOT NULL,due INTEGER NOT NULL,updated INTEGER NOT NULL,body TEXT NOT NULL)")
            db.execSQL("CREATE INDEX work_due ON work(phase,due,updated)")
            db.execSQL("CREATE INDEX work_project ON work(project,profile,updated)")
            db.execSQL("CREATE INDEX work_profile ON work(profile,updated)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("No migration defined")
    }
    private fun <T> read(c:Context,block:(SQLiteDatabase)->T):T{
        val store=Store(c.applicationContext)
        return try{block(store.readableDatabase)}finally{store.close()}
    }
    private fun rows(db:SQLiteDatabase,where:String,args:Array<String>,order:String="updated",limit:String?=null):List<JSONObject>{
        db.query("work",arrayOf("body"),where,args,null,null,order,limit).use{cursor->
            return buildList{while(cursor.moveToNext())add(JSONObject(cursor.getString(0)))}
        }
    }
    private fun load(c:Context,id:String)=read(c){rows(it,"id=?",arrayOf(id),limit="1").singleOrNull()}
    private fun saveRow(db:SQLiteDatabase,work:JSONObject){
        work.put("updated",System.currentTimeMillis())
        val values=ContentValues().apply{
            put("id",work.getString("id"));put("profile",work.getString("profile"))
            if(work.has("project"))put("project",work.getString("project"))else putNull("project")
            put("phase",work.getString("phase"));put("due",work.optLong("due"))
            put("updated",work.getLong("updated"));put("body",p.canonical(work))
        }
        require(db.insertWithOnConflict("work",null,values,SQLiteDatabase.CONFLICT_REPLACE)>=0)
    }
    private fun put(c:Context,work:JSONObject){
        val store=Store(c.applicationContext)
        try{
            val db=store.writableDatabase;db.beginTransaction()
            try{
                val current=rows(db,"id=?",arrayOf(work.getString("id")),limit="1").singleOrNull()
                if(current!=null&&current.optLong("controlRevision")!=work.optLong("controlRevision"))throw OperationCanceledException()
                saveRow(db,work);db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }finally{store.close()}
    }
    private fun phase(c:Context,w:JSONObject,next:String,note:String){
        w.put("phase",next).put("note",note).put("due",0L).put("failures",0);put(c,w)
    }
    private fun delay(c:Context,w:JSONObject,note:String,minutes:Long){
        w.put("due",System.currentTimeMillis()+TimeUnit.MINUTES.toMillis(minutes)).put("note",note);put(c,w)
    }
    private fun binding(c:Context,w:JSONObject,key:String)=NexusPrivateReviewSource.parse(c,Uri.parse(w.getString(key)))
    private fun producer(c:Context,profile:String,signal:CancellationSignal):NexusPrivateReviewSource.Binding{
        val exact=if(profile in setOf("E01","E02","E03","E04"))NexusOrdinaryVisualEdition.open(c,profile,signal)
            else NexusControlAssetWork.general(c,profile)
        require(exact.kind=="integrated"&&exact.profile==profile);NexusIntegratedExecutables.retained(c,exact);return exact
    }
    private fun chosen(w:JSONObject)=w.getJSONArray("ideas").getJSONObject(w.getInt("selected"))
    private fun authoredBrief(w:JSONObject)=w.optString("explicitBrief").takeIf{it.isNotBlank()}?:chosen(w).getString("text")
    private fun objectiveCurrent(c:Context,w:JSONObject):Boolean=
        !w.has("objective")||runCatching{NexusPersistentIntent.mayExecute(c,w.getString("objective"),w.getString("objectiveRevision"))}.getOrDefault(false)
    internal fun checkInitiative(c:Context,id:String,signal:CancellationSignal){
        signal.throwIfCanceled()
        val row=load(c,id)?:throw OperationCanceledException()
        if(row.optString("phase") in setOf("paused","withdrawn")||!objectiveCurrent(c,row)){
            signal.cancel();throw OperationCanceledException()
        }
    }
    /** Explicit persistent intent from the existing owner-authorized bridge.
     * Its brief is the immutable production input and does not become an
     * independent preference observation or generated concept. */
    fun enqueueObjective(c:Context,objectiveId:String,revision:String,profile:String,brief:String,project:String?,
                         signal:CancellationSignal,writingKind:String?=null):String{
        require(objectiveId.isNotBlank()&&revision.isNotBlank()&&profile in profiles&&brief.isNotBlank())
        if(writingKind!=null)require(profile=="E07"&&NexusWritingCreative.Kind.read(writingKind).wire==writingKind)
        val id=UUID.nameUUIDFromBytes(p.utf8(p.canonical(JSONObject().put("objective",objectiveId).put("revision",revision)))).toString()
        load(c,id)?.let{work->
            require(work.getString("objective")==objectiveId&&work.getString("objectiveRevision")==revision&&work.getString("profile")==profile&&
                work.getString("explicitBrief")==brief&&work.optString("requestedProject")==project.orEmpty()&&work.optString("writingKind")==writingKind.orEmpty())
            return id
        }
        signal.throwIfCanceled()
        val native=producer(c,profile,signal)
        if(project!=null)require(DurableWorkspace(File(c.filesDir,"art-reconstruction-v1")).projects().any{it.id==project})
        val title=brief.lineSequence().first{it.isNotBlank()}.trim().take(80)
        val w=JSONObject().put("id",id).put("profile",profile).put("objective",objectiveId).put("objectiveRevision",revision)
            .put("explicitBrief",brief).put("requestedProject",project.orEmpty()).put("writingKind",writingKind.orEmpty())
            .put("title",title).put("workspaceName",title+" · "+id.take(8)).put("phase","workspace").put("due",0L)
            .put("producer",NexusPrivateReviewSource.uri(c,native).toString())
            .put("preference",JSONObject().put("features",JSONArray())).put("ideas",JSONArray()).put("ownerAccepted",false)
        put(c,w);return id
    }
    /** An inferred objective is not an owner brief. The exact evidence and
     * proposed direction remain attached, while native ideation can choose a
     * different coherent original. */
    fun enqueueInferredObjective(c:Context,objectiveId:String,revision:String,profile:String,direction:String,
                                 signal:CancellationSignal,evidenceReceipt:String):String{
        require(objectiveId.isNotBlank()&&revision.isNotBlank()&&profile in profiles&&direction.isNotBlank()&&evidenceReceipt.isNotBlank())
        val id=UUID.nameUUIDFromBytes(p.utf8(p.canonical(JSONObject().put("objective",objectiveId).put("revision",revision)))).toString()
        load(c,id)?.let{work->
            require(!work.has("explicitBrief")&&work.getString("objective")==objectiveId&&work.getString("objectiveRevision")==revision&&
                work.getString("profile")==profile&&work.getString("inferredDirection")==direction&&work.getString("objectiveEvidence")==evidenceReceipt)
            return id
        }
        signal.throwIfCanceled()
        val native=producer(c,profile,signal);val ideation=producer(c,"E07",signal)
        val work=JSONObject().put("id",id).put("profile",profile).put("objective",objectiveId).put("objectiveRevision",revision)
            .put("inferredDirection",direction).put("objectiveEvidence",evidenceReceipt).put("phase","idea").put("due",0L)
            .put("producer",NexusPrivateReviewSource.uri(c,native).toString()).put("ideation",NexusPrivateReviewSource.uri(c,ideation).toString())
            .put("preference",preference(c,profile)).put("ideas",JSONArray()).put("explore",true).put("ownerAccepted",false)
        put(c,work);return id
    }
    fun objectiveStatus(c:Context,workId:String):JSONObject?{
        val work=load(c,workId)?:return null
        val status=JSONObject().put("id",workId).put("phase",work.getString("phase")).put("objective",work.optString("objective"))
            .put("objectiveRevision",work.optString("objectiveRevision")).put("note",work.optString("note")).put("ownerAccepted",false)
        val selected=binding(c,work,"producer")
        status.put("producerSha",selected.sha).put("producerRevision",selected.revision)
        val priorIdea=if(work.has("ideation"))binding(c,work,"ideation")else null
        priorIdea?.let{status.put("ideationProducerSha",it.sha).put("ideationProducerRevision",it.revision)}
        if(work.getString("phase")=="unfinished"){
            val current=runCatching{producer(c,selected.profile,CancellationSignal())}.getOrNull()
            val replacement=current!=null&&current.kind=="integrated"&&current.profile==selected.profile&&current.sha!=selected.sha
            status.put("replacementProducerAvailable",replacement)
            if(replacement)status.put("replacementProducerSha",checkNotNull(current).sha).put("replacementProducerRevision",current.revision)
            if(work.has("ideation")){
                val previousIdea=binding(c,work,"ideation")
                val nextIdea=runCatching{producer(c,"E07",CancellationSignal())}.getOrNull()
                val alternate=nextIdea!=null&&nextIdea.kind=="integrated"&&nextIdea.profile=="E07"&&nextIdea.sha!=previousIdea.sha
                status.put("replacementIdeationAvailable",alternate)
                if(alternate)status.put("replacementIdeationProducerSha",checkNotNull(nextIdea).sha).put("replacementIdeationProducerRevision",nextIdea.revision)
            }
        }
        work.optJSONObject("result")?.let{status.put("result",it)}
        work.optJSONObject("delivery")?.let{d->
            status.put("delivery",d)
            val registry=NexusRegistry(c);val item=registry.findLocation(d.getLong("location"),d.getString("sha"))
            val cloud=if(item!=null&&item.sha256==d.getString("sha")&&item.length==d.getLong("bytes"))NexusCloudPublication.status(c,item)else "Unavailable"
            // Existing publication status only emits this exact prefix after
            // publicationProven has checked the original SHA and length.
            // Legacy multiple scoped destinations must all be verified.
            val assigned=Regex("^TeraBox: (\\d+) of (\\d+) assigned accounts verified · ").find(cloud)
            val allAssigned=assigned?.let{it.groupValues[1].toIntOrNull()?.let{count->count>0&&count==it.groupValues[2].toIntOrNull()}}==true
            val cloudProven=cloud.startsWith("TeraBox verified · ")||allAssigned
            // The producer verified the retained output at finish. Recheck
            // full bytes only when cloud is proven and objective can settle.
            val retained=if(cloudProven&&item!=null)runCatching{registry.retainedOutput(item)}.getOrDefault(false)else false
            status.put("retainedAtFinish",work.getString("phase")=="finished").put("verifiedRetained",retained).put("cloud",cloud)
                .put("verifiedCloud",retained&&cloudProven)
        }
        return status
    }
    private fun control(c:Context,id:String,action:String):JSONObject?{
        val helper=Store(c.applicationContext)
        var changed:JSONObject?=null
        try{
            val db=helper.writableDatabase;db.beginTransaction()
            try{
                val row=rows(db,"id=?",arrayOf(id),limit="1").singleOrNull()?:return null
                val old=row.getString("phase")
                if(old in terminal||action=="paused"&&old=="paused"||action=="resume"&&old!="paused")return row
                when(action){
                    "paused"->row.put("resumePhase",old).put("phase","paused")
                    "resume"->{val resume=row.getString("resumePhase");row.put("phase",resume);row.remove("resumePhase");row.put("due",0L)}
                    "withdrawn"->row.put("phase","withdrawn")
                    else->error("Unsupported objective control")
                }
                row.put("controlRevision",Math.addExact(row.optLong("controlRevision"),1L))
                saveRow(db,row);db.setTransactionSuccessful();changed=row
            }finally{db.endTransaction()}
        }finally{helper.close()}
        return changed
    }
    fun pauseObjective(c:Context,workId:String){
        val work=control(c,workId,"paused")?:return
        if(work.optString("phase")!="paused")return
        val job=work.optString("job")
        if(job.isNotBlank())when(work.getString("profile")){
            "E01","E02"->NexusArtworkJobs.pause(c,job);"E03"->NexusGeometryJobs.pause(c,job);"E04"->NexusAnimationStudioJobs.pause(c,job)
        }
        WorkManager.getInstance(c).cancelUniqueWork("nexus-original-"+workId)
    }
    fun resumeObjective(c:Context,workId:String){
        val work=control(c,workId,"resume")?:return
        val job=work.optString("job")
        if(work.optString("phase")=="await-output"&&job.isNotBlank())when(work.getString("profile")){
            "E01","E02"->if(NexusArtworkJobs.read(c,job)?.optString("state")=="paused")NexusArtworkJobs.resume(c,job)else Unit
            "E03"->if(NexusGeometryJobs.read(c,job)?.optString("state")=="paused")NexusGeometryJobs.resume(c,job)else Unit
            "E04"->if(NexusAnimationStudioJobs.read(c,job)?.optString("state")=="paused")NexusAnimationStudioJobs.resume(c,job)else Unit
        }
        if(work.optString("phase")=="native-worker")schedule(c,workId)
    }
    fun withdrawObjective(c:Context,workId:String){
        pauseObjective(c,workId);control(c,workId,"withdrawn")
    }
    fun conceptReceipt(c:Context,project:String,conceptId:String,title:String,description:String,signal:CancellationSignal):JSONObject{
        signal.throwIfCanceled()
        val work=checkNotNull(load(c,conceptId));val selected=chosen(work)
        require(work.getString("project")==project&&work.getString("title")==title&&selected.getString("text")==description&&
            selected.getBoolean("complete")&&p.digest(description)==selected.getString("literalSha256"))
        val pin=binding(c,work,"ideation")
        return JSONObject().put("schema","nexus.original-concept/1").put("concept",conceptId).put("project",project)
            .put("producer",pin.sha).put("namespace",pin.namespace).put("revision",pin.revision)
            .put("literalSha256",p.digest(description)).put("operationDigest",selected.getString("operationDigest"))
            .put("capturedSha256",selected.getString("capturedSha256")).put("ownerAuthored",false).put("independentAcceptance",false)
    }
    private fun manuscripts(c:Context,saved:NexusIntegratedResults.Saved,native:JSONObject):JSONObject?{
        val project=saved.project?:return null
        val request=native.optJSONObject("creative")?:return null
        return read(c){db->rows(db,"project=? AND profile=?",arrayOf(project,"E07")).firstOrNull{row->
            val authored=row.optJSONObject("writingRequest")?:return@firstOrNull false
            val edition=binding(c,row,"producer")
            edition.sha==saved.producer&&edition.revision==saved.revision&&edition.namespace==saved.namespace&&p.same(authored,request)
        }}
    }
    fun ownsManuscript(c:Context,saved:NexusIntegratedResults.Saved,native:JSONObject)=manuscripts(c,saved,native)!=null
    fun bookTitle(c:Context,saved:NexusIntegratedResults.Saved,native:JSONObject)=checkNotNull(manuscripts(c,saved,native)).getString("title")
    fun manuscriptWork(c:Context,saved:NexusIntegratedResults.Saved,native:JSONObject)=manuscripts(c,saved,native)?.getString("id")
    fun manuscriptWithdrawn(c:Context,workId:String)=load(c,workId)?.optString("phase")=="withdrawn"
    fun manuscriptSelected(c:Context,workId:String,sha:String)=load(c,workId)?.optString("publicationCandidate")==sha
    fun audioSelected(c:Context,workId:String,sha:String)=load(c,workId)?.optString("audioCandidate")==sha
    fun isExactReferenceNeed(c:Context,project:String,revision:String,workId:String):Boolean=false
    fun completed(c:Context,after:Long,limit:Int):List<JSONObject>{
        require(limit>0)
        return read(c){rows(it,"phase='finished' AND updated>?",arrayOf(after.toString()),limit=limit.toString())}
    }

    private fun preference(c:Context,profile:String):JSONObject{
        val domain=when(profile){"E07"->"Books";"E05","E06"->"Audio";"E02"->"Cosplays";"E03"->"3D Assets";else->"Artworks"}
        val snapshot=NexusPersonalUnderstanding.snapshot(c,domain,mapOf("purpose" to "creation"))
        val source=snapshot.optJSONArray("conclusions")?:JSONArray()
        val allowed=setOf("genre","tone","mood","pacing","composition","material","arrangement","instrument","theme","narrative","setting","feature")
        val features=JSONArray()
        for(i in 0 until source.length()){
            val f=source.getJSONObject(i)
            val role=f.optString("role").lowercase();val key=f.optString("key").lowercase()
            if((role in allowed||key in allowed||role=="narrative")&&
                f.optInt("support")+f.optInt("contradiction")>0&&f.optDouble("confidence",0.0)>0){
                features.put(p.copy(f))
            }
        }
        return JSONObject().put("revision",snapshot.optString("revision")).put("domain",domain).put("features",features)
    }
    private fun optionalDirection(c:Context,w:JSONObject):String{
        val evidence=w.getJSONObject("preference").getJSONArray("features")
        val budget=NexusIntegratedExecutables.writingWindow(c).first/3
        val rows=(0 until evidence.length()).map(evidence::getJSONObject).sortedByDescending{it.optDouble("confidence",0.0)}
        val selected=JSONArray()
        for(row in rows){
            val compact=JSONObject().put("key",row.optString("key")).put("value",row.optString("value"))
                .put("direction",row.optDouble("strength")).put("kind",row.optString("kind"))
            val relationships=row.optJSONArray("relationships")?:JSONArray()
            if(row.optString("kind")=="matched-context-contrast"){
                if(relationships.length()==0)continue
                val safe=(0 until relationships.length()).all{i->
                    val f=relationships.getJSONObject(i)
                    f.optString("role").lowercase()!="subject"&&f.optString("key").lowercase() in
                        setOf("genre","tone","mood","pacing","composition","material","arrangement","instrument","theme","setting","attribute","narrativeperspective")
                }
                // A context-specific preference cannot be generalized to an
                // unrelated original, or transfer an existing creator/character.
                if(!safe)continue
                compact.put("appliesOnlyWith",relationships)
            }
            // Give independently acquired model room for the actual creative
            // instruction. All selected supporting evidence remains journaled.
            if(p.utf8(selected.toString()).size+p.utf8(compact.toString()).size+4>budget)continue
            selected.put(compact)
        }
        return selected.toString()
    }
    private fun nativeDirection(profile:String)=when(profile){
        "E07"->"Develop an entirely original English novel premise, characters, stakes, rules of the setting, consequential choices and an intriguing solution. Give a concise usable concept and a proposed length with a separate Chapters: positive integer line appropriate to the narrative."
        "E01"->"Invent an original illustrated scene with subject, pose, visual hierarchy, physical interactions, materials, environment and light."
        "E02"->"Invent an original realistic scene or costume design with coherent camera, wardrobe, environment, material and lighting."
        "E03"->"Invent an editable original three-dimensional creature, prop or environment. Describe volumes, links, shapes, materials and functions."
        "E04"->"Invent an original short animation with concrete action, movement, transitions, camera and conclusion."
        "E05"->"Invent an entirely original music direction with rhythmic development, dynamics, melodic character, arrangement and contrast. Describe actual tempo, meter, form and roles where useful. No existing songs, melodies or performers."
        "E06"->"Write the actual words of an original expressive English narration or monologue. Do not copy any existing script or performer."
        else->error("Unsupported original work")
    }
    private fun nativeIdea(c:Context,pin:NexusPrivateReviewSource.Binding,brief:String,signal:CancellationSignal):JSONObject=
        NexusPhoneBudget.exclusive(c,signal){
            NexusVisualKnowledge.read(c,pin,signal){native->
                val route=NexusTextSpecialistRouting.plan(native,pin)
                val request=JSONObject().put("method","nativeWritingSection").put("expected",pin.revision)
                    .put("mode","open").put("brief",brief).put("knowledge",JSONArray()).put("retainNarrativeSemantic",true)
                route?.let{request.put("textSpecialistRoute",it)}
                JSONObject(native.request(request.toString())).also{
                    require(it.getString("schema")=="asterion.writing-section/1"&&it.getString("revision")==pin.revision&&
                        it.getString("namespace")==pin.namespace&&!it.getBoolean("canonicalWrite")&&!it.getBoolean("qualityAccepted"))
                    NexusTextSpecialistRouting.writingReceipt(route,it)
                    require(it.getString("text").isNotBlank()&&p.digest(it.getString("text"))==it.getString("literalSha256")&&
                        p.sha.matches(it.getString("operationDigest"))&&p.sha.matches(it.getString("capturedSha256")))
                }
            }
        }
    private fun ideate(c:Context,w:JSONObject,signal:CancellationSignal):Boolean{
        val ideas=w.getJSONArray("ideas")
        if(ideas.length()<2){
            val independent=ideas.length()==1
            val brief=buildString{
                append(nativeDirection(w.getString("profile")))
                val continuity=w.optJSONObject("source")
                if(continuity!=null){
                    if(w.getString("profile")=="E05")append("\nContinue an existing original musical project with a new composition and musical identity, without reproducing the earlier score or recording. Prior original direction: ")
                    else append("\nContinue an existing original universe from the verified authored passage, not a copied external work. Respect the established events. ")
                    append(continuity.getString("excerpt"))
                    val identity=continuity.optJSONObject("workingIdentity")
                    if(identity!=null){
                        append("\nPreviously observed original character candidate: ").append(identity.getString("identity"))
                        append(". Preserve working continuity only where supported by the exact prior passage.")
                    }
                    if(independent)append("\nTry an alternative genuinely different development.")
                }else if(independent){
                    append("\nConsider a materially different approach from this first candidate, not dictated by personal tastes: ")
                    append(ideas.getJSONObject(0).getString("text"))
                }else{
                    w.optString("inferredDirection").takeIf{it.isNotBlank()}?.let{
                        append("\nAn evidence-supported possible direction, not an instruction or fixed preference: ").append(it)
                    }
                    val learned=optionalDirection(c,w)
                    if(learned!="[]")append("\nOptional supported preference directions. Conditional combinations apply only together; do not treat them as unrelated global preferences: ").append(learned)
                }
                append("\nCoherence and originality come first. Give the actual compact concept or literal monologue in English.")
            }
            ideas.put(nativeIdea(c,binding(c,w,"ideation"),brief,signal));w.put("ideas",ideas);put(c,w);return true
        }
        val candidates=(0 until ideas.length()).filter{ideas.getJSONObject(it).getBoolean("complete")}
            .distinctBy{ideas.getJSONObject(it).getString("literalSha256")}
        if(candidates.isEmpty()){phase(c,w,"unfinished","Both native concept proposals incomplete; no completion asserted");return true}
        // Independently observed structural suitability, not rating or
        // artistic acceptance. Native semantic evidence only participates
        // when tied to the exact candidate literal; repetition is measured
        // directly, never mistaken for a professional quality assessment.
        fun quality(candidate:JSONObject):Triple<Int,Int,Double>{
            val literal=candidate.getString("text")
            val words=Regex("[\\p{L}\\p{N}]+").findAll(literal.lowercase()).map{it.value}.toList()
            val passages=literal.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
            val observer=candidate.optJSONObject("narrativeObservation")
            val claims=if(observer?.optString("literalSha256")==candidate.getString("literalSha256")&&observer.optBoolean("canonicalWrite")==false)
                observer.optJSONArray("claims")?.length()?:0 else 0
            return Triple(passages.size-passages.distinct().size,claims,if(words.isEmpty())0.0 else words.distinct().size.toDouble()/words.size)
        }
        val ordered=candidates.sortedWith(compareBy<Int>{quality(ideas.getJSONObject(it)).first}
            .thenByDescending{quality(ideas.getJSONObject(it)).second}.thenByDescending{quality(ideas.getJSONObject(it)).third}
            .thenBy{if(w.optBoolean("explore"))-it else it})
        val selected=ordered.first()
        w.put("selected",selected).put("proposalObservation",JSONArray(candidates.map{i->
            val q=quality(ideas.getJSONObject(i))
            JSONObject().put("index",i).put("repeatedLines",q.first).put("nativeClaims",q.second).put("wordVariation",q.third)
        }))
        val title=chosen(w).getString("text").lineSequence().first{it.isNotBlank()}.trim().take(80)
        w.put("title",title).put("workspaceName",title+" · "+w.getString("id").take(8))
        phase(c,w,"workspace","Native proposal selected; not independently quality-rated");return true
    }
    private fun workspace(c:Context,w:JSONObject):Boolean{
        val space=DurableWorkspace(File(c.filesDir,"art-reconstruction-v1"))
        val parent=w.optString("requestedProject").takeIf{it.isNotBlank()}?:w.optJSONObject("source")?.getString("project")
        val name=w.getString("workspaceName")
        val project=if(parent!=null)checkNotNull(space.projects().singleOrNull{it.id==parent})
            else space.projects().singleOrNull{it.name==name}?:space.createProject(name)
        w.put("project",project.id);phase(c,w,"dispatch","Original editable Astra project retained");return true
    }
    private fun exactKnowledge(c:Context,w:JSONObject,signal:CancellationSignal)=NexusVisualKnowledge.list(c,w.getString("profile"),signal)
        .filter{it.optString("project")==w.getString("project")&&NexusVisualKnowledge.accepts(it,w.getString("profile"))}
    private fun output(saved:NexusIntegratedResults.Saved)=JSONObject().put("profile",saved.profile).put("id",saved.id)
        .put("file",saved.file).put("sha",saved.sha).put("bytes",saved.bytes).put("producer",saved.producer)
        .put("namespace",saved.namespace).put("revision",saved.revision).put("mime",saved.mime)
    private fun delivery(item:NexusRegistry.Item)=JSONObject().put("location",item.locationId).put("sha",item.sha256).put("bytes",item.length).put("mime",item.mime)
    private fun finish(c:Context,w:JSONObject,result:JSONObject,item:NexusRegistry.Item?){
        w.put("result",result).put("ownerAccepted",false).put("independentQualityAccepted",false)
        item?.let{w.put("delivery",delivery(it)).put("cloud",NexusCloudPublication.status(c,it))}
        phase(c,w,"finished","Native output retained; artistic judgement and verified cloud delivery are separate")
    }
    private fun exactWriting(c:Context,pin:NexusPrivateReviewSource.Binding,native:JSONObject,project:String,signal:CancellationSignal):NexusIntegratedResults.Saved{
        val id=UUID.nameUUIDFromBytes(p.utf8("E07/"+pin.sha+"/"+native.getString("plan"))).toString()
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content").appendPath("E07")
            .appendPath(id).appendPath("output-0.txt").build()
        val (saved,file)=NexusIntegratedResults.resolve(c,uri)
        require(saved.project==project&&saved.producer==pin.sha&&saved.sha==native.getString("literalSha256"))
        NexusAnimationWriting.index(native,saved);NexusIntegratedResults.verify(file,saved,signal);return saved
    }
    private fun writeBook(c:Context,w:JSONObject,signal:CancellationSignal){
        val project=w.getString("project");val pin=binding(c,w,"producer")
        val request=w.optJSONObject("writingRequest")?.let{NexusWritingCreative.Request.read(it)}?:run{
            val concept=authoredBrief(w)
            val previous=w.optJSONObject("source")?.getString("excerpt")
            val genres=mutableListOf<String>()
            val evidence=w.getJSONObject("preference").getJSONArray("features")
            for(i in 0 until evidence.length()){
                val f=evidence.getJSONObject(i)
                if(!w.optBoolean("explore")&&(f.optString("role").equals("genre",true)||f.optString("key").equals("genre",true))&&f.optDouble("strength")>0&&
                    f.optDouble("confidence",0.0)>0&&f.optString("kind")=="owner-statement"&&
                    (f.optJSONArray("relationships")?.length()?:0)==0)f.optString("value").takeIf{it.isNotBlank()}?.let(genres::add)
            }
            val raw=concept+(previous?.let{"\nPrevious original work's exact passage: "+it}?:"")
            val sources=exactKnowledge(c,w,signal).filter{it.optString("profile") in setOf("K01","K02","K03")}
                .map{NexusWritingCreative.Source.read(it)}
            val kind=w.optString("writingKind").takeIf{it.isNotBlank()}?.let{NexusWritingCreative.Kind.read(it)}?:NexusWritingCreative.Kind.NOVEL
            val authoredExtent=if(kind==NexusWritingCreative.Kind.NOVEL&&!w.has("explicitBrief"))
                Regex("(?im)^\\s*chapters\\s*:\\s*([0-9]+)\\s*$").find(concept)?.groupValues?.get(1)?.toIntOrNull()?.takeIf{it>0}
                else null
            val built=NexusWritingCreative.Request(kind,genres.distinctBy{it.lowercase()},raw,authoredExtent?:kind.defaultSections,sources)
            // Bound before native publication can observe the manuscript.
            w.put("writingRequest",built.wire());put(c,w);built
        }
        val initial=NexusWritingCreativePlanning.prepare(c,pin,project,request,signal){}
        var plan=initial
        var record=NexusWritingSequence.runOriginal(c,pin,project,plan,signal){}
        var saved=exactWriting(c,pin,record,project,signal)
        val edits=w.optJSONArray("edits")?:JSONArray()
        for(i in 0 until edits.length()){
            val edit=edits.getJSONObject(i)
            require(edit.getString("parent")==saved.sha)
            val proposed=NexusWritingSequence.plan(c,pin,project,edit.getString("plan"))
            val observed=NexusWritingSequence.runOriginal(c,pin,project,proposed,signal){}
            val artifact=exactWriting(c,pin,observed,project,signal);require(artifact.sha==edit.getString("sha"))
            if(edit.getBoolean("improved")){plan=proposed;record=observed;saved=artifact}
        }
        // A complete output with precisely repeated whole sections despite
        // distinct planned directions is not independently established as a
        // finished novel. Attempt an exact corrective revision, preserving
        // all unrelated prose and any usable predecessor.
        fun repeated(result:JSONObject,sourcePlan:NexusWritingSequence.Plan):List<Int>{
            if(request.kind!=NexusWritingCreative.Kind.NOVEL)return emptyList()
            val sections=NexusWritingSequence.effectiveSections(result)
            if(sourcePlan.outline.size!=sections.size)return emptyList()
            val prior=mutableMapOf<String,String>()
            return sections.indices.filter{i->
                val digest=sections[i].getString("literalSha256");val direction=sourcePlan.outline[i].digest
                val first=prior.putIfAbsent(digest,direction)
                first!=null&&first!=direction
            }
        }
        while(plan.outline.all{it.complete}){
            signal.throwIfCanceled()
            val old=NexusWritingSequence.effectiveSections(record)
            val incomplete=old.indexOfFirst{!it.getBoolean("complete")}
            val duplicates=repeated(record,plan)
            val target=if(incomplete>=0)incomplete else duplicates.firstOrNull()?:break
            if(edits.length()>0&&!edits.getJSONObject(edits.length()-1).getBoolean("improved"))break
            val correction=if(incomplete>=0)"Finish this incomplete section and resolve its actual narrative development. Preserve prior events, character knowledge, continuity and originally planned conclusion."
                else "This entire section duplicates another section planned for a different narrative purpose. Develop this section's own intended events and consequences instead. Preserve established facts, character information and unrelated prose."
            val revised=NexusWritingSequence.ExactPassage(NexusWritingSequence.Parent.from(saved),plan,target+1).revision(correction,carry=true)
            val candidate=NexusWritingSequence.runOriginal(c,pin,project,revised,signal){}
            val observed=exactWriting(c,pin,candidate,project,signal)
            val sections=NexusWritingSequence.effectiveSections(candidate)
            val noLoss=sections.size==old.size&&old.indices.none{old[it].getBoolean("complete")&&!sections[it].getBoolean("complete")}
            val improved=noLoss&&candidate.optInt("unresolvedContinuity")<=record.optInt("unresolvedContinuity")&&
                if(incomplete>=0)sections.count{it.getBoolean("complete")}>old.count{it.getBoolean("complete")}||candidate.getBoolean("complete")
                else candidate.getBoolean("complete")&&repeated(candidate,revised).size<duplicates.size
            edits.put(JSONObject().put("parent",saved.sha).put("plan",candidate.getString("plan")).put("sha",observed.sha)
                .put("improved",improved).put("reason",if(incomplete>=0)"incomplete"else "repeated-section"))
            w.put("edits",edits);put(c,w)
            if(!improved)break
            plan=revised;record=candidate;saved=observed
        }
        val unresolvedRepeat=repeated(record,plan).isNotEmpty()
        if(!record.getBoolean("complete")||unresolvedRepeat){
            w.put("result",output(saved))
            phase(c,w,"unfinished",if(unresolvedRepeat)"Repeated sections remain unresolved despite revision; exact editable source retained"
                else "Incomplete native manuscript retained; excluded from finished book edition")
            return
        }
        // Native ordinary delivery is queued upon every complete candidate.
        // Only this exact selected final manuscript may become the original
        // reading edition; discarded revisions remain editable, not duplicate books.
        checkInitiative(c,w.getString("id"),signal)
        try{
            NexusOriginalStoryState.capture(c,saved,record,signal)
            val identities=NexusOriginalStoryState.identities(c,project,saved.sha)
            w.put("workingStoryIdentityPreviewCount",identities.size).put("workingStoryIdentityCount",NexusOriginalStoryState.identityCount(c,project,saved.sha))
        }catch(e:OperationCanceledException){throw e}
        catch(e:Exception){w.put("workingStoryUnresolved",e.message.orEmpty().take(400))}
        w.put("publicationCandidate",saved.sha);put(c,w)
        val item=checkNotNull(NexusWritingLibrary.publish(c,NexusWritingLibrary.Pending(saved.id,saved.sha),signal))
        require(item.mime==if(request.kind==NexusWritingCreative.Kind.NOVEL)"application/epub+zip"else "text/plain");finish(c,w,output(saved),item)
    }
    private fun sound(c:Context,w:JSONObject,signal:CancellationSignal){
        val pin=binding(c,w,"producer");val project=w.getString("project");val idea=authoredBrief(w)
        if(w.getString("profile")=="E06"){
            val result=NexusVoicePhrases.produce(c,pin,idea,w.getString("id"),180,null,false,signal,project=project,literalText=true,
                originalInitiative=w.getString("id"),progress={})
            val history=w.optJSONArray("voiceCorrections")?:JSONArray()
            val corrected=NexusOriginalVoiceCorrection.correct(c,result,idea,w.getString("id"),history,signal){
                w.put("voiceCorrections",history);put(c,w)
            }
            w.put("unresolvedClipping",corrected.unresolvedClipping).put("unresolvedSilentPhrase",corrected.unresolvedSilent)
            if(corrected.unresolvedSilent){
                w.put("result",output(corrected.saved))
                phase(c,w,"unfinished","Actual silent phrase remains unresolved after native corrective performance; retained privately")
                return
            }
            checkInitiative(c,w.getString("id"),signal)
            w.put("audioCandidate",corrected.saved.sha);put(c,w)
            finish(c,w,output(corrected.saved),NexusSoundLibrary.publish(c,corrected.saved,signal).item)
        }else{
            // Original independent composition. No protected source melody,
            // recording or performer reference is used.
            val originalLyrics=if(w.optBoolean("song")){
                val previous=w.optJSONObject("lyricsReceipt")
                val lyric=previous?:nativeIdea(c,binding(c,w,"ideation"),
                    "Write the actual words of an original English song for this newly invented composition. Develop distinct phrases and a meaningful lyrical progression. Do not copy song lyrics, melodies, artist voices or any existing song. Original direction: "+idea,signal).also{
                    w.put("lyricsReceipt",it);put(c,w)
                }
                if(lyric.getBoolean("complete"))lyric.getString("text")else null
            }else null
            // A complete original song uses the existing E06 vocal performance
            // and its measured clock. If the lyric proposal is unfinished, do
            // not label the instrumental result a finished song.
            val authored=w.optJSONObject("soundPlan")?.let{NexusOriginalEnsemble.Plan.read(it)}?:NexusOriginalEnsemble.Plan(
                idea,listOf("melodic lead","harmonic development","rhythmic foundation"),108,4,16,w.getString("id"),null,
                lyrics=originalLyrics).also{
                w.put("soundPlan",it.wire());put(c,w)
            }
            val native=NexusOriginalEnsemble.run(c,pin,project,authored,signal){}
            finish(c,w,JSONObject().put("stems",JSONArray(native.stems.map(::output))).put("mix",delivery(native.mix.item)),native.mix.item)
        }
    }
    private fun dispatch(c:Context,w:JSONObject,signal:CancellationSignal):Boolean{
        val profile=w.getString("profile");val project=w.getString("project");val id=w.getString("id")
        if(profile in setOf("E07","E05","E06")){
            phase(c,w,"native-worker","Persistent writing/audio production scheduled")
            schedule(c,id);return true
        }
        val brief=authoredBrief(w)
        if(profile in setOf("E01","E02")&&!w.has("explicitBrief")&&!w.optBoolean("themeAttempted")){
            try{NexusDirectWrittenCreator.fromAutonomousOriginal(c,"K03",w.getString("title"),brief,project,id,signal)}
            catch(e:OperationCanceledException){throw e}
            catch(e:Exception){w.put("themeUnavailable",e.message.orEmpty().take(400))}
            w.put("themeAttempted",true);put(c,w)
        }
        val knowledge=exactKnowledge(c,w,signal)
        checkInitiative(c,id,signal)
        val job=when(profile){
            "E01","E02"->NexusArtworkJobs.forOriginal(c,project,profile,id)?.getString("id")
                ?:NexusArtworkJobs.enqueue(c,binding(c,w,"producer"),knowledge,1536,2048,id,project,NexusArtworkPlan(),signal,
                    originalInitiative=id,originalBrief=brief)
            "E03"->NexusGeometryJobs.enqueue(c,project,knowledge,signal,instruction=brief,originalInitiative=id)
            "E04"->NexusAnimationStudioJobs.enqueue(c,project,NexusAnimationStudioPlan.Mode.PLANNED,brief,
                    knowledge.filterNot(NexusResponsiveMotion::accepts),emptyList(),8,24,false,NexusAnimationStudioPlan.Format.VIDEO,emptyList(),signal,
                    originalInitiative=id)
            else->error("Unknown original profile")
        }
        // The ordinary job freezes its precise producer before dispatch. If
        // the general edition was replaced before admission, retain the
        // superseded proposal pin separately and bind the actual job pin.
        val admitted=checkNotNull(when(profile){"E01","E02"->NexusArtworkJobs.read(c,job);"E03"->NexusGeometryJobs.read(c,job);"E04"->NexusAnimationStudioJobs.read(c,job);else->null})
        val request=admitted.getJSONObject("request")
        require(request.getString("originalInitiative")==id&&request.getString("project")==project)
        if(request.getString("producer")!=w.getString("producer")){
            w.put("proposedProducer",w.getString("producer")).put("producer",request.getString("producer"))
        }
        w.put("job",job);phase(c,w,"await-output","Ordinary resumable native job dispatched");return true
    }
    private fun observe(c:Context,w:JSONObject,signal:CancellationSignal):Boolean{
        val id=w.getString("job");val profile=w.getString("profile")
        val job=checkNotNull(when(profile){"E01","E02"->NexusArtworkJobs.read(c,id);"E03"->NexusGeometryJobs.read(c,id);"E04"->NexusAnimationStudioJobs.read(c,id);else->null})
        require(job.getJSONObject("request").optString("project")==w.getString("project")&&
            job.getJSONObject("request").optString("originalInitiative")==w.getString("id")&&
            job.getJSONObject("request").getString("producer")==w.getString("producer"))
        if(job.getString("state")!="complete"){
            delay(c,w,job.optString("message","Native production waiting"),if(job.getString("state") in setOf("blocked","paused"))30 else 1);return false
        }
        val actual=checkNotNull(when(profile){"E01","E02"->NexusArtworkJobs.result(c,job);"E03"->NexusGeometryJobs.result(c,job,signal,false)
            "E04"->NexusAnimationStudioJobs.result(c,job,signal)?.selection?.saved;else->null})
        val (saved,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,actual));require(saved==actual)
        NexusIntegratedResults.verify(file,saved,signal)
        val item=when(profile){
            "E01","E02"->NexusArtworkLibrary.publish(c,saved,signal).item
            "E03"->NexusGeometryLibrary.publish(c,saved,signal)
            "E04"->{
                val target=checkNotNull(NexusAnimationStudioJobs.result(c,job,signal))
                val sequence=NexusIntegratedResults.sequence(c,target.pin,target.plan)
                require(sequence.saved==saved)
                NexusAnimationLibrary.publish(c,target.pin,sequence,NexusAnimationStudioPlan.Format.valueOf(job.getJSONObject("request").getString("format")),signal)
            }
            else->null
        }
        checkInitiative(c,w.getString("id"),signal)
        finish(c,w,output(saved).put("job",id),item);return true
    }
    /** Bound every independently scheduled original to the existing app
     * power epoch. Turning Nexus off cancels the exact worker; returning ON
     * lets the persistent ordinary job resume rather than inventing a new one. */
    internal fun powerWatch(c:Context,signal:CancellationSignal,initiative:String?=null):Closeable {
        val ticket=AppPower.ticket(c)
        val control=initiative?.let{load(c,it)?.optLong("controlRevision")}
        fun permitted():Boolean=runCatching{
            if(!AppPower.current(c,ticket))return@runCatching false
            if(initiative==null)return@runCatching true
            val row=load(c,initiative)?:return@runCatching false
            row.optLong("controlRevision")==control&&row.optString("phase") !in setOf("paused","withdrawn")&&objectiveCurrent(c,row)
        }.getOrDefault(false)
        if(!permitted())signal.cancel()
        val thread=Thread{
            try{while(!Thread.currentThread().isInterrupted&&!signal.isCanceled){
                if(!permitted()){signal.cancel();break};Thread.sleep(1000)
            }}catch(_:InterruptedException){}
        }.apply{isDaemon=true;start()}
        return Closeable{thread.interrupt()}
    }
    private fun schedule(c:Context,id:String){
        val task=OneTimeWorkRequestBuilder<NexusOriginalProductionWorker>().setInputData(workDataOf("id" to id))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-original-"+id,ExistingWorkPolicy.KEEP,task)
    }
    internal fun execute(c:Context,id:String,signal:CancellationSignal):Boolean{
        val work=load(c,id)?:return false
        if(work.getString("phase")!="native-worker")return false
        checkInitiative(c,id,signal)
        NexusPhoneBudget.ready(c,signal)
        try{
            powerWatch(c,signal,id).use{
                NexusBackgroundLearningDemand.observe(c,signal).use{
                    signal.throwIfCanceled()
                    when(work.getString("profile")){"E07"->writeBook(c,work,signal);"E05","E06"->sound(c,work,signal);else->error("Incorrect native worker scope")}
                }
            }
            return true
        }catch(e:Exception){
            if(!signal.isCanceled){
                val current=load(c,id)
                if(current!=null&&current.optString("phase")=="native-worker"){
                    current.put("failures",current.optInt("failures")+1).put("note",e.message.orEmpty().take(500));put(c,current)
                }
            }
            throw e
        }
    }
    private fun continuation(c:Context,profile:String,signal:CancellationSignal):JSONObject?{
        // Alternate new worlds and earlier continuity. Only exact completed
        // authored prose may be carried forward. This is not owner-approved canon.
        if(profile !in setOf("E07","E01","E05"))return null
        val sourceProfile=if(profile=="E05")"E05"else "E07"
        val prior=read(c){db->rows(db,"profile=? AND phase='finished'",arrayOf(sourceProfile),"updated DESC","12")}
        for(item in prior){
            val project=item.getString("project")
            if(read(c){db->rows(db,"project=? AND phase NOT IN ('finished','unfinished','withdrawn')",arrayOf(project),limit="1").isNotEmpty()})continue
            val source=item.optJSONObject("result")?:continue
            val used=read(c){db->rows(db,"project=? AND profile=?",arrayOf(project,profile))}.any{it.optJSONObject("source")?.optString("id")==item.getString("id")}
            if(used)continue
            try{
                if(profile=="E05"){
                    val mix=source.getJSONObject("mix")
                    val registry=NexusRegistry(c)
                    val exact=checkNotNull(registry.findLocation(mix.getLong("location"),mix.getString("sha")))
                    require(registry.retainedOutput(exact)&&exact.length==mix.getLong("bytes"))
                    val plan=checkNotNull(item.optJSONObject("soundPlan"))
                    val direction=plan.getString("brief")
                    return JSONObject().put("id",item.getString("id")).put("project",project).put("source",source)
                        .put("excerpt",direction).put("excerptSha",p.digest(direction)).put("musicalPlan",plan)
                }
                require(source.optString("profile")=="E07")
                val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content").appendPath("E07")
                    .appendPath(source.getString("id")).appendPath(source.getString("file")).build()
                val (saved,file)=NexusIntegratedResults.resolve(c,uri)
                require(saved.sha==source.getString("sha")&&saved.project==project);NexusIntegratedResults.verify(file,saved,signal)
                val draft=NexusWritingEditorial.open(c,saved,signal)
                val index=if(profile=="E07")draft.sections.lastIndex else 0
                val first=draft.page(index,0,signal);val page=if(profile=="E07"&&first.parts>1)draft.page(index,first.parts-1,signal)else first
                val context=JSONObject().put("id",item.getString("id")).put("project",project).put("source",source)
                    .put("section",index+1).put("page",page.part).put("excerpt",page.text).put("excerptSha",p.digest(page.text))
                // Only a native-observed identity actually named in this
                // exact working passage may condition the next work.
                NexusOriginalStoryState.matchIdentity(c,project,saved.sha,page.text)?.let{context.put("workingIdentity",it)}
                return context
            }catch(e:OperationCanceledException){throw e}catch(_:Exception){}
        }
        return null
    }
    fun advance(c:Context,stop:()->Boolean):Boolean{
        if(stop())return false
        val app=c.applicationContext;val signal=CancellationSignal()
        val watcher=Thread{
            try{while(!Thread.currentThread().isInterrupted){if(stop()){signal.cancel();break};Thread.sleep(250)}}catch(_:InterruptedException){}
        }.apply{isDaemon=true;start()}
        try{
            val now=System.currentTimeMillis()
            val active=read(app){rows(it,"phase NOT IN ('finished','unfinished','withdrawn')",emptyArray())}
            // Worker phases are independently scheduled and do not hold the
            // creative coordinator while native training/production waits.
            active.filter{it.getString("phase")=="native-worker"&&objectiveCurrent(app,it)}.forEach{schedule(app,it.getString("id"))}
            val work=active.filter{it.getString("phase") !in setOf("native-worker","paused")&&it.optLong("due")<=now&&objectiveCurrent(app,it)}
                .minWithOrNull(compareBy<JSONObject>{!it.has("explicitBrief")}.thenBy{it.optLong("updated")})
            if(work!=null){
                try{
                    checkInitiative(app,work.getString("id"),signal);NexusPhoneBudget.ready(app,signal)
                    return when(work.getString("phase")){
                        "idea"->ideate(app,work,signal);"workspace"->workspace(app,work)
                        "dispatch"->dispatch(app,work,signal);"await-output"->observe(app,work,signal)
                        else->error("Invalid original phase")
                    }
                }catch(e:OperationCanceledException){throw e}
                catch(e:Exception){val failures=work.optInt("failures")+1;work.put("failures",failures)
                    delay(app,work,e.message.orEmpty().take(500),1L shl failures.coerceAtMost(6));return false}
            }
            val available=profiles.filter{profile->active.none{it.getString("profile")==profile&&it.getString("phase")!="paused"}}
                .map{profile->profile to read(app){rows(it,"profile=?",arrayOf(profile),"updated DESC","1").singleOrNull()?.optLong("updated")?:0L}}
                .sortedBy{it.second}
            for((profile,history) in available){
                val pin=try{producer(app,profile,signal)}catch(e:OperationCanceledException){throw e}catch(_:Exception){continue}
                val ideation=try{producer(app,"E07",signal)}catch(e:OperationCanceledException){throw e}catch(_:Exception){return false}
                val previous=read(app){rows(it,"profile=?",arrayOf(profile),"updated DESC","1").singleOrNull()}
                val explore=previous?.optBoolean("explore")!=true
                val new=JSONObject().put("id",UUID.randomUUID().toString()).put("profile",profile).put("phase","idea").put("due",0L)
                    .put("producer",NexusPrivateReviewSource.uri(app,pin).toString()).put("ideation",NexusPrivateReviewSource.uri(app,ideation).toString())
                    .put("ideas",JSONArray()).put("preference",preference(app,profile)).put("explore",explore)
                if(profile=="E05"){
                    val sung=if(explore)false else try{producer(app,"E06",signal);true}catch(e:OperationCanceledException){throw e}catch(_:Exception){false}
                    new.put("song",sung)
                }
                if(history>0&&!explore)continuation(app,profile,signal)?.let{new.put("source",it)}
                put(app,new);return true
            }
            return false
        }finally{watcher.interrupt()}
    }
}
class NexusOriginalProductionWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val id=inputData.getString("id")?:return Result.failure()
        return try{
            val c=applicationContext
            val manager=c.getSystemService(NotificationManager::class.java)
            val channel="nexus-original-production"
            manager.createNotificationChannel(NotificationChannel(channel,"Original creative work",NotificationManager.IMPORTANCE_LOW))
            val notification=Notification.Builder(c,channel).setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Asterion original creative work").setContentText("Developing a retained original project").setOngoing(true).build()
            // Some Android states prohibit foreground promotion. A normal
            // bounded WorkManager turn can still retain resumable progress.
            runCatching{setForegroundAsync(ForegroundInfo(1+(id.hashCode() and 0x3fffffff),notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)).get()}
            signal.throwIfCanceled()
            NexusOriginalInitiative.execute(c,id,signal);Result.success()
        }catch(e:Exception){if(isStopped)Result.failure()else Result.retry()}
    }
}
