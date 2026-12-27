//! Whole-object alpha evidence from actual transparent-source pixels.
//! Contour-normal constraints supply one projected dimension, not
//! fabricated 2D landmark correspondence or metric 3D observations.
use super::*;
type P2=[f64;2];
enum Coverage<'a>{Alpha(&'a[Value]),ObservedRgb(Vec<bool>)}
struct Alpha<'a>{w:usize,h:usize,values:Coverage<'a>,proof:Value}
/// An opaque source may still expose a physically observed complete
/// background/foreground color separation. Only an independently
/// border-connected background and one isolated complementary region
/// with an observed RGB gap above the entire border-color variation and
/// quantization uncertainty admit this evidence. No model or semantic
/// interpretation supplies the mask, and ambiguous holes/crops abstain.
fn separated_opaque(w:usize,h:usize,values:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Option<(Vec<bool>,Value)>>{
    let n=w.checked_mul(h).ok_or("E_LIMIT: actual opaque source raster")?;
    let scratch=(n as u64).checked_mul(16).ok_or("E_LIMIT: actual original background separation workset")?;
    if scratch>b.max_bytes.saturating_sub(b.live_bytes){return Ok(None);}
    let result=b.with_live_scope(|b|->Result<Option<(Vec<bool>,Value)>>{
        b.reserve(scratch)?;
        let mut rgb=Vec::<[u8;3]>::with_capacity(n);
        for i in 0..n{b.charge(32,c)?;let mut pixel=[0;3];for k in 0..3{
            let v=scalar(&values[k*n+i])?;if !(-1. ..=1.).contains(&v){return Ok(None);}
            pixel[k]=((v+1.)*127.5).round()as u8;
        }rgb.push(pixel);}
        let mut lo=[u8::MAX;3];let mut hi=[0u8;3];let mut border=0usize;
        for (i,p)in rgb.iter().enumerate(){b.charge(4,c)?;let x=i%w;let y=i/w;
            if x!=0&&y!=0&&x+1!=w&&y+1!=h{continue;}
            for k in 0..3{lo[k]=lo[k].min(p[k]);hi[k]=hi[k].max(p[k]);}border+=1;
        }
        let noise=(0..3).map(|k|u32::from(hi[k]-lo[k]).pow(2)).sum::<u32>();
        // One 8-bit source code in each RGB channel is the observable
        // quantization uncertainty; never label a transition within it.
        let noise_floor=noise.checked_add(3).ok_or("E_LIMIT: actual border chromatic variance")?;
        let mut background=Vec::with_capacity(n);
        for p in &rgb{b.charge(8,c)?;
            background.push((0..3).all(|k|p[k]>=lo[k].saturating_sub(1)&&p[k]<=hi[k].saturating_add(1)));
        }
        if background.iter().all(|&v|v){return Ok(None);}
        let neighbor=|i:usize,diagonal:bool|->[Option<usize>;8]{
            let x=i%w;let y=i/w;
            let mut out=[None;8];let mut k=0;
            for dy in -1i32..=1{for dx in -1i32..=1{
                if dx==0&&dy==0||!diagonal&&dx!=0&&dy!=0{continue;}
                let x=x as i64+i64::from(dx);let y=y as i64+i64::from(dy);
                if x>=0&&y>=0&&x<w as i64&&y<h as i64{out[k]=Some(y as usize*w+x as usize);k+=1;}
            }}out
        };
        // Require strong actual transitions around the entire separated
        // region. A smooth backdrop gradient, a partially unresolved same-
        // colored boundary, or cropped object is not whole-object evidence.
        let mut min_boundary=u32::MAX;let mut edges=0usize;
        for i in 0..n{b.charge(16,c)?;if !background[i]{continue;}
            for j in neighbor(i,false).into_iter().flatten(){if background[j]{continue;}b.charge(16,c)?;
                let separation=(0..3).map(|k|(i32::from(rgb[i][k])-i32::from(rgb[j][k])).unsigned_abs().pow(2)).sum::<u32>();
                if separation<=noise_floor{return Ok(None);}
                min_boundary=min_boundary.min(separation);edges+=1;
            }
        }
        if edges==0{return Ok(None);}
        let mut seen=vec![false;n];let mut pending=Vec::with_capacity(n);
        seen[0]=true;pending.push(0);let mut cursor=0;
        while cursor<pending.len(){b.charge(32,c)?;let i=pending[cursor];cursor+=1;
            for j in neighbor(i,false).into_iter().flatten(){if background[j]&&!seen[j]{seen[j]=true;pending.push(j);}}
        }
        if (0..n).any(|i|background[i]&&!seen[i]){return Ok(None);}
        // Any interior color-matched hole or detached non-background
        // region is observationally ambiguous for a single silhouette.
        let foreground=(0..n).find(|&i|!background[i]).unwrap();
        pending.clear();cursor=0;seen[foreground]=true;pending.push(foreground);
        while cursor<pending.len(){b.charge(32,c)?;let i=pending[cursor];cursor+=1;
            for j in neighbor(i,true).into_iter().flatten(){if !background[j]&&!seen[j]{seen[j]=true;pending.push(j);}}
        }
        if seen.iter().any(|&v|!v){return Ok(None);}
        let pixels=pending.len();
        let mask=background.into_iter().map(|v|!v).collect::<Vec<_>>();
        let mut hash=Sha256::new();for &v in &mask{hash.update([u8::from(v)]);}
        Ok(Some((mask,json!({"schema":"asterion.e03-observed-opaque-rgb-region/1","maskSha256":format!("{:x}",hash.finalize()),
            "actualBorderSamples":border,"borderMinimumRgb":lo,"borderMaximumRgb":hi,
            "observedBorderSquaredColorSpread":noise,"quantizationSquaredUncertainty":3,
            "minimumActualBoundarySquaredColorGap":min_boundary,"actualBoundaryAdjacencies":edges,
            "retainedRegionPixels":pixels,"remainingBackgroundBorderConnected":true,"singleComplementConnected":true,
            "semanticSegmentationClaimed":false,"metricDepthEstablished":false}))))
    })?;
    if result.is_some(){b.reserve(n as u64+1024)?;}
    Ok(result)
}
impl<'a> Alpha<'a>{
    fn read(reference:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let m=&reference["media"];let shape=rows(&m["shape"])?;
        if shape.len()!=4||shape[0]!=1||shape[1]!=4{return Ok(None);}
        let(h,w)=(count(&shape[2])?,count(&shape[3])?);if w<3||h<3{return Ok(None);}
        let n=w.checked_mul(h).ok_or("E_LIMIT: actual alpha raster")?;
        let v=rows(&m["values"])?;if v.len()!=n.checked_mul(4).unwrap_or(0){return Ok(None);}
        let values=&v[n*3..];let mut foreground=false;let mut transparent_border=true;let mut opaque=true;
        for(y,row) in values.chunks_exact(w).enumerate(){b.charge(w as u64,c)?;
            for(x,v)in row.iter().enumerate(){let a=scalar(v)?;
                if (x==0||y==0||x==w-1||y==h-1)&&a!= -1.{transparent_border=false;}
                foreground|=a==1.;opaque&=a==1.;
            }
        }
        if transparent_border&&foreground{
            return Ok(Some(Self{w,h,values:Coverage::Alpha(values),proof:json!({"schema":"asterion.e03-original-alpha-coverage/1"})}));
        }
        if opaque{
            if let Some((mask,proof))=separated_opaque(w,h,v,b,c)?{
                return Ok(Some(Self{w,h,values:Coverage::ObservedRgb(mask),proof}));
            }
        }
        // Partially cropped transparent sources and ordinary ambiguous
        // opaque scenes still have no established whole-region outline.
        Ok(None)
    }
    fn basis(&self)->&'static str{match &self.values{Coverage::Alpha(_)=>"actual-source-alpha",Coverage::ObservedRgb(_)=>"observed-separable-opaque-rgb-region"}}
    fn normal_observation(&self)->&'static str{match &self.values{Coverage::Alpha(_)=>"actual-alpha-contour-normal",Coverage::ObservedRgb(_)=>"actual-opaque-rgb-contour-normal"}}
    fn curvature_observation(&self)->&'static str{match &self.values{Coverage::Alpha(_)=>"actual-alpha-curvature-normal",Coverage::ObservedRgb(_)=>"actual-opaque-rgb-curvature-normal"}}
    fn pixel(&self,x:usize,y:usize)->f64{let i=y*self.w+x;match &self.values{
        Coverage::Alpha(values)=>(values[i].as_f64().unwrap()+1.)*0.5,
        Coverage::ObservedRgb(mask)=>f64::from(u8::from(mask[i])),
    }}
    fn sample(&self,p:P2)->Option<f64>{
        if p[0]<0.||p[1]<0.||p[0]>=self.w as f64-1.||p[1]>=self.h as f64-1.{return None;}
        let x=p[0].floor()as usize;let y=p[1].floor()as usize;let u=p[0]-x as f64;let v=p[1]-y as f64;
        Some((1.-v)*((1.-u)*self.pixel(x,y)+u*self.pixel(x+1,y))+v*((1.-u)*self.pixel(x,y+1)+u*self.pixel(x+1,y+1)))
    }
}
struct Raster{mask:Vec<bool>,vertices:Vec<Vec<P2>>,reach:Vec<Vec<f64>>}
fn edge(a:P2,z:P2,p:P2)->f64{(z[0]-a[0])*(p[1]-a[1])-(z[1]-a[1])*(p[0]-a[0])}
fn raster(asset:&Value,camera:&Value,w:usize,h:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Raster>>{
    let n=w.checked_mul(h).ok_or("E_LIMIT: complete projected silhouette")?;
    let matrix=[vector::<4>(&camera["matrix"][0])?,vector::<4>(&camera["matrix"][1])?,vector::<4>(&camera["matrix"][2])?];
    let parts=rows(&asset["components"])?;
    let vertices=parts.iter().try_fold(0usize,|sum,p|->Result<usize>{sum.checked_add(rows(&p["vertices"])?.len()).ok_or_else(||"E_LIMIT: actual projected silhouette vertices".into())})?;
    let memory=(n as u64).checked_add((vertices as u64).checked_mul(64).ok_or("E_LIMIT: projected silhouette fields")?).ok_or("E_LIMIT: actual silhouette workspace")?;
    b.reserve(memory)?;let mut out=Raster{mask:vec![false;n],vertices:Vec::new(),reach:Vec::new()};
    for part in parts{
        let mut points=Vec::new();
        for v in rows(&part["vertices"])?{b.charge(64,c)?;let p=vector::<3>(v)?;
            let q=matrix.map(|r|r[3]+(0..3).map(|i|r[i]*p[i]).sum::<f64>());
            if q[2]<=1e-8||q.iter().any(|v|!v.is_finite()){return Ok(None);}
            let p=[q[0]/q[2],q[1]/q[2]];
            // Complete silhouette requires all projected vertices inside
            // the captured image; no invented off-camera geometry support.
            if p[0]<0.||p[1]<0.||p[0]>=w as f64-1.||p[1]>=h as f64-1.{return Ok(None);}
            points.push(p);
        }
        let mut radius=vec![0f64;points.len()];
        for f in rows(&part["triangles"])?{b.charge(64,c)?;let ids=vector_face(f,points.len())?;
            let p=ids.map(|i|points[i]);let d=edge(p[0],p[1],p[2]);if !d.is_finite(){return Ok(None);}
            for i in 0..3{let z=(i+1)%3;let length=(p[i][0]-p[z][0]).hypot(p[i][1]-p[z][1]);
                radius[ids[i]]=radius[ids[i]].max(length);radius[ids[z]]=radius[ids[z]].max(length);}
            if d==0.{continue;}
            let x0=p.iter().map(|v|v[0]).fold(f64::INFINITY,f64::min).ceil()as usize;
            let x1=p.iter().map(|v|v[0]).fold(f64::NEG_INFINITY,f64::max).floor()as usize;
            let y0=p.iter().map(|v|v[1]).fold(f64::INFINITY,f64::min).ceil()as usize;
            let y1=p.iter().map(|v|v[1]).fold(f64::NEG_INFINITY,f64::max).floor()as usize;
            if x0>x1||y0>y1{continue;}
            let cost=(x1-x0+1)as u64*(y1-y0+1)as u64;b.charge(cost.checked_mul(16).ok_or("E_LIMIT: actual silhouette raster work")?,c)?;
            for y in y0..=y1{for x in x0..=x1{let q=[x as f64,y as f64];
                if (0..3).all(|i|edge(p[i],p[(i+1)%3],q)*d>=0.){out.mask[y*w+x]=true;}
            }}
        }
        out.vertices.push(points);out.reach.push(radius);
    }
    Ok(Some(out))
}
#[derive(Clone,Copy)]struct Score{difference:usize,union:usize,overlap:usize}
impl Score{fn error(self)->f64{self.difference as f64/self.union.max(1)as f64}}
fn score(alpha:&Alpha<'_>,raster:&Raster,b:&mut Budget,c:&AtomicBool)->Result<Score>{
    let mut out=Score{difference:0,union:0,overlap:0};
    for(y,row)in raster.mask.chunks_exact(alpha.w).enumerate(){b.charge(alpha.w as u64,c)?;for(x,&a)in row.iter().enumerate(){
        let z=alpha.pixel(x,y)>=0.5;out.difference+=usize::from(a!=z);out.union+=usize::from(a||z);out.overlap+=usize::from(a&&z);
    }}Ok(out)
}
fn normal(mask:&[bool],p:P2,w:usize,h:usize)->Option<P2>{
    let x=p[0].round()as usize;let y=p[1].round()as usize;if x==0||y==0||x>=w-1||y>=h-1{return None;}
    let mut inside=0usize;let mut n=[0f64,0.];
    for dy in -1i32..=1{for dx in -1i32..=1{
        let at=(y as i64+i64::from(dy))as usize*w+(x as i64+i64::from(dx))as usize;
        if mask[at]{inside+=1;n[0]-=f64::from(dx);n[1]-=f64::from(dy);}
    }}
    let length=n[0].hypot(n[1]);if inside==0||inside==9||length<=0.{None}else{Some(n.map(|v|v/length))}
}
fn boundary(alpha:&Alpha<'_>,p:P2,n:P2,radius:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<P2>>{
    let radius=radius.min((alpha.w as f64).hypot(alpha.h as f64));
    let steps=(radius*2.).ceil()as usize;if steps==0{return Ok(None);}
    // Scan the exact source alpha along the projected outward normal.
    // A unique foreground-to-transparent transition supports one
    // displacement; competing or opposite transitions remain unresolved.
    let mut previous=None::<(f64,f64)>;let mut crossing=None;
    for i in 0..=steps{b.charge(32,c)?;let t=-radius+2.*radius*i as f64/steps as f64;
        let q=[p[0]+n[0]*t,p[1]+n[1]*t];let Some(a)=alpha.sample(q)else{previous=None;continue};
        if let Some((before,old))=previous{
            if (old>=0.5)!=(a>=0.5){
                if crossing.is_some()||old<0.5{return Ok(None);}
                crossing=Some(before+(t-before)*(old-0.5)/(old-a));
            }
        }previous=Some((t,a));
    }
    Ok(crossing.map(|t|[p[0]+n[0]*t,p[1]+n[1]*t]))
}
pub(super) struct EdgeObservation{pub component:usize,pub edge:[usize;2],pub view:usize,pub image:P2,pub normal:P2,pub curvature:f64,pub observation:&'static str}
pub(super) struct Evidence{pub view:usize,pub rows:Vec<Value>,pub edges:Vec<EdgeObservation>,before:Score,pub basis:&'static str,pub proof:Value}
fn projected(point:[f64;3],camera:&Value)->Result<Option<P2>>{
    let matrix=[vector::<4>(&camera["matrix"][0])?,vector::<4>(&camera["matrix"][1])?,vector::<4>(&camera["matrix"][2])?];
    let q=matrix.map(|r|r[3]+(0..3).map(|i|r[i]*point[i]).sum::<f64>());
    if q[2]<=1e-8||q.iter().any(|v|!v.is_finite()){return Ok(None);}
    let p=[q[0]/q[2],q[1]/q[2]];
    Ok(p.iter().all(|v|v.is_finite()).then_some(p))
}
fn curved_edges(asset:&Value,camera:&Value,view:usize,alpha:&Alpha<'_>,r:&Raster,b:&mut Budget,c:&AtomicBool)->Result<Vec<EdgeObservation>>{
    let mut output=Vec::new();
    for (component,part) in rows(&asset["components"])?.iter().enumerate(){
        let vertices=rows(&part["vertices"])?;let mut edges=BTreeSet::new();
        for row in rows(&part["triangles"])?{b.charge(32,c)?;let tri=vector_face(row,vertices.len())?;
            for i in 0..3{let mut e=[tri[i],tri[(i+1)%3]];e.sort_unstable();if edges.insert(e){b.reserve(64)?;}}
        }
        for edge in edges{b.charge(96,c)?;
            let [a,z]=edge.map(|i|r.vertices[component][i]);let d=[z[0]-a[0],z[1]-a[1]];
            let len=d[0].hypot(d[1]);if len<=2.{continue;} // no two independently resolved raster positions
            let p=vector::<3>(&vertices[edge[0]])?;let q=vector::<3>(&vertices[edge[1]])?;
            let midpoint=std::array::from_fn(|i|p[i]*0.5+q[i]*0.5);
            let Some(m)=projected(midpoint,camera)?else{continue;};
            let Some(n)=normal(&r.mask,m,alpha.w,alpha.h)else{continue;};
            // The projected edge must actually follow the observed
            // silhouette tangent, rather than crossing its boundary.
            if (n[0]*d[0]+n[1]*d[1]).abs()>len*0.5{continue;}
            let radius=(len*0.5).max(1.);
            let(Some(ta),Some(tz),Some(tm))=(boundary(alpha,a,n,radius,b,c)?,boundary(alpha,z,n,radius,b,c)?,boundary(alpha,m,n,radius,b,c)?)else{continue;};
            let displacement=|p:P2,q:P2|n[0]*(q[0]-p[0])+n[1]*(q[1]-p[1]);
            // Perspective screen parameter is not blindly 1/2.
            let t=((m[0]-a[0])*d[0]+(m[1]-a[1])*d[1])/(len*len);
            if !(0. ..=1.).contains(&t){continue;}
            let curvature=displacement(m,tm)-((1.-t)*displacement(a,ta)+t*displacement(z,tz));
            if !curvature.is_finite()||curvature.abs()<=1.{continue;}
            b.reserve(128)?;output.push(EdgeObservation{component,edge,view,image:tm,normal:n,curvature,observation:alpha.curvature_observation()});
        }
    }Ok(output)
}
pub(super) fn measure(asset:&Value,reference:&Value,camera:&Value,view:usize,heldout:bool,excluded:&BTreeSet<(String,usize)>,b:&mut Budget,c:&AtomicBool)->Result<Option<Evidence>>{
    measure_inner(asset,reference,camera,view,heldout,true,excluded,b,c)
}
pub(super) fn measure_without_subdivision(asset:&Value,reference:&Value,camera:&Value,view:usize,heldout:bool,excluded:&BTreeSet<(String,usize)>,b:&mut Budget,c:&AtomicBool)->Result<Option<Evidence>>{
    measure_inner(asset,reference,camera,view,heldout,false,excluded,b,c)
}
fn measure_inner(asset:&Value,reference:&Value,camera:&Value,view:usize,heldout:bool,details:bool,excluded:&BTreeSet<(String,usize)>,b:&mut Budget,c:&AtomicBool)->Result<Option<Evidence>>{
    b.with_live_scope(|b|{
        let Some(alpha)=Alpha::read(reference,b,c)?else{return Ok(None)};
        let Some(r)=raster(asset,camera,alpha.w,alpha.h,b,c)?else{return Ok(None)};
        let before=score(&alpha,&r,b,c)?;if before.overlap==0{return Ok(None);}
        let mut rows_out=Vec::new();
        if !heldout{
            for (component,part) in rows(&asset["components"])?.iter().enumerate(){
                let id=part["id"].as_str().ok_or("E_TYPE: actual silhouette component")?;
                for (vertex,&p) in r.vertices[component].iter().enumerate(){
                    b.charge(16,c)?;
                    if excluded.contains(&(id.to_owned(),vertex)){continue;}
                    let Some(n)=normal(&r.mask,p,alpha.w,alpha.h)else{continue;};
                    let radius=(r.reach[component][vertex]*0.5).max(1.);
                    let Some(target)=boundary(&alpha,p,n,radius,b,c)?else{continue;};
                    // One pixel of uncertainty represents actual raster
                    // sampling, not a claim of tangent correspondence.
                    b.reserve(512+id.len()as u64)?;
                    rows_out.push(json!({"component":id,"vertex":vertex,"view":view,"partition":"fit",
                        "image":target,"sigma":[1.,1.],"normal":n,"sourceObservation":alpha.normal_observation()}));
                }
            }
        }
        let edges=if heldout||!details{Vec::new()}else{
            let limit=b.max_work;b.max_work=b.work.saturating_add(limit.saturating_sub(b.work)/2);
            let measured=b.with_live_scope(|b|curved_edges(asset,camera,view,&alpha,&r,b,c));b.max_work=limit;
            match measured{Ok(edges)=>edges,Err(e)if ["E_BUDGET","E_LIMIT","E_RESOURCE"].iter().any(|code|e.to_string().contains(code))=>Vec::new(),Err(e)=>return Err(e)}
        };
        Ok(Some(Evidence{view,rows:rows_out,edges,before,basis:alpha.basis(),proof:alpha.proof.clone()}))
    })
}
pub(super) fn evaluate(e:&Evidence,asset:&Value,reference:&Value,camera:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    b.with_live_scope(|b|{
        let Some(alpha)=Alpha::read(reference,b,c)?else{return Ok(None);};
        if alpha.basis()!=e.basis||alpha.proof!=e.proof{return Err("E_INTEGRITY: exact original contour evidence changed".into());}
        let Some(r)=raster(asset,camera,alpha.w,alpha.h,b,c)?else{return Ok(None);};
        let after=score(&alpha,&r,b,c)?;
        Ok(Some(json!({"view":e.view,"coverageBasis":e.basis,"coverageProof":e.proof,"contourNormalFitRows":e.rows.len(),"originalSymmetricDifferencePixels":e.before.difference,
            "refinedSymmetricDifferencePixels":after.difference,"originalUnionPixels":e.before.union,"refinedUnionPixels":after.union,
            "originalRelativeSilhouetteError":e.before.error(),"refinedRelativeSilhouetteError":after.error()})))
    })
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn two_exact_source_cutouts_nominate_real_editable_mid_edge_detail_not_heldout()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<30);let(w,h)=(24,24);let area=w*h;
        let asset=json!({"components":[{"id":"panel","vertices":[[4.,4.,1.],[16.,4.,1.],[16.,16.,1.],[4.,16.,1.]],
            "triangles":[[0,1,2],[0,2,3]],"uv":[[0.,0.],[1.,0.],[1.,1.],[0.,1.]],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],
            "weights":[[1.],[1.],[1.],[1.]],"joint_indices":[[0],[0],[0],[0]],"material":0,"faceMaterials":[0,1]}],
            "joints":[{}],"surfaceConstruction":{"components":[{"component":"panel","protectedVertices":[],"featureEdges":[],"faceLabels":["front","back"]}]}});
        let mut evidence=Vec::new();
        for(view,dy)in [(0,0usize),(1,2),(2,1)]{
            let mut values=vec![-1.;area*4];
            for x in 4..=16{let start=if (8..=12).contains(&x){2}else{4};for y in start+dy..=16+dy{values[3*area+y*w+x]=1.;}}
            let reference=json!({"media":{"shape":[1,4,h,w],"values":values}});
            let camera=json!({"matrix":[[1,0,0,0],[0,1,0,dy],[0,0,0,1]]});
            let found=measure(&asset,&reference,&camera,view,view==2,&BTreeSet::new(),&mut b,&c)?.expect("actual projected silhouette");
            if view<2{assert!(found.edges.iter().any(|e|e.edge==[0,1]));}else{assert!(found.edges.is_empty());}
            evidence.push(found);
        }
        let detail=super::super::reference_detail::refine(&asset,&evidence,&mut b,&c)?.expect("source corroborated midpoint");
        let part=&detail.asset["components"][0];assert_eq!(part["vertices"][4],json!([10.,4.,1.]));
        assert_eq!(part["uv"][4],json!([0.5,0.]));assert_eq!(part["weights"][4],json!([1.]));
        assert_eq!(part["joint_indices"][4],json!([0]));assert_eq!(part["triangles"].as_array().unwrap().len(),3);
        assert_eq!(part["faceMaterials"],json!([0,1,0]));assert_eq!(detail.asset["surfaceConstruction"]["components"][0]["faceLabels"],json!(["front","back","front"]));
        assert_eq!(detail.rows.len(),2);assert!(detail.rows.iter().all(|r|r["vertex"]==4&&r["view"]!=2));
        assert_eq!(&part["vertices"].as_array().unwrap()[..4],asset["components"][0]["vertices"].as_array().unwrap());
        Ok(())
    }
    #[test]fn actual_opaque_isolated_rgb_region_supports_heldout_geometry_without_semantic_guess()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let(w,h)=(24usize,24usize);let area=w*h;
        let mut values=vec![1.;area*4];
        // Opaque white studio background; fully captured contrast-separated
        // object. Real foreground edges, not fabricated alpha bytes.
        for y in 4..=14{for x in 4..=16{
            values[y*w+x]= -1.;values[area+y*w+x]=0.;values[2*area+y*w+x]= -0.5;
        }}
        let reference=json!({"media":{"shape":[1,4,h,w],"values":values}});
        let camera=json!({"matrix":[[1,0,0,0],[0,1,0,0],[0,0,0,1]]});
        let asset=|end:f64|json!({"components":[{"id":"body","vertices":[[4.,4.,1.],[end,4.,1.],[end,14.,1.],[4.,14.,1.]],"triangles":[[0,1,2],[0,2,3]]}]});
        let prior=asset(12.);let excluded=BTreeSet::new();
        let evidence=measure(&prior,&reference,&camera,0,false,&excluded,&mut b,&cancel)?.expect("real isolated opaque color region");
        assert_eq!(evidence.basis,"observed-separable-opaque-rgb-region");
        assert_eq!(evidence.proof["semanticSegmentationClaimed"],false);
        assert!(evidence.rows.iter().any(|r|r["sourceObservation"]=="actual-opaque-rgb-contour-normal"));
        let held=measure(&prior,&reference,&camera,2,true,&excluded,&mut b,&cancel)?.unwrap();
        assert!(held.rows.is_empty());assert!(held.edges.is_empty());
        let after=evaluate(&held,&asset(16.),&reference,&camera,&mut b,&cancel)?.unwrap();
        assert_eq!(after["refinedRelativeSilhouetteError"],0.);
        assert!(after["originalRelativeSilhouetteError"].as_f64().unwrap()>0.);
        // Same-colored interior island is observationally ambiguous, and
        // two detached colors do not establish one complete source object.
        let mut hole=reference.clone();for k in 0..3{hole["media"]["values"][k*area+9*w+9]=json!(1.);}
        assert!(measure(&prior,&hole,&camera,0,false,&excluded,&mut b,&cancel)?.is_none());
        let mut detached=reference.clone();for k in 0..3{detached["media"]["values"][k*area+20*w+20]=json!(-1.);}
        assert!(measure(&prior,&detached,&camera,0,false,&excluded,&mut b,&cancel)?.is_none());
        let mut unclear=reference.clone();unclear["media"]["values"][8]=json!(1.-4./255.);
        unclear["media"]["values"][w+8]=json!(1.-8./255.);
        assert!(measure(&prior,&unclear,&camera,0,false,&excluded,&mut b,&cancel)?.is_none());
        Ok(())
    }
    #[test]fn actual_cutout_contours_and_whole_union_expose_unobserved_outline_error()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let(w,h)=(24,24);let area=w*h;let mut values=vec![-1.;area*4];
        for y in 4..=14{for x in 4..=16{values[3*area+y*w+x]=1.;}}
        let reference=json!({"media":{"shape":[1,4,h,w],"values":values}});
        let camera=json!({"matrix":[[1,0,0,0],[0,1,0,0],[0,0,0,1]]});
        let asset=|end:f64|json!({"components":[{"id":"body","vertices":[[4.,4.,1.],[end,4.,1.],[end,14.,1.],[4.,14.,1.]],
            "triangles":[[0,1,2],[0,2,3]]}]});
        let prior=asset(12.);
        let mut excluded=BTreeSet::new();excluded.insert(("body".to_owned(),0));
        let evidence=measure(&prior,&reference,&camera,0,false,&excluded,&mut b,&c)?.expect("actual isolated source cutout");
        assert!(!evidence.rows.is_empty());assert!(evidence.rows.iter().all(|r|r["vertex"]!=0&&r["partition"]=="fit"));
        let held=measure(&prior,&reference,&camera,2,true,&excluded,&mut b,&c)?.unwrap();assert!(held.rows.is_empty());
        let after=evaluate(&held,&asset(16.),&reference,&camera,&mut b,&c)?.unwrap();
        assert!(after["originalRelativeSilhouetteError"].as_f64().unwrap()>0.);
        assert_eq!(after["refinedRelativeSilhouetteError"],0.);
        let mut opaque=reference.clone();for a in opaque["media"]["values"].as_array_mut().unwrap().iter_mut().skip(3*area){*a=json!(1.);}
        assert!(measure(&prior,&opaque,&camera,0,false,&excluded,&mut b,&c)?.is_none());Ok(())
    }
}
