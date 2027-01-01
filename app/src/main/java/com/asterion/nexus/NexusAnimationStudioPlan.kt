package com.asterion.nexus

import org.json.JSONObject
import java.util.UUID

/** Ordinary production compiles the owner's text and ordered original
 * illustrations into a retained shot clock. Exact authored text is kept
 * independently of the bounded per-shot directions. This is a timeline
 * compiler; native learned scene construction remains in E04. */
internal object NexusAnimationStudioPlan {
    enum class Mode(val label:String){PLANNED("Planned animation"),REFERENCE("Animate an illustration"),RIG("Render with a 3D model")}
    enum class Format(val label:String){VIDEO("Video"),APNG("Animated image (APNG)")}
    private val p=NexusCorpusProtocol
    private val paragraph=Regex("\\r?\\n\\s*\\r?\\n|(?m)\\r?\\n(?=\\s*(?:Shot|Scene|Cut)\\s+\\d+\\s*[:.—-])",RegexOption.IGNORE_CASE)
    /** Each selected reference is assigned an actual source time. This is
     * ordered visual conditioning, not a claim that arbitrary unlabelled
     * images have been semantically aligned. */
    internal fun referenceKeys(images:List<E04Original>,frames:Int,loop:Boolean):List<E04OriginalKey>{
        if(images.isEmpty())return emptyList();require(frames>0)
        val sequence=if(loop)images+images.first() else images
        require(sequence.size<=frames){"The selected illustrations need at least one frame each; increase the duration"}
        return sequence.mapIndexed{i,image->E04OriginalKey(if(sequence.size==1)0 else
            (i.toLong()*(frames-1)/(sequence.size-1)).toInt(),image)}
    }
    internal fun allocate(total:Int,minimum:List<Int>,weights:List<Int>):List<Int>{
        require(minimum.size==weights.size&&minimum.isNotEmpty()&&minimum.all{it>0}&&weights.all{it>0})
        val need=minimum.fold(0L){n,i->Math.addExact(n,i.toLong())};require(need<=total)
        val sum=weights.fold(0L){n,i->Math.addExact(n,i.toLong())};val left=total-need;var weight=0L;var distributed=0L
        return minimum.indices.map{i->weight+=weights[i];val target=Math.multiplyExact(left,weight)/sum;val n=target-distributed;distributed=target;Math.toIntExact(minimum[i]+n)}
            .also{require(it.sumOf(Int::toLong)==total.toLong())}
    }
    /** Split the exact authored UTF-8 plan at sentence/word boundaries
     * only where the actual selected context cannot carry it whole. No
     * truncation, lost sections or user-written technical shot JSON. */
    internal fun sections(text:String,bytes:Int):List<String>{
        require(bytes>0)
        val result=ArrayList<String>()
        for(paragraphText in text.split(paragraph).filter{it.isNotBlank()}){
            var from=0
            while(from<paragraphText.length){
                var end=from;var used=0;var boundary=from;var sentence=from
                while(end<paragraphText.length){
                    val code=paragraphText.codePointAt(end);val n=Character.charCount(code)
                    val cost=String(Character.toChars(code)).toByteArray(Charsets.UTF_8).size
                    if(used+cost>bytes)break
                    used+=cost;end+=n
                    if(Character.isWhitespace(code))boundary=end
                    if(code in listOf('.'.code,'!'.code,'?'.code,'。'.code,'！'.code,'？'.code))sentence=end
                }
                require(end>from){"The actual Animation context cannot represent this character"}
                if(end<paragraphText.length){
                    val half=from+(end-from)/2
                    end=when{sentence>half->sentence;boundary>half->boundary;else->end}
                }
                val chunk=paragraphText.substring(from,end).trim()
                if(chunk.isNotEmpty())result.add(chunk)
                from=end
            }
        }
        return result
    }
    /** Context windows are not cuts. A physical shot may have many textual
     * directions, each covering part of one uninterrupted presentation clock.
     * At least two opening samples make the following known-frame evidence
     * possible; later directions may occupy a single actual frame. */
    internal data class Direction(val text:String,val first:Int,val end:Int)
    internal fun directionMinimum(text:String,bytes:Int):Int {
        val n=sections(text,bytes).size;require(n>0);return if(n==1)1 else Math.addExact(n,1)
    }
    internal fun timedDirections(text:String,bytes:Int,frames:Int):List<Direction>{
        val chunks=sections(text,bytes);require(chunks.isNotEmpty())
        val minimum=chunks.indices.map{if(it==0&&chunks.size>1)2 else 1}
        require(frames>=minimum.sum()){"The direction changes need enough actual frames for their motion continuity. Increase the duration."}
        val counts=allocate(frames,minimum,chunks.map{it.codePointCount(0,it.length).coerceAtLeast(1)})
        var first=0;return chunks.mapIndexed{i,chunk->val start=first;first=Math.addExact(first,counts[i]);Direction(chunk,start,first)}
    }
    private data class AuthoredClock(val brief:String,val direction:String,val sections:List<String>,val assigned:List<ArrayList<E04Original>>,val frames:List<Int>,val lastExtra:Boolean)
    private fun authoredClock(mode:Mode,plan:String,knowledge:List<JSONObject>,references:List<E04Original>,total:Int,loop:Boolean,
                              contextCapacity:Int?,splitRig:Boolean,exactRigClock:Boolean):AuthoredClock{
        val labels=knowledge.joinToString("; "){it.optString("title").ifBlank{it.getString("profile")}}
        val authored=plan.trim();val brief=when{
            authored.isNotEmpty()->authored
            mode==Mode.REFERENCE->"Animate the action and character shown in the selected original illustration${if(references.size>1)"s" else ""}."
            mode==Mode.RIG->"Animate the selected 3D model using the selected references and Knowledge."
            else->if(knowledge.isEmpty())"Develop a new original animated scene with coherent motion, progression and spatial continuity." else "Develop an original animated scene using the selected reusable Knowledge."
        }
        val fullDirection=if(labels.isBlank())"" else " Selected Knowledge: $labels."
        val cap=contextCapacity?.let{it-2}
        val direction=if(cap==null||fullDirection.toByteArray(Charsets.UTF_8).size<cap/3)fullDirection else ""
        // Preserve the owner's physical cuts. Splitting a long paragraph
        // for the native token capacity must never reset temporal motion.
        val explicitCuts=Regex("(?im)\\r?\\n(?=\\s*(?:Shot|Scene|Cut)\\s+\\d+\\s*[:.—-])")
        val sections=when {
            mode==Mode.PLANNED||mode==Mode.RIG&&splitRig->brief.split(paragraph).map{it.trim()}.filter{it.isNotBlank()}
            mode==Mode.REFERENCE->brief.split(explicitCuts).map{it.trim()}.filter{it.isNotBlank()}
            else->listOf(brief)
        }
        require(sections.isNotEmpty()&&sections.size<=total){"The authored sequence has more shots than available frames"}
        // Preserve the supplied order. For an explicit multi-shot plan, distribute
        // actual reference moments over the shots, and retain every source.
        val assigned=List(sections.size){ArrayList<E04Original>()}
        references.forEachIndexed{i,source->val at=if(sections.size==1||references.size==1)0 else
            (i.toLong()*(sections.size-1)/(references.size-1)).toInt();assigned[at].add(source)}
        if(loop&&references.isNotEmpty()&&sections.size>1&&assigned.last().isEmpty())assigned.last().add(references.first())
        val lastExtra=loop&&references.isNotEmpty()&&sections.size>1
        if(lastExtra&&assigned.last().lastOrNull()!=references.first())assigned.last().add(references.first())
        val minimum=assigned.mapIndexed{i,items->maxOf(1,items.size+if(sections.size==1&&loop&&items.isNotEmpty())1 else 0,
            if(lastExtra&&i==sections.lastIndex&&items.size==1)2 else 1,
            if(cap==null)1 else directionMinimum(sections[i]+direction,cap))}
        val minimumClock=minimum.mapIndexed{i,n->when{
            loop&&references.isEmpty()&&mode!=Mode.RIG&&total>=3&&i==sections.lastIndex->maxOf(n,3)
            exactRigClock&&mode==Mode.RIG&&sections.size>1&&i==0->maxOf(n,2)
            else->n
        }}
        val frames=allocate(total,minimumClock,sections.map{it.codePointCount(0,it.length).coerceAtLeast(1)})
        return AuthoredClock(brief,direction,sections,assigned,frames,lastExtra)
    }
    /** Exact physical shot intervals, followed by the same native text
     * windows used by ordinary full-rig production. No independent
     * guide allocation based on paragraph length. */
    internal fun rigDirections(plan:String,knowledge:List<JSONObject>,references:List<E04Original>,targetFrames:Int,loop:Boolean,
                               contextCapacity:Int,splitRig:Boolean):List<Direction>{
        val clock=authoredClock(Mode.RIG,plan,knowledge,references,targetFrames,loop,contextCapacity,splitRig,true)
        val out=ArrayList<Direction>();var start=0
        for((i,section)in clock.sections.withIndex()){
            val n=clock.frames[i]
            for(direction in timedDirections(section+clock.direction,contextCapacity-2,n))out.add(Direction(direction.text,Math.addExact(start,direction.first),Math.addExact(start,direction.end)))
            start=Math.addExact(start,n)
        }
        require(start==targetFrames);return out
    }
    /** Map physical target boundaries once into actual observed guide
     * samples, reserving one sample for each exact direction and two for
     * the first actual motion observation. Identity rates retain exact
     * target boundaries. The returned clock is part of the guide receipt. */
    internal fun sampledDirections(directions:List<Direction>,targetFrames:Int,guideFrames:Int):List<Direction>{
        require(directions.isNotEmpty()&&directions.first().first==0&&directions.last().end==targetFrames)
        require(guideFrames>=maxOf(2,directions.size+1)){"The authored motion changes need more actual guide samples; increase the duration."}
        var start=0
        return directions.mapIndexed{i,direction->
            require(i==0||directions[i-1].end==direction.first)
            val scaled=(direction.end.toLong()*guideFrames+targetFrames/2)/targetFrames
            val end=if(i==directions.lastIndex)guideFrames else scaled.toInt().coerceIn(start+if(i==0)2 else 1,guideFrames-(directions.size-i-1))
            Direction(direction.text,start,end).also{start=end}
        }
    }
    // A planned paragraph or explicit Shot preserves its authored scene
    // context unless it actually supplies a different original or declares
    // a Scene/Cut transition. No semantic equivalence is inferred from pixels.
    private val independentScene=Regex("(?i)^(?:(?:[\\p{L}]+\\s+)?scene(?:\\s+\\d+)?|cut(?:\\s+\\d+)?)\\s*[:.—-]")
    internal fun plateContinuations(shots:List<E04Shot>):List<String> = shots.drop(1).filter{shot->
        shot.surface==null&&shot.originalKeys.isEmpty()&&shot.keyIn==null&&
            !independentScene.containsMatchIn(shot.instruction.trimStart())
    }.map{it.id}
    internal fun directScreen(mode:Mode,plan:String,knowledge:List<JSONObject>,references:List<E04Original>,steps:Int?)=
        mode==Mode.REFERENCE&&references.size==1&&knowledge.isNotEmpty()&&knowledge.all(NexusResponsiveMotion::accepts)&&plan.isBlank()&&steps==null
    private fun soundMatch(clock:JSONObject,sounds:List<E04Sound>)=sounds.count{it==E04Sound.read(clock.getJSONObject("sound"))}==1
    internal fun audioStart(sound:E04Sound,desired:Int,frames:Int,fps:Int,rate:Int):Int {
        val room=E04Cue.tick(frames,fps,rate)-E04Cue.tick(sound.samples,sound.rate,rate)
        require(room>=0){"A selected sound is longer than the entire picture clock; extend the film or choose a compatible source."}
        return minOf(desired,frames-1,Math.toIntExact(minOf(frames.toLong()-1,Math.multiplyExact(room,fps.toLong())/rate)))
    }
    fun build(project:String?,mode:Mode,plan:String,knowledge:List<JSONObject>,references:List<E04Original>,seconds:Int,fps:Int,loop:Boolean,
              sounds:List<E04Sound> = emptyList(),surface:E04Surface?=null,contextCapacity:Int?=null,steps:Int?=null,resolution:Pair<Int,Int>?=null,rigGuidance:String?=null,automaticTransport:Boolean=false,rigAuthoredClock:Boolean=false,authoredDialogueClock:JSONObject?=null,exactFiniteRigFrames:Int?=null,ordinaryFrames:Int?=null,themeSelections:Map<String,NexusArtworkPlan.ThemeSelection> = emptyMap()):E04Take{
        require(seconds>0&&fps in 1..65535)
        require(ordinaryFrames==null||exactFiniteRigFrames==null&&authoredDialogueClock==null)
        val total=if(exactFiniteRigFrames!=null){
            require(authoredDialogueClock==null&&mode==Mode.RIG&&surface?.generalRigClip!=null&&!loop&&references.isEmpty()&&sounds.isEmpty()&&
                knowledge.size==1&&knowledge.single().optBoolean("observedFiniteRigMotion")&&exactFiniteRigFrames>=2&&
                seconds==Math.toIntExact((exactFiniteRigFrames.toLong()+fps-1)/fps))
            exactFiniteRigFrames
        }else if(authoredDialogueClock==null)NexusSpatialOutput.checkedFrames(seconds,fps,ordinaryFrames)else{
            val clock=authoredDialogueClock
            require(mode==Mode.PLANNED&&!loop&&surface==null&&project==clock.getString("project")&&
                plan==NexusOriginalAnimationDialogue.direction(clock)&&soundMatch(clock,sounds)&&seconds==NexusOriginalAnimationDialogue.seconds(clock,fps))
            NexusOriginalAnimationDialogue.frames(clock,fps)
        }
        val exact=knowledge.map{it.getString("sha256")};require(exact.all(p.sha::matches)&&exact.distinct().size==exact.size)
        require(knowledge.map{it.getString("namespace")}.distinct().size==knowledge.size)
        require(themeSelections.keys.all{key->knowledge.any{it.optString("profile")=="K03"&&it.getString("namespace")==key}})
        require((mode==Mode.RIG)==(surface!=null));require(mode!=Mode.REFERENCE||references.isNotEmpty()){ "Choose at least one illustration to animate" }
        val authoredMotion=directScreen(mode,plan,knowledge,references,steps)
        // This motion already supplies every actual pose. The owner's full
        // direction remains the take's editable studioBrief, but allocating
        // frames to learned text chunks would change the original action's
        // clock. Render the continuous signed source as one actual shot.
        val clock=if(exactFiniteRigFrames!=null)AuthoredClock(plan,"",listOf("Apply the selected measured local joint motion."),
            listOf(ArrayList<E04Original>()),listOf(total),false)
        else if(authoredDialogueClock==null)authoredClock(mode,plan,knowledge,references,total,loop,if(authoredMotion)null else contextCapacity,mode==Mode.RIG&&surface?.generalRigClip!=null,rigAuthoredClock)else{
            val labels=knowledge.joinToString("; "){it.optString("title").ifBlank{it.getString("profile")}}
            val full=if(labels.isBlank())""else " Selected Knowledge: $labels."
            val cap=contextCapacity?.let{it-2};val direction=if(cap==null||full.toByteArray(Charsets.UTF_8).size<cap/3)full else ""
            val actual=NexusOriginalAnimationDialogue.shots(authoredDialogueClock,fps){instruction->if(cap==null)1 else directionMinimum(instruction+direction,cap)}
            val assigned=List(actual.size){ArrayList<E04Original>()}
            require(references.size<=total){"The selected images need at least one dialogue picture frame each"}
            var shot=0;var boundary=actual.first().frames
            for((i,ref) in references.withIndex()){
                val at=if(references.size==1)0 else (i.toLong()*(total-1)/(references.size-1)).toInt()
                while(at>=boundary){shot++;boundary=Math.addExact(boundary,actual[shot].frames)}
                assigned[shot].add(ref)
            }
            AuthoredClock(plan,direction,actual.map{it.instruction},assigned,actual.map{it.frames},false)
        }
        val brief=clock.brief;val direction=clock.direction;val sections=clock.sections;val assigned=clock.assigned;val frames=clock.frames;val lastExtra=clock.lastExtra
        val shots=sections.mapIndexed{i,section->
            val items=assigned[i]
            val keys=if(lastExtra&&i==sections.lastIndex&&items.size==1){listOf(E04OriginalKey(0,items[0]),E04OriginalKey(frames[i]-1,items[0]))}
                else referenceKeys(items,frames[i],sections.size==1&&loop)
            val guide=if(!authoredMotion&&automaticTransport&&mode!=Mode.RIG&&keys.size>=2&&keys.last().frame==frames[i]-1&&frames[i]>keys.size)
                E04Transport(70) else null
            E04Shot(instruction=section+direction,frames=frames[i],originalKeys=keys,surface=surface,transport=guide)
        }
        // Retained sound is explicitly selected. Place each cue on an actual
        // cut, preserving its samples; an overlong input is a visible timing
        // error rather than silent trimming or fake synchronized audio.
        var start=0;val starts=shots.map{val n=start;start=Math.addExact(start,it.frames);n}
        val mixRate=maxOf(48000,sounds.maxOfOrNull{it.rate}?:0)
        val dialogue=authoredDialogueClock?.let(NexusOriginalAnimationDialogue::cue)
        val other=sounds.filterNot{it==dialogue?.sound}
        val independent=other.mapIndexed{i,sound->
            val cut=starts[if(other.size<=1)0 else (i.toLong()*(starts.size-1)/(other.size-1)).toInt()]
            E04Cue(sound,audioStart(sound,cut,total,fps,mixRate))
        }
        val rawCues=listOfNotNull(dialogue)+independent
        // A normal single cue keeps its real level; overlapping selected
        // sources share headroom instead of clipping the final PCM. The
        // owner can still adjust exact gains in the advanced Director.
        val events=rawCues.flatMap{cue->val start=E04Cue.tick(cue.frame,fps,mixRate);listOf(start to 1,(start+E04Cue.tick(cue.end-cue.start,cue.sound.rate,mixRate)) to -1)}.sortedWith(compareBy({it.first},{it.second}))
        var active=0;var overlap=1;for((_,change)in events){active+=change;overlap=maxOf(overlap,active)}
        val cues=if(dialogue==null||independent.isEmpty())rawCues.map{it.copy(gain=1.0/overlap)}else
            rawCues.map{it.copy(gain=if(it.id==dialogue.id)0.8 else 0.2/independent.size)}
        val take=E04Take(project.orEmpty(),name=when(mode){Mode.PLANNED->"Animated sequence";Mode.REFERENCE->"Animated illustration";Mode.RIG->"Animated 3D model"},
            fps=fps,shots=shots,knowledge=exact,cues=cues,shotMotion=!authoredMotion&&mode!=Mode.RIG&&knowledge.any(NexusMotionPhaseCooperation::hasTrajectory),
            studioBrief=brief,studioLoop=loop,studioSteps=steps,studioResolution=if(authoredMotion)resolution?:references.single().let{it.width to it.height}else resolution,studioRigGuidance=rigGuidance,studioRigTimeline=mode==Mode.RIG&&surface?.generalRigClip!=null&&sections.size>1,
            studioMotionTimeline=!authoredMotion&&mode!=Mode.RIG&&knowledge.any(NexusMotionPhaseCooperation::hasTrajectory),studioKeyContinuity=!authoredMotion,studioAuthoredMotion=authoredMotion,
            studioPlateContinuations=if(!authoredMotion&&mode!=Mode.RIG)plateContinuations(shots)else emptyList(),
            studioAppearanceHistory=!authoredMotion&&mode!=Mode.RIG,studioDetailContinuity=!authoredMotion&&resolution!=null,
            studioGeneratedClosure=loop&&!authoredMotion&&mode!=Mode.RIG&&references.isEmpty()&&total>=3,
            studioScreenComposition=!authoredMotion&&mode!=Mode.RIG&&knowledge.any(NexusResponsiveMotion::accepts),themeSelections=themeSelections)
        require(take.check()==total);return take
    }
}
