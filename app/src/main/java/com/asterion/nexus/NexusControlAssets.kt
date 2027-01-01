package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File

/** Direct, reversible export of already produced, owner-selected content
 * in the same project as the signed request. Not a remote production API. */
internal object NexusControlAssets {
    const val ACTION="asterion.control.library.v1.request_asset"
    const val SIGN="asterion.control.library.v1.asset.brief\n"
    const val RETURN="asterion.control.library.v1.asset.receipt\n"
    const val REQUEST="asterion.control.library.asset-brief/1"
    const val RESPONSE="asterion.control.library.asset-delivery/1"
    const val MANIFEST="asset.receipt"
    private val p=NexusCorpusProtocol
    private val api=NexusControlCreativeBrief
    private val projects=NexusControlAnimation
    private val media=NexusCreativeMedia
    private val results=NexusIntegratedResults

    data class Request(val body:JSONObject,val key:String,val scope:JSONObject){
        val id=body.getString("request")
        val profile=body.getString("profile")
        val project=body.getString("project")
        val projectKey=p.digest(body.getString("owner")+":"+body.getString("signer")+":"+project)
        val slot=p.digest(projectKey+":"+body.getString("slot"))
        val digest=p.digest(body)
        val feedback=body.optJSONObject("feedback")
    }
    data class Offer(val request:Request,val local:List<Pair<String,String>>,val fixed:NexusIntegratedResults.Saved?)
    data class Selected(val saved:NexusIntegratedResults.Saved,val output:NexusCreativeMedia.Asset)

