//! Recover relative pose from original signed two-image correspondences and
//! independently known intrinsics and metric baseline. No scale is inferred
//! from pixels. Both axis assumptions and metric evidence precede the solve.
use super::{add,cap,cross,dot,finite_row,length,luma,observe_pair,real,sample,scale,sub,Budget,Camera,Numerics,Result,V3,View};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};
type M3=[V3;3];

const ID:M3=[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
const W:M3=[[0.,-1.,0.],[1.,0.,0.],[0.,0.,1.]];
fn transpose(m:M3)->M3{std::array::from_fn(|i|m.map(|r|r[i]))}
fn matrix(a:M3,z:M3)->M3{let columns=transpose(z);a.map(|row|columns.map(|v|dot(row,v)))}
fn apply(m:M3,p:V3)->V3{m.map(|r|dot(r,p))}
fn unit(p:V3)->Option<V3>{let n=length(p);(n>1.0e-14&&n.is_finite()).then(||scale(p,1./n))}
fn pose_basis(r:M3)->bool{
    (dot(cross(r[0],r[1]),r[2])-1.).abs()<1.0e-6&&
        (0..3).all(|i|(0..3).all(|j|(dot(r[i],r[j])-ID[i][j]).abs()<1.0e-6))
}
#[derive(Clone,Copy)]
struct Intrinsics{fx:f64,fy:f64,skew:f64,cx:f64,cy:f64}
impl Intrinsics{
    fn new(v:&Value)->Result<Self>{
        let [fx,fy,skew,cx,cy]=finite_row::<5>(v)?;
        if fx<=0.||fy<=0.||!fx.recip().is_finite()||!fy.recip().is_finite(){
            return Err("E_TYPE: actual rectilinear focal gauges".into());
        }
        Ok(Self{fx,fy,skew,cx,cy})
    }
    fn ray(self,p:[f64;2])->V3{let y=(p[1]-self.cy)/self.fy;[(p[0]-self.cx-y*self.skew)/self.fx,y,1.]}
    fn matrix(self)->M3{[[self.fx,self.skew,self.cx],[0.,self.fy,self.cy],[0.,0.,1.]]}
    fn pixel(self,p:V3)->Option<[f64;2]>{
        if p[2]<=0.||!p[2].is_finite(){return None;}
        let h=apply(self.matrix(),p);
        let uv=[h[0]/p[2],h[1]/p[2]];
        uv.iter().all(|v|v.is_finite()).then_some(uv)
    }
    fn world_basis(self,camera:Camera)->Result<M3>{
        let r3=camera.left[2];
        let r2=scale(sub(camera.left[1],scale(r3,self.cy)),1./self.fy);
        let r1=scale(sub(sub(camera.left[0],scale(r3,self.cx)),scale(r2,self.skew)),1./self.fx);
        let r=[r1,r2,r3];
        if !pose_basis(r){return Err("E_EVIDENCE: signed primary rectilinear intrinsics do not reproduce the actual proper metric camera".into());}
        Ok(r)
    }
}

// Jacobi over fixed-size symmetric normal matrices; deterministic ordering
// and separate rank/finite gates cover critical surfaces with no unique E.
fn eigen<const N:usize>(mut a:[[f64;N];N],sweeps:usize,tol:f64,b:&mut Budget,c:&AtomicBool)->Result<([f64;N],[[f64;N];N])>{
    let mut v=[[0.;N];N];for (i,row) in v.iter_mut().enumerate(){row[i]=1.;}
    for sweep in 0..=sweeps{
        b.charge((N*N)as u64,c)?;
        let mut last:f64=0.;let mut scale_:f64=0.;
        for i in 0..N{scale_=scale_.max(a[i][i].abs());for j in i+1..N{last=last.max(a[i][j].abs());}}
        if !scale_.is_finite()||scale_<=0.||!last.is_finite(){break;}
        if last<=scale_*tol{
            let mut ids:[usize;N]=std::array::from_fn(|i|i);
            ids.sort_by(|i,j|a[*j][*j].total_cmp(&a[*i][*i]).then(i.cmp(j)));
            return Ok((ids.map(|i|a[i][i]),ids.map(|i|v.map(|row|row[i]))));
        }
        if sweep==sweeps{break;}
        for i in 0..N{for j in i+1..N{
            b.charge((8*N+32)as u64,c)?;
            let off=a[i][j];if off.abs()<=scale_*tol{continue;}
            let delta=(a[j][j]-a[i][i])/(2.*off);
            let t=if delta>=0.{1./(delta+delta.hypot(1.))}else{-1./(-delta+delta.hypot(1.))};
            if !t.is_finite(){return Err("E_NUMERIC: original relative-pose eigensolve".into());}
            let x=1./t.hypot(1.);let y=t*x;
            a[i][i]-=t*off;a[j][j]+=t*off;a[i][j]=0.;a[j][i]=0.;
            for k in 0..N{if k!=i&&k!=j{
                let p=a[k][i];let q=a[k][j];
                a[k][i]=x*p-y*q;a[i][k]=a[k][i];a[k][j]=y*p+x*q;a[j][k]=a[k][j];
            }}
            for row in &mut v{let p=row[i];let q=row[j];row[i]=x*p-y*q;row[j]=y*p+x*q;}
        }}
    }
    Err("E_UNACCEPTED: bounded original relative camera eigensolve did not converge".into())
}

#[derive(Clone,Copy)]
struct Row{p:V3,q:V3,left:[f64;2],right:[f64;2]}
fn normalization(rows:&[Row],right:bool)->Result<M3>{
    let ray=|row:&Row|if right{row.q}else{row.p};
    let mut mean=[0.;2];
    let inv=1./rows.len() as f64;
    for row in rows{let xy=ray(row);for i in 0..2{mean[i]+=inv*xy[i];}}
    let mut radius=0.;
    for row in rows{let xy=ray(row);radius+=inv*(xy[0]-mean[0]).hypot(xy[1]-mean[1]);}
    let s=std::f64::consts::SQRT_2/radius;
    if !s.is_finite()||s<=0.||!mean.iter().all(|n|n.is_finite()){
        return Err("E_EVIDENCE: distinct spread of original epipolar correspondences".into());
    }
    Ok([[s,0.,-s*mean[0]],[0.,s,-s*mean[1]],[0.,0.,1.]])
}
fn relative(rows:&[Row],sweeps:usize,tol:f64,rank:f64,defect:f64,b:&mut Budget,c:&AtomicBool)->Result<[(M3,V3);4]>{
    let l=normalization(rows,false)?;let r=normalization(rows,true)?;
    let mut a=[[0.;9];9];
    for row in rows{
        b.charge(430,c)?;
        let p=apply(l,row.p);let q=apply(r,row.q);
        let x:[f64;9]=std::array::from_fn(|i|q[i/3]*p[i%3]);
        for i in 0..9{for j in 0..9{a[i][j]+=x[i]*x[j];}}
    }
    let (lambda,v)=eigen(a,sweeps,tol,b,c)?;
    if lambda[7]<=rank*lambda[0]||lambda[8].abs()>defect*lambda[7]{
        return Err("E_UNACCEPTED: original pair epipolar system is underidentified or inconsistent".into());
    }
    let e:M3=std::array::from_fn(|i|std::array::from_fn(|j|v[8][i*3+j]));
    let e=matrix(transpose(r),matrix(e,l));
    let (vals,vs)=eigen(matrix(transpose(e),e),sweeps,tol,b,c)?;
    if vals[1]<=0.||vals[1]<vals[0]*(1.-defect).powi(2)||vals[2].abs()>defect*defect*vals[0]{
        return Err("E_UNACCEPTED: signed intrinsics and original correspondences do not support an essential matrix".into());
    }
    let v0=vs[0];let v1=vs[1];
    let u0=unit(apply(e,v0)).ok_or("E_NUMERIC: essential first direction")?;
    let q=apply(e,v1);let u1=unit(sub(q,scale(u0,dot(q,u0)))).ok_or("E_NUMERIC: essential second direction")?;
    let u2=cross(u0,u1);let u=transpose([u0,u1,u2]);let vt=[v0,v1,cross(v0,v1)];
    let a=matrix(u,matrix(W,vt));let z=matrix(u,matrix(transpose(W),vt));
    if !pose_basis(a)||!pose_basis(z){return Err("E_UNACCEPTED: required proper metric rotations".into());}
    Ok([(a,u2),(a,scale(u2,-1.)),(z,u2),(z,scale(u2,-1.))])
}
fn closest(p:V3,q:V3,r:M3,t:V3,min_sine:f64,max_gap:f64)->Option<V3>{
    let a=unit(p)?;let z=unit(apply(transpose(r),q))?;
    let center=scale(apply(transpose(r),t),-1.);
    let cosine=dot(a,z);let d=1.-cosine*cosine;
    if !d.is_finite()||d<min_sine*min_sine{return None;}
    let x=dot(a,center);let y=dot(z,center);
    let s=(x-cosine*y)/d;let v=(cosine*x-y)/d;
    if !s.is_finite()||!v.is_finite()||s<=0.||v<=0.{return None;}
    let first=scale(a,s);let second=add(center,scale(z,v));
    let error=length(sub(first,second));
    (error.is_finite()&&error<=max_gap).then(||scale(add(first,second),0.5))
}

// Autonomous fitting anchors for ordinary overlapping original views. The
// independently supplied withheld evidence is not used to estimate pose.
// A bounded photometrically normalized patch bank is intersected in both
// directions; ambiguous correspondences cannot enter the essential solve.
const PATCH_SIDE:usize=5;
const PATCH_COUNT:usize=PATCH_SIDE*PATCH_SIDE;
struct Feature{xy:[f64;2],contrast:f64,signature:[f64;PATCH_COUNT]}
fn features(image:&image::RgbaImage,policy:&Value,p:Numerics,withheld:&[[f64;2]],
    b:&mut Budget,c:&AtomicBool)->Result<Vec<Feature>>{
    let tile=u32::try_from(cap(policy,"tilePixels")?)?;
    let limit=cap(policy,"maximumFeaturesPerImage")?;
    let stride=i32::try_from(cap(policy,"patchSampleStride")?)?;
    if !(5..=128).contains(&tile)||!(1..=4).contains(&stride)||!(12..=1024).contains(&limit){
        return Err("E_TYPE: automatic original feature extent".into());
    }
    let margin=u32::try_from(2*stride+1)?;
    let w=image.width().saturating_sub(2*margin);let h=image.height().saturating_sub(2*margin);
    let mut out=Vec::with_capacity(limit);
    for ty in (0..h).step_by(tile as usize){for tx in (0..w).step_by(tile as usize){
        b.charge(32,c)?;
        let mut feature:Option<Feature>=None;
        for yy in ty..h.min(ty.saturating_add(tile)){for xx in tx..w.min(tx.saturating_add(tile)){
            b.charge(85+u64::try_from(withheld.len())?.saturating_mul(16),c)?;
            let (ix,iy)=(xx+margin,yy+margin);
            let d=u32::try_from(stride)?;
            let pix=|x,y|luma(image.get_pixel(x,y).0,p.alpha);
            let [Some(a),Some(n),Some(w),Some(e),Some(z)]=
                [pix(ix,iy),pix(ix,iy-d),pix(ix-d,iy),pix(ix+d,iy),pix(ix,iy+d)] else{continue;};
            // Prefer a visible local corner over a flat center even when a
            // surrounding window has texture; the full signed variance and
            // two-axis structure check still adjudicate selected candidates.
            if [n,w,e,z].into_iter().all(|v|v==a){continue;}
            let xy=[f64::from(xx+margin),f64::from(yy+margin)];
            // Withheld patch support may not overlap the actual fitting support.
            let clearance=f64::from(2*stride+p.radius+2);
            if withheld.iter().any(|q|(q[0]-xy[0]).abs()<clearance&&(q[1]-xy[1]).abs()<clearance){continue;}
            b.charge(330,c)?;
            let mut raw=[0.;PATCH_COUNT];
            let mut available=true;
            for (i,d) in raw.iter_mut().enumerate(){
                let dx=(i%PATCH_SIDE)as i32-2;let dy=(i/PATCH_SIDE)as i32-2;
                let Some(v)=pix(ix.saturating_add_signed(dx*stride),iy.saturating_add_signed(dy*stride))
                    else{available=false;break;};
                *d=v;
            }
            if !available{continue;}
            let n=PATCH_COUNT as f64;
            let mean=raw.iter().sum::<f64>()/n;
            let raw=raw.map(|v|v-mean);
            let variation=raw.iter().map(|v|v*v).sum::<f64>();
            if variation<=p.texture*n{continue;}
            let(mut gx,mut gy,mut gxy)=(0.,0.,0.);
            for iy in 1..PATCH_SIDE-1{for ix in 1..PATCH_SIDE-1{
                let i=iy*PATCH_SIDE+ix;
                let x=raw[i+1]-raw[i-1];let y=raw[i+PATCH_SIDE]-raw[i-PATCH_SIDE];
                gx+=x*x;gy+=y*y;gxy+=x*y;
            }}
            let contrast=(gx+gy-(gx-gy).hypot(2.*gxy))*0.5;
            if contrast<=p.texture||feature.as_ref().is_some_and(|f|f.contrast>=contrast){continue;}
            let length=variation.sqrt();
            feature=Some(Feature{xy,contrast,signature:raw.map(|v|v/length)});
        }}
        if let Some(feature)=feature{
            if out.len()<limit{out.push(feature);}
            else if let Some((i,_))=out.iter().enumerate().min_by(|(_,x),(_,y)|x.contrast.total_cmp(&y.contrast)){
                b.charge(u64::try_from(limit)?.saturating_mul(8),c)?;
                if feature.contrast>out[i].contrast{out[i]=feature;}
            }
        }
    }}
    Ok(out)
}

#[derive(Clone,Copy)]
struct Candidate{index:usize,best:f64,next:f64}
impl Candidate{
    fn add(&mut self,score:f64,index:usize){
        if score>self.best{self.next=self.best;self.best=score;self.index=index;}
        else if score>self.next{self.next=score;}
    }
    fn unique(self,minimum:f64,margin:f64)->bool{self.best>=minimum&&self.next.is_finite()&&self.best-self.next>=margin}
}

pub(super) fn matching_pixels(images:[&image::RgbaImage;2],policy:&Value,p:Numerics,
    withheld:[&[[f64;2]];2],maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<[[f64;2];2]>>{
    let n=cap(policy,"maximumFeaturesPerImage")?;
    let minimum=real(&policy["minimumPatchCorrelation"])?;
    let margin=real(&policy["minimumDistinctMatchMargin"])?;
    let start=Candidate{index:0,best:f64::NEG_INFINITY,next:f64::NEG_INFINITY};
    if !(12..=1024).contains(&n)||!(0.7 ..=1.).contains(&minimum)||margin<=0.||margin>=1.{
        return Err("E_TYPE: bounded original mutual correspondence search".into());
    }
    let result=b.with_live_scope(|b|->Result<Vec<[[f64;2];2]>>{
        b.reserve(u64::try_from(n)?.checked_mul(1024).and_then(|v|v.checked_add(u64::try_from(maximum).ok()?.checked_mul(512)?))
            .ok_or("E_LIMIT: mutually retained original camera feature banks")?)?;
        let x=features(images[0],policy,p,withheld[0],b,c)?;
        let y=features(images[1],policy,p,withheld[1],b,c)?;
        let mut a=vec![start;x.len()];let mut z=vec![start;y.len()];
        for (i,f) in x.iter().enumerate(){for (j,g) in y.iter().enumerate(){
            b.charge(150,c)?;
            let value=f.signature.iter().zip(g.signature).map(|(x,y)|*x*y).sum::<f64>();
            a[i].add(value,j);z[j].add(value,i);
        }}
        let mut match_order=Vec::with_capacity(x.len());
        for (i,candidate) in a.into_iter().enumerate(){
            if candidate.unique(minimum,margin)&&z[candidate.index].index==i&&z[candidate.index].unique(minimum,margin){
                match_order.push((candidate.best,i,candidate.index));
            }
        }
        b.charge(u64::try_from(match_order.len())?.saturating_mul(16*usize::BITS as u64),c)?;
        match_order.sort_unstable_by(|a,b|b.0.total_cmp(&a.0).then(a.1.cmp(&b.1)));
        Ok(match_order.into_iter().take(maximum).map(|(_,i,j)|{
            [x[i].xy,y[j].xy]
        }).collect())
    })?;
    b.reserve(u64::try_from(result.capacity())?.checked_mul(u64::try_from(std::mem::size_of::<[[f64;2];2]>())?)
        .ok_or("E_LIMIT: actual selected original fitting correspondences")?)?;
    Ok(result)
}

fn image_anchors(images:[&image::RgbaImage;2],intrinsics:[Intrinsics;2],policy:&Value,p:Numerics,
    held:&[Row],maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Row>>{
    b.reserve(u64::try_from(held.len())?.checked_mul(64).ok_or("E_LIMIT: excluded original anchor lattice")?)?;
    let source=held.iter().map(|row|row.left).collect::<Vec<_>>();
    let target=held.iter().map(|row|row.right).collect::<Vec<_>>();
    let pixels=matching_pixels(images,policy,p,[&source,&target],maximum,b,c)?;
    b.reserve(u64::try_from(pixels.len())?.checked_mul(128).ok_or("E_LIMIT: original anchor metric rows")?)?;
    Ok(pixels.into_iter().map(|[left,right]|Row{p:intrinsics[0].ray(left),q:intrinsics[1].ray(right),left,right}).collect())
}

// Jointly refine an original relative camera and the fitted landmark positions
// (eliminated by closest-ray intersection at each trial). Translation moves
// on the externally measured baseline sphere; neither intrinsics nor the
// primary world frame can drift to buy lower residuals.
#[derive(Clone,Copy)]
struct Refiner{iterations:usize,epsilon:f64,huber:f64,step:f64,damping:f64}
impl Refiner{
    fn new(v:&Value)->Result<Self>{
        let out=Self{iterations:cap(v,"maximumIterations")?,epsilon:real(&v["differenceStep"])?,
            huber:real(&v["huberPixels"])?,step:real(&v["maximumPoseStepRadians"])?,damping:real(&v["damping"])?};
        if out.iterations>24||!(1.0e-8..=1.0e-3).contains(&out.epsilon)||
            out.huber<=0.||!(1.0e-3..=0.25).contains(&out.step)||out.damping<=0.||out.damping>1.{
            return Err("E_TYPE: bounded original pose refinement".into());
        }
        Ok(out)
    }
}
type Delta=[f64;5];
fn tangent(t:V3)->Option<[V3;2]>{
    let t=unit(t)?;
    let min=(0..3).min_by(|&i,&j|t[i].abs().total_cmp(&t[j].abs()))?;
    let a=unit(cross(t,ID[min]))?;
    Some([a,cross(t,a)])
}
fn perturb(r:M3,t:V3,basis:[V3;2],baseline:f64,d:Delta)->Option<(M3,V3)>{
    let v=[d[0],d[1],d[2]];
    let a=length(v);
    let next=if a==0.{r}else{
        let axis=unit(v)?;let (si,co)=a.sin_cos();
        transpose(transpose(r).map(|p|add(add(scale(p,co),scale(cross(axis,p),si)),scale(axis,dot(axis,p)*(1.-co)))))
    };
    let direction=add(t,scale(add(scale(basis[0],d[3]),scale(basis[1],d[4])),baseline));
    Some((next,scale(unit(direction)?,baseline)))
}
fn normal_solve(mut a:[[f64;5];5],mut rhs:Delta)->Option<Delta>{
    for i in 0..5{
        let j=(i..5).max_by(|&j,&k|a[j][i].abs().total_cmp(&a[k][i].abs()))?;
        a.swap(i,j);rhs.swap(i,j);
        let diagonal=a[i][i];
        if !diagonal.is_finite()||diagonal.abs()<1.0e-14{return None;}
        for k in i..5{a[i][k]/=diagonal;}
        rhs[i]/=diagonal;
        let pivot=a[i];let right=rhs[i];
        for j in 0..5{
            if j==i{continue;}
            let delta=a[j][i];
            for k in i..5{a[j][k]-=delta*pivot[k];}
            rhs[j]-=delta*right;
        }
    }
    rhs.iter().all(|v|v.is_finite()).then_some(rhs)
}
fn fit_error(row:&Row,k:[Intrinsics;2],r:M3,t:V3,sine:f64)->Option<[f64;4]>{
    let point=closest(row.p,row.q,r,t,sine,f64::MAX)?;
    let a=k[0].pixel(point)?;let z=k[1].pixel(add(apply(r,point),t))?;
    let e=[a[0]-row.left[0],a[1]-row.left[1],z[0]-row.right[0],z[1]-row.right[1]];
    e.iter().all(|v|v.is_finite()).then_some(e)
}
fn robust_energy(e:f64,h:f64)->f64{
    if e<=h{0.5*e*e}else{h*(e-0.5*h)}
}
fn refine(rows:&[Row],k:[Intrinsics;2],mut r:M3,mut t:V3,baseline:f64,sine:f64,
    options:Refiner,b:&mut Budget,c:&AtomicBool)->Result<(M3,V3,usize)>{
    let mut improved=0;
    for _ in 0..options.iterations{
        let axes=tangent(t).ok_or("E_NUMERIC: original baseline tangent")?;
        let mut a=[[0.;5];5];let mut rhs=[0.;5];let mut before=0.;
        let mut shifted=[(r,t);5];
        for i in 0..5{
            let mut d=[0.;5];d[i]=options.epsilon;
            shifted[i]=perturb(r,t,axes,baseline,d).ok_or("E_NUMERIC: bounded original camera difference")?;
        }
        for row in rows{
            b.charge(2500,c)?;
            let Some(e)=fit_error(row,k,r,t,sine)else{return Ok((r,t,improved));};
            let norm=e.iter().map(|q|q*q).sum::<f64>().sqrt();
            if !norm.is_finite(){return Ok((r,t,improved));}
            before+=robust_energy(norm,options.huber);
            let weight=if norm>options.huber{options.huber/norm}else{1.};
            let mut jac=[[0.;4];5];
            for i in 0..5{
                let Some(z)=fit_error(row,k,shifted[i].0,shifted[i].1,sine)else{return Ok((r,t,improved));};
                jac[i]=std::array::from_fn(|j|(z[j]-e[j])/options.epsilon);
            }
            for i in 0..5{
                rhs[i]-=weight*(0..4).map(|j|jac[i][j]*e[j]).sum::<f64>();
                for q in 0..5{a[i][q]+=weight*(0..4).map(|j|jac[i][j]*jac[q][j]).sum::<f64>();}
            }
        }
        for i in 0..5{a[i][i]+=options.damping*a[i][i].max(1.);}
        let Some(mut delta)=normal_solve(a,rhs)else{break;};
        let norm=delta.iter().map(|v|v*v).sum::<f64>().sqrt();
        if !norm.is_finite()||norm<=options.epsilon*0.01{break;}
        if norm>options.step{delta=delta.map(|v|v*options.step/norm);}
        let mut retry=false;
        for shift in [1.,0.5,0.25,0.125]{
            let Some((q,v))=perturb(r,t,axes,baseline,delta.map(|x|x*shift))else{continue;};
            if !pose_basis(q){continue;}
            let mut next=0.;
            for row in rows{
                b.charge(300,c)?;
                let Some(e)=fit_error(row,k,q,v,sine)else{next=f64::INFINITY;break;};
                next+=robust_energy(e.iter().map(|x|x*x).sum::<f64>().sqrt(),options.huber);
            }
            if next.is_finite()&&next<before{
                r=q;t=v;improved+=1;retry=true;break;
            }
        }
        if !retry{break;}
    }
    Ok((r,t,improved))
}

pub(super) fn camera(evidence:&Value,seed:View<'_>,target:&image::RgbaImage,hashes:&[String;2],frame:&Value,
    ranges:[[f64;2];2],p:Numerics,settings:&Value,rectified:bool,b:&mut Budget,c:&AtomicBool)->Result<(Camera,Value)>{
    let params=&settings["stereoRelativePose"];
    if params.is_null()||evidence["schema"]!="asterion.two-original-rectilinear-pose/1"||evidence["sourceSha256"]!=json!(hashes)||
        evidence["frame"]!=*frame||
        (if rectified{evidence["rectifiedWorkingRasters"]!=true||evidence["rectilinearOriginals"]==true}
            else{evidence["rectilinearOriginals"]!=true||evidence["rectifiedWorkingRasters"]==true})||
        evidence["baselineAuthority"]!="independently-measured-original-camera-centres"||
        evidence["rasterExtents"]!=json!([[seed.image.width(),seed.image.height()],[target.width(),target.height()]]){
        return Err("E_EVIDENCE: actual pinned rectilinear originals and independent baseline authority".into());
    }
    let left=Intrinsics::new(&evidence["leftIntrinsics"])?;
    let right=Intrinsics::new(&evidence["rightIntrinsics"])?;
    let primary=left.world_basis(seed.camera)?;
    let baseline=real(&evidence["baselineMetres"])?;
    let max_baseline=real(&params["maximumBaselineMetres"])?;
    if baseline<real(&settings["minimumBaselineMetres"])?||baseline>max_baseline||baseline<=0.{
        return Err("E_RANGE: independently measured original baseline outside signed scope".into());
    }
    let refinement=if params["jointPoseRefinement"].is_null(){None}else{Some(Refiner::new(&params["jointPoseRefinement"])?)};
    if refinement.is_some_and(|x|x.huber>p.reciprocal_pixels){
        return Err("E_RANGE: original pose refinement cannot exceed the pair's measured reciprocal tolerance".into());
    }
    let sweeps=cap(params,"eigenSweeps")?;
    let tol=real(&params["eigenTolerance"])?;let rank=real(&params["minimumRelativeRank"])?;
    let defect=real(&params["maximumEssentialDefect"])?;
    let max_pixel=real(&params["maximumReprojectionPixels"])?;
    let min_sine=real(&params["minimumTriangulationSine"])?;
    let gap=real(&params["maximumTriangulationGapMetres"])?;
    if sweeps>256||!(0. ..1.).contains(&tol)||tol==0.||!(0. ..1.).contains(&rank)||rank==0.||
        !(0. ..0.5).contains(&defect)||defect==0.||max_pixel<=0.||max_pixel>p.reciprocal_pixels||
        !(0. ..1.).contains(&min_sine)||min_sine==0.||gap<=0.||gap>p.reciprocal_metres{
        return Err("E_RANGE: signed relative-pose conditioning and geometric consistency bounds".into());
    }
    let auto=evidence["automaticFitting"]==true;
    if !evidence["automaticFitting"].is_null()&&!auto{
        return Err("E_TYPE: explicitly select automatic original fitting or provide original anchors".into());
    }
    let fit=if auto{
        if !evidence["fitting"].is_null()||params["automaticOriginalFeatures"].is_null(){
            return Err("E_EVIDENCE: automatic original fit requires its signed bounds and no competing authored fit".into());
        }
        &[][..]
    }else{evidence["fitting"].as_array().ok_or("E_EVIDENCE: fitting original correspondence partition")?.as_slice()};
    let held=evidence["heldout"].as_array().ok_or("E_EVIDENCE: held-out original correspondence partition")?;
    let maximum=cap(params,"maximumAnchorCount")?;
    if auto{
        let opts=&params["automaticOriginalFeatures"];
        if cap(opts,"maximumConsensusTrials")?>64||!(0.6 ..=1.).contains(&real(&opts["minimumConsensusFraction"])?){
            return Err("E_TYPE: bounded original pose consensus policy".into());
        }
    }
    let count=fit.len().checked_add(held.len()).filter(|n|*n<=maximum)
        .ok_or("E_LIMIT: admitted original epipolar correspondence extent")?;
    if (!auto&&fit.len()<8)||maximum.saturating_sub(held.len())<8||held.len()<4{return Err("E_EVIDENCE: disjoint fitting and withheld relative-pose correspondences".into());}
    let (camera,receipt)=b.with_live_scope(|b|->Result<(Camera,Value)>{
        b.reserve(u64::try_from(count)?.checked_mul(1024).and_then(|n|n.checked_add((p.width as u64).checked_mul(8)?))
            .ok_or("E_LIMIT: relative-pose retained anchors and independent stereo verifier")?)?;
        let mut rows=[Vec::new(),Vec::new()];
        let mut names=BTreeSet::new();
        let mut pixels=[BTreeSet::new(),BTreeSet::new()];
        for (split,source) in [fit,held.as_slice()].into_iter().enumerate(){for row in source{
            b.charge(128,c)?;
            let label=row["id"].as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_EVIDENCE: exact original epipolar landmark identity")?;
            if !names.insert(label){return Err("E_EVIDENCE: relative-pose anchor recurs across original partitions".into());}
            let l=finite_row::<2>(&row["leftPixel"])?;let r=finite_row::<2>(&row["rightPixel"])?;
            for ((xy,set),image) in [l,r].into_iter().zip(&mut pixels).zip([seed.image,target]){
                if !set.insert(xy.map(|x|if x==0.{0}else{x.to_bits()}))||sample(image,xy,p.alpha).is_none(){
                    return Err("E_EVIDENCE: repeated, invisible or invalid original epipolar point".into());
                }
            }
            rows[split].push(Row{p:left.ray(l),q:right.ray(r),left:l,right:r});
        }}
        if auto{
            rows[0]=image_anchors([seed.image,target],[left,right],&params["automaticOriginalFeatures"],p,
                &rows[1],maximum-held.len(),b,c)?;
            if rows[0].len()<8{return Err("E_UNACCEPTED: insufficient unique mutual original fitting correspondences".into());}
        }
        let measure=|row:&Row,r:M3,t:V3|->Option<(f64,V3)>{
            let point=closest(row.p,row.q,r,t,min_sine,gap)?;
            if !(ranges[0][0]..=ranges[0][1]).contains(&point[2]){return None;}
            let px=left.pixel(point)?;let q=right.pixel(add(apply(r,point),t))?;
            let residual=(px[0]-row.left[0]).hypot(px[1]-row.left[1]).max((q[0]-row.right[0]).hypot(q[1]-row.right[1]));
            (residual<=max_pixel).then_some((residual,point))
        };
        let choose=|fit:&[Row],b:&mut Budget|->Result<Option<(M3,V3,f64)>>{
            let candidates=relative(fit,sweeps,tol,rank,defect,b,c)?;
            let mut selected=None;
            for (rot,direction) in candidates{
                let t=scale(direction,baseline);
                let mut worst:f64=0.;let mut accepted=true;
                for row in fit{
                    b.charge(256,c)?;
                    let Some((error,_))=measure(row,rot,t)else{accepted=false;break;};
                    worst=worst.max(error);
                }
                if accepted&&selected.replace((rot,t,worst)).is_some(){
                    return Err("E_UNACCEPTED: multiple source-fit proper poses satisfy the independent metric gauge".into());
                }
            }
            Ok(selected)
        };
        let soft=|err:&dyn std::error::Error|->bool{err.to_string().starts_with("E_UNACCEPTED:")};
        let selected=match choose(&rows[0],b){
            Ok(Some(s))=>Some(s),
            other if auto=>{
                if let Err(e)=other{
                    if !soft(e.as_ref()){return Err(e);}
                }
                let opts=&params["automaticOriginalFeatures"];
                let rounds=cap(opts,"maximumConsensusTrials")?;
                let coverage=real(&opts["minimumConsensusFraction"])?;
                if rounds>64||!(0.6 ..=1.).contains(&coverage){
                    return Err("E_TYPE: bounded original pose consensus policy".into());
                }
                let n=rows[0].len();
                b.reserve(u64::try_from(n)?.checked_mul(384).ok_or("E_LIMIT: simultaneously live original pose consensus sets")?)?;
                let need=((n as f64*coverage).ceil()as usize).max(8);
                // Fixed seed and distinct sample indices. Every trial meters
                // the same real sampled solve; cancelled/budget errors propagate.
                let mut state=0x9e3779b97f4a7c15u64;
                let mut best:Option<(usize,f64,Vec<Row>)>=None;
                for _ in 0..rounds{
                    b.charge(384,c)?;
                    let mut indices=[usize::MAX;8];
                    for j in 0..8{
                        state=state.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
                        let mut i=((state>>32)as usize)%n;
                        while indices[..j].contains(&i){i=(i+1)%n;}
                        indices[j]=i;
                    }
                    let trial=indices.map(|i|rows[0][i]);
                    let (r,t,_)=match choose(&trial,b){
                        Ok(Some(s))=>s,Ok(None)=>continue,Err(e) if soft(e.as_ref())=>continue,Err(e)=>return Err(e)};
                    let mut inliers=Vec::with_capacity(n);
                    let mut residual:f64=0.;
                    for row in &rows[0]{
                        b.charge(256,c)?;
                        if let Some((error,_))=measure(row,r,t){inliers.push(*row);residual+=error*error;}
                    }
                    if inliers.len()<need{continue;}
                    if best.as_ref().is_none_or(|(m,score,_)|inliers.len()>*m||inliers.len()==*m&&residual<*score){
                        best=Some((inliers.len(),residual,inliers));
                    }
                }
                if let Some((_,_,inliers))=best{
                    let selected=choose(&inliers,b)?;
                    rows[0]=inliers;
                    selected
                }else{None}
            },
            other=>other?,
        };
        let (mut rot,mut t,mut fit_error)=selected.ok_or("E_UNACCEPTED: no proper source-fit pose passes cheirality and triangulation")?;
        let mut joint_refinement=0;
        if let Some(options)=refinement{
            let (q,v,count)=refine(&rows[0],[left,right],rot,t,baseline,min_sine,options,b,c)?;
            let mut maximum:f64=0.;
            let mut valid=true;
            for row in &rows[0]{
                b.charge(256,c)?;
                let Some((err,_))=measure(row,q,v)else{valid=false;break;};
                maximum=maximum.max(err);
            }
            if valid&&maximum<=fit_error{
                rot=q;t=v;fit_error=maximum;joint_refinement=count;
            }
        }
        let world=matrix(rot,primary);
        let translation=sub(t,apply(world,seed.camera.origin));
        let k=right.matrix();
        let a=matrix(k,world);let l=apply(k,translation);
        let projection:[[f64;4];3]=std::array::from_fn(|i|[a[i][0],a[i][1],a[i][2],l[i]]);
        let camera=Camera::new(&json!(projection))?;
        let target_view=View{image:target,camera};
        let mut worst:f64=0.;let mut weakest:f64=1.;let mut scores=vec![0.;p.width];
        for row in &rows[1]{
            b.charge(256,c)?;
            let (error,point)=measure(row,rot,t).ok_or("E_UNACCEPTED: original withheld correspondence disagrees with frozen relative pose")?;
            let observed=observe_pair(seed,target_view,0,row.left,ranges[0],ranges[1],p,&mut scores,b,c)?
                .filter(|hit|(hit.pixel[0]-row.right[0]).hypot(hit.pixel[1]-row.right[1])<=max_pixel)
                .ok_or("E_UNACCEPTED: actual withheld target patch disagrees with frozen relative pose")?;
            let relative_ray=left.ray(row.left);
            let metric_difference=length(scale(relative_ray,observed.match_[0].depth-point[2]));
            if !metric_difference.is_finite()||metric_difference>p.reciprocal_metres{
                return Err("E_UNACCEPTED: withheld original stereo depth disagrees with the frozen relative-pose anchors".into());
            }
            worst=worst.max(error);weakest=weakest.min(observed.match_[0].correlation.min(observed.match_[1].correlation));
        }
        Ok((camera,json!({"authority":"verified-relative-pose-from-two-original-images-and-independent-metric-baseline",
            "sourceSha256":hashes[1],"seedSourceSha256":hashes[0],"baselineMetres":baseline,"projection":projection,
            "fittingAuthority":if auto{"bounded-mutual-original-image-features"}else{"signed-original-fit-anchors"},
            "usedMeasuredRectifiedWorkingRasters":rectified,
            "fittingCount":rows[0].len(),"heldoutCount":rows[1].len(),"acceptedJointPoseRefinementIterations":joint_refinement,"maximumFittingReprojectionPixels":fit_error,
            "maximumHeldOutReprojectionPixels":worst,"minimumHeldOutOriginalPatchAgreement":weakest,
            "heldOutUsedToFitCamera":false,"independentShapeDepthQualifiedByCalibration":false})))
    })?;
    b.reserve(8192)?;
    Ok((camera,receipt))
}

#[cfg(test)]
mod future_original_relative_pose{
    use super::*;
    use image::{Rgba,RgbaImage};
    #[test]
    fn original_fit_variable_camera_improves_two_view_error_without_scale_drift(){
        let k=Intrinsics{fx:220.,fy:210.,skew:0.2,cx:180.,cy:160.};
        let baseline=0.2;
        let t=[-baseline,0.,0.];
        let exact_rotation=perturb(ID,t,tangent(t).unwrap(),baseline,[0.012,0.027,-0.009,0.,0.]).unwrap().0;
        let rows=(0..35).map(|i|{
            let p=[((i*13)%53)as f64*0.02-0.5,((i*17)%47)as f64*0.02-0.45,1.3+((i*11)%23)as f64*0.05];
            let left=k.pixel(p).unwrap();let right=k.pixel(add(apply(exact_rotation,p),t)).unwrap();
            Row{p:k.ray(left),q:k.ray(right),left,right}
        }).collect::<Vec<_>>();
        let metric=|r,t|rows.iter().map(|row|{
            fit_error(row,[k,k],r,t,0.02).unwrap().iter().map(|x|x*x).sum::<f64>()
        }).sum::<f64>();
        let (start,shifted)=perturb(ID,t,tangent(t).unwrap(),baseline,[0.011,0.026,-0.007,0.012,0.008]).unwrap();
        let initial=metric(start,shifted);
        let (r,t,n)=refine(&rows,[k,k],start,shifted,baseline,0.02,
            Refiner{iterations:18,epsilon:1.0e-5,huber:2.,step:0.03,damping:0.01},
            &mut Budget::new(1<<24,1<<29),&AtomicBool::new(false)).unwrap();
        assert!(n>0&&pose_basis(r)&&metric(r,t)<initial*0.2);
        assert!((length(t)-baseline).abs()<1.0e-13);
    }

    #[test]
    fn original_feature_bank_excludes_heldout_and_keeps_contrast_distinct_pairing(){
        let make=|offset:u32,bright:bool|RgbaImage::from_fn(160,160,|x,y|{
            if x+offset>=160||x+offset<10||y<12{return Rgba([0,0,0,0]);}
            let x=x+offset;
            let block=100+x/20+19*(y/20);
            let edge=(x%20).abs_diff(10).max((y%20).abs_diff(10));
            let value=if edge<=3{((x.wrapping_mul(1731)^y.wrapping_mul(3913)^((x+3)*(y+5)*97))%113)as u8}else{0};
            let v=if bright{11+value.saturating_mul(2)}else{value+((block%2)*3)as u8};
            Rgba([v,v,v,255])
        });
        let l=make(0,false);let r=make(1,true);
        let intrinsics=Intrinsics{fx:70.,fy:70.,skew:0.,cx:80.,cy:80.};
        let p=Numerics{width:128,radius:2,texture:1.0e-5,correlation:0.95,margin:0.01,
            reciprocal_pixels:0.4,reciprocal_metres:0.04,edge:0.5,depth_ratio:1.2,alpha:255,
            slope_samples:1,slope_limit:0.,refinement:0};
        let policy=json!({"tilePixels":20,"maximumFeaturesPerImage":120,"patchSampleStride":1,
            "minimumPatchCorrelation":0.99,"minimumDistinctMatchMargin":0.02});
        let held=Row{p:[0.,0.,1.],q:[0.,0.,1.],left:[70.,70.],right:[69.,70.]};
        let rows=image_anchors([&l,&r],[intrinsics,intrinsics],&policy,p,&[held],18,
            &mut Budget::new(1<<24,1<<30),&AtomicBool::new(false)).unwrap();
        assert_eq!(rows.len(),18);
        for row in rows{
            assert_eq!(row.left,[row.right[0]+1.,row.right[1]]);
            assert!((row.left[0]-70.).abs()>=6.||(row.left[1]-70.).abs()>=6.);
        }
    }

    #[test]
    fn exact_unregistered_right_camera_needs_independent_metric_gauge_and_original_holdout(){
        let (w,h)=(58u32,48u32);
        let shift=|y:u32|2+(y/12)%3;
        let texture=|x:u32,y:u32|{
            let v=((x.wrapping_mul(1731)^y.wrapping_mul(3913)^((x+3)*(y+5)*97))%251)as u8;
            Rgba([v,v,v,255])
        };
        let left=RgbaImage::from_fn(w,h,texture);
        let right=RgbaImage::from_fn(w,h,|x,y|texture(x+shift(y),y));
        let seed=View{image:&left,camera:Camera::new(&json!([[30.,0.,29.,0.],[0.,30.,24.,0.],[0.,0.,1.,0.]])).unwrap()};
        // Synthetic exact byte identities serve only the future numeric fixture.
        // The ordinary entry computes SHA-256 from the actual original files.
        let hashes=["a".repeat(64),"b".repeat(64)];
        let mut fit=Vec::new();let mut held=Vec::new();
        for (i,y) in [5,8,17,20,29,32,41,44].into_iter().enumerate(){
            for (j,x) in [14,22,32,41,51].into_iter().enumerate(){
                let row=json!({"id":format!("source:{i}:{j}"),"leftPixel":[x,y],"rightPixel":[x-shift(y),y]});
                if (i+j)%4==0{held.push(row);}else{fit.push(row);}
            }
        }
        let mut evidence=json!({"schema":"asterion.two-original-rectilinear-pose/1","sourceSha256":hashes,
            "frame":"metric-source","rectilinearOriginals":true,"rasterExtents":[[w,h],[w,h]],
            "baselineAuthority":"independently-measured-original-camera-centres","baselineMetres":0.2,
            "leftIntrinsics":[30.,30.,0.,29.,24.],"rightIntrinsics":[30.,30.,0.,29.,24.],"fitting":fit,"heldout":held});
        let policy=json!({"minimumBaselineMetres":0.1,"stereoRelativePose":{"maximumAnchorCount":48,"eigenSweeps":128,
            "eigenTolerance":1.0e-13,"minimumRelativeRank":1.0e-10,"maximumEssentialDefect":0.08,
            "minimumTriangulationSine":0.02,"maximumBaselineMetres":0.5,"maximumReprojectionPixels":0.25,
            "maximumTriangulationGapMetres":0.03},"inverseDepthSamples":481,"patchRadiusPixels":2,
            "minimumTextureVariance":1.0e-4,"minimumCorrelation":0.97,"minimumDistinctCorrelationMargin":1.0e-6,
            "maximumReciprocalPixels":0.3,"maximumReciprocalMetres":0.04,"maximumSurfaceEdgeMetres":0.4,
            "maximumNeighbourDepthRatio":1.05,"minimumAlpha":255});
        let p=Numerics::new(&policy).unwrap();let cancel=AtomicBool::new(false);
        let frame=json!("metric-source");
        let project=|v:&Value|camera(v,seed,&right,&hashes,&frame,[[1.,4.];2],p,&policy,false,&mut Budget::new(1<<28,1<<31),&cancel);
        let (recovered,receipt)=project(&evidence).unwrap();
        assert!(length(sub(recovered.origin,[0.2,0.,0.]))<0.003);
        assert!(receipt["minimumHeldOutOriginalPatchAgreement"].as_f64().unwrap()>=p.correlation);
        assert_eq!(receipt["heldOutUsedToFitCamera"],false);
        evidence["heldout"][0]["rightPixel"][0]=json!(48.);
        assert!(project(&evidence).is_err());
        evidence["baselineAuthority"]=json!("guessed-from-image");
        assert!(project(&evidence).is_err());
    }
}
