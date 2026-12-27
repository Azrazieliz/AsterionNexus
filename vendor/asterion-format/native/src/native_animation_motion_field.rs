//! Actual reciprocal raster anchor positions for the ordinary E04 rig law.
//! A small interpolation stencil is selected from the observed regional
//! representation; it does not invent a correspondence or extrapolate an
//! unobserved action. Heldout anchors choose between spatial models.
use super::*;
type XY=[f64;2];
type Field=[Option<XY>;16];
#[derive(Clone,Copy)]struct Sample{p:XY,v:XY}
#[derive(Clone)]pub(super) struct MotionField{anchors:[Option<Sample>;16],pub(super) accepted:bool,pub(super) pairs:usize,pub(super) grid_error:f64,pub(super) measured_error:f64}
fn dist(a:XY,z:XY)->f64{(a[0]-z[0]).powi(2)+(a[1]-z[1]).powi(2)}
fn cross2(a:XY,z:XY)->f64{a[0]*z[1]-a[1]*z[0]}
fn xy_sub(a:XY,z:XY)->XY{[a[0]-z[0],a[1]-z[1]]}
fn point(v:&Value)->Result<XY>{let v=rows(v)?;if v.len()!=2{return Err("E_SHAPE: actual observed raster anchor".into());}Ok([finite(&v[0])?,finite(&v[1])?])}
pub(super) fn grid(field:&[Option<XY>],p:XY,omit:Option<usize>)->Option<XY>{
    if p.iter().any(|v|!(0. ..=1.).contains(v)){return None;}
    let x=(p[0]*4.-0.5).clamp(0.,3.);let y=(p[1]*4.-0.5).clamp(0.,3.);let ix=x.floor()as usize;let iy=y.floor()as usize;
    let mut sum=[0.;2];let mut mass=0.;for dy in 0..2{for dx in 0..2{let w=if dx==0{1.-(x-ix as f64)}else{x-ix as f64}*if dy==0{1.-(y-iy as f64)}else{y-iy as f64};
        let k=(iy+dy).min(3)*4+(ix+dx).min(3);if omit==Some(k){continue;}if let Some(v)=field[k]{sum[0]+=w*v[0];sum[1]+=w*v[1];mass+=w;}}}
    (mass>0.).then(||sum.map(|v|v/mass))
}
fn interpolated(anchors:&[Option<Sample>;16],p:XY,omit:Option<usize>)->Option<XY>{
    if p.iter().any(|v|!(0. ..=1.).contains(v)){return None;}
    // Search all actually observed candidates, then form a tetra-stencil
    // of the four closest. The stencil has no synthetic regional centre.
    let mut nearest=[(f64::INFINITY,usize::MAX);4];
    for (i,s) in anchors.iter().enumerate(){if Some(i)==omit{continue;}let Some(s)=s else{continue;};
        let d=dist(s.p,p);if d==0.{return Some(s.v);}
        let q=(d,i);if let Some(at)=nearest.iter().position(|&old|q.0<old.0||q.0==old.0&&q.1<old.1){
            for k in (at+1..4).rev(){nearest[k]=nearest[k-1];}nearest[at]=q;
        }
    }
    let mut result=None::<(f64,XY)>;
    for a in 0..2{for z in a+1..3{for k in z+1..4{
        if nearest[k].1==usize::MAX{continue;}
        let s=anchors[nearest[a].1]?;let t=anchors[nearest[z].1]?;let u=anchors[nearest[k].1]?;
        let e=xy_sub(t.p,s.p);let f=xy_sub(u.p,s.p);let d=xy_sub(p,s.p);let den=cross2(e,f);
        if den.abs()<=f64::EPSILON*(dist(t.p,s.p)+dist(u.p,s.p)){continue;}
        let y=cross2(d,f)/den;let z=cross2(e,d)/den;let x=1.-y-z;
        if x<0.||y<0.||z<0.{continue;} // no extrapolation outside observed hull
        let score=nearest[a].0+nearest[k].0+dist(t.p,p);
        let value=[x*s.v[0]+y*t.v[0]+z*u.v[0],x*s.v[1]+y*t.v[1]+z*u.v[1]];
        if result.is_none_or(|old|score<old.0){result=Some((score,value));}
    }}}
    result.map(|v|v.1)
}
impl MotionField{
    pub(super) fn read(row:&Value,canvas:[usize;2],field:&[Option<XY>],b:&mut Numeric,c:&AtomicBool)->Result<Self>{
        if field.len()!=16||canvas.contains(&0){return Err("E_SHAPE: actual regional motion field".into());}
        let pixels=rows(&row["sourceAnchorPixels"])?;let margins=rows(&row["reciprocalMargins"])?;
        if pixels.len()!=16||margins.len()!=16{return Err("E_SHAPE: exact pixel anchor evidence roster".into());}
        let valid_hash=|key:&str|row[key].as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit()));
        let window=index(&row["windowFrames"])?;let interval=index(&row["windowInterval"])?;
        if !valid_hash("windowSourceSha256")||!valid_hash("windowEvidenceDigest")||window<2||interval>=window-1{
            return Err("E_BINDING: exact observed source-window interval identity".into());
        }
        let mut anchors=[None;16];let mut known:Field=[None;16];
        for i in 0..16{b.charge(32,c)?;let Some(v)=field[i]else{continue;};if pixels[i].is_null(){continue;}
            let [x,y]=point(&pixels[i])?;let m=finite(&margins[i])?;
            if m<=0.||x.fract()!=0.||y.fract()!=0.||x<0.||y<0.||x>=canvas[0]as f64||y>=canvas[1]as f64{return Err("E_EVIDENCE: exact reciprocal source raster anchor".into());}
            let p=[(x+0.5)/canvas[0]as f64,(y+0.5)/canvas[1]as f64];
            anchors[i]=Some(Sample{p,v});known[i]=Some(v);
        }
        let mut grid_error=0.;let mut measured_error=0.;let mut pairs=0usize;let mut heldout_points=Vec::<XY>::new();
        // Leave out each actual reciprocal source location. Both candidates
        // get identical remaining observed vectors; neither can train on
        // the sample being checked. No synthetic hold or unknown appears
        // as a heldout correspondence.
        for (i,s) in anchors.iter().enumerate(){let Some(s)=s else{continue;};b.charge(512,c)?;
            if let (Some(a),Some(z))=(grid(&known,s.p,Some(i)),interpolated(&anchors,s.p,Some(i))){
                grid_error+=dist(a,s.v);measured_error+=dist(z,s.v);pairs+=1;heldout_points.push(s.p);
            }
        }
        // A single heldout point or one collinear row does not establish
        // spatial field transfer. Require genuinely two-dimensional
        // independent heldout support before choosing the reconstruction.
        let mut rank_two=false;
        if let Some(&origin)=heldout_points.first(){for &a in &heldout_points{for &z in &heldout_points{
            let d=xy_sub(a,origin);let e=xy_sub(z,origin);
            if cross2(d,e).abs()>f64::EPSILON*(dist(a,origin)+dist(z,origin)){rank_two=true;break;}
        }if rank_two{break;}}}
        let accepted=rank_two&&measured_error<grid_error&&grid_error.is_finite()&&measured_error.is_finite();
        Ok(Self{anchors,accepted,pairs,grid_error,measured_error})
    }
    pub(super) fn source_points(&self)->Vec<XY>{self.anchors.iter().flatten().map(|s|s.p).collect()}
    pub(super) fn measured_at(&self,p:XY)->Option<XY>{self.anchors.iter().flatten().find(|s|s.p==p).map(|s|s.v).or_else(||self.at(p))}
    pub(super) fn at(&self,p:XY)->Option<XY>{if self.accepted{interpolated(&self.anchors,p,None)}else{None}}
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn heldout_shifted_anchors_recover_actual_spatial_motion_not_grid_misplacement()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<25);
        let mut pixels=Vec::new();let mut field=Vec::new();
        // Nonuniform observed fallback locations from four-by-four cells.
        // Ground truth is a spatially varying motion, not uniform travel.
        for k in 0..16{let x=15+25*(k%4)+if k%2==0{4}else{-4};let y=15+25*(k/4)+if k/4%2==0{-4}else{4};
            let p=[(x as f64+0.5)/100.,(y as f64+0.5)/100.];pixels.push(json!([x,y]));field.push(Some([0.24*p[0]-0.11*p[1],0.05+0.17*p[1]]));}
        let field_row=json!({"sourceAnchorPixels":pixels,"reciprocalMargins":vec![1.;16],"windowSourceSha256":"a".repeat(64),"windowEvidenceDigest":"b".repeat(64),"windowFrames":2,"windowInterval":0});
        let law=MotionField::read(&field_row,[100,100],&field,&mut b,&cancel)?;
        assert!(law.accepted&&law.pairs>=2,"{} {} {}",law.pairs,law.grid_error,law.measured_error);
        let p=[0.49,0.51];let estimated=law.at(p).unwrap();assert!(dist(estimated,[0.24*p[0]-0.11*p[1],0.05+0.17*p[1]])<1e-20);
        println!("actual heldout anchor pairs={} grid SSE={} measured SSE={}",law.pairs,law.grid_error,law.measured_error);assert!(law.measured_error<law.grid_error*1e-8);
        assert!(law.at([0.0,0.0]).is_none());Ok(())
    }
}