    fun parse(who:ControlPrincipal,raw:String):Request=with(api){
        val envelope=parseWire(raw)
        val signer=verify(envelope,NexusControlAssets.SIGN)
        val body=envelope.getJSONObject("body")
        val names=listOf("schema","project","owner","signer","scope","engine","engineVersion","target","usage","action",
            "authorization","slot","profile","request","direction","revision","license","provenance","constraints","acceptance","name")
        val revise=body.get("action")=="replace"
        body.fields(*(if(revise)names+"feedback" else names).toTypedArray())
        require(body.get("schema")==NexusControlAssets.REQUEST&&body.get("owner")==who.packageName&&body.get("signer")==who.signerSha256)
        require(body.get("authorization")=="request-owner-selected-export-only")
        require(body.clean("project").matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")))
        require(body.clean("name").matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,95}")))
        for(field in listOf("scope","engine","engineVersion","target","usage","license","provenance","direction","acceptance"))body.clean(field)
        for(field in listOf("request","slot"))require(p.uuid.matches(body.clean(field)))
        val profile=body.clean("profile")
        val constraints=body.getJSONObject("constraints")
        require(p.same(constraints,media.format(profile,constraints)))
        val revision=body.get("revision") as Int
        if(!revise)require(body.get("action")=="deliver"&&revision==1)
        else{
            require(revision>=2)
            val feedback=body.getJSONObject("feedback")
            val fields=listOf("parent","delivery","asset","integration","diagnostics","observed","violated","correction")
            if(feedback.has("voiceEdit")){
                require(profile=="E06")
                feedback.fields(*(fields+"voiceEdit").toTypedArray())
                val edit=feedback.getJSONObject("voiceEdit")
                edit.fields("phrase","policy")
                require(edit.get("policy")==NexusVoiceRetake.EDIT_POLICY&&(edit.get("phrase") as Int) in 1..1024)
            }else if(feedback.has("imageEdit")){
                require(profile in setOf("E01","E02"))
                feedback.fields(*(fields+"imageEdit").toTypedArray())
                NexusCanvasEditEvidence.crop(feedback.getJSONObject("imageEdit"),constraints.getInt("width"),constraints.getInt("height"))
            }else if(feedback.has("soundEdit")){
                require(profile=="E05")
                feedback.fields(*(fields+"soundEdit").toTypedArray())
                val edit=feedback.getJSONObject("soundEdit")
                edit.fields("section","policy")
                require(edit.get("policy")==NexusSoundRetake.POLICY&&(edit.get("section") as Int) in 1..128)
            }else if(feedback.has("writingEdit")){
                require(profile=="E07")
                feedback.fields(*(fields+"writingEdit").toTypedArray())
                val edit=feedback.getJSONObject("writingEdit")
                edit.fields("section","policy")
                require(edit.get("policy")=="replace-one-keep-other-passages/1"&&(edit.get("section") as Int)>0)
            }else feedback.fields(*fields.toTypedArray())
            for(field in listOf("parent","delivery","asset","integration"))require(p.sha.matches(feedback.clean(field)))
            for(field in listOf("diagnostics","observed","violated","correction"))feedback.clean(field)
        }
        val scope=JSONObject().put("key",signer)
        for(field in listOf("project","owner","signer","scope","engine","engineVersion","target"))
            scope.put(field,body.getString(field))
        NexusControlAssets.Request(body,signer,scope)
    }

    private fun at(c:Context,kind:String,key:String)=projects.at(c,kind,key)
    private fun claim(c:Context,q:Request)=at(c,"claims",p.digest(q.projectKey+":"+q.id))
    private fun receipt(c:Context,key:String):JSONObject{
        val signed=projects.load(at(c,"asset-deliveries",key))
        require(p.digest(signed)==key&&api.verify(signed,RETURN)==NexusAnimationSequence.sha(NexusExecutableKeys.operator().encoded))
        return signed.getJSONObject("body").also{require(it.getString("schema")==RESPONSE)}
    }
    private fun resolve(c:Context,link:JSONObject):Pair<NexusIntegratedResults.Saved,File>{
        val id=link.getString("id")
        val profile=link.getString("profile")
        val item=NexusIntegratedResults.Saved(id,profile,"",media.picker(profile),link.getString("file"),
            link.getLong("bytes"),link.getString("sha256"),0L)
        val selected=results.resolve(c,results.uri(c,item))
        val saved=selected.first
        require(item.sha==saved.sha&&item.bytes==saved.bytes&&saved.mime==item.mime&&
            saved.project==link.getString("local")&&saved.producer==link.getString("producer"))
        return selected
    }
    /** Metadata for a new use, never a resurrection of an expired read
     * grant. The exact same owner mapping, usage and previous signed delivery
     * must exist. The new brief still requires explicit owner confirmation. */
    fun bindAnimation(c:Context,q:NexusControlCreativeBrief.Request,local:String,signal:CancellationSignal,
                      delivery:Boolean):Map<String,NexusControlStaging.Input>{
        val staged=q.staging?:return emptyMap()
        // An asset-free v2 request can be the first project mapping. No
        // retained asset may resolve until that mapping was approved.
        if(!delivery&&staged.assets.isEmpty()){
            require(staged.uses.isEmpty())
            return emptyMap()
        }
        val mapping=projects.load(at(c,"projects",q.projectKey))
        require(mapping.getString("local")==local&&p.same(mapping.getJSONObject("scope"),q.scope()))
        return staged.assets.mapValues{(key,source)->
            signal.throwIfCanceled()
            val signed=receipt(c,key)
            val brief=signed.getJSONObject("brief")
            require(signed.get("issuer")==q.key&&signed.get("sha256")==source.get("sha256"))
            for(field in listOf("owner","signer","scope","project","engine","engineVersion","target","usage"))
                require(brief.get(field)==q.body.get(field))
            for(field in listOf("profile","slot","revision","license","provenance"))
                require(brief.get(field)==source.get(field))
            val digest=p.digest(brief)
            require(signed.getString("slot")==p.digest(q.projectKey+":"+brief.getString("slot")))
            require(projects.load(at(c,"asset-responses",digest)).getString("delivery")==key)
            val link=projects.load(at(c,"asset-links",key))
            require(link.get("local")==local&&link.get("brief")==digest)
            val original=projects.load(at(c,"claims",p.digest(q.projectKey+":"+brief.getString("request"))))
            require(p.same(original,link))
            val producer=signed.getJSONObject("dependencies").getJSONObject("producer")
            require(producer.get("sha256")==link.get("producer")&&producer.get("profile")==link.get("profile")&&
                link.get("profile")==source.get("profile"))
            val pin=NexusIntegratedResults.Saved(link.getString("id"),link.getString("profile"),"",
                media.picker(source.getString("profile")),link.getString("file"),link.getLong("bytes"),
                link.getString("sha256"),0L,local,producer.getString("namespace"),producer.getString("revision"),
                producer.getString("sha256"))
            val technical=signed.getJSONObject("technical")
            if(!delivery){
                val saved=resolve(c,link).first
                require(pin.copy(name=saved.name,created=saved.created)==saved)
                val item=media.examine(c,saved,local,signal)
                require(item.sha==signed.get("sha256")&&item.file.length()==signed.getLong("bytes")&&
                    p.same(item.format,technical)&&p.same(item.detail,signed.getJSONObject("dependencies"))){
                    "The previously exported input changed"
                }
            }
            val deps=signed.getJSONObject("dependencies")
            NexusControlStaging.Input(pin,technical,deps.optJSONObject("writing"),
                if(technical.opt("skin")==true)deps.getJSONObject("surface").getString("paletteSha256")else null)
        }
    }
    /** An earlier GLB delivery is a source witness, not a transferable grant.
     * Rejoin its private claim and current bytes before offering the motion. */
    private fun priorInput(c:Context,request:JSONObject,issuer:String,local:String,signal:CancellationSignal,pcm:Boolean):Selected{
        signal.throwIfCanceled()
        val key=request.getJSONObject("constraints").getString(if(pcm)"cueDelivery" else "sourceDelivery")
        val signed=receipt(c,key)
        if(pcm)NexusControlRigClip.requireCue(request,issuer,signed)
        else NexusControlRigClip.requireSource(request,issuer,signed)
        val before=signed.getJSONObject("brief")
        val scope=JSONObject().put("key",issuer)
        for(field in listOf("project","owner","signer","scope","engine","engineVersion","target"))
            scope.put(field,before.getString(field))
        val prior=Request(before,issuer,scope)
        val mapping=projects.load(at(c,"projects",prior.projectKey))
        require(mapping.get("local")==local&&p.same(mapping.getJSONObject("scope"),scope)&&signed.get("slot")==prior.slot)
        val link=projects.load(at(c,"asset-links",key))
        require(link.get("brief")==prior.digest&&link.get("local")==local&&link.get("profile")==prior.profile&&
            projects.load(at(c,"asset-responses",prior.digest)).get("delivery")==key&&p.same(projects.load(claim(c,prior)),link))
        val item=resolve(c,link).first
        val actual=media.examine(c,item,local,signal)
        require(actual.sha==signed.get("sha256")&&actual.file.length()==signed.getLong("bytes")&&
            p.same(actual.format,signed.getJSONObject("technical"))&&p.same(actual.detail,signed.getJSONObject("dependencies")))
        return Selected(item,actual)
    }
    private fun inspectOutput(c:Context,request:JSONObject,issuer:String,item:NexusIntegratedResults.Saved,
                              local:String,signal:CancellationSignal):NexusCreativeMedia.Asset=
        if(NexusControlRigClip.requested(request)){
            val rig=priorInput(c,request,issuer,local,signal,false)
            val pcm=if(request.getJSONObject("constraints").has("cueDelivery"))
                priorInput(c,request,issuer,local,signal,true)else null
            NexusControlRigClip.select(c,request,item,local,signal,rig,pcm)
        }else media.examine(c,item,local,signal)

    fun inspect(c:Context,who:ControlPrincipal,wire:String):Offer{
        val request=parse(who,wire)
        val mapping=at(c,"projects",request.projectKey)
        val permitted=if(mapping.exists()){
            val approved=projects.load(mapping)
            require(p.same(approved.getJSONObject("scope"),request.scope))
            projects.projects(c).filter{it.first==approved.getString("local")}.also{require(it.size==1)}
        }else projects.projects(c)
        require(permitted.isNotEmpty())
        val motion=NexusControlRigClip.requested(request.body)
        if(motion){
            require(mapping.isFile)
            val key=request.body.getJSONObject("constraints").getString("sourceDelivery")
            NexusControlRigClip.requireSource(request.body,request.key,receipt(c,key))
            val constraints=request.body.getJSONObject("constraints")
            if(constraints.has("cueDelivery"))NexusControlRigClip.requireCue(request.body,request.key,
                receipt(c,constraints.getString("cueDelivery")))
        }
        val origin=at(c,"asset-origins",request.slot)
        val feedback=request.feedback
        if(feedback==null){
            if(origin.exists())require(projects.load(origin).getString("brief")==request.digest)
        }else{
            require(mapping.exists()&&origin.isFile)
            val parent=receipt(c,feedback.getString("delivery"))
            val before=parent.getJSONObject("brief")
            require(parent.getString("slot")==request.slot&&parent.getString("issuer")==request.key&&
                parent.getString("sha256")==feedback.getString("asset")&&p.digest(before)==feedback.getString("parent")&&
                before.getInt("revision")==request.body.getInt("revision")-1)
            for(key in listOf("profile","usage","license","name"))require(before.get(key)==request.body.get(key))
            if(motion||NexusControlRigClip.requested(before))
                require(p.same(request.body.getJSONObject("constraints"),before.getJSONObject("constraints")))
            if(request.profile=="E03")require(request.body.getJSONObject("constraints").get("skin")==
                before.getJSONObject("constraints").get("skin"))
            // A sibling request may branch from this receipt, never mutate it.
        }
        val fixed=claim(c,request).takeIf{it.isFile}?.let{path->
            val link=projects.load(path)
            require(link.get("brief")==request.digest)
            resolve(c,link).first
        }
        return Offer(request,permitted,fixed)
    }

    /** Resolve an earlier signed delivery for local, owner-directed revision.
     * Never use a supplied path or an expired read token as authority. */
    internal fun predecessor(c:Context,q:Request,local:String,signal:CancellationSignal):Selected?{
        val feedback=q.feedback?:return null
        signal.throwIfCanceled()
        val mapping=projects.load(at(c,"projects",q.projectKey))
        require(mapping.get("local")==local&&p.same(mapping.getJSONObject("scope"),q.scope))
        val key=feedback.getString("delivery")
        val signed=receipt(c,key)
        val before=signed.getJSONObject("brief")
        val digest=p.digest(before)
        require(digest==feedback.get("parent")&&signed.get("issuer")==q.key&&signed.get("slot")==q.slot&&
            signed.get("sha256")==feedback.get("asset")&&before.getInt("revision")==q.body.getInt("revision")-1)
        for(field in listOf("owner","signer","project","slot","scope","engine","engineVersion","target","profile","usage","license","name"))
            require(q.body.get(field)==before.get(field))
        require(projects.load(at(c,"asset-responses",digest)).get("delivery")==key)
        val link=projects.load(at(c,"asset-links",key))
        require(link.get("local")==local&&link.get("brief")==digest&&link.get("profile")==q.profile)
        val claim=at(c,"claims",p.digest(q.projectKey+":"+before.getString("request")))
        require(p.same(projects.load(claim),link))
        val saved=resolve(c,link).first
        val output=inspectOutput(c,before,q.key,saved,local,signal)
        val expected=signed.getJSONObject("dependencies")
        val actual=if(q.profile=="E07"&&!expected.has("writing"))
            p.copy(output.detail).apply{remove("writing")}
        else output.detail
        require(saved.profile==q.profile&&saved.project==local&&output.sha==signed.get("sha256")&&
            output.file.length()==signed.getLong("bytes")&&p.same(output.format,signed.getJSONObject("technical"))&&
            p.same(actual,expected)){"The previous delivery no longer matches"}
        signal.throwIfCanceled()
        return Selected(saved,output)
    }

    fun select(c:Context,offer:Offer,project:String,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):Selected{
        val q=offer.request
        require(offer.local.any{it.first==project}&&saved.project==project&&saved.profile==q.profile&&
            (offer.fixed==null||saved==offer.fixed))
        val output=inspectOutput(c,q.body,q.key,saved,project,signal)
        require(p.same(output.format,q.body.getJSONObject("constraints"))){"The requested technical constraints do not match this item"}
        require(q.feedback?.getString("asset")!=output.sha){"Choose a changed result, not the same delivered bytes"}
        q.feedback?.optJSONObject("imageEdit")?.let{edit->
            val before=checkNotNull(predecessor(c,q,project,signal))
            val crop=NexusCanvasEditEvidence.crop(edit,output.format.getInt("width"),output.format.getInt("height"))
            NexusCanvasEditEvidence.verify(c,before.output,output,crop,signal)
        }
        q.feedback?.optJSONObject("voiceEdit")?.let{edit->
            val prior=checkNotNull(predecessor(c,q,project,signal))
            val original=NexusVoiceRetake.inspect(c,prior.saved,signal)
            val edited=NexusVoiceRetake.inspect(c,saved,signal)
            NexusVoiceRetake.verifyScopedEdit(original,edited,edit.getInt("phrase")-1,signal)
        }
        q.feedback?.optJSONObject("soundEdit")?.let{edit->
            val prior=checkNotNull(predecessor(c,q,project,signal))
            NexusSoundRetake.verify(c,prior.saved,saved,edit.getInt("section")-1,signal)
        }
        q.feedback?.optJSONObject("writingEdit")?.let{edit->
            val prior=checkNotNull(predecessor(c,q,project,signal))
            NexusWritingSequence.verifyProtected(prior,output,edit.getInt("section"),signal)
        }
        return Selected(saved,output)
    }

    private fun pins(c:Context,key:String,body:JSONObject):List<NexusControlSources.Pin>{
        val brief=body.getJSONObject("brief")
        val profile=brief.getString("profile")
        val label=brief.getString("project")
        val slot=body.getString("slot")
        val version=p.digest(body)
        val motion=NexusControlRigClip.requested(brief)
        require(p.same(brief.getJSONObject("constraints"),body.getJSONObject("technical")))
        val type=if(motion)NexusControlRigClip.TYPE else media.type(profile)
        val mime=if(motion)NexusAnimationRigClip.MIME else media.mime(profile)
        return listOf(
            NexusControlSources.Pin(version,MANIFEST,at(c,"asset-deliveries",key).length(),key,"application/json",
                label+" · asset receipt",slot,key),
            NexusControlSources.Pin(version,type,body.getLong("bytes"),body.getString("sha256"),
                mime,label+" · "+profile+if(motion)" joint motion" else " result",slot,key))
    }

    @Synchronized fun share(c:Context,offer:Offer,chosen:Selected,signal:CancellationSignal):List<ControlItem>{
        val q=offer.request
        val local=checkNotNull(chosen.saved.project)
        require(projects.projects(c).count{it.first==local}==1)
        val actual=select(c,offer,local,chosen.saved,signal)
        val saved=actual.saved;val output=actual.output
        require(output.sha==chosen.output.sha&&p.same(output.detail,chosen.output.detail))
        val id=claim(c,q)
        val link=JSONObject().put("brief",q.digest).put("local",local).put("id",saved.id).put("file",saved.file)
            .put("profile",saved.profile).put("producer",saved.producer).put("bytes",saved.bytes).put("sha256",saved.sha)
        projects.write(at(c,"projects",q.projectKey),JSONObject().put("scope",q.scope).put("local",local))
        projects.write(id,link)
        if(q.feedback==null)projects.write(at(c,"asset-origins",q.slot),JSONObject().put("brief",q.digest))
        val body=JSONObject().put("schema",RESPONSE).put("brief",q.body).put("issuer",q.key).put("slot",q.slot)
            .put("sha256",output.sha).put("bytes",output.file.length()).put("technical",output.format)
            .put("dependencies",output.detail).put("qualityAccepted",false).put("engineValidated",false).put("trainingAuthorized",false)
        val index=at(c,"asset-responses",q.digest)
        val key=if(index.exists())projects.load(index).getString("delivery")else{
            val signed=projects.prepareDelivery(c,"prepared-asset-deliveries",q.digest,RETURN,body,signal)
            val digest=p.digest(signed)
            projects.write(at(c,"asset-deliveries",digest),signed)
            projects.write(at(c,"asset-links",digest),link)
            digest
        }
        val archived=receipt(c,key)
        // A previously delivered text-only E07 receipt has no section
        // selector. Reissuing the identical read must not silently extend it.
        if(q.profile=="E07"&&!archived.getJSONObject("dependencies").has("writing")){
            body.put("dependencies",p.copy(output.detail).apply{remove("writing")})
        }
        require(p.same(archived,body))
        val checked=pins(c,key,body).map{pin->
            NexusControlSources.verify(c,pin){signal.throwIfCanceled()}
            ControlItem(pin.itemId,pin.revision,pin.sha256,pin.bytes,pin.type,pin.json().toString())
        }
        signal.throwIfCanceled()
        projects.write(index,JSONObject().put("delivery",key))
        return checked
    }

    fun open(c:Context,pin:NexusControlSources.Pin,check:()->Unit):NexusControlSources.Session{
        check()
        val key=pin.anchor
        val body=receipt(c,key)
        require(pin in pins(c,key,body))
        val link=projects.load(at(c,"asset-links",key))
        require(link.getString("brief")==p.digest(body.getJSONObject("brief")))
        val (item,file)=resolve(c,link)
        val producer=body.getJSONObject("dependencies").getJSONObject("producer")
        require(item.producer==producer.getString("sha256")&&item.revision==producer.getString("revision")&&
            item.namespace==producer.getString("namespace")&&item.profile==producer.getString("profile"))
        val source=when{
            pin.type==MANIFEST->at(c,"asset-deliveries",key)
            pin.type==NexusControlRigClip.TYPE->NexusAnimationRigClip.disclosed(c,item,body)
            item.profile=="E04"->{
                val binding=NexusIntegratedExecutables.retainedBinding(c,"E04",item.producer)
                val base=NexusAnimationTakes.base(c,binding)
                File(NexusAnimationTakes.directory(base,"movies"),pin.sha256)
            }
            else->file
        }
        require(source.isFile&&source.canonicalFile==source&&source.length()==pin.bytes)
        check()
        val rig=if(pin.type=="asset.E03"&&body.getJSONObject("technical").opt("skin")==true){
            NexusCreativeRig.reopen(file,item).also{
                require(p.same(body.getJSONObject("technical"),it.format)&&
                    p.same(body.getJSONObject("dependencies"),it.detail))
            }
        }else null
        val projection=if(pin.type=="asset.E03"&&rig==null){
            require(item.profile=="E03")
            NexusCreativeSurface.inspect(file,item.sha,null,check=check).also{
                require(p.same(body.getJSONObject("technical"),it.format)&&
                    p.same(body.getJSONObject("dependencies").getJSONObject("surface"),it.detail))
            }
        }else null
        return NexusControlSources.Session.sealAsset(source.inputStream(),pin,check,projection,rig,NexusControlSources.hashStorage(c)){
            require(source.isFile&&source.canonicalFile==source&&source.length()==pin.bytes&&
                file.isFile&&file.canonicalFile==file&&file.length()==item.bytes)
        }
    }
}
