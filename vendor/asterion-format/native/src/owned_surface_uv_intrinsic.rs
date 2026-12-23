//! Metric development and finite-element conformal recovery for one actual
//! oriented disk. These are candidates, not certificates: the caller checks
//! every triangle's distortion, orientation and non-overlap before use.
use super::*;

fn frame(a:Point,z:Point,w:Point)->Option<(f64,f64,f64)>{
    let e=sub(z,a);let d=sub(w,a);let length_=length(e);
    if !length_.is_finite()||length_<=0.{return None;}
    let x=dot(scale(e,1./length_),d);
    let y=length(cross(e,d))/length_;
    (x.is_finite()&&y.is_finite()&&y>0.).then_some((length_,x,y))
}

pub(super) fn normalized(uv:&mut[[f64;2]],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let mut lo=[f64::INFINITY;2];let mut hi=[f64::NEG_INFINITY;2];
    for q in uv.iter(){b.charge(8,c)?;for k in 0..2{
        if !q[k].is_finite(){return Ok(false);}
        lo[k]=lo[k].min(q[k]);hi[k]=hi[k].max(q[k]);
    }}
    let width=(hi[0]-lo[0]).max(hi[1]-lo[1]);
    if !width.is_finite()||width<=0.{return Ok(false);}
    for q in uv{b.charge(8,c)?;for k in 0..2{q[k]=(q[k]-lo[k])/width;}}
    Ok(true)
}

