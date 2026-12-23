//! Metered subchart of one rectified, parallel pinhole pair. The two
//! crops have the same origin. Pixel coordinates and camera centre stay
//! in the original chart, even when depth is recovered out of order.
use super::*;

pub(crate) fn rectified(q:&Value,left:RgbaImage,right:RgbaImage,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let [f,baseline,cx,cy,near,far,edge]=finite_row::<7>(&q["camera"])?;
    if f<=0.||baseline<=0.||near<=0.||near>=far||edge<=0.||f*baseline/near>384.||
        f*baseline*(1./near-1./far)<4.||[f,baseline,cx,cy,near,far,edge].iter().any(|v|v.abs()>1e7){
        return Err("E_EVIDENCE: rectified calibration or usable disparity interval".into())
    }
    let columns=cap(q,"columns")?;
    let rows=cap(q,"rows")?;
    let step=cap(q,"spacing")?;
    if !(2..=33).contains(&columns)||!(2..=17).contains(&rows)||!(2..=32).contains(&step){
        return Err("E_RANGE: bounded rectified subchart".into())
    }
    let coordinate=|key:&str|->Result<usize>{Ok(usize::try_from(q[key].as_u64().filter(|n|*n<=65536).ok_or("E_RANGE: stereo coordinate")?)?)};
    let (u,v)=(coordinate("u")?,coordinate("v")?);
    let (x,y)=(coordinate("x")?,coordinate("y")?);
    let (w,h)=(coordinate("fullWidth")?,coordinate("fullHeight")?);
    let (rw,rh)=(left.width() as usize,left.height() as usize);
    let margin=(f*baseline/near).ceil() as usize+6;
    if left.dimensions()!=right.dimensions()||u+rw>w||v+rh>h||x<u+5||y<v+5||
        x+(columns-1)*step+5>=u+rw||y+(rows-1)*step+5>=v+rh||
        (u>0&&x<u+margin)||(u+rw<w&&x+(columns-1)*step+margin>=u+rw)||
        !(0. ..w as f64).contains(&cx)||!(0. ..h as f64).contains(&cy){
        return Err("E_FRAME: raster does not cover reciprocal search".into())
    }
    let camera=|offset:f64|Camera::new(&json!([[f,0.,cx-u as f64,-f*offset],[0.,f,cy-v as f64,0.],[0.,0.,1.,0.]]));
    let a=View{image:&left,camera:camera(0.)?};
    let z=View{image:&right,camera:camera(baseline)?};
    let range=[near,far];
    let precision=(f*baseline*(1./near-1./far)).ceil() as usize;
    let p=Numerics{width:precision+1,radius:3,texture:0.0001,correlation:0.82,margin:0.035,
        reciprocal_pixels:0.8,reciprocal_metres:edge/2.,edge,depth_ratio:1.15,alpha:255,
        slope_samples:1,slope_limit:0.,refinement:0};
    b.reserve((columns*rows*4096+p.width*8) as u64)?;
    let mut scores=vec![0.;p.width];
    let mut observed=Vec::with_capacity(rows*columns);
    let mut points=Vec::with_capacity(rows*columns);
    for j in 0..rows{for i in 0..columns{
        let px=x+i*step;
        let py=y+j*step;
        let xy=[(px-u)as f64,(py-v)as f64];
        let hit=observe_pair(a,z,0,xy,range,range,p,&mut scores,b,c)?.map(|pair|{
            let depth=pair.match_[0].depth;
            let position=a.camera.unproject(xy[0],xy[1],depth);
            let mut support=[None;MAX_STEREO_VIEWS];
            support[0]=Some(pair);
            Sample{position,metric_depth:depth,uv:[(px as f64+0.5)/w as f64,(py as f64+0.5)/h as f64],
                correlation:pair.match_[0].correlation.min(pair.match_[1].correlation),
                left_pixel:[(px-u)as i32,(py-v)as i32],support,span_metres:0.}
        });
        // Y up and -Z forward form a proper rotation from camera to glTF.
        points.push(hit.map(|s|[s.position[0],-s.position[1],-s.position[2],s.uv[0],s.uv[1],s.correlation]));
        observed.push(hit);
    }}
    let mut faces=Vec::new();
    // Disambiguate diagonals in world coordinates. Area divided by
    // squared edge length is scale invariant. A folded quad is penalised
    // by the angle between the two oriented face normals.
    let shape=|face:[usize;3]|->Option<([f64;3],f64)>{
        let [Some(a),Some(z),Some(d)]=face.map(|k|points[k])else{return None};
        let u:[f64;3]=std::array::from_fn(|k|z[k]-a[k]);
        let v:[f64;3]=std::array::from_fn(|k|d[k]-a[k]);
        let n=[u[1]*v[2]-u[2]*v[1],u[2]*v[0]-u[0]*v[2],u[0]*v[1]-u[1]*v[0]];
        let area=libm::sqrt(n.iter().map(|x|x*x).sum::<f64>());
        let size=(0..3).map(|k|u[k]*u[k]+v[k]*v[k]+(v[k]-u[k]).powi(2)).sum::<f64>();
        if !area.is_finite()||!size.is_finite()||area<=size*1e-8{return None}
        Some((n.map(|x|x/area),libm::sqrt(12.)*area/size))
    };
    b.charge((rows*columns)as u64*1800,c)?;
    for row in 0..rows-1{for col in 0..columns-1{
        let i=row*columns+col;
        let [a0,b0,c0,d0]=[i,i+1,i+columns,i+columns+1];
        let mut proposed=[None;4];
        for (slot,face) in [[a0,b0,c0],[b0,d0,c0],[a0,b0,d0],[a0,d0,c0]].into_iter().enumerate(){
            proposed[slot]=triangle_contact(face,&observed,a,z,&[],p,1,true,b,c)?;
        }
        let rank=|set:&[Option<SurfaceCandidate>]|{
            let mut last:Option<[f64;3]>=None;
            let (mut n,mut q,mut e)=(0usize,0f64,0f64);
            for t in set.iter().flatten(){
                let Some((normal,compactness))=shape(t.face)else{continue};
                if let Some(other)=last{
                    let cosine=(0..3).map(|k|normal[k]*other[k]).sum::<f64>().clamp(-1.,1.);
                    q-=0.18*(1.-cosine);
                }
                n+=1;q+=t.confidence+0.12*compactness;e+=t.extent;
                last=Some(normal);
            }
            (n,q,e)
        };
        let l=rank(&proposed[..2]);let r=rank(&proposed[2..]);
        let order=l.0.cmp(&r.0).then(l.1.total_cmp(&r.1)).then(r.2.total_cmp(&l.2));
        for candidate in (if order.is_lt(){&proposed[2..]}else{&proposed[..2]}).iter().flatten(){
            if shape(candidate.face).is_some(){faces.push(candidate.face);}
        }
    }}
    if let Some(camera)=q.get("fraction"){
        let fraction=real(camera)?;
        if fraction<=0.||fraction>=1.{return Err("E_RANGE: novel camera must be inside baseline".into())}
        let projected=project(a,z,&observed,&faces,f*baseline,fraction,y-v,y-v+(rows-1)*step,b,c)?;
        return Ok(json!({"projection":projected,"triangles":faces.len(),"depthHypotheses":p.width,
            "independentAcceptance":false,"hiddenGeometryConstructed":false}))
    }
    Ok(json!({"points":points,"faces":faces,"depthHypotheses":p.width,
        "independentAcceptance":false,"hiddenGeometryConstructed":false}))
}

