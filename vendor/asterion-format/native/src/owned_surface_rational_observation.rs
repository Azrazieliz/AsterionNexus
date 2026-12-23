//! Re-evaluate the exact retained original tensor controls using the
//! un-subdivided Bernstein basis and observe the actual conventional mesh.
use super::*;

fn basis(degree:usize,t:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let mut row=vec![0.;degree+1];row[0]=1.;
    for stage in 1..=degree{
        for j in (1..=stage).rev(){b.charge(4,c)?;row[j]=row[j]*(1.-t)+row[j-1]*t;}
        b.charge(1,c)?;row[0]*=1.-t;
    }
    Ok(row)
}
fn authored(controls:&[[f64;4]],shape:[usize;2],param:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<(Point,Point)>{
    let [width,height]=shape;
    let u=basis(width-1,param[0],b,c)?;let v=basis(height-1,param[1],b,c)?;
    let ul=basis(width-2,param[0],b,c)?;let vl=basis(height-2,param[1],b,c)?;
    let mut sum=[0.;4];let mut du=[0.;4];let mut dv=[0.;4];
    let slope=|row:&[f64],i:usize|{
        let previous=i.checked_sub(1).map_or(0.,|k|row[k]);
        (row.len() as f64)*(previous-row.get(i).copied().unwrap_or(0.))
    };
    for (j,row) in controls.chunks_exact(width).enumerate(){
        for (i,&point) in row.iter().enumerate(){
            b.charge(42,c)?;
            let h=[point[3]*point[0],point[3]*point[1],point[3]*point[2],point[3]];
            let a=u[i]*v[j];let x=slope(&ul,i)*v[j];let y=u[i]*slope(&vl,j);
            for k in 0..4{sum[k]+=a*h[k];du[k]+=x*h[k];dv[k]+=y*h[k];}
        }
    }
    if sum[3]<=0.||!sum[3].is_finite(){return Err("E_NUMERIC: original rational control witness denominator".into());}
    let world:Point=std::array::from_fn(|i|sum[i]/sum[3]);
    if world.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: independently evaluated tensor rational point".into());}
    let normalize=|a:Point|->Result<Point>{
        let n=length(a);
        if n<=0.||!n.is_finite(){return Err("E_NUMERIC: independent rational tangent normal undefined".into());}
        Ok(a.map(|v|v/n))
    };
    let x=normalize(std::array::from_fn(|i|du[i]-world[i]*du[3]))?;
    let y=normalize(std::array::from_fn(|i|dv[i]-world[i]*dv[3]))?;
    Ok((world,normalize(cross(x,y))?))
}

pub(super) fn observe(recipe:&Value,part:&Value,component:&Value,indices:&[Value],maximum_error:f64,maximum_normal_error:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let exact_recipe=array(&recipe["components"])?.iter().find(|row|row["id"]==component["id"]);
        let Some(row)=exact_recipe.filter(|row|row["shape"]=="rational-patch")else{return Ok(Value::Null);};
        let control_rows=array(&row["controlNetMetres"])?;
        let height=control_rows.len();
        let width=control_rows.first().map(array).transpose()?.map_or(0,Vec::len);
        if width<2||height<2{return Err("E_EXPORT: exact rational source control extent".into());}
        let n=width.checked_mul(height).ok_or("E_LIMIT: rational source control population")?;
        b.reserve(bytes(n,64)?.checked_add(bytes(width.checked_add(height).ok_or("E_LIMIT: rational source axes")?,16)?).ok_or("E_LIMIT: rational independent control evaluator")?)?;
        let local_scale=if row["controlNetScale"].is_null(){[1.;3]}else{vector::<3>(&row["controlNetScale"])?};
        if local_scale.iter().any(|v|*v<=0.){return Err("E_EXPORT: exact rational control scaling is positive".into());}
        let mut controls=Vec::with_capacity(n);
        for row in control_rows{
            let points=array(row)?;
            if points.len()!=width{return Err("E_EXPORT: actual rectangular rational source controls".into());}
            for p in points{
                b.charge(12,c)?;
                let mut vector=vector::<4>(p)?;
                for i in 0..3{vector[i]*=local_scale[i];}
                if vector[3]<=0.{return Err("E_EXPORT: positive rational source weight".into());}
                controls.push(vector);
            }
        }
        let transform=&component["profileTessellation"]["localToAuthoredFrame"];
        let origin=vector::<3>(&transform["origin"])?;
        let u=vector::<3>(&transform["u"])?;
        let v=vector::<3>(&transform["v"])?;
        let z=vector::<3>(&transform["axis"])?;
        let frame_error=(length(u)-1.).abs().max((length(v)-1.).abs()).max((length(z)-1.).abs())
            .max(dot(u,v).abs()).max(dot(v,z).abs()).max(dot(z,u).abs())
            .max(length(sub(cross(u,v),z)));
        if frame_error>1.0e-10{return Err("E_EXPORT: actual rational shape uses proper retained metric frame".into());}
        if row["attach"].is_null(){
            let unit=|v:Point|->Result<Point>{
                let l=length(v);
                if l<=0.||!l.is_finite(){return Err("E_EXPORT: nonsingular independent authored rational root frame".into());}
                Ok(v.map(|q|q/l))
            };
            let root_origin=vector::<3>(&recipe["axisOriginMetres"])?;
            let root_axis=unit(vector::<3>(&recipe["axisDirection"])?)?;
            let reference=vector::<3>(&recipe["radialReference"])?;
            let root_u=unit(sub(reference,scale(root_axis,dot(reference,root_axis))))?;
            let root_v=unit(cross(root_axis,root_u))?;
            if origin!=root_origin||length(sub(u,root_u)).max(length(sub(v,root_v))).max(length(sub(z,root_axis)))>1.0e-10{
                return Err("E_EXPORT: retained rational root placement differs from original signed metric frame".into());
            }
        }

        let positions=array(&part["vertices"])?;
        let coordinates=array(&part["uv"])?;let normals=array(&part["normals"])?;
        let top=array(&component["topologyVertices"])?;
        if positions.len()!=top.len()||positions.len()!=coordinates.len()||positions.len()!=normals.len(){return Err("E_EXPORT: authored tensor chart was split inconsistently".into());}
        let cells=indices.len().checked_div(6).filter(|n|*n!=0&&indices.len()%6==0)
            .ok_or("E_EXPORT: actual complete rational quadrilateral triangulation")?;
        // Find the actual rectangular grid from the first decoded chart
        // row and its corresponding retained topology. Unrecognized or
        // inconsistent rows are rejected rather than relying on a receipt.
        let closed=row["weldU"]==true;
        let mut last_first_row=None::<usize>;
        for (i,texel) in coordinates.iter().enumerate(){
            b.charge(16,c)?;
            if (vector::<2>(texel)?[1]-0.01).abs()<=1.0e-7{
                let id=count(&top[i])?;
                last_first_row=Some(last_first_row.map_or(id,|old|old.max(id)));
            }
        }
        let last_first_row=last_first_row.and_then(|v|v.checked_add(usize::from(closed)));
        let u_steps=last_first_row.filter(|v|v.is_power_of_two()&&cells%*v==0)
            .ok_or("E_EXPORT: independently observed conforming rational U grid")?;
        let v_steps=cells/u_steps;
        if !v_steps.is_power_of_two(){return Err("E_EXPORT: independently observed conforming rational V grid".into());}
        let stride=u_steps.checked_add(1).ok_or("E_LIMIT: reopened tensor chart stride")?;
        let rows=v_steps.checked_add(1).ok_or("E_LIMIT: reopened tensor chart rows")?;
        let vertices=stride.checked_mul(rows).filter(|n|*n<=positions.len()).ok_or("E_LIMIT: reopened tensor chart population")?;
        b.reserve(bytes(vertices,64)?)?;
        let mut seen=vec![None::<(Point,Point)>;vertices];let mut actual_max=0f64;let mut normal_max=0f64;
        for (i,(xyz,tex)) in positions.iter().zip(coordinates).enumerate(){
            b.charge(48,c)?;
            let id=count(&top[i])?;
            let uv=vector::<2>(tex)?;
            let right=closed&&(uv[0]-(0.03+0.94)/3.).abs()<=1.0e-7;
            let grid_id=if right{
                if id%stride!=0{return Err("E_EXPORT: right rational atlas seam is not welded to its authentic left grid vertex".into());}
                id.checked_add(u_steps).ok_or("E_LIMIT: actual rational seam counterpart")?
            }else{
                if closed&&id%stride==u_steps{return Err("E_EXPORT: duplicate rational interface topology retained".into());}
                id
            };
            let value=vector::<3>(xyz)?;let shading=vector::<3>(&normals[i])?;
            let lookup=seen.get_mut(grid_id).ok_or("E_EXPORT: rational chart topology index outside actual grid")?;
            let param=[(grid_id%stride) as f64/u_steps as f64,(grid_id/stride) as f64/v_steps as f64];
            let agreement=(0..2).all(|k|(uv[k]-(0.03+0.94*param[k])/3.).abs()<=1.0e-7);
            if !agreement{return Err("E_EXPORT: decoded UV does not identify the actual rational material point".into());}
            if let Some(prior)=lookup{
                if *prior!=(value,shading){return Err("E_EXPORT: independently seen rational grid seams disagree".into());}
                continue;
            }
            let (p,n)=authored(&controls,[width,height],param,b,c)?;
            let expected=add(origin,add(scale(u,p[0]),add(scale(v,p[1]),scale(z,p[2]))));
            let residual=length(sub(expected,value));
            if !residual.is_finite()||residual>maximum_error*3.{
                return Err("E_EXPORT: conventional patch differs from independent rational basis evaluation".into());
            }
            let normal_residual=length(sub(shading,add(scale(u,n[0]),add(scale(v,n[1]),scale(z,n[2])))));
            if !normal_residual.is_finite()||normal_residual>maximum_normal_error*3.{
                return Err("E_EXPORT: conventional shading differs from independent rational tangent basis".into());
            }
            actual_max=actual_max.max(residual);normal_max=normal_max.max(normal_residual);*lookup=Some((value,shading));
        }
        if seen.iter().any(|row|row.is_none()){return Err("E_EXPORT: actual decoded rational patch is missing a grid vertex".into());}
        if closed{
            for y in 0..rows{
                b.charge(12,c)?;
                let a=seen[y*stride].ok_or("E_EXPORT: rational seam left support")?;
                let z=seen[y*stride+u_steps].ok_or("E_EXPORT: rational seam right support")?;
                if a.0!=z.0{return Err("E_EXPORT: actual decoded rational welded atlas seam positions differ".into());}
            }
        }
        for (i,faces) in indices.chunks_exact(6).enumerate(){
            b.charge(64,c)?;
            let a=(i/u_steps)*stride+i%u_steps;
            let grid=[a,a+1,a+stride+1,a,a+stride+1,a+stride];
            for (slot,&wanted) in faces.iter().zip(&grid){
                let decoded=count(slot)?;
                let expected_topology=if closed&&wanted%stride==u_steps{wanted-u_steps}else{wanted};
                if top.get(decoded).map(count).transpose()?!=Some(expected_topology){return Err("E_EXPORT: reopened rational native chart triangle changed".into());}
                let uv=vector::<2>(coordinates.get(decoded).ok_or("E_EXPORT: recorded triangle names no actual atlas point")?)?;
                let expected_u=(0.03+0.94*(wanted%stride) as f64/u_steps as f64)/3.;
                if (uv[0]-expected_u).abs()>1.0e-7{return Err("E_EXPORT: decoded triangle crosses the rational chart seam".into());}
            }
        }
        Ok(json!({"state":"independently-reopened-rational-control-surface","actualGridVertices":vertices,"actualGridCellAxes":[u_steps,v_steps],"actualWeldedUSeam":closed,
            "actualGridTriangles":indices.len()/3,"largestReopenedVertexDistanceMetres":actual_max,"largestReopenedAnalyticNormalDifference":normal_max,
            "observer":"direct Bernstein basis; does not reuse production de Casteljau subdivisions",
            "wholeSurfaceBoundIsSeparate":true,"originalMeasurementClaimed":false}))
    })
}
