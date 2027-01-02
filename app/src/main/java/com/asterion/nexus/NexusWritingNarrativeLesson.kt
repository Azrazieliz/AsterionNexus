package com.asterion.nexus

import org.json.JSONObject

/**
 * Exact source-grounded, self-supervised curriculum over two adjacent
 * presentation windows. Train actual Writer planning/realization/repair
 * components on varied transition tasks rather than one constant lesson
 * per book. These observations concern literal organization, not what a
 * fictional character actually believes or what a human author intended.
 *
 * The native acquisition reconstructs this curriculum before learning.
 * No generated passage or predicted owner preference is used as truth.
 */
internal object NexusWritingNarrativeLesson {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.writing-library-derived-course/2"
    const val BOUNDARY="Source-derived transition and masked span studies v2;"
    const val SCENE_SCHEMA="nexus.writing-library-derived-course/3"
    const val SCENE_BOUNDARY="Source-derived cross-scene retention and masked span studies v3;"
    const val EXPANDED_SCHEMA="nexus.writing-library-derived-course/4"
    const val EXPANDED_BOUNDARY="Source-derived exact full transition spans and masked studies v4;"
    const val EXPANDED_SCENE="nexus.writing-library-derived-course/5"
    const val EXPANDED_SCENE_BOUNDARY="Source-derived exact full cross-scene spans and masked studies v5;"
    const val CONTRAST_SCHEMA="nexus.writing-library-derived-course/6"
    const val CONTRAST_BOUNDARY="Source-derived balanced exact span contrasts and masked studies v6;"
    const val CONTRAST_SCENE="nexus.writing-library-derived-course/7"
    const val CONTRAST_SCENE_BOUNDARY="Source-derived balanced exact cross-scene contrasts and masked studies v7;"
    const val ASSERTION_SCHEMA="nexus.writing-library-derived-course/8"
    const val ASSERTION_BOUNDARY="Source-derived balanced explicit assertion and span contrasts v8;"
    const val ASSERTION_SCENE="nexus.writing-library-derived-course/9"
    const val ASSERTION_SCENE_BOUNDARY="Source-derived balanced explicit assertion and cross-scene contrasts v9;"
    fun asserted(schema:String?)=schema==ASSERTION_SCHEMA||schema==ASSERTION_SCENE
    const val ENTAILMENT_ARGUMENT="Judge the statement using only the explicitly shown observed complete spans."
    fun contrasted(schema:String?)=schema==CONTRAST_SCHEMA||schema==CONTRAST_SCENE||asserted(schema)
    fun contrastBoundary(value:String)=value.startsWith(CONTRAST_BOUNDARY)||value.startsWith(CONTRAST_SCENE_BOUNDARY)||value.startsWith(ASSERTION_BOUNDARY)||value.startsWith(ASSERTION_SCENE_BOUNDARY)
    fun expanded(schema:String?)=schema==EXPANDED_SCHEMA||schema==EXPANDED_SCENE||contrasted(schema)
    fun crossScene(schema:String?)=schema==SCENE_SCHEMA||schema==EXPANDED_SCENE||schema==CONTRAST_SCENE||schema==ASSERTION_SCENE
    fun masked(schema:String?)=schema==SCHEMA||schema==SCENE_SCHEMA||expanded(schema)
    fun boundary(schema:String?)=when(schema){SCHEMA->BOUNDARY;SCENE_SCHEMA->SCENE_BOUNDARY;
        EXPANDED_SCHEMA->EXPANDED_BOUNDARY;EXPANDED_SCENE->EXPANDED_SCENE_BOUNDARY;CONTRAST_SCHEMA->CONTRAST_BOUNDARY;CONTRAST_SCENE->CONTRAST_SCENE_BOUNDARY;ASSERTION_SCHEMA->ASSERTION_BOUNDARY;ASSERTION_SCENE->ASSERTION_SCENE_BOUNDARY;else->null}
    fun maskedBoundary(value:String)=listOf(BOUNDARY,SCENE_BOUNDARY,EXPANDED_BOUNDARY,EXPANDED_SCENE_BOUNDARY,CONTRAST_BOUNDARY,CONTRAST_SCENE_BOUNDARY,ASSERTION_BOUNDARY,ASSERTION_SCENE_BOUNDARY).any{value.startsWith(it)}
    /** A later literal need not immediately follow an earlier observed
     * region. It is not a claim about story time or a causal event. The
     * source projection proves only presentation order. */
    fun earlierScene(rows:List<JSONObject>,index:Int):JSONObject?{
        val current=rows[index];val source=current.getJSONObject("source")
        return rows.take(index).filter{row->
            val old=row.getJSONObject("source")
            old.getString("originalSha256")==source.getString("originalSha256")&&
                old.getString("projectionSha256")==source.getString("projectionSha256")&&
                old.getLong("targetEnd")<source.getLong("prefixStart")&&
                row.getString("second")!=current.getString("first")&&row.getString("second")!=current.getString("second")
        }.minByOrNull{it.getJSONObject("source").getLong("targetStart")}
    }

