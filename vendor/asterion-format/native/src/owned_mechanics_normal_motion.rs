//! Continuous independent geometry-normal transport over the actual
//! fully driven world-space mesh. Uses supported oriented incidence and
//! derivatives of the same retained positions, not sampled GPU shading.
use super::{bytes,cross,subtract,real,size,Budget,Path,Point,Range,Result,Triangle,Value};
use crate::owned_mechanics::interval::{sqrt_range,evaluate_with_rate,State};
use serde_json::json;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

fn exact(v:f64)->Range{Range::exact(v)}
fn add(a:Point,z:Point)->Point{std::array::from_fn(|k|a[k].add(z[k]))}
fn norm2(a:Point)->Range{a.into_iter().fold(exact(0.),|value,axis|value.add(axis.square()))}
fn valid_range(v:Range)->Option<[f64;2]>{v.defined.then_some([v.low,v.high])}
#[derive(Clone,Copy)]
enum Axis<'a>{Dynamic(usize),Fixed(Range),JointDerived(&'a Value)}
struct Surface<'a>{id:&'a str,vertices:Vec<[Axis<'a>;3]>,triangles:Vec<[usize;3]>,limit:f64,fixed_axes:usize,joint_axes:usize}

fn joint_dependent(term:&Value,joints:&BTreeSet<usize>,depth:usize,ceiling:usize,remaining:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(16,c)?;
    if depth>ceiling||*remaining==0{return Err("E_LIMIT: actual articulated world normal expression grant".into());}
    *remaining-=1;
    if term.is_number()||term["op"]=="constant"{return Ok(false);}
    match term["op"].as_str(){
        Some("coordinate")=>{
            let index=size(&term["index"])?;
            if !joints.contains(&index){
                return Err("E_BINDING: derived world axis uses an unrelated or incomplete source coordinate".into());
            }
            Ok(true)
        },
        Some("time"|"velocity")=>Err("E_BINDING: articulated position cannot introduce time or phase velocity outside its source joint paths".into()),
        Some(_)=>{
            let children=term["args"].as_array().filter(|a|!a.is_empty()).ok_or("E_BINDING: actual derived world coordinate operands")?;
            let mut dynamic=false;
            for child in children{dynamic|=joint_dependent(child,joints,depth+1,ceiling,remaining,b,c)?;}
            Ok(dynamic)
        },
        None=>Err("E_BINDING: typed actual articulated world coordinate".into()),
    }
}
fn required_surface<'a>(request:&'a Value,source:&Value,triangles:&[Triangle],raw_triangles:&[Value],vertices:&'a [Value],
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Surface<'a>>{
    let id=request["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual world-normal component identity")?;
    let limit=real(&request["maximumRadiansPerSecond"])?;
    if limit<=0.{return Err("E_TYPE: positive owned continuous normal angular rate".into());}
    let actual_bindings=source["sourceBindings"].as_array().ok_or("E_BINDING: actual driven world-space normal coordinate source")?;
    let fixed_allowed=match request.get("allowFixedAnchors"){
        Some(value)=>value.as_bool().ok_or("E_TYPE: signed fixed geometric normal anchors")?,
        None=>false,
    };
    let joint_allowed=match request.get("allowJointDrivenVertices"){
        Some(value)=>value.as_bool().ok_or("E_TYPE: signed articulated geometric normal admission")?,
        None=>false,
    };
    let mut joint_sources=BTreeSet::new();
    let mut enrolled=BTreeMap::new();
    for (index,binding) in actual_bindings.iter().enumerate(){
        b.charge(16,c)?;
        if joint_allowed&&binding["kind"]=="joint"{
            let (Some(path),Some(unit))=(binding["path"].as_str(),binding["unit"].as_str())else{
                return Err("E_BINDING: typed articulated world-normal source transform".into());
            };
            let expected=match path{
                "translation"=>"m","rotation"|"scale"=>"unit","rotation-log"|"rotation-axis-lift"|"rotation-log-factor"=>"rad",
                _=>return Err("E_BINDING: unsupported articulated world-normal source path".into()),
            };
            if unit!=expected||binding["frame"]!="local"||binding["id"].as_str().is_none_or(str::is_empty)
                ||size(&binding["axis"])?>(if path=="rotation"{3}else{2}){
                return Err("E_BINDING: typed complete articulated world-normal source axis".into());
            }
            b.reserve(64)?;joint_sources.insert(index);
        }
        if binding["kind"]!="component"||binding["id"].as_str()!=Some(id){continue;}
        let axis=size(&binding["axis"])?;
        if axis>2||binding["frame"]!="world"||binding["unit"]!="m"{
            return Err("E_BINDING: actual world-normal coordinate lineage".into());
        }
        b.reserve(96)?;
        if enrolled.insert((size(&binding["vertex"])?,axis),index).is_some(){
            return Err("E_BINDING: repeated enrolled source axis for a world-normal vertex".into());
        }
    }
    let mut map=BTreeMap::new();let mut ids=BTreeSet::new();let mut output_vertices=Vec::new();let mut fixed_axes=0;let mut driven_axes=0;let mut joint_axes=0;
    let none=|_:usize|->Result<Range>{Err("E_BINDING: fixed normal anchor may not reference live phase coordinates".into())};
    let no_phase=State{coordinate:&none,velocity:&none,time:None};
    for (global,vertex) in vertices.iter().enumerate(){
        b.charge(6,c)?;
        let identity=&vertex["source"];
        if identity["component"].as_str()!=Some(id){continue;}
        let local=size(&identity["vertex"])?;
        if !ids.insert(local){return Err("E_BINDING: repeated actual world-normal vertex scope".into());}
        let positions=vertex["position"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: exact driven surface coordinates")?;
        let mut decoded=std::array::from_fn(|_|Axis::Fixed(exact(0.)));
        for (axis,term) in positions.iter().enumerate(){
            decoded[axis]=match enrolled.get(&(local,axis)){
                Some(&index) if term["op"]=="coordinate"&&size(&term["index"])?==index=>{driven_axes+=1;Axis::Dynamic(index)},
                None if fixed_allowed||joint_allowed=>{
                    let dynamic=if joint_allowed{
                        let mut remaining=size(&program["maximumExpressionNodes"])?;
                        joint_dependent(term,&joint_sources,0,size(&program["maximumExpressionDepth"])?.min(128),&mut remaining,b,c)?
                    }else{false};
                    if dynamic{
                        joint_axes+=1;Axis::JointDerived(term)
                    }else{
                        if !fixed_allowed{return Err("E_BINDING: stationary world anchors also need their own signed admission".into());}
                        // Evaluate with no time or phase access. Independently
                        // enclose the actual static source expression once.
                        let strength=b.with_live_scope(|b|evaluate_with_rate(term,&no_phase,&none,program,b,c))?;
                        if !strength.0.defined||strength.1.low!=0.||strength.1.high!=0.||!strength.1.defined{
                            return Err("E_BINDING: normal anchor has no defined stationary original world position".into());
                        }
                        fixed_axes+=1;Axis::Fixed(strength.0)
                    }
                },
                _=>return Err("E_BINDING: normal proof requires the exact actual final-world axis or a signed source-fixed anchor".into()),
            };
        }
        let count=output_vertices.len();b.reserve(256)?;map.insert(global,count);output_vertices.push(decoded);
    }
    let mut output_triangles=Vec::new();
    let mut used=BTreeSet::new();
    for (triangle,row) in triangles.iter().zip(raw_triangles){
        b.charge(8,c)?;
        if row["source"]["component"].as_str()!=Some(id){continue;}
        let [a,z,q]=triangle.vertices;
        let local=|v:usize|map.get(&v).copied().ok_or("E_BINDING: actual smooth normal triangle crosses a component domain");
        let ids=[local(a)?,local(z)?,local(q)?];
        for id in ids{b.reserve(64)?;used.insert(id);}
        b.reserve(32)?;output_triangles.push(ids);
    }
    if output_vertices.is_empty()||output_triangles.is_empty()||used.len()!=output_vertices.len()||driven_axes!=enrolled.len(){
        return Err("E_BINDING: actual smooth normal verification needs complete oriented incidence without orphan vertices".into());
    }
    Ok(Surface{id,vertices:output_vertices,triangles:output_triangles,limit,fixed_axes,joint_axes})
}

fn cell(surface:&Surface<'_>,path:&Path<'_>,u:Range,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Range,Range,bool)>{
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        b.reserve(bytes(surface.vertices.len(),384)?)?;
        let mut points=Vec::<(Point,Point)>::new();points.try_reserve_exact(surface.vertices.len())?;
        let coordinates=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);let acceleration=|i|path.acceleration(i,u);
        let joint_state=State{coordinate:&coordinates,velocity:&velocity,time:None};
        for axes in &surface.vertices{
            b.charge(48,c)?;
            let mut point=[exact(0.);3];let mut tangent=[exact(0.);3];
            for (axis,expression) in axes.iter().enumerate(){
                match *expression{
                    Axis::Dynamic(index)=>{point[axis]=path.value(index,u,false)?;tangent[axis]=path.value(index,u,true)?;}
                    Axis::Fixed(position)=>point[axis]=position,
                    Axis::JointDerived(term)=>{
                        (point[axis],tangent[axis])=evaluate_with_rate(term,&joint_state,&acceleration,program,b,c)?;
                    },
                }
            }
            points.push((point,tangent));
        }
        let mut sums=vec![([exact(0.);3],[exact(0.);3]);points.len()];
        for &[a,z,q] in &surface.triangles{
            b.charge(128,c)?;
            let (origin,dp)=points[a];let (p,d1)=points[z];let (r,d2)=points[q];
            let u=subtract(p,origin);let v=subtract(r,origin);
            let u_rate=subtract(d1,dp);let v_rate=subtract(d2,dp);
            let normal=cross(u,v);let derivative=add(cross(u_rate,v),cross(u,v_rate));
            for i in [a,z,q]{sums[i].0=add(sums[i].0,normal);sums[i].1=add(sums[i].1,derivative);}
        }
        let mut area_lower=f64::INFINITY;let mut area_upper=0f64;let mut speed_lower=f64::INFINITY;let mut speed_upper=0f64;
        let mut defined=true;let mut definite_violation=false;
        for (normal,derivative) in sums{
            b.charge(64,c)?;
            let norm=norm2(normal);
            let spin=sqrt_range(norm2(cross(normal,derivative)),b,c)?.div(norm);
            if !norm.defined||norm.low<=0.||!spin.defined{defined=false;continue;}
            area_lower=area_lower.min(norm.low);area_upper=area_upper.max(norm.high);
            speed_lower=speed_lower.min(spin.low.max(0.));speed_upper=speed_upper.max(spin.high);
            definite_violation|=spin.low>surface.limit;
        }
        Ok(if defined{(Range::interval(area_lower,area_upper),Range::interval(speed_lower,speed_upper),definite_violation)}
            else{(Range::interval(f64::INFINITY,0.),Range::interval(f64::INFINITY,0.),definite_violation)})
    })();
    b.live_bytes=baseline;result
}