pub(super) fn unfold(points:&[Point],triangles:&[[usize;3]],b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<[f64;2]>>>{
    b.with_live_scope(|b|{
        b.reserve(bytes(points.len(),64)?.checked_add(bytes(triangles.len(),512)?)
            .ok_or("E_LIMIT: actual intrinsic chart traversal")?)?;
        let mut edges=BTreeMap::<Edge,Vec<usize>>::new();
        // A wide, well-shaped seed is less sensitive to tiny facets. The
        // seed has no authority over the eventual admissibility checks.
        let mut seed=None;let mut best=0.;
        for(i,t) in triangles.iter().enumerate(){
            b.charge(80,c)?;
            let [a,z,w]=t.map(|v|points[v]);
            let Some((length_,_,height))=frame(a,z,w)else{return Ok(None);};
            let area=length_*height;
            if area>best{seed=Some(i);best=area;}
            for k in 0..3{edges.entry(edge(t[k],t[(k+1)%3])).or_default().push(i);}
        }
        let Some(seed)=seed else{return Ok(None);};
        let [a,z,w]=triangles[seed];
        let Some((length_,x,y))=frame(points[a],points[z],points[w])else{return Ok(None);};
        let mut uv=vec![None;points.len()];uv[a]=Some([0.,0.]);uv[z]=Some([length_,0.]);uv[w]=Some([x,y]);
        let mut visited=vec![false;triangles.len()];visited[seed]=true;
        let mut queue=VecDeque::from([seed]);let mut placed=0;
        while let Some(i)=queue.pop_front(){
            b.charge(48,c)?;placed+=1;
            let source=triangles[i];
            for k in 0..3{
                let [a,z]=[source[k],source[(k+1)%3]];
                for &f in &edges[&edge(a,z)]{
                    b.charge(16,c)?;
                    if visited[f]{continue;}
                    let next=triangles[f];
                    let Some(k)= (0..3).find(|&j|next[j]==z&&next[(j+1)%3]==a) else{return Ok(None);};
                    let [start,end,unknown]=[next[k],next[(k+1)%3],next[(k+2)%3]];
                    let (Some(q),Some(r))=(uv[start],uv[end])else{return Ok(None);};
                    let dx=r[0]-q[0];let dy=r[1]-q[1];let span=dx.hypot(dy);
                    let Some((length_,x,y))=frame(points[start],points[end],points[unknown])else{return Ok(None);};
                    if !span.is_finite()||span<=0.{return Ok(None);}
                    // Use the actual shared edge as a registered anchor.
                    // Multiple paths with intrinsic holonomy are resolved
                    // only if the resulting full UV field satisfies every
                    // signed metric and topology test.
                    let [u,v]=[dx/length_,dy/length_];
                    let proposal=[q[0]+u*x-v*y,q[1]+v*x+u*y];
                    if proposal.iter().any(|v|!v.is_finite()){return Ok(None);}
                    if uv[unknown].is_none(){uv[unknown]=Some(proposal);}
                    visited[f]=true;queue.push_back(f);
                }
            }
        }
        if placed!=triangles.len(){return Ok(None);}
        let Some(mut out)=uv.into_iter().collect::<Option<Vec<_>>>()else{return Ok(None);};
        if !normalized(&mut out,b,c)?{return Ok(None);}
        Ok(Some(out))
    })
}

// Rows of area-weighted Cauchy-Riemann equations in an intrinsic local frame.
// Solve the regular Dirichlet problem after fixing two distinct boundary
// vertices, using matrix-free preconditioned CG on the normal equations.
struct Residual{index:[usize;6],x:[f64;6],y:[f64;6]}
fn apply(rows:&[Residual],in_:&[f64],out:&mut[f64],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(bytes(out.len(),8)?,c)?;out.fill(0.);
    for row in rows{
        b.charge(128,c)?;
        let mut x=0.;let mut y=0.;
        for j in 0..6{let v=in_[row.index[j]];x+=row.x[j]*v;y+=row.y[j]*v;}
        for j in 0..6{out[row.index[j]]+=row.x[j]*x+row.y[j]*y;}
    }
    Ok(out.iter().all(|v|v.is_finite()))
}
fn product(a:&[f64],z:&[f64])->f64{a.iter().zip(z).map(|(x,y)|x*y).sum()}
pub(super) fn conformal(points:&[Point],triangles:&[[usize;3]],boundary:&[usize],p:&Policy,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<(Vec<[f64;2]>,usize,f64)>>{
    b.with_live_scope(|b|{
        b.reserve(bytes(points.len(),256)?.checked_add(bytes(triangles.len(),192)?)
            .ok_or("E_LIMIT: actual conformal atlas equations and solver vectors")?)?;
        let count=points.len().checked_mul(2).ok_or("E_LIMIT: intrinsic chart coordinates")?;
        let mut perimeter=0.;let mut arclength=Vec::new();arclength.try_reserve_exact(boundary.len())?;
        for (i,&v) in boundary.iter().enumerate(){
            b.charge(24,c)?;arclength.push(perimeter);
            perimeter+=length(sub(points[boundary[(i+1)%boundary.len()]],points[v]));
        }
        if !perimeter.is_finite()||perimeter<=0.{return Ok(None);}
        let anchor=arclength.iter().enumerate().skip(1)
            .min_by(|(_,a),(_,z)|(**a-perimeter*0.5).abs().total_cmp(&(**z-perimeter*0.5).abs())).map(|(i,_)|i);
        let Some(anchor)=anchor else{return Ok(None);};
        let [a,z]=[2*boundary[0],2*boundary[anchor]];
        let fixed=[a,a+1,z,z+1];
        let mut rows=Vec::new();rows.try_reserve_exact(triangles.len())?;
        let mut diagonal=vec![0.;count];
        for &face in triangles{
            b.charge(160,c)?;
            let [start,end,corner]=face.map(|v|points[v]);
            let Some((length_,x,y))=frame(start,end,corner)else{return Ok(None);};
            let d=libm::sqrt(length_*y);
            if !d.is_finite()||d<=0.{return Ok(None);}
            let gx=[-y/d,y/d,0.];let gy=[(x-length_)/d,-x/d,length_/d];
            let row=Residual{index:std::array::from_fn(|j|2*face[j/2]+j%2),
                x:std::array::from_fn(|j|if j%2==0{gx[j/2]}else{-gy[j/2]}),
                y:std::array::from_fn(|j|if j%2==0{gy[j/2]}else{gx[j/2]})};
            for j in 0..6{diagonal[row.index[j]]+=row.x[j]*row.x[j]+row.y[j]*row.y[j];}
            rows.push(row);
        }
        if diagonal.iter().any(|v|!v.is_finite()||*v<=0.){return Ok(None);}
        let mut pins=vec![0.;count];pins[z]=1.;
        let mut projected=vec![0.;count];
        if !apply(&rows,&pins,&mut projected,b,c)?{return Ok(None);}
        let mut residual=projected.iter().map(|x|-*x).collect::<Vec<_>>();
        for &i in &fixed{residual[i]=0.;}
        let rhs=residual.clone();
        let target=p.solve_tolerance*libm::sqrt(product(&rhs,&rhs)).max(1.);
        if !target.is_finite(){return Ok(None);}
        let mut solved=vec![0.;count];
        let mut direction=residual.iter().zip(&diagonal).map(|(r,d)|r/d).collect::<Vec<_>>();
        let mut weighted=product(&residual,&direction);let mut iterations=0;
        while libm::sqrt(product(&residual,&residual))>target&&iterations<p.iterations{
            iterations+=1;b.charge(bytes(count,80)?,c)?;
            if !apply(&rows,&direction,&mut projected,b,c)?{return Ok(None);}
            for &i in &fixed{projected[i]=0.;}
            let curvature=product(&direction,&projected);
            if !curvature.is_finite()||curvature<=0.||!weighted.is_finite()||weighted<=0.{return Ok(None);}
            let step=weighted/curvature;
            for k in 0..count{solved[k]+=step*direction[k];residual[k]-=step*projected[k];}
            let next=residual.iter().zip(&diagonal).map(|(r,d)|r*r/d).sum::<f64>();
            if !next.is_finite()||next<0.{return Ok(None);}
            let beta=next/weighted;
            for k in 0..count{direction[k]=residual[k]/diagonal[k]+beta*direction[k];}
            weighted=next;
        }
        if !apply(&rows,&solved,&mut projected,b,c)?{return Ok(None);}
        for &i in &fixed{projected[i]=0.;}
        let actual=libm::sqrt(projected.iter().zip(&rhs).map(|(a,z)|(a-z).powi(2)).sum::<f64>());
        if !actual.is_finite()||actual>target{return Ok(None);}
        let mut out=solved.chunks_exact(2).zip(pins.chunks_exact(2)).map(|(a,z)|[a[0]+z[0],a[1]+z[1]]).collect::<Vec<_>>();
        if !normalized(&mut out,b,c)?{return Ok(None);}
        Ok(Some((out,iterations,actual)))
    })
}
