//! Optional E04 feature transport for multi-drawing work. Match the
//! enrolled artwork-source embeddings of the actual latest emitted scene
//! plate and the next drawing. Move correlated source-encode features in
//! NCTHW *before* learned temporal flow, not pixels after projection.
//! A destination without unambiguous support keeps the ordinary guide.
//! No tracking state or private features are exported to another model.
use super::*;

const SCHEMA:&str="e04.reciprocal-latent/1";

pub(super) fn workspace(axes:&[Value],width:usize,latents:usize)->Result<u64>{
    let cells=product(&[positive(&axes[3])?,positive(&axes[4])?])?;
    // Two descriptor pyramids, one JSON projection at a time, both search
    // maps, per-plane geometry + one borrowed channel of scatter scratch.
    let bytes=product(&[cells,width,192])?.checked_add(product(&[cells,448])?)
        .and_then(|n|n.checked_add(latents.checked_mul(8)?))
        .and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: E04 drawing transport")?;
    Ok(u64::try_from(bytes)?)
}

struct Grid { w:usize,h:usize,dim:usize,data:Vec<f32> }
impl Grid {
    fn read(value:&Value,w:usize,h:usize,dim:usize,b:&mut Budget<'_>)->Result<Self>{
        let count=product(&[w,h,dim])?;
        if value["shape"]!=json!([1,w*h,dim]){
            return Err("E_SHAPE: E04 artwork projection differs from temporal grid".into())
        }
        let source=value["values"].as_array().filter(|v|v.len()==count).ok_or("E_SHAPE: E04 artwork patches")?;
        let mut data=Vec::new();data.try_reserve_exact(count)?;
        for part in source.chunks(2048){
            b.check()?;b.charge(part.len()as u64*24,0)?;
            for item in part{
                let v=finite(item)? as f32;
                if !v.is_finite(){return Err("E_NUMERIC: E04 drawing embedding".into())}
                data.push(v);
            }
        }
        Ok(Self{w,h,dim,data})
    }
    fn pixel(&self,index:usize)->&[f32]{
        &self.data[index*self.dim..(index+1)*self.dim]
    }
    fn reduce(&self,b:&mut Budget<'_>)->Result<Self>{
        let (w,h)=(self.w.div_ceil(2),self.h.div_ceil(2));
        let mut data=Vec::new();data.try_reserve_exact(product(&[w,h,self.dim])?)?;
        for y in 0..h{
            for x in 0..w{
                b.check()?;b.charge((self.dim as u64).saturating_mul(64),0)?;
                let xs=2*x..(2*x+2).min(self.w);
                let ys=2*y..(2*y+2).min(self.h);
                let count=(xs.len()*ys.len())as f64;
                for c in 0..self.dim{
                    let mut sum=0.;
                    for j in ys.clone(){for i in xs.clone(){
                        sum+=self.pixel(j*self.w+i)[c]as f64;
                    }}
                    data.push((sum/count)as f32);
                }
            }
        }
        Ok(Self{w,h,dim:self.dim,data})
    }
}

#[derive(Clone,Copy)]
struct Match { other:usize,margin:f64 }

fn distance(a:&[f32],z:&[f32])->f64{
    let (mut change,mut energy)=(0.,0.);
    for (&x,&y) in a.iter().zip(z){
        let (u,v)=(f64::from(x),f64::from(y));
        change+=(u-v)*(u-v);
        energy+=u*u+v*v;
    }
    if energy==0.{0.}else{change/energy}
}

