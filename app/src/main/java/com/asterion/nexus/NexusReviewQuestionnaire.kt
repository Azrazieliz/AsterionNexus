package com.asterion.nexus

/** Presentation-only lowering to the single existing sealed case parser.
 * Explicit evidence is compulsory; in particular no selected file, model
 * response, label suggestion or absent field may manufacture a target. */
internal class NexusReviewQuestionnaire(val profile:String,val edition:Boolean){
    data class Field(val key:String,val title:String,val options:List<String> = emptyList(),
                     val multiline:Boolean=false,val file:Boolean=false)
    private val relation=listOf("entailed","contradicted","unknown")
    val variants:List<String> =when(profile){
        "E01","E02"->if(edition)listOf("Create","Protect a rectangle")else listOf("Image")
        "E03"->if(edition)listOf("Geometry",NexusGeometryReview.TEXTURED)else listOf("Geometry")
        "E04"->if(edition)listOf("Window","Moving camera","Cuts",NexusAnimationReview.PAIR)else listOf("Total travel","Frame path")
        "E05"->if(edition)NexusSoundReview.variants else listOf("Sound")
        "E06"->if(edition)NexusVoiceReview.variants else listOf("Speech","Singing")
        "E07"->if(edition)listOf("Ordered report","Selected revision",NexusWritingConsequences.VARIANT,NexusWritingContinuity.VARIANT)else listOf("Statement")
        "E08"->if(edition)listOf("Known appearance","Unknown appearance","Several subjects","Known among unknowns","No subjects")+NexusIdentificationReview.noRosterModes.keys else listOf("Rectangle","Mask","Absent")
        "E09"->if(edition)listOf("Retained composition","Unfamiliar composition",NexusCreatorReview.PROPOSAL_MODE)else listOf("Knowledge facts")
        else->error("No independent case editor")
    }
    fun shotCount(mode:String,data:Map<String,String>)=if(mode=="Cuts")
        data["brief"].orEmpty().lineSequence().count{it.isNotBlank()}.coerceAtLeast(2)else 1
    fun fields(mode:String,data:Map<String,String>,shot:Int?=null):List<Field> = buildList{
        require(mode in variants)
        fun text(key:String,label:String,lines:Boolean=false){add(Field(key,label,multiline=lines))}
        fun choice(key:String,label:String,choices:List<String>){add(Field(key,label,choices))}
        fun media(key:String,title:String){add(Field(key,title,file=true))}
        text("family","Independent source family")
        if(edition)text("request","Original user request")
        if(edition||profile!="E07")text("brief",when{
            profile=="E08"&&!edition->"Item to locate"
            profile=="E06"->"Expected words"
            profile=="E07"->"Expected opening brief"
            edition&&profile=="E04"&&mode=="Cuts"->"Expected directions · one per shot"
            edition->"Expected resolved instruction"
            else->"Instruction"
        },edition&&profile=="E04"&&mode=="Cuts")
        when(profile){
            "E01","E02"->{
                if(edition){
                    text("width","Pixel width");text("height","Pixel height")
                    if(mode=="Protect a rectangle"){
                        media("before","Original before editing")
                        text("region","Region name")
                        for(k in listOf("left","top","right","bottom"))text(k,k+" · pixels"+if(k=="right"||k=="bottom")" (exclusive)" else "")
                    }
                }
                media("after",if(mode=="Protect a rectangle")"Independent corrected image" else "Reference image")
            }
            "E03"->{
                text("construction","Construction request")
                if(edition){
                    text("referenceJoint","Moving joint in the independent GLB")
                    text("producedJoint","Corresponding expected joint · e.g. pivot-1")
                    choice("axis","World axis",NexusGeometryReview.axes)
                    text("degrees","Turn each way · degrees")
                    text("cells","Samples per longest side · at least 64")
                    media("after",if(mode==NexusGeometryReview.TEXTURED)"Independent skinned GLB with embedded base-color texture" else "Independent skinned GLB")
                }else for(k in listOf("width","height","depth"))text(k,"Measured "+k)
            }
            "E04"->{
                text("fps","Frames per second")
                if(!edition){
                    if(mode=="Frame path")text("path","Cumulative x y offsets · one pair per transition",true)
                    else{text("dx","Total x · fraction of width");text("dy","Total y · fraction of height")}
                }else{
                    if(mode==NexusAnimationReview.PAIR){
                        text("frames","Frames in this interval · one shot, neutral camera")
                    }else if(mode!="Window"){
                        val count=shotCount(mode,data)
                        for(i in if(shot==null)1..count else shot..shot){
                            text("frames"+i,"Shot "+i+" · frames")
                            choice("motion"+i,"Interpolation",listOf("linear","ease"))
                            val controls="eye X Y, distance, aim X Y, roll, vertical FOV"
                            text("start"+i,"Start · "+controls)
                            text("end"+i,"End · "+controls)
                        }
                    }
                    media("after","Independent APNG sequence")
                    if(mode==NexusAnimationReview.PAIR)choice("disclosure",
                        "Only the first and final drawings go to both Animation editions. Every other frame stays private to the evaluator.",
                        listOf(NexusAnimationReview.PUBLIC))
                }
            }
            "E05"->{
                val arranged=edition&&mode!="Window"
                text("score",if(arranged)"One section per line · separate alternatives with |" else "Score",arranged)
                if(arranged){text("bpm","Tempo · BPM");text("beats","Beats per bar");text("bars","Bars per section")}
                media("after","Reference WAV · 16 kHz stereo PCM16")
            }
            "E06"->{
                if(!mode.endsWith("Automatic speech",true))text("supply","Supplied phone IDs · separated by spaces")
                if(mode.endsWith("Singing",true)){
                    text("pitch","Note frequencies in Hz · in order")
                    text("samples","Note durations in samples · in order")
                }
                if(edition){
                    text("expected","Independently transcribed phone IDs")
                    text("foil","Contrasting words · same context, different meaning")
                    text("alternate","Contrasting phone IDs · one changed sound")
                    text("start","Wanted sound · start frame")
                    text("end","Wanted sound · end frame, excluded")
                    text("foilStart","Contrasting sound · start frame")
                    text("foilEnd","Contrasting sound · end frame, excluded")
                    if(mode.startsWith("Joined ")||mode.startsWith("Paused ")){
                        text("wordBreak","First phrase · number of words, separated by spaces")
                        text("phoneBreak","First phrase · number of transcribed phones")
                        if(mode.startsWith("Paused "))text("pause","Exact silent pause · 1–5000 milliseconds")
                        text("positiveEnd","First phrase end · wanted WAV, excluding the pause")
                        text("negativeEnd","First phrase end · contrasting WAV, excluding the pause")
                    }
                    media("rival","Contrasting WAV · stereo PCM16")
                }
                media("after",if(edition)"Wanted WAV · stereo PCM16" else "Reference WAV · 8 kHz stereo PCM16")
            }
            "E07"->{
                if(edition){
                    text("directions","Continuations · one per line, including conclusion",true)
                    text("events","Private ordered event names · one per section",true)
                    if(mode==NexusWritingContinuity.VARIANT)
                        text("recall","Private exact phrase from the third-to-last section · recall it only in the conclusion")
                    if(mode==NexusWritingConsequences.VARIANT){
                        text("initialFacts","Original consequences · one subject = value per later section",true)
                        text("updatedFacts","Changed consequences · same subjects, in the same order",true)
                        text("keptClauses","Unchanged exact phrase · one per later section",true)
                    }
                    if(mode=="Selected revision"||mode==NexusWritingConsequences.VARIANT){
                        text("section","Section to revise · first is 1")
                        text("change","Revision instruction")
                        text("added","Private inserted event")
                        text("keep","Private protected wording")
                    }
                }
                text("premise","Independent premise")
                text("argument","Plan")
                text("statement","Statement to evaluate")
                choice("label","Independent relation",relation)
            }
            "E08"->{
                if(edition){
                    if(mode=="Known appearance")text("identity","Independent Character ID")
                    if(mode=="Known among unknowns")text("identity","Only known Character ID · all other subjects outside the roster")
                    media("after","Original image")
                    if(mode=="No subjects"||NexusIdentificationReview.noRosterModes[mode]==NexusIdentificationReview.blank)
                        choice("negative","Independent review of the entire frame",listOf("No visible subjects"))
                    else text("instances","Visible grid · 0 background, 1–9 or A–Z per subject, one row per line",true)
                }else{
                if(mode=="Rectangle")for(k in listOf("left","top","right","bottom"))text(k,k+" · normalized 0–1")
                if(mode=="Mask")text("mask","One row per line · 0 background, 1 foreground, ? unsure",true)
                media("after","Opaque original")
                }
            }
            "E09"->if(edition&&mode!=NexusCreatorReview.PROPOSAL_MODE){
                text("consumerRequest","Illustration request")
                text("consumerBrief","Expected Illustration instruction")
                text("width","Pixel width");text("height","Pixel height")
                media("after","Independent Illustration target")
            }else{
                if(edition){
                    text("proposalAnchor","Linked composition target filename")
                    text("literalPath","Held value path · separate nested names with /")
                    text("literal","Expected value")
                }
                choice("kind","Knowledge kind",NexusCreatorReview.kinds)
                text("path","Fact path · separate nested names with /")
                val operations=listOf("literal","same","different","less","sum","product","ratio").drop(if(edition)1 else 0)
                choice("operator","Relationship",operations)
                if(data["operator"]=="literal")text("value","Expected literal")
                else if(data["operator"] in operations){
                    text("other","Related fact path")
                    if(data["operator"] in setOf("sum","product","ratio"))text("operand","Second operand path")
                }
            }
        }
    }

