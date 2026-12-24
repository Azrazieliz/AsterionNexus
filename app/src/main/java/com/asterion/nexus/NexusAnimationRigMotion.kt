package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import kotlin.math.*

/** Project an independently acquired Motion law onto the actual E03 rest
 * tree. This is measured screen-space constrained rig animation, not an
 * inferred metric 3D capture. Only the observed plane is solved: no invented
 * depth, anatomical labels, arbitrary key poses or manually paired pivots. */
internal object NexusAnimationRigMotion {
    private data class Point(val x:Double,val y:Double){
        operator fun plus(other:Point)=Point(x+other.x,y+other.y)
        operator fun minus(other:Point)=Point(x-other.x,y-other.y)
        operator fun times(s:Double)=Point(x*s,y*s)
        fun norm()=hypot(x,y)
    }
    private data class Law(val fps:Int,val cyclic:Boolean,val strength:Double,val tracks:List<List<Point?>>){
        fun vector(frame:Int,p:Point):Point?{
            if(p.x !in 0.0..1.0||p.y !in 0.0..1.0)return null
            val row=tracks[frame];val x=(p.x*4-0.5).coerceIn(0.0,3.0);val y=(p.y*4-0.5).coerceIn(0.0,3.0)
            val ix=floor(x).toInt();val iy=floor(y).toInt()
            var sum=Point(0.0,0.0);var support=0.0
            for(dy in 0..1)for(dx in 0..1){val col=(ix+dx).coerceAtMost(3);val line=(iy+dy).coerceAtMost(3)
                val w=(if(dx==0)1-(x-ix) else x-ix)*(if(dy==0)1-(y-iy) else y-iy)
                val v=row[line*4+col]?:continue;sum+=v*w;support+=w}
            // Missing observations are not zero displacement. A location
            // with no supporting tracked region stays unresolved.
            return if(support>0.0)sum*(1.0/support) else null
        }
        fun trajectory(p:Point,check:()->Unit):List<Point>{
            val points=ArrayList<Point>(tracks.size+1);points.add(p)
            for(i in tracks.indices){check();val current=points.last();val delta=vector(i,current)?:break;points.add(current+delta)}
            return points
        }
        fun path(points:List<Point>,phase:Double):Point?{
            if(phase<=0.0)return points.first()
            val end=phase.coerceAtMost(tracks.size.toDouble());val i=floor(end).toInt()
            if(i>=points.size)return null
            val frac=end-i
            if(frac<=1e-12)return points[i]
            return if(i+1<points.size)points[i]+(points[i+1]-points[i])*frac else null
        }

    }
    private fun law(row:JSONObject):Law{
        val model=row.getJSONObject("model");require(model.getString("kind")=="Motion")
        val fps=model.getInt("fps");val strength=row.getDouble("strength")
        require(fps>0&&strength in 0.0..1.0)
        val frames=model.getJSONArray("tracks")
        val tracks=List(frames.length()){i->val frame=frames.getJSONArray(i);require(frame.length()==16)
            List(16){j->if(frame.isNull(j))null else frame.getJSONArray(j).let{a->
                require(a.length()==2);Point(a.getDouble(0),a.getDouble(1)).also{require(it.x.isFinite()&&it.y.isFinite())}
            }}}
        require(tracks.isNotEmpty());return Law(fps,model.optBoolean("cycle"),strength,tracks)
    }
    private fun unwrap(angle:Double,previous:Double):Double{
        var v=angle;while(v-previous>PI)v-=2*PI;while(v-previous< -PI)v+=2*PI;return v
    }

