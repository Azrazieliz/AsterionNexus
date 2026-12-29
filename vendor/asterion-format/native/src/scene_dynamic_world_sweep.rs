//! Bounds the actual rounded glTF object and rig evaluator, not a
//! nominal chord between recorded render frames. Used only by the declared
//! independent original scene guard.
use super::*;
use crate::{owned_inference::Budget,owned_mechanics::interval::Range};
type Matrix=[[Range;4];4];
pub(in super::super) struct WorldState{world:Vec<Matrix>,shape_weights:Vec<Option<Vec<Range>>>}
fn round32(x:Range)->Range{if x.defined{Range::interval(f64::from(x.low as f32),f64::from(x.high as f32))}else{x}}
fn exact(m:M4)->Matrix{m.map(|column|column.map(|x|Range::exact(f64::from(x))))}
fn interval_mul(a:Matrix,b:Matrix)->Matrix{
    std::array::from_fn(|col|std::array::from_fn(|row|(0..4).fold(Range::exact(0.),|sum,i|
        round32(sum.add(round32(a[i][row].mul(b[col][i])))))))
}
fn position(m:Matrix,p:[Range;3])->[Range;3]{
    std::array::from_fn(|row|{
        let terms:[Range;3]=std::array::from_fn(|i|round32(m[i][row].mul(p[i])));
        round32(round32(round32(terms[0].add(terms[1])).add(terms[2])).add(m[3][row]))
    })
}
fn literal<const N:usize>(v:[f32;N])->[Range;N]{v.map(|p|Range::exact(f64::from(p)))}
fn hull(a:Range,z:Range)->Result<Range>{
    if !a.defined||!z.defined{return Err("E_SCOPE: finite enclosed original authored pose".into());}
    Ok(Range::interval(a.low.min(z.low),a.high.max(z.high)))
}
fn cubic(a:Range,z:Range,m:Range,n:Range,span:Range,u:Range)->Range{
    let f=|value:f64|Range::exact(value);
    let two=|value:Range|round32(value.mul(f(2.)));
    let three=|value:Range|round32(value.mul(f(3.)));
    let u2=round32(u.mul(u));let u3=round32(u2.mul(u));
    let h0=round32(round32(two(u3).sub(three(u2))).add(f(1.)));
    let h1=round32(round32(u3.sub(two(u2))).add(u));
    let h2=round32(two(u3).neg().add(three(u2)));
    let h3=round32(u3.sub(u2));
    round32(h0.mul(a).add(h1.mul(span).mul(m)).add(h2.mul(z)).add(h3.mul(span).mul(n)))
}
fn channel_range(track:&Channel,lane:usize,time:Range,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let n=track.times.len();
    if n==0||lane>=track.components{return Err("E_BINDING: exact original timed geometry channel dimension".into());}
    let first=track.times.partition_point(|t|*t<=time.low).saturating_sub(1).min(n-1);
    let last=track.times.partition_point(|t|*t<=time.high).saturating_sub(1).min(n-1);
    let slots=if track.interpolation==Interpolation::Cubic{3}else{1};
    let mut result=None;
    for i in first..=last{
        b.charge(384,c)?;
        let j=(i+1).min(n-1);
        let width=track.times[j]-track.times[i];
        let at=|r:usize,tangent:usize|Range::exact(f64::from(track.values[(r*slots+tangent)*track.components+lane]));
        let a=at(i,usize::from(slots==3));
        let next=if j==i||track.interpolation==Interpolation::Step{a}else{
            let u=time.sub(Range::exact(track.times[i])).div(Range::exact(width));
            if !u.defined{return Err("E_NUMERIC: genuine original interpolation clock enclosure".into());}
            let u=round32(Range::interval(u.low.clamp(0.,1.),u.high.clamp(0.,1.)));
            let z=at(j,usize::from(slots==3));
            if slots==3{cubic(a,z,at(i,2),at(j,0),Range::exact(width),u)}
            // Keep the directed bound aligned with the actual renderer's
            // exact held scalar lane, including floor/ceil pose brackets.
            else if a.low==z.low&&a.high==z.high{a}
            else{round32(round32(a.mul(round32(Range::exact(1.).sub(u)))).add(round32(z.mul(u))))}
        };
        result=Some(if let Some(old)=result{hull(old,next)?}else{next});
    }
    result.ok_or_else(||"E_BINDING: no original rendered geometry curve intersects the signed time cell".into())
}
fn curve<const N:usize>(track:&Channel,time:Range,b:&mut Budget,c:&AtomicBool)->Result<[Range;N]>{
    if track.components!=N{return Err("E_BINDING: actual clip geometry lane extent".into());}
    let mut result=[Range::exact(0.);N];
    for (lane,bound) in result.iter_mut().enumerate(){*bound=channel_range(track,lane,time,b,c)?;}
    Ok(result)
}
fn normalize(q:[Range;4],b:&mut Budget,c:&AtomicBool)->Result<Option<[Range;4]>>{
    if q.iter().all(|v|v.defined&&v.low==v.high){
        return Ok(Some(literal(quaternion(q.map(|n|n.low as f32))?)));
    }
    let squared=q.into_iter().fold(Range::exact(0.),|sum,v|round32(sum.add(round32(v.square()))));
    let length=round32(crate::owned_mechanics::interval::sqrt_range(squared,b,c)?);
    if !length.defined||length.low<=f64::from(1e-12f32){return Ok(None);}
    let result=q.map(|component|round32(component.div(length)));
    Ok(result.iter().all(|v|v.defined).then_some(result))
}
fn rotation_curve(track:&Channel,time:Range,b:&mut Budget,c:&AtomicBool)->Result<Option<[Range;4]>>{
    if track.interpolation!=Interpolation::Linear{return curve(track,time,b,c).map(Some);}
    let count=track.times.len();
    if track.components!=4||count==0||count.checked_mul(4)!=Some(track.values.len()){
        return Err("E_BINDING: actual original conventional quaternion lane".into());
    }
    let first=track.times.partition_point(|key|*key<=time.low).saturating_sub(1).min(count-1);
    let last=track.times.partition_point(|key|*key<=time.high).saturating_sub(1).min(count-1);
    let mut cover:Option<[Range;4]>=None;
    for i in first..=last{
        b.charge(2048,c)?;
        let j=(i+1).min(count-1);let a=&track.values[i*4..i*4+4];
        let state=if j==i{literal(<[f32;4]>::try_from(a)?)}else{
            let span=track.times[j]-track.times[i];
            let phase=time.sub(Range::exact(track.times[i])).div(Range::exact(span));
            if !phase.defined{return Err("E_NUMERIC: finite independently bounded shortest-arc clock".into());}
            let phase=Range::interval(phase.low.clamp(0.,1.),phase.high.clamp(0.,1.));
            let base=linear_rotation_basis(a,&track.values[j*4..j*4+4])?;
            let start=base.start.map(Range::exact);let direction=base.direction.map(Range::exact);
            let q=if let Some((angle,norm))=base.angle{
                let [sine,cosine]=arc_sine_cosine(phase.mul(Range::exact(angle)));
                let factor=sine.div(Range::exact(norm));
                std::array::from_fn(|k|round32(start[k].mul(cosine).add(direction[k].mul(factor))))
            }else{
                std::array::from_fn(|k|round32(start[k].add(phase.mul(direction[k]))))
            };
            let Some(q)=normalize(q,b,c)?else{return Ok(None);};
            q
        };
        cover=Some(if let Some(prior)=cover{
            [hull(prior[0],state[0])?,hull(prior[1],state[1])?,hull(prior[2],state[2])?,hull(prior[3],state[3])?]
        }else{state});
    }
    Ok(cover)
}
fn rotate_translate(q:[Range;4],s:[Range;3],t:[Range;3])->Matrix{
    let [x,y,z,w]=q;let one=Range::exact(1.);let zero=Range::exact(0.);
    let two=|r:Range|round32(r.mul(Range::exact(2.)));
    let mul=|a:Range,z:Range|round32(a.mul(z));
    let add=|a:Range,z:Range|round32(a.add(z));let sub=|a:Range,z:Range|round32(a.sub(z));
    let diag=|a:Range,z:Range|sub(one,two(add(mul(a,a),mul(z,z))));
    let mix=|a:Range,b:Range,c:Range,d:Range,positive:bool|two(if positive{add(mul(a,b),mul(c,d))}else{sub(mul(a,b),mul(c,d))});
    [[mul(diag(y,z),s[0]),mul(mix(x,y,z,w,true),s[0]),mul(mix(x,z,y,w,false),s[0]),zero],
     [mul(mix(x,y,z,w,false),s[1]),mul(diag(x,z),s[1]),mul(mix(y,z,x,w,true),s[1]),zero],
     [mul(mix(x,z,y,w,true),s[2]),mul(mix(y,z,x,w,false),s[2]),mul(diag(x,y),s[2]),zero],
     [t[0],t[1],t[2],one]]
}
pub(in super::super) fn bounds(rig:&Rig,clip:usize,time:Range,active:&[bool],b:&mut Budget,c:&AtomicBool)->Result<Option<WorldState>>{
    let anim=rig.animations.get(clip).ok_or("E_CLOCK: exact original world guard clip index is absent")?;
    if !time.defined||time.low<anim.start||time.high>anim.end||active.len()!=rig.nodes.len(){
        return Err("E_CLOCK: signed swept guard extent lies outside the actual conventional clip".into());
    }
    if anim.coordinate.is_some()||!anim.surfaces.is_empty(){return Err("E_CAPABILITY: original GLB sweep cannot assume a separate solved deformation law".into());}
    let count=rig.nodes.len();
    b.reserve(u64::try_from(count)?.checked_mul(1024).ok_or("E_LIMIT: independent binary32 world matrix interval state")?)?;
    let mut translations=vec![None;count];let mut scales=vec![None;count];let mut rotations=vec![None;count];
    let mut shape_weights=vec![None;count];
    for channel in &anim.channels{
        b.charge(64,c)?;
        if !active.get(channel.node).copied().unwrap_or(false){continue;}
        match channel.property{
            Property::Translation=>translations[channel.node]=Some(curve(channel,time,b,c)?),
            Property::Scale=>scales[channel.node]=Some(curve(channel,time,b,c)?),
            Property::Rotation=>{
                let Some(rotation)=rotation_curve(channel,time,b,c)?else{return Ok(None);};
                rotations[channel.node]=Some(rotation);
            }
            Property::Weights=>{
                b.reserve(u64::try_from(channel.components)?.checked_mul(32).ok_or("E_LIMIT: actual original morph curve sample extent")?)?;
                let mut weights=Vec::new();weights.try_reserve_exact(channel.components)?;
                for i in 0..channel.components{weights.push(channel_range(channel,i,time,b,c)?);}
                shape_weights[channel.node]=Some(weights);
            }
        }
    }
    let mut world=vec![exact(IDENTITY);count];
    for &i in &rig.order{
        b.charge(1536,c)?;
        if !active[i]{continue;}
        let node=&rig.nodes[i];
        let local=if let Some(m)=node.matrix{
            if translations[i].is_some()||scales[i].is_some()||rotations[i].is_some(){return Err("E_BINDING: matrix source and animated TRS conflict".into());}
            exact(m)
        }else{
            let rotation=if let Some(raw)=rotations[i]{
                // Existing pose() normalizes the animated value, then
                // trs() is supplied another normalized quaternion.
                let Some(assigned)=normalize(raw,b,c)?else{return Ok(None);};
                let Some(matrix_q)=normalize(assigned,b,c)?else{return Ok(None);};
                matrix_q
            }else{literal(quaternion(node.rotation)?)};
            rotate_translate(rotation,scales[i].unwrap_or_else(||literal(node.scale)),translations[i].unwrap_or_else(||literal(node.translation)))
        };
        world[i]=if let Some(parent)=node.parent{interval_mul(world[parent],local)}else{local};
        if world[i].iter().flatten().any(|r|!r.defined){return Ok(None);}
    }
    Ok(Some(WorldState{world,shape_weights}))
}
pub(in super::super) fn positions(state:&WorldState,rig:&Rig,instance:&Instance,out:&mut Vec<[Range;3]>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.with_live_scope(|b|{
        let mesh=&instance.geometry;let node=&rig.nodes[instance.node];
        let skin=node.skin.map(|slot|rig.skins.get(slot).ok_or("E_BINDING: original edited pose skin catalog")).transpose()?;
        let sampled=state.shape_weights[instance.node].as_deref();
        let count=sampled.map_or(node.weights.len(),|samples|samples.len());
        if count!=mesh.deformation.morphs.len(){return Err("E_SHAPE: original instance morph-weight and geometry extent".into());}
        let palette=if let Some(skin)=skin{
            if mesh.deformation.influences.is_empty(){return Err("E_BINDING: original skinned edit has no weights or influences".into());}
            b.reserve(u64::try_from(skin.joints.len())?.checked_mul(448).ok_or("E_LIMIT: actual original pose skin palette")?)?;
            let mut palette=Vec::new();palette.try_reserve_exact(skin.joints.len())?;
            for (&joint,&matrix) in skin.joints.iter().zip(&skin.inverse){
                b.charge(1536,c)?;
                palette.push(interval_mul(state.world[joint],exact(matrix)));
            }
            Some(palette)
        }else{None};
        for (i,&original) in mesh.positions.iter().enumerate(){
            b.charge(256,c)?;
            let mut p=literal(original);
            for (k,(delta,_,_)) in mesh.deformation.morphs.iter().enumerate(){
                b.charge(192,c)?;
                if let Some(d)=delta{
                    let weight=sampled.map_or_else(||Range::exact(f64::from(node.weights[k])),|all|all[k]);
                    for axis in 0..3{p[axis]=round32(p[axis].add(round32(Range::exact(f64::from(d[i][axis])).mul(weight))));}
                }
            }
            let matrix=if let Some(palette)=&palette{
                let mut matrix=[[Range::exact(0.);4];4];let mut total=0f32;
                for (joints,weights) in &mesh.deformation.influences{for k in 0..4{
                    b.charge(320,c)?;
                    let weight=weights[i][k];if weight==0.{continue;}
                    total+=weight;
                    let joint=palette.get(usize::from(joints[i][k])).ok_or("E_BINDING: exact original skin palette index")?;
                    let scalar=Range::exact(f64::from(weight));
                    for x in 0..4{for y in 0..4{matrix[x][y]=round32(matrix[x][y].add(round32(joint[x][y].mul(scalar))));}}
                }}
                if total<=0.||!total.is_finite(){return Err("E_BINDING: authored original skin has no positive joint response".into());}
                let total=Range::exact(f64::from(total));matrix.map(|column|column.map(|v|round32(v.div(total))))
            }else{state.world[instance.node]};
            out.push(position(matrix,p));
        }Ok(())
    })
}
pub(in super::super) fn ancestry(rig:&Rig,asset:&Asset,b:&mut Budget,c:&AtomicBool)->Result<Vec<bool>>{
    b.reserve(rig.nodes.len()as u64+64)?;let mut active=vec![false;rig.nodes.len()];
    let mark=|root:usize,active:&mut [bool],b:&mut Budget|->Result<()>{
        let mut node=Some(root);
        while let Some(i)=node{
            b.charge(64,c)?;
            let present=active.get_mut(i).ok_or("E_BINDING: active original swept geometry ancestry")?;
            if *present{break;}
            *present=true;node=rig.nodes[i].parent;
        }
        Ok(())
    };
    for object in &asset.instances{
        mark(object.node,&mut active,b)?;
        if let Some(skin)=rig.nodes[object.node].skin{
            let skin=rig.skins.get(skin).ok_or("E_BINDING: actual independently reopened original skin")?;
            for &joint in &skin.joints{mark(joint,&mut active,b)?;}
        }
    }Ok(active)
}