// The lifted displacement and the stationary alternative both compete.
// Exact ties (e.g. repeated windows or flat sky) have zero margin; never
// turn a traversal-order tie break into a moving subject.
fn match_level(a:&Grid,z:&Grid,coarse:Option<&[Match]>,b:&mut Budget<'_>)->Result<Vec<Match>>{
    let mut out=Vec::new();out.try_reserve_exact(a.w*a.h)?;
    let (pw,ph)=(a.w.div_ceil(2),a.h.div_ceil(2));
    for i in 0..a.w*a.h{
        b.check()?;
        let (x,y)=(i%a.w,i/a.w);
        let (cx,cy,radius)=if let Some(map)=coarse{
            let parent=map[y/2*pw+x/2];
            if parent.margin>0.{
                ((2*(parent.other%pw)+x%2).min(a.w-1),(2*(parent.other/pw)+y%2).min(a.h-1),2)
            }else{(x,y,2)}
        }else{(x,y,pw.max(ph)*2)};
        let (mut best,mut next,mut at)=(f64::INFINITY,f64::INFINITY,i);
        let mut score=|j:usize|{
            let d=distance(a.pixel(i),z.pixel(j));
            if d<best{next=best;best=d;at=j;}else if d<next{next=d;}
        };
        let xs=cx.saturating_sub(radius)..(cx+radius+1).min(a.w);
        let ys=cy.saturating_sub(radius)..(cy+radius+1).min(a.h);
        b.charge((a.dim as u64).saturating_mul(24).saturating_mul((1+xs.len()*ys.len())as u64).saturating_add(64),0)?;
        score(i);
        for row in ys{for col in xs.clone(){
            let j=row*a.w+col;
            if j!=i{score(j)}
        }}
        let margin=if next.is_finite()&&next>best&&next>0.{
            (1.-best/next)*(1.-best).max(0.)
        }else{0.};
        out.push(Match{other:at,margin});
    }
    Ok(out)
}

fn correspond(a:&Grid,z:&Grid,b:&mut Budget<'_>)->Result<(Vec<Match>,Vec<Match>)>{
    // Rectangular and odd grids shrink on each axis independently. At
    // most log2(max(w,h)) levels; never allocate a patches² matrix.
    let lower=if a.w.max(a.h)>5{Some(correspond(&a.reduce(b)?,&z.reduce(b)?,b)?)}else{None};
    let f=match_level(a,z,lower.as_ref().map(|(f,_)|f.as_slice()),b)?;
    let r=match_level(z,a,lower.as_ref().map(|(_,r)|r.as_slice()),b)?;
    Ok((f,r))
}

#[derive(Default,Clone,Copy)]
struct Vote { total:f64, champion:f64, anchor:[f64;2], mass:f64, dx:f64, dy:f64, spread:f64, moving:f64 }
impl Vote{
    fn candidate(&mut self,dx:f64,dy:f64,weight:f64){
        self.total+=weight;
        if weight>self.champion{self.champion=weight;self.anchor=[dx,dy];}
    }
    fn accepts(self,dx:f64,dy:f64)->bool{
        (dx-self.anchor[0]).powi(2)+(dy-self.anchor[1]).powi(2)<=1.
    }
    fn include(&mut self,dx:f64,dy:f64,weight:f64){
        if !self.accepts(dx,dy){return;}
        self.mass+=weight;self.dx+=dx*weight;self.dy+=dy*weight;self.spread+=weight*(dx*dx+dy*dy);
        if dx!=0.||dy!=0.{self.moving+=weight;}
    }
    fn confidence(self)->f64{
        if self.total<=0.||self.mass<=0.||self.moving<=0.{return 0.}
        // If independent tracks collide, averaging differently moving
        // latent material creates doubles. Only a visibly dominant coherent
        // displacement cohort contributes. Equal collisions stay unresolved.
        let dominance=(2.*self.mass/self.total-1.).max(0.);
        let variance=(self.spread/self.mass-(self.dx/self.mass).powi(2)-(self.dy/self.mass).powi(2)).max(0.);
        dominance*self.moving.min(1.)/(1.+variance)
    }
}
/// Fraction of the moving cell's bilinear footprint remaining at one
/// endpoint. The exact endpoint rasters are available; only the interval's
/// inferred displacement is uncertain.
fn endpoint_coverage(from:usize,to:usize,at:usize,w:usize,t:f64)->f64{
    let x=from as i64%w as i64;let y=from/w;
    let dx=to as i64%w as i64-x;
    let dy=to as i64/w as i64-y as i64;
    let u=x as f64+dx as f64*t-(at%w)as f64;
    let v=y as f64+dy as f64*t-(at/w)as f64;
    (1.-u.abs()).max(0.)*(1.-v.abs()).max(0.)
}
fn revealed_endpoint(outgoing:Option<Match>,incoming:Option<Match>,cell:usize,w:usize,t:f64)->Option<(bool,f64)>{
    match(outgoing,incoming){
        (Some(m),None)=>Some((true,m.margin*(1.-endpoint_coverage(cell,m.other,cell,w,t)))),
        (None,Some(m))=>Some((false,m.margin*(1.-endpoint_coverage(m.other,cell,cell,w,t)))),
        // Two moving owners share this source/destination coordinate.
        // Without depth order do not invent a hidden background.
        _=>None,
    }
}