    private fun validateField(field:Field,data:Map<String,String>){
        val value=data[field.key].orEmpty()
        require(value.isNotBlank()&&'\t' !in value&&(field.multiline||('\r' !in value&&'\n' !in value))&&
            (field.options.isEmpty()||value in field.options)){"Check "+field.title}
    }

    private fun assertion(data:Map<String,String>):String {
        fun v(key:String)=data.getValue(key).trim()
        val op=v("operator")
        require('=' !in v("path")){"Enter the field name without an equals sign."}
        val value=if(op=="literal")v("value").also{require(!it.startsWith('@')){"Select the relationship explicitly"}}
            else "@"+op+" "+v("other")+(if(op in setOf("sum","product","ratio"))" "+v("operand")else "")
        return v("path")+"="+value
    }

    /** Owner development cases use the same fields and fact grammar, but
     * never create a family, evaluator entry, allocation or sealed truth. */
    internal fun creatorDevelopment(purpose:String,brief:String,kind:String,facts:List<Map<String,String>>):NexusCreatorAdvance.Case {
        require(profile=="E09" && !edition && facts.isNotEmpty())
        val encoded=facts.joinToString("\n") { values ->
            val data=values+mapOf("brief" to brief,"kind" to kind)
            for(field in fields(variants.single(),data))if(field.key!="family")validateField(field,data)
            assertion(data)
        }
        val entry=NexusCreatorAdvance.Case(purpose,kind,brief.trim(),encoded)
        try {entry.row()} catch(_:IllegalArgumentException){
            throw IllegalArgumentException("Check the field names. A relationship must point to a different field. For calculations use two names without spaces.")
        }
        return entry
    }

