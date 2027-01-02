package com.asterion.nexus

import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject

/** E09's full-corpus Artwork closure is not the historical phone Genesis
 * checkpoint. Read its own signed mechanisms and actual acquired parameter
 * descriptors, instead of fabricating the old initialOwnedAcquisition record.
 * This is structural reopening only; publication needs the separate actual
 * Creator review receipt. */
internal object NexusE09ArtworkAdmission {
    private val p=NexusCorpusProtocol
    val publishedProfiles=(1..9).map{"E0"+it}.toSet()
    fun publicationSchema(profile:String)=when(profile){
        "E03"->"nexus.independently-published-geometry/1"
        "E04"->"nexus.independently-published-animation/1"
        "E05"->"nexus.independently-published-sound/1"
        "E06"->"nexus.independently-published-voice/1"
        "E07"->"nexus.independently-published-writing/1"
        "E08"->"nexus.independently-published-analysis/1"
        "E09"->"nexus.independently-published-creator/1"
        "E01","E02"->"nexus.independently-published-artwork/1"
        else->error("Unsupported independently published Executable")
    }
    private val weighted=setOf("context","source-encode","decode","flow","flow-source","native-construction","edit-localization","analytic-drawing")
    private fun descriptor(row:JSONObject):String{
        val sha=row.getString("sha256");val bytes=row.getLong("bytes");val shape=row.getJSONArray("shape")
        require(p.sha.matches(sha)&&row.getString("dtype") in setOf("f32le","<f4")&&bytes>0L&&shape.length()>0)
        var expected=4L
        for(i in 0 until shape.length()){
            val axis=shape.get(i);require(axis is Int||axis is Long);val n=shape.getLong(i);require(n>0&&expected<=bytes/n);expected*=n
        }
        require(expected==bytes)
        val chunks=row.getJSONArray("chunks");require(chunks.length()>0)
        var remaining=bytes
        for(i in 0 until chunks.length()){
            val chunk=chunks.getJSONObject(i);val count=chunk.getLong("bytes")
            require(p.sha.matches(chunk.getString("chunk"))&&chunk.getInt("kind")==6&&count in 1..remaining);remaining-=count
        }
        require(remaining==0L)
        return p.digest(JSONObject().put("sha256",sha).put("bytes",bytes).put("shape",shape).put("chunks",chunks))
    }
    internal fun acquiredHead(body:JSONObject,program:JSONObject,profile:String="E01",
                              inventory:NexusExecutableParameterInventory?=null):String{
        require(profile in setOf("E01","E02","E03","E04","E05"))
        require(body.getString("origin")=="asterion-developed"&&body.getString("acquisitionState")=="trained_candidate"&&
            body.getString("abi")=="asterion.native/1"&&body.getJSONArray("effects").length()==0)
        val assets=body.getJSONArray("acquiredAssets");require(assets.length()>0)
        val models=mutableSetOf<String>();val expected=mutableSetOf<String>()
        for(i in 0 until assets.length()){
            val asset=assets.getJSONObject(i);val model=asset.getString("model")
            require(p.sha.matches(model)&&asset.getString("origin")=="asterion-developed"&&asset.getString("profile")==profile&&asset.getString("state") in setOf("trained_candidate","accepted"))
            val lineage=asset.getJSONObject("acquisition")
            require(lineage.getLong("updates")>0&&lineage.getJSONArray("evidence").length()>0&&lineage.getJSONArray("objectives").length()>0)
            models.add(model);expected.add(descriptor(asset.getJSONObject("descriptor")))
        }
        val actual=mutableSetOf<String>()
        for(part in listOf(program)+listOf("field","encoder","forward").mapNotNull{program.optJSONObject(it)})
            part.optJSONObject("parameters")?.let{parameters->for(k in parameters.keys())actual.add(descriptor(parameters.getJSONObject(k)))}
        require(expected==actual&&actual.isNotEmpty()&&models.size==1){"Acquired Artwork parameter descriptors do not match the actual signed head"}
        if(inventory!=null){
            for(part in listOf(program)+listOf("field","encoder","forward").mapNotNull{program.optJSONObject(it)})
                part.optJSONObject("parameters")?.let{parameters->for(k in parameters.keys()){
                    val row=parameters.getJSONObject(k)
                    inventory.add(models.single(),row.optString("owned_name",k).removePrefix("parameter/"),
                        row.getString("sha256"),row.getLong("bytes"))
                }}
        }
        return models.single()
    }
    fun requirePublication(proof:JSONObject,pin:NexusPrivateReviewSource.Binding){
        val schema=publicationSchema(pin.profile)
        require(proof.getString("schema")==schema&&pin.profile in publishedProfiles&&
            proof.getString("namespace")==pin.namespace&&proof.getString("revision")==pin.revision&&proof.getString("candidateSha256")==pin.sha&&
            proof.getLong("bytes")==pin.bytes&&p.sha.matches(proof.getString("routeDigest"))&&p.sha.matches(proof.getString("producerRevision")))
        val actual=proof.getJSONObject("verification")
        require(actual.getBoolean("independent")&&actual.getBoolean("actualExecution")&&actual.getString("candidateRevision")==pin.revision&&
            actual.getString("candidateSha256")==pin.sha&&actual.getString("verifierNamespace")!=pin.namespace&&
            actual.getString("verifierNamespace")!=proof.getString("producerNamespace"))
        val witnesses=actual.getJSONObject("witnesses")
        require(witnesses.length()>0&&witnesses.keys().asSequence().all{witnesses.getJSONObject(it).getString("verdict")=="true"})
    }
    fun inspect(native:NativePackage,pin:NexusPrivateReviewSource.Binding,manifest:String,
                inventory:NexusExecutableParameterInventory?=null,inspectedOperations:MutableSet<String>?=null):String{
        require(pin.profile in publishedProfiles&&p.sha.matches(manifest))
        fun query(op:String,configure:(JSONObject)->Unit):JSONObject{
            val q=JSONObject().put("method","nativeQuery").put("operation",op).put("namespace",pin.namespace).put("revision",pin.revision)
            configure(q)
            return JSONObject(native.request(q.toString())).also{require(it.getBoolean("complete")&&it.getString("namespace")==pin.namespace&&it.getString("revision")==pin.revision)}
        }
        val meta=query("manifestMetadata"){it.put("manifestChunk",manifest)}
        require(meta.getString("manifestChunk")==manifest&&meta.getString("profile")==pin.profile)
        val exports=meta.getJSONObject("exports")
        fun record(kind:String,id:String,type:String):JSONObject{
            require(id.startsWith(pin.namespace+":"))
            val rows=query("get"){it.put("kind",kind).put("id",id).put("limit",1)}.getJSONArray("records")
            require(rows.length()==1);val row=rows.getJSONObject(0)
            require(row.getString("id")==id&&row.getString("type")==type)
            return row.getJSONObject("payload")
        }
        val root=record("objects",exports.getJSONObject("asterion.profile").getString("object"),"asterion:profile")
        val operations=root.getJSONObject("operations")
        fun mechanism(name:String,type:String):JSONObject{
            val exported=exports.getJSONObject(name).getString("object")
            require(operations.getString(name)==exported)
            return record("mechanisms",exported,type).also{inspectedOperations?.add(name)}
        }
        if(pin.profile in setOf("E06","E07","E08","E09")){
            // The independently acquired corpus format is not automatically
            // the phone sequence ABI. Admit only an exact signed phone route
            // with enrolled learned dispatches, no invented Genesis records or
            // implicit E07 dependency. Other published packages remain intact.
            val metadata=JSONObject().put("profile",pin.profile).put("namespace",pin.namespace)
                .put("revision",pin.revision).put("manifestChunk",manifest)
            val observation=NexusInitialRoutes.observe(metadata,inventory,native::request)
            val actual=checkNotNull(observation.executable)
            inspectedOperations?.addAll(observation.operations.keys)
            val acquisition=root.getJSONObject("data").getJSONObject("initialOwnedAcquisition")
            val role=NexusJointActivation.operation(pin.profile)
            require(exports.keys().asSequence().filter{it.startsWith("produce/")}.toList()==listOf(role))
            val production=root.getJSONObject("content").getJSONArray("executable.production")
            require(production.length()==1)
            val card=record("objects",production.getString(0),"owned:production-interface")
            val actions=card.getJSONObject("actions")
            val selected=if(pin.profile=="E07")actions.optString("produce")else actions.getJSONObject("produce").getString("operation")
            require(actions.length()==1&&selected==role&&card.getString("mechanism")==exports.getJSONObject(role).getString("object"))
            if(pin.profile!="E07"){
                val direct=when(pin.profile){"E06"->"directVoiceOnly";"E08"->"directRecognitionOnly";else->"directCreatorOnly"}
                require(acquisition.optBoolean(direct)&&acquisition.optString("requestInterpreter")=="not-included"&&
                    !acquisition.has("requestResolver")&&!exports.has("asterion.request.resolve"))
                if(pin.profile=="E06")require(exports.has("plan/voice"))
            }
            return p.digest(JSONObject().put("candidate",pin.sha).put("revision",pin.revision)
                .put("manifest",manifest).put("model",actual.model).put("selector",actual.selector)
                .put("dispatch",actual.dispatch).put("primary",actual.primary).put("weighted",actual.weighted).put("operation",role))
        }
        if(pin.profile=="E05"){
            // Reopen the actual acquired acoustic heads, not a legacy
            // Genesis certificate or a successful-looking output fixture.
            val labels=exports.keys().asSequence().filter{it.startsWith("owned/")&&it.endsWith("/flow-continuation")}
                .map{it.removePrefix("owned/").removeSuffix("/flow-continuation")}.toList()
            require(labels.size==1)
            val label=labels.single();val models=linkedSetOf<String>();val roster=JSONArray()
            val graphs=linkedMapOf<String,JSONObject>()
            val roles=listOf("context","source-audio-context","decode","native-construction","structure","long-form","score-context","flow","flow-continuation")
            for(role in roles){
                val name="owned/$label/$role";val body=mechanism(name,"owned:learned-closure")
                val program=record("objects",body.getString("program"),"owned:constructed-program")
                models.add(acquiredHead(body,program,"E05",inventory));graphs[role]=program;roster.put(JSONObject().put("operation",name).put("body",body.getString("bodySha256")))
            }
            require(models.size==1)
            for(name in listOf("owned/$label/score-tokens","owned/$label/wav","produce/sound")){
                val body=mechanism(name,"owned:program-closure")
                require(body.getString("origin")=="asterion-developed"&&body.getString("acquisitionState")=="source-constructed"&&body.getJSONArray("effects").length()==0)
                roster.put(JSONObject().put("operation",name).put("body",body.getString("bodySha256")))
            }
            val production=root.getJSONObject("content").getJSONArray("executable.production")
            require((0 until production.length()).any{i->
                val card=record("objects",production.getString(i),"owned:production-interface")
                card.optJSONObject("actions")?.optJSONObject("produce")?.optString("operation")=="produce/sound"&&card.optBoolean("nativeStateRetained")
            })
            val data=root.getJSONObject("data");val d=data.getJSONObject("soundSequence")
            require(d.getString("schema")=="asterion.sound-sequence/1"&&d.getInt("rate")==data.getJSONObject("ownedArchitecture").getInt("sample_rate"))
            val layout=NexusSoundEstimate.Edition(d.getInt("rate"),d.getInt("channels"),d.getInt("frames"),d.getInt("prefix"),d.getInt("score"),d.getInt("form"),null,true)
            val latent=JSONArray(listOf(1,d.getInt("latentChannels"),d.getInt("latentFrames")))
            fun shape(graph:JSONObject,port:String)=graph.getJSONObject("inputs").getJSONObject(port).getJSONArray("shape")
            fun same(a:JSONArray,b:JSONArray)=a.toString()==b.toString()
            require(same(shape(graphs.getValue("source-audio-context"),"media"),JSONArray(listOf(1,layout.channels,layout.window)))&&
                same(shape(graphs.getValue("decode"),"latent"),latent))
            for(role in listOf("flow","flow-continuation"))require(same(shape(graphs.getValue(role).getJSONObject("field"),"state"),latent))
            require(same(shape(graphs.getValue("flow-continuation").getJSONObject("field"),"source"),latent))
            val wav=mechanism("owned/$label/wav","owned:program-closure")
            val codec=record("objects",wav.getString("program"),"owned:constructed-program")
            require(codec.getInt("sampleRate")==layout.rate&&codec.getString("format")=="wav"&&codec.getString("layout")=="NCT")
            return p.digest(JSONObject().put("candidate",pin.sha).put("revision",pin.revision).put("models",JSONArray(models.toList())).put("heads",roster))
        }
        if(pin.profile=="E03"){
            // A reviewed full Geometry file may have several resource profiles
            // and auxiliary modeling tools. Select actual principal cards,
            // not the old fixed-strip producer or a preview-only attachment.
            val production=root.getJSONObject("content").getJSONArray("executable.production")
            val names=exports.keys().asSequence().toSet()
            val cards=(0 until production.length()).map{i->
                record("objects",production.getString(i),"owned:production-interface")
            }
            val candidates=cards.mapNotNull{card->NexusGeometryProduction.productionCard(card,names)?.let{it to card}}
            require(candidates.isNotEmpty()){"The reviewed Geometry file has no full editable-surface producer"}
            val roster=JSONArray();val models=linkedSetOf<String>()
            for((route,card) in candidates){
                val label=route.operation.removePrefix("produce/")
                val roles=linkedSetOf("context","reference-fields","surface","reference-correspondence","rig-construction","depth-fields")
                val hierarchy=listOf("assembly-layout","assembly-page").filter{exports.has("owned/$label/$it")}
                require(hierarchy.size in setOf(0,2)){"A learned editable hierarchy needs both its signed layout and component heads"}
                roles.addAll(hierarchy)
                val articulated=listOf("articulated-layout","articulated-page").filter{exports.has("owned/$label/$it")}
                require(articulated.size in setOf(0,2)){"A learned articulated hierarchy needs its signed global joint and local weighted surface heads"}
                roles.addAll(articulated)
                if(card.getJSONObject("resourceProfile").optJSONObject("texture")!=null)
                    roles.addAll(listOf("texture-material","texture-flow","texture-decode"))
                val headModels=linkedSetOf<String>()
                for(role in roles){
                    val name="owned/$label/$role"
                    val body=mechanism(name,"owned:learned-closure")
                    val program=record("objects",body.getString("program"),"owned:constructed-program")
                    headModels.add(acquiredHead(body,program,"E03",inventory))
                    roster.put(JSONObject().put("operation",name).put("body",body.getString("bodySha256")))
                }
                require(headModels.size==1)
                models.add(headModels.single())
                val body=mechanism(route.operation,"owned:program-closure")
                require(body.getString("origin")=="asterion-developed"&&body.getString("acquisitionState")=="source-constructed"&&body.getJSONArray("effects").length()==0)
                val program=record("objects",body.getString("program"),"owned:constructed-program")
                require(program.getString("schema")=="asterion.program/1")
                for(role in listOf("glb","inspect-glb")){
                    val codec=mechanism("owned/$label/$role","owned:program-closure")
                    require(codec.getString("origin")=="asterion-developed"&&codec.getString("acquisitionState")=="source-constructed")
                    roster.put(JSONObject().put("operation","owned/$label/$role").put("body",codec.getString("bodySha256")))
                }
                roster.put(JSONObject().put("operation",route.operation).put("body",body.getString("bodySha256")))
            }
            return p.digest(JSONObject().put("candidate",pin.sha).put("revision",pin.revision)
                .put("models",JSONArray(models.toList())).put("heads",roster))
        }
        val labels=exports.keys().asSequence().filter{it.startsWith("owned/")&&it.endsWith("/flow-source")}
            .map{it.removePrefix("owned/").removeSuffix("/flow-source")}.toList()
        require(labels.isNotEmpty())
        val models=linkedSetOf<String>();val roster=JSONArray()
        for(label in labels){
            val headModels=linkedSetOf<String>()
            // Existing accepted image review digests deliberately retain
            // their historic roster. New stochastic detail editions carry
            // the full codec detail roster from their first comparison.
            val independentImageRoles=if(exports.has("owned/$label/detail-flow"))
                listOf("latent-detail","texture-detail","detail-flow").filter{exports.has("owned/$label/$it")}.toSet()
                else emptySet()
            val actualRoles=when(pin.profile){
                "E01"->weighted+independentImageRoles
                "E04"->setOf("context","native-construction","decode","flow","flow-source","source-encode","edit-localization","artwork-source","spatial-motion","spatial-scene","artwork-correspondence") + listOf("clip-encoder","spatial-rotation","spatial-translation").filter{exports.has("owned/$label/$it")}.toSet()
                else->(weighted-"analytic-drawing")+independentImageRoles
            }
            for(role in actualRoles.sorted()){
                val name="owned/$label/$role";val body=mechanism(name,"owned:learned-closure")
                val program=record("objects",body.getString("program"),"owned:constructed-program")
                headModels.add(acquiredHead(body,program,pin.profile,inventory));roster.put(JSONObject().put("operation",name).put("body",body.getString("bodySha256")))
            }
            require(headModels.size==1);models.add(headModels.single())
            val exporter=mechanism("owned/$label/export","owned:program-closure")
            require(exporter.getString("origin")=="asterion-developed"&&exporter.getString("acquisitionState")=="source-constructed")
        }
        for(name in if(pin.profile=="E04")listOf("produce/animation")else listOf("produce/image","produce/image-edit")){
            val body=mechanism(name,"owned:program-closure")
            require(body.getString("origin")=="asterion-developed"&&body.getString("acquisitionState")=="source-constructed"&&body.getJSONArray("effects").length()==0)
            val program=record("objects",body.getString("program"),"owned:constructed-program")
            require(program.getString("schema")=="asterion.program/1")
        }
        val production=root.getJSONObject("content").getJSONArray("executable.production")
        require((0 until production.length()).any{i->
            val body=record("objects",production.getString(i),"owned:production-interface")
            if(pin.profile=="E04"){
                val e=body.optJSONArray("extent")
                body.optJSONObject("actions")?.optJSONObject("produce")?.optString("operation")=="produce/animation"&&
                    body.optBoolean("nativeStateRetained")&&body.optInt("contextCapacity")>2&&e?.length()==3&&
                    e.getInt(0)>=4&&e.getInt(1)>0&&e.getInt(2)>0
            }else body.optJSONObject("actions")?.optJSONObject("produce")?.optString("operation")=="produce/image"&&
                body.optJSONObject("gridCorrection")?.optString("operation")=="produce/image-edit"&&body.optBoolean("nativeStateRetained")
        }){"The signed learned Artwork has no actual ordinary production interface"}
        return p.digest(JSONObject().put("candidate",pin.sha).put("revision",pin.revision).put("models",JSONArray(models.toList())).put("heads",roster))
    }
}