fn splat(i:usize,j:usize,w:usize,t:f64,weight:f64,mut visit:impl FnMut(usize,f64)){
    // Keep an unchanged last column or row numerically exact; a rounded
    // excess must never splat even a tiny contribution past the grid.
    let mix=|a:usize,z:usize|(a as f64+t*(z as f64-a as f64)).clamp(a.min(z)as f64,a.max(z)as f64);
    let (x,y)=(mix(i%w,j%w),mix(i/w,j/w));
    let (x0,y0)=(x.floor()as usize,y.floor()as usize);
    let (u,v)=(x-x.floor(),y-y.floor());
    for (col,p) in [(x0,1.-u),(x0+1,u)]{for (row,q) in [(y0,1.-v),(y0+1,v)]{
        let mass=p*q*weight;
        if mass>0.{visit(row*w+col,mass);}
    }}
}

fn visible(image:&[u8],w:usize,h:usize,gw:usize,gh:usize,b:&mut Budget<'_>)->Result<Vec<bool>>{
    if image.len()!=product(&[w,h,4])?||gw>w||gh>h{return Err("E_SHAPE: E04 fitted drawing patches".into())}
    let mut coverage=vec![false;gw*gh];
    for (y,row) in image.chunks_exact(w*4).enumerate(){
        b.check()?;b.charge((w as u64).saturating_mul(32),0)?;
        for (x,p) in row.chunks_exact(4).enumerate(){
            if p[3]!=0{
                let gx=(x as u64*gw as u64/w as u64)as usize;
                let gy=(y as u64*gh as u64/h as u64)as usize;
                coverage[gy*gw+gx]=true;
            }
        }
    }
    Ok(coverage)
}

/// Reintroduce the retained appearance into the *current* pose coordinates.
/// Unlike a same-index latent blend, a displaced material cell is recalled
/// at its reciprocal correspondence, and an ambiguous or occluded cell
/// keeps the current source feature. This operates before temporal flow.
pub(super) fn recall(
    projected:&mut Value,retained:&Value,current_image:&[u8],retained_image:&[u8],
    frame:[usize;3],axes:&[Value],width:usize,gain:f64,
    call:&impl Fn(&str,Value,&mut Budget<'_>)->Result<Value>,b:&mut Budget<'_>
)->Result<Value>{
    let [_,h,w]=frame;
    let (gw,gh)=(positive(&axes[4])?,positive(&axes[3])?);
    let channels=positive(&axes[1])?;let time=positive(&axes[2])?;
    let n=product(&[gw,gh])?;
    let read=|img:&[u8],b:&mut Budget<'_>|->Result<Grid>{
        b.check()?;b.charge((img.len()as u64).saturating_mul(24),0)?;
        let values=(0..4).flat_map(|k|img.chunks_exact(4).map(move|p|p[k]as f32/127.5-1.)).collect::<Vec<_>>();
        let mut response=call("artwork-source",json!({"media":{"shape":[1,4,h,w],"values":values}}),b)?;
        Grid::read(&response["outputs"]["context"].take(),gw,gh,width,b)
    };
    let cv=visible(current_image,w,h,gw,gh,b)?;
    let rv=visible(retained_image,w,h,gw,gh,b)?;
    let (forward,reverse)=correspond(&read(current_image,b)?,&read(retained_image,b)?,b)?;
    let mut accepted=vec![None;n];
    for(i,pair)in forward.iter().enumerate(){
        let j=pair.other;let reciprocal=reverse[j];
        if cv[i]&&rv[j]&&reciprocal.other==i{
            let margin=pair.margin.min(reciprocal.margin);
            if margin>0.{accepted[i]=Some((j,margin));}
        }
    }
    let count=product(&[n,time,channels])?;
    if projected["shape"]!=retained["shape"]||
       projected["values"].as_array().is_none_or(|v|v.len()!=count)||
       retained["values"].as_array().is_none_or(|v|v.len()!=count){
        return Err("E_SHAPE: actual E04 retained appearance latent".into());
    }
    let mut changed=0usize;
    for block in 0..channels*time{
        b.check()?;b.charge((n as u64).saturating_mul(64),0)?;
        let base=block*n;
        for(i,matched)in accepted.iter().enumerate(){
            let Some((j,confidence))=matched else{continue};
            let a=finite(&projected["values"][base+i])?;
            let z=finite(&retained["values"][base+j])?;
            let blend=gain*confidence;
            let value=((1.-blend)*a+blend*z)as f32;
            if !value.is_finite(){return Err("E_NUMERIC: E04 aligned identity recall".into());}
            if value!=a as f32{projected["values"][base+i]=json!(value);changed+=1;}
        }
    }
    Ok(json!({"schema":"asterion.e04-aligned-recall/1","paired":accepted.iter().filter(|v|v.is_some()).count(),
        "displaced":accepted.iter().enumerate().filter(|(i,v)|v.is_some_and(|(j,_)|*i!=j)).count(),
        "unresolved":accepted.iter().filter(|v|v.is_none()).count(),"changed":changed,
        "learnedCorrespondences":true,"independentIdentityProof":false}))
}

