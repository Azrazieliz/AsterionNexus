package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Identity rotations at bind are proven by the direct E03 interchange
 * reader. Keep the actual translations, hierarchy and inverse binds; do not
 * infer correspondence from order, a pose, bone lengths or a character name. */
internal class E04PivotTree private constructor(
    val parents:IntArray,private val xyz:DoubleArray,val diagonal:Double
){
    val count get()=parents.size
    fun point(joint:Int,axis:Int)=xyz[joint*3+axis]
    fun local(joint:Int,axis:Int)=point(joint,axis)-
        (if(parents[joint]<0)0.0 else point(parents[joint],axis))
    companion object{
        fun read(data:ByteArray,count:Int,check:()->Unit={}):E04PivotTree{
            require(count in 1..65536&&data.size==38*count)
            val input=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val parents=IntArray(count)
            val xyz=DoubleArray(count*3)
            var radius=0.0
            for(j in 0 until count){
                if(j%256==0)check()
                val parent=(input.short.toInt() and 65535)-1
                require(if(j==0)parent<0 else parent in 0 until j)
                parents[j]=parent
                for(d in 0..2){
                    val base=if(parent<0)0.0 else xyz[parent*3+d]
                    val value=base+input.double
                    require(value.isFinite())
                    xyz[3*j+d]=value
                    radius=maxOf(radius,abs(value-xyz[d]))
                }
                for(d in 0..2){
                    require(abs(xyz[j*3+d]+input.float.toDouble())<=2e-4){"The inverse bind is not the rest tree"}
                }
            }
            return E04PivotTree(parents,xyz,radius*2)
        }
    }
}

/** A proper signed diagonal basis D maps each authored rotation R to
 * D R D^-1. It preserves XYZ order, every winding and the original easing
 * at every sample (including implicit rest and hold). Axis swaps would
 * not commute with XYZ interpolation and are deliberately unsupported. */
internal enum class E04Basis(val x:Int,val y:Int,val z:Int){
    SAME(1,1,1), HALF_X(1,-1,-1), HALF_Y(-1,1,-1), HALF_Z(-1,-1,1);
    fun turn(angles:List<Double>)=listOf(x*angles[0],y*angles[1],z*angles[2]).map{if(it==0.0)0.0 else it}
    fun signs()=JSONArray(listOf(x,y,z))
}

/** Selected branches must contain all their parents. Never change a key on
 * the receiving rig; an occupied target pivot is a conflict, not a merge. */
internal data class E04PivotMap(val pairs:Map<Int,Int>,val basis:E04Basis){
    fun apply(from:E04PivotTree,to:E04PivotTree,source:E04Rig,target:E04Rig,frames:Int):E04Rig{
        require(source.joints==from.count&&target.joints==to.count&&frames>1)
        require(pairs[0]==0){"Pair the two roots first."}
        val taken=HashSet<Int>()
        for((a,b) in pairs){
            require(a in 0 until from.count&&b in 0 until to.count&&taken.add(b)){"Each pivot can be paired once."}
            require(a==0||pairs[from.parents[a]]==to.parents[b]){"Pair corresponding parents before their children."}
        }
        require(target.keys.none{it.joint in taken}){"Clear existing keys on the paired target pivots first."}
        require(target.smooth==source.smooth||target.keys.isEmpty()&&target.morph==null){
            "Match the two easing settings first to preserve other target motion."
        }
        val moved=source.keys.mapNotNull{key->
            val joint=pairs[key.joint]?:return@mapNotNull null
            E04PivotKey(joint,key.frame,basis.turn(key.angles))
        }
        require(moved.isNotEmpty()){"Pair at least one pivot with keys."}
        require((moved+target.keys).all{it.frame<frames}){"Keep every transferred key inside this shot."}
        return target.copy(smooth=source.smooth,keys=(target.keys+moved).sortedWith(compareBy({it.joint},{it.frame})))
    }
    fun json()=JSONObject().put("basis",basis.name).put("axes",basis.signs())
        .put("pairs",JSONArray(pairs.toSortedMap().map{(a,b)->JSONArray().put(a).put(b)}))
}

/** E04 retargeting is an owner-directed edit of the real local joint
 * tracks, not a new model or an authority to publish the donor. It captures
 * which curves were applied; subsequent ordinary edits are not silently
 * attributed to that transfer. No recording, shape, texture or root path
 * from the donor is copied. */
