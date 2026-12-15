package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec

/**
 * Payloads inside the existing Control Library consent exchange only. The
 * project key is an additional continuity check, NEVER a caller credential.
 * An installed Control signer check and a fresh owner decision remain mandatory.
 */
internal object NexusControlCreativeBrief {
    const val SCHEMA="asterion.control.library.e04-brief/1"
    const val STAGED="asterion.control.library.e04-brief/2"
    const val STAGED_RECEIPT="asterion.control.library.e04-delivery/2"
    const val TIMED="E04.mov"
    const val SIGN="asterion.control.library.v1.animation.brief\n"
    const val RETURN="asterion.control.library.v1.animation.receipt\n"
    const val RECEIPT="asterion.control.library.e04-delivery/1"
    const val SUBMIT="asterion.control.library.v1.request_animation"
    const val RESULT="asterion.control.library.v1.request_animation_result"
    const val EDIT="E04.edit"
    const val MOVIE="E04.apng"
    private val p=NexusCorpusProtocol
    private val id=Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
    // This is a bounded Activity message, not a way to send content bytes.
    private const val IPC_BYTES=96*1024
    private val exactPins=listOf("profile","namespace","revision","sha256","manifestChunk")
    data class Request(val wire:String,val body:JSONObject,val key:String,val digest:String,val project:String,
        val request:String,val sequence:String,val feedback:JSONObject?,val shots:List<E04Shot>,val sources:List<JSONObject>,val staging:NexusControlStaging?=null){
        val timed get()=staging?.timed==true
        val projectKey get()=p.digest(body.getString("owner")+":"+body.getString("signer")+":"+project)
        val version get()=body.getInt("revision")
        fun scope()=JSONObject().apply{
            for(field in listOf("project","owner","signer","scope","engine","engineVersion","target"))
                put(field,body.getString(field))
            put("key",key)
        }
        fun plan(local:String,prior:E04Take?,bindings:Map<String,NexusControlStaging.Input> = emptyMap()):E04Take{
            val target=feedback?.getString("shot")
            require((target==null)==(prior==null))
            val base=E04Take(project=local,sequence=sequence,name=body.getString("name"),parent=prior?.let{p.digest(it.json())},
                seed=body.getString("seed"),fps=body.getInt("fps"),shots=shots,knowledge=sources.map{it.getString("sha256")},
                recall=body.getDouble("recall"),reviseOnly=target,brief=digest,
                repair=feedback?.optJSONObject("repair")?.let{E04Repair.read(it)},shotMotion=body.has("motionClock"))
            val take=if(staging==null){require(bindings.isEmpty());base}else staging.applyTo(base,bindings)
            if(prior!=null){
                take.checkTarget(prior)
                require(prior.shots!=take.shots){"A correction must change the specified shot"}
            }
            return take.also{it.check()}
        }
        fun verifyPins(rows:List<JSONObject>){
            require(rows.size==sources.size)
            for(source in sources)require(rows.count{it.matchesPin(source)}==1){"Exact project Knowledge unavailable"}
        }
    }

    private fun JSONObject.matchesPin(other:JSONObject)=exactPins.all{get(it)==other.get(it)}
    fun JSONObject.clean(key:String):String{
        val value=p.text(this,key,IPC_BYTES)
        require(value.none{it.isISOControl()||it.category==CharCategory.FORMAT||
            it.category==CharCategory.LINE_SEPARATOR||it.category==CharCategory.PARAGRAPH_SEPARATOR})
        return value
    }
    fun JSONObject.fields(vararg names:String){require(keys().asSequence().toSet()==names.toSet()){"Unsupported or missing brief field"}}
    fun parseWire(raw:String):JSONObject{
        require(raw.length in 1..IPC_BYTES)
        val bytes=p.utf8(raw)
        require(bytes.size<=IPC_BYTES&&String(bytes,Charsets.UTF_8)==raw)
        // Reject extreme structure before passing untrusted data to org.json.
        var quote=false;var escape=false;var depth=0
        for(ch in raw){
            when{
                escape->escape=false
                quote&&ch=='\\'->escape=true
                ch=='"'->quote=!quote
                !quote&&(ch=='{'||ch=='[')->require(++depth<=8)
                !quote&&(ch=='}'||ch==']')->require(--depth>=0)
                !quote->require(!ch.isWhitespace()&&ch!='\''&&ch!='/'&&ch!='#')
            }
        }
        require(depth==0&&!quote&&!escape)
        return JSONObject(raw).also{require(p.canonical(it)==raw){"Use canonical Control Library JSON"}}
    }