    // Exact runs separated by a small, shared punctuation/whitespace wire.
    // These are surface fragments, not claims about entities or tokenized
    // meanings. Unsegmented scripts remain eligible without a dictionary.
    private val separators=" .,!?:;()[]{}<>\"'\\/|\t\r\n—–…、。！？：；「」『』（）"
    private fun runs(text:String):List<String>{
        val result=ArrayList<String>();var start=0;var index=0
        while(index<text.length){
            val cp=text.codePointAt(index);val next=index+Character.charCount(cp)
            if(cp<=0xFFFF&&cp.toChar() in separators){
                if(index>start)result.add(text.substring(start,index))
                start=next
            }
            index=next
        }
        if(index>start)result.add(text.substring(start,index))
        return result
    }
    private fun clip(text:String,tail:Boolean=false):String {
        // Fit a cue in the existing 256-byte context, not a document cap.
        var value=text
        while(p.utf8(value).size>16){
            value=if(tail)value.substring(Character.charCount(value.codePointAt(0)))
                else value.substring(0,value.length-Character.charCount(value.codePointBefore(value.length)))
        }
        return value
    }
    private fun common(left:List<String>,right:List<String>)=left.distinct().filter{it in right}
    private fun terminal(text:String):String=when(text.codePointBefore(text.length)){
        '?'.code,0xff1f->"question-mark"
        '!'.code,0xff01->"exclamation-mark"
        '.'.code,0x3002->"period"
        '…'.code->"ellipsis"
        '"'.code,0x201d,0x300d,0x300f->"closing-quote"
        else->"open-fragment"
    }
    private fun form(text:String)=runs(text).size
    /** Selection is by rarity of actually observed transition topology.
     * No invented genre or relevance label. It is only the order in which
     * independent exact source regions are taught. */
    fun family(row:JSONObject):String{
        val a=row.getString("first");val z=row.getString("second")
        val x=runs(a);val y=runs(z)
        val repeated=common(x,y).size
        val ratio=if(y.isEmpty())0 else (4L*repeated/y.distinct().size).toInt()
        return "${terminal(a)}:${terminal(z)}:${form(a).compareTo(form(z))}:$ratio"
    }
    fun information(row:JSONObject):Int{
        val x=runs(row.getString("first"));val y=runs(row.getString("second"))
        // Exact rare overlap and new runs both make a useful contrast;
        // repeated boilerplate contributes no additional diversity.
        return (x+y).distinct().size+2*common(x,y).size
    }
    private fun quote(literal:String):String=buildString{
        append('"')
        for(ch in literal){if(ch=='"'||ch=='\\')append('\\');append(ch)}
        append('"')
    }
    /**
     * Supervise the actual parser's wire prefix and exact scalar-literal
     * correspondence, then stop BEFORE the unknown claim list. Its tokens
     * and target mask are independent of discourse-revision targets.
     * Do not teach empty claims, invented relations, a speaker or modality.
     */
    fun parserPrefix(literal:String):String="{\"clauses\":[{\"span\":{\"start\":0,\"end\":${literal.codePointCount(0,literal.length)},\"text\":${quote(literal)}},\"claims\":"
    private fun damaged(literal:String,prior:String,ordinal:Int,expanded:Boolean):String{
        val n=literal.codePointCount(0,literal.length)
        val middle=literal.offsetByCodePoints(0,n/2)
        val a=literal.substring(0,middle);val b=literal.substring(middle)
        val proposal=when(ordinal%3){
            0->b+a
            1->a+"[gap]"
            else->(if(expanded)prior else clip(prior,true))+b
        }
        return if(proposal!=literal&&proposal.isNotBlank())proposal else "[gap]"+literal
    }

