package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import kotlin.math.*

/** Project an independently acquired Motion law onto the actual E03 rest
 * tree. This is a geometric reconstruction from planar motion and actual
 * metric rig lengths, not an independently measured 3D capture. Flat rigs
 * preserve the planar solution; spatial rigs resolve continuous feasible
 * local poses without pretending the source observed depth or anatomy. */
internal object NexusAnimationRigMotion {
    private data class Point(val x:Double,val y:Double){
        operator fun plus(other:Point)=Point(x+other.x,y+other.y)
        operator fun minus(other:Point)=Point(x-other.x,y-other.y)
        operator fun times(s:Double)=Point(x*s,y*s)
        fun norm()=hypot(x,y)
    }
    private data class Anchor(val origin:Point,val delta:Point)
    private data class AdaptiveInterval(val anchors:List<Anchor>,val validated:Boolean){
        fun at(p:Point,check:()->Unit):Point?{
            // The same nearest observed, non-collinear stencil as the
            // native general rig. Exact points need no spatial fit.
            val nearest=mutableListOf<Pair<Double,Anchor>>()
            for((i,anchor) in anchors.withIndex()){
                if(i%64==0)check()
                val distance=(anchor.origin.x-p.x).pow(2)+(anchor.origin.y-p.y).pow(2)
                if(distance<=Math.ulp(1.0)*Math.ulp(1.0))return anchor.delta
                if(!validated)continue
                val at=nearest.indexOfFirst{distance<it.first}
                if(at<0){if(nearest.size<4)nearest.add(distance to anchor)}
                else{nearest.add(at,distance to anchor);if(nearest.size>4)nearest.removeAt(4)}
            }
            fun cross(a:Point,b:Point)=a.x*b.y-a.y*b.x
            var best:Point?=null;var bestScore=Double.POSITIVE_INFINITY
            for(a in 0 until nearest.size)for(z in a+1 until nearest.size)for(k in z+1 until nearest.size){
                val x=nearest[a].second;val y=nearest[z].second;val w=nearest[k].second
                val e=y.origin-x.origin;val f=w.origin-x.origin;val d=p-x.origin;val den=cross(e,f)
                if(abs(den)<=Math.ulp(1.0)*(e.x*e.x+e.y*e.y+f.x*f.x+f.y*f.y))continue
                val v=cross(d,f)/den;val q=cross(e,d)/den;val u=1-v-q
                if(u<0||v<0||q<0)continue
                val score=nearest[a].first+nearest[z].first+nearest[k].first
                if(score<bestScore){bestScore=score;best=x.delta*u+y.delta*v+w.delta*q}
            }
            return best
        }
    }
    private data class PeriodicPath(val origin:Point,val offsets:List<Point>)
    private data class AdaptiveMotion(val intervals:List<AdaptiveInterval>,val paths:List<PeriodicPath>,val periodicFit:Boolean){
        /** Fixed rest-space weights of actual, completely tracked material
         * paths. Their exact closing offsets are zero, so a supported
         * interpolation closes without integrating sparse interval fields. */
        fun closedTrace(p:Point,check:()->Unit):List<Point?>?{
            if(p.x !in 0.0..1.0||p.y !in 0.0..1.0)return null
            val nearest=mutableListOf<Pair<Double,PeriodicPath>>()
            for((i,path) in paths.withIndex()){
                if(i%64==0)check()
                val distance=(path.origin.x-p.x).pow(2)+(path.origin.y-p.y).pow(2)
                if(distance<=Math.ulp(1.0)*Math.ulp(1.0))return path.offsets.mapIndexed{j,offset->if(j%64==0)check();p+offset}
                if(!periodicFit)continue
                val at=nearest.indexOfFirst{distance<it.first}
                if(at<0){if(nearest.size<4)nearest.add(distance to path)}
                else{nearest.add(at,distance to path);if(nearest.size>4)nearest.removeAt(4)}
            }
            fun cross(a:Point,b:Point)=a.x*b.y-a.y*b.x
            var best:List<Pair<PeriodicPath,Double>>?=null;var bestScore=Double.POSITIVE_INFINITY
            for(a in 0 until nearest.size)for(z in a+1 until nearest.size)for(k in z+1 until nearest.size){
                val x=nearest[a].second;val y=nearest[z].second;val w=nearest[k].second
                val e=y.origin-x.origin;val f=w.origin-x.origin;val d=p-x.origin;val den=cross(e,f)
                if(abs(den)<=Math.ulp(1.0)*(e.x*e.x+e.y*e.y+f.x*f.x+f.y*f.y))continue
                val v=cross(d,f)/den;val q=cross(e,d)/den;val u=1-v-q
                if(u<0||v<0||q<0)continue
                val score=nearest[a].first+nearest[z].first+nearest[k].first
                if(score<bestScore){bestScore=score;best=listOf(x to u,y to v,w to q)}
            }
            val weights=best?:return null
            return List(weights.first().first.offsets.size){i->
                if(i%64==0)check()
                var value=p;for((path,weight) in weights)value+=path.offsets[i]*weight
                value
            }
        }
    }
    private fun adaptive(model:JSONObject,count:Int):AdaptiveMotion{
        val value=model.optJSONObject("adaptiveRasterAnchors")?:return AdaptiveMotion(emptyList(),emptyList(),false)
        require(model.optInt("correspondence")==2&&value.getString("schema")=="asterion.k06-adaptive-original-anchors/1")
        val extent=value.getJSONArray("extent");require(extent.length()==2)
        val width=extent.getInt(0);val height=extent.getInt(1);require(width>0&&height>0)
        val rows=value.getJSONArray("intervals");require(rows.length()==count)
        var prior:String?=null;var held=0L
        val parsed=List(count){i->
            val row=rows.getJSONObject(i);val src=row.getString("sourceRasterSha256");val dst=row.getString("destinationRasterSha256")
            require(NexusCorpusProtocol.sha.matches(src)&&NexusCorpusProtocol.sha.matches(dst)&&(prior==null||prior==src));prior=dst
            val anchors=row.getJSONArray("anchors")
            held=Math.addExact(held,Math.multiplyExact(anchors.length().toLong(),192L))
            if(held>0)require(NexusJournalWire.admitLocal(held,2))
            val ids=hashSetOf<Pair<Int,Int>>()
            val samples=List(anchors.length()){j->
                val a=anchors.getJSONObject(j);val origin=a.getJSONArray("originPixels");val v=a.getJSONArray("displacement")
                require(origin.length()==2&&v.length()==2)
                val x=origin.getInt(0);val y=origin.getInt(1);require(x in 0 until width&&y in 0 until height&&ids.add(x to y))
                val dx=v.getDouble(0);val dy=v.getDouble(1);val margin=a.getDouble("reciprocalMargin")
                require(dx.isFinite()&&dy.isFinite()&&abs(dx)<=0.25&&abs(dy)<=0.25&&margin.isFinite()&&margin>0)
                Anchor(Point(x.toDouble()/width,y.toDouble()/height),Point(dx,dy))
            }
            val grid=row.getDouble("gridSquaredError");val fitted=row.getDouble("adaptiveSquaredError")
            val heldout=row.getInt("heldoutCount");val accepted=row.getBoolean("interpolationAccepted")
            require(grid.isFinite()&&fitted.isFinite()&&grid>=0&&fitted>=0&&heldout in 0..samples.size&&
                (!accepted||heldout>=3&&fitted<grid))
            AdaptiveInterval(samples,accepted)
        }
        val cycles=value.optJSONArray("periodicPaths")?:org.json.JSONArray()
        val pathOrigins=hashSetOf<Pair<Int,Int>>()
        val paths=List(cycles.length()){index->
            val row=cycles.getJSONObject(index)
            val origin=row.getJSONArray("originPixels");require(origin.length()==2)
            val x=origin.getInt(0);val y=origin.getInt(1)
            require(x in 0 until width&&y in 0 until height&&pathOrigins.add(x to y))
            val opening=row.getString("openingPatchSha256");val closing=row.getString("closingPatchSha256")
            require(NexusCorpusProtocol.sha.matches(opening)&&opening==closing)
            val controls=row.getJSONArray("controlsHalfPixels");val margins=row.getJSONArray("reciprocalMargins")
            require(controls.length()==Math.incrementExact(count)&&margins.length()==count)
            held=Math.addExact(held,Math.multiplyExact(controls.length().toLong(),96L))
            require(NexusJournalWire.admitLocal(held,2))
            val centre=Point(x.toDouble()/width,y.toDouble()/height)
            val first=parsed.firstOrNull()?.anchors?.firstOrNull{it.origin==centre}
                ?:error("Adaptive cyclic path has no exact opening anchor")
            var priorX=0L;var priorY=0L
            val offsets=List(controls.length()){i->
                val p=controls.getJSONArray(i);require(p.length()==2&&(p.get(0) is Int||p.get(0) is Long)&&(p.get(1) is Int||p.get(1) is Long))
                val halfX=p.getLong(0);val halfY=p.getLong(1)
                require(Math.addExact(2L*x,halfX) in 0 until 2L*width&&Math.addExact(2L*y,halfY) in 0 until 2L*height)
                if(i==0||i==count)require(halfX==0L&&halfY==0L)
                if(i>0){
                    val dx=Math.subtractExact(halfX,priorX);val dy=Math.subtractExact(halfY,priorY)
                    val margin=margins.getDouble(i-1);require(dx in -width.toLong()/2..width.toLong()/2&&dy in -height.toLong()/2..height.toLong()/2&&margin.isFinite()&&margin>0)
                    if(i==1)require(abs(first.delta.x*2*width-halfX)<1e-8&&abs(first.delta.y*2*height-halfY)<1e-8)
                }
                priorX=halfX;priorY=halfY;Point(halfX/(2.0*width),halfY/(2.0*height))
            }
            PeriodicPath(centre,offsets)
        }
        val fit=value.optJSONObject("periodicValidation")
        val accepted=fit?.let{row->
            val heldout=row.getInt("heldoutPaths");val baseline=row.getDouble("baselineSquaredError");val fitted=row.getDouble("adaptiveSquaredError")
            val good=row.getBoolean("accepted");require(heldout in 0..paths.size&&baseline.isFinite()&&fitted.isFinite()&&baseline>=0&&fitted>=0&&
                (!good||heldout>=3&&fitted<baseline));good
        }?:false
        // Sparse interval observations are never wrapped. A closed source
        // can use individual exact material seams and independently checked
        // fixed spatial interpolation of those paths, not a phase guess.
        return AdaptiveMotion(if(model.optBoolean("cycle"))emptyList()else parsed,paths,accepted)

    }
    private data class Law(val fps:Int,val cyclic:Boolean,val strength:Double,val tracks:List<List<Point?>>,val adaptive:AdaptiveMotion){
        fun vector(frame:Int,p:Point,check:()->Unit):Point?{
            if(p.x !in 0.0..1.0||p.y !in 0.0..1.0)return null
            adaptive.intervals.getOrNull(frame)?.at(p,check)?.let{return it}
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
        // Preserve the actual time of an occluded joint instead of
        // terminating the complete trajectory at its first unsupported
        // sample. The parent transports only the search position while the
        // child is unobserved, never an invented observed child ray.
        data class Trace(val observed:List<Point?>)
        fun trajectory(p:Point,parent:Trace?,check:()->Unit):Trace{
            if(cyclic)adaptive.closedTrace(p,check)?.let{return Trace(it)}
            val observed=ArrayList<Point?>(tracks.size+1);observed.add(p)
            var current=p
            for(i in tracks.indices){
                check();val delta=vector(i,current,check)
                if(delta!=null){
                    val candidate=current+delta
                    current=candidate;observed.add(candidate)
                }else{
                    val inherited=parent?.let{
                        val a=it.observed[i];val z=it.observed[i+1];if(a!=null&&z!=null)z-a else null
                    }
                    val candidate=current+(inherited?:Point(0.0,0.0))
                    current=candidate;observed.add(null)
                }
            }
            return Trace(observed)
        }
        fun endpoint(trace:Trace):Point?{val a=trace.observed.firstOrNull()?:return null;val z=trace.observed.lastOrNull()?:return null;return z-a}
        fun timed(trace:Trace,frame:Int,frames:Int,outputFps:Int,loop:Boolean,common:Point?):Point?{
            val period=tracks.size.toDouble()
            if(!cyclic)return path(trace,period*frame/(frames-1))
            val repeats=floor((frames-1)*fps.toDouble()/(outputFps*period)+0.5).coerceAtLeast(1.0)
            val elapsed=if(loop)repeats*period*frame/(frames-1)else frame*fps.toDouble()/outputFps
            val completed=floor(elapsed/period);val phase=elapsed-completed*period
            val endpoint=endpoint(trace)
            if(loop&&endpoint==null)return null
            if(loop&&frame==frames-1)return trace.observed.first()
            if(!loop&&common==null)return if(elapsed<=period)path(trace,elapsed)else null
            val net=endpoint?:return if(completed==0.0)path(trace,phase)else null
            val actual=path(trace,phase)?:return null;val shared=if(loop)Point(0.0,0.0)else checkNotNull(common)
            return actual-(net-shared)*(phase/period)+shared*completed
        }
        fun path(trace:Trace,phase:Double):Point?{
            val points=trace.observed
            if(phase<=0.0)return points.first()
            val end=phase.coerceAtMost(tracks.size.toDouble());val i=floor(end).toInt()
            if(i>=points.size)return null
            val frac=end-i
            val a=points[i]?:return null
            if(frac<=1e-12)return a
            val z=points.getOrNull(i+1)?:return null
            return a+(z-a)*frac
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
        require(tracks.isNotEmpty());return Law(fps,model.optBoolean("cycle"),strength,tracks,adaptive(model,tracks.size))
    }
    private fun unwrap(angle:Double,previous:Double):Double{
        var v=angle;while(v-previous>PI)v-=2*PI;while(v-previous< -PI)v+=2*PI;return v
    }

    private data class Vec(val x:Double,val y:Double,val z:Double){
        operator fun plus(v:Vec)=Vec(x+v.x,y+v.y,z+v.z)
        operator fun minus(v:Vec)=Vec(x-v.x,y-v.y,z-v.z)
        operator fun times(t:Double)=Vec(x*t,y*t,z*t)
        fun dot(v:Vec)=x*v.x+y*v.y+z*v.z
        fun cross(v:Vec)=Vec(y*v.z-z*v.y,z*v.x-x*v.z,x*v.y-y*v.x)
        fun norm()=sqrt(dot(this))
        fun unit()=times(1.0/norm())
    }
    private data class Quat(val w:Double,val x:Double,val y:Double,val z:Double){
        fun inverse()=Quat(w,-x,-y,-z)
        operator fun times(q:Quat)=Quat(w*q.w-x*q.x-y*q.y-z*q.z,w*q.x+x*q.w+y*q.z-z*q.y,w*q.y-x*q.z+y*q.w+z*q.x,w*q.z+x*q.y-y*q.x+z*q.w)
        fun normalized():Quat{val n=sqrt(w*w+x*x+y*y+z*z);return Quat(w/n,x/n,y/n,z/n)}
        fun rotate(v:Vec):Vec{val q=Vec(x,y,z);return v+q.cross(v)*(2*w)+q.cross(q.cross(v))*2.0}
        fun euler(previous:List<Double>):List<Double>{
            // Exactly the native Rz * Ry * Rx convention and GLB projection.
            val roll=atan2(2*(w*x+y*z),1-2*(x*x+y*y));val pitch=asin((2*(w*y-z*x)).coerceIn(-1.0,1.0));val yaw=atan2(2*(w*z+x*y),1-2*(y*y+z*z))
            // The alternate Euler chart represents the same quaternion.
            // Comparing both against the prior local key avoids 180-degree
            // jumps when a spatial limb crosses the pitch singularity.
            fun near(a:List<Double>)=a.mapIndexed{i,v->unwrap(v,previous[i]*PI/180)*180/PI}
            val primary=near(listOf(roll,pitch,yaw));val alternate=near(listOf(roll+PI,PI-pitch,yaw+PI))
            fun error(a:List<Double>)=a.zip(previous).sumOf{(x,z)->(x-z)*(x-z)}
            return if(error(alternate)<error(primary))alternate else primary
        }
        companion object{
            val identity=Quat(1.0,0.0,0.0,0.0)
            fun axis(axis:Vec,angle:Double):Quat{val v=axis.unit()*sin(angle/2);return Quat(cos(angle/2),v.x,v.y,v.z)}
            fun shortest(from:Vec,to:Vec):Quat{
                val a=from.unit();val b=to.unit();val dot=a.dot(b).coerceIn(-1.0,1.0);val cross=a.cross(b)
                if(dot>1-1e-12)return identity
                if(dot< -1+1e-12){val guide=if(abs(a.x)<abs(a.y)&&abs(a.x)<abs(a.z))Vec(1.0,0.0,0.0)else if(abs(a.y)<abs(a.z))Vec(0.0,1.0,0.0)else Vec(0.0,0.0,1.0);return axis(a.cross(guide),PI)}
                return Quat(1+dot,cross.x,cross.y,cross.z).normalized()
            }
        }
    }
    private data class Ray(val rest:Vec,val observed:Vec,val weight:Double)
    private data class Projection(val positions:List<Vec>,val world:List<Quat>)
    private fun forward(tree:E04PivotTree,rest:List<Vec>,local:List<Quat>,check:()->Unit):Projection{
        val positions=ArrayList<Vec>(tree.count);val world=ArrayList<Quat>(tree.count)
        for(j in 0 until tree.count){
            if(j%64==0)check()
            if(j==0){positions.add(Vec(0.0,0.0,0.0));world.add(local[j])}
            else{
                val parent=tree.parents[j]
                positions.add(positions[parent]+world[parent].rotate(rest[j]-rest[parent]))
                world.add((world[parent]*local[j]).normalized())
            }
        }
        return Projection(positions,world)
    }

    /** Reconcile actual projected descendant positions after the local-ray
     * reconstruction. Local ray fits alone can accumulate an error down an
     * articulated chain whenever one parent has contradictory/occluded rays.
     * Each step stays on the real E03 pivot hierarchy and bone lengths.
     * No unsupported depth coordinate is treated as observed; a weak
     * orientation prior prevents unconstrained depth/twist from drifting. */
    private fun refineProjected(tree:E04PivotTree,rest:List<Vec>,initial:List<Quat>,targets:List<Point?>,
                                span:Double,check:()->Unit):List<Quat>{
        val root=targets.firstOrNull()?:return initial
        val desired=targets.map{p->p?.let{Vec((it.x-root.x)*span/0.8,-(it.y-root.y)*span/0.8,0.0)}}
        if(desired.drop(1).all{it==null})return initial
        val zero=Vec(0.0,0.0,0.0)
        val prior=span*span*0.001
        fun error(p:Projection):Double=desired.indices.sumOf{i->
            val d=desired[i];val a=p.positions[i]
            if(d==null)0.0 else (a.x-d.x)*(a.x-d.x)+(a.y-d.y)*(a.y-d.y)
        }
        fun objective(q:List<Quat>,p:Projection):Double=error(p)+prior*q.indices.sumOf{i->
            val a=q[i];val z=initial[i]
            val dot=(a.w*z.w+a.x*z.x+a.y*z.y+a.z*z.z).coerceIn(-1.0,1.0)
            1.0-dot*dot
        }
        var rotations=initial;var projection=forward(tree,rest,rotations,check)
        var observedError=error(projection);var loss=objective(rotations,projection)
        if(observedError<=span*span*1e-14)return rotations
        // Accumulate projected residual forces and their moments up the
        // tree in one reverse pass. This uses all observed descendants,
        // including across a temporarily unobserved intermediate pivot.
        for(iteration in 0 until 16){
            check()
            val force=MutableList(tree.count){j->desired[j]?.let{d->
                val p=projection.positions[j];Vec(d.x-p.x,d.y-p.y,0.0)}?:zero}
            val torque=MutableList(tree.count){zero}
            val mass=DoubleArray(tree.count){if(desired[it]==null)0.0 else 1.0}
            val sum=MutableList(tree.count){j->projection.positions[j]*mass[j]}
            val squared=DoubleArray(tree.count){j->projection.positions[j].dot(projection.positions[j])*mass[j]}
            for(j in tree.count-1 downTo 1){
                if(j%64==0)check()
                val parent=tree.parents[j]
                torque[parent]+=torque[j]+(projection.positions[j]-projection.positions[parent]).cross(force[j])
                force[parent]+=force[j];mass[parent]+=mass[j];sum[parent]+=sum[j];squared[parent]+=squared[j]
            }
            val localSteps=List(tree.count){j->
                if(j%64==0)check()
                val p=projection.positions[j]
                val moment=(squared[j]-2*p.dot(sum[j])+mass[j]*p.dot(p)).coerceAtLeast(0.0)
                val n=torque[j].norm()
                if(n<=span*span*1e-12||moment<=span*span*1e-12)zero else{
                    val parent=if(j==0)Quat.identity else projection.world[tree.parents[j]]
                    // Local perturbation around the actual parent basis;
                    // retain the initial estimate if a full-chain trial
                    // fails to improve independent screen-space evidence.
                    parent.inverse().rotate(torque[j])*(minOf(PI/8,n/moment)/n)
                }
            }
            if(localSteps.all{it.norm()<=1e-10})break
            var accepted=false;var line=1.0
            for(trial in 0 until 10){
                check()
                val candidate=rotations.indices.map{j->if(j%64==0)check();val step=localSteps[j];val angle=step.norm()*line
                    if(angle>1e-10)(Quat.axis(step,angle)*rotations[j]).normalized()else rotations[j]}
                val projected=forward(tree,rest,candidate,check)
                val actual=error(projected);val cost=objective(candidate,projected)
                if(actual<observedError-span*span*1e-14&&cost<loss-span*span*1e-14){
                    rotations=candidate;projection=projected;loss=cost
                    val delta=observedError-actual;observedError=actual;accepted=true
                    if(delta<=span*span*1e-10)return rotations
                    break
                }
                line*=0.5
            }
            if(!accepted)break
        }
        return rotations
    }
    /** Fit the supported child rays in metric rig coordinates. Known bone
     * lengths and prior depth choose a continuous foreshortening solution;
     * an unobserved out-of-plane branch is never invented for a flat rig. */
    private fun spatial(tree:E04PivotTree,base:E04Rig,children:List<List<Int>>,frames:Int,span:Double,loop:Boolean,travel:Boolean,check:()->Unit,
                        targets:(Int)->List<Point?>):E04Rig{
        val rest=List(tree.count){i->Vec(tree.point(i,0),tree.point(i,1),tree.point(i,2))}
        val local=MutableList(tree.count){Quat.identity};val world=MutableList(tree.count){Quat.identity}
        val angles=MutableList(tree.count){listOf(0.0,0.0,0.0)};val keys=ArrayList<E04PivotKey>();val lastKey=IntArray(tree.count){-1};var observed=0L
        for(frame in 0 until frames){check();val points=targets(frame)
            for(j in 0 until tree.count){if(j%64==0)check();val parent=if(j==0)Quat.identity else world[tree.parents[j]]
                val before=(parent*local[j]).normalized();val rays=children[j].mapNotNull{child->
                    val a=points[j]?:return@mapNotNull null;val v=points[child]?:return@mapNotNull null;val delta=v-a;val bone=rest[child]-rest[j];val length=bone.norm()
                    if(length<1e-10||delta.norm()<1e-10)return@mapNotNull null
                    var x=delta.x*span/0.8;var y=-delta.y*span/0.8;val projected=hypot(x,y)
                    val previousDepth=before.rotate(bone).z
                    val depth=if(projected>=length||abs(previousDepth)<1e-9&&abs(bone.z)<1e-9){x*=length/projected;y*=length/projected;0.0}
                        else sqrt((length*length-projected*projected).coerceAtLeast(0.0))*(if(if(abs(previousDepth)>1e-9)previousDepth<0 else bone.z<0)-1 else 1)
                    Ray(bone.unit(),Vec(x,y,depth).unit(),length)
                }
                var fit=before
                if(rays.size==1){val ray=rays.single();fit=(Quat.shortest(before.rotate(ray.rest),ray.observed)*before).normalized()}
                else if(rays.size>1){
                    fun loss(q:Quat)=rays.sumOf{it.weight*(1-q.rotate(it.rest).dot(it.observed)).coerceAtLeast(0.0)}
                    // A shared Wahba-style rotational descent, including a
                    // line search, so conflicting observations are reconciled
                    // rather than applying a separate rotation to every child.
                    val mass=rays.sumOf{it.weight}
                    for(iteration in 0 until 24){check();var axis=Vec(0.0,0.0,0.0);for(ray in rays)axis+=fit.rotate(ray.rest).cross(ray.observed)*ray.weight
                        val n=axis.norm();if(n/mass<1e-9)break
                        var step=minOf(PI/2,n/mass);val old=loss(fit);var accepted=false
                        for(trial in 0 until 12){val candidate=(Quat.axis(axis,step)*fit).normalized();if(loss(candidate)<old-1e-12){fit=candidate;accepted=true;break};step*=0.5}
                        if(!accepted)break
                    }
                }
                if(frame==0||loop&&frame==frames-1)fit=parent
                val chosen=(parent.inverse()*fit).normalized()
                if(rays.isNotEmpty()&&frame>0)observed++
                local[j]=chosen;world[j]=fit
            }
            val corrected=if(frame>0&&!(loop&&frame==frames-1))refineProjected(tree,rest,local.toList(),points,span,check)else local
            if(corrected.indices.any{corrected[it]!=local[it]})observed++
            val hierarchy=forward(tree,rest,corrected,check)
            for(j in 0 until tree.count){
                if(j%64==0)check()
                val chosen=corrected[j];val next=chosen.euler(angles[j]).map{if(abs(it)<1e-8)0.0 else it}
                val changed=next.zip(angles[j]).any{abs(it.first-it.second)>1e-8}
                if(changed&&frame>0&&lastKey[j]<frame-1)keys.add(E04PivotKey(j,frame-1,angles[j]))
                if(frame==0||frame==frames-1||changed){keys.add(E04PivotKey(j,frame,next));lastKey[j]=frame}
                angles[j]=next;local[j]=chosen;world[j]=hierarchy.world[j]
            }
        }
        require(travel||observed>0&&keys.any{it.angles.any{a->abs(a)>1e-6}}){"The actual motion did not establish changing spatial rig poses"}
        return base.copy(smooth=false,keys=keys.sortedWith(compareBy({it.joint},{it.frame})))
    }

    /** Solve parent-local rotation from observed child directions. A single
     * planar orthographic correspondence constrains only the Z rotation;
     * other axes retain rest. Multiple child rays are reconciled by one
     * least-squares circular fit, preserving the actual bone hierarchy. */
    internal data class SolvedMotion(val rig:E04Rig,val rootScreen:List<List<Double>>,val metricSpan:Double)
    fun solve(tree:E04PivotTree,base:E04Rig,rules:List<JSONObject>,frames:Int,fps:Int,loop:Boolean,check:()->Unit={}):E04Rig=
        solveMotion(tree,base,rules,frames,fps,loop,check=check).rig

    internal fun solveMotion(tree:E04PivotTree,base:E04Rig,rules:List<JSONObject>,frames:Int,fps:Int,loop:Boolean,responsive:List<NexusResponsiveMotion.Field> = emptyList(),check:()->Unit={}):SolvedMotion{
        require(base.joints==tree.count&&base.keys.isEmpty()&&frames>=2&&fps>0)
        val laws=rules.map(::law).filter{it.strength>0.0}
        require(laws.isNotEmpty()||responsive.isNotEmpty()){"Choose Motion Knowledge with an acquired screen-space law"}
        if(loop)require(laws.all{it.cyclic}){"The selected finite Motion has no observed closed cycle"}
        val minX=(0 until tree.count).minOf{tree.point(it,0)};val maxX=(0 until tree.count).maxOf{tree.point(it,0)}
        val minY=(0 until tree.count).minOf{tree.point(it,1)};val maxY=(0 until tree.count).maxOf{tree.point(it,1)}
        val span=max(maxX-minX,maxY-minY);require(span>1e-8){"The projected rest tree has no measurable joint separation"}
        val centerX=(minX+maxX)/2;val centerY=(minY+maxY)/2
        val rest=List(tree.count){i->Point(0.5+(tree.point(i,0)-centerX)/span*0.8,0.5-(tree.point(i,1)-centerY)/span*0.8)}
        val trajectories=laws.map{m->
            val traces=ArrayList<Law.Trace>(tree.count)
            for(i in 0 until tree.count){
                val parent=if(i==0)null else traces[tree.parents[i]]
                traces.add(m.trajectory(rest[i],parent,check))
            }
            traces
        }
        val cycleTravel=laws.mapIndexed{index,law->if(law.cyclic)law.endpoint(trajectories[index][0])else null}
        val children=List(tree.count){ArrayList<Int>()};for(i in 1 until tree.count)children[tree.parents[i]].add(i)
        // Every selected law contributes measured displacement at the rest
        // location. Work is bounded by the actual source and shot clock.
        fun targetAt(frame:Int,i:Int):Point?{
            var sum=Point(0.0,0.0);var mass=0.0
            for((mi,m) in laws.withIndex()){
                val point=m.timed(trajectories[mi][i],frame,frames,fps,loop,cycleTravel[mi])?:continue
                sum+=(point-rest[i])*m.strength;mass+=m.strength
            }
            for(field in responsive){
                val delta=field.at(frame,rest[i].x,rest[i].y)?:continue
                sum+=Point(delta[0],delta[1]);mass+=1.0
            }
            // One law at 25% strength must not become full strength just
            // because it is the only supported source. Concurrent weighted
            // laws above unit mass still combine without amplification.
            return if(mass>0.0)rest[i]+sum*(1.0/maxOf(1.0,mass)) else null
        }
        fun targetsAt(frame:Int)=List(tree.count){i->targetAt(frame,i)}
        // Relative child directions drive articulation; the observed root
        // trajectory is independent global screen motion. Keep its known
        // increments, and hold the last known position across unknown
        // correspondence rather than snapping it to the original centre.
        var last=Point(0.0,0.0)
        val root=List(frames){frame->
            check()
            targetAt(frame,0)?.let{last=it-rest[0]}
            if(loop&&frame==frames-1)last=targetAt(0,0)?.let{it-rest[0]}?:Point(0.0,0.0)
            listOf(last.x,last.y)
        }
        val depth=(0 until tree.count).maxOf{tree.point(it,2)}-(0 until tree.count).minOf{tree.point(it,2)}
        val travel=root.any{hypot(it[0],it[1])>1e-8}
        if(depth>1e-8)return SolvedMotion(spatial(tree,base,children,frames,span,loop,travel,check,::targetsAt),root,span)
        val keys=ArrayList<E04PivotKey>();val prior=DoubleArray(tree.count);val world=DoubleArray(tree.count);val lastKey=IntArray(tree.count){-1}
        var evidence=0L
        for(frame in 0 until frames){
            check();val targets=targetsAt(frame)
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
                val changed=abs(local-prior[j])>1e-8
                if(changed&&frame>0&&lastKey[j]<frame-1)
                    keys.add(E04PivotKey(j,frame-1,listOf(0.0,0.0,prior[j]*180.0/PI)))
                if(frame==0||changed||frame==frames-1){
                    keys.add(E04PivotKey(j,frame,listOf(0.0,0.0,local*180.0/PI)));lastKey[j]=frame
                }
                prior[j]=local
            }
        }
        require(travel||evidence>0&&keys.any{abs(it.angles[2])>1e-6}){"The selected Motion did not establish changing local joint rotations on this model"}
        return SolvedMotion(base.copy(smooth=false,keys=keys.sortedWith(compareBy({it.joint},{it.frame}))),root,span)
    }
    /** Transform the observed root travel to the actual rectified model
     * scale. Screen Y and shot Y both point down; no unknown Z displacement
     * is invented. Keep the existing object-motion clock/format, so every
     * rendered frame consumes the same solved root and local joint pose. */
    internal fun placed(mesh:E04Surface,solution:SolvedMotion,diagonal:Double):E04Surface{
        require(diagonal.isFinite()&&diagonal>0&&solution.metricSpan>0&&solution.rootScreen.size>=2)
        require(mesh.keys.isEmpty()&&mesh.from==mesh.to&&mesh.from.slice(4..6).all{it==0.0})
        val scale=solution.metricSpan*mesh.from[3]/(diagonal*0.8)
        val offsets=solution.rootScreen
        fun pose(i:Int)=mesh.from.toMutableList().apply{this[0]+=offsets[i][0]*scale;this[1]+=offsets[i][1]*scale}.toList()
        // Only omit the middle of exactly linear root travel, leaving the
        // same interpolation in the retained E04 object pose. This avoids
        // dense duplicate hold keys for long shots.
        fun changes(i:Int):Boolean=(0..1).any{axis->
            val a=offsets[i][axis]-offsets[i-1][axis];val z=offsets[i+1][axis]-offsets[i][axis]
            kotlin.math.abs(a-z)>1e-12*maxOf(1.0,kotlin.math.abs(a),kotlin.math.abs(z))
        }
        val keys=(1 until offsets.lastIndex).filter(::changes).map{i->E04SurfaceKey(i,pose(i))}
        return mesh.copy(skin=solution.rig,from=pose(0),to=pose(offsets.lastIndex),keys=keys,ease=false)
    }
    fun construct(c:Context,item:NexusIntegratedResults.Saved,project:String,knowledge:List<JSONObject>,frames:Int,fps:Int,loop:Boolean,signal:CancellationSignal,generated:JSONObject?=null):E04Surface{
        val mesh=E04Rig.open(c,item,project,E04Shot.neutral[2],signal)
        val rig=mesh.skin?:error("Choose an E03 model with its native rig")
        val (_,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,item))
        val proof=NexusCreativeRig.reopen(file,item)
        require(rig.matches(E04Rig.select(proof)))
        val palette=NexusAnimationSequence.unpack(proof.palette,rig.joints*38)
        val tree=E04PivotTree.read(palette,rig.joints){signal.throwIfCanceled()}
        val selected=knowledge.filter(NexusMotionPhaseCooperation::hasTrajectory)
        val responsive=selected.filter(NexusResponsiveMotion::accepts).map{row->
            NexusResponsiveMotion.open(c,row,tree,frames,fps,loop,signal)
        }
        val visual=selected.filterNot(NexusResponsiveMotion::accepts)
        val motion=if(selected.isNotEmpty()){
            require(generated==null);val rules=NexusVisualKnowledge.resolve(c,visual,signal,motionStack=true);List(rules.length()){rules.getJSONObject(it)}
        }else{
            val guide=checkNotNull(generated){"A learned motion guide or Motion Knowledge is needed for this rig"}
            require(guide.getString("schema")=="asterion.e04-generated-motion-guide/1"&&!guide.getBoolean("independentMotionCapture"))
            listOf(JSONObject().put("strength",1.0).put("model",guide.getJSONObject("law")))
        }
        val animated=if(generated!=null&&loop&&!generated.getJSONObject("law").optBoolean("cycle")){
            // Mirror the actual solved local poses. An even-length sequence
            // may hold its turnaround for one sample, and the final pose is
            // exactly the opening rest pose, including true spatial axes.
            require(frames>=3)
            val forward=solveMotion(tree,rig,motion,frames/2+frames%2,fps,false){signal.throwIfCanceled()}
            val keys=(forward.rig.keys+forward.rig.keys.map{key->key.copy(frame=frames-1-key.frame)}).distinctBy{it.joint to it.frame}.sortedWith(compareBy({it.joint},{it.frame}))
            val root=List(frames){forward.rootScreen[minOf(it,frames-1-it)]}
            forward.copy(rig=forward.rig.copy(keys=keys),rootScreen=root)
        }else solveMotion(tree,rig,motion,frames,fps,loop,responsive){signal.throwIfCanceled()}
        val surface=proof.detail.getJSONObject("surface");val low=surface.getJSONArray("min");val high=surface.getJSONArray("max")
        val diagonal=(0..2).fold(0.0){n,i->hypot(n,high.getDouble(i)-low.getDouble(i))}
        return placed(mesh,animated,diagonal)
    }
}
