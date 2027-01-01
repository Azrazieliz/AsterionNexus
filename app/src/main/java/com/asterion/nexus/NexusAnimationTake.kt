package com.asterion.nexus

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID

/** An edit of Animation, not a new File type or a second animation model.
 * Shot identity is stable across reorders. A cut resets velocity, not identity. */
internal data class E04Shot(
    val id:String=UUID.randomUUID().toString(),
    val instruction:String="",
    val frames:Int=24,
    val from:List<Double> = neutral,
    val to:List<Double> = neutral,
    val ease:Boolean=true,
    val keyIn:E04Artwork?=null,
    val keyOut:E04Artwork?=null,
    val layers:List<E04Layer> = emptyList(),
    val surface:E04Surface?=null,
    val writing:E04Writing?=null,
    val cameraKeys:List<E04CameraKey> = emptyList(),
    val focus:String?=null,
    val drawings:List<E04Drawing> = emptyList(),
    val transport:E04Transport?=null,
    val originalKeys:List<E04OriginalKey> = emptyList()
) {
    companion object {
        val neutral=listOf(0.0,0.0,1.0,0.0,0.0,0.0,90.0)
        fun read(row:JSONObject):E04Shot {
            fun pose(key:String):List<Double>{
                val values=row.getJSONArray(key)
                require(values.length()==7)
                return List(7){values.getDouble(it)}
            }
            val motion=if(row.has("cameraKeys"))row.getJSONArray("cameraKeys")else JSONArray()
            val drawings=if(row.has("drawings"))row.getJSONArray("drawings")else JSONArray()
            val staged=if(row.has("layers"))row.getJSONArray("layers")else JSONArray()
            return E04Shot(row.getString("id"),row.getString("instruction"),row.getInt("frames"),
                pose("from"),pose("to"),row.getBoolean("ease"),
                row.optJSONObject("keyIn")?.let{E04Artwork.read(it)},row.optJSONObject("keyOut")?.let{E04Artwork.read(it)},
                List(staged.length()){E04Layer.read(staged.getJSONObject(it))},
                row.optJSONObject("surface")?.let{E04Surface.read(it)},
                row.optJSONObject("writing")?.let{E04Writing.read(it)},
                List(motion.length()){E04CameraKey.read(motion.getJSONObject(it))},
                if(row.has("focus"))row.getString("focus")else null,
                List(drawings.length()){E04Drawing.read(drawings.getJSONObject(it))},
                if(row.has("transport"))E04Transport.read(row.getJSONObject("transport"))else null,
                row.optJSONArray("originalKeys")?.let{a->List(a.length()){E04OriginalKey.read(a.getJSONObject(it))}}?:emptyList())
        }
    }
    fun json():JSONObject=JSONObject().put("id",id).put("instruction",instruction).put("frames",frames)
        .put("from",JSONArray(from)).put("to",JSONArray(to)).put("ease",ease)
        .put("keyIn",keyIn?.json()).put("keyOut",keyOut?.json())
        .apply{if(layers.isNotEmpty())put("layers",JSONArray(layers.map{it.json()}))}
        .put("surface",surface?.json()).put("writing",writing?.json())
        .apply{if(cameraKeys.isNotEmpty())put("cameraKeys",JSONArray(cameraKeys.map{it.json()}))}
        .put("focus",focus)
        .put("transport",transport?.json())
        .apply{if(drawings.isNotEmpty())put("drawings",JSONArray(drawings.map{it.json()}))}
        .apply{if(originalKeys.isNotEmpty())put("originalKeys",JSONArray(originalKeys.map{it.json()}))}
    val nearest:Double get()=cameraKeys.fold(minOf(from[2],to[2])){d,k->minOf(d,k.pose[2])}
    fun check(){
        require(NexusCorpusProtocol.uuid.matches(id)&&frames>0&&instruction.isNotBlank()){"Every shot needs a direction and a positive frame count"}
        require(cameraKeys.all{it.frame in 1 until frames-1}&&cameraKeys.zipWithNext().all{it.first.frame<it.second.frame}){
            "Camera keys must be in order, inside this shot and unique"
        }
        require(focus==null||surface?.followVertex==null&&layers.count{it.id==focus}==1){"Choose a single tracking target in this shot"}
        for(camera in listOf(from,to)+cameraKeys.map{it.pose})require(camera.size==7&&camera.all{it.isFinite()}&&camera[2]>0&&camera[6]>0&&camera[6]<180)
        val distance=nearest
        surface?.check(frames,distance)
        require(layers.distinctBy{it.id}.size==layers.size)
        layers.forEach{it.check(frames,distance)}
        E04Joint.check(layers)
        E04Hold.check(layers,focus)
        require(transport==null||keyIn!=null&&keyOut!=null&&frames>drawings.size+2||
                originalKeys.size>=2&&originalKeys.last().frame==frames-1&&frames>originalKeys.size){
            "Feature matching needs two endpoint drawings and at least one free frame."
        }
        require(keyOut==null||keyIn!=null&&frames>1){"Closing artwork requires opening artwork and at least two frames"}
        require(drawings.isEmpty()||keyIn!=null&&drawings.all{it.frame in 1 until frames-1}&&
            drawings.zipWithNext().all{it.first.frame<it.second.frame}){
            "Interior drawings need an opening and unique ordered frames strictly inside the shot"
        }
        if(originalKeys.isNotEmpty())require(keyIn==null&&keyOut==null&&drawings.isEmpty()&&
            originalKeys.first().frame==0&&originalKeys.all{it.frame in 0 until frames}&&
            originalKeys.zipWithNext().all{it.first.frame<it.second.frame}){"Original illustration keys must occupy distinct ordered positions on this shot clock"}
        require(frames!=1||from==to){"A one-frame shot needs one camera position"}
    }
}
internal data class E04Take(
    val project:String,
    val sequence:String=UUID.randomUUID().toString(),
    val name:String="",
    val parent:String?=null,
    val fps:Int=24,
    val seed:String=UUID.randomUUID().toString(),
    val shots:List<E04Shot> = listOf(E04Shot()),
    val knowledge:List<String> = emptyList(),
    val reference:E04Artwork?=null,
    val recall:Double=0.25,
    val reviseOnly:String?=null,
    val brief:String?=null,
    val cues:List<E04Cue> = emptyList(),
    val repair:E04Repair?=null,
    val shotMotion:Boolean=false,
    val signedTask:String?=null,
    val studioBrief:String?=null,
    val studioLoop:Boolean=false,
    val studioSteps:Int?=null,
    val studioResolution:Pair<Int,Int>?=null,
    val studioRigGuidance:String?=null,
    val studioRigTimeline:Boolean=false,
    val studioMotionTimeline:Boolean=false,
    val studioKeyContinuity:Boolean=false,
    val studioAuthoredMotion:Boolean=false,
    val studioPlateContinuations:List<String> = emptyList(),
    val studioAppearanceHistory:Boolean=false,
    val studioDetailContinuity:Boolean=false,
    val studioGeneratedClosure:Boolean=false,
    val studioScreenComposition:Boolean=false,
    val themeSelections:Map<String,NexusArtworkPlan.ThemeSelection> = emptyMap()
) {
    fun json():JSONObject=JSONObject().put("project",project).put("sequence",sequence).put("name",name)
        .put("parent",parent).put("fps",fps).put("seed",seed).put("shots",JSONArray(shots.map{it.json()}))
        .put("knowledge",JSONArray(knowledge)).put("reference",reference?.json()).put("recall",recall).put("reviseOnly",reviseOnly).put("brief",brief)
        .apply{if(cues.isNotEmpty())put("cues",JSONArray(cues.map{it.json()}))}
        .put("repair",repair?.json())
        .apply{if(shotMotion)put("motionClock",MOTION_CLOCK)}
        .put("signedTask",signedTask)
        .apply{if(themeSelections.isNotEmpty())put("themeSelections",NexusSpatialThemeComposition.selectionWire(themeSelections))}
        .apply{if(studioBrief!=null)put("studioBrief",studioBrief);if(studioLoop)put("studioLoop",true);studioSteps?.let{put("studioSteps",it)};studioResolution?.let{put("studioResolution",JSONArray(listOf(it.first,it.second)))};studioRigGuidance?.let{put("studioRigGuidance",it)};if(studioRigTimeline)put("studioRigTimeline","shared-clip-clock/1");if(studioMotionTimeline)put("studioMotionTimeline",FILM_MOTION_CLOCK);if(studioKeyContinuity)put("studioKeyContinuity",KEY_CONTINUITY);if(studioAuthoredMotion)put("studioAuthoredMotion",AUTHORED_SCREEN);if(studioPlateContinuations.isNotEmpty())put("studioPlateContinuations",JSONObject().put("schema",PLATE_CONTINUITY).put("incoming",JSONArray(studioPlateContinuations)));if(studioAppearanceHistory)put("studioAppearanceHistory",NexusAnimationAppearanceHistory.SCHEMA);if(studioDetailContinuity)put("studioDetailContinuity",NexusAnimationDetail.Boundary.SCHEMA);if(studioGeneratedClosure)put("studioGeneratedClosure","learned-opening-closure/1");if(studioScreenComposition)put("studioScreenComposition",NexusScreenMotionComposition.SCHEMA)}
    val mixRate:Int get()=maxOf(48000,cues.maxOfOrNull{it.sound.rate}?:0)
    fun check():Int {
        require(NexusCorpusProtocol.uuid.matches(sequence)&&name.isNotBlank()&&seed.isNotBlank()){"Name the sequence"}
        require(fps in 1..65535&&recall in 0.0..1.0)
        require(shots.isNotEmpty()&&shots.distinctBy{it.id}.size==shots.size)
        require(shots.flatMap{it.surface?.phaseBindings.orEmpty()}.all{it.source.source in knowledge}&&
            (shots.all{it.surface?.phaseBindings.isNullOrEmpty()}||brief==null&&signedTask==null)){"Select the exact Motion Knowledge for each explicitly scheduled pivot action."}
        require(knowledge.all{NexusCorpusProtocol.sha.matches(it)}&&knowledge.distinct().size==knowledge.size)
        require(themeSelections.isEmpty()||studioBrief!=null&&!studioAuthoredMotion)
        if(studioScreenComposition)require(studioBrief!=null&&!studioAuthoredMotion&&!studioRigTimeline&&knowledge.isNotEmpty()&&shots.all{it.surface==null})
        if(studioAppearanceHistory)require(studioBrief!=null&&!studioAuthoredMotion)
        if(studioDetailContinuity)require(studioBrief!=null&&!studioAuthoredMotion&&studioResolution!=null)
        if(studioGeneratedClosure)require(studioLoop&&studioBrief!=null&&!studioAuthoredMotion&&shots.last().frames>=3&&shots.all{it.originalKeys.isEmpty()&&it.keyIn==null&&it.surface==null})
        if(studioPlateContinuations.isNotEmpty()){
            require(studioBrief!=null&&!studioRigTimeline&&!studioAuthoredMotion&&studioPlateContinuations.distinct().size==studioPlateContinuations.size&&
                studioPlateContinuations==shots.drop(1).map{it.id}.filter{it in studioPlateContinuations})
        }
        if(studioMotionTimeline)require(studioBrief!=null&&shotMotion&&!studioRigTimeline)
        if(studioAuthoredMotion){
            require(studioBrief!=null&&studioResolution!=null&&knowledge.isNotEmpty()&&shots.size==1&&shots.single().let{shot->
                shot.surface==null&&shot.layers.isEmpty()&&shot.focus==null&&shot.cameraKeys.isEmpty()&&shot.from==E04Shot.neutral&&shot.to==E04Shot.neutral&&
                    shot.transport==null&&shot.writing==null&&shot.originalKeys.isNotEmpty()&&shot.originalKeys.all{it.original==shot.originalKeys.first().original}&&
                    shot.keyIn==null&&shot.keyOut==null&&shot.drawings.isEmpty()&&shot.frames>=2}&&
                !shotMotion&&!studioMotionTimeline&&!studioRigTimeline&&!studioKeyContinuity&&studioSteps==null&&parent==null&&reference==null&&repair==null&&signedTask==null&&brief==null)
        }
        if(studioKeyContinuity)require(studioBrief!=null)
        if(shotMotion)require(knowledge.isNotEmpty()){"Select Motion before enabling the continuous shot clock"}
        require(listOfNotNull(parent,brief,signedTask).all{NexusCorpusProtocol.sha.matches(it)})
        if(signedTask!=null)require(parent==null&&brief==null&&reviseOnly==null&&repair==null&&studioBrief==null&&!studioLoop&&shots.none{it.originalKeys.isNotEmpty()})
        if(reviseOnly!=null)require(parent!=null&&shots.any{it.id==reviseOnly})
        if(repair!=null){require(reviseOnly!=null);repair.check(shots.single{it.id==reviseOnly}.frames)}
        if(studioSteps!=null)require(studioBrief!=null&&studioSteps>0)
        studioResolution?.let{require(studioBrief!=null&&it.first>0&&it.second>0);Math.multiplyExact(Math.multiplyExact(it.first,it.second),4)}
        studioRigGuidance?.let{require(studioBrief!=null&&NexusCorpusProtocol.sha.matches(it)&&shots.any{shot->shot.surface?.skin!=null||shot.surface?.generalRigClip!=null})}
        if(studioRigTimeline){require(studioBrief!=null&&shots.size>1);val mesh=checkNotNull(shots.first().surface);require(mesh.generalRigClip!=null&&shots.all{it.surface?.let{subject->subject.generalRigClip==mesh.generalRigClip&&subject.sha==mesh.sha}==true})}
        if(studioLoop){require(studioBrief!=null);val opening=shots.first().originalKeys.firstOrNull()
            if(opening!=null)require(shots.last().originalKeys.lastOrNull()?.let{it.frame==shots.last().frames-1&&it.original==opening.original}==true){"A reference-derived loop must finish on its exact opening illustration"}}
        val total=shots.fold(0){n,shot->shot.check();Math.addExact(n,shot.frames)}
        val identities=mutableMapOf<String,E04Artwork>()
        for(shot in shots)for(layer in shot.layers){
            require(identities.getOrPut(layer.id){layer.art}==layer.art){"A shared stage identity points to different artwork"}
        }
        val bodies=mutableMapOf<String,E04Surface>()
        for(shot in shots)shot.surface?.let{mesh->
            require(mesh.motionMap==null||brief==null&&project.isNotBlank()){"A pivot transfer is a private project revision"}
            require(mesh.id !in identities&&bodies.getOrPut(mesh.id){mesh}.sameSource(mesh)){
                "A shared object identity points to different geometry or artwork"
            }
        }
        require(cues.distinctBy{it.id}.size==cues.size)
        val rate=mixRate
        val placements=cues.associate{it.id to it.place(total,fps,rate)}
        var first=0
        for(shot in shots){
            val links=shot.layers.mapNotNull{it.pulse}+listOfNotNull(shot.surface?.skin?.morph?.response)
            for(drive in links){
                val item=requireNotNull(placements[drive.cue]){"Choose an existing cue for this performance"}
                require(drive.overlap(item,first,shot.frames,fps,rate)){"The linked cue is outside this shot. Move the cue or remove the response."}
            }
            first=Math.addExact(first,shot.frames)
        }
        return total
    }
    /** Reordering must not silently make an old continuation refer to a
     * different predecessor. New Director cuts have no implicit edge. */
    fun withEditedShotOrder(next:List<E04Shot>):E04Take{
        val oldEdges=shots.zipWithNext().filter{(_,z)->z.id in studioPlateContinuations}.map{(a,z)->a.id to z.id}.toSet()
        val retained=next.zipWithNext().filter{(a,z)->(a.id to z.id) in oldEdges}.map{(_,z)->z.id}
        return copy(shots=next,studioPlateContinuations=retained)
    }
    fun checkTarget(before:E04Take){
        require(parent==NexusCorpusProtocol.digest(before.json()))
        val target=requireNotNull(reviseOnly)
        require(shots.size==before.shots.size&&check()==before.check()&&seed==before.seed&&
            sequence==before.sequence&&fps==before.fps&&knowledge==before.knowledge&&themeSelections==before.themeSelections&&project==before.project&&
            reference==before.reference&&recall==before.recall&&cues==before.cues&&shotMotion==before.shotMotion&&studioMotionTimeline==before.studioMotionTimeline&&studioKeyContinuity==before.studioKeyContinuity&&studioPlateContinuations==before.studioPlateContinuations&&studioAppearanceHistory==before.studioAppearanceHistory&&studioDetailContinuity==before.studioDetailContinuity&&studioGeneratedClosure==before.studioGeneratedClosure&&studioBrief==before.studioBrief&&studioLoop==before.studioLoop&&studioSteps==before.studioSteps){"Targeted edits must preserve the project clock and dependencies"}
        for((i,shot) in shots.withIndex()){
            val prior=before.shots[i]
            require(if(shot.id==target)prior.id==target&&shot.frames==prior.frames else shot==prior){
                "Only the selected shot can change. Start an unrestricted revision to change timing or another shot."
            }
        }
    }
    companion object {
        const val MOTION_CLOCK="e04.shot/1"
        const val FILM_MOTION_CLOCK="e04.film-motion/1"
        const val PLATE_CONTINUITY="e04.causal-source-plane-cuts/1"
        const val KEY_CONTINUITY="e04.registered-drawing-residual/1"
        const val AUTHORED_SCREEN="asterion.e04-authored-screen-motion/1"
        fun read(doc:JSONObject):E04Take {
            val rows=doc.getJSONArray("shots");val selected=doc.getJSONArray("knowledge")
            val cues=if(doc.has("cues"))doc.getJSONArray("cues") else JSONArray()
            fun value(key:String)=if(doc.has(key))doc.getString(key) else null
            require(!doc.has("motionClock")||doc.get("motionClock")==MOTION_CLOCK)
            require(!doc.has("studioRigTimeline")||doc.get("studioRigTimeline")=="shared-clip-clock/1")
            require(!doc.has("studioMotionTimeline")||doc.get("studioMotionTimeline")==FILM_MOTION_CLOCK)
            require(!doc.has("studioKeyContinuity")||doc.get("studioKeyContinuity")==KEY_CONTINUITY)
            require(!doc.has("studioAuthoredMotion")||doc.get("studioAuthoredMotion")==AUTHORED_SCREEN)
            require(!doc.has("studioAppearanceHistory")||doc.getString("studioAppearanceHistory")==NexusAnimationAppearanceHistory.SCHEMA)
            require(!doc.has("studioDetailContinuity")||doc.getString("studioDetailContinuity")==NexusAnimationDetail.Boundary.SCHEMA)
            require(!doc.has("studioScreenComposition")||doc.getString("studioScreenComposition")==NexusScreenMotionComposition.SCHEMA)
            require(!doc.has("studioGeneratedClosure")||doc.getString("studioGeneratedClosure")=="learned-opening-closure/1")
            val continuity=doc.optJSONObject("studioPlateContinuations")?.let{wire->
                require(wire.getString("schema")==PLATE_CONTINUITY&&wire.keys().asSequence().toSet()==setOf("schema","incoming"))
                val rows=wire.getJSONArray("incoming");require(rows.length()>0);List(rows.length()){rows.getString(it)}
            }?:emptyList()
            require(!doc.has("studioPlateContinuations")||continuity.isNotEmpty())
            return E04Take(doc.getString("project"),doc.getString("sequence"),doc.getString("name"),
                value("parent"),doc.getInt("fps"),doc.getString("seed"),List(rows.length()){E04Shot.read(rows.getJSONObject(it))},
                List(selected.length()){selected.getString(it)},doc.optJSONObject("reference")?.let{E04Artwork.read(it)},doc.getDouble("recall"),value("reviseOnly"),value("brief"),
                List(cues.length()){E04Cue.read(cues.getJSONObject(it))},doc.optJSONObject("repair")?.let{E04Repair.read(it)},
                doc.has("motionClock"),value("signedTask"),value("studioBrief"),doc.optBoolean("studioLoop",false),if(doc.has("studioSteps"))doc.getInt("studioSteps")else null,doc.optJSONArray("studioResolution")?.let{require(it.length()==2);it.getInt(0) to it.getInt(1)},value("studioRigGuidance"),doc.has("studioRigTimeline"),doc.has("studioMotionTimeline"),doc.has("studioKeyContinuity"),doc.has("studioAuthoredMotion"),continuity,doc.has("studioAppearanceHistory"),doc.has("studioDetailContinuity"),doc.has("studioGeneratedClosure"),doc.has("studioScreenComposition"),NexusSpatialThemeComposition.selections(doc.optJSONObject("themeSelections"))).also{it.check()}
        }
    }
}