    /** Original filename, never the content URI or a guessed case label,
     * crosses this format. It is paired with a separately pinned URI/hash. */
    fun encode(mode:String,data:Map<String,String>):List<String>{
        fun v(k:String)=data.getValue(k).trim()
        fun lines(k:String)=v(k).lines().map(String::trim).also{list->require(list.none{it.isBlank()||'/' in it}){"Use one item per line without /"}}
        fun words(k:String)=v(k).split(Regex("\\s+"))
        fun join(vararg keys:String)=keys.joinToString(" "){v(it)}
        if(mode=="Cuts")require(data.size>=4*shotCount(mode,data)){"Set the camera and frame count for every shot."}
        for(field in fields(mode,data))validateField(field,data)
        val family=v("family")
        require(NexusCorpusProtocol.utf8(family).size<=254){"Shorten the family name"}
        val row=mutableListOf(family)
        if(edition)row+=v("request")
        if(edition||profile!="E07")row+=if(profile=="E04"&&mode=="Cuts")lines("brief").joinToString(" / ")else v("brief")
        when(profile){
            "E01","E02"->{
                if(edition){
                    row+=join("width","height")
                    if(mode=="Protect a rectangle")row+=listOf(v("before"),v("region"),join("left","top","right","bottom"))
                }
                row+=v("after")
                if(edition)NexusVisualReview.controls(row.filterIndexed{i,_->i!=1})
            }
            "E03"->{
                row+=v("construction")
                if(edition){
                    NexusGeometryReview.validate(v("referenceJoint"),v("producedJoint"),v("axis"),v("degrees").toDouble(),v("cells").toInt())
                    val grid=v("cells")+if(mode==NexusGeometryReview.TEXTURED)" material" else ""
                    row+=listOf(v("referenceJoint"),v("producedJoint"),v("axis"),v("degrees"),grid,v("after"))
                }else{
                    val n=listOf("width","height","depth").map{v(it).toDouble()}
                    require(n.all{it in 0.0..1_000_000.0}&&n.any{it>0.0}){"Check geometry measurements"}
                    row+=join("width","height","depth")
                }
            }
            "E04"->{
                row+=v("fps").also{require(it.toInt() in 1..65535)}
                if(edition){
                    val controls=if(mode=="Window")"window" else if(mode==NexusAnimationReview.PAIR){
                        require(v("disclosure")==NexusAnimationReview.PUBLIC)
                        NexusAnimationReview.PAIR_PREFIX+v("frames")
                    }else{
                        val count=if(mode=="Cuts")lines("brief").size.also{require(it>=2){"Give 2 or more shot directions"}}else 1
                        (1..count).joinToString(";"){i->
                            join("frames"+i,"motion"+i,"start"+i)+" > "+v("end"+i)
                        }
                    }
                    require(NexusAnimationReview.condition(NexusAnimationReview.shots(row[2],controls).size,controls.startsWith(NexusAnimationReview.PAIR_PREFIX))==
                        when(mode){"Window"->"window";"Moving camera"->"camera";NexusAnimationReview.PAIR->NexusAnimationReview.BRACKET;else->"cuts"})
                    row+=listOf(controls,v("after"))
                }else row+=if(mode=="Frame path")"path "+lines("path").joinToString(" / ")else join("dx","dy")
            }
            "E05"->{
                if(edition){
                    val score=if(mode=="Window")v("score")else lines("score").joinToString(" / ")
                    val clock=if(mode=="Window")"window" else NexusSoundReview.clock(mode,listOf("bpm","beats","bars").joinToString("x"){v(it)})
                    require(NexusSoundReview.plan(score,clock).condition==mode.lowercase().replace(' ','-')){"Score does not match the selected condition"}
                    row+=listOf(score,clock)
                }else row+=v("score")
                row+=v("after")
            }
            "E06"->{
                val supplied=if(mode.endsWith("Automatic speech",true))"" else v("supply")
                row+=supplied
                row+=if(!mode.endsWith("Singing",true))"" else{
                    val hz=words("pitch");val duration=words("samples")
                    require(hz.size==duration.size&&duration.size==words("supply").size){"Each phone requires one pitch and duration"}
                    hz.indices.joinToString(" "){hz[it]+"/"+duration[it]}
                }
                if(edition){
                    NexusVoiceReview.distinct(words("expected").map(String::toInt),words("alternate").map(String::toInt))
                    val positive=join("start","end")
                    val negative=join("foilStart","foilEnd")
                    NexusVoiceReview.interval(positive);NexusVoiceReview.interval(negative)
                    require(v("rival")!=v("after")&&!v("brief").equals(v("foil"),true)){"Use two different words and recordings"}
                    row+=listOf(v("expected"),v("foil"),v("alternate"),positive,negative)
                    if(mode.startsWith("Joined ")||mode.startsWith("Paused ")){
                        val pause=if(mode.startsWith("Joined "))0 else v("pause").toInt().also{require(it in 1..5000)}
                        val raw=join("wordBreak","phoneBreak")+" "+pause+" "+join("positiveEnd","negativeEnd")
                        NexusVoiceReview.plan(raw,v("brief"),v("foil"),words("expected").map(String::toInt),words("alternate").map(String::toInt))
                        row+=raw
                    }
                    row+=v("rival")
                }
                row+=v("after")
            }
            "E07"->{
                if(edition){
                    row+=listOf(lines("directions").joinToString(" / "),lines("events").joinToString(" / "))
                    row+=when(mode){
                        NexusWritingContinuity.VARIANT->listOf(NexusWritingContinuity.ACTION,"-",v("recall"))
                        "Selected revision",NexusWritingConsequences.VARIANT->listOf(v("section")+":"+v("change"),v("added"),v("keep"))
                        else->listOf("keep","-","-")
                    }
                }
                row+=listOf(v("premise"),v("argument"),v("statement"),v("label"))
                if(edition&&mode==NexusWritingConsequences.VARIANT)
                    for(field in listOf("initialFacts","updatedFacts","keptClauses"))row+=lines(field).joinToString(" / ")
                if(edition)NexusWritingReview.row(row,1024L)
            }
            "E08"->{
                if(edition){
                    val condition=when(mode){
                        "Known appearance"->NexusIdentificationReview.known
                        "Unknown appearance"->NexusIdentificationReview.unknown
                        "Several subjects"->NexusIdentificationReview.multiple
                        "Known among unknowns"->NexusIdentificationReview.mixed
                        "No subjects"->NexusIdentificationReview.empty
                        else->NexusIdentificationReview.noRosterModes.getValue(mode)
                    }
                    row+=condition
                    row+=if(mode=="Known appearance"||mode=="Known among unknowns")v("identity")else "-"
                    row+=if(condition==NexusIdentificationReview.empty||condition==NexusIdentificationReview.blank)"00/00"
                        else lines("instances").joinToString("/")
                }else row+=when(mode){
                    "Rectangle"->join("left","top","right","bottom")
                    "Mask"->"mask "+lines("mask").joinToString("/")
                    else->"absent"
                }
                row+=v("after")
            }
            "E09"->if(edition&&mode!=NexusCreatorReview.PROPOSAL_MODE){
                val condition=if(mode=="Retained composition")NexusCreatorReview.retained else NexusCreatorReview.novel
                row+=listOf(condition,v("consumerRequest"),v("consumerBrief"),join("width","height"),v("after"))
                val size=data.keys.count{it.startsWith("study")}
                require(size>=3){"Select at least three distinct original works for the composition study."}
                for(i in 0 until size)row+=v("study"+i)
                NexusCreatorReview.row(row)
            }else{
                val encoded=assertion(data)
                if(edition){
                    require('=' !in v("literalPath")&&!v("literal").startsWith('@')){"Enter an independent literal and its exact path."}
                    row+=listOf(v("kind"),v("proposalAnchor"),v("literalPath")+"="+v("literal"),encoded)
                    NexusCreatorReview.proposal(row)
                }else{
                    NexusProductionComparison.knowledgeAssertions(listOf(encoded))
                    row+=listOf(v("kind"),encoded)
                }
            }
        }
        require(row.none{value->value.any{it=='\t'||it=='\r'||it=='\n'}}){"Only one case per entry"}
        if(profile!="E07"&&!(edition&&profile=="E09"))NexusSealedCases.validateEntry(profile,edition,row.joinToString("\t"))
        return row
    }
}