// A translated, rectified pinhole preserves scanlines. Inverse depth is
// affine on a projected plane. Recover the actual two source coordinates
// from that depth, without interpolating texture through visibility gaps.
fn project(a:View<'_>,z:View<'_>,samples:&[Option<Sample>],faces:&[[usize;3]],fb:f64,
           fraction:f64,first:usize,last:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use std::fmt::Write;
    let width=a.image.width() as usize;
    let n=width*(last-first+1);
    b.reserve(n as u64*40)?;
    b.charge(n as u64*80,c)?;
    let mut buffer=vec![0u64;n];
    let linear=|x:u8|{
        let v=f64::from(x)/255.;
        if v<=0.04045{v/12.92}else{libm::pow((v+0.055)/1.055,2.4)}
    };
    let display=|x:f64|{
        let f=if x<=0.0031308{12.92*x}else{1.055*libm::pow(x,1./2.4)-0.055};
        (f*255.).round().clamp(0.,255.)as u64
    };
    let pixel=|v:View<'_>,x:f64,y:usize|->Option<[f64;3]>{
        if x<0.||x>=width as f64-1.{return None}
        let i=x as u32;let t=x-f64::from(i);
        let l=v.image.get_pixel(i,y as u32).0;let r=v.image.get_pixel(i+1,y as u32).0;
        if l[3]!=255||r[3]!=255{return None}
        Some(std::array::from_fn(|k|(1.-t)*linear(l[k])+t*linear(r[k])))
    };
    for &face in faces{
        let [Some(p),Some(q),Some(r)]=face.map(|i|samples[i])else{return Err("E_INTEGRITY: unsupported surface vertex".into())};
        let [p,q,r]=[p,q,r].map(|s|{
            let d=fb/s.metric_depth;
            [f64::from(s.left_pixel[0])-fraction*d,f64::from(s.left_pixel[1]),d]
        });
        let (u,v)=(q[0]-p[0],q[1]-p[1]);let (m,k)=(r[0]-p[0],r[1]-p[1]);
        let area=u*k-v*m;
        // Front-facing in the left camera and the requested camera.
        if area>= -1e-8{continue}
        let lo=p[0].min(q[0]).min(r[0]).ceil().max(0.)as usize;
        let hi=(p[0].max(q[0]).max(r[0]).floor()as usize).min(width-1);
        for y in p[1].min(q[1]).min(r[1])as usize..=p[1].max(q[1]).max(r[1])as usize{
            if y<first||y>last||hi<lo{continue}
            b.charge((hi-lo+1)as u64*768,c)?;
            for x in lo..=hi{
                let dx=x as f64-p[0];let dy=y as f64-p[1];
                let s=(dx*k-dy*m)/area;let t=(u*dy-v*dx)/area;
                if s< -1e-8||t< -1e-8||s+t>1.00000001{continue}
                let d=p[2]+s*(q[2]-p[2])+t*(r[2]-p[2]);
                let depth=(d as f32).to_bits()as u64;
                let slot=&mut buffer[(y-first)*width+x];
                if depth<=*slot>>32||d<=0.{continue}
                let Some(l)=pixel(a,x as f64+fraction*d,y)else{continue};
                let Some(r)=pixel(z,x as f64-(1.-fraction)*d,y)else{continue};
                let mut rgba=255u64;
                for i in 0..3{
                    rgba|=display((1.-fraction)*l[i]+fraction*r[i])<<(24-8*i);
                }
                *slot=(depth<<32)|rgba;
            }
        }
    }
    let mut wire=String::with_capacity(n*16);
    for value in buffer{write!(wire,"{value:016x}")?}
    Ok(json!({"width":width,"rows":last-first+1,"visibilityRgba":wire}))
}