pub(super) fn observe(source:&Value,triangles:&[Triangle],raw_triangles:&[Value],vertices:&[Value],path:&Path<'_>,_time:f64,program:&Value,
    policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(normal)=super::super::optional(policy,"smoothNormalMotion")else{return Ok(None);};
    if normal["schema"]!="asterion.native-smooth-world-normal-motion/1"{return Err("E_TYPE: owned continuous smooth normal policy".into());}
    let requests=normal["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: exact continuous normal proof component grants")?;
    let maximum=size(&policy["maximumIntervals"])?;let depth=size(&policy["maximumDepth"])?;
    let min=real(&policy["minimumParameterWidth"])?;
    if maximum==0||depth==0||depth>53||min<=0.||min>1.{return Err("E_TYPE: actual bounded authored normal partition".into());}
    let baseline=b.live_bytes;
    let result=(||->Result<Option<Value>>{
        let mut seen=BTreeSet::new();let mut outputs=Vec::new();let mut complete=true;let mut violated=false;
        b.reserve(bytes(requests.len(),2048)?)?;
        for request in requests{
            let live=b.live_bytes;
            let surface=required_surface(request,source,triangles,raw_triangles,vertices,program,b,c)?;
            if !seen.insert(surface.id){return Err("E_SCOPE: repeated continuous world-normal authority".into());}
            b.reserve(bytes(depth+2,64)?)?;
            let mut queue=Vec::new();queue.try_reserve_exact(depth+2)?;queue.push((0.,1.,0usize));
            let (mut verified,mut violating,mut end,mut visits)=(true,false,0.,0usize);
            let mut intervals=Vec::new();
            while let Some((a,z,level))=queue.pop(){
                b.charge(8,c)?;
                let (norm,rate,violates)=if visits<maximum{
                    visits+=1;cell(&surface,path,Range::interval(a,z),program,b,c)?
                }else{(Range::interval(f64::INFINITY,0.),Range::interval(f64::INFINITY,0.),false)};
                let proved=norm.defined&&norm.low>0.&&rate.defined&&rate.high<=surface.limit;
                if !proved&&!violates&&visits<maximum&&level<depth&&z-a>min{
                    let mid=a+(z-a)*0.5;
                    if mid>a&&mid<z{queue.push((mid,z,level+1));queue.push((a,mid,level+1));continue;}
                }
                if a!=end||a>=z{return Err("E_INVARIANT: incomplete continuous smooth normal interval enumeration".into());}
                end=z;violating|=violates;verified&=proved;b.reserve(2048)?;
                intervals.push(json!({"parameter":[a,z],"state":if proved{"proved"}else if violates{"violating"}else{"unresolved"},
                    "squaredAreaWeightedNormalEnclosure":valid_range(norm),"vertexAngularSpeedRadiansPerSecondEnclosure":valid_range(rate)}));
            }
            if end!=1.{return Err("E_INVARIANT: continuous smooth normal proof lost part of the actual retained path".into());}
            complete&=verified;violated|=violating;
            let record=json!({"component":surface.id,"checkedVertices":surface.vertices.len(),"orientedIncidentTriangles":surface.triangles.len(),
                "stationaryWorldAnchorAxes":surface.fixed_axes,"articulatedWorldAxes":surface.joint_axes,
                "state":if verified{"proved"}else if violating{"violating"}else{"unresolved"},"intervals":intervals});
            drop(surface);drop(intervals);drop(queue);b.live_bytes=live;
            let extent=super::super::held(&record,b,c)?;b.reserve(extent.checked_add(128).ok_or("E_LIMIT: retained smooth normal proof")?)?;
            outputs.push(record);
        }
        Ok(Some(json!({"state":if complete{"proved"}else if violated{"violating"}else{"unresolved"},"coverageComplete":true,
            "components":outputs,"method":"actual area-weighted incident surface normals and analytic derivative of their exact retained position path",
            "scope":"ideal continuous geometric normals of exact final-world axes, explicitly verified stationary anchors and derivatives of admitted source articulation; decoded numeric projection, skinned authored normals and lighting are independent"})))
    })();
    b.live_bytes=baseline;
    if let Ok(Some(value))=&result{let extent=super::super::held(value,b,c)?;b.reserve(extent)?;}
    result
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_static_world_anchors_share_the_real_moving_triangle_without_hiding_a_live_axis(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let geometry=json!({"sourceBindings":[{"kind":"component","id":"panel","vertex":2,"axis":2,"frame":"world","unit":"m"}]});
        let mut vertices=[
            json!({"source":{"component":"panel","vertex":0},"position":[0.,0.,0.]}),
            json!({"source":{"component":"panel","vertex":1},"position":[1.,0.,0.]}),
            json!({"source":{"component":"panel","vertex":2},"position":[0.,1.,{"op":"coordinate","index":0}]})];
        let raw=[json!({"source":{"component":"panel","triangle":0}})];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:super::super::Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[1.],current:&[0.25],current_velocity:&[1.],dt:0.25,cubic:false};
        let program=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":12});
        let policy=json!({"maximumIntervals":64,"maximumDepth":8,"minimumParameterWidth":0.001,
            "smoothNormalMotion":{"schema":"asterion.native-smooth-world-normal-motion/1","components":[
                {"component":"panel","maximumRadiansPerSecond":1.5,"allowFixedAnchors":true}]}});
        let result=observe(&geometry,&triangles,&raw,&vertices,&path,0.,&program,&policy,&mut b,&c).unwrap().unwrap();
        assert_eq!(result["state"],"proved");
        assert_eq!(result["components"][0]["stationaryWorldAnchorAxes"],8);
        vertices[2]["position"][2]=json!(0.);
        assert!(observe(&geometry,&triangles,&raw,&vertices,&path,0.,&program,&policy,&mut b,&c).is_err());
        vertices[2]["position"][2]=json!({"op":"coordinate","index":0});
        vertices[1]["position"][2]=json!({"op":"time"});
        assert!(observe(&geometry,&triangles,&raw,&vertices,&path,0.,&program,&policy,&mut b,&c).is_err());
    }

    #[test]
    fn joint_transport_proves_actual_continuous_normal_rate_without_retyping_joint_as_world_coordinate(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let mut geometry=json!({"sourceBindings":[{"kind":"joint","id":"hinge","axis":2,"path":"translation","frame":"local","unit":"m"}]});
        let vertices=[
            json!({"source":{"component":"panel","vertex":0},"position":[0.,0.,0.]}),
            json!({"source":{"component":"panel","vertex":1},"position":[1.,0.,0.]}),
            json!({"source":{"component":"panel","vertex":2},"position":[0.,1.,
                {"op":"mul","args":[0.5,{"op":"coordinate","index":0}]}]})];
        let raw=[json!({"source":{"component":"panel","triangle":0}})];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:super::super::Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[2.],current:&[0.5],current_velocity:&[2.],dt:0.25,cubic:false};
        let program=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":12});
        let policy=json!({"maximumIntervals":64,"maximumDepth":8,"minimumParameterWidth":0.001,
            "smoothNormalMotion":{"schema":"asterion.native-smooth-world-normal-motion/1","components":[
                {"component":"panel","maximumRadiansPerSecond":1.5,"allowFixedAnchors":true,"allowJointDrivenVertices":true}]}});
        let result=observe(&geometry,&triangles,&raw,&vertices,&path,0.,&program,&policy,&mut b,&c).unwrap().unwrap();
        assert_eq!(result["state"],"proved");
        assert_eq!(result["components"][0]["articulatedWorldAxes"],1);
        geometry["sourceBindings"][0]["unit"]=json!("rad");
        assert!(observe(&geometry,&triangles,&raw,&vertices,&path,0.,&program,&policy,&mut b,&c).is_err());
    }

    #[test]
    fn actual_world_vertex_normal_motion_binds_all_incident_faces_and_detects_rate_failure(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let bindings=(0..3).flat_map(|vertex|(0..3).map(move|axis|
            json!({"kind":"component","id":"panel","vertex":vertex,"axis":axis,"frame":"world","unit":"m"}))).collect::<Vec<_>>();
        let vertices=(0..3).map(|vertex|json!({"source":{"component":"panel","vertex":vertex},"position":
            (0..3).map(|axis|json!({"op":"coordinate","index":3*vertex+axis})).collect::<Vec<_>>() })).collect::<Vec<_>>();
        let raw=[json!({"source":{"component":"panel","triangle":0}})];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:super::super::Bounds::empty()}];
        let geometry=json!({"sourceBindings":bindings});
        let start=[0.,0.,0.,1.,0.,0.,0.,1.,0.];let end=[0.,0.,0.,1.,0.,0.,0.,1.,0.25];
        let vel=[0.,0.,0.,0.,0.,0.,0.,0.,1.];
        let path=Path{previous:&start,previous_velocity:&vel,current:&end,current_velocity:&vel,dt:0.25,cubic:false};
        let program=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":12});
        let mut policy=json!({"maximumIntervals":64,"maximumDepth":8,"minimumParameterWidth":0.001,
            "smoothNormalMotion":{"schema":"asterion.native-smooth-world-normal-motion/1","components":[{"component":"panel","maximumRadiansPerSecond":1.5}]}});
        let result=observe(&geometry,&triangles,&raw,&vertices,&path,0.,&program,&policy,&mut b,&c).unwrap().unwrap();
        assert_eq!(result["state"],"proved");
        assert_eq!(result["components"][0]["checkedVertices"],3);
        policy["smoothNormalMotion"]["components"][0]["maximumRadiansPerSecond"]=json!(0.5);
        let result=observe(&geometry,&triangles,&raw,&vertices,&path,0.,&program,&policy,&mut b,&c).unwrap().unwrap();
        assert_eq!(result["state"],"violating");
        let mut wrong=geometry;wrong["sourceBindings"][3]["vertex"]=json!(2);
        assert!(observe(&wrong,&triangles,&raw,&vertices,&path,0.,&program,&policy,&mut b,&c).is_err());
    }
}