internal object NexusAnimationRemap{
    private val files=NexusIntegratedResults
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.private.e04-pivot-map/1"
    data class Choice(val id:String,val number:Int,val keys:Int,val model:String)
    data class Pairing(val from:E04PivotTree,val to:E04PivotTree,val source:E04Rig,val target:E04Rig,
                       val origin:String,val basis:JSONObject)
    private fun source(c:Context,project:String,saved:NexusIntegratedResults.Saved):NexusAnimationResult{
        require(project.isNotBlank()&&saved.project==project&&saved.profile=="E04"&&saved.mime=="image/apng")
        val (exact,file)=files.resolve(c,files.uri(c,saved))
        require(exact==saved)
        val meta=File(file.parentFile,"receipt.json")
        require(meta.canonicalFile==meta&&meta.isFile&&NexusJournalWire.admitLocal(meta.length(),copies=12))
        val plan=JSONObject(meta.readText()).getJSONObject("nativeResult").getString("plan")
        val pin=NexusIntegratedExecutables.retainedBinding(c,"E04",saved.producer)
        return files.sequence(c,pin,plan).also{
            require(it.saved==saved&&it.take.project==project&&it.take.brief==null&&!it.record.has("measuredProduction")){
                "Choose a local, unrestricted Animation take in this project."
            }
        }
    }
    fun choices(c:Context,project:String,saved:NexusIntegratedResults.Saved,frames:Int,fps:Int):List<Choice>{
        val result=source(c,project,saved)
        require(result.take.fps==fps){"Choose a take at "+fps+" fps. This one uses "+result.take.fps+" fps."}
        val observations=result.record.getJSONArray("shotEvidence")
        return result.take.shots.mapIndexedNotNull{i,shot->
            val mesh=shot.surface?:return@mapIndexedNotNull null
            val rig=mesh.skin?:return@mapIndexedNotNull null
            if(shot.frames!=frames||frames<2||rig.keys.isEmpty()||mesh.motionMap!=null||
                observations.getJSONObject(i).has("repair"))null else Choice(shot.id,i+1,rig.keys.size,mesh.sha)
        }
    }
    private fun model(mesh:E04Surface,proof:NexusCreativeRig)=JSONObject()
        .put("asset",mesh.id).put("result",mesh.result).put("file",mesh.file).put("sha256",mesh.sha)
        .put("bytes",mesh.size).put("namespace",mesh.namespace).put("revision",mesh.revision)
        .put("producer",mesh.producer).put("dependencies",p.digest(proof.detail))
        .put("palette",checkNotNull(mesh.skin).palette).put("joints",mesh.skin.joints)
    private fun reopen(c:Context,project:String,mesh:E04Surface,signal:CancellationSignal,
                       evidence:JSONObject?=null):Pair<E04PivotTree,JSONObject>{
        NexusPhoneBudget.ready(c,signal)
        val ref=NexusIntegratedResults.Saved(mesh.result,"E03","","model/gltf-binary",mesh.file,mesh.size,mesh.sha,0L)
        val (item,file)=files.resolve(c,files.uri(c,ref))
        require(item.profile=="E03"&&item.mime==ref.mime&&item.id==mesh.result&&item.file==mesh.file&&
            item.bytes==mesh.size&&item.sha==mesh.sha&&item.namespace==mesh.namespace&&item.revision==mesh.revision&&
            item.producer==mesh.producer&&item.project==project){"Restore both signed project models"}
        files.verify(file,item,signal)
        val proof=NexusCreativeRig.reopen(file,item)
        val rig=checkNotNull(mesh.skin)
        require(rig.matches(E04Rig.select(proof)))
        if(evidence!=null)require(p.same(evidence.getJSONObject("geometry"),proof.detail.getJSONObject("surface")))
        val packed=NexusAnimationSequence.unpack(proof.palette,rig.joints*38)
        return E04PivotTree.read(packed,rig.joints){signal.throwIfCanceled()} to model(mesh,proof)
    }
    fun inspect(c:Context,project:String,saved:NexusIntegratedResults.Saved,shot:String,
                target:E04Surface,frames:Int,fps:Int,signal:CancellationSignal):Pairing{
        NexusPhoneBudget.ready(c,signal)
        val result=source(c,project,saved)
        val index=result.take.shots.indexOfFirst{it.id==shot}
        require(index>=0&&frames>=2&&result.take.fps==fps)
        val donor=result.take.shots[index]
        val mesh=checkNotNull(donor.surface)
        val rig=checkNotNull(mesh.skin)
        val receiving=checkNotNull(target.skin)
        require(donor.frames==frames&&rig.keys.isNotEmpty()&&mesh.motionMap==null&&target.motionMap==null)
        require(mesh.sha!=target.sha){"Choose a different rig. For the same model, keep its actual keys."}
        val observed=result.record.getJSONArray("shotEvidence").getJSONObject(index)
        require(observed.get("id")==shot&&observed.getInt("frames")==frames&&!observed.has("repair"))
        val observation=observed.getJSONObject("surface")
        require(observation.get("id")==mesh.id&&observation.get("sha256")==mesh.sha)
        val checked=rig.publication(observation,mesh.followVertex,frames)
        files.verify(result.file,saved,signal)
        val (from,a)=reopen(c,project,mesh,signal,observation)
        val (to,b)=reopen(c,project,target,signal)
        val contract=JSONObject().put("schema",SCHEMA).put("project",project)
            .put("plan",result.record.getString("plan")).put("shot",shot).put("picture",saved.sha)
            .put("result",saved.id).put("producer",saved.producer).put("revision",saved.revision)
            .put("namespace",saved.namespace).put("pose",p.digest(checked))
            .put("frames",frames).put("fps",fps).put("source",a).put("target",b)
            .put("sourceCurves",p.digest(rig.json())).put("targetBefore",p.digest(receiving.json()))
            .put("motion","parent-local-xyz-degrees/1").put("clock","same-sample")
        return Pairing(from,to,rig,receiving,p.digest(contract),contract)
    }
    private fun receipt(c:Context,key:String):AtomicFile{
        require(p.sha.matches(key))
        val dir=NexusAnimationTakes.directory(c.noBackupFilesDir.canonicalFile,"nexus-animation")
        val file=File(NexusAnimationTakes.directory(dir,"pivot-maps"),key)
        require(file.canonicalFile==file)
        return AtomicFile(file)
    }
    private fun read(c:Context,project:String,mesh:E04Surface,id:JSONObject):JSONObject{
        val key=checkNotNull(mesh.motionMap)
        val signed=checkNotNull(NexusPhoneReview.load(receipt(c,key))){"Restore the signed local pivot mapping."}
        require(p.digest(signed)==key&&signed.get("schema")==SCHEMA&&signed.get("project")==project&&
            p.same(signed.getJSONObject("target"),id)&&signed.get("ownerApplied")==true&&signed.get("qualityAccepted")==false)
        return signed
    }
    fun confirm(c:Context,project:String,mesh:E04Surface,proof:NexusCreativeRig){
        if(mesh.motionMap!=null)read(c,project,mesh,model(mesh,proof))
    }
    fun review(c:Context,project:String,mesh:E04Surface,signal:CancellationSignal):JSONObject{
        val (_,id)=reopen(c,project,mesh,signal)
        return read(c,project,mesh,id)
    }
    fun transfer(c:Context,project:String,saved:NexusIntegratedResults.Saved,shot:String,target:E04Surface,
                 frames:Int,fps:Int,origin:String,mapping:E04PivotMap,signal:CancellationSignal):E04Surface=
        NexusPhoneBudget.exclusive(c,signal){
            val exact=inspect(c,project,saved,shot,target,frames,fps,signal)
            require(exact.origin==origin){"A model, cut or curve changed. Check the two rigs again."}
            val changed=mapping.apply(exact.from,exact.to,exact.source,exact.target,frames)
            val body=exact.basis.put("mapping",mapping.json()).put("applied",p.digest(changed.json()))
                .put("ownerApplied",true).put("qualityAccepted",false)
            val key=p.digest(body)
            val result=target.copy(skin=changed,motionMap=key)
            NexusPhoneBudget.ready(c,signal)
            val file=receipt(c,key)
            if(NexusPhoneReview.load(file)==null){
                require(NexusPhoneBudget.spendable(checkNotNull(file.baseFile.parentFile))>p.utf8(p.canonical(body)).size+4096L)
                NexusPhoneReview.save(file,body)
            }
            read(c,project,result,body.getJSONObject("target"))
            signal.throwIfCanceled()
            result
        }
}
