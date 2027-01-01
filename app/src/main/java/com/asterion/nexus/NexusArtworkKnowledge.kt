package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** Resolve native construction authority before image inference. Each K01
 * remains independent, Theme construction executes on its own selected
 * revision, and Style operates on that actual construction, not a label. */
internal object NexusArtworkKnowledge {
    private val p=NexusCorpusProtocol
    data class Source(val row:JSONObject,val data:JSONObject,val exports:Set<String>,val pin:JSONObject)
    data class Prepared(val rules:JSONArray,val construction:JSONObject,val evidence:JSONArray,val visualReferences:JSONArray=JSONArray(),val physicalReference:JSONObject?=null,val methodologySource:JSONObject?=null,val subordinateStyle:NexusProjectStyleDetail.Detail?=null)
    /** A construction export is distinct from an independently learned
     * raster operator. This factual index gates selection only; production
     * still reopens and invokes the exact signed native source. */
    fun typedConstruction(row:JSONObject):Boolean{
        if(!NexusKnowledgeCapabilities.current(row)||row.optBoolean("incomplete")||row.optBoolean("workingK07"))return false
        val exports=row.getJSONObject("signedCapabilities").getJSONArray("exports")
        val names=(0 until exports.length()).map(exports::getString).toSet()
        return when(row.optString("profile")){
            "K03"->"theme.construct" in names&&row.optInt("themeVersionCount")>0
            "K04"->"style.apply" in names&&row.optInt("styleGrammarCount")>0
            "K02"->"methodology.plan-procedure" in names&&row.optBoolean("sourceProcedureAvailable")
            else->false
        }
    }
    fun compatible(row:JSONObject)=when(row.optString("profile")){
        "K01"->true
        "K03","K04"->row.optBoolean("visual")||typedConstruction(row)||!NexusKnowledgeCapabilities.current(row)
        "K02"->row.optBoolean("visual")||typedConstruction(row)
        else->false
    }&&!row.optBoolean("workingK07")
    // Geometry and Animation consume typed Methodology construction data,
    // not only the older raster correction studies. An independently imported
    // K02 remains a valid choice without E09 or an authoring provider.
    fun compatibleGeometry(row:JSONObject)=compatible(row)||
        row.optString("profile")=="K02"&&!row.optBoolean("workingK07")
    private fun pin(row:JSONObject)=JSONObject().also{j->
        for(key in listOf("profile","namespace","revision","sha256","manifestChunk"))j.put(key,row.get(key))
    }
    private fun source(c:Context,row:JSONObject,signal:CancellationSignal,allowMethodology:Boolean=false):Source{
        val binding=NexusKnowledgeFiles.binding(row)
        val retained=NexusKnowledgeFiles.metadata(c,binding)
        if(retained.optBoolean("provisionalUnresolvedCharacter"))
            require(!NexusUnknownCharacterKnowledge.contradicted(c,retained,signal)){"Observed subject reference sources are now contradictory"}
        require((compatible(retained)||allowMethodology&&retained.optString("profile")=="K02")&&retained.getString("manifestChunk")==row.getString("manifestChunk"))
        return NexusVisualKnowledge.read(c,binding,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",binding.namespace).put("revision",binding.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")==binding.profile)
            val exports=manifest.getJSONObject("exports")
            val objectId=exports.getJSONObject("asterion.profile").getString("object")
            val objects=JSONObject(native.request(query("get").put("kind","objects").put("id",objectId).put("limit",1).toString())).getJSONArray("records")
            require(objects.length()==1&&objects.getJSONObject(0).getString("id")==objectId)
            Source(row,objects.getJSONObject(0).getJSONObject("payload").getJSONObject("data"),exports.keys().asSequence().toSet(),pin(row))
        }
    }
    /** Exact source-derived Theme law; do not turn a generic textual Theme
     * or merely retained images into proof that composition was acquired. */
    fun projectComposition(c:Context,row:JSONObject,roots:Map<String,String>,signal:CancellationSignal):JSONObject?{
        require(roots.size==2&&roots.values.distinct().size==2)
        val keep=source(c,row,signal)
        if(keep.pin.getString("profile")!="K03"||"theme.construct" !in keep.exports)return null
        val roster=keep.data.optJSONArray("referenceCustody")?:return null
        if((0 until roster.length()).map{roster.getJSONObject(it).getString("source")}.toSet()!=roots.keys)return null
        val versions=keep.data.getJSONObject("theme").getJSONObject("versions")
        for(version in versions.keys().asSequence().sorted()){
            val layout=versions.getJSONObject(version).optJSONObject("sourceSpatialLayout")?:continue
            if(layout.optString("schema")!="asterion.theme-acquired-reference-spatial-layout/1")continue
            val laws=layout.getJSONArray("relations");val verified=JSONArray()
            for(i in 0 until laws.length()){
                val law=laws.getJSONObject(i)
                if(!law.optBoolean("heldExcludedFromFit"))continue
                val fit=law.getJSONArray("fitOriginalWitnesses")
                if(fit.length()!=1)continue
                val witnesses=listOf(fit.getJSONObject(0),law.getJSONObject("heldOriginalWitness"))
                if(witnesses.map{it.getString("sourceRoot")}.toSet()!=roots.keys)continue
                if(!witnesses.all{w->val groups=w.getJSONArray("sourceGroups")
                        val group=roots[w.getString("sourceRoot")]
                        (0 until groups.length()).any{groups.getString(it)==group}})continue
                verified.put(JSONObject().put("from",law.getString("from")).put("to",law.getString("to"))
                    .put("kind",if(law.getString("kind")=="larger")"larger-aperture" else law.getString("kind"))
                    .put("minimum",law.getDouble("minimum")))
            }
            if(verified.length()>0)return JSONObject().put("theme",keep.pin).put("version",version).put("laws",verified)
        }
        return null
    }
    /** Reopen exact held-independent Style evidence without new rendering. */
    fun regionalStyleSource(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject?{
        val source=source(c,row,signal)
        require(source.pin.getString("profile")=="K04")
        return NexusStyleReferenceEvidence.context(source.data.optJSONObject("styleReferenceEvidence"),source.pin)
    }
    /** Exact signed same-style source roster of the existing authority.
     * Its independent fit/held groups are not a generic style tag. */
    fun styleStudyAuthority(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject?{
        if(!typedConstruction(row)||row.optString("profile")!="K04"||row.optBoolean("visual"))return null
        require(NexusKnowledgeFiles.requireStudySelection(c,row)==NexusKnowledgeFiles.binding(row))
        val keep=source(c,row,signal)
        if("style.apply" !in keep.exports)return null
        val context=NexusStyleReferenceEvidence.context(keep.data.optJSONObject("styleReferenceEvidence"),keep.pin)?:return null
        val roots=context.getJSONArray("fitOriginals")
        val expected=(0 until roots.length()).map(roots::getString)+context.getString("withheldOriginal")
        val custody=keep.data.optJSONArray("referenceCustody")?:return null
        val actual=(0 until custody.length()).map{custody.getJSONObject(it).getString("source")}
        require(expected.distinct().size==expected.size&&expected.size>=3&&expected.all{it in actual})
        return JSONObject().put("authority",keep.pin).put("fitOriginals",roots).put("withheldOriginal",context.getString("withheldOriginal"))
    }
    private fun invoke(c:Context,source:Source,operation:String,input:JSONObject,signal:CancellationSignal,realizeTheme:Boolean=false):JSONObject =
        NexusVisualKnowledge.read(c,NexusKnowledgeFiles.binding(source.row),signal){native->
            require(operation in source.exports)
            val request=JSONObject().put("method",if(realizeTheme)"themeConstructRealized" else "nativeInvoke").put("operation",operation).put("inputs",input)
            if(realizeTheme)request.put("expected",source.pin.getString("revision"))
            val reply=JSONObject(native.request(request.toString()))
            require(reply.getString("namespace")==source.pin.getString("namespace")&&reply.getString("revision")==source.pin.getString("revision"))
            reply
        }
    /** Exact selected K01 original roster, not its derived previews or
     * generated visual references. Reviewed pixel support is resolved separately. */
    fun localizerOriginals(c:Context,row:JSONObject,signal:CancellationSignal):Pair<String,Set<String>>?{
        val selected=source(c,row,signal)
        require(selected.pin.getString("profile")=="K01")
        if("character.observations" !in selected.exports)return null
        val identity=selected.data.getJSONObject("character").getJSONObject("identity").getString("canonicalForm")
        require(identity==(NexusCharacterReceipt.identity(row)?:row.getString("title")))
        val actual=invoke(c,selected,"character.observations",JSONObject(),signal).getJSONObject("result").getJSONObject("observations")
        require(actual.getString("schema")=="asterion.character-regions/1")
        val originals=actual.getJSONArray("originals")
        if(originals.length()==0)return null
        require(originals.getJSONObject(0).getString("canonicalResourceSha256")==originals.getJSONObject(0).getString("sha256"))
        return identity to (0 until originals.length()).map{originals.getJSONObject(it).getString("sha256")}.toSet().also{require(it.all(p.sha::matches))}
    }
    /** Retain the actual semantic feature labels, typed values and roles;
     * geometry and source-image resources remain exact native references,
     * rather than serializing millions of mesh/raster samples as text tokens. */
    private fun character(c:Context,source:Source,signal:CancellationSignal):JSONObject {
        val data=source.data.optJSONObject("character")?:error("The selected K01 has no native Character identity")
        val identity=data.getJSONObject("identity")
        val canonical=identity.getString("canonicalForm")
        require(canonical==(NexusCharacterReceipt.identity(source.row)?:source.row.getString("title")))
        val features=JSONArray()
        val nativeFeatures=data.optJSONObject("features")
        nativeFeatures?.keys()?.asSequence()?.sorted()?.forEach{id->
            signal.throwIfCanceled()
            val value=nativeFeatures.getJSONObject(id)
            val feature=JSONObject().put("id",id)
            for(key in listOf("canonicalLabel","role","kind","type","value","units","frame","nativeProperties","properties")){
                if(value.has(key))feature.put(key,value.get(key))
            }
            features.put(feature)
        }
        val subject=JSONObject().put("id",canonical).put("name",NexusCharacterReceipt.name(source.row))
            .put("features",features)
        NexusCharacterLocalAppearanceEvidence.context(source.data.optJSONObject("characterLocalAppearanceEvidence"),
            features,source.data.optJSONArray("referenceCustody"),source.pin)?.let{
            subject.put("localReferenceAppearance",it)
        }
        // If a file owns a measured appearance graph, its actual stable
        // components remain distinct per Character, including contrast cues.
        if("character.appearance" in source.exports){
            val appearance=invoke(c,source,"character.appearance",JSONObject().put("strength",1),signal)
                .getJSONObject("result").getJSONObject("condition").getJSONObject("model")
            subject.put("appearance",appearance)
        }
        return subject
    }
    /** Acquire actual selected K01 mesh buffers or its own authored pose
     * operation. No fabricated mesh, pose, material or geometry feature.
     * The compact wire stays outside learned construction text/context. */
    private fun physicalCharacterInstances(c:Context,physical:JSONObject,sources:List<Source>,signal:CancellationSignal,wireBudget:Long):JSONObject{
        val original=physical.getString("wire")
        val declarations=JSONObject(original).getJSONArray("characterInstances")
        if(declarations.length()==0)return physical
        val bindings=JSONArray();val authorities=JSONArray();val ids=mutableSetOf<String>()
        fun compact(part:JSONObject,id:String):JSONObject{
            val vertices=part.getJSONArray("vertices");val faces=part.getJSONArray("faces")
            require(vertices.length()>0&&faces.length()>0){"E_INCONCLUSIVE: actual Character native triangle buffers"}
            val result=JSONObject().put("id",id).put("vertices",vertices).put("faces",faces)
            part.optJSONArray("normals")?.let{require(it.length()==vertices.length());result.put("normals",it)}
            val primary=part.optJSONObject("uvSets");val alternate=part.optJSONObject("texcoords")
            require(primary==null||alternate==null||p.same(primary,alternate)){"E_EVIDENCE: actual Character UV aliases differ"}
            val uv=p.copy(primary?:alternate?:JSONObject())
            (part.optJSONArray("uvs")?:part.optJSONArray("uv"))?.let{flat->
                require(!uv.has("0")||p.canonical(uv.getJSONArray("0"))==p.canonical(flat)){"E_EVIDENCE: actual Character UV zero-set alias differs"}
                uv.put("0",flat)
            }
            if(uv.length()>0)result.put("uvSets",uv)
            return result
        }
        for(index in 0 until declarations.length()){
            signal.throwIfCanceled()
            val instance=declarations.getJSONObject(index);val instanceId=instance.getString("id");val identity=instance.getString("characterIdentity")
            require(ids.add(instanceId)){"E_EVIDENCE: repeated authored Character instance"}
            val selected=sources.singleOrNull{it.pin.getString("profile")=="K01"&&it.data.optJSONObject("character")?.optJSONObject("identity")?.optString("canonicalForm")==identity}
                ?:error("E_INCONCLUSIVE: select the exact Character required by the authored physical scene")
            require(!instance.has("knowledgeNamespace")||instance.getString("knowledgeNamespace")==selected.pin.getString("namespace"))
            require(!instance.has("knowledgeRevision")||instance.getString("knowledgeRevision")==selected.pin.getString("revision"))
            val representations=selected.data.getJSONObject("character").getJSONObject("representations")
            val model=instance.optString("representation").ifBlank{representations.getString("model")}
            require(representations.keys().asSequence().any{representations.opt(it)==model}){"E_EVIDENCE: authored Character representation does not belong to selected K01"}
            val base=invoke(c,selected,"character.geometry",JSONObject().put("mesh",model),signal).getJSONObject("result")
            val owner=base.getJSONObject("source")
            require(base.getString("mesh")==model&&!base.getBoolean("canonicalMutation")&&owner.getString("object")==model&&
                owner.getString("namespace")==selected.pin.getString("namespace")&&owner.getString("revision")==selected.pin.getString("revision")){"E_EVIDENCE: actual selected Character mesh source"}
            val native=base.getJSONObject("native")
            val frame=native.getString("frame");val units=native.getString("units")
            require(frame==instance.getString("sourceFrame")&&units==instance.getString("sourceUnits")){"E_BINDING: authored Character placement frame/units"}
            var operation="character.geometry";val parts=JSONArray()
            if(native.optJSONArray("vertices")!=null){
                require(!instance.has("pose")){"E_TYPE: native buffer uses authored skin transforms"}
                val actual=if(instance.has("nativeTransforms")){
                    operation="character.deform"
                    val deformed=invoke(c,selected,operation,JSONObject().put("mesh",model).put("frame",frame).put("transforms",instance.getJSONArray("nativeTransforms")),signal).getJSONObject("result")
                    require(deformed.getString("mesh")==model&&!deformed.getBoolean("receiverModified")&&deformed.getString("scope")=="task-state")
                    deformed.getJSONObject("native")
                }else native
                require(actual.getString("frame")==frame&&actual.getString("units")==units)
                parts.put(compact(actual,"native"))
            }else{
                require(!instance.has("nativeTransforms")){"E_TYPE: GLB uses its actual owned scene pose"}
                operation="character.pose-glb"
                val pose=instance.optJSONObject("pose")?:run{
                    val document=native.getJSONObject("document")
                    require(!document.isNull("scene")||document.getJSONArray("scenes").length()==1){"E_INCONCLUSIVE: actual GLB source scene requires explicit selection"}
                    JSONObject().put("frame",frame).put("nodes",JSONArray()).put("animation",JSONObject.NULL).put("time",0.0).put("loop",false)
                        .put("scene",document.optInt("scene",0))
                }
                require(pose.getString("frame")==frame)
                val posed=invoke(c,selected,operation,JSONObject().put("mesh",model).put("pose",pose),signal).getJSONObject("result")
                require(posed.getString("mesh")==model&&posed.getBoolean("valid")&&!posed.getBoolean("canonicalMutation")&&posed.getString("scope")=="task-state"&&p.same(posed.getJSONObject("source"),owner))
                val actual=posed.getJSONObject("native");require(actual.getString("frame")==frame)
                val rows=actual.getJSONArray("parts");require(rows.length()>0)
                for(i in 0 until rows.length()){val part=rows.getJSONObject(i);parts.put(compact(part,listOf(part.getInt("node"),part.getInt("mesh"),part.getInt("primitive")).joinToString("/")))}
            }
            val geometryWire=p.canonical(JSONObject().put("frame",frame).put("units",units).put("parts",parts))
            val authority=JSONObject().put("id",instanceId).put("characterIdentity",identity).put("knowledge",selected.pin).put("representation",model)
                .put("operation",operation).put("geometrySha256",p.digest(geometryWire))
            authorities.put(authority);bindings.put(JSONObject().put("authority",authority).put("geometryWire",geometryWire))
        }
        val wrapper=p.canonical(JSONObject().put("schema",NexusArtworkPhysicalReference.CHARACTER_INSTANCES).put("authoredWire",original).put("instances",bindings))
        if(wireBudget>0)require(wrapper.toByteArray(Charsets.UTF_8).size.toLong()<=wireBudget){"E_RESOURCE_EXHAUSTED: exact authored Character geometry source transport"}
        val result=p.copy(physical);result.put("wire",wrapper)
        result.getJSONObject("authority").put("physicalGeometryWireSha256",p.digest(wrapper)).put("geometrySources",authorities)
        return result
    }
    data class Score(val path:String,val label:String,val default:Double,val integer:Boolean,val minimum:Double?,val maximum:Double?)
    data class ChoiceValue(val label:String,val literal:String)
    data class ChoiceControl(val path:String,val label:String,val default:String,val values:List<ChoiceValue>)
    data class Version(val id:String,val title:String,val scores:List<Score>,val default:Boolean,
                       val choices:List<ChoiceControl> = emptyList())
    private fun parts(path:String):List<String>{require(path.startsWith("/"));return path.substring(1).split('/').map{it.replace("~1","/").replace("~0","~")}}
    private fun child(parent:Any,key:String):Any=when(parent){
        is JSONObject->parent.get(key)
        is JSONArray->parent.get(key.toInt())
        else->error("Theme score must address an existing native context field")
    }
    private fun context(version:JSONObject)=version.optJSONObject("taskContext")?:version.optJSONObject("construction")?.optJSONObject("contextDefaults")?:JSONObject()
    private fun scores(version:JSONObject):List<Score>{
        val root=context(version)
        val declarations=version.optJSONArray("contextControls")?:JSONArray()
        return (0 until declarations.length()).mapNotNull{index->
            val row=declarations.optJSONObject(index)?:return@mapNotNull null
            if(row.opt("editable")==false||row.optJSONArray("options")!=null)return@mapNotNull null
            val path=row.optString("path");if(!path.startsWith('/'))return@mapNotNull null
            val value=runCatching{parts(path).fold(root as Any){parent,key->child(parent,key)}}.getOrNull() as? Number?:return@mapNotNull null
            Score(path,row.optString("label").ifBlank{parts(path).last()},value.toDouble(),value is Int||value is Long,
                (row.opt("minimum") as? Number)?.toDouble(),(row.opt("maximum") as? Number)?.toDouble())
        }.distinctBy{it.path}
    }
    private fun choices(version:JSONObject):List<ChoiceControl>{
        val root=context(version)
        val declarations=version.optJSONArray("contextControls")?:JSONArray()
        fun compatible(value:Any,current:Any)=when(current){
            is Boolean->value is Boolean
            is String->value is String
            is Number->value is Number&&value.toDouble().isFinite()&&(current !is Int&&current !is Long||value.toDouble()%1.0==0.0)
            else->false
        }
        return (0 until declarations.length()).mapNotNull decl@{index->
            val row=declarations.optJSONObject(index)?:return@decl null
            if(row.opt("editable")==false)return@decl null
            val path=row.optString("path")
            if(!path.startsWith('/'))return@decl null
            val current=runCatching{parts(path).fold(root as Any){parent,key->child(parent,key)}}.getOrNull()?:return@decl null
            val options=row.optJSONArray("options")
            val values=if(options!=null)(0 until options.length()).mapNotNull option@{i->
                val option=options.get(i)
                val value=if(option is JSONObject)option.opt("value")?:return@option null else option
                if(!compatible(value,current))return@option null
                ChoiceValue(if(option is JSONObject)option.optString("label").ifBlank{value.toString()}else value.toString(),p.canonical(value))
            } else if(current is Boolean)listOf(ChoiceValue("Off","false"),ChoiceValue("On","true"))else emptyList()
            val exact=values.distinctBy{it.literal}
            if(exact.isEmpty()||exact.none{it.literal==p.canonical(current)})return@decl null
            ChoiceControl(path,row.optString("label").ifBlank{parts(path).last()},p.canonical(current),exact)
        }.distinctBy{it.path}
    }
    fun versions(c:Context,row:JSONObject,signal:CancellationSignal):List<Version>{
        val source=source(c,row,signal)
        if("theme.construct" !in source.exports)return emptyList()
        val theme=source.data.getJSONObject("theme");val versions=theme.getJSONObject("versions")
        val default=theme.optString("defaultVersion").takeIf{versions.has(it)}?:versions.keys().asSequence().first()
        return versions.keys().asSequence().map{id->val version=versions.getJSONObject(id)
            Version(id,version.optJSONObject("identity")?.optString("title")?.takeIf{it.isNotBlank()}?:id,scores(version),id==default,choices(version))}.toList()
    }
    internal fun scoreContext(version:JSONObject,overrides:Map<String,Double>,selectedChoices:Map<String,String> = emptyMap()):JSONObject{
        val target=p.copy(context(version));val allowed=scores(version).associateBy{it.path}
        for((path,value) in overrides){
            val score=allowed[path]?:error("This Theme version does not contain that adjustable score")
            require(value.isFinite()&&(!score.integer||value%1.0==0.0)&&
                (score.minimum==null||value>=score.minimum)&&(score.maximum==null||value<=score.maximum)){"${score.label} is outside the Theme's authored range"}
            val keys=parts(path);val parent=keys.dropLast(1).fold(target as Any){node,key->child(node,key)}
            val typed:Any=if(score.integer)value.toLong()else value
            when(parent){is JSONObject->parent.put(keys.last(),typed);is JSONArray->parent.put(keys.last().toInt(),typed);else->error("Theme score context changed")}
        }
        val allowedChoices=choices(version).associateBy{it.path}
        for((path,literal) in selectedChoices){
            val control=allowedChoices[path]?:error("This Theme version does not contain that adjustable choice")
            require(control.values.any{it.literal==literal}){"${control.label} is not a declared Theme option"}
            val keys=parts(path);val parent=keys.dropLast(1).fold(target as Any){node,key->child(node,key)}
            val value=org.json.JSONTokener(literal).nextValue()
            require(value!=null)
            when(parent){is JSONObject->parent.put(keys.last(),value);is JSONArray->parent.put(keys.last().toInt(),value);else->error("Theme choice context changed")}
        }
        return target
    }
    /** Selective Artwork transformation consumes Character identity as
     * typed native context without re-laying out the original whole scene.
     * Actual style/methodology region operators stay distinct. */
    fun prepareCorrection(c:Context,selected:List<JSONObject>,signal:CancellationSignal,profile:String="E01"):Prepared{
        require(profile in setOf("E01","E02"))
        val sources=selected.filter{it.optString("profile")=="K01"}.map{source(c,it,signal)}
        val characters=JSONArray(sources.map{character(c,it,signal)})
        val context=JSONObject()
        if(characters.length()>0)context.put("characters",characters)
        val rules=NexusVisualKnowledge.production(c,profile,selected.filter{it.optString("profile") in setOf("K02","K04")&&it.optBoolean("visual")},signal)
        return Prepared(rules,context,JSONArray(sources.map{it.pin}))
    }
    fun validateThemeControls(c:Context,selected:List<JSONObject>,plan:NexusArtworkPlan,signal:CancellationSignal){
        for(row in selected.filter{it.optString("profile")=="K03"}){
        val choice=plan.themeSelections[row.getString("namespace")]?:continue
        val actual=source(c,row,signal)
        if("theme.construct" !in actual.exports){
            require(choice.version==null&&choice.scores.isEmpty()&&choice.choices.isEmpty()){"This Theme has no editable native construction controls"}
            continue
        }
        val theme=actual.data.getJSONObject("theme")
        val versions=theme.getJSONObject("versions")
        val version=choice.version?:theme.optString("defaultVersion").takeIf{versions.has(it)}?:versions.keys().asSequence().first()
        require(versions.has(version)){"The selected Theme version is no longer available"}
        scoreContext(versions.getJSONObject(version),choice.scores,choice.choices)
        }
    }
    fun validateThemeCombination(c:Context,selected:List<JSONObject>,seed:String,plan:NexusArtworkPlan,signal:CancellationSignal,profile:String){
        if(selected.count{it.optString("profile")=="K03"}<2)return
        prepare(c,selected.filter{it.optString("profile") in setOf("K01","K03")},seed,plan,signal,profile)
    }
    fun prepare(c:Context,selected:List<JSONObject>,seed:String,plan:NexusArtworkPlan,signal:CancellationSignal,profile:String="E01",
                referenceGrid:NexusCanvasCapacity.Grid?=null,referenceWireBytes:Long=0,subordinateStylePin:JSONObject?=null,pagedMotion:Boolean=false):Prepared{
        require(profile in setOf("E01","E02","E03","E04"))
        require(selected.map{it.getString("namespace")}.distinct().size==selected.size)
        for(role in setOf("K02","K04"))require(selected.count{it.getString("profile")==role}<=1)
        val themeRows=selected.filter{it.optString("profile")=="K03"}
        require(plan.themeSelections.keys.all{key->themeRows.any{it.optString("namespace")==key}}){"A selected Theme version has no matching exact file"}
        require(themeRows.size<=1||themeRows.all(::typedConstruction)) {
            "Multiple Themes require independently executable construction files. A legacy visual-only operator is not an independent native scene."
        }
        val sources=selected.filter{profile!="E04"||it.optString("profile")!="K06"}.map{source(c,it,signal,allowMethodology=profile in setOf("E03","E04"))}
        val evidence=JSONArray(sources.map{it.pin})
        val characters=JSONArray(sources.filter{it.pin.getString("profile")=="K01"}.map{character(c,it,signal)})
        val context=JSONObject()
        if(characters.length()>0)context.put("characters",characters)
        val themes=sources.filter{it.pin.getString("profile")=="K03"}
        val labels=mutableListOf<String>()
        val versionLabels=mutableListOf<String>()
        val independentCombination=themes.size>1
        val competingLegacyThemes=independentCombination&&themeRows.count{it.optBoolean("visual")}>1
        val themeSources=JSONArray()
        var scene:JSONObject?=null
        var physicalReference:JSONObject?=null
        var verifiedEffects:JSONArray?=null
        for(theme in themes){
            val primary=scene==null
            val choice=plan.themeSelections[theme.pin.getString("namespace")]
            val selectedThemeVersion=choice?.version?:plan.themeVersion.takeIf{themes.size==1}
            val selectedThemeScores=choice?.scores?:plan.themeScores.takeIf{themes.size==1}.orEmpty()
            // Supply the authored semantic label to the learned literal
            // conditioner as well as the actual native Theme construction.
            // The title is the selected Knowledge, never a generated prompt.
            (theme.data.optJSONObject("theme")?.optJSONObject("identity")?.optString("title")?.takeIf{it.isNotBlank()}
                ?:theme.row.optString("title").takeIf{it.isNotBlank()})?.let(labels::add)
            if("theme.construct" in theme.exports){
                val domain=theme.data.getJSONObject("theme")
                val versions=domain.getJSONObject("versions")
                val version=selectedThemeVersion?.also{require(versions.has(it)){"The selected Theme version is no longer available"}}?:domain.optString("defaultVersion").takeIf{versions.has(it)}?:versions.keys().asSequence().first()
                val selectedVersion=versions.getJSONObject(version)
                val construction=selectedVersion.getJSONObject("construction")
                val frozenScores=selectedVersion.optJSONObject("composition")?.optJSONObject("scores")
                // These are binding creation-time owner values. Adjustable
                // runtime task-context controls remain independent; do not
                // redraw the Theme or pass guessed values for omitted X.
                if(primary&&!independentCombination)frozenScores?.let{context.put("themeCreationScores",p.copy(it))}
                val requestContext=scoreContext(selectedVersion,selectedThemeScores,choice?.choices.orEmpty()).put("characterKnowledge",characters)
                val search=construction.optJSONObject("search")?:JSONObject()
                val realizeTheme=profile in setOf("E01","E02")&&selectedVersion.optJSONObject("composition")?.let{it.optJSONObject("sceneRealization")!=null||it.optJSONObject("learnedSceneRealization")!=null}==true
                val reply=invoke(c,theme,"theme.construct",JSONObject().put("version",version)
                    .put("context",requestContext).put("seed",p.digest(seed+"/theme"))
                    .put("maximumBranches",search.optInt("maximumBranches",64))
                    .put("maximumSolutions",search.optInt("maximumSolutions",1))
                    .put("maximumFrontierStates",search.optInt("maximumFrontierStates",1024)),signal,realizeTheme)
                val result=reply.getJSONObject("result")
                require(result.getString("version")==version&&!result.getBoolean("receiverModified"))
                val possibilities=result.getJSONArray("solutions")
                require(possibilities.length()>0){"The selected Theme has no resolved construction for these characters yet."}
                val realizations=reply.optJSONArray("interpretationRealizations")
                val selectedRealization=if(realizeTheme){
                    require(realizations!=null){"The signed Theme scene-effect projection was not returned."}
                    (0 until realizations.length()).map(realizations::getJSONObject).firstOrNull{
                        it.getString("sourceRevision")==theme.pin.getString("revision")&&it.getString("version")==version&&
                            it.getJSONObject("witness").getString("state")=="actual-source-bound-theme-realization"
                    }?:error("The selected Theme's authored scene relationships are not resolved by its actual native construction yet.")
                }else null
                val solution=possibilities.getJSONObject(selectedRealization?.getInt("solutionIndex")?:0)
                require(solution.getString("state")=="native-hard-obligations-satisfied"&&solution.getJSONObject("verification").getBoolean("hardValid")&&
                    solution.getJSONObject("support").getBoolean("valid")&&solution.getJSONObject("authority").getBoolean("accepted"))
                val originalScene=solution.getJSONObject("native")
                val constructionDigest=p.digest(originalScene)
                val nativeScene=if(selectedRealization!=null){
                    val witness=selectedRealization.getJSONObject("witness")
                    require(!witness.getBoolean("qualityAccepted")&&!witness.getBoolean("canonicalWrite")&&witness.getBoolean("physicalSceneUnchanged"))
                    if(verifiedEffects==null){verifiedEffects=witness.getJSONArray("effects");context.put("authoredSceneEffects",verifiedEffects)}
                    else require(p.canonical(verifiedEffects)==p.canonical(witness.getJSONArray("effects"))){"Selected Themes disagree on verified scene effects"}
                    p.copy(originalScene).put("artworkObservation",witness.getJSONObject("artworkObservation"))
                }else originalScene
                // Reconcile compatible native facts, preserving separate proofs.
                // PhysicalScene and artworkObservation are atomic source-bound
                // graphs: two distinct versions cannot be spliced by the host.
                val scoped=if(independentCombination)NexusSpatialThemeComposition.scope(nativeScene,theme.pin,version,constructionDigest) else null
                val combinationScene=scoped?.scene?:nativeScene
                scene=if(primary)combinationScene else NexusSpatialThemeComposition.combine(checkNotNull(scene),combinationScene)
                if(profile in setOf("E01","E02")){
                    val authority=p.copy(theme.pin).put("version",version).put("constructionDigest",constructionDigest)
                    val candidatePhysical=NexusArtworkPhysicalReference.capture(originalScene,authority)
                    val projection=nativeScene.optJSONObject("artworkObservation")?.takeIf{it.optString("schema")=="asterion.theme-raster-observation/1"}
                    val priorProjection=context.optJSONObject("themeRasterSource")
                    // The native renderer's radiometric and raster consumers
                    // currently share a single source pin. If two independent
                    // providers own the distinct physical/raster coordinates,
                    // do not certify a fictitious cross-source correspondence.
                    if(candidatePhysical!=null||projection!=null){
                        if(physicalReference!=null&&candidatePhysical==null&&projection!=null&&priorProjection==null||
                            priorProjection!=null&&physicalReference==null&&candidatePhysical!=null&&projection==null){
                            error("The selected Themes' physical and image-plane projections lack one common signed source coordinate law.")
                        }
                        if(physicalReference==null&&priorProjection==null||candidatePhysical!=null&&projection!=null&&
                            (physicalReference==null||priorProjection==null)){
                            context.put("themeAuthority",authority)
                            physicalReference=candidatePhysical
                            projection?.let{actual->val wire=p.canonical(actual)
                                context.put("themeRasterSource",p.copy(actual)).put("themeRasterWire",wire)
                                context.getJSONObject("themeAuthority").put("projectionSha256",p.digest(wire))}
                        }
                    }else if(!context.has("themeAuthority"))context.put("themeAuthority",authority)
                }
                evidence.put(JSONObject().put("source",theme.pin).put("version",version)
                    .put("constructionDigest",constructionDigest).put("receipt",reply.optJSONObject("receipt"))
                    .put("verification",solution.getJSONObject("verification")).apply{
                        frozenScores?.let{put("themeCreationScores",p.copy(it))}
                        selectedRealization?.let{put("authoredSceneRealization",it)}
                    })
                if(primary&&!independentCombination)context.put("themeVersion",version)
                if(independentCombination)themeSources.put(JSONObject().put("authority",theme.pin)
                    .put("version",version).put("constructionDigest",constructionDigest).apply{
                        frozenScores?.let{put("creationScores",p.copy(it))}
                        put("taskContext",requestContext.apply{remove("characterKnowledge")})
                        put("occurrenceBindings",checkNotNull(scoped).bindings)
                    })
                selectedVersion.optJSONObject("identity")?.optString("title")?.takeIf{it.isNotBlank()}?.let(versionLabels::add)
            }else{
                // Older signed visual studies are still usable as the observed
                // operators they own. Do not claim a construction they lack.
                require(theme.row.optBoolean("visual")){"The selected Theme has no executable visual construction."}
                labels.clear();labels.add(theme.row.getString("title"))
                evidence.put(JSONObject().put("source",theme.pin).put("scope","legacy-visual-study"))
            }
        }
        if(independentCombination){
            // Each exact native source is separately verified by its own
            // signed closure. This is a structural compatible union, not
            // evidence that its combined rendering or physics is qualified.
            context.put("themeConstructionSources",themeSources).put("themeComposition",JSONObject()
                .put("schema","nexus.independent-theme-composition/2")
                .put("nativeSceneSha256",p.digest(checkNotNull(scene)))
                .put("jointPhysicalQualification",false))
        }
        if(labels.isNotEmpty())context.put("themeStudy",labels.joinToString("; "))
        if(versionLabels.isNotEmpty())context.put("themeVersionLabel",versionLabels.joinToString("; "))
        val style=sources.singleOrNull{it.pin.getString("profile")=="K04"}
        if(style!=null){
            if(profile in setOf("E01","E02")){
                NexusStyleReferenceEvidence.context(style.data.optJSONObject("styleReferenceEvidence"),style.pin)?.let{
                    context.put("styleReferenceAppearanceEvidence",it)
                    val regions=context.optJSONObject("themeRasterSource")?.optJSONArray("regions")
                    val relations=it.optJSONArray("roleConditionedRelativeAppearance")
                    if(regions!=null&&relations!=null&&(0 until regions.length()).any{i->
                        val role=regions.getJSONObject(i).optJSONObject("styleRegion")
                        role!=null&&(0 until relations.length()).any{j->val law=relations.getJSONObject(j)
                            law.optString("acquiredRolePath")==role.optString("rolePath")&&law.optString("acquiredRegionLabel")==role.optString("regionLabel")}
                    }){val wire=p.canonical(it);context.put("styleReferenceWire",wire).put("styleReferenceAuthority",p.copy(style.pin).put("evidenceSha256",p.digest(wire)))}
                }
            }
            style.data.optJSONObject("style")?.optJSONObject("identity")?.optString("title")?.takeIf{it.isNotBlank()}
                ?.let{context.put("styleStudy",it)} ?: style.row.optString("title").takeIf{it.isNotBlank()}?.let{context.put("styleStudy",it)}
            if("style.apply" in style.exports&&scene!=null){
                val protectedIds=JSONArray()
                for(i in 0 until characters.length()){
                    val fs=characters.getJSONObject(i).getJSONArray("features")
                    for(j in 0 until fs.length())protectedIds.put(fs.getJSONObject(j).getString("id"))
                }
                val reply=invoke(c,style,"style.apply",JSONObject().put("native",scene).put("protectedFeatures",protectedIds)
                    .put("seed",p.digest(seed+"/style")),signal)
                val result=reply.getJSONObject("result")
                require(!result.getBoolean("receiverModified"))
                val styledScene=result.getJSONObject("native")
                scene=styledScene
                context.put("styleAuthority",style.pin)
                evidence.put(JSONObject().put("source",style.pin).put("styledConstructionDigest",p.digest(styledScene))
                    .put("receipt",reply.optJSONObject("receipt")))
            }else{
                val styleDomain=style.data.optJSONObject("style")
                if(styleDomain!=null){
                    // The file's typed rendering grammar is provided to the
                    // producer's native construction encoder even when no
                    // Theme supplies paths to the direct Style operator.
                    styleDomain.optJSONObject("rules")?.let{context.put("styleRules",it).put("styleAuthority",style.pin)}
                }
                if(style.row.optBoolean("visual"))context.put("styleStudy",style.row.getString("title")).put("styleAuthority",style.pin)
            }
        }
        if(scene!=null){
            physicalReference=physicalReference?.takeIf{NexusArtworkPhysicalReference.unchanged(it,checkNotNull(scene))}
            if(profile in setOf("E01","E02")&&plan.physicalCharacterInstances){
                physicalReference?.takeIf{NexusArtworkPhysicalReference.authored(it).optJSONArray("characterInstances")?.length()?.let{n->n>0}==true}?.let{reference->
                    try{physicalReference=physicalCharacterInstances(c,reference,sources,signal,referenceWireBytes)}
                    catch(e:Exception){signal.throwIfCanceled()
                        // This optional source cannot depict an unresolved
                        // Character as though geometry had been observed.
                        val reason=e.message.orEmpty().take(240)
                        scene=p.copy(checkNotNull(scene)).apply{remove("physicalScene");put("physicalSceneEvidence",NexusArtworkPhysicalReference.summary(reference).put("characterGeometryState","unavailable").put("reason",reason))}
                        physicalReference=null
                    }
                }
            }
            physicalReference?.let{source->
                // The exact authored geometry is consumed once by the
                // physical renderer. Repeated learned construction pages
                // retain its actual compact descriptors and signed source,
                // never a fabricated replacement scene or raw triangle text.
                context.put("themePhysicalAuthority",source.getJSONObject("authority"))
                if(profile in setOf("E01","E02")&&plan.transparentPointLight){context.put("physicalPointVisibility",NexusArtworkPhysicalReference.POINT_VISIBILITY);source.put("pointLightVisibility",NexusArtworkPhysicalReference.POINT_VISIBILITY)}
                if(profile in setOf("E01","E02")&&plan.transparentAreaLight){context.put("physicalAreaVisibility",NexusArtworkPhysicalReference.AREA_VISIBILITY);source.put("areaLightVisibility",NexusArtworkPhysicalReference.AREA_VISIBILITY)}
                if(profile in setOf("E01","E02")&&plan.physicalPlanarRefraction){context.put("physicalPlanarRefraction",NexusArtworkPhysicalReference.PLANAR_REFRACTION);source.put("planarPointRefraction",NexusArtworkPhysicalReference.PLANAR_REFRACTION)}
                if(profile in setOf("E01","E02")&&plan.anisotropicSurface){
                    val materials=NexusArtworkPhysicalReference.authored(source).getJSONObject("scene").getJSONArray("materials")
                    if((0 until materials.length()).any{materials.getJSONObject(it).has("anisotropicSurface")}){
                        context.put("physicalAnisotropicSurface",NexusArtworkPhysicalReference.ANISOTROPIC_SURFACE)
                        source.put("anisotropicSurface",NexusArtworkPhysicalReference.ANISOTROPIC_SURFACE)
                    }
                }
                if(profile in setOf("E01","E02")&&plan.thinFilm){
                    val materials=NexusArtworkPhysicalReference.authored(source).getJSONObject("scene").getJSONArray("materials")
                    if((0 until materials.length()).any{materials.getJSONObject(it).has("thinFilm")}){
                        context.put("physicalThinFilm",NexusArtworkPhysicalReference.THIN_FILM)
                        source.put("thinFilm",NexusArtworkPhysicalReference.THIN_FILM)
                    }
                }
                scene=p.copy(checkNotNull(scene)).apply{remove("physicalScene");put("physicalSceneEvidence",NexusArtworkPhysicalReference.summary(source))}
            }
            context.put("scene",scene)
        }
        var methodologySource:JSONObject?=null
        sources.singleOrNull{it.pin.getString("profile")=="K02"}?.let{method->
            if(profile in setOf("E03","E04")){
                // Retain earlier editions' authored typed Methodology.
                method.data.optJSONObject("methodology")?.let{context.put("methodology",it)}
            }
            // New source-owned conditional procedure capability also applies
            // to a compatible visual K02 selected for Artwork. No E09 call.
            // Older editions remain exactly on their existing visual law.
            if(NexusMethodologyProduction.OPERATION in method.exports){
                val source=method.data.getJSONObject("methodology").getJSONObject("writtenPolicy").getString("source")
                val input=NexusMethodologyProduction.input(profile,selected,context)
                val observed=invoke(c,method,NexusMethodologyProduction.OPERATION,input,signal).getJSONObject("result")
                val planned=NexusMethodologyProduction.context(observed,method.pin,input,p.digest(source))
                if(planned.getJSONArray("procedures").length()>0){
                    // Actual signed native plan enters the learned typed
                    // construction encoder; unresolved branches stay open.
                    context.put("methodologyProcedure",planned)
                    // Reopen the exact signed procedure data for task-local
                    // reevaluation in the already resident producer.
                    method.data.optJSONObject("authoredProcedureIntent")?.takeIf{
                        it.optString("sourceRoot")==p.digest(source)&&
                        it.optString("schema")=="asterion.creator-authored-procedure-synthesis/3"
                    }?.let{intent->methodologySource=JSONObject().put("source",source).put("intent",intent)
                        .put("authority",method.pin).put("input",input)
                        .put("procedureAlternatives",NexusNonvisualMethodologyTrials.selected(method.data.optJSONObject("methodology"),method.pin.getString("namespace"),source))}

                }
            }
        }
        // An old single-frame appearance operator cannot bind two Characters
        // independently. Use the actual signed per-subject typed data above
        // for multiple subjects; never apply one subject's palette globally.
        val legacy=selected.filter{it.optBoolean("visual")&&(it.getString("profile")!="K01"||characters.length()==1)&&
            // Competing single-source raster layouts cannot overwrite the
            // independently executed typed scene composition. Their exact
            // source receipts stay retained, and E03 can use original views.
            !(competingLegacyThemes&&it.getString("profile")=="K03")}
        val rules=NexusVisualKnowledge.production(c,profile,legacy,signal,pagedMotion=pagedMotion)
        for(i in 0 until rules.length()){
            val rule=rules.getJSONObject(i)
            if(rule.getString("profile")=="K03"&&scene==null){rule.optJSONObject("relations")?.let{context.put("observedRelations",it)}}
        }
        if(profile=="E03"&&rules.length()>0)context.put("observedConstructionRules",rules)
        if(profile=="E04"){
            // The real temporal law remains independently consumed by the
            // E04 shot clock. Describe its measured scope, not every numeric
            // sample twice as thousands of text/typed context pages.
            val motion=JSONArray()
            for(i in 0 until rules.length()){
                val rule=rules.getJSONObject(i);if(rule.optString("profile")!="K06")continue
                val law=rule.getJSONObject("model")
                val summary=JSONObject().put("source",rule.getString("sha256")).put("kind",law.getString("kind"))
                    .put("fps",law.optInt("fps")).put("intervals",law.optJSONArray("tracks")?.length()?.toLong()?:law.optLong("intervals"))
                    .put("cycle",law.optBoolean("cycle",false))
                rule.optJSONObject("motionAcquiredContext")?.let{summary.put("acquiredOriginalVideoSemantics",it)}
                motion.put(summary)
            }
            if(motion.length()>0)context.put("motionKnowledge",motion)
        }
        val visualReferences=JSONArray()
        if(profile in setOf("E01","E02")&&NexusArtworkIdentityReference.subjects(context)!=null){
            for(source in sources.filter{it.pin.getString("profile")=="K01"&&"character.observations" in it.exports}){
                signal.throwIfCanceled()
                val identity=source.data.getJSONObject("character").getJSONObject("identity").getString("canonicalForm")
                val actual=invoke(c,source,"character.observations",JSONObject(),signal).getJSONObject("result").getJSONObject("observations")
                val legacy=NexusArtworkIdentityReference.source(identity,source.pin,actual)
                val reference=if(plan.originalReferenceProjection&&referenceGrid!=null)
                    NexusArtworkIdentityReference.originalSource(c,source.row,identity,source.pin,actual,legacy,referenceGrid,referenceWireBytes,context,rules,seed,signal)
                else legacy
                reference?.let{visualReferences.put(it)}
            }
        }
        val subordinateStyle=subordinateStylePin?.let{exact->
            val selectedStyle=checkNotNull(style)
            require(plan.coarseMatchedStyleDetail&&plan.renderingProtocol=="coverage-native/2"&&profile in setOf("E01","E02")&&
                context.optJSONObject("styleAuthority")?.let{p.same(it,selectedStyle.pin)}==true)
            checkNotNull(NexusProjectStyleDetail.selected(c,selectedStyle.row,sources.filter{it.pin.getString("profile")=="K01"}.map{it.row},profile,exact,signal)){
                "The exact admitted subordinate style detail law is unavailable"
            }
        }
        subordinateStyle?.let{detail->
            // The authored style still controls its normal scene grammar.
            // This measured subset only supplies local coarse residuals.
            context.put("subordinateStyleAuthority",detail.attachment)
        }
        return Prepared(rules,context,evidence,visualReferences,physicalReference,methodologySource,subordinateStyle)
    }
}