/** Immutable plan snapshots: a cancelled take can be reopened exactly,
 * independently of later edits, without replacing an earlier result. */
internal object NexusAnimationTakes {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.e04-sequence/1"
    fun directory(parent:File,key:String):File {
        require(key.matches(Regex("[a-z0-9-]+")))
        return File(parent,key).also{
            require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
        }
    }
    fun base(c:Context,pin:NexusPrivateReviewSource.Binding):File{
        require(pin.kind=="integrated"&&pin.profile=="E04"&&p.sha.matches(pin.sha))
        return directory(directory(c.noBackupFilesDir.canonicalFile,"nexus-animation"),pin.sha)
    }
    /** A repeated plate can be a whole learned window. Compare against
     * the authoritative bytes without allocating a second window. */
    internal fun requireSame(file:File,bytes:ByteArray){
        val conflict="A different immutable record already occupies this address"
        require(file.canonicalFile==file&&file.isFile&&file.length()==bytes.size.toLong()){conflict}
        file.inputStream().use{input->
            val scratch=ByteArray(minOf(bytes.size,65536))
            var start=0
            while(start<bytes.size){
                val count=input.read(scratch,0,minOf(scratch.size,bytes.size-start))
                require(count>0){conflict}
                for(i in 0 until count)require(scratch[i]==bytes[start+i]){conflict}
                start+=count
            }
            require(input.read()==-1){conflict}
        }
    }

