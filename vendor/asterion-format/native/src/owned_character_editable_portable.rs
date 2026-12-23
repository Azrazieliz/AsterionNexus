//! Conventional, static unlit view of an exact enrolled editable Character.
//! It is explicitly not a replacement for the source charts, lighting or rig.
use super::*;
use crate::{native_geometry::{exact_normal_alignment,RationalVertex},owned_codec};

const LAW:&str="asterion.native-lambertian-reflectance/1";
const VIEW_MATERIAL:&str="K01 reconstructed diffuse display (see face evidence)";
struct Settings{n:usize,vertices:usize,faces:usize,bytes:usize,pairs:usize,color:f64,coordinate:f64}
impl Settings{
    fn read(value:&Value)->Result<Self>{
        if value["schema"]!="asterion.character-conventional-diffuse-view-policy/1"||value.as_object().is_none_or(|v|v.len()!=8){
            return Err("E_SCOPE: exact signed K01 conventional diffuse view grant".into());
        }
        let p=Self{n:size(&value["maximumSubdivisions"])?,vertices:size(&value["maximumVertices"])?,
            faces:size(&value["maximumTriangles"])?,bytes:size(&value["maximumEncodedBytes"])?,
            pairs:size(&value["maximumReopenedIntersectionPairs"])?,color:positive(&value["maximumLinearChannelError"])?,
            coordinate:positive(&value["maximumCoordinateErrorMetres"])?};
        if p.n>128||p.vertices>1048576||p.faces>1048576||p.bytes>64<<20||p.pairs>16777216||p.color>1.||p.coordinate>0.01{
            return Err("E_LIMIT: conservative actual conventional Character view bounds".into());
        }
        Ok(p)
    }
}
enum Color{Constant(Point),Chart{degree:usize,controls:Vec<Point>}}
impl Color{
    fn read(material:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let law=&material["nativeDiffuseReflectance"];
        if material.as_object().is_none_or(|v|v.len()!=1){return Err("E_UNSUPPORTED: this view lowers only the owned static diffuse field".into());}
        match law["schema"].as_str(){
            Some(LAW) if law.as_object().is_some_and(|v|v.len()==2)=>{
                let color=tuple::<3>(&law["linearRGB"])?;
                if color.iter().any(|v|!(0. ..=1.).contains(v)){return Err("E_EVIDENCE: legal native linear display RGB".into());}
                Ok(Self::Constant(color))
            }
            Some(CHART_RGB) if law.as_object().is_some_and(|v|v.len()==3)=>{
                let degree=size(&law["degree"])?;
                Ok(Self::Chart{degree,controls:vector_bank(&law["controlsLinearRGB"],chart_count(degree)?,b,c)?})
            }
            _=>Err("E_UNSUPPORTED: unsupported original diffuse chart cannot silently become conventional paint".into()),
        }
    }

    fn curvature_error(&self,n:usize,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        let Self::Chart{degree,controls}=self else{return Ok(0.);};
        if *degree==1{return Ok(0.);}
        let mut min=[1.0_f64;3];let mut max=[0.0_f64;3];
        for rgb in controls{
            b.charge(16,c)?;
            for k in 0..3{min[k]=min[k].min(rgb[k]);max[k]=max[k].max(rgb[k]);}
        }
        let range=(0..3).map(|k|Range::exact(max[k]).sub(Range::exact(min[k])).high).fold(0.,f64::max);
        // All child vertices are at barycentric L1 distance ≤2/n from
        // every point of their subtriangle. Directional Hessian rows of a
        // d-degree Bernstein field have d(d-1) scaled control differences.
        // Subtracting a constant control bank does not change derivatives
        // along directions whose weights sum to zero. Taylor's first-order
        // terms cancel under linear interpolation of all three corners.
        let diameter=Range::exact(2./n as f64);
        let enclosure=Range::exact(0.5).mul(Range::exact((*degree*(*degree-1))as f64))
            .mul(Range::exact(range)).mul(diameter.square());
        if !enclosure.defined{return Err("E_NUMERIC: finite whole-cell diffuse error enclosure".into());}
        Ok(enclosure.high)
    }

    fn draw(&self,w:Point,b:&mut Budget,c:&AtomicBool)->Result<Point>{
        match self{
            Self::Constant(point)=>Ok(*point),
            Self::Chart{degree,controls}=>b.with_live_scope(|b|{
                b.reserve(u64::try_from(controls.len())?.checked_mul(64).ok_or("E_LIMIT: conventional diffuse chart scratch")?)?;
                let mut current=vec![[0.;3];controls.len()];
                let mut next=current.clone();
                super::super::super::super::super::texture_preview::evaluate(controls,*degree,w,&mut current,&mut next,b,c)
            }),
        }
    }