    /** Four role documents. The Narrative record has an additional exact
     * partial-parser target. No literal is copied to another source or
     * normalized in the evidence; only the derived exercises use these cues. */
    internal fun roleRows(row:JSONObject,earlier:JSONObject?,i:Int,expanded:Boolean):List<List<String>>{
        fun cue(value:String,tail:Boolean=false)=if(expanded)value else clip(value,tail)
        val roles=List(4){mutableListOf<String>()}
            val a=row.getString("first");val z=row.getString("second")
            if(earlier!=null){
                // The exact earlier state is present among competing later
                // states. This is a determinate cross-scene retrieval and
                // repair task, not guessing a missing author sentence.
                val old=earlier.getString("second")
                val lead="Earlier [$old]; later [$a] [$z]. Recover the earlier complete span."
                val priorCue=cue(old);val laterCue=cue(a)
                val plan="Select earlier [$priorCue], not later [$laterCue]."
                val revised="Restore earlier span ending [${cue(old,true)}]; retain later [${cue(z,true)}] separately."
                val premise=if(i%3==2)"Observed complete earlier span [$old]; later spans unspecified."
                    else "Observed complete earlier span [$old], later span [$a]; other complete spans are unspecified."
                val (statement,label)=when(i%3){
                    0->"Complete span [$old] precedes complete span [$a]." to "entailed"
                    1->"Complete span [$a] precedes complete span [$old]." to "contradicted"
                    else->"Complete span [$old] precedes complete span [$a]." to "unknown"
                }
                roles[0].addAll(listOf(lead,old))
                roles[1].addAll(listOf(lead,plan,revised,parserPrefix(old)))
                roles[2].addAll(listOf(premise,statement,label))
                roles[3].addAll(listOf("Earlier [$a]",old,"Earlier [$old]; later [$a] [$z]."))
                return roles
            }
            val x=runs(a);val y=runs(z);val repeated=common(x,y)
            val repeatCue=repeated.maxByOrNull{p.utf8(it).size}?.let{cue(it)}?:""
            val first=cue(y.firstOrNull()?:z);val last=cue(y.lastOrNull()?:z,true)
            val previous=cue(x.lastOrNull()?:a,true)
            val nextNew=y.firstOrNull{it !in x}?.let{cue(it)}?:""
            val overlap=if(repeated.isEmpty())"no exact shared runs" else "repeat [$repeatCue]"
            val lead="Continue from [$a]. Plan the next presentation."
            // Extractive plans learn variable transition structures, not a
            // constant response or a human-asserted plot summary.
            val plan="Transition [$previous] to [$first]; $overlap; ending ${terminal(z)}."
            val revised="Next [$first] toward [$last]; shared ${repeated.size}; new ${y.distinct().count{it !in x}} [$nextNew]; ${z.codePointCount(0,z.length)} scalars; ${terminal(z)}."
            // The same query template is used for all three labels. Its
            // truth changes with the actual shown order, or with an omitted
            // premise, not with a label-associated fixed phrase.
            val withheld=i%3==2
            val premise=if(withheld)"Observed complete span [$a]; other complete spans and their locations are unspecified."
                else "Observed complete earlier span [$a], later span [$z]; other complete spans are unspecified."
            val (statement,label)=when(i%3){
                0->"Complete span [$a] precedes complete span [$z]." to "entailed"
                1->"Complete span [$z] precedes complete span [$a]." to "contradicted"
                else->"Complete span [$a] precedes complete span [$z]." to "unknown"
            }
            roles[0].addAll(listOf(lead,z))
            roles[1].addAll(listOf(lead,plan,revised,parserPrefix(z)))
            roles[2].addAll(listOf(premise,statement,label))
            roles[3].addAll(listOf(damaged(z,a,i,expanded),z,"[$a] then [$z]"))
        return roles
    }
    /** A whole contrast group shares exact premise, creative role record
     * and judge argument. The only class-varying input is its actual claim.
     * A third complete observed span, when available, is withheld from the
     * shown pair, so an unknown claim has the same relational wording as a
     * supported or reversed comparison. No source-derived plan can reveal
     * the withheld span to the judge. */
    internal fun contrastRoleRows(row:JSONObject,earlier:JSONObject?,third:String?,i:Int,label:Int):List<List<String>>{
        val a=earlier?.getString("second")?:row.getString("first")
        val z=if(earlier!=null)row.getString("first") else row.getString("second")
        val base=roleRows(row,earlier,i,expanded=true).toMutableList()
        val premise="Observed complete earlier span [$a], later span [$z]; other complete spans are unspecified."
        val statement=when(label){
            0->"Complete span [$a] precedes complete span [$z]."
            1->"Complete span [$z] precedes complete span [$a]."
            else->if(third!=null&&third!=a&&third!=z)"Complete span [$a] precedes complete span [$third]."
                else "Complete span [$z] precedes a later occurrence of complete span [$a]."
        }
        base[2]=listOf(premise,statement,listOf("entailed","contradicted","unknown")[label])
        return base
    }
    fun documents(rows:List<JSONObject>,crossScene:Boolean=false,expanded:Boolean=false,contrast:Boolean=false,asserted:Boolean=false):List<String>{
        val roles=List(4){mutableListOf<String>()}
        if(contrast){
            val propositions=if(asserted)NexusWritingAssertionLesson.groups(rows,crossScene).also{require(it.isNotEmpty())}else emptyMap()
            for(round in 0..2)rows.forEachIndexed{i,row->
                val earlier=if(crossScene)earlierScene(rows,i)else null
                val a=earlier?.getString("second")?:row.getString("first");val z=if(earlier!=null)row.getString("first") else row.getString("second")
                val third=rows.asSequence().map{it.getString("second")}.firstOrNull{it!=a&&it!=z}
                val label=(round+i)%3
                contrastRoleRows(row,earlier,third,i,label).forEachIndexed{role,fields->
                    roles[role].addAll(if(role==2)propositions[i]?.fields(label)?:fields else fields)}
            }
        }else rows.forEachIndexed{i,row->
            val earlier=if(crossScene)earlierScene(rows,i)else null
            roleRows(row,earlier,i,expanded).forEachIndexed{role,fields->roles[role].addAll(fields)}
        }
        require(roles.flatten().all{it.isNotBlank()&&(expanded||p.utf8(it).size<=254)})
        return roles.map{it.joinToString("\n")}
    }
}
