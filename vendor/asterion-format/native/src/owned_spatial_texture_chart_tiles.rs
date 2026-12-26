//! Geometry-directed original texture acquisition. Prioritize complete
//! native-resolution windows that can contribute to active material chart
//! triangles. Conservative bounds never claim every texel is visible, and
//! unused atlas windows remain available in the same complete traversal.
use super::*;

fn pair(value:&Value,default:[f64;2])->Option<[f64;2]>{
    if value.is_null(){return Some(default)}
    let row=value.as_array()?;
    if row.len()!=2{return None}
    let out=[row[0].as_f64()?,row[1].as_f64()?];
    out.iter().all(|v|v.is_finite()).then_some(out)
}
fn uv_rows(value:&Value,vertices:usize)->Option<&Vec<Value>>{
    value.as_array().filter(|r|r.len()==vertices)
}
fn axis_bounds(min:f64,max:f64,extent:u32,tile:u32)->Option<(usize,usize)>{
    if !min.is_finite()||!max.is_finite()||min>max{return None;}
    // A one-texel footprint covers linear-filter neighbor access as well.
    // Unknown/out-of-unit wrapping deliberately expands to the full axis,
    // never drops material that may repeat across an atlas seam.
    let a=min*f64::from(extent)-1.;let z=max*f64::from(extent)+1.;
    if a<0.||z>f64::from(extent){return Some((0,extent.div_ceil(tile)as usize));}
    let from=(a.floor()as u32/tile)as usize;
    let to=((z.ceil()as u32).div_ceil(tile).min(extent.div_ceil(tile)))as usize;
    Some((from,to.max(from+1).min(extent.div_ceil(tile)as usize)))
}

