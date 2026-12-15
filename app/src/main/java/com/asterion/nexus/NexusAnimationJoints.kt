package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

/** Two anchors in original source-art coordinates. E04 places the child
 * at the parent's depth in world space. A local roll and height edit will
 * not detach it. Translation and depth tracks are retained for detaching. */
internal data class E04Joint(val parent:String,val socket:E04Point,val pivot:E04Point,val bindHeight:Double,
                             val swing:E04Swing?=null){
    init{require(NexusCorpusProtocol.uuid.matches(parent)&&bindHeight.isFinite()&&bindHeight>0)}
    fun json()=JSONObject().put("parent",parent).put("socket",socket.json())
        .put("pivot",pivot.json()).put("bindHeight",bindHeight).put("swing",swing?.json())
    companion object{
        fun read(row:JSONObject):E04Joint{
            fun point(key:String):E04Point{
                val tuple=row.getJSONArray(key)
                require(tuple.length()==2)
                return E04Point(tuple.getDouble(0),tuple.getDouble(1))
            }
            return E04Joint(row.getString("parent"),point("socket"),point("pivot"),row.getDouble("bindHeight"),
                if(row.has("swing"))E04Swing.read(row.getJSONObject("swing"))else null)
        }

        /** No recursive walk, even on a long untrusted chain. */
        fun check(layers:List<E04Layer>){
            if(layers.none{it.joint!=null})return
            val entries=layers.associateBy{it.id}
            require(entries.size==layers.size)
            val solved=hashSetOf<String>()
            for(layer in layers){
                if(layer.id in solved)continue
                val visiting=hashSetOf<String>()
                var node=layer
                while(node.id !in solved){
                    require(visiting.add(node.id)){"A part cannot turn around itself or one of its children"}
                    val parent=node.joint?.parent?:break
                    node=requireNotNull(entries[parent]){"A hinge parent is missing from this shot"}
                }
                solved.addAll(visiting)
            }
        }

        fun candidates(layers:List<E04Layer>,child:String):List<E04Layer>{
            val children=layers.groupBy{it.joint?.parent}
            val blocked=hashSetOf(child)
            val queue=mutableListOf(child)
            var cursor=0
            while(cursor<queue.size){
                for(layer in children[queue[cursor++]].orEmpty())if(blocked.add(layer.id))queue.add(layer.id)
            }
            return layers.filterNot{it.id in blocked||it.hold!=null}
        }

        /** Keep source stack order, exact bind height and the ending pose
         * of every absent parent. Do not replace a parent already edited
         * by the owner in the current cut. */
        fun carry(before:List<E04Layer>,current:List<E04Layer>,id:String,
                  previousFrames:Int?=null,frames:Int?=null):List<E04Layer>{
            val entries=before.associateBy{it.id}
            val existing=current.mapTo(hashSetOf()){it.id}
            val wanted=hashSetOf<String>()
            // A closing grasp carries both branches (even if their joint
            // root is shared) and holds from frame zero in the new cut.
            // Already released props carry only their free closing pose.
            val hold=entries.getValue(id).hold?.let{h->
                if(h.end!=requireNotNull(previousFrames)-1)null
                else h.copy(start=0,end=requireNotNull(frames)-1)
            }
            for(start in listOfNotNull(id,hold?.a?.source,hold?.b?.source)){
                var next=start
                val path=hashSetOf<String>()
                while(next !in existing){
                    require(path.add(next))
                    if(!wanted.add(next))break
                    next=entries.getValue(next).joint?.parent?:break
                }
            }
            val moved=before.filter{it.id in wanted}.map{item->
                item.copy(path=listOf(item.path.last().copy(at=0)),pulse=null,hold=if(item.id==id)hold else null)
            }
            check(current+moved)
            E04Hold.check(current+moved,null)
            return moved
        }

        /** The only depth-page inputs are the fitted transforms of the
         * selected target and its ancestors. Do not copy the textures. */
        fun target(id:String?,layers:JSONArray):JSONObject?{
            if(id==null)return null
            val entries=HashMap<String,JSONObject>()
            for(i in 0 until layers.length()){
                val item=layers.getJSONObject(i)
                require(entries.put(item.getString("id"),item)==null)
            }
            fun motion(key:String):JSONObject{
                val row=requireNotNull(entries.remove(key)){"Repeated or unavailable camera target"}
                require(!row.has("hold")){"Track one of the holders rather than the held prop."}
                return JSONObject().put("id",key).put("ease",row.getBoolean("ease"))
                    .put("path",row.getJSONArray("path")).put("joint",row.optJSONObject("joint"))
                    .put("pulse",row.optJSONObject("pulse"))
            }
            val selected=motion(id)
            var next=selected
            val ancestors=JSONArray()
            while(next.has("joint")){
                next=motion(next.getJSONObject("joint").getString("parent"))
                ancestors.put(next)
            }
            if(ancestors.length()>0)selected.put("ancestors",ancestors)
            return selected
        }
    }
}

