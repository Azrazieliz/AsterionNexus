//! Native K01 appearance correction of the actual selected geometry.
//! The inferred projective camera provides a screen-depth ordering, not
//! calibrated world visibility or material albedo. Fit only consistent
//! opaque interior chromaticity; independent original views adjudicate it.
use super::*;
#[derive(Clone,Copy)]struct Pixel{depth:f64,material:Option<usize>}
#[derive(Clone,Copy,Default)]struct Chroma{sum:[f64;3],n:u64}
impl Chroma{fn mean(&self)->Option<[f64;3]>{(self.n>0).then(||self.sum.map(|v|v/self.n as f64))}}
fn project(p:[f64;3],matrix:[[f64;4];3])->Option<[f64;3]>{
    let h=matrix.map(|r|r[3]+(0..3).map(|k|r[k]*p[k]).sum::<f64>());
    if h[2]<=0.||h.iter().any(|x|!x.is_finite()){return None;}let out=[h[0]/h[2],h[1]/h[2],h[2]];
    out.iter().all(|v|v.is_finite()).then_some(out)
}
fn edge(a:[f64;3],z:[f64;3],p:[f64;2])->f64{(z[0]-a[0])*(p[1]-a[1])-(z[1]-a[1])*(p[0]-a[0])}
fn chroma(rgb:[f64;3])->Option<[f64;3]>{let sum=rgb.iter().sum::<f64>();(sum>0.&&sum.is_finite()).then(||rgb.map(|v|v/sum))}
fn linear(v:f64)->f64{let x=(v+1.)*0.5;if x<=0.04045{x/12.92}else{((x+0.055)/1.055).powf(2.4)}}
/// Actual projected pixels and inferred positive homogeneous depth. Rows
/// that straddle the camera plane are unresolved rather than clipped by guess.
fn observe(asset:&Value,reference:&Value,camera:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Chroma>>>{
    if camera["model"]!="perspective"{return Ok(None);}
    let media=&reference["media"];let shape=rows(&media["shape"])?;
    if shape.len()!=4||shape[0]!=1||shape[1]!=4{return Ok(None);}
    let(h,w)=(count(&shape[2])?,count(&shape[3])?);let area=w.checked_mul(h).ok_or("E_LIMIT: actual material projection canvas")?;
    let values=rows(&media["values"])?;if w<3||h<3||values.len()!=area.checked_mul(4).ok_or("E_LIMIT: actual source color planes")?{return Ok(None);}
    let materials=rows(&asset["materials"])?;let scratch=(area as u64).checked_mul(std::mem::size_of::<Pixel>()as u64).and_then(|v|v.checked_add(materials.len()as u64*64)).ok_or("E_LIMIT: actual projected material workspace")?;
    if scratch>b.max_bytes.saturating_sub(b.live_bytes)/2{return Ok(None);}
    // Optional color refinement must not consume the actual remaining
    // geometry/export computation. Decline the view when its measured
    // projected raster extent cannot fit this share of the current grant.
    let deadline=b.work.saturating_add(b.max_work.saturating_sub(b.work)/4);
    let final_work=(area as u64).saturating_mul(24);
    if final_work>deadline.saturating_sub(b.work){return Ok(None);}
    b.with_live_scope(|b|{
        b.reserve(scratch)?;let mut raster=vec![Pixel{depth:f64::INFINITY,material:None};area];
        let matrix=[vector::<4>(&camera["matrix"][0])?,vector::<4>(&camera["matrix"][1])?,vector::<4>(&camera["matrix"][2])?];
        for component in rows(&asset["components"])?{
            let vertices=rows(&component["vertices"])?;let triangles=rows(&component["triangles"])?;
            let default=count(&component["material"])?;let partition=component["faceMaterials"].as_array();
            if default>=materials.len()||partition.is_some_and(|r|r.len()!=triangles.len()){return Ok(None);}
            // Project each actual vertex once, not again for incident faces.
            let bytes=(vertices.len()as u64).checked_mul(32).ok_or("E_LIMIT: actual projected vertex bank")?;
            if bytes>b.max_bytes.saturating_sub(b.live_bytes)||(vertices.len()as u64).saturating_mul(64)>deadline.saturating_sub(b.work).saturating_sub(final_work){return Ok(None);}
            b.reserve(bytes)?;let mut points=Vec::with_capacity(vertices.len());for v in vertices{b.charge(64,c)?;points.push(project(vector::<3>(v)?,matrix));}
            let mut unsupported=false;
            for(i,row)in triangles.iter().enumerate(){if deadline.saturating_sub(b.work).saturating_sub(final_work)<32{unsupported=true;break;}b.charge(32,c)?;let ids=vector_face(row,vertices.len())?;
                let material=if let Some(rows)=partition{count(&rows[i])?}else{default};
                if material>=materials.len(){unsupported=true;break;}
                let [Some(a),Some(z),Some(t)]=ids.map(|id|points[id])else{unsupported=true;break};
                let det=edge(a,z,[t[0],t[1]]);if det==0.||!det.is_finite(){continue;}
                let min_x=a[0].min(z[0]).min(t[0]).ceil().max(0.);let max_x=a[0].max(z[0]).max(t[0]).floor().min((w-1)as f64);
                let min_y=a[1].min(z[1]).min(t[1]).ceil().max(0.);let max_y=a[1].max(z[1]).max(t[1]).floor().min((h-1)as f64);
                if min_x>max_x||min_y>max_y{continue;}
                let projected=((max_x-min_x)as u64+1).saturating_mul((max_y-min_y)as u64+1).saturating_mul(48);
                if projected>deadline.saturating_sub(b.work).saturating_sub(final_work){unsupported=true;break;}
                for y in min_y as usize..=max_y as usize{for x in min_x as usize..=max_x as usize{b.charge(48,c)?;
                    let p=[x as f64,y as f64];let weights=[edge(z,t,p)/det,edge(t,a,p)/det,edge(a,z,p)/det];
                    if weights.iter().any(|v|*v<0.){continue;}
                    let d=1./(weights[0]/a[2]+weights[1]/z[2]+weights[2]/t[2]);if !d.is_finite()||d<=0.{continue;}
                    let slot=&mut raster[y*w+x];let tolerance=d.abs().max(if slot.depth.is_finite(){slot.depth.abs()}else{0.})*f64::EPSILON*32.;
                    if d<slot.depth-tolerance{*slot=Pixel{depth:d,material:Some(material)};}
                    else if (d-slot.depth).abs()<=tolerance&&slot.material!=Some(material){slot.material=None;}
                }}
            }
            drop(points);b.release(bytes);if unsupported{return Ok(None);}
        }
        let mut accum=vec![Chroma::default();materials.len()];
        for y in 1..h-1{for x in 1..w-1{b.charge(24,c)?;let i=y*w+x;let Some(material)=raster[i].material else{continue};
            // Do not use silhouette pixels or material-border mixtures.
            if [i-1,i+1,i-w,i+w].iter().any(|&j|raster[j].material!=Some(material))||scalar(&values[3*area+i])?!=1.{continue;}
            let rgb=[linear(scalar(&values[i])?),linear(scalar(&values[area+i])?),linear(scalar(&values[2*area+i])?)];
            if let Some(color)=chroma(rgb){for(k,v)in color.into_iter().enumerate(){accum[material].sum[k]+=v;}accum[material].n+=1;}
        }}
        Ok(Some(accum))
    })
}
fn sse(a:[f64;3],z:[f64;3])->f64{(0..3).map(|i|(a[i]-z[i]).powi(2)).sum()}
/// Equal independent source-view weighting: a close-up cannot dominate
/// merely because it covers more pixels. Keep every prior material role.
fn correction(original:[f64;4],fit:&[[f64;3]],held:[f64;3])->Option<([f64;4],f64,f64)>{
    if fit.len()<2||original.iter().any(|v|!v.is_finite()||!(0. ..=1.).contains(v)){return None;}
    let rgb=[original[0],original[1],original[2]];let prior=chroma(rgb)?;let sum=rgb.iter().sum::<f64>();
    let mut average=[0.;3];for view in fit{for k in 0..3{average[k]+=view[k]/fit.len()as f64;}}
    let before=sse(prior,held);let after=sse(average,held);
    if after>=before||fit.iter().any(|&v|sse(average,v)>sse(prior,v)){return None;}
    let next=average.map(|v|v*sum);if next.iter().any(|v|!(0. ..=1.).contains(v)){return None;}
    Some(([next[0],next[1],next[2],original[3]],before,after))
}
pub(super) fn refine(asset:&mut Value,refs:&[Value],cameras:&[Value],sources:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if cameras.len()<3||sources.len()!=cameras.len(){return Ok(Value::Null);}
    let Some(materials)=asset["materials"].as_array().filter(|r|!r.is_empty())else{return Ok(Value::Null)};
    if asset["components"].as_array().is_none_or(|rows|rows.iter().any(|r|r["material"].as_u64().is_none())){return Ok(Value::Null);}
    let retained=(materials.len()as u64).checked_mul(cameras.len()as u64).and_then(|v|v.checked_mul(64)).ok_or("E_LIMIT: actual material view observations")?;
    if retained>b.max_bytes.saturating_sub(b.live_bytes)/4{return Ok(Value::Null);}
    b.reserve(retained)?;
    let mut fits=Vec::new();let mut held=None;
    for(i,(camera,source))in cameras.iter().zip(sources).enumerate(){
        let Some(reference)=refs.iter().find(|r|r["source"]==source["handle"])else{return Ok(Value::Null)};
        // Every reference has already passed exact source projection hash in
        // the geometry fit; the immutable reference tensors are reused.
        let observation=observe(asset,reference,camera,b,c)?;
        if i==cameras.len()-1{held=observation;}else if let Some(row)=observation{fits.push(row);}
    }
    let Some(held)=held else{return Ok(Value::Null)};if fits.len()<2{return Ok(Value::Null);}
    let mut changes=Vec::new();
    for(i,material)in asset["materials"].as_array_mut().ok_or("E_TYPE: actual material roster")?.iter_mut().enumerate(){
        // Never overwrite imported or authored mapped pigments. This is the
        // new acquired base-color context before ordinary texture synthesis.
        if ["gltf","texture_rgba","baseColorTexture"].iter().any(|k|material.get(*k).is_some_and(|v|!v.is_null()))||material["base_color"].is_null(){continue;}
        let evidence=fits.iter().filter_map(|row|row[i].mean()).collect::<Vec<_>>();let Some(target)=held[i].mean()else{continue};
        let original=vector::<4>(&material["base_color"])?;let Some((color,before,after))=correction(original,&evidence,target)else{continue};
        material["base_color"]=json!(color);changes.push(json!({"material":i,"fitViews":evidence.len(),"heldoutOpaqueInteriorPixels":held[i].n,"beforeChromaticitySquaredError":before,"afterChromaticitySquaredError":after}));
    }
    Ok(json!({"schema":"asterion.e03-source-material-context-refinement/1","changes":changes,"calibratedAlbedoVerified":false,"independentGeometryVerified":false,
        "appearanceOnly":true,"metallicRoughnessAlphaUnchanged":true,"actualLearnedTextureQualityVerified":false,"heldoutExcludedFromColorFit":true}))
}
#[cfg(test)]mod tests{use super::*;
#[test]fn actual_front_material_uses_only_its_visible_interior()->Result<()>{
    let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<24);let w=16usize;let h=16usize;let area=w*h;
    // Far blue triangle is occluded by the near red triangle at identical
    // screen coordinates. Its material receives no fabricated observation.
    let asset=json!({"components":[{"vertices":[[2.,2.,1.],[13.,2.,1.],[2.,13.,1.]],"triangles":[[0,1,2]],"material":0},
        {"vertices":[[4.,4.,2.],[26.,4.,2.],[4.,26.,2.]],"triangles":[[0,1,2]],"material":1}],"materials":[{},{}]});
    let mut values=vec![-1.;4*area];for i in 0..area{values[i]=1.;values[3*area+i]=1.;}
    let reference=json!({"media":{"shape":[1,4,h,w],"values":values}});
    let camera=json!({"model":"perspective","matrix":[[1,0,0,0],[0,1,0,0],[0,0,1,0]]});
    let observed=observe(&asset,&reference,&camera,&mut b,&cancel)?.unwrap();
    assert!(observed[0].n>0);assert_eq!(observed[0].mean(),Some([1.,0.,0.]));assert_eq!(observed[1].n,0);Ok(())
}
#[test]fn independently_corroborated_material_context_changes_actual_asset_only()->Result<()>{
    let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<26);let(w,h)=(16usize,16usize);let area=w*h;
    let mut asset=json!({"components":[{"vertices":[[2.,2.,1.],[13.,2.,1.],[2.,13.,1.]],"triangles":[[0,1,2]],"material":0},
        {"vertices":[[4.,4.,2.],[26.,4.,2.],[4.,26.,2.]],"triangles":[[0,1,2]],"material":1}],
        "materials":[{"base_color":[0.2,0.5,0.2,0.8],"metallic":0.2,"roughness":0.7},{"base_color":[0.1,0.2,0.7,1.]}]});let before=asset.clone();
    let mut values=vec![-1.;4*area];for i in 0..area{values[i]=1.;values[3*area+i]=1.;}
    let cameras=vec![json!({"model":"perspective","matrix":[[1,0,0,0],[0,1,0,0],[0,0,1,0]]});3];
    let refs=(0..3).map(|i|json!({"media":{"shape":[1,4,h,w],"values":values},"source":{"id":i}})).collect::<Vec<_>>();
    let sources=refs.iter().map(|r|json!({"handle":r["source"]})).collect::<Vec<_>>();
    let proof=refine(&mut asset,&refs,&cameras,&sources,&mut b,&cancel)?;
    assert_eq!(proof["changes"].as_array().unwrap().len(),1);assert_eq!(proof["changes"][0]["material"],0);
    assert_eq!(asset["components"],before["components"]);assert_eq!(asset["materials"][1],before["materials"][1]);
    assert_eq!(asset["materials"][0]["metallic"],before["materials"][0]["metallic"]);assert_eq!(asset["materials"][0]["roughness"],before["materials"][0]["roughness"]);
    assert!((asset["materials"][0]["base_color"][0].as_f64().unwrap()-0.9).abs()<1e-12);
    assert_eq!(proof["calibratedAlbedoVerified"],false);assert_eq!(proof["actualLearnedTextureQualityVerified"],false);
    Ok(())
}
#[test]fn color_context_preserves_intensity_and_refuses_conflicting_holdout(){
    let old=[0.2,0.5,0.2,0.8];let views=[[0.55,0.25,0.2],[0.54,0.26,0.2]];let held=[0.56,0.24,0.2];
    let(new,before,after)=correction(old,&views,held).unwrap();assert!(after<before);assert_eq!(new[3],old[3]);assert!((new[..3].iter().sum::<f64>()-old[..3].iter().sum::<f64>()).abs()<1e-12);
    assert!(correction(old,&views,[0.2,0.6,0.2]).is_none());
}}
