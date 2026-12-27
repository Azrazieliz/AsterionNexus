//! Motion-compensated continuation of a real previous picture pair.
//! Measured reciprocal screen flow predicts one step in material space;
//! unsupported disocclusions remain learned pixels, not a held image or
//! a signed claim about invisible geometry.
use super::*;

#[derive(Clone,Copy,Default)]
struct Cell{mass:f64,champion:f64,d:[f64;2],agreed:f64,value:[f64;4],clear:f64}
impl Cell{
    fn candidate(&mut self,delta:[f64;2],weight:f64){
        self.mass+=weight;
        if weight>self.champion{self.champion=weight;self.d=delta;}
    }
    fn include(&mut self,delta:[f64;2],weight:f64,p:[f64;4]){
        if (self.d[0]-delta[0]).hypot(self.d[1]-delta[1])>1.{return;}
        self.agreed+=weight;
        for i in 0..4{self.value[i]+=weight*p[i];}
    }
    fn target(&self)->Option<([f64;4],f64)>{
        if self.mass>0.{
            let dominance=(2.*self.agreed/self.mass-1.).max(0.);
            if dominance>0.&&self.agreed>0.{
                return Some((self.value.map(|x|x/self.agreed),dominance*self.agreed.min(1.)));
            }
            // Contradictory converging motion is occlusion ambiguity,
            // not permission to mix two differently moving pigments.
            None
        }else if self.clear>0.{Some(([0.;4],self.clear.min(1.)))}else{None}
    }
}
#[derive(Clone,Copy)]
struct Proposal{x1:f64,y1:f64,d:[f64;2],strength:f64,value:[f64;4]}
pub(super) struct Target{cells:Vec<Cell>,pub(super) predicted:usize,pub(super) clear:usize}
impl Target{
    pub(super) fn at(&self,pixel:usize)->Option<([f64;4],f64)>{self.cells.get(pixel)?.target()}
}
pub(super) fn workspace(w:usize,h:usize)->Result<u64>{
    let bytes=product(&[w,h,std::mem::size_of::<Cell>()+std::mem::size_of::<Proposal>()])?.checked_add(product(&[w.div_ceil(8),h.div_ceil(8),128])?)
        .and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: actual boundary transport workspace")?;
    Ok(u64::try_from(bytes)?)
}
pub(super) fn grid(field:&[([f64;2],f64)],x:f64,y:f64,w:usize,h:usize)->([f64;2],f64){
    let nx=w.div_ceil(8);let ny=h.div_ceil(8);
    let u=((x-4.)/8.).clamp(0.,(nx-1)as f64);let v=((y-4.)/8.).clamp(0.,(ny-1)as f64);
    let i=u.floor()as usize;let j=v.floor()as usize;
    let a=u-i as f64;let z=v-j as f64;let mut delta=[0.;2];let mut trust=0.;
    let mut votes=[([0.;2],0.);4];let mut used=0usize;
    for(col,wx)in [(i,1.-a),((i+1).min(nx-1),a)]{for(row,wy)in [(j,1.-z),((j+1).min(ny-1),z)]{
        let (d,q)=field[row*nx+col];let mass=q*wx*wy;
        if mass>0.{votes[used]=(d,mass);used+=1;}
    }}
    let votes=&votes[..used];let total=votes.iter().map(|(_,m)|m).sum::<f64>();
    if let Some((winner,_))=votes.iter().max_by(|a,z|a.1.total_cmp(&z.1)){
        for(d,m)in votes.iter(){if (d[0]-winner[0]).hypot(d[1]-winner[1])<=1.{
            trust+=m;delta[0]+=m*d[0];delta[1]+=m*d[1];
        }}
    }
    if trust<=0.{return ([0.;2],0.);}
    (delta.map(|d|d/trust),(2.*trust-total).max(0.).min(1.))
}
fn sample(bytes:&[u8],x:f64,y:f64,w:usize,h:usize,table:&[f64;256])->Option<[f64;4]>{
    if !(0. ..=(w-1)as f64).contains(&x)||!(0. ..=(h-1)as f64).contains(&y){return None;}
    let x0=x.floor()as usize;let y0=y.floor()as usize;let u=x-x0 as f64;let v=y-y0 as f64;
    let mut result=[0.;4];
    for(col,wx)in [(x0,1.-u),((x0+1).min(w-1),u)]{for(row,wy)in [(y0,1.-v),((y0+1).min(h-1),v)]{
        let i=(row*w+col)*4;let p=splice_sample(&bytes[i..i+4],table);
        for k in 0..4{result[k]+=wx*wy*p[k];}
    }}
    Some(result)
}
fn visit(x:f64,y:f64,w:usize,h:usize,weight:f64,mut apply:impl FnMut(usize,f64)){
    if !x.is_finite()||!y.is_finite()||x<= -1.||y<= -1.||x>=w as f64||y>=h as f64{return;}
    let i=x.floor()as i64;let j=y.floor()as i64;let u=x-i as f64;let v=y-j as f64;
    for(col,wx)in [(i,1.-u),(i+1,u)]{for(row,wy)in [(j,1.-v),(j+1,v)]{
        let mass=weight*wx*wy;
        if mass>0.&&col>=0&&row>=0&&col<w as i64&&row<h as i64{apply(row as usize*w+col as usize,mass);}
    }}
}
pub(super) fn transport(prior:&[u8],w:usize,h:usize,field:&[([f64;2],f64)],table:&[f64;256],b:&mut Budget<'_>)->Result<Option<Target>>{
    let pixels=product(&[w,h])?;let stride=product(&[pixels,4])?;
    if prior.len()!=stride*2||field.len()!=w.div_ceil(8)*h.div_ceil(8){return Err("E_SHAPE: actual boundary motion field".into());}
    if !field.iter().any(|(d,q)|*q>0.&&d[0].hypot(d[1])>=0.5){return Ok(None);}
    if field.iter().any(|(d,q)|!q.is_finite()||!(0.0..=1.0).contains(q)||d.iter().any(|v|!v.is_finite())){
        return Err("E_NUMERIC: observed boundary flow".into());
    }
    let(before,last)=prior.split_at(stride);
    let mut cells=vec![Cell::default();pixels];
    // Use real source coordinates: support is measured at the earlier
    // picture, then transferred to the latest *observed* material and
    // projected one further step. No same-index extrapolation of colour.
    let mut proposals=Vec::<Proposal>::new();proposals.try_reserve_exact(pixels)?;
    for y in 0..h{
        b.check()?;b.charge((w as u64).saturating_mul(384),0)?;
        for x in 0..w{
            let p=y*w+x;let (d,confidence)=grid(field,x as f64,y as f64,w,h);
            if confidence<=0.||d[0].hypot(d[1])<0.5{continue;}
            let a=splice_sample(&before[p*4..p*4+4],table);
            if a[3]<=0.{continue;}
            let x1=x as f64+d[0];let y1=y as f64+d[1];
            let Some(z)=sample(last,x1,y1,w,h,table)else{continue;};
            if z[3]<=0.{continue;}
            let here=splice_sample(&last[p*4..p*4+4],table);
            let error=|first:[f64;4],second:[f64;4]|(0..4).map(|k|(first[k]-second[k]).powi(2)).sum::<f64>();
            let registered=error(a,z);let stationary=error(a,here);
            // Reject an unrelated pixel even when the regional
            // displacement itself was independently reciprocal.
            if registered>0.025||registered>stationary+1e-10{continue;}
            let strength=confidence*(1.-registered/0.025).max(0.);
            if strength<=0.{continue;}
            visit(x1+d[0],y1+d[1],w,h,strength,|i,m|cells[i].candidate(d,m));
            // A previous exact transparent sample at the latest moving
            // material location is observable clear backing. Do not guess
            // opaque paint behind a moving foreground.
            let ix=x1.round()as usize;let iy=y1.round()as usize;
            if ix<w&&iy<h{let at=iy*w+ix;
                if before[at*4+3]==0&&last[at*4+3]>0{cells[at].clear=cells[at].clear.max(strength);}
            }
            proposals.push(Proposal{x1,y1,d,strength,value:z});
        }
    }
    // Reuse the exact source assignments; do not repeat registration or
    // pixel interpolation for the independent collision-consensus pass.
    b.charge((proposals.len()as u64).saturating_mul(96),0)?;
    for (i,p) in proposals.into_iter().enumerate(){
        if i%4096==0{b.check()?;}
        visit(p.x1+p.d[0],p.y1+p.d[1],w,h,p.strength,|i,m|cells[i].include(p.d,m,p.value));
    }
    let predicted=cells.iter().filter(|cell|cell.mass>0.&&cell.target().is_some()).count();
    let clear=cells.iter().filter(|cell|cell.mass==0.&&cell.clear>0.).count();
    if predicted==0{return Ok(None);}
    Ok(Some(Target{cells,predicted,clear}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn extrapolated_articulated_material_uses_observed_pixels_without_duplicating_old_pose()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let (w,h)=(24,8);let mut pair=vec![0u8;2*w*h*4];
        // Nonuniform material covers two cells that move exactly 4 px.
        for (frame,x0) in [(0,2),(1,6)]{for y in 2..6{for x in x0..x0+3{
            let p=(frame*w*h+y*w+x)*4;pair[p..p+4].copy_from_slice(&[200,((x-x0)*60)as u8,30,255]);
        }}}
        let field=vec![([4.,0.],1.);w.div_ceil(8)*h.div_ceil(8)];
        let table=std::array::from_fn(|i|i as f64/255.);
        let result=transport(&pair,w,h,&field,&table,&mut b)?.unwrap();
        assert_eq!(result.predicted,12);assert_eq!(result.clear,12);
        assert_eq!(result.at(3*w+10),Some(([200./255.,0.,30./255.,1.],1.)));
        assert_eq!(result.at(3*w+6),Some(([0.;4],1.)));
        assert_eq!(result.at(0),None);
        Ok(())
    }
    #[test]fn real_reciprocal_pixels_drive_the_material_boundary_prediction()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:200_000_000,..Default::default()},&cancel);
        let(w,h)=(64usize,48usize);let mut pair=vec![0u8;2*w*h*4];
        for(frame,dx)in [(0,0usize),(1,4usize)]{for y in 6..42{for x in 6..42{
            let at=(frame*w*h+y*w+x+dx)*4;
            let tone=|c:usize|((x*13+y*7+c*37+x*y)%137*255/136)as u8;
            pair[at..at+4].copy_from_slice(&[tone(0),tone(1),tone(2),255]);
        }}}
        let field=crate::knowledge_media::animation_boundary_motion(&mut pair,w,h,&mut b)?;
        let matches=field.iter().filter(|(d,q)|*q>0.8&&*d==[4.,0.]).count();
        assert!(matches>5,"actual reciprocal flow has only {matches} supporting cells");
        let table:[f64;256]=std::array::from_fn(|i|{let v=i as f64/255.;if v<=0.04045{v/12.92}else{libm::pow((v+0.055)/1.055,2.4)}});
        let target=transport(&pair,w,h,&field,&table,&mut b)?.unwrap();
        assert_eq!(target.predicted,1296);
        // This overlapping translation never independently observed clear
        // backing at the future vacated edge; don't invent it.
        assert_eq!(target.clear,0);
        Ok(())
    }

}