    fun verify(envelope:JSONObject,domain:String):String{
        envelope.fields("body","publicKey","signature")
        fun bytes(name:String,maximum:Int):ByteArray{
            val hex=envelope.get(name) as String
            require(hex.length in 2..maximum&&hex.length%2==0&&hex.all{it in "0123456789abcdef"})
            return NexusAnimationSequence.unpack(hex,hex.length/2)
        }
        val encoded=bytes("publicKey",256)
        val key=KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded)) as ECPublicKey
        val params=AlgorithmParameters.getInstance("EC").apply{init(ECGenParameterSpec("secp256r1"))}
            .getParameterSpec(ECParameterSpec::class.java)
        require(key.encoded.contentEquals(encoded)&&key.params.order==params.order&&key.params.curve==params.curve&&
            key.params.generator==params.generator&&key.params.cofactor==params.cofactor)
        val message=p.utf8(domain+p.canonical(envelope.getJSONObject("body")))
        require(Signature.getInstance("SHA256withECDSA").run{
            initVerify(key);update(message);verify(bytes("signature",160))
        }){"Invalid project signature"}
        return NexusAnimationSequence.sha(encoded)
    }

    fun constraints()=JSONObject().put("format","image/apng").put("editable","nexus.e04-shot-list/1")
        .put("grid","learned-native").put("clock","1/fps").put("audio","none")
        .put("projection","perspective-z0-plane/1").put("axes","x-right:y-down:z-forward")
        .put("units","half-image-height").put("angles","degrees").put("color","unprofiled-rgba8-straight")
        .put("playCount",1).put("performance","measure-in-engine")

    fun parse(who:ControlPrincipal,wire:String):Request {
        val envelope=parseWire(wire)
        val key=verify(envelope,SIGN)
        val body=envelope.getJSONObject("body")
        val feedback=if(body.get("action")=="revise-shot")body.getJSONObject("feedback") else null
        val names=listOf("schema","project","owner","signer","scope","engine","engineVersion","target","usage","action",
            "authorization","sequence","name","request","seed","revision","fps","recall","shots","knowledge","constraints","acceptance")
        val extended=body.get("schema")==STAGED
        val clock=extended&&body.has("motionClock")
        if(clock)require(body.get("motionClock")==E04Take.MOTION_CLOCK)
        val expected=if(extended)names+listOf("assets","placements")+listOfNotNull("motionClock".takeIf{clock})else names
        body.fields(*(if(feedback==null)expected else expected+"feedback").toTypedArray())
        require((extended||body.get("schema")==SCHEMA)&&body.get("owner")==who.packageName&&body.get("signer")==who.signerSha256)
        val project=body.clean("project").also{require(id.matches(it))}
        val request=body.clean("request").also{require(p.uuid.matches(it))}
        val sequence=body.clean("sequence").also{require(p.uuid.matches(it))}
        for(field in listOf("name","seed","scope","engine","engineVersion","target","usage","acceptance"))body.clean(field)
        require(body.get("authorization")=="prepare-private-plan-only")
        val revision=body.get("revision") as Int
        if(feedback==null)require(body.get("action")=="create"&&revision==1)
        else{
            require(revision>=2)
            val fields=listOf("parent","delivery","asset","integration","shot","diagnostics","observed","violated","correction")
            if(extended&&feedback.has("repair")){
                feedback.fields(*(fields+"repair").toTypedArray())
                E04Repair.read(feedback.getJSONObject("repair"))
            }else feedback.fields(*fields.toTypedArray())
            for(field in listOf("parent","delivery","asset","integration"))require(p.sha.matches(feedback.clean(field)))
            for(field in listOf("diagnostics","observed","violated","correction"))feedback.clean(field)
            require(p.uuid.matches(feedback.clean("shot")))
        }
        require(body.get("fps") is Int&&body.getInt("fps") in 1..65535)
        require(body.get("recall") is Number&&body.getDouble("recall") in 0.0..1.0)
        val cuts=body.getJSONArray("shots")
        val shots=List(cuts.length()){index->
            val row=cuts.getJSONObject(index)
            // Do not accept owner-local asset selectors or hidden staging
            // from remote producers. Staged inputs use the prior receipts below.
            val fields=mutableListOf("id","instruction","frames","from","to","ease")
            if(extended){
                if(row.has("cameraKeys"))fields.add("cameraKeys")
                if(row.has("transport"))fields.add("transport")
                if(row.has("focus")){
                    require(p.uuid.matches(row.clean("focus")))
                    fields.add("focus")
                }
            }
            row.fields(*fields.toTypedArray())
            row.clean("instruction")
            val shot=E04Shot.read(row)
            require(p.same(row,shot.json())){"Shot, lens or duration unsupported"}
            // The signed target must match a placement. It is resolved
            // against actual retained assets before approval, then again
            // at render and delivery.
            // Opening and closing drawings, like camera targets, are
            // resolved only from the signed same-project placements.
            shot.copy(focus=null,transport=null).check()
            shot
        }
        require(shots.isNotEmpty()&&shots.distinctBy{it.id}.size==shots.size)
        val selected=body.getJSONArray("knowledge")
        val sources=List(selected.length()){i->
            val row=selected.getJSONObject(i)
            row.fields(*(exactPins+listOf("scope","license","provenance")).toTypedArray())
            require(row.getString("profile") in setOf("K01","K02","K03","K04","K06")&&p.uuid.matches(row.clean("namespace")))
            for(field in listOf("revision","sha256","manifestChunk"))require(p.sha.matches(row.clean(field)))
            require(row.get("scope")=="condition-this-sequence-only")
            row.clean("license");row.clean("provenance")
            row
        }
        val unique=if(clock)sources.filterNot{it.get("profile")=="K06"}else sources
        if(clock)require(unique.size<sources.size){"A shot clock requires a Motion study"}
        require(unique.distinctBy{it.getString("profile")}.size==unique.size)
        require(sources.distinctBy{it.getString("namespace")}.size==sources.size)
        val staging=if(extended)NexusControlStaging.parse(body,shots) else null
        require(p.same(body.getJSONObject("constraints"),staging?.constraints()?:constraints())){
            "The requested codec, projection or timing is not supported for these inputs"
        }
        return Request(wire,body,key,p.digest(body),project,request,sequence,feedback,shots,sources,staging)
    }
}