    /** Every E04 writer of private plans, plates and movies shares this
     * commit point. Prefer a no-clobber link. On filesystems denying hard
     * links, move a synced stage on the same volume without replacement.
     * Never copy into a visible destination or accept a different inode. */
    @Synchronized internal fun publishStage(stage:File,file:File,existing:()->Unit){
        val dir=checkNotNull(file.parentFile)
        require(stage.canonicalFile==stage&&stage.isFile&&stage!=file&&file.canonicalFile==file)
        val source=Os.stat(stage.path)
        require(source.st_nlink.toLong()==1L&&source.st_dev==Os.stat(dir.path).st_dev)
        val installed=if(Files.exists(file.toPath(),NOFOLLOW_LINKS))false else try{
            Os.link(stage.path,file.path)
            true
        }catch(e:ErrnoException){
            when(e.errno){
                OsConstants.EEXIST->false
                OsConstants.EPERM,OsConstants.EOPNOTSUPP,OsConstants.ENOSYS->try{
                    Files.move(stage.toPath(),file.toPath())
                    true
                }catch(_:FileAlreadyExistsException){false}
                else->throw e
            }
        }
        require(file.canonicalFile==file&&file.isFile)
        if(installed){
            val saved=Os.stat(file.path)
            require(saved.st_dev==source.st_dev&&saved.st_ino==source.st_ino&&saved.st_size==source.st_size)
        }else existing()
        val fd=Os.open(dir.path,OsConstants.O_RDONLY,0)
        try{Os.fsync(fd)}finally{Os.close(fd)}
    }
    fun write(file:File,bytes:ByteArray){
        require(file.canonicalFile==file)
        if(file.exists()){requireSame(file,bytes);return}
        val dir=checkNotNull(file.parentFile)
        require(NexusPhoneBudget.spendable(dir)>=bytes.size){"Private storage reserve reached"}
        val stage=File.createTempFile("take-",null,dir)
        try{
            stage.outputStream().use{it.write(bytes);it.fd.sync()}
            publishStage(stage,file){requireSame(file,bytes)}
        }finally{stage.delete()}
    }
    fun save(base:File,take:E04Take):String {
        take.check()
        val key=p.digest(take.json())
        if(take.parent!=null){
            val before=read(base,take.parent)
            if(take.reviseOnly!=null)take.checkTarget(before)
            require(before.project==take.project&&before.sequence==take.sequence){"The earlier revision belongs to another project"}
        }
        val payload=p.utf8(p.canonical(take.json()))
        require(payload.size<=metadataBudget()){"The editable shot list exceeds available memory"}
        write(File(directory(base,"plans"),key),payload)
        return key
    }
    private fun metadataBudget()=minOf(Runtime.getRuntime().maxMemory()/48,Int.MAX_VALUE.toLong())
    fun read(base:File,key:String):E04Take {
        require(p.sha.matches(key))
        val f=File(directory(base,"plans"),key)
        require(f.isFile&&f.canonicalFile==f&&f.length() in 1..metadataBudget())
        val raw=f.readText()
        require(p.digest(raw)==key){"Animation project changed"}
        return E04Take.read(JSONObject(raw)).also{require(p.digest(it.json())==key)}
    }
    data class Cursor(val modified:Long,val key:String)
    data class Saved(val key:String,val name:String,val ready:Boolean,val cursor:Cursor)
    data class History(val rows:List<Saved>,val more:Boolean,val damaged:Int)
    fun published(base:File,key:String):Boolean{
        require(p.sha.matches(key))
        val marker=File(base,"published/"+key)
        if(!marker.exists())return false
        require(marker.canonicalFile==marker&&marker.isFile&&marker.length()==36L&&
            marker.readText()==UUID.nameUUIDFromBytes(p.utf8("E04/"+base.name+"/"+key)).toString()){
            "The Animation publication locator changed. Keep this plan and save a new revision."
        }
        return true
    }