    // Independent of the native preview's de Casteljau reduction. Evaluate
    // the original Bernstein polynomial directly, using directed arithmetic.
    fn observe(&self,w:Point,b:&mut Budget,c:&AtomicBool)->Result<[Range;3]>{
        let (degree,controls)=match self{
            Self::Constant(value)=>return Ok(value.map(Range::exact)),
            Self::Chart{degree,controls}=>(*degree,controls),
        };
        let mut powers=[[Range::exact(1.);13];3];
        let mut factorial=[1u64;13];
        for k in 1..=degree{
            b.charge(16,c)?;
            factorial[k]=factorial[k-1]*k as u64;
            for a in 0..3{powers[a][k]=powers[a][k-1].mul(Range::exact(w[a]));}
        }
        let mut rgb=[Range::exact(0.);3];let mut at=0;
        for i in 0..=degree{for j in 0..=degree-i{
            b.charge(48,c)?;
            let k=degree-i-j;
            let coefficient=(factorial[degree]/(factorial[i]*factorial[j]*factorial[k]))as f64;
            let basis=Range::exact(coefficient).mul(powers[0][i]).mul(powers[1][j]).mul(powers[2][k]);
            for axis in 0..3{rgb[axis]=rgb[axis].add(Range::exact(controls[at][axis]).mul(basis));}
            at+=1;
        }}
        if rgb.iter().any(|x|!x.defined){return Err("E_NUMERIC: actual reopened conventional color is not comparable".into());}
        Ok(rgb)
    }
}
fn grid_extent(n:usize)->Result<usize>{n.checked_add(1).and_then(|v|v.checked_mul(n.checked_add(2)?))
    .map(|v|v/2).ok_or_else(||"E_LIMIT: actual triangular view grid".into())}
fn row_start(n:usize,i:usize)->usize{i*(n+1)-i*i.saturating_sub(1)/2}
fn weights(n:usize,i:usize,j:usize)->Point{[i,j,n-i-j].map(|v|v as f64/n as f64)}
fn difference(expected:Range,actual:f64)->Result<f64>{
    let d=expected.sub(Range::exact(actual));
    if !d.defined{return Err("E_NUMERIC: finite original versus decoded display interval".into());}
    Ok(d.low.abs().max(d.high.abs()))
}
fn point_bounds(part:&Value,points:&[Point],b:&mut Budget,c:&AtomicBool)->Result<Vec<[Range;3]>>{
    b.reserve(u64::try_from(points.len())?.checked_mul(96).ok_or("E_LIMIT: native geometry point authority for conventional view")?)?;
    let exact=&part["sourceAuthority"]["rationalRefinement"];
    if exact.is_null(){return Ok(points.iter().map(|p|p.map(Range::exact)).collect());}
    let rows=exact["exactVertices"].as_array().filter(|v|v.len()==points.len())
        .ok_or("E_BINDING: original exact rational source vertex roster for conventional view")?;
    let mut bounds=Vec::with_capacity(rows.len());
    for (row,display) in rows.iter().zip(points){
        b.charge(32,c)?;
        let (actual,range)=b.with_live_scope(|b|RationalVertex::read(row,b,c)?.presentation(b,c))?;
        if actual!=*display{return Err("E_BINDING: actual rational formal coordinates must match the current owned presentation".into());}
        bounds.push(range.map(|[lo,hi]|Range::interval(lo,hi)));
    }
    Ok(bounds)
}
fn physical(bounds:&[[Range;3]],ids:[usize;3],w:Point)->[Range;3]{
    std::array::from_fn(|axis|(0..3).fold(Range::exact(0.),|value,k|value.add(bounds[ids[k]][axis].mul(Range::exact(w[k])))))
}
fn projection(points:&[Point],ids:[usize;3],w:Point)->Result<Point>{
    // Canonical source-index order makes all shared edge samples bit-identical.
    let mut order=[0,1,2];order.sort_unstable_by_key(|i|ids[*i]);
    let out:Point=std::array::from_fn(|axis|order.into_iter().fold(0.,|sum,k|sum+points[ids[k]][axis]*w[k]));
    let displayed=out.map(|x|f64::from(x as f32));
    if displayed.iter().any(|v|!v.is_finite()){return Err("E_UNRESOLVED: original native surface cannot project to finite GLB positions".into());}
    Ok(displayed)
}
fn unlit_document(actual:&Value,expected_parts:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let doc=&actual["document"];
    let catalog=doc["materials"].as_array().filter(|v|v.len()==1).ok_or("E_EXPORT: exact single conventional diffuse display material")?;
    let material=&catalog[0];
    if material["name"]!=VIEW_MATERIAL||material["pbrMetallicRoughness"]["baseColorFactor"]!=json!([1.,1.,1.,1.])||
        material["alphaMode"]!="OPAQUE"||material["extensions"]["KHR_materials_unlit"]!=json!({})||
        material["extensions"].as_object().is_none_or(|v|v.len()!=1)||
        !material["pbrMetallicRoughness"]["baseColorTexture"].is_null()||
        !doc["extensionsUsed"].as_array().is_some_and(|v|v.len()==1&&v[0]=="KHR_materials_unlit")||
        !doc["extensionsRequired"].as_array().is_some_and(|v|v.len()==1&&v[0]=="KHR_materials_unlit")||
        ["skins","images","animations","textures"].iter().any(|key|doc[*key].as_array().is_some_and(|v|!v.is_empty())){
        return Err("E_EXPORT: actual conventional view adds lighting, texture, pose data or alters display factors".into());
    }
    let active=doc["scenes"].as_array().and_then(|v|v.get(count(&doc["scene"]).ok()?)).ok_or("E_EXPORT: actual conventional active scene")?;
    let roots=active["nodes"].as_array().filter(|r|r.len()==expected_parts).ok_or("E_EXPORT: all actual body components visible from scene roots")?;
    let mut seen=BTreeSet::new();
    b.reserve(u64::try_from(roots.len())?.checked_mul(96).ok_or("E_LIMIT: actual conventional active roots")?)?;
    for root in roots{
        b.charge(16,c)?;
        let id=count(root)?;
        if id>=expected_parts||!seen.insert(id){return Err("E_EXPORT: unexpected or repeated native-body node instance".into());}
    }
    Ok(())
}