internal class E04JointWitness(private val parent:String){
    private var frames=0
    private var first:JSONArray?=null
    private var last:JSONArray?=null
    private var peak=0.0
    fun observe(row:JSONObject,count:Int){
        require(row.get("schema")==SCHEMA&&row.get("parent")==parent&&count>0&&row.getInt("frames")==count)
        fun point(key:String):JSONArray{
            val v=row.getJSONArray(key)
            require(v.length()==3&&(0..2).all{v.getDouble(it).isFinite()}&&v.getDouble(2)<=0.0)
            return JSONArray(List(3){v.getDouble(it)})
        }
        val opening=point("firstSocket")
        if(frames==0)first=opening
        last=point("lastSocket")
        val residual=row.getDouble("maximumError")
        require(residual.isFinite()&&residual>=0.0)
        peak=maxOf(peak,residual)
        frames=Math.addExact(frames,count)
    }
    fun finish(expected:Int):JSONObject{
        require(expected==frames&&frames>0)
        return JSONObject().put("schema",SCHEMA).put("parent",parent).put("frames",frames)
            .put("firstSocket",checkNotNull(first)).put("lastSocket",checkNotNull(last)).put("maximumError",peak)
    }
    companion object {
        const val SCHEMA="e04.planar-hinge/1"
        fun verified(row:JSONObject,parent:String,frames:Int)=E04JointWitness(parent).apply{
            observe(row,frames)
        }.finish(frames)
    }
}

@Composable internal fun AnimationJointEditor(shot:E04Shot,layer:E04Layer,enabled:Boolean,edit:(E04Layer)->Unit){
    if(shot.layers.size<2&&layer.joint==null)return
    var open by remember{mutableStateOf(false)}
    var socket by remember{mutableStateOf(true)}
    val link=layer.joint
    TextButton(enabled=enabled,onClick={open=!open}){
        Text(if(open)"Close hinge" else link?.let{"Hinged to "+it.parent.take(6)}?:"Attach to another layer")
    }
    if(!open)return
    val choices=remember(shot.layers,layer.id){E04Joint.candidates(shot.layers,layer.id)}
    if(choices.isEmpty()){
        Text("No other independent parent is available.")
    }else{
        Text("Choose a parent and tap the two points that meet. This part will turn and scale with the parent, at the same depth. Detach to restore its own position track.")
        LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
            items(choices,key={it.id}){candidate->
                FilterChip(link?.parent==candidate.id,{
                    if(link?.parent!=candidate.id){
                        val center=E04Point(0.5,0.5)
                        edit(layer.copy(joint=E04Joint(candidate.id,center,link?.pivot?:center,candidate.path.first().height,link?.swing)))
                        socket=true
                    }
                },label={Text(candidate.role+" · "+candidate.id.take(6))},enabled=enabled)
            }
        }
    }
    if(link==null)return
    val driven=layer.pulse?.channel=="hinge"
    TextButton(enabled=enabled&&!driven,onClick={edit(layer.copy(joint=null))}){Text("Detach part")}
    if(driven)Text("Unlink the cue response first to detach this hinge.")
    val parent=choices.firstOrNull{it.id==link.parent}?:return
    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        FilterChip(socket,{socket=true},enabled=enabled,label={Text("On parent")})
        FilterChip(!socket,{socket=false},enabled=enabled,label={Text("On this part")})
    }
    val point=if(socket)link.socket else link.pivot
    Text((if(socket)"Parent socket" else "Part pivot")+" · "+String.format("%.3f, %.3f",point.u,point.v))
    AnimationArtPoints(if(socket)parent else layer,enabled,edit,point){target->
        edit(layer.copy(joint=if(socket)link.copy(socket=target)else link.copy(pivot=target)))
    }
    Text("Hinge motion runs even when hidden. Roll and height remain editable. A flat hinge is not a 3D skeleton or a physical joint.")
    AnimationSwingEditor(layer,link,enabled,edit)
}