    /** A locator alone is not playable media. Join only the selected
     * receipt here; playback and export still verify the actual pixels.
     * A missing capture must not look like permission to render over it. */
    enum class State { PLAN, FINISHING, RETAINED, UNAVAILABLE;
        val locked get()=this==RETAINED||this==UNAVAILABLE
    }
    fun state(c:Context,pin:NexusPrivateReviewSource.Binding,base:File,key:String):State{
        val completed=try{published(base,key)}catch(_:Exception){return State.UNAVAILABLE}
        if(!completed)return if(NexusAnimationPublication.pending(base,key))State.FINISHING else State.PLAN
        return try{
            NexusIntegratedResults.sequence(c,pin,key)
            State.RETAINED
        }catch(_:Exception){State.UNAVAILABLE}
    }
    /** Page by (mtime, content identity), independent of directory iteration
     * order. Keep only the best visible page plus one overflow row. A failed
     * plan is never deleted or presented as a fresh empty history. */
    fun history(base:File,project:String,after:Cursor?,check:()->Unit):History{
        val limit=12
        val order=compareByDescending<Cursor>{it.modified}.thenByDescending{it.key}
        val page=java.util.TreeMap<Cursor,Saved>(order)
        var damaged=0
        java.nio.file.Files.newDirectoryStream(directory(base,"plans").toPath()).use{entries->
            for(entry in entries){
                check()
                val f=entry.toFile();val key=f.name
                if(!p.sha.matches(key))continue
                try{
                    require(f.canonicalFile==f&&f.isFile)
                    val at=Cursor(f.lastModified(),key)
                    if(after!=null&&order.compare(at,after)<=0)continue
                    if(page.size>limit&&order.compare(at,page.lastKey())>0)continue
                    val source=read(base,key)
                    if(source.project!=project)continue
                    val available=try{published(base,key)}catch(_:Exception){damaged++;false}
                    page[at]=Saved(key,source.name.take(96),available,at)
                    if(page.size>limit+1)page.pollLastEntry()
                }catch(_:Exception){damaged++}
            }
        }
        return History(page.values.take(limit),page.size>limit,damaged)
    }

}

internal class NexusAnimationResult(val take:E04Take,val saved:NexusIntegratedResults.Saved,val file:File,val record:JSONObject){
    private val grid=record.getJSONObject("layout")
    val codec=NexusAnimationFrames(grid.getInt("width"),grid.getInt("height"),take.check(),take.fps)
    val digest=NexusAnimationSequence.unpack(record.getString("orderedRgbaSha256"),32)
    init{require(codec.stride.toLong()*16<Runtime.getRuntime().maxMemory()){"Reopen needs more frame memory"}}
}