/// Derive the full closed source time domain influenced by a changed standard
/// key from the independently reopened clip. In particular, changing the first
/// or last key also changes its held boundary outside the channel's own keys.
pub(in super::super) fn affected_key_domain(rig:&Rig,asset:&Asset,clip:usize,node:usize,path:&str,key:usize,
    b:&mut Budget,c:&AtomicBool)->Result<(Range,usize)>{
    let anim=rig.animations.get(clip).ok_or("E_BINDING: actual affected authored clip")?;
    let property=match path{
        "translation"=>Property::Translation,"rotation"=>Property::Rotation,"scale"=>Property::Scale,"weights"=>Property::Weights,
        _=>return Err("E_SCOPE: only actual geometric node or skin key roles support a whole-world motion proof".into()),
    };
    let mut track=None;
    for channel in &anim.channels{
        b.charge(24,c)?;
        if channel.node==node&&channel.property==property&&track.replace(channel).is_some(){
            return Err("E_BINDING: duplicate actual edited node animation channel".into());
        }
    }
    let track=track.ok_or("E_BINDING: actual edited node channel absent from reopened geometry")?;
    let time=*track.times.get(key).ok_or("E_CLOCK: actual edited source animation key absent")?;
    let start=if key==0{anim.start}else if track.interpolation==Interpolation::Step{time}else{track.times[key-1]};
    let end=track.times.get(key+1).copied().unwrap_or(anim.end);
    if !(start.is_finite()&&end.is_finite()&&start<=time&&time<=end){
        return Err("E_CLOCK: complete exact affected authored animation window".into());
    }
    let ancestor=|root:usize,b:&mut Budget|->Result<bool>{
        let mut seek=Some(root);
        while let Some(i)=seek{
            b.charge(16,c)?;
            if i==node{return Ok(true);}
            seek=rig.nodes.get(i).ok_or("E_BINDING: actual active geometry parent")?.parent;
        }
        Ok(false)
    };
    let mut affected=0usize;
    for instance in &asset.instances{
        b.charge(64,c)?;
        let geometry=&instance.geometry;
        let mut relevant=false;
        if property==Property::Weights{
            if instance.node==node{
                for (position,_,_) in &geometry.deformation.morphs{
                    if let Some(delta)=position{
                        b.charge(u64::try_from(delta.len())?.checked_mul(12).ok_or("E_LIMIT: actual morph support scan")?,c)?;
                        if delta.iter().any(|v|*v!=[0.;3]){relevant=true;break;}
                    }
                }
            }
        }else if let Some(skin)=rig.nodes[instance.node].skin{
            let joints=&rig.skins.get(skin).ok_or("E_BINDING: actual active geometry skin")?.joints;
            relevant=b.with_live_scope(|b|{
                b.reserve(u64::try_from(joints.len())?.checked_add(64).ok_or("E_LIMIT: direct edited skin ancestry")?)?;
                let active=joints.iter().map(|&joint|ancestor(joint,b)).collect::<Result<Vec<_>>>()?;
                for (indices,weights) in &geometry.deformation.influences{
                    for (ids,p) in indices.iter().zip(weights){
                        b.charge(64,c)?;
                        for k in 0..4{
                            if p[k]>0.&&*active.get(usize::from(ids[k])).ok_or("E_BINDING: live joint support palette index")?{
                                return Ok(true);
                            }
                        }
                    }
                }
                Ok(false)
            })?;
        }else{relevant=ancestor(instance.node,b)?;}
        if relevant{affected=affected.checked_add(1).ok_or("E_LIMIT: actual edited active component count")?;}
    }
    if affected==0{return Err("E_SCOPE: the selected key has no actual active geometric position support".into());}
    Ok((Range::interval(start,end),affected))
}