pub(super) fn select(decoded:&Value,mesh_roster:&BTreeSet<usize>,material:usize,extent:[u32;2],tile:[u32;2],
    ordinal:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,usize,bool)>>{
    let cols=extent[0].div_ceil(tile[0])as usize;
    let lines=extent[1].div_ceil(tile[1])as usize;
    let count=cols.checked_mul(lines).ok_or("E_LIMIT: material texture tile population")?;
    if ordinal>=count{return Err("E_RANGE: actual material tile ordinal".into());}
    let info=&decoded["document"]["materials"][material]["pbrMetallicRoughness"]["baseColorTexture"];
    select_map(decoded,mesh_roster,material,info,extent,tile,ordinal,b,c)
}
pub(super) fn select_map(decoded:&Value,mesh_roster:&BTreeSet<usize>,material:usize,info:&Value,extent:[u32;2],tile:[u32;2],
    ordinal:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,usize,bool)>>{
    let cols=extent[0].div_ceil(tile[0])as usize;
    let lines=extent[1].div_ceil(tile[1])as usize;
    let count=cols.checked_mul(lines).ok_or("E_LIMIT: material texture tile population")?;
    if ordinal>=count{return Err("E_RANGE: actual material tile ordinal".into());}
    let extension=&info["extensions"]["KHR_texture_transform"];
    let lane=extension.get("texCoord").or_else(||info.get("texCoord")).and_then(Value::as_u64).unwrap_or(0);
    let Some(offset)=pair(&extension["offset"],[0.;2])else{return Ok(None)};
    let Some(scale)=pair(&extension["scale"],[1.;2])else{return Ok(None)};
    let rotation=if extension["rotation"].is_null(){0.}else{match extension["rotation"].as_f64(){Some(v)if v.is_finite()=>v,_=>return Ok(None)}};
    let (sin,cos)=rotation.sin_cos();
    let xy=|v:&Value|->Option<[f64;2]>{
        if v.is_null(){return None;}let [u,v]=pair(v,[0.;2])?;let x=u*scale[0];let y=v*scale[1];
        let out=[offset[0]+cos*x-sin*y,offset[1]+sin*x+cos*y];
        out.iter().all(|v|v.is_finite()).then_some(out)
    };
    let stride=cols.checked_add(1).ok_or("E_LIMIT: chart tile row")?;
    let diff_count=stride.checked_mul(lines.checked_add(1).ok_or("E_LIMIT: chart tile rows")?).ok_or("E_LIMIT: chart tile grid")?;
    let bytes=(diff_count as u64).checked_mul(8).ok_or("E_LIMIT: chart tile grid")?;
    if bytes>b.max_bytes.saturating_sub(b.live_bytes){return Err("E_RESOURCE_EXHAUSTED: exact active material tile ordering".into());}
    b.reserve(bytes)?;
    let result=(||->Result<Option<(usize,usize,bool)>>{
        let mut diff=vec![0i64;diff_count];
        let mut face_count=0usize;
        for part in rows(&decoded["parts"])?{
            b.charge(8,c)?;
            if !mesh_roster.contains(&idx(&part["mesh"])?)||part["material"].as_u64()!=Some(material as u64){continue;}
            if part["mode"]!="Triangles"{return Ok(None);}
            let vertices=rows(&part["vertices"])?.len();
            let uv=part["texcoords"].get(lane.to_string()).and_then(|v|uv_rows(v,vertices))
                .or_else(||if lane==0{uv_rows(&part["uv"],vertices)}else{None});
            let Some(uv)=uv else{return Ok(None)};
            let indices=part["indices"].as_array();
            let length=indices.map_or(vertices,Vec::len);
            if length%3!=0{return Ok(None);}
            for i in (0..length).step_by(3){
                b.charge(96,c)?;
                let vertex=|j:usize|->Option<[f64;2]>{
                    let at=indices.map_or(Some(j),|rows|rows[j].as_u64().and_then(|v|usize::try_from(v).ok()))?;
                    uv.get(at).and_then(xy)
                };
                let (Some(a),Some(z),Some(q))=(vertex(i),vertex(i+1),vertex(i+2))else{return Ok(None)};
                let Some((x0,x1))=axis_bounds(a[0].min(z[0]).min(q[0]),a[0].max(z[0]).max(q[0]),extent[0],tile[0])else{return Ok(None)};
                let Some((y0,y1))=axis_bounds(a[1].min(z[1]).min(q[1]),a[1].max(z[1]).max(q[1]),extent[1],tile[1])else{return Ok(None)};
                // One constant-size update per actual triangle even for a
                // chart spanning a huge atlas. Prefix scan is linear in
                // tiles, not in source pixels or triangle×tile pairs.
                for (x,y,delta) in [(x0,y0,1),(x1,y0,-1),(x0,y1,-1),(x1,y1,1)]{
                    let at=y*stride+x;diff[at]=diff[at].checked_add(delta).ok_or("E_LIMIT: chart tile incidence")?;
                }
                face_count+=1;
            }
        }
        if face_count==0{return Ok(None);}
        let mut used=0usize;let mut selected=None;
        for y in 0..lines{
            b.charge(0,c)?;
            b.charge((cols as u64).saturating_mul(16),c)?;
            for x in 0..cols{
                let i=y*stride+x;
                let top=if y>0{diff[i-stride]}else{0};let left=if x>0{diff[i-1]}else{0};
                let diagonal=if x>0&&y>0{diff[i-stride-1]}else{0};
                diff[i]=diff[i].checked_add(top).and_then(|v|v.checked_add(left)).and_then(|v|v.checked_sub(diagonal)).ok_or("E_LIMIT: exact chart tile sum")?;
                if diff[i]>0{if used==ordinal{selected=Some(y*cols+x);}used+=1;}
            }
        }
        if let Some(i)=selected{return Ok(Some((i,used,true)));}
        let remainder=ordinal-used;let mut seen=0usize;
        for y in 0..lines{b.charge(cols as u64,c)?;for x in 0..cols{
            if diff[y*stride+x]==0{if seen==remainder{return Ok(Some((y*cols+x,used,false)));}seen+=1;}
        }}
        Err("E_INTERNAL: actual complete chart tile order".into())
    })();
    b.release(bytes);result
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn material_chart_from_actual_uv_lane_moves_used_tiles_first_without_losing_any_tile()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let source=json!({"document":{"materials":[{"pbrMetallicRoughness":{"baseColorTexture":{"texCoord":1}}}]},
            "parts":[{"mesh":0,"material":0,"mode":"Triangles","vertices":[[0,0,0],[1,0,0],[0,1,0]],"indices":[0,1,2],
                "uv":[[0.1,0.1],[0.2,0.1],[0.1,0.2]],"texcoords":{"1":[[0.8,0.8],[0.9,0.8],[0.8,0.9]]}}]});
        let roster=BTreeSet::from([0]);
        let order=(0..4).map(|i|select(&source,&roster,0,[1024,1024],[512,512],i,&mut b,&cancel).map(Option::unwrap)).collect::<Result<Vec<_>>>()?;
        assert_eq!(order,vec![(3,1,true),(0,1,false),(1,1,false),(2,1,false)]);
        let mut shifted=source.clone();
        shifted["document"]["materials"][0]["pbrMetallicRoughness"]["baseColorTexture"]["extensions"]=json!({"KHR_texture_transform":{"offset":[-0.6,-0.6],"texCoord":1}});
        assert_eq!(select(&shifted,&roster,0,[1024,1024],[512,512],0,&mut b,&cancel)?,Some((0,1,true)));
        Ok(())
    }
}
