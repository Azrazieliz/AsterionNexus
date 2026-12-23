//! Native cap-versus-channel proposal from the actual signed collar boundary.
//! Neither the loop correspondence nor the generated mesh sees held-out rays.
use super::*;

fn collar_rings(seam:&BTreeMap<[usize;2],i8>,b:&mut Budget,c:&AtomicBool)->Result<Option<[Vec<usize>;2]>>{
    b.reserve(u64::try_from(seam.len())?.checked_mul(224).ok_or("E_LIMIT: exact oriented channel collars")?)?;
    let mut next=BTreeMap::new();let mut destination=BTreeSet::new();
    for (&[a,z],&direction) in seam{
        b.charge(32,c)?;
        let (source,target)=match direction{1=>(a,z),-1=>(z,a),_=>return Ok(None)};
        if next.insert(source,target).is_some()||!destination.insert(target){return Ok(None);}
    }
    if next.keys().any(|i|!destination.contains(i)){return Ok(None);}
    let mut rings=[Vec::new(),Vec::new()];
    for ring in &mut rings{
        let Some((&start,_))=next.first_key_value() else{return Ok(None);};
        let mut current=start;
        loop{
            b.charge(24,c)?;
            ring.push(current);
            let Some(target)=next.remove(&current) else{return Ok(None);};
            current=target;
            if current==start{break;}
        }
        if ring.len()<3{return Ok(None);}
    }
    if !next.is_empty(){return Ok(None);}
    Ok(Some(rings))
}

fn scores(a:&[Point],z:&[Point],maximum:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    use crate::native_geometry::exact_point_radius_order;
    let states=a.len().checked_mul(z.len()).ok_or("E_LIMIT: known cyclic collar cross chords")?;
    b.reserve(u64::try_from(states)?.checked_mul(8).ok_or("E_LIMIT: reusable cyclic collar chord scores")?)?;
    let mut scores=Vec::with_capacity(states);
    for &first in a{
        for &second in z{
            b.charge(24,c)?;
            if first==second||exact_point_radius_order(first,second,maximum,b,c)?==Ordering::Greater{
                scores.push(f64::INFINITY);continue;
            }
            // Normalized floating score orders only already-admitted exact
            // chords; its rounding has no effect on the signed edge bound.
            let d=norm(sub(first,second))/maximum;
            let d=d.min(1.);
            scores.push(d*d);
        }
    }
    Ok(scores)
}