pub(super) fn export(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    if request["schema"]=="asterion.character-export-frozen-metric-diffuse/1"{
        let source=&request["candidate"];
        let digest=super::super::super::body_rig::digest;
        if request.as_object().is_none_or(|v|v.len()!=2)||
            source["schema"]!="asterion.character-measured-frozen-metric-and-diffuse/1"||
            source["state"]!="native-independent-diffuse-on-exact-frozen-metric-geometry"||
            source["rigAcquired"]!=false||source["canonicalMutation"]!=false||source["receiverTrainingRequired"]!=false||
            source["unknownAppearanceUsesNeutralDiagnosticOnly"]!=true||
            digest("K01-retained-metric-frozen-diffuse/v1",source,b,c)?
                !=policy["candidateDigest"].as_str().ok_or("E_BINDING: exact retained unrigged metric diffuse candidate")?||
            super::super::super::body_rig::body_geometry_digest(&source["asset"],b,c)?
                !=source["bindingGeometryDigest"].as_str().ok_or("E_BINDING: exact original metric appearance surface geometry")?{
            return Err("E_BINDING: selected signed measured rest shape and diffuse with no rig or hidden appearance claim".into());
        }
        let settings=Settings::read(&policy["view"])?;
        return b.with_live_scope(|b|project_and_reopen(&source["asset"],&source["faceEvidence"],json!({
            "bindingGeometryDigest":source["bindingGeometryDigest"],"attachmentCorrespondenceDigest":source["attachmentCorrespondenceDigest"],
            "candidateDigest":policy["candidateDigest"],"originalMetricCandidateDigest":source["metricCandidateDigest"],
            "wholeCharacterCoverageCertified":false,"noRigAcquired":true,
        }),&settings,b,c));
    }
    if request["schema"]=="asterion.character-export-adjusted-reconstruction/1"{
        let signed=&request["publishedAdjustment"];let body=&signed["body"];
        let original=&body["original"];let edit=&body["adjustment"];let asset=&edit["asset"];
        let digest=super::super::super::body_rig::digest;
        if request.as_object().is_none_or(|v|v.len()!=2)||
            signed["schema"]!="asterion.character-retained-inferred-adjustment/1"||
            signed["state"]!="retained-owner-adjusted-inferred-body"||
            signed["digest"]!=policy["adjustmentDigest"]||
            digest("K01-retained-inferred-character-adjustment/v1",body,b,c)?
                !=signed["digest"].as_str().ok_or("E_BINDING: exact signed K01 adjustment digest")?||
            original["candidateDigest"]!=policy["originalCandidateDigest"]||
            original["candidateDigest"].as_str().is_none_or(str::is_empty)||
            edit["state"]!="adjusted-inferred-native-body"||body["originalRigUnchanged"]!=true||
            body["editedShapeIsNotNewObservation"]!=true||edit["canonicalMutation"]!=false||
            edit["editReceipts"]["originalMeasuredAtomsUnchanged"]!=true||
            edit["independentGeometryChecks"]["intersection"]!=false||
            edit["independentGeometryChecks"]["originalFaceOrientationRetained"]!=true||
            asset["geometryProvenance"]["topologyUnchanged"]!=true||
            asset["geometryProvenance"]["sameMaterialCoordinates"]!=true||
            asset["geometryProvenance"]["originalObservationsReverified"]!=false||
            ["editableDigest","attachmentCorrespondenceDigest","bindingGeometryDigest"].into_iter().any(|key|
                edit["source"][key]!=original[key]||original[key].as_str().is_none_or(str::is_empty)){
            return Err("E_BINDING: exact owner-published adjusted body and original per-face appearance provenance".into());
        }
        let settings=Settings::read(&policy["view"])?;
        return b.with_live_scope(|b|{
            let adjusted=digest("K01-owner-adjusted-frozen-geometry/v1",asset,b,c)?;
            let attachment=digest("K01-owner-adjusted-no-original-rig-transfer/v1",&json!({"geometry":adjusted,
                "original":original["attachmentCorrespondenceDigest"],"rigTransferred":false}),b,c)?;
            project_and_reopen(asset,&original["faceEvidence"],json!({
                "geometryState":"owner-adjusted-inferred-candidate","bindingGeometryDigest":adjusted,
                "attachmentCorrespondenceDigest":attachment,"adjustmentDigest":signed["digest"],
                "editableDigest":original["editableDigest"],"originalCandidateDigest":original["candidateDigest"],
                "candidateDigest":signed["digest"],
                "originalObservationsReverified":false,"originalRigUnchanged":true,
            }),&settings,b,c)
        });
    }
    let source=&request["candidate"];
    if request.as_object().is_none_or(|v|v.len()!=2)||source["schema"]!=SOURCE_SCHEMA||
        source["state"]!="editable-original-bound-inferred-native-body"||source["canonicalMutation"]!=false||
        super::super::super::body_rig::digest("K01-retained-editable-reconstructed-body/v1",source,b,c)?
            !=policy["candidateDigest"].as_str().ok_or("E_BINDING: exact original-bound K01 editable view record digest")?{
        return Err("E_BINDING: exact signed editable Character and conventional view authority".into());
    }
    b.with_live_scope(|b|project_and_reopen(&source["asset"],&source["faceEvidence"],json!({
        "editableDigest":source["editableDigest"],"bindingGeometryDigest":source["bindingGeometryDigest"],
        "attachmentCorrespondenceDigest":source["attachmentCorrespondenceDigest"],"candidateDigest":policy["candidateDigest"],
    }),&Settings::read(&policy["view"])?,b,c))
}