pub(super) fn guide(
    settings:&Value,keys:&KeyFrames,projected:&mut Value,target:&Value,
    latest:&[u8],goal:&[u8],frame:[usize;3],axes:&[Value],width:usize,
    call:&impl Fn(&str,Value,&mut Budget<'_>)->Result<Value>,b:&mut Budget<'_>
)->Result<Value>{
    let strength=positive(&settings["strength"])?;
    if settings["schema"]!=SCHEMA||settings.as_object().is_none_or(|o|o.len()!=2)||strength>100||keys.duration<2{
        return Err("E_TYPE: E04 feature transport settings".into())
    }
    let [frames,h,w]=frame;
    let (gw,gh)=(positive(&axes[4])?,positive(&axes[3])?);
    let (channels,time)=(positive(&axes[1])?,positive(&axes[2])?);
    let n=product(&[gw,gh])?;
    let count=product(&[n,time,channels])?;
    let mut report=json!({"schema":SCHEMA,"strength":strength,"grid":[gw,gh,time,channels],
        "offset":keys.offset,"duration":keys.duration,"paired":0,"moving":0,"changed":0});
    // Intervals containing only protected drawings need no prediction.
    if keys.duration-keys.offset<=1||keys.duration==2{
        keys.guide(projected,target,frames,axes,count,b)?;
        return Ok(report)
    }
    let read=|img:&[u8],b:&mut Budget<'_>|->Result<Grid>{
        b.check()?;b.charge((img.len()as u64).saturating_mul(24),0)?;
        let values=(0..4).flat_map(|k|img.chunks_exact(4).map(move|p|p[k]as f32/127.5-1.)).collect::<Vec<_>>();
        let mut response=call("artwork-source",json!({"media":{"shape":[1,4,h,w],"values":values}}),b)?;
        Grid::read(&response["outputs"]["context"].take(),gw,gh,width,b)
    };
    let av=visible(latest,w,h,gw,gh,b)?;
    let zv=visible(goal,w,h,gw,gh,b)?;
    let (mut forward,reverse)=correspond(&read(latest,b)?,&read(goal,b)?,b)?;
    let (mut paired,mut moving)=(0usize,0usize);
    for (i,pair) in forward.iter_mut().enumerate(){
        let j=pair.other;
        let other=reverse[j];
        pair.margin=if av[i]&&zv[j]&&other.other==i{pair.margin.min(other.margin)}else{0.};
        if pair.margin>0.{paired+=1;moving+=usize::from(i!=j);}
    }
    report["paired"]=json!(paired);report["moving"]=json!(moving);
    let mut source=Vec::new();
    if moving>0{
        source.try_reserve_exact(count)?;
        b.charge((count as u64).saturating_mul(16),0)?;
        for i in 0..count{
            if i%2048==0{b.check()?;}
            source.push(finite(&projected["values"][i])?);
        }
    }
    keys.guide(projected,target,frames,axes,count,b)?;
    if moving==0{return Ok(report)}
    let mut outgoing=vec![None;n];let mut incoming=vec![None;n];
    for (i,pair) in forward.iter().enumerate(){
        if pair.margin>0.&&pair.other!=i{
            outgoing[i]=Some(*pair);
            incoming[pair.other]=Some(Match{other:i,margin:pair.margin});
        }
    }
    let mut votes=vec![Vote::default();n];
    let mut output=vec![0.;n];
    let mut changed=0usize;
    for k in 0..time{
        let t=keys.blend_phase(frames,k,time);
        if t<=0.||t>=1.{continue}
        b.charge((n as u64).saturating_mul(384),0)?;b.check()?;
        votes.fill(Vote::default());
        for (i,pair) in forward.iter().enumerate(){
            if pair.margin<=0.{continue}
            let j=pair.other;
            let (dx,dy)=((j%gw)as f64-(i%gw)as f64,(j/gw)as f64-(i/gw)as f64);
            splat(i,j,gw,t,pair.margin,|d,m|{
                votes[d].candidate(dx,dy,m);
            });
        }
        // A second narrow scatter admits only motion compatible with the
        // strongest actual local splat. No all-pairs collision matrix.
        for (i,pair) in forward.iter().enumerate(){
            if pair.margin<=0.{continue;}
            let j=pair.other;let (dx,dy)=((j%gw)as f64-(i%gw)as f64,(j/gw)as f64-(i/gw)as f64);
            splat(i,j,gw,t,pair.margin,|d,m|votes[d].include(dx,dy,m));
        }
        let reveal=(0..n).map(|i|{
            // Where a known moving feature vacates an endpoint, the other
            // actual endpoint is the only observed paint for the newly
            // exposed location. Use it proportionally instead of keeping a
            // second ghost from ordinary same-position interpolation.
            if votes[i].total>0.&&votes[i].mass*2.<=votes[i].total{None}
            else{revealed_endpoint(outgoing[i],incoming[i],i,gw,t)}
        }).collect::<Vec<_>>();
        for c in 0..channels{
            b.charge((n as u64).saturating_mul(256),0)?;b.check()?;
            output.fill(0.);
            let base=(c*time+k)*n;
            for (i,pair) in forward.iter().enumerate(){
                if pair.margin<=0.{continue}
                let j=pair.other;
                let value=(1.-t)*source[base+i]+t*finite(&target["values"][base+j])?;
                let (dx,dy)=((j%gw)as f64-(i%gw)as f64,(j/gw)as f64-(i/gw)as f64);
                splat(i,j,gw,t,pair.margin,|d,m|if votes[d].accepts(dx,dy){output[d]+=value*m;});
            }
            for i in 0..n{
                let gain=votes[i].confidence()*strength as f64/100.;
                let previous=finite(&projected["values"][base+i])?;
                let revealed=if let Some((closing,confidence))=reveal[i]{
                    let blend=confidence*strength as f64/100.;
                    let observed=if closing{finite(&target["values"][base+i])?}else{source[base+i]};
                    (1.-blend)*previous+blend*observed
                }else{previous};
                let adjusted=if gain>0.{((1.-gain)*revealed+gain*output[i]/votes[i].mass)as f32}else{revealed as f32};
                if !adjusted.is_finite(){return Err("E_NUMERIC: E04 transported feature".into())}
                if adjusted!=previous as f32{
                    projected["values"][base+i]=json!(adjusted);
                    changed+=1;
                }
            }
        }
    }
    report["changed"]=json!(changed);
    Ok(report)
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn exact_matches_move_inside_the_temporal_tensor_but_ties_stay_at_the_plain_guide()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let a=vec![0,0,0,255,255,255,255,255,0,0,0,255];
        let z=vec![255,255,255,255,0,0,0,255,0,0,0,255];
        let keys=KeyFrames{opening:a.clone(),closing:Some(z.clone()),duration:5,offset:0};
        let shape=json!([1,1,1,1,3]);
        let axes=shape.as_array().unwrap();
        let initial=json!({"shape":shape,"values":[1,0,0]});
        let target=json!({"shape":shape,"values":[0,1,0]});
        let settings=json!({"schema":SCHEMA,"strength":100});
        let mut ordinary=initial.clone();
        keys.guide(&mut ordinary,&target,5,axes,3,&mut b)?;
        for ambiguous in [true,false]{
            let read=|name:&str,input:Value,_:&mut Budget<'_>|->Result<Value>{
                assert_eq!(name,"artwork-source");
                let v=if ambiguous{[1,1,1]}else if input["media"]["values"][0].as_f64().unwrap()<0.{[1,-1,0]}else{[0,1,0]};
                Ok(json!({"outputs":{"context":{"shape":[1,3,1],"values":v}}}))
            };
            let mut projected=initial.clone();
            let proof=guide(&settings,&keys,&mut projected,&target,&a,&z,[5,1,3],axes,1,&read,&mut b)?;
            if ambiguous{
                assert_eq!(proof["moving"],0);
                assert_eq!(ordinary,projected);
            }else{
                assert_eq!(proof["moving"],1);
                assert!(proof["changed"].as_u64().unwrap()>0);
                assert_ne!(ordinary,projected);
            }
        }
        Ok(())
    }

    #[test]
    fn known_revealed_endpoints_do_not_keep_double_images_and_conflicting_motion_stays_unknown()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let a=[255,255,255,255,0,0,0,255,0,0,0,255,0,0,0,255,0,0,0,255].to_vec();
        let z=[0,0,0,255,0,0,0,255,0,0,0,255,0,0,0,255,255,255,255,255].to_vec();
        let keys=KeyFrames{opening:a.clone(),closing:Some(z.clone()),duration:5,offset:0};
        let shape=json!([1,1,1,1,5]);let axes=shape.as_array().unwrap();
        let initial=json!({"shape":shape,"values":[1,0,0,0,0]});
        let target=json!({"shape":shape,"values":[0,0,0,0,1]});
        let read=|_:&str,input:Value,_:&mut Budget<'_>|->Result<Value>{
            let v=if input["media"]["values"][0].as_f64().unwrap()>0.{[1,0,0,0,0]}else{[0,0,0,0,1]};
            Ok(json!({"outputs":{"context":{"shape":[1,5,1],"values":v}}}))
        };
        let mut ordinary=initial.clone();keys.guide(&mut ordinary,&target,5,axes,5,&mut b)?;
        assert_eq!(ordinary["values"],json!([0.5,0.,0.,0.,0.5]));
        let mut projected=initial;
        let result=guide(&json!({"schema":SCHEMA,"strength":100}),&keys,&mut projected,&target,&a,&z,[5,1,5],axes,1,&read,&mut b)?;
        assert_eq!(result["moving"],1);
        // An independently known four-cell translation: at its middle
        // only the central cell carries the material, not either endpoint.
        assert_eq!(projected["values"],json!([0.,0.,1.,0.,0.]));
        let mut vote=Vote::default();for(dx,m)in [(4.,0.5),(-4.,0.5)]{vote.candidate(dx,0.,m);}
        for(dx,m)in [(4.,0.5),(-4.,0.5)]{vote.include(dx,0.,m);}
        assert_eq!(vote.confidence(),0.);
        Ok(())
    }

    #[test]
    fn retained_identity_is_recalled_at_new_pose_without_painting_old_location()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let old=[255,255,255,255,0,0,0,255,0,0,0,255,0,0,0,255,0,0,0,255];
        let now=[0,0,0,255,0,0,0,255,0,0,0,255,0,0,0,255,255,255,255,255];
        let shape=json!([1,1,1,1,5]);let axes=shape.as_array().unwrap();
        let retained=json!({"shape":shape,"values":[1,0,0,0,0]});
        let mut current=json!({"shape":shape,"values":[0,0,0,0,0.25]});
        let read=|_:&str,input:Value,_:&mut Budget<'_>|->Result<Value>{
            let v=if input["media"]["values"][0].as_f64().unwrap()>0.{[1,0,0,0,0]}else{[0,0,0,0,1]};
            Ok(json!({"outputs":{"context":{"shape":[1,5,1],"values":v}}}))
        };
        let report=recall(&mut current,&retained,&now,&old,[5,1,5],axes,1,1.,&read,&mut b)?;
        assert_eq!(current["values"],json!([0,0,0,0,1.]));
        assert_eq!(report["displaced"],1);assert_eq!(report["unresolved"],4);
        Ok(())
    }

    #[test]
    fn border_splat_never_writes_to_the_next_row_or_past_the_image(){
        for n in 1..96{
            for k in 0..127{
                let end=n*n-1;
                splat(end,end,n,k as f64/126.,1.,|i,m|{assert_eq!(i,end);assert_eq!(m,1.);});
            }
        }
    }
}