fn stitch(na:usize,nz:usize,scores:&[f64],start:usize,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<(f64,Vec<[usize;3]>)>>{
    let width=nz.checked_add(1).ok_or("E_LIMIT: cyclic collar alignment")?;
    let states=na.checked_add(1).and_then(|v|v.checked_mul(width)).ok_or("E_LIMIT: full unequal-loop channel alignment")?;
    let offset=|j:usize|if j<=start{start-j}else{nz-(j-start)};
    let score=|i:usize,j:usize|scores[(if i==na{0}else{i})*nz+offset(j)];
    if !score(0,0).is_finite(){return Ok(None);}
    b.with_live_scope(|b|{
        b.reserve(u64::try_from(states)?.checked_mul(16).ok_or("E_LIMIT: channel alignment score and predecessor state")?)?;
        let mut cost=vec![f64::INFINITY;states];
        let mut previous=vec![0u8;states];
        cost[0]=score(0,0);
        for i in 0..=na{
            for j in 0..=nz{
                b.charge(64,c)?;
                let k=i*width+j;
                if !cost[k].is_finite(){continue;}
                let mut consider=|p:usize,q:usize,direction:u8|{
                    // A monotone connector must not complete an entire wrap
                    // on only one rim while remaining at its first cross edge.
                    if p==na&&q==0||p==0&&q==nz{return;}
                    let next=p*width+q;
                    let actual=cost[k]+score(p,q);
                    if actual<cost[next]{cost[next]=actual;previous[next]=direction;}
                };
                if i<na{consider(i+1,j,1);}
                if j<nz{consider(i,j+1,2);}
            }
        }
        let total=*cost.last().ok_or("E_INVARIANT: actual cyclic collar alignment result")?;
        if !total.is_finite(){return Ok(None);}
        let edges=na.checked_add(nz).ok_or("E_LIMIT: zipper face count")?;
        b.reserve(u64::try_from(edges)?.checked_mul(48).ok_or("E_LIMIT: actual canal zipper triangles")?)?;
        let mut triangles=Vec::with_capacity(edges);
        let(mut i,mut j)=(na,nz);
        while i>0||j>0{
            b.charge(24,c)?;
            let xa=if i==na{0}else{i};
            let xz=na+offset(j);
            match previous[i*width+j]{
                1=>{i-=1;triangles.push([i,xa,xz]);},
                2=>{j-=1;triangles.push([xa,xz,na+offset(j)]);},
                _=>return Err("E_INVARIANT: exact zipper path predecessor absent".into()),
            }
        }
        Ok(Some((total,triangles)))
    })
}

pub(super) fn candidates(spec:&Value,seam:&BTreeMap<[usize;2],i8>,replacement:&BTreeSet<usize>,points:&[Point],faces:&[[usize;3]],
    p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Option<(Vec<Value>,Value)>>{
    let inset=positive(&spec["insetFraction"])?;
    let maximum=positive(&spec["maximumConnectorChordMetres"])?;
    if inset>=1.{return Err("E_SCOPE: proper internal channel collar inset fraction".into());}
    let Some([a,z])=collar_rings(seam,b,c)?else{return Ok(None);};
    let added=a.len().checked_add(z.len()).ok_or("E_LIMIT: native channel collar extent")?;
    let new_faces=added.checked_mul(3).ok_or("E_LIMIT: native channel face extent")?;
    if points.len().checked_add(added).is_none_or(|v|v>p.vertices)
        ||faces.len().checked_sub(replacement.len()).and_then(|f|f.checked_add(new_faces)).is_none_or(|f|f>p.faces){
        return Err("E_LIMIT: generated channel exceeds the admitted actual topology geometry".into());
    }
    b.reserve(u64::try_from(added)?.checked_mul(1792)
        .and_then(|v|v.checked_add(u64::try_from(replacement.len()).ok()?.checked_mul(512)?))
        .ok_or("E_LIMIT: generated channel collars, alternatives and actual correspondence")?)?;
    let into_loop=|ring:&[usize],b:&mut Budget|->Result<Vec<Point>>{
        let origin=points[ring[0]];
        let mut centre=[0.;3];
        for &i in ring{
            b.charge(32,c)?;
            centre=add(centre,scale(sub(points[i],origin),1./ring.len() as f64));
        }
        let centre=add(origin,centre);
        let mut result=Vec::with_capacity(ring.len());
        for &i in ring{
            b.charge(32,c)?;
            let p=add(points[i],scale(sub(centre,points[i]),inset));
            if p==points[i]||p.iter().any(|x|!x.is_finite()){return Err("E_RESOLUTION: generated actual inset collar cannot be represented".into());}
            result.push(p);
        }
        Ok(result)
    };
    let inner_a=into_loop(&a,b)?;
    let inner_z=into_loop(&z,b)?;
    let scores=scores(&inner_a,&inner_z,maximum,b,c)?;
    let mut optimal=None::<(f64,Vec<[usize;3]>)>;
    let mut attainable=0usize;
    for offset in 0..z.len(){
        b.charge(16,c)?;
        if let Some((cost,triangles))=stitch(inner_a.len(),inner_z.len(),&scores,offset,b,c)?{
            attainable+=1;
            if optimal.as_ref().is_none_or(|(best,_)|cost<*best){optimal=Some((cost,triangles));}
        }
    }
    let Some((score,inner_faces))=optimal else{return Ok(None);};
    let mut patch=Vec::with_capacity(new_faces);
    let offset=points.len();
    for (ring,local_start) in [(&a,0),(&z,a.len())]{
        for (i,&from) in ring.iter().enumerate(){
            b.charge(16,c)?;
            let next=(i+1)%ring.len();
            let outer=ring[next];
            let u=offset+local_start+i;let v=offset+local_start+next;
            patch.push([from,outer,v]);patch.push([from,v,u]);
        }
    }
    // The annuli's inner rim direction is opposite to its original collar.
    // The zipper follows each original collar once to close both exact rims.
    for face in inner_faces{b.charge(16,c)?;patch.push(face.map(|i|offset+i));}
    let caps=replacement.iter().map(|&i|faces[i]).collect::<Vec<_>>();
    Ok(Some((vec![
        json!({"id":"preserved-caps","newVerticesMetres":[],"triangles":caps}),
        json!({"id":"native-channel","newVerticesMetres":inner_a.into_iter().chain(inner_z).collect::<Vec<_>>(),
            "triangles":patch}),
    ],json!({"method":"oriented-two-rim-inset-and-cyclic-minimum-cost-zipper",
        "originalCollarVertices":[a.len(),z.len()],"attainableCyclicAlignments":attainable,
        "normalizedChordScore":score,"exactMetricConnectorChordAdmission":true,
        "selectionOriginalsUsedForProposal":false,"actualCandidates":2}))))
}


#[cfg(test)]
mod future_channel_alignment_fixtures{
    use super::*;
    #[test]
    fn exact_collar_boundaries_survive_an_unequal_native_channel_alignment()->Result<()>{
        let a=[[0.,0.,0.],[1.,0.,0.],[1.,0.,1.],[0.,0.,1.]];
        // Opposite orientation and one extra vertex along a retained edge.
        let z=[[0.,1.,0.],[0.,1.,1.],[1.,1.,1.],[1.,1.,0.],[0.5,1.,0.]];
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let admitted=scores(&a,&z,1.5,&mut b,&c)?;
        let (_,faces)=stitch(a.len(),z.len(),&admitted,0,&mut b,&c)?.ok_or("admitted unequal collars")?;
        assert_eq!(faces.len(),9);
        let boundary=super::super::boundary(faces.into_iter(),&mut b,&c)?;
        assert_eq!(boundary.len(),9);
        assert_eq!(boundary[&[0,1]],1);
        assert_eq!(boundary[&[0,3]],-1);
        assert_eq!(boundary[&[4,5]],1);
        assert_eq!(boundary[&[4,8]],-1);
        let impossible=scores(&a,&z,0.75,&mut b,&c)?;
        assert!(stitch(a.len(),z.len(),&impossible,0,&mut b,&c)?.is_none());
        let near=[[1.,2f64.powi(-27),0.],[1.,0.,0.]];
        let exact=scores(&[[0.;3]],&near,1.,&mut b,&c)?;
        assert!(!exact[0].is_finite());assert_eq!(exact[1],1.);
        Ok(())
    }
}