fn project_and_reopen(asset:&Value,face_evidence:&Value,source:Value,p:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if asset["lengthUnit"]!="m"||asset["space"]!="world"||asset["deformation"]!="final"||
        asset["joints"].as_array().is_none_or(|v|!v.is_empty()){
        return Err("E_BINDING: conventional diffuse view requires the actual unrigged registered-world body".into());
    }
    let parts=asset["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual native body components")?;
    let bank=asset["materials"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual native Character diffuse slots")?;
    b.reserve(u64::try_from(bank.len())?.checked_mul(96).ok_or("E_LIMIT: conventional native diffuse chart index")?)?;
    let materials=bank.iter().map(|law|Color::read(law,b,c)).collect::<Result<Vec<_>>>()?;
    let mut source_faces=0usize;
    for part in parts{
        b.charge(16,c)?;
        let len=part["triangles"].as_array().ok_or("E_BINDING: actual original mesh face extent")?.len();
        source_faces=source_faces.checked_add(len).ok_or("E_LIMIT: gross native Character face count")?;
    }
    if source_faces==0{return Err("E_EVIDENCE: actual nonempty Character anatomy for conventional view".into());}
    let mut n=1usize;
    loop{
        let mut worst=0.0_f64;
        for model in &materials{worst=worst.max(model.curvature_error(n,b,c)?);}
        if worst<=p.color*0.75{break;}
        n=n.checked_mul(2).ok_or("E_LIMIT: actual bounded diffuse grid width")?;
        if n>p.n{return Ok(unavailable_view("insufficient-admitted-subdivision-for-whole-chart-color-bound"));}
    }
    let len=grid_extent(n)?;
    let per_face_triangles=n*n;
    let out_faces=source_faces.checked_mul(per_face_triangles).ok_or("E_LIMIT: complete tessellated Character triangles")?;
    let out_vertices=source_faces.checked_mul(len).ok_or("E_LIMIT: complete tessellated Character positions/colors")?;
    if out_faces>p.faces||out_vertices>p.vertices{return Ok(unavailable_view("conventional-view-face-or-vertex-grant-exceeded"));}
    let extent=u64::try_from(out_faces)?.checked_mul(512)
        .and_then(|v|v.checked_add(u64::try_from(out_vertices).ok()?.checked_mul(512)?))
        .ok_or("E_LIMIT: concurrent conventional geometry, color and verification buffers")?;
    b.reserve(extent)?;
    let mut projected=Vec::new();
    for part in parts{
        let (points,faces)=mesh_rows(part,b,c)?;
        let slots=part["faceMaterials"].as_array().filter(|v|v.len()==faces.len()).ok_or("E_BINDING: actual diffuse slot per oriented face")?;
        let mut vertices=Vec::with_capacity(faces.len()*len);
        let mut colors=Vec::with_capacity(faces.len()*len);
        let mut indices=Vec::with_capacity(faces.len()*per_face_triangles);
        for (face,&ids) in faces.iter().enumerate(){
            let slot=count(&slots[face])?;
            let model=materials.get(slot).ok_or("E_BINDING: actual native chart slot index")?;
            let offset=vertices.len();
            for i in 0..=n{for j in 0..=n-i{
                b.charge(48,c)?;
                let w=weights(n,i,j);
                vertices.push(projection(&points,ids,w)?);
                let [r,g,z]=model.draw(w,b,c)?;
                colors.push([r,g,z,1.].map(|v|f64::from(v as f32)));
            }}
            for i in 0..n{for j in 0..n-i{
                b.charge(24,c)?;
                let a=offset+row_start(n,i)+j;let z=offset+row_start(n,i+1)+j;let q=a+1;
                indices.push([a,z,q]);
                if i+j+2<=n{indices.push([z,z+1,q]);}
            }}
        }
        projected.push(json!({"name":part["id"],"vertices":vertices,"colors":{"0":colors},"faces":indices,"material":0}));
    }
    let conventional=json!({"parts":projected,"materials":[{"name":VIEW_MATERIAL,"alphaMode":"OPAQUE",
        "pbrMetallicRoughness":{"baseColorFactor":[1.,1.,1.,1.],"metallicFactor":0.,"roughnessFactor":1.},
        "extensions":{"KHR_materials_unlit":{}}}],
        "sourceGltf":{"document":{"extensionsRequired":["KHR_materials_unlit"]}},
        "extras":{"asterionViewScope":"static unlit linear diffuse only; see original-bound face evidence"}});
    let codec=const_glb_codec();
    let artifact=owned_codec::encode(&codec,&json!({"mesh":conventional}),b,c)?;
    let bytes=artifact.pointer("/bytes/nativeBytes").and_then(Value::as_array).ok_or("E_EXPORT: actual conventional output bytes")?.len();
    if bytes>p.bytes{return Ok(unavailable_view("conventional-view-encoded-byte-grant-exceeded"));}
    let observed=owned_codec::decode(&codec,&artifact,b,c)?;
    if observed["sourceSha256"]!=artifact["sha256"]{return Err("E_INTEGRITY: reopen the original conventional output byte digest".into());}
    let Some(verification)=observe_projection(asset,face_evidence,&materials,&observed,n,p,b,c)?else{
        return Ok(unavailable_view("reopened-conventional-view-exceeds-source-projection-proof"));
    };
    Ok(json!({"state":"conventional-diffuse-view-independently-reopened","artifact":artifact,
        "verification":verification,"source":source,
        "nativeExactBodyChanged":false,"canonicalMutation":false,"empiricalAcceptance":"pending"}))
}
fn const_glb_codec()->Value{json!({"schema":"asterion.codec/1","format":"glb","input":"mesh"})}
fn unavailable_view(reason:&str)->Value{
    json!({"state":"unavailable-conventional-diffuse-view","reason":reason,"artifact":null,"verification":null,"source":null,
        "nativeExactBodyChanged":false,"canonicalMutation":false,"empiricalAcceptance":"pending"})
}

fn observe_projection(asset:&Value,face_evidence:&Value,models:&[Color],decoded:&Value,n:usize,p:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    b.with_live_scope(|b|{
        let parts=asset["components"].as_array().ok_or("E_BINDING: original editable parts")?;
        let known=face_evidence.as_array().filter(|v|v.len()==parts.len()).ok_or("E_BINDING: original face evidence incidence")?;
        let shapes=decoded["parts"].as_array().filter(|v|v.len()==parts.len()).ok_or("E_EXPORT: exactly one reopened colored primitive per original component")?;
        let nodes=decoded["nodes"].as_array().filter(|v|v.len()==parts.len()).ok_or("E_EXPORT: actual complete conventional node roster")?;
        unlit_document(decoded,parts.len(),b,c)?;
        let len=grid_extent(n)?;let per_face=n*n;
        let mut mesh_faces=Vec::<[usize;3]>::new();let mut mesh_triangles=Vec::<[Point;3]>::new();
        let mut topology=BTreeMap::<(usize,[(usize,usize);3]),(usize,Point)>::new();
        let mut evidence=Vec::new();let(mut worst_point,mut worst_color)=(0.0_f64,0.0_f64);
        let(mut observed_faces,mut inferred_faces,mut unresolved_faces)=(0usize,0usize,0usize);
        let mut samples=0usize;
        for (index,(part,authority)) in parts.iter().zip(known).enumerate(){
            let shape=&shapes[index];let node=&nodes[index];let docs=&decoded["document"];
            let name=&part["id"];
            let color_index=count(&docs["meshes"][index]["primitives"][0]["attributes"]["COLOR_0"])?;
            let typed=docs["accessors"].as_array().and_then(|rows|rows.get(color_index))
                .ok_or("E_EXPORT: exact decoded COLOR_0 accessor")?;
            if count(&shape["mesh"])?!=index||count(&shape["primitive"])?!=0||shape["mode"]!="Triangles"||
                shape["material"]!=0||count(&node["index"])?!=index||count(&node["mesh"])?!=index||
                node["name"]!=*name||!node["skin"].is_null()||!node["camera"].is_null()||!node["children"].as_array().is_some_and(Vec::is_empty)||
                node["matrix"]!=json!([[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]])||
                tuple::<3>(&node["translation"])?!=[0.;3]||tuple::<4>(&node["rotation"])?!=[0.,0.,0.,1.]||tuple::<3>(&node["scale"])?!=[1.;3]||
                typed["componentType"]!=5126||typed["type"]!="VEC4"||typed["normalized"]==true||
                shape["colors"].as_object().is_none_or(|m|m.len()!=1)||
                !shape["joints"].is_null()||!shape["weights"].is_null()||
                !shape["morphTargets"].as_array().is_some_and(Vec::is_empty)||authority["component"]!=*name{
                return Err("E_EXPORT: reopened body changes actual instance, linear FLOAT RGBA, skin or surface mode".into());
            }
            let (points,faces)=mesh_rows(part,b,c)?;
            let original=point_bounds(part,&points,b,c)?;
            let slots=part["faceMaterials"].as_array().filter(|v|v.len()==faces.len()).ok_or("E_BINDING: actual source material face assignments")?;
            let origins=authority["faces"].as_array().filter(|v|v.len()==faces.len()).ok_or("E_BINDING: complete actual original face authorities")?;
            let points_api=shape["vertices"].as_array().filter(|v|v.len()==faces.len()*len).ok_or("E_EXPORT: actual decoded positions cover every source chart grid")?;
            let colors=shape["colors"]["0"].as_array().filter(|v|v.len()==points_api.len()).ok_or("E_EXPORT: actual decoded COLOR_0 count")?;
            let indices=shape["indices"].as_array().filter(|v|v.len()==faces.len()*per_face*3).ok_or("E_EXPORT: no lost or added conventional subtriangles")?;
            if count(&typed["count"])?!=points_api.len(){return Err("E_EXPORT: actual FLOAT RGBA accessor extent".into());}
            let mut observed_index=0usize;
            for (f,&ids) in faces.iter().enumerate(){
                let slot=count(&slots[f])?;
                let model=models.get(slot).ok_or("E_BINDING: diffuse chart lookup for verification")?;
                let original_face=&origins[f];
                if original_face["face"]!=json!(f){return Err("E_BINDING: original Character face evidence cannot be reassigned".into());}
                let stage=original_face["diffuseAuthority"].as_str().ok_or("E_BINDING: actual original diffuse epistemic status")?;
                if stage=="unresolved"{
                    if slot!=0||!matches!(model,Color::Constant(_))||original_face["unknownSurfaceColorIsNotAClaim"]!=true{
                        return Err("E_BINDING: unobserved chart must remain diagnostic-only in conventional view".into());
                    }
                    unresolved_faces+=1;
                }else if stage.contains("inferred")||stage.contains("inference"){inferred_faces+=1;}
                else{observed_faces+=1;}
                let mut local=Vec::<(Point,usize)>::with_capacity(len);
                let mut vertex_error=0.0_f64;
                let mut world_error=0.0_f64;
                let mut grid=BTreeMap::new();
                for i in 0..=n{
                    for j in 0..=n-i{
                        b.charge(96,c)?;
                        let ordinal=local.len();grid.insert((i,j),ordinal);
                        let sample=f*len+ordinal;
                        let actual=tuple::<3>(&points_api[sample])?;
                        let rgba=tuple::<4>(&colors[sample])?;
                        if rgba.iter().any(|v|!(0. ..=1.).contains(v))||rgba[3]!=1.{
                            return Err("E_EXPORT: reopened conventional vertex colors are not actual unit opaque RGB".into());
                        }
                        let weights=weights(n,i,j);
                        let native_rgb=model.observe(weights,b,c)?;
                        let intended=physical(&original,ids,weights);
                        for channel in 0..3{
                            vertex_error=vertex_error.max(difference(native_rgb[channel],rgba[channel])?);
                            world_error=world_error.max(difference(intended[channel],actual[channel])?);
                        }
                        let mut key=[(ids[0],i),(ids[1],j),(ids[2],n-i-j)];
                        for row in &mut key{if row.1==0{row.0=0;}}
                        key.sort_unstable();
                        let next=topology.len();
                        let reference=topology.entry((index,key)).or_insert((next,actual));
                        if reference.1!=actual{return Err("E_EXPORT: independently reopened shared source edge has a positional crack".into());}
                        local.push((actual,reference.0));
                        samples+=1;
                    }
                }
                let bound=Range::exact(vertex_error).add(Range::exact(model.curvature_error(n,b,c)?));
                if !bound.defined||bound.high>p.color||world_error>p.coordinate{return Ok(None);}
                worst_point=worst_point.max(world_error);worst_color=worst_color.max(bound.high);
                let face_start=observed_index/3;
                let original_triangle=ids.map(|j|points[j]);
                // Independently enumerate the triangular lattice from its
                // actual source-domain membership and check decoded incidence.
                for i in 0..=n{for j in 0..=n-i{
                    let lookup=[[(i,j),(i+1,j),(i,j+1)],[(i+1,j),(i+1,j+1),(i,j+1)]];
                    for corners in lookup{
                        let [Some(a),Some(z),Some(u)]=corners.map(|k|grid.get(&k).copied()) else{continue};
                        let child=[a,z,u];
                        for v in child{
                            b.charge(16,c)?;
                            if count(indices.get(observed_index).ok_or("E_EXPORT: exact independently expected triangle index sequence")?)?!=f*len+v{
                                return Err("E_EXPORT: reopened subtriangle order or original face area correspondence changed".into());
                            }
                            observed_index+=1;
                        }
                        let tri=child.map(|v|local[v].0);
                        if exact_normal_alignment(original_triangle,tri,b,c)?!=Ordering::Greater{return Ok(None);}
                        mesh_triangles.push(tri);mesh_faces.push(child.map(|v|local[v].1));
                    }
                }}
                if observed_index/3-face_start!=per_face{return Err("E_EXPORT: incomplete native face tessellation proof".into());}
                evidence.push(json!({"component":name,"originalFace":f,"portableFirstTriangle":face_start,
                    "portableTriangles":per_face,"anatomyAuthority":original_face["anatomyAuthority"],
                    "diffuseAuthority":stage,"diagnosticOnly":stage=="unresolved",
                    "maximumMetricCoordinateErrorPerAxisMetres":world_error,"maximumWholeFaceDiffuseErrorPerChannel":bound.high}));
            }
            if observed_index!=indices.len(){return Err("E_EXPORT: extra conventional geometry not connected to original body".into());}
        }
        let tree=Bvh::build(mesh_triangles.len(),8,|i|Ok(mesh_triangles[i]),b,c)?;
        let (tested,hits)=tree.surface_intersections(&mesh_faces,p.pairs,1,b,c)?;
        if !hits.is_empty(){return Ok(None);}
        Ok(Some(json!({"subdivisionsPerOriginalEdge":n,"actualReopenedTriangles":mesh_faces.len(),
            "comparedActualReopenedColorSamples":samples,"reopenedExactSurfacePairChecks":tested,
            "maximumMetricCoordinateErrorPerAxisMetres":worst_point,"maximumWholeFaceDiffuseErrorPerChannel":worst_color,
            "originalDiffuseGeometryAndDisplayAuthority":[observed_faces,inferred_faces,unresolved_faces],
            "actualSharedEdgesReopenedWithoutPositionCracks":true,"originalSourceFaceCoverage":evidence,
            "appearanceScope":"unlit linear RGBA barycentric interpolation only; no lighting, pose, viewer-color or empirical equivalence claim",
            "decodedDerivedMeshIsNotAuthoritativeGeometry":true,"diagnosticColorsAreNotAcquiredAppearance":true})))
    })
}

#[cfg(test)]
mod future_portable_view_fixtures{
    use super::*;
    fn candidate()->Value{
        json!({"schema":SOURCE_SCHEMA,"state":"editable-original-bound-inferred-native-body","canonicalMutation":false,
            "editableDigest":"defined-original-body","bindingGeometryDigest":"bounded-world-geometry",
            "attachmentCorrespondenceDigest":"bound-measured-inferred-original",
            "asset":{"units":"m","lengthUnit":"m","space":"world","deformation":"final","joints":[],
                "components":[{"id":"native-body","vertices":[[0.,0.,1.],[1.,0.,1.],[0.,1.,1.],[1.,1.,1.]],
                    "triangles":[[0,1,2],[2,1,3]],"faceMaterials":[1,0]}],
                "materials":[{"nativeDiffuseReflectance":{"schema":LAW,"linearRGB":[0.5,0.5,0.5]}},
                    {"nativeDiffuseReflectance":{"schema":CHART_RGB,"degree":2,
                        "controlsLinearRGB":[[0.1,0.2,0.4],[0.2,0.2,0.4],[0.9,0.2,0.4],
                            [0.2,0.2,0.4],[0.3,0.2,0.4],[0.4,0.2,0.4]]}}]},
            "faceEvidence":[{"component":"native-body","faces":[
                {"face":0,"anatomyAuthority":"inferred-supported-anatomy",
                    "diffuseAuthority":"independently-observed-original-hidden-chart","unknownSurfaceColorIsNotAClaim":false},
                {"face":1,"anatomyAuthority":"retained-original-measured-anatomy",
                    "diffuseAuthority":"unresolved","unknownSurfaceColorIsNotAClaim":true}]}]})
    }

    #[test]
    fn owner_adjusted_native_rational_shape_and_high_order_face_color_reopen_under_sealed_view()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let mut source=candidate();
        let component=&mut source["asset"]["components"][0];
        let points=[[0.,0.,1.],[1.,0.,1.],[1.,1.,1.],[0.,1.,1.],[0.5,0.5,1.]];
        component["vertices"]=json!(points);
        component["triangles"]=json!([[0,1,4],[1,2,4],[2,3,4],[3,0,4]]);
        component["faceLabels"]=json!(["editable","editable","editable","editable"]);
        component["faceMaterials"]=json!([1,1,1,1]);
        component["normals"]=json!(vec![[0.,0.,1.];5]);
        let exact=points.iter().map(|p|RationalVertex::from_binary64(*p,&mut b,&c)?.wire(&mut b,&c))
            .collect::<Result<Vec<_>>>()?;
        component["sourceAuthority"]=json!({"rationalRefinement":{"schema":"asterion.character-exact-rational-chart-refinement/1",
            "exactVertices":exact,"completeDirectedShellProof":true,"maximumPortableProjectionErrorMetres":0.}});
        source["asset"]["surfaceConstruction"]=json!({"components":[{"protectedVertices":[0,1,2,3]}]});
        source["inferredEditRegions"]=json!([{"component":"native-body","faceLabels":["editable"]}]);
        source["editGrant"]=json!({"maximumEditDisplacementMetres":0.25,"maximumEditPairChecks":32768});
        source["faceEvidence"][0]["faces"]=json!((0..4).map(|i|json!({"face":i,"anatomyAuthority":"inferred-supported-anatomy",
            "diffuseAuthority":"independently-observed-original-hidden-chart","unknownSurfaceColorIsNotAClaim":false})).collect::<Vec<_>>());
        let digest=super::super::super::super::body_rig::digest;
        let original=digest("K01-retained-editable-reconstructed-body/v1",&source,&mut b,&c)?;
        let edited=super::super::edit(&json!({"schema":"asterion.character-edit-inferred-reconstruction/1",
            "candidate":source,"component":"native-body","region":"editable","displacementMetres":[0.,0.,0.125],
            "fadeDistanceMetres":0.25}),&json!({"candidateDigest":original}),&mut b,&c)?;
        let revised=&edited["asset"]["components"][0]["sourceAuthority"]["rationalRefinement"]["exactVertices"];
        assert_eq!(edited["changedNativeVertices"],1);
        assert_eq!(edited["editReceipts"]["derivedDisplayNormalVerticesRecomputed"],json!([0,1,2,3,4]));
        // The fixed source corner has not moved; its derived normal must
        // still describe the actual neighboring edited faces, not the
        // original flat square. Reconstruct the expected corner sum from
        // the two reopened native incident facets: (-.125,-.125,1).
        let adjacent=&edited["asset"]["components"][0];
        assert_eq!(adjacent["vertices"][0],json!([0.,0.,1.]));
        let corner=tuple::<3>(&adjacent["normals"][0])?;
        let sum=[-0.125_f64,-0.125,1.];
        let length=sum[0].hypot(sum[1]).hypot(sum[2]);
        assert_eq!(corner,sum.map(|v|v/length));
        assert_eq!(edited["independentGeometryChecks"]["directedRationalCoordinateBoundsUsed"],true);
        assert_eq!(&revised.as_array().unwrap()[..4],&exact[..4]);
        assert_ne!(revised[4],exact[4]);
        assert_eq!(RationalVertex::read(&revised[4],&mut b,&c)?.presentation(&mut b,&c)?.0,[0.5,0.5,1.125]);
        let signed_body=json!({"adjustment":edited,"original":{"candidateDigest":original,
            "editableDigest":source["editableDigest"],"bindingGeometryDigest":source["bindingGeometryDigest"],
            "attachmentCorrespondenceDigest":source["attachmentCorrespondenceDigest"],"faceEvidence":source["faceEvidence"]},
            "originalRigUnchanged":true,"editedShapeIsNotNewObservation":true});
        let pin=digest("K01-retained-inferred-character-adjustment/v1",&signed_body,&mut b,&c)?;
        let request=json!({"schema":"asterion.character-export-adjusted-reconstruction/1","publishedAdjustment":{
            "schema":"asterion.character-retained-inferred-adjustment/1","state":"retained-owner-adjusted-inferred-body",
            "digest":pin,"body":signed_body}});
        let mut policy=json!({"originalCandidateDigest":original,"adjustmentDigest":pin,"view":{
            "schema":"asterion.character-conventional-diffuse-view-policy/1","maximumSubdivisions":16,
            "maximumVertices":1024,"maximumTriangles":1024,"maximumEncodedBytes":1<<20,"maximumReopenedIntersectionPairs":32768,
            "maximumLinearChannelError":0.1,"maximumCoordinateErrorMetres":1e-6}});
        let view=export(&request,&policy,&mut b,&c)?;
        assert_eq!(view["state"],"conventional-diffuse-view-independently-reopened");
        assert_eq!(view["source"]["adjustmentDigest"],pin);
        assert_eq!(view["source"]["originalObservationsReverified"],false);
        assert_eq!(view["verification"]["originalSourceFaceCoverage"].as_array().unwrap().len(),4);
        assert!(view["verification"]["subdivisionsPerOriginalEdge"].as_u64().unwrap()>1);
        let wire=owned_codec::decode(&const_glb_codec(),&view["artifact"],&mut b,&c)?;
        assert!(wire["parts"][0]["vertices"].as_array().unwrap().iter().any(|p|*p==json!([0.5,0.5,1.125])));
        let stale=&mut request.clone();
        stale["publishedAdjustment"]["body"]["adjustment"]["asset"]["components"][0]["sourceAuthority"]["rationalRefinement"]
            ["exactVertices"][4]=exact[4].clone();
        assert!(export(stale,&policy,&mut b,&c).is_err());
        // Even a correctly re-sealed candidate cannot pass if its exact
        // retained coordinates describe a different shape than what was encoded.
        let forged=digest("K01-retained-inferred-character-adjustment/v1",&stale["publishedAdjustment"]["body"],&mut b,&c)?;
        stale["publishedAdjustment"]["digest"]=json!(forged);
        policy["adjustmentDigest"]=json!(forged);
        assert!(export(stale,&policy,&mut b,&c).err().unwrap().to_string().contains("rational formal coordinates"));
        Ok(())
    }

    #[test]
    fn actual_glb_reopens_nonuniform_color_whole_chart_bound_and_distinct_unknown_appearance()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let source=candidate();
        let profile=json!({"schema":"asterion.character-conventional-diffuse-view-policy/1","maximumSubdivisions":16,
            "maximumVertices":1024,"maximumTriangles":1024,"maximumEncodedBytes":1<<20,"maximumReopenedIntersectionPairs":32768,
            "maximumLinearChannelError":0.1,"maximumCoordinateErrorMetres":1e-6});
        let p=Settings::read(&profile)?;
        let pin=super::super::super::super::body_rig::digest("K01-retained-editable-reconstructed-body/v1",&source,&mut b,&c)?;
        let request=json!({"schema":"asterion.character-export-editable-reconstruction/1","candidate":source});
        let mut policy=json!({"candidateDigest":pin,"view":profile});
        let portable=export(&request,&policy,&mut b,&c)?;
        assert_eq!(portable["state"],"conventional-diffuse-view-independently-reopened");
        assert_eq!(portable["nativeExactBodyChanged"],false);
        assert_eq!(portable["verification"]["actualSharedEdgesReopenedWithoutPositionCracks"],true);
        assert_eq!(portable["verification"]["originalDiffuseGeometryAndDisplayAuthority"],json!([1,0,1]));
        assert_eq!(portable["verification"]["originalSourceFaceCoverage"][1]["diagnosticOnly"],true);
        assert!(portable["verification"]["maximumWholeFaceDiffuseErrorPerChannel"].as_f64().unwrap()<=p.color);
        let n=count(&portable["verification"]["subdivisionsPerOriginalEdge"])?;
        assert!(n>1);
        let codec=const_glb_codec();
        let mut read=owned_codec::decode(&codec,&portable["artifact"],&mut b,&c)?;
        let body=&request["candidate"];
        let bank=body["asset"]["materials"].as_array().unwrap().iter().map(|m|Color::read(m,&mut b,&c))
            .collect::<Result<Vec<_>>>()?;
        read["parts"][0]["colors"]["0"][0][0]=json!(0.99);
        assert!(observe_projection(&body["asset"],&body["faceEvidence"],&bank,&read,n,&p,&mut b,&c)?.is_none());
        let mut read=owned_codec::decode(&codec,&portable["artifact"],&mut b,&c)?;
        read["document"]["scenes"][0]["nodes"]=json!([]);
        assert!(observe_projection(&body["asset"],&body["faceEvidence"],&bank,&read,n,&p,&mut b,&c).is_err());
        policy["view"]["maximumSubdivisions"]=json!(1);
        let blocked=export(&request,&policy,&mut b,&c)?;
        assert!(blocked["artifact"].is_null());
        assert_eq!(blocked["reason"],"insufficient-admitted-subdivision-for-whole-chart-color-bound");
        Ok(())
    }
}