    /** Solve parent-local rotation from observed child directions. A single
     * planar orthographic correspondence constrains only the Z rotation;
     * other axes retain rest. Multiple child rays are reconciled by one
     * least-squares circular fit, preserving the actual bone hierarchy. */
    fun solve(tree:E04PivotTree,base:E04Rig,rules:List<JSONObject>,frames:Int,fps:Int,loop:Boolean,check:()->Unit={}):E04Rig{
        require(base.joints==tree.count&&base.keys.isEmpty()&&frames>=2&&fps>0)
        val laws=rules.map(::law).filter{it.strength>0.0}
        require(laws.isNotEmpty()){"Choose Motion Knowledge with an acquired screen-space law"}
        if(loop)require(laws.all{it.cyclic}){"The selected finite Motion has no observed closed cycle"}
        val minX=(0 until tree.count).minOf{tree.point(it,0)};val maxX=(0 until tree.count).maxOf{tree.point(it,0)}
        val minY=(0 until tree.count).minOf{tree.point(it,1)};val maxY=(0 until tree.count).maxOf{tree.point(it,1)}
        val span=max(maxX-minX,maxY-minY);require(span>1e-8){"The projected rest tree has no measurable joint separation"}
        val centerX=(minX+maxX)/2;val centerY=(minY+maxY)/2
        val rest=List(tree.count){i->Point(0.5+(tree.point(i,0)-centerX)/span*0.8,0.5-(tree.point(i,1)-centerY)/span*0.8)}
        val trajectories=laws.map{m->rest.map{point->m.trajectory(point,check)}}
        val children=List(tree.count){ArrayList<Int>()};for(i in 1 until tree.count)children[tree.parents[i]].add(i)
        val keys=ArrayList<E04PivotKey>();val prior=DoubleArray(tree.count);val world=DoubleArray(tree.count)
        var evidence=0L
        // Every selected law contributes measured displacement at the rest
        // location. Work is bounded by the actual source and shot clock,
        // never by a fixed demonstration frame count.
        for(frame in 0 until frames){
            check();val targets=List(tree.count){i->
                var sum=Point(0.0,0.0);var mass=0.0
                for((mi,m) in laws.withIndex()){
                    val phase=if(loop) m.tracks.size*frame.toDouble()/(frames-1) else if(m.cyclic)
                        (frame.toDouble()*m.fps/fps)%m.tracks.size
                    else m.tracks.size*frame.toDouble()/(frames-1)
                    val point=if(loop&&frame==frames-1)rest[i] else m.path(trajectories[mi][i],phase)?:continue
                    sum+=(point-rest[i])*m.strength;mass+=m.strength
                }
                if(mass>0.0)rest[i]+sum*(1.0/mass) else null
            }
            for(j in 0 until tree.count){
                val inherited=if(j==0)0.0 else world[tree.parents[j]]
                var cosine=0.0;var sine=0.0
                for(child in children[j]){
                    val a=rest[child]-rest[j];val u=targets[j]?:continue;val v=targets[child]?:continue;val z=v-u
                    if(a.norm()<1e-8||z.norm()<1e-8)continue
                    // Raster y axis points downward; local rig +Y upward.
                    val angle=atan2(-z.y,z.x)-atan2(-a.y,a.x)-inherited
                    val weight=a.norm()*z.norm();cosine+=cos(angle)*weight;sine+=sin(angle)*weight
                }
                val observed=hypot(cosine,sine)>1e-10
                val local=if(observed)unwrap(atan2(sine,cosine),prior[j])else prior[j]
                if(observed&&frame>0)evidence++
                world[j]=inherited+local
                if(frame==0||abs(local-prior[j])>1e-8||frame==frames-1)
                    keys.add(E04PivotKey(j,frame,listOf(0.0,0.0,local*180.0/PI)))
                prior[j]=local
            }
        }
        require(evidence>0&&keys.any{abs(it.angles[2])>1e-6}){"The selected Motion did not establish changing local joint rotations on this model"}
        return base.copy(smooth=false,keys=keys.sortedWith(compareBy({it.joint},{it.frame})))
    }
    fun construct(c:Context,item:NexusIntegratedResults.Saved,project:String,knowledge:List<JSONObject>,frames:Int,fps:Int,loop:Boolean,signal:CancellationSignal):E04Surface{
        val mesh=E04Rig.open(c,item,project,E04Shot.neutral[2],signal)
        val rig=mesh.skin?:error("Choose an E03 model with its native rig")
        val (_,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,item))
        val proof=NexusCreativeRig.reopen(file,item)
        require(rig.matches(E04Rig.select(proof)))
        val palette=NexusAnimationSequence.unpack(proof.palette,rig.joints*38)
        val tree=E04PivotTree.read(palette,rig.joints){signal.throwIfCanceled()}
        val selected=knowledge.filter{it.optString("profile")=="K06"}
        require(selected.isNotEmpty()){"Choose Motion Knowledge for automatic rig animation"}
        val rules=NexusVisualKnowledge.resolve(c,selected,signal,motionStack=true)
        val motion=List(rules.length()){rules.getJSONObject(it)}
        return mesh.copy(skin=solve(tree,rig,motion,frames,fps,loop){signal.throwIfCanceled()})
    }
}
