//! Materialize editable image-native paths without a source raster or 3D.
use crate::{owned_artwork_raster::Pigment,owned_inference::Budget,owned_mechanics::interval::{Range,sqrt_range},Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

#[derive(Clone,Copy,Debug,PartialEq)]
struct Pose{x:f64,y:f64,angle:f64,opacity:f64}
const REST:Pose=Pose{x:0.,y:0.,angle:0.,opacity:1.};
#[derive(Clone,Copy)]
struct Action{layer:usize,pivot:[f64;2],start:usize,reach:usize,release:usize,end:usize,target:Pose,terminal:Pose}
fn number(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_TYPE: finite editable vector value".into())}
fn usize_value(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: nonnegative vector frame")?)?)}
fn pair(v:&Value)->Result<[f64;2]>{
    let a=v.as_array().filter(|a|a.len()==2).ok_or("E_TYPE: editable path coordinate")?;
    Ok([number(&a[0])?,number(&a[1])?])
}
fn pose(v:&Value,max_shift:f64,frames:usize)->Result<Pose>{
    let p=Pose{x:number(&v["offset"]["x"])?,y:number(&v["offset"]["y"])?,
        angle:number(&v["angle"])?,opacity:number(&v["opacity"])?};
    if p.x.hypot(p.y)>max_shift||p.angle.abs()>360.*frames as f64||!(0. ..=1.).contains(&p.opacity){
        return Err("E_SCOPE: authored planar displacement, rotation or opacity".into());}
    Ok(p)
}
fn sample(action:&Action,t:usize)->Pose{
    fn between(t:usize,a:usize,z:usize,p:Pose,q:Pose)->Pose{
        let u=(t-a)as f64/(z-a)as f64;let s=u*u*(3.-2.*u);
        let v=|x:f64,y:f64|x+(y-x)*s;
        Pose{x:v(p.x,q.x),y:v(p.y,q.y),angle:v(p.angle,q.angle),opacity:v(p.opacity,q.opacity)}
    }
    if t<=action.start{REST}else if t<action.reach{between(t,action.start,action.reach,REST,action.target)}
    else if t<=action.release{action.target}else if t<action.end{
        between(t,action.release,action.end,action.target,action.terminal)
    }else{action.terminal}
}

#[path="owned_animation_vector_split.rs"]
mod split;
#[path="owned_animation_vector_interval.rs"]
mod interval;

struct Influence{origin:[f64;2],direction:[f64;2],base:f64,slope:f64,knots:Vec<[f64;2]>}
const UNIFORM:Influence=Influence{origin:[0.,0.],direction:[0.,0.],base:1.,slope:0.,knots:Vec::new()};
impl Influence{
    fn coordinate(&self,[x,y]:[f64;2])->f64{
        (x-self.origin[0])*self.direction[0]+(y-self.origin[1])*self.direction[1]
    }
    fn extent(&self)->f64{self.knots.iter().fold(self.base.abs().max((self.base+self.slope).abs()),
        |extent,row|extent.max(row[1].abs()))}
    fn at(&self,t:f64)->(f64,f64){
        if self.knots.is_empty(){return (self.base,self.slope);}
        let index=self.knots.partition_point(|a|a[0]<=t).saturating_sub(1).min(self.knots.len()-2);
        let [a,u]=self.knots[index];let [z,v]=self.knots[index+1];let slope=(v-u)/(z-a);
        (u-a*slope,slope)
    }
}
#[derive(Clone,Copy,PartialEq)]
enum Effect{Displacement,Opacity,Pigment,ObservedHinge}
#[derive(Clone,Copy,PartialEq,Eq,PartialOrd,Ord)]
struct CurveKey{region:bool,index:usize}
enum Scope{Layer,Curves(BTreeSet<CurveKey>)}
impl Scope{
    fn contains(&self,key:CurveKey)->bool{match self{Self::Layer=>true,Self::Curves(keys)=>keys.contains(&key)}}
    fn is_layer(&self)->bool{matches!(self,Self::Layer)}
    fn overlaps(&self,other:&Self,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        match (self,other){
            (Self::Curves(a),Self::Curves(z))=>{
                let(small,large)=if a.len()<=z.len(){(a,z)}else{(z,a)};
                for key in small{b.charge(u64::from(large.len().max(1).ilog2())+1,c)?;
                    if large.contains(key){return Ok(true);}}
                Ok(false)
            },
            _=>Ok(true),
        }
    }
}
struct PaintTrack<'a>{units:&'a str,operator:&'a str,boundary:&'a str,composition:&'a str}
struct Motion<'a>{index:usize,layer:usize,scope:Scope,effect:Effect,composable:bool,samples:Vec<[f64;3]>,
    appearance:Option<PaintTrack<'a>>,hinge_pivot:Option<[f64;2]>,influence:Influence,closed:bool}
fn painted_feature(part:&Value,role:&str)->bool{part["id"]==role||part["role"]==role||part["feature"]==role}
fn curves(layer:&Value)->impl Iterator<Item=(CurveKey,&Value)>+'_{
    ["regions","paths"].into_iter().flat_map(move |field|layer[field].as_array().into_iter().flatten().enumerate()
        .map(move |(index,part)|(CurveKey{region:field=="regions",index},part)))
}

fn scope(layer:&Value,role:&Value,appearance:bool,b:&mut Budget,c:&AtomicBool)->Result<Scope>{
    if role.is_null()&&!appearance{return Ok(Scope::Layer);}
    let role=role.as_str().filter(|r|!r.is_empty()).ok_or("E_BINDING: exact original vector target")?;
    let comparison=u64::try_from(role.len())?.checked_mul(3).and_then(|n|n.checked_add(6))
        .ok_or("E_LIMIT: exact vector role comparison work")?;
    b.charge(comparison,c)?;
    let entire=layer["id"]==role||layer["role"]==role;
    if entire&&!appearance{return Ok(Scope::Layer);}
    let mut matched=BTreeSet::new();
    for (key,part) in curves(layer){
        b.charge(comparison,c)?;
        if (entire||painted_feature(part,role))&&(!appearance||inks(part,key.region).next().is_some()){
            if entire{return Ok(Scope::Layer);}
            b.reserve(64)?;
            matched.insert(key);
        }
    }
    if matched.is_empty(){return Err("E_REFERENT: vector Motion must bind actual signed editable curves or pigment".into());}
    Ok(Scope::Curves(matched))
}

fn inks(part:&Value,region:bool)->impl Iterator<Item=&'static str>+'_{
    let fill=if part.get("fill").is_some(){Some("fill")}else if region{Some("color")}else{None};
    let stroke=if region{None}else if part.get("strokeColor").is_some(){Some("strokeColor")}else{Some("stroke")};
    [fill,stroke].into_iter().flatten().filter(move |key|part.get(*key).is_some_and(|paint|!paint.is_null()&&paint.as_str()!=Some("none")))
}
fn paint_frame(part:&mut Value,region:bool,drivers:&[&Motion<'_>],omitted:Option<&BTreeSet<usize>>,
    frame:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let law=b.with_live_scope(|b|{
        let mut selected=Vec::new();
        for motion in drivers{
            b.charge(2+omitted.map_or(0,|ids|u64::from(ids.len().max(1).ilog2())+1),c)?;
            if omitted.is_some_and(|ids|ids.contains(&motion.index)){continue;}
            if let Some(paint)=motion.appearance.as_ref(){
                b.reserve(1024)?;
                selected.try_reserve(1)?;
                selected.push(json!({"operator":paint.operator,"boundary":paint.boundary,"units":paint.units,
                    "composition":paint.composition,"value":motion.samples[frame]}));
            }
        }
        Pigment::from_value(&Value::Array(selected),b,c)
    })?;
    let Some(law)=law.filter(|law|!law.is_identity()) else{return Ok(());};
    let keys=inks(part,region).collect::<Vec<_>>();
    for key in keys{
        b.reserve(256)?;
        b.charge(768,c)?;
        let source=crate::neutral_view::illustration_paint_color(&part[key])?;
        let original=[source.red(),source.green(),source.blue(),source.alpha()].map(|v|f64::from(v)*2.-1.);
        let modified=law.apply(original)?;
        // The paint parser interprets [0,1] values as normalized. Preserve
        // the original alpha, edit the owned fill/stroke only, and leave
        // geometry, tessellation, widths and compositing untouched.
        part[key]=json!(modified.map(|v|(v+1.)*0.5));
    }
    Ok(())
}

fn locate_anchor(geometry:&Value,locator:&Value)->Result<[f64;2]>{
    let index=usize_value(&locator["command"])?;
    let field=locator["coordinate"].as_str().filter(|name|matches!(*name,"point"|"control1"|"control2"))
        .ok_or("E_EVIDENCE: original editable attachment or distal command coordinate")?;
    pair(&geometry["commands"].get(index).ok_or("E_EVIDENCE: actual signed original vector anchor command")?[field])
}
fn original_anchor(layer:&Value,kind:&str)->Result<[f64;2]>{
    let (_,geometry)=curves(layer).next().ok_or("E_EVIDENCE: original editable layer anatomy")?;
    locate_anchor(geometry,&layer["motionAnchors"][kind])
}
fn scoped_anchors(layer:&Value,scope:&Scope,b:&mut Budget,c:&AtomicBool)->Result<[[f64;2];2]>{
    if scope.is_layer()&&!layer["motionAnchors"].is_null(){
        return Ok([original_anchor(layer,"attachment")?,original_anchor(layer,"distal")?]);
    }
    let mut found=None;
    for (key,part) in curves(layer){
        b.charge(6,c)?;
        if !scope.contains(key)||part["motionAnchors"].is_null(){continue;}
        let loc=&part["motionAnchors"];
        let anchors=[locate_anchor(part,&loc["attachment"])?,locate_anchor(part,&loc["distal"])?];
        if found.is_some_and(|earlier|earlier!=anchors){
            return Err("E_CONFLICT: actual source curves disagree on their shared signed material attachment".into());
        }
        found=Some(anchors);
    }
    if let Some(anchors)=found{return Ok(anchors);}
    // Legacy E01 puts anchors on the layer for its first retained curve.
    // Reuse only if that exact source curve participates, never infer from
    // somebody else's first commands in a packed drawing layer.
    if !layer["motionAnchors"].is_null()&&curves(layer).next().is_some_and(|(key,_)|scope.contains(key)){
        return Ok([original_anchor(layer,"attachment")?,original_anchor(layer,"distal")?]);
    }
    Err("E_EVIDENCE: actual targeted curves need their own signed material anchors".into())
}
fn chart_influence(layer:&Value,scope:&Scope,knots:&Value,b:&mut Budget,c:&AtomicBool)->Result<Influence>{
    if knots.is_null(){return Ok(UNIFORM);}
    let law=knots.as_array().filter(|k|k.len()>=2).ok_or("E_TYPE: actual Motion spatial weight law")?;
    let first=pair(&law[0])?;let last=pair(&law[law.len()-1])?;
    if first[0]!=0.||last[0]!=1.||!(0. ..=1.).contains(&first[1])||!(0. ..=1.).contains(&last[1]){
        return Err("E_SCOPE: affine vector weights must explicitly cover normalized source attachment to distal anchor".into());}
    let slope=last[1]-first[1];let mut before=-1.;let mut linear=true;
    b.reserve((law.len() as u64).checked_mul(16).ok_or("E_LIMIT: native vector chart knots")?)?;
    let mut normalized=Vec::with_capacity(law.len());
    for knot in law{
        b.charge(1,c)?;
        let [x,y]=pair(knot)?;
        if x<=before||!(0. ..=1.).contains(&x)||!(0. ..=1.).contains(&y){
            return Err("E_SCOPE: bounded strictly ordered signed vector spatial weights".into());}
        linear=linear&&y==first[1]+x*slope;
        normalized.push([x,y]);before=x;
    }
    if linear&&slope==0.{return Ok(Influence{base:first[1],..UNIFORM});}
    let [origin,end]=scoped_anchors(layer,scope,b,c)?;
    let delta=[end[0]-origin[0],end[1]-origin[1]];let length=delta[0]*delta[0]+delta[1]*delta[1];
    if !length.is_finite()||length<=f64::EPSILON{return Err("E_EVIDENCE: distinct original signed vector attachment and distal anchors".into());}
    let result=Influence{origin,direction:[delta[0]/length,delta[1]/length],base:first[1],slope,
        knots:if linear{Vec::new()}else{normalized}};
    for (key,curve) in curves(layer){
        b.charge(2,c)?;
        if scope.contains(key){split::complete_chart(curve,&|point|result.coordinate(point),b,c)?;}
    }
    Ok(result)
}
fn clip_motion<'a>(input:&'a Value,layers:&[Value],frames:usize,max_actions:usize,max_shift:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Vec<Motion<'a>>> {
    if input.is_null(){return Ok(Vec::new());}
    let rows=input.as_array().filter(|a|a.len()<=max_actions).ok_or("E_LIMIT: native vector Motion track population")?;
    let tracked=frames.checked_add(1).and_then(|v|v.checked_mul(24)).and_then(|v|v.checked_add(256))
        .and_then(|v|v.checked_mul(rows.len())).ok_or("E_LIMIT: retained native vector Motion samples")?;
    b.reserve(tracked as u64)?;
    let mut motions=Vec::with_capacity(rows.len());
    for row in rows{
        b.charge(layers.len()as u64+1,c)?;
        let target=row["layer"].as_str().ok_or("E_TYPE: K06 vector layer identity")?;
        let layer=layers.iter().position(|layer|layer["id"]==target).ok_or("E_REFERENT: K06 vector layer incidence")?;
        if layers[layer]["independentPlanar"]!=true||layers[layer].get("transform").is_some_and(|x|!x.is_null())
            ||layers[layer]["layers"].as_array().is_some_and(|x|!x.is_empty()){
            return Err("E_SCOPE: K06 vector requires actual directly editable independent paint".into());
        }
        let effect=match row["effect"].as_str(){Some("opacity")=>Effect::Opacity,Some("displacement")=>Effect::Displacement,
            Some("pigment")=>Effect::Pigment,Some("observed-hinge")=>Effect::ObservedHinge,_=>return Err("E_SCOPE: unsupported direct K06 vector effect".into())};
        let composition=row["composition"].as_str().ok_or("E_SCOPE: declared K06 vector composition")?;
        let scope=scope(&layers[layer],&row["targetRole"],effect==Effect::Pigment,b,c)?;
        let appearance=if effect==Effect::Pigment{
            let units=row["units"].as_str().filter(|v|matches!(*v,"linear-rgb"|"srgb-unit")).ok_or("E_SCOPE: vector pigment units")?;
            let operator=row["appearanceOperator"].as_str().filter(|v|matches!(*v,"add"|"multiply")).ok_or("E_SCOPE: vector pigment operator")?;
            let boundary=row["appearanceBoundary"].as_str().filter(|v|matches!(*v,"clamp"|"reject")).ok_or("E_SCOPE: vector pigment boundary")?;
            Some(PaintTrack{units,operator,boundary,composition})
        }else{None};
        let composable=match (effect,composition){
            (_,"exclusive")=>false,(Effect::Opacity,"multiplicative")|(Effect::Displacement,"additive")=>true,
            (Effect::Pigment,"additive") if appearance.as_ref().is_some_and(|p|p.operator=="add")=>true,
            (Effect::Pigment,"multiplicative") if appearance.as_ref().is_some_and(|p|p.operator=="multiply")=>true,
            _=>return Err("E_SCOPE: incompatible K06 vector overlap binding".into())};
        let hinge_pivot=if effect==Effect::ObservedHinge{
            let pivot=pair(&row["pivot"])?;
            if !scope.is_layer()||pivot!=original_anchor(&layers[layer],"attachment")?||row["periodChoice"]["valid"]!=false||
                row["hingeCalibration"]["sha256"].as_str().is_none_or(|v|v.len()!=64||!v.bytes().all(|n|n.is_ascii_hexdigit())){
                return Err("E_EVIDENCE: fixed finite angle needs the actual original signed path attachment and calibration".into());
            }
            Some(pivot)
        }else{None};
        let influence=if effect==Effect::Displacement{chart_influence(&layers[layer],&scope,&row["weightKnots"],b,c)?}
            else{if !row["weightKnots"].is_null(){return Err("E_SCOPE: this paint needs a uniform path-level law".into());}UNIFORM};
        let samples=row["samples"].as_array().filter(|a|a.len()==frames+1).ok_or("E_BINDING: actual complete K06 vector clock")?;
        let mut values=Vec::with_capacity(samples.len());
        for item in samples{
            b.charge(1,c)?;
            let p=match effect{
                Effect::Opacity=>{
                    let width=|key:&str|item[key].as_array().is_some_and(|a|a.len()==1);
                    if !width("value")||!width("derivative"){return Err("E_TYPE: scalar multiplicative opacity".into());}
                    let p=number(&item["value"][0])?;number(&item["derivative"][0])?;
                    if !(0. ..=1.).contains(&p){return Err("E_RANGE: actual vector opacity law".into());}
                    [p,0.,0.]
                },
                Effect::Displacement=>{
                    let [x,y]=pair(&item["value"])?;pair(&item["derivative"])?;
                    if x.hypot(y)*influence.extent()>max_shift{return Err("E_SCOPE: actual vector Motion exceeds its displacement envelope".into());}
                    [x,y,0.]
                },
                Effect::ObservedHinge=>{
                    let scalar=|key:&str|->Result<f64>{
                        let lane=item[key].as_array().filter(|row|row.len()==1).ok_or("E_TYPE: signed finite hinge angular value and slope")?;
                        number(&lane[0])
                    };
                    let radians=scalar("value")?;
                    let _one_sided_derivative=scalar("derivative")?;
                    [radians,0.,0.]
                },
                Effect::Pigment=>{
                    let vals=item["value"].as_array().filter(|v|matches!(v.len(),1|3)).ok_or("E_TYPE: K06 pigment channels")?;
                    let deriv=item["derivative"].as_array().filter(|v|v.len()==vals.len()).ok_or("E_TYPE: K06 pigment derivative channels")?;
                    if samples[0]["value"].as_array().is_none_or(|v|v.len()!=vals.len()){
                        return Err("E_BINDING: K06 pigment dimensionality changed across its clock".into());
                    }
                    let mut rgb=[0.;3];
                    for k in 0..3{let i=if vals.len()==1{0}else{k};rgb[k]=number(&vals[i])?;number(&deriv[i])?;}
                    rgb
                },
            };values.push(p);
        }
        let last=&samples[frames];let first=&samples[0];
        let closed=row["periodChoice"]["valid"]==true&&first["value"]==last["value"]&&first["derivative"]==last["derivative"];
        motions.push(Motion{index:motions.len(),layer,scope,effect,composable,samples:values,appearance,hinge_pivot,influence,closed});
    }
    Ok(motions)
}

#[derive(Clone,Copy)]
struct Affine{matrix:[[f64;2];2],shift:[f64;2],opacity:f64}
impl Affine{
    fn authored(action:Option<&Action>,frame:usize)->Self{
        let p=action.map_or(REST,|a|sample(a,frame));
        let [x,y]=action.map_or([0.,0.],|a|a.pivot);
        let(s,k)=p.angle.rem_euclid(360.).to_radians().sin_cos();
        Self{matrix:[[k,-s],[s,k]],shift:[p.x+x-k*x+s*y,p.y+y-s*x-k*y],opacity:p.opacity}
    }
    fn overlay(&mut self,motion:&Motion,frame:usize,coordinate:f64){
        let value=motion.samples[frame];
        match motion.effect{
            Effect::Opacity=>{self.opacity*=value[0];return;},
            Effect::ObservedHinge=>{
                if let Some([x,y])=motion.hinge_pivot{
                    if value[0]==0.{return;}
                    let (s,k)=value[0].rem_euclid(std::f64::consts::TAU).sin_cos();
                    let at=[x-k*x+s*y,y-s*x-k*y];
                    let old=self.matrix;
                    self.shift=self.point(at);
                    self.matrix=old.map(|[a,b]|[a*k+b*s,-a*s+b*k]);
                }
                return;
            },
            Effect::Pigment=>return,Effect::Displacement=>{}
        }
        let q=&motion.influence;let (base,slope)=q.at(coordinate);
        let offset=base-slope*(q.origin[0]*q.direction[0]+q.origin[1]*q.direction[1]);
        for (axis,delta) in value[..2].iter().copied().enumerate(){
            self.shift[axis]+=delta*offset;
            for d in 0..2{self.matrix[axis][d]+=delta*q.direction[d]*slope;}
        }
    }
    fn point(self,[x,y]:[f64;2])->[f64;2]{
        [self.matrix[0][0]*x+self.matrix[0][1]*y+self.shift[0],self.matrix[1][0]*x+self.matrix[1][1]*y+self.shift[1]]
    }
    fn det(self)->f64{self.matrix[0][0]*self.matrix[1][1]-self.matrix[0][1]*self.matrix[1][0]}
}

fn immutable_or_selected(frame:usize, previous:&[Action], candidate:&[Action], edited:&BTreeSet<usize>)->bool{
    for next in candidate.iter().filter(|action|edited.contains(&action.layer)){
        let before=previous.iter().find(|action|action.layer==next.layer);
        let current=sample(next,frame);
        if before.map_or(REST,|action|sample(action,frame))!=current||
            current.angle!=0.&&before.is_some_and(|action|action.pivot!=next.pivot){return false;}
    }
    true
}
fn static_vector(value:&Value,depth:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(1,c)?;
    if !value.is_object()||depth>32||["registeredBitmap","resource","sha256","mime","bytes","raster"].iter().any(|key|value.get(key).is_some_and(|v|!v.is_null())){
        return Err("E_SCOPE: vector producer cannot omit or synthesize raster/composite layers".into());}
    if let Some(children)=value.get("layers"){
        for child in children.as_array().ok_or("E_TYPE: editable vector layer tree")?{static_vector(child,depth+1,b,c)?;}
    }
    Ok(())
}
fn transform(element:&mut Value,apply:&dyn Fn([f64;2])->Result<[f64;2]>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    fn point(value:&mut Value,apply:&dyn Fn([f64;2])->Result<[f64;2]>)->Result<()>{
        let p=apply(pair(value)?)?;
        if p.iter().any(|x|!x.is_finite()||x.abs()>1e8){return Err("E_RANGE: animated vector path coordinate".into());}
        *value=json!(p);Ok(())
    }
    if let Some(commands)=element.get_mut("commands"){for command in commands.as_array_mut().ok_or("E_TYPE: editable vector commands")?{
        b.charge(8,c)?;
        for key in ["point","control","control1","control2"]{if let Some(value)=command.get_mut(key){point(value,apply)?;}}
    }}
    for key in ["points","polygon"]{if let Some(points)=element.get_mut(key){
        for value in points.as_array_mut().ok_or("E_TYPE: editable vector polygon")?{b.charge(2,c)?;point(value,apply)?;}
    }}
    Ok(())
}
enum GeometryFrame<'a>{
    Shared{cuts:Vec<f64>,transforms:Vec<Affine>,chart:Option<&'a Influence>,scratch:u64},
    Independent{charts:Vec<split::MaterialCuts<'a>>,drives:Vec<([f64;2],&'a Influence)>,
        base:Affine,lookup_work:u64,scratch:u64},
}
impl<'a> GeometryFrame<'a>{
    fn compose(action:Option<&Action>,drivers:&[&'a Motion<'_>],frame:usize,max_shift:f64,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let seed=Affine::authored(action,frame);
        let mut displacement_bound=action.map_or(0.,|a|{let p=sample(a,frame);p.x.hypot(p.y)});
        let mut knot_count=0usize;
        let mut chart:Option<&Influence>=None;
        let mut separate_charts=false;
        b.charge(drivers.len()as u64+1,c)?;
        for &motion in drivers{
            if motion.effect!=Effect::Displacement{continue;}
            let [x,y,_]=motion.samples[frame];
            displacement_bound+=x.hypot(y)*motion.influence.extent();
            if !motion.influence.knots.is_empty()&&[x,y]!=[0.,0.]{
                let map=&motion.influence;
                separate_charts|=chart.is_some_and(|earlier|earlier.origin!=map.origin||earlier.direction!=map.direction);
                chart=Some(map);
                knot_count=knot_count.checked_add(map.knots.len()).ok_or("E_LIMIT: overlapping material boundaries")?;
            }
        }
        if displacement_bound>max_shift{return Err("E_SCOPE: composed K06 vector displacement exceeded its admitted domain".into());}
        if separate_charts{
            return Self::independent(seed,drivers,frame,b,c);
        }
        let scratch=(knot_count as u64).checked_mul(128).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: piecewise chart operators")?;
        b.reserve(scratch)?;
        let mut cuts=Vec::<f64>::new();cuts.try_reserve_exact(knot_count)?;
        for &motion in drivers{
            if motion.effect==Effect::Displacement&&motion.samples[frame][..2]!=[0.,0.]&&!motion.influence.knots.is_empty(){
                let knots=&motion.influence.knots;
                cuts.extend(knots[1..knots.len()-1].iter().map(|row|row[0]));
            }
        }
        b.charge((cuts.len()as u64).saturating_mul(u64::from(cuts.len().max(1).ilog2())+1),c)?;
        cuts.sort_by(f64::total_cmp);cuts.dedup_by(|a,z|a==z);
        let mut transforms=Vec::new();transforms.try_reserve_exact(cuts.len()+1)?;
        for i in 0..=cuts.len(){
            b.charge(drivers.len()as u64+1,c)?;
            let start=if i==0{0.}else{cuts[i-1]};
            // Each band uses its represented left endpoint. A midpoint
            // of adjacent binary64 knots can round to the next band.
            let probe=start;
            let mut affine=seed;
            // Keep each displacement in its original material chart and
            // superpose it over the original rigid pose, never serial warps.
            for motion in drivers.iter().filter(|m|m.effect==Effect::ObservedHinge){
                affine.overlay(motion,frame,probe);
            }
            for motion in drivers.iter().filter(|m|m.effect==Effect::Displacement){
                affine.overlay(motion,frame,probe);
            }
            if !affine.det().is_finite()||affine.det()<=1e-10{
                return Err("E_SCOPE: actual piecewise vector material orientation exceeded its admitted domain".into());
            }
            transforms.push(affine);
        }
        Ok(Self::Shared{cuts,transforms,chart,scratch})
    }
    fn independent(mut base:Affine,drivers:&[&'a Motion<'_>],frame:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let scratch=(drivers.len()as u64).checked_mul(160).ok_or("E_LIMIT: overlapping material chart residency")?;
        b.reserve(scratch)?;
        let mut charts=Vec::new();charts.try_reserve_exact(drivers.len())?;
        let mut drives=Vec::new();drives.try_reserve_exact(drivers.len())?;
        let mut lookup_work=4u64;
        let mut derivative_bound=Range::exact(0.);
        let exact=Range::exact;
        let abs_upper=|value:Range|value.low.abs().max(value.high.abs());
        let dot=|[x,y]:[f64;2],[u,v]:[f64;2]|exact(x).mul(exact(u)).add(exact(y).mul(exact(v)));
        // Admit the spatial displacement only below the least stretch of
        // the represented rigid base, with directed arithmetic. This is
        // a whole-paint bound, not a few checked contour Jacobians.
        for &motion in drivers{
            b.charge(motion.influence.knots.len()as u64+16,c)?;
            if motion.effect==Effect::ObservedHinge{base.overlay(motion,frame,0.);continue;}
            if motion.effect!=Effect::Displacement{continue;}
            let [x,y,_]=motion.samples[frame];if [x,y]==[0.,0.]{continue;}
            let map=&motion.influence;
            let mut slope=map.slope.abs();
            for rows in map.knots.windows(2){
                b.charge(20,c)?;
                let width=exact(rows[1][0]).sub(exact(rows[0][0]));
                let height=exact(rows[1][1]).sub(exact(rows[0][1]));
                let enclosed=height.div(width);
                let computed=((rows[1][1]-rows[0][1])/(rows[1][0]-rows[0][0])).abs();
                if !enclosed.defined||!computed.is_finite(){
                    return Err("E_NUMERIC: unresolved slope on original native vector chart".into());
                }
                slope=slope.max(computed).max(abs_upper(enclosed));
            }
            derivative_bound=derivative_bound.add(sqrt_range(dot([x,y],[x,y]),b,c)?
                .mul(sqrt_range(dot(map.direction,map.direction),b,c)?).mul(exact(slope)));
            lookup_work=lookup_work.checked_add(u64::from(map.knots.len().max(1).ilog2())+16)
                .ok_or("E_LIMIT: independent vector chart coordinate evaluations")?;
            if !map.knots.is_empty(){
                charts.push(split::MaterialCuts{origin:map.origin,gradient:map.direction,knots:&map.knots});
            }
            drives.push(([x,y],map));
        }
        let [[a,z],[d,e]]=base.matrix;
        let column0=[a,d];let column1=[z,e];
        let diagonal0=dot(column0,column0);let diagonal1=dot(column1,column1);
        let off_diagonal=dot(column0,column1);
        let least_stretch_square=exact(diagonal0.low.min(diagonal1.low)).sub(exact(abs_upper(off_diagonal)));
        let orientation=exact(a).mul(exact(e)).sub(exact(z).mul(exact(d)));
        let claimed=derivative_bound.square();
        let smaller_perturbation=[diagonal0,diagonal1,off_diagonal,least_stretch_square,claimed].iter().all(|v|v.defined)
            &&claimed.high<least_stretch_square.low;
        // Upscaling or coordinated tangential motion can have a large
        // derivative while remaining genuinely injective. For this case
        // verify strong monotonicity of A^T F over every choice of original
        // chart band, using the represented (not idealized) base A.
        let mut monotone=false;
        if !smaller_perturbation&&orientation.defined&&orientation.low>0.{
            let(mut aa,mut zz,mut az)=(diagonal0,diagonal1,off_diagonal);
            for (delta,map) in &drives{
                b.charge((map.knots.len()as u64).saturating_mul(64)+48,c)?;
                let slope=interval::chart_slope_hull(map);
                let [x,y]=[dot(column0,*delta),dot(column1,*delta)];
                let [u,v]=map.direction.map(exact);
                aa=aa.add(x.mul(u).mul(slope));
                zz=zz.add(y.mul(v).mul(slope));
                az=az.add(x.mul(v).add(y.mul(u)).mul(slope).mul(exact(0.5)));
            }
            aa=aa.sub(exact(1e-10));zz=zz.sub(exact(1e-10));
            let determinant=aa.mul(zz).sub(az.square());
            monotone=aa.defined&&aa.low>0.&&zz.defined&&zz.low>0.
                &&determinant.defined&&determinant.low>0.;
        }
        if !orientation.defined||orientation.low<=0.||!(smaller_perturbation||monotone){
            return Err("E_UNIDENTIFIED: overlapping source-chart deformation lacks a whole-paint nonfolding bound".into());
        }
        Ok(Self::Independent{charts,drives,base,lookup_work,scratch})
    }
    // Evaluate the admitted continuous material map itself. This is separate
    // from transformed outline construction and does not invert a color match.
    fn project_point(&self,point:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
        let projected=match self{
            Self::Shared{cuts,transforms,chart,..}=>{
                b.charge(u64::from(cuts.len().max(1).ilog2())+8,c)?;
                let coordinate=chart.map_or(0.,|map|map.coordinate(point));
                transforms[cuts.partition_point(|bound|*bound<=coordinate)].point(point)
            }
            Self::Independent{drives,base,lookup_work,..}=>{
                b.charge(*lookup_work,c)?;
                let mut transformed=base.point(point);
                for &(delta,map) in drives{
                    let coordinate=map.coordinate(point);
                    let (offset,slope)=map.at(coordinate);
                    for d in 0..2{transformed[d]+=delta[d]*(offset+slope*coordinate);}
                }
                transformed
            }
        };
        if projected.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite projected vector material point".into());}
        Ok(projected)
    }
    fn apply(&self,part:&mut Value,region:bool,max_shift:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let checked=|result:[f64;2],point:[f64;2]|->Result<[f64;2]>{
            if (result[0]-point[0]).hypot(result[1]-point[1])>max_shift*(1.+8.*f64::EPSILON){
                return Err("E_SCOPE: actual editable control motion exceeds the signed pixel envelope".into());
            }Ok(result)
        };
        match self{
            Self::Shared{chart,cuts,transforms,..}=>{
                let first=transforms[0];
                if let Some(chart)=chart.filter(|_|!cuts.is_empty()){
                    split::partition(part,region,&|point|chart.coordinate(point),cuts,
                        &|coordinate,point|checked(transforms[cuts.partition_point(|bound|*bound<=coordinate)].point(point),point),b,c)
                }else if first.matrix!=[[1.,0.],[0.,1.]]||first.shift!=[0.,0.]{
                    transform(part,&|point|checked(first.point(point),point),b,c)
                }else{Ok(())}
            },
            Self::Independent{charts,drives,base,lookup_work,..}=>{
                split::transport(part,region,charts,&|witness,control,b|{
                    b.charge(*lookup_work,c)?;
                    let mut transformed=base.point(control);
                    for &(delta,map) in drives{
                        let (offset,slope)=map.at(map.coordinate(witness));
                        // All controls in one subdivided Bézier piece use
                        // that piece's active bands, even when a particular
                        // control point is outside the actual traced band.
                        let weight=offset+slope*map.coordinate(control);
                        for d in 0..2{transformed[d]+=delta[d]*weight;}
                    }
                    checked(transformed,control)
                },b,c)
            },
        }
    }
    fn release(self,b:&mut Budget){
        let bytes=match &self{Self::Shared{scratch,..}|Self::Independent{scratch,..}=>*scratch};
        drop(self);b.release(bytes);
    }
}

fn multiply_opacity(element:&mut Value,coverage:f64,b:&mut Budget)->Result<()>{
    if coverage!=1.{
        let alpha=element.get("opacity").map(number).transpose()?.unwrap_or(1.);
        if !(0. ..=1.).contains(&alpha){return Err("E_RANGE: original editable vector opacity".into());}
        if element.get("opacity").is_none(){b.reserve(128)?;}
        element["opacity"]=json!(alpha*coverage);
    }
    Ok(())
}

// A signed material role must resolve to one exact native layer. Within
// it, omit only named laws on the matching original editable geometry.
struct PaintKnockout{layer:usize,scope:Scope,drivers:BTreeSet<usize>}
fn resolve_paint_knockout(layers:&[Value],motions:&[Motion],rows:&[Value],region:&str,laws:&[Value],
    b:&mut Budget,c:&AtomicBool)->Result<PaintKnockout>{
    let same_law=|row:&Value,law:&Value| row["source"]==law["source"]&&
        row["driver"]==law["driver"]&&row["nativeLawDigest"]==law["nativeLawDigest"];
    for law in laws{
        let mut included=false;
        for (motion,row) in motions.iter().zip(rows){
            b.charge(64,c)?;
            if motion.effect==Effect::Pigment&&same_law(row,law){included=true;break;}
        }
        if !included{return Err("E_EVIDENCE: calibrated source K06 pigment law is not active".into());}
    }
    let mut resolved=None;
    let role_work=u64::try_from(region.len())?.checked_mul(3).and_then(|n|n.checked_add(6))
        .ok_or("E_LIMIT: exact pigment material role comparison work")?;
    for (layer_index,layer) in layers.iter().enumerate(){
        b.charge(role_work,c)?;
        let entire=layer["id"]==region||layer["role"]==region;
        let mut scope=BTreeSet::new();
        for (curve,part) in curves(layer){
            b.charge(role_work,c)?;
            if (entire||painted_feature(part,region))&&inks(part,curve.region).next().is_some(){
                b.reserve(64)?;
                scope.insert(curve);
            }
        }
        if scope.is_empty(){continue;}
        let scope_bytes=(scope.len()as u64).checked_mul(64).ok_or("E_LIMIT: exact retained pigment scope")?;
        let scope=Scope::Curves(scope);
        let mut drivers=BTreeSet::new();
        for (motion,row) in motions.iter().zip(rows){
            b.charge(1,c)?;
            if motion.layer!=layer_index||motion.effect!=Effect::Pigment{continue;}
            if !motion.scope.overlaps(&scope,b,c)?{continue;}
            let mut matching=false;
            for law in laws{
                b.charge(64,c)?;
                if same_law(row,law){matching=true;break;}
            }
            if matching{b.reserve(64)?;drivers.insert(motion.index);}
        }
        if drivers.is_empty(){drop(scope);b.release(scope_bytes);continue;}
        if resolved.is_some(){return Err("E_EVIDENCE: calibrated vector material resolves to more than one active painted layer".into());}
        resolved=Some(PaintKnockout{layer:layer_index,scope,drivers});
    }
    resolved.ok_or_else(||"E_EVIDENCE: calibrated vector material has no bound source K06 pigment on actual editable geometry".into())
}
#[derive(Clone,Copy)]
struct OwnedFill{layer:usize,key:CurveKey}
#[derive(Clone,Copy,PartialEq,Eq)]
enum FillTag{Visible,Intrinsic,Geometry}
#[derive(Clone,Copy)]
enum PaintMode<'a>{Full,None,Without(&'a PaintKnockout),Tag(OwnedFill,FillTag)}

// White marks only the chosen fill; black marks every other contributor,
// including its stroke. Keep the actual alpha, antialiasing, layer order,
// group opacity and geometry. All artistic blends currently admitted by
// neutral_view::paint_layer have source-over alpha, so use source-over for
// the artificial colors. The tag is geometric visibility, not an RGB
// share under multiply/screen/etc.; the real render and targeted pigment
// counterfactual still run with their authored artistic blends.
fn tag_fill(scene:&mut Value,owner:OwnedFill,kind:FillTag,b:&mut Budget,c:&AtomicBool)->Result<()>{
    fn tag(node:&mut Value,owner:Option<CurveKey>,kind:FillTag,root:bool,
        b:&mut Budget,c:&AtomicBool)->Result<()>{
        if kind==FillTag::Geometry&&(root||owner.is_some()){
            // Geometry-only auxiliary pass. Never used as original
            // radiometric evidence or as the measured visibility weight.
            b.reserve(64)?;
            node["opacity"]=json!(1.);
        }
        match node["blend"].as_str(){
            None|Some("normal")=>{},
            // tiny-skia 0.11.4 pipeline highp uses source-over alpha for
            // these exact color operations, including multiply and screen.
            Some("multiply"|"screen"|"overlay"|"darken"|"lighten"|"difference")=>{
                b.reserve(64)?;
                node["blend"]=json!("normal");
            }
            _=>return Err("E_UNIDENTIFIED: no matching alpha law for authored vector blend".into()),
        }
        for (region,field) in [(true,"regions"),(false,"paths")]{
            for (index,part) in node[field].as_array_mut().into_iter().flatten().enumerate(){
                b.charge(32,c)?;
                let white=owner==Some(CurveKey{region,index});
                if white&&kind==FillTag::Geometry{
                    b.reserve(64)?;
                    part["opacity"]=json!(1.);
                }
                let keys=inks(part,region).collect::<Vec<_>>();
                for key in keys{
                    let color=&mut part[key];
                    let ink=crate::neutral_view::illustration_paint_color(color)?;
                    let selected=white&&matches!(key,"fill"|"color");
                    let level=if selected{1.}else{0.};
                    let alpha=match kind{
                        FillTag::Visible=>f64::from(ink.alpha()),
                        FillTag::Intrinsic if selected=>f64::from(ink.alpha()),
                        FillTag::Geometry if selected=>1.,
                        _=>0.,
                    };
                    b.reserve(128)?;
                    *color=json!([level,level,level,alpha]);
                }
            }
        }
        if let Some(children)=node["layers"].as_array_mut(){
            for child in children{b.charge(4,c)?;tag(child,None,kind,false,b,c)?;}
        }
        Ok(())
    }
    // Move the graph aside to tag top-level and each child exactly once.
    let mut children=std::mem::take(&mut scene["layers"]);
    tag(scene,None,kind,true,b,c)?;
    if let Some(layers)=children.as_array_mut(){
        for (index,layer) in layers.iter_mut().enumerate(){
            b.charge(4,c)?;
            tag(layer,(index==owner.layer).then_some(owner.key),kind,false,b,c)?;
        }
    }
    scene["layers"]=children;
    if let Some(background)=scene.get_mut("background"){
        let ink=crate::neutral_view::illustration_paint_color(background)?;
        b.reserve(128)?;
        let alpha=if kind==FillTag::Visible{f64::from(ink.alpha())}else{0.};
        *background=json!([0.,0.,0.,alpha]);
    }
    Ok(())
}
fn materialize(source:&Value,actions:&[Action],motions:&[Motion],frame:usize,selection:Option<&BTreeSet<usize>>,
    max_shift:f64,paint:PaintMode<'_>,b:&mut Budget,c:&AtomicBool)->Result<image::RgbaImage>{
    let source_bytes=crate::native_program::value_bytes(source,b.max_bytes,0)?;
    b.reserve(source_bytes.checked_mul(2).ok_or("E_LIMIT: editable frame scratch")?)?;
    b.charge(source_bytes.div_ceil(16),c)?;
    let mut value=source.clone();
    b.reserve((actions.len()as u64+motions.len()as u64).checked_mul(192).ok_or("E_LIMIT: vector channel groups")?)?;
    let mut layers=BTreeMap::<usize,(Option<&Action>,Vec<&Motion>)>::new();
    for action in actions{b.charge(1,c)?;layers.entry(action.layer).or_default().0=Some(action);}
    for motion in motions{b.charge(1,c)?;layers.entry(motion.layer).or_default().1.push(motion);}
    for (index,(action,drivers)) in layers{
        let layer_index=index;
        b.charge(drivers.len()as u64+1,c)?;
        let alpha=|opacity:f64,m:&Motion<'_>|if m.effect==Effect::Opacity{opacity*m.samples[frame][0]}else{opacity};
        let layer_opacity=drivers.iter().filter(|m|m.scope.is_layer()).fold(Affine::authored(action,frame).opacity,|v,m|alpha(v,m));
        let layer=&mut value["layers"][index];
        multiply_opacity(layer,layer_opacity,b)?;
        let shared_scratch=(drivers.len()as u64).checked_mul(32).ok_or("E_LIMIT: checked vector part incidence scratch")?;
        b.reserve(shared_scratch)?;
        let mut universal=Vec::new();universal.try_reserve_exact(drivers.len())?;
        universal.extend(drivers.iter().copied().filter(|m|m.scope.is_layer()));
        let whole=GeometryFrame::compose(action,&universal,frame,max_shift,b,c)?;
        let mut matched=Vec::new();matched.try_reserve_exact(drivers.len())?;
        for field in ["regions","paths"]{if let Some(parts)=layer.get_mut(field){
            for(index,part)in parts.as_array_mut().ok_or("E_TYPE: animated vector elements")?.iter_mut().enumerate(){
                let key=CurveKey{region:field=="regions",index};
                matched.clear();
                let mut local_opacity=1.;
                let mut local_geometry=false;
                for &motion in &drivers{
                    let lookup=match &motion.scope{Scope::Layer=>1,Scope::Curves(keys)=>u64::from(keys.len().max(1).ilog2())+1};
                    b.charge(lookup,c)?;
                    if !motion.scope.contains(key){continue;}
                    matched.push(motion);
                    if !motion.scope.is_layer(){
                        local_opacity=alpha(local_opacity,motion);
                        local_geometry|=motion.effect==Effect::Displacement;
                    }
                }
                multiply_opacity(part,local_opacity,b)?;
                if !matches!(paint,PaintMode::None|PaintMode::Tag(..))&&matched.iter().any(|m|m.effect==Effect::Pigment){
                    let omitted=match paint{
                        PaintMode::Without(target) if target.layer==layer_index&&target.scope.contains(key)=>Some(&target.drivers),
                        _=>None,
                    };
                    paint_frame(part,key.region,&matched,omitted,frame,b,c)?;
                }
                if local_geometry{
                    let actual=GeometryFrame::compose(action,&matched,frame,max_shift,b,c)?;
                    actual.apply(part,key.region,max_shift,b,c)?;
                    actual.release(b);
                }else{whole.apply(part,key.region,max_shift,b,c)?;}
            }
        }}
        whole.release(b);
        drop(universal);drop(matched);b.release(shared_scratch);
    }
    if let PaintMode::Tag(owner,kind)=paint{tag_fill(&mut value,owner,kind,b,c)?;}
    if let Some(scope)=selection {
        let layers=std::mem::take(&mut value["layers"]).as_array_mut().map(std::mem::take)
            .ok_or("E_INVARIANT: exact editable source layer partition")?;
        value["layers"]=Value::Array(layers.into_iter().enumerate().filter_map(|(at,layer)|
            scope.contains(&at).then_some(layer)).collect());
        value["background"]=json!([0,0,0,0]);
        value["regions"]=json!([]);
        value["paths"]=json!([]);
    }
    let allowance=b.max_work.saturating_sub(b.work);b.charge(allowance,c)?;
    let mut observed=0;
    let pixels=crate::neutral_view::rasterize_illustration_observed(&value,None,
        &|_,_,_|Err("E_PERMISSION: vector animation cannot read raster resources".into()),
        c,b.max_bytes.saturating_sub(b.live_bytes),allowance,&mut observed);
    b.settle_admitted_work(allowance,observed)?;
    let (pixels,peak)=pixels?; b.reserve(peak)?;
    Ok(pixels)
}

fn render(source:&Value,actions:&[Action],motions:&[Motion],frame:usize,selection:Option<&BTreeSet<usize>>,
    max_shift:f64,b:&mut Budget,c:&AtomicBool)->Result<image::RgbaImage>{
    let image=b.with_live_scope(|b|materialize(source,actions,motions,frame,selection,max_shift,PaintMode::Full,b,c))?;
    b.reserve((image.as_raw().capacity()as u64).checked_add(128).ok_or("E_LIMIT: retained vector sample")?)?;
    Ok(image)
}

// Neutral projection outputs floor(255 * premultiplied / alpha).
// At byte precision an opacity in 1..=255 makes that map injective,
// so applying ceil to the inverse recovers the actual compositor byte.
fn visible_tag_weight(px:[u8;4])->u16{
    (u16::from(px[0])*u16::from(px[3])).div_ceil(255)
}

fn observe_rest_fill(source:&Value,layers:&[Value],actions:&[Action],motions:&[Motion],target:&PaintKnockout,
    rest:[usize;2],out:[usize;2],frame:usize,max_shift:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if source.get("transform").is_some(){
        return Err("E_UNIDENTIFIED: source-canvas rest witness needs untransformed native root".into());
    }
    let Scope::Curves(curves)=&target.scope else{return Err("E_INVARIANT: resolved vector fill scope".into());};
    let original=&layers[target.layer];
    let mut matched=None;
    let [rx,ry]=rest;
    let [x,y]=out;
    b.reserve((motions.len()as u64).checked_mul(8).ok_or("E_LIMIT: vector point driver references")?)?;
    let mut local=Vec::new();local.try_reserve_exact(motions.len())?;
    for &key in curves{
        b.charge(motions.len()as u64+1,c)?;
        let part=&original[if key.region{"regions"}else{"paths"}][key.index];
        if !inks(part,key.region).any(|ink|matches!(ink,"fill"|"color")){continue;}
        local.clear();
        local.extend(motions.iter().filter(|m|m.layer==target.layer&&m.scope.contains(key)));
        if !local.iter().any(|m|target.drivers.contains(&m.index)){continue;}
        let derived=b.with_live_scope(|b|->Result<Option<Value>>{
            let action=actions.iter().find(|action|action.layer==target.layer);
            let map=GeometryFrame::compose(action,&local,frame,max_shift,b,c)?;
            let projected=map.project_point([rx as f64+0.5,ry as f64+0.5],b,c)?;
            map.release(b);
            // Do not publish a point at a sample boundary where the
            // represented geometric rounding could change cell ownership.
            let inside=|v:f64,cell:usize|{
                let eps=16.*f64::from(f32::EPSILON)*v.abs().max(1.);
                v>cell as f64+eps&&v<(cell+1)as f64-eps
            };
            if !inside(projected[0],x)||!inside(projected[1],y){return Ok(None);}
            let owner=OwnedFill{layer:target.layer,key};
            let rest_tag=|kind:FillTag,b:&mut Budget|->Result<u16>{
                b.with_live_scope(|b|{
                    let image=materialize(source,&[],&[],0,None,max_shift,PaintMode::Tag(owner,kind),b,c)?;
                    Ok(visible_tag_weight(image.get_pixel(u32::try_from(rx)?,u32::try_from(ry)?).0))
                })
            };
            let rest_weight=rest_tag(FillTag::Visible,b)?;
            if rest_weight==0{return Ok(None);}
            // The original opaque case already proves maximal weight. For
            // translucent marks, compare measured bytes with an independent
            // isolation pass that preserves all authored fill/element/group
            // alpha. Separately prove complete geometric pixel support;
            // otherwise matching tiny edge contributions could pass.
            let (intrinsic,interior)=if rest_weight==255{(None,None)}else{
                let intrinsic=rest_tag(FillTag::Intrinsic,b)?;
                if intrinsic!=rest_weight{return Ok(None);}
                let interior=rest_tag(FillTag::Geometry,b)?;
                if interior!=255{return Ok(None);}
                (Some(intrinsic),Some(interior))
            };
            let coverage=b.with_live_scope(|b|{
                let image=materialize(source,actions,motions,frame,None,max_shift,PaintMode::Tag(owner,FillTag::Visible),b,c)?;
                Ok(visible_tag_weight(image.get_pixel(u32::try_from(x)?,u32::try_from(y)?).0))
            })?;
            if coverage==0{return Ok(None);}
            Ok(Some(json!({"schema":"asterion.native-vector-rest-fill-projection/1",
                "sourceFill":{"layer":original["id"],"collection":if key.region{"regions"}else{"paths"},"index":key.index},
                "restPixel":rest,"projectedCenterPx":projected,"targetPixel":out,
                "observedSourceFillWeightByte":coverage,"restFillFullyObserved":true,
                "restFillSupport":{"visibleOriginalWeightByte":rest_weight,
                    "isolatedIntrinsicWeightByte":intrinsic,"auxiliaryGeometricInteriorByte":interior}})))
        })?;
        if let Some(result)=derived{
            if matched.is_some(){return Err("E_UNIDENTIFIED: no unique original vector fill for this material point".into());}
            b.reserve(1024)?;
            matched=Some(result);
        }
    }
    matched.ok_or_else(||"E_EVIDENCE: original vector fill has no independently observed rest-to-target coverage".into())
}

fn verify_unaffected(source:&Value,old:&[Action],current:&[Action],motions:&[Motion],edited:&BTreeSet<usize>,
    frame:usize,observed:&image::RgbaImage,reference:&str,max_shift:f64,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    // Reopen the saved laws on the exact same original. Independently observe
    // paint support by masking out all other source vector paths before
    // compositing. Old and new silhouettes separately retain antialiasing.
    let previous=render(source,old,motions,frame,None,max_shift,b,c)?;
    let left=render(source,old,motions,frame,Some(edited),max_shift,b,c)?;
    let right=render(source,current,motions,frame,Some(edited),max_shift,b,c)?;
    let mut sha=Sha256::new();let mut unselected=0;
    for (index,bytes) in previous.as_raw().chunks(16*1024).enumerate(){
        b.charge((bytes.len()as u64).checked_mul(4).ok_or("E_LIMIT: vector protected observation work")?,c)?;
        sha.update(bytes);
        let start=index*16*1024;let limit=start+bytes.len();
        for (((a,z),u),v) in bytes.chunks_exact(4)
            .zip(observed.as_raw()[start..limit].chunks_exact(4))
            .zip(left.as_raw()[start..limit].chunks_exact(4))
            .zip(right.as_raw()[start..limit].chunks_exact(4)){
            if u[3]==0&&v[3]==0{
                if a!=z{return Err("E_INTEGRITY: vector revision changed native pixels outside the selected old/new paint support".into());}
                unselected+=1;
            }
        }
    }
    if format!("{:x}",sha.finalize())!=reference{return Err("E_INTEGRITY: exact old vector laws no longer reproduce the saved frame".into());}
    Ok(unselected)
}

pub(crate) fn run(program:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let source=&input["source"];
    let maximum_frames=usize_value(&program["frames"])?;
    let frame_sampling=program["frameSampling"]==true;
    let (frames,selected)=if frame_sampling{
        let count=usize_value(&input["frameCount"])?;
        if !(4..=maximum_frames).contains(&count){return Err("E_LIMIT: actual chosen staged vector frame count".into());}
        let frame=usize_value(&input["frame"])?;
        if frame>count{return Err("E_RANGE: vector frame outside exact 0-through-terminal clock".into());}
        (count,Some(frame))
    }else{(maximum_frames,None)};
    let w=usize_value(&source["width"])?;let h=usize_value(&source["height"])?;
    let maximum_pixels=usize_value(&program["maximumPixels"])?;
    let max_shift=number(&program["maximumDisplacement"])?;
    let parts=source["parts"].as_array().ok_or("E_TYPE: independent E01 parts roster")?;
    let layers=source["layers"].as_array().filter(|x|!x.is_empty()&&x.len()<=10_000).ok_or("E_TYPE: editable E01 vector layers")?;
    if frames<2||w==0||h==0||max_shift<=0.||w.checked_mul(h).is_none_or(|area|area>maximum_pixels)
        ||source["nativeConstruction"]["schema"]!="asterion.analytic-drawing-state/1"||!parts.is_empty(){
        return Err("E_SCOPE: independently authored E01 vector construction at the selected E04 canvas extent".into());
    }
    static_vector(source,0,b,c)?;
    b.reserve((layers.len() as u64).checked_mul(128).ok_or("E_LIMIT: editable layer index")?)?;
    let mut ids=BTreeSet::new();
    for layer in layers{
        b.charge(1,c)?;
        let id=layer["id"].as_str().filter(|id|!id.is_empty()).ok_or("E_TYPE: editable E01 layer identity")?;
        if !ids.insert(id){return Err("E_IDENTITY: duplicate editable E01 layer".into());}
    }
    let max_actions=usize_value(&program["maximumActions"])?;
    let motions=clip_motion(&input["motion"],layers,frames,max_actions,max_shift,b,c)?;
    let steps=input["actions"].as_array().filter(|a|a.len()<=max_actions&&(!a.is_empty()||!motions.is_empty()))
        .ok_or("E_LIMIT: vector action or compatible clipped Motion population")?;
    let prior=if input["previous"].is_null(){None}else{
        Some(input["previous"]["timeline"].as_array().filter(|rows|rows.len()<=max_actions)
            .ok_or("E_LIMIT: exact saved vector action population")?)
    };
    b.reserve((steps.len() as u64+prior.map_or(0,|p|p.len()as u64)).checked_mul(4096).ok_or("E_LIMIT: vector action memory")?)?;
    let parse=|rows:&[Value], previous:bool, b:&mut Budget|->Result<BTreeMap<usize,(Action,Value)>>{
    let mut output=BTreeMap::new();
    for row in rows{
        b.charge(1,c)?;
        let index=if let Some(id)=row["layer"].as_str(){
            {
                b.charge(layers.len() as u64,c)?;
                layers.iter().position(|layer|layer["id"]==id).ok_or("E_REFERENT: editable vector layer identity")?
            }
        }else{usize_value(&row["layer"])?.checked_sub(1).ok_or("E_REFERENT: first editable layer is 1")?};
        let layer=layers.get(index).ok_or("E_REFERENT: editable vector layer index")?;
        if layer["independentPlanar"]!=true||layer.get("transform").is_some_and(|x|!x.is_null())
            ||layer["layers"].as_array().is_some_and(|x|!x.is_empty())||output.contains_key(&index){
            return Err("E_SCOPE: one authored law per independent untransformed editable E01 layer".into());}
        let start=usize_value(&row["start"])?;let reach=usize_value(&row["reach"])?;
        let release=usize_value(&row["release"])?;let end=usize_value(&row["end"])?;
        let target=pose(&row["target"],max_shift,frames)?;let terminal=pose(&row["terminal"],max_shift,frames)?;
        if !(start<reach&&reach<=release&&release<end&&end<=frames)||target==REST&&terminal==REST{
            return Err("E_SCOPE: ordered nonempty authored reach, release and return interval".into());
        }
        let pivot=if let Some(value)=row.get(if previous {"pivotPx"} else {"pivot"}){pair(value)?}else if target.angle==0.&&terminal.angle==0.{[0.,0.]}else
        if !layer["motionAnchors"].is_null(){
            // Reuse the same actual signed editable coordinate as the weighted
            // K06 chart; typed attachment and inferred start may not diverge.
            chart_influence(layer,&Scope::Layer,&json!([[0.,0.],[1.,1.]]),b,c)?.origin
        }else{
            let anchor=["regions","paths"].into_iter().flat_map(|field|layer[field].as_array().into_iter().flatten())
                .find_map(|part|part["commands"].as_array().and_then(|rows|rows.first())
                    .filter(|command|command["op"]=="move").map(|command|&command["point"]))
                .ok_or("E_REFERENT: native move anchor is needed for an unqualified vector rotation")?;
            pair(anchor)?
        };
        let action=Action{layer:index,pivot,start,reach,release,end,target,terminal};
        let normalized=json!({"layer":layer["id"],"sourceOrder":index,"pivotPx":pivot,"start":start,"reach":reach,
            "release":release,"end":end,"target":row["target"],"terminal":row["terminal"],
            "interpolation":"cubic-ease-value-and-zero-knot-derivative","transform":"rigid-in-original-canvas-px"});
        if previous&&normalized!=*row{return Err("E_STALE: saved editable vector action law changed".into());}
        output.insert(index,(action,normalized));
    }Ok(output)};
    let proposed=parse(steps,false,b)?;
    if prior.is_some()&&proposed.is_empty(){return Err("E_SCOPE: a saved vector revision requires an actual selected layer change".into());}
    let edited=proposed.keys().copied().collect::<BTreeSet<_>>();
    let mut combined=if let Some(rows)=prior{parse(rows,true,b)?}else{BTreeMap::new()};
    if prior.is_some() && proposed.iter().all(|(layer,(_,next))|
        combined.get(layer).is_some_and(|(_,old)|old==next)){
        return Err("E_SCOPE: the selected editable vector laws are already unchanged".into());
    }
    let old=combined.values().map(|(action,_)|*action).collect::<Vec<_>>();
    combined.extend(proposed);
    if combined.len()>max_actions{return Err("E_LIMIT: combined editable vector actions".into());}
    let (actions,timeline):(Vec<_>,Vec<_>)=combined.into_values().unzip();
    if motions.len().checked_add(actions.len()).is_none_or(|n|n>max_actions){
        return Err("E_LIMIT: aggregate clipped and authored vector law incidence".into());}
    for field in &motions{
        b.charge(motions.len()as u64+actions.len()as u64,c)?;
        if field.composable||field.effect==Effect::Pigment{continue;}
        // Two exclusive laws may run on independent actual curves in a
        // packed source layer. Exclusive layer-level actions remain shared.
        let mut overlap=false;
        for other in &motions{
            if !std::ptr::eq(field,other)&&other.layer==field.layer&&other.effect==field.effect
                &&field.scope.overlaps(&other.scope,b,c)?{overlap=true;break;}
        }
        overlap|=actions.iter().chain(old.iter()).any(|a|a.layer==field.layer&&match field.effect{
            Effect::Opacity=>a.target.opacity!=1.||a.terminal.opacity!=1.,
            Effect::ObservedHinge=>a.target.angle!=0.||a.terminal.angle!=0.,
            Effect::Displacement=>(a.target.x,a.target.y,a.target.angle)!=(0.,0.,0.)||
                (a.terminal.x,a.terminal.y,a.terminal.angle)!=(0.,0.,0.),
            Effect::Pigment=>false,
        });
        if overlap{return Err("E_CONFLICT: an exclusive clipped vector law overlaps another authored or clipped law".into());}
    }
    let continuous_paint=if program["continuousPaint"]==true{
        interval::observe(layers,&input["motion"],&actions,&motions,frames,selected,max_shift,b,c)?
    }else{Value::Null};
    let old_render=&input["previous"]["render"];
    // A durable continuation authenticates and indexes the complete saved
    // digest roster once. Its frame invocation carries exactly one witness;
    // a non-streaming revision still needs the complete prior raster roster.
    let prior_sample=if prior.is_none(){None}else{
        if old_render["digestCodec"]!="raw-straight-rgba8-row-major-sha256"{
            return Err("E_STALE: exact saved vector raster digest codec required".into());
        }
        if old_render.get("frame").is_some()||old_render.get("rawDigest").is_some(){
            let frame=usize_value(&old_render["frame"])?;
            if selected!=Some(frame) || old_render.get("nativeRasterDigests").is_some() ||
                old_render.get("terminalRasterDigest").is_some(){
                return Err("E_STALE: saved vector witness must bind exactly the selected durable frame".into());
            }
            Some(old_render["rawDigest"].as_str().filter(|v|v.len()==64 &&
                v.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))
                .ok_or("E_STALE: a selected old vector frame requires an exact SHA-256")?)
        }else{
            if old_render["nativeRasterDigests"].as_array().is_none_or(|rows|rows.len()!=frames)||
                !old_render["terminalRasterDigest"].is_string(){
                return Err("E_STALE: complete saved vector renderer observations required".into());
            }
            None
        }
    };
    let area=w.checked_mul(h).ok_or("E_LIMIT: vector frame area")?;
    let bytes_per_frame=area.checked_mul(4).ok_or("E_LIMIT: exact observed vector RGBA bytes")?;
    let mut paint_addresses=BTreeMap::<usize,BTreeMap<Option<&str>,BTreeMap<usize,Option<[usize;2]>>>>::new();
    let mut knockouts=BTreeMap::<&str,(&[Value],PaintKnockout)>::new();
    let mut paint_count=0usize;
    if !input["paintObservation"].is_null(){
        let addresses=input["paintObservation"].as_array().filter(|rows|rows.len()<=128)
            .ok_or("E_EVIDENCE: bounded independently calibrated native vector pixels")?;
        if !addresses.is_empty()&&!motions.iter().any(|m|m.effect==Effect::Pigment){
            return Err("E_SCOPE: vector paint observation must observe actual clipped pigment".into());
        }
        b.reserve((addresses.len()as u64).checked_mul(384).ok_or("E_LIMIT: original vector paint address roster")?)?;
        for address in addresses{
            b.charge(128,c)?;
            let frame=usize_value(&address["frame"])?;let pixel=usize_value(&address["pixelIndex"])?;
            if frame>=frames||pixel>=area{
                return Err("E_EVIDENCE: actual emitted vector paint address".into());
            }
            let region=match(address.get("materialRegion"),address.get("pigmentDrivers")){
                (None,None)=>None, // Diagnostic only; never certifies a signed target.
                (Some(material),Some(drivers))=>{
                    let region=material.as_str().filter(|v|!v.is_empty()&&v.len()<=256)
                        .ok_or("E_EVIDENCE: exact signed vector material region")?;
                    let laws=drivers.as_array().filter(|v|!v.is_empty()&&v.len()<=64)
                        .ok_or("E_LIMIT: bounded signed vector pigment law roster")?;
                    let law_bytes=crate::native_program::value_bytes(drivers,b.max_bytes,0)?;
                    b.charge(law_bytes.div_ceil(8),c)?;
                    if laws.iter().any(|law| !law["source"].is_object()||!law["driver"].is_string()
                        ||law["nativeLawDigest"].as_str().is_none_or(|v|v.len()!=64||
                            !v.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))){
                        return Err("E_EVIDENCE: exact signed source, driver and pigment law digest".into());
                    }
                    if let Some((existing,_))=knockouts.get(region){
                        if *existing!=laws.as_slice(){
                            return Err("E_EVIDENCE: inconsistent signed law roster for one vector material".into());
                        }
                    }else if selected.is_none_or(|current|current==frame){
                        // Resolve only the material scopes rendered in this
                        // selected frame; other scopes are checked at their phase.
                        let rows=input["motion"].as_array().ok_or("E_EVIDENCE: exact clipped vector motion rows")?;
                        let target=resolve_paint_knockout(layers,&motions,rows,region,laws,b,c)?;
                        knockouts.insert(region,(laws,target));
                    }
                    Some(region)
                }
                _=>return Err("E_EVIDENCE: targeted vector pigment needs its material and law roster".into()),
            };
            let rest=address.get("restPixel").map(|value|->Result<_>{
                let row=value.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: exact calibrated vector rest texel")?;
                let result=[usize_value(&row[0])?,usize_value(&row[1])?];
                if region.is_none()||result[0]>=w||result[1]>=h{
                    return Err("E_BINDING: exact calibrated vector material and canvas extent".into());
                }
                Ok(result)
            }).transpose()?;
            if paint_addresses.entry(frame).or_default().entry(region).or_default().insert(pixel,rest).is_some(){
                return Err("E_EVIDENCE: distinct actual emitted vector paint addresses within each signed target".into());
            }
            paint_count+=1;
        }
    }
    let paint_sample=|frame:usize,image:&image::RgbaImage,b:&mut Budget|->Result<Vec<Value>>{
        let Some(targets)=paint_addresses.get(&frame) else{return Ok(Vec::new());};
        let count=targets.values().map(BTreeMap::len).sum::<usize>();
        b.reserve((count as u64).checked_mul(3072).ok_or("E_LIMIT: retained vector paint samples")?)?;
        let mut rows=Vec::new();rows.try_reserve_exact(count)?;
        for (&region,pixels) in targets{
            b.with_live_scope(|b|{
                let target=region.map(|region|knockouts.get(region)
                    .map(|pair|&pair.1).ok_or("E_INVARIANT: resolved calibrated pigment target")).transpose()?;
                let mode=target.map_or(PaintMode::None,PaintMode::Without);
                let alternative=materialize(source,&actions,&motions,frame,None,max_shift,mode,b,c)?;
                for (&pixel,&rest) in pixels{
                    b.charge(32,c)?;
                    let(x,y)=(u32::try_from(pixel%w)?,u32::try_from(pixel/w)?);
                    let actual=image.get_pixel(x,y).0;
                    let without=alternative.get_pixel(x,y).0;
                    rows.push(if let Some(region)=region{
                        let projection=if let (Some(rest),Some(target))=(rest,target){
                            observe_rest_fill(source,layers,&actions,&motions,target,rest,
                                [pixel%w,pixel/w],frame,max_shift,b,c)?
                        }else{Value::Null};
                        json!({"frame":frame,"pixelIndex":pixel,"rgba":actual,
                            "materialRegion":region,"withoutTargetPigmentRgba":without,"restFillProjection":projection})
                    }else{json!({"frame":frame,"pixelIndex":pixel,"rgba":actual,"withoutClippedPigmentRgba":without})});
                }
                Ok(())
            })?;
        }
        Ok(rows)
    };
    let motion_closed=motions.iter().all(|motion|motion.closed);
    let authored_closed=actions.iter().all(|a|a.terminal==REST);
    let piecewise=motions.iter().filter(|motion|!motion.influence.knots.is_empty()).count();
    let pigment=motions.iter().filter(|motion|motion.effect==Effect::Pigment).count();
    let observed_hinges=motions.iter().filter(|motion|motion.effect==Effect::ObservedHinge).count();
    let settle_prior=|k:usize,hash:&str,image:&image::RgbaImage,b:&mut Budget|->Result<(bool,usize)>{
        if prior.is_none(){return Ok((false,0));}
        b.charge((actions.len() as u64).checked_mul(old.len()as u64+1).ok_or("E_LIMIT: exact unchanged schedule inspection")?,c)?;
        let expected=if k==frames{&old_render["terminalRasterDigest"]}else{&old_render["nativeRasterDigests"][k]};
        let expected=prior_sample.or_else(||expected.as_str()).ok_or("E_STALE: missing saved frame digest")?;
        if immutable_or_selected(k,&old,&actions,&edited){
            if expected!=hash{return Err("E_INTEGRITY: selective vector revision changed unaffected native pixels".into());}
            Ok((true,area))
        }else{
            let count=verify_unaffected(source,&old,&actions,&motions,&edited,k,image,expected,max_shift,b,c)?;
            Ok((false,count))
        }
    };
    let digest=|image:&image::RgbaImage,b:&mut Budget|->Result<String>{
        if image.as_raw().len()!=bytes_per_frame{return Err("E_INTEGRITY: actual vector renderer extent".into());}
        let mut sha=Sha256::new();
        for bytes in image.as_raw().chunks(16*1024){b.charge(bytes.len()as u64,c)?;sha.update(bytes);}
        Ok(format!("{:x}",sha.finalize()))
    };
    if let Some(frame)=selected{
        // Never allocate the complete time tensor, not even at the terminal
        // observation: independently rerender frame zero first, drop its
        // pixels, then render only the requested frame under the same laws.
        let start=if frame==frames{Some(b.with_live_scope(|b|{
            let image=render(source,&actions,&motions,0,None,max_shift,b,c)?;
            digest(&image,b)
        })?)}else{None};
        let (image,hash,protected,paint_observation)=b.with_live_scope(|b|{
            let image=render(source,&actions,&motions,frame,None,max_shift,b,c)?;
            let hash=digest(&image,b)?;
            let protected=settle_prior(frame,&hash,&image,b)?;
            let paint=paint_sample(frame,&image,b)?;
            Ok((image,hash,protected,paint))
        })?;
        let closed=start.as_ref().map(|digest|digest==&hash&&authored_closed&&motion_closed);
        let terminal=(frame==frames).then_some(hash.as_str());
        // Byte schema transports this one raster as compact native bytes;
        // debit its transient JSON Value representation before assembly.
        let bytes=(bytes_per_frame as u64).checked_mul(std::mem::size_of::<Value>()as u64+1)
            .and_then(|bytes|bytes.checked_add(8192)).ok_or("E_LIMIT: selected vector byte projection")?;
        b.reserve(bytes.checked_add((paint_observation.len()as u64).checked_mul(3072)
            .ok_or("E_LIMIT: selected native paint samples")?).ok_or("E_LIMIT: selected frame and paint residency")?)?;
        b.charge(bytes_per_frame as u64,c)?;
        let rgba=Value::Array(image.into_raw().into_iter().map(|byte|Value::from(u64::from(byte))).collect());
        let mut out=json!({"media":{"width":w,"height":h},"timeline":timeline,
            "observation":{"frame":frame,"frameCount":frames,"width":w,"height":h,"rawDigest":hash,"rasterDigest":hash,
                "digestCodec":"raw-straight-rgba8-row-major-sha256","startRasterDigest":start,"terminalRasterDigest":terminal,
                "closed":closed,"endpointIsObservationOnly":frame==frames,"terminalFrameEmitted":false,
                "exactAuthoredSeam":authored_closed,"exactClippedValueAndDerivativeSeam":motion_closed,
                "continuousPaint":continuous_paint,
                "actualK06ClippedFields":motions.len(),"nativePiecewiseWeightLaws":piecewise,
                "nativeVectorPigmentLaws":pigment,"observedOriginalVectorHinges":observed_hinges,"paintSamples":paint_observation,
                "revisionRetainedOtherLayerLaws":prior.is_some(),"unchangedClockSampleExactlyRechecked":protected.0,
                "protectedPixelSamplesExactlyRechecked":protected.1}});
        let mut plane=serde_json::Map::new();plane.insert("nativeBytes".into(),rgba);
        out["media"]["frames"]=Value::Array(vec![Value::Object(plane)]);
        return Ok(out);
    }
    let samples=bytes_per_frame.checked_mul(frames).ok_or("E_LIMIT: vector animation tensor")?;
    b.reserve((samples as u64).checked_mul(64).ok_or("E_LIMIT: retained vector samples")?)?;
    let mut media=vec![Value::Null;samples];
    b.reserve((frames as u64+1).checked_mul(256).ok_or("E_LIMIT: vector frame receipts")?)?;
    let mut hashes=Vec::<String>::new();let mut protected_frames=0;let mut protected_pixels=0_u64;
    let mut paint_observations=Vec::new();
    b.reserve((paint_count as u64).checked_mul(3072).ok_or("E_LIMIT: native paint cohort receipt residency")?)?;
    for k in 0..=frames{
        let observed=b.with_live_scope(|b|{
            let image=render(source,&actions,&motions,k,None,max_shift,b,c)?;
            let nbytes=image.as_raw().len();
            if nbytes!=area*4{return Err("E_INTEGRITY: actual vector renderer extent".into());}
            let mut sha=Sha256::new();
            for (block_i,block) in image.as_raw().chunks(16*1024).enumerate(){
                b.charge((block.len() as u64).checked_mul(2).ok_or("E_LIMIT: raster observation work")?,c)?;
                sha.update(block);
                if k<frames{for (offset,px) in block.chunks_exact(4).enumerate(){
                    let i=block_i*4096+offset;
                    for channel in 0..4{media[(channel*frames+k)*area+i]=json!(f64::from(px[channel])/127.5-1.);}
                }}
            }
            let hash=format!("{:x}",sha.finalize());
            let protected=settle_prior(k,&hash,&image,b)?;
            let paint=paint_sample(k,&image,b)?;
            Ok((hash,protected.0,protected.1,paint))
        })?;
        paint_observations.extend(observed.3);
        if observed.1{protected_frames+=1;}
        protected_pixels=protected_pixels.checked_add(observed.2 as u64).ok_or("E_LIMIT: verified protected pixels")?;
        hashes.push(observed.0);
    }
    let terminal=hashes.pop().ok_or("E_INVARIANT: vector terminal observation")?;
    let closed=hashes[0]==terminal&&authored_closed&&motion_closed;
    b.charge(samples as u64,c)?;
    let media=Value::Array(media);
    let mut result=json!({"media":{"shape":[1,4,frames,h,w]},"timeline":timeline,
        "observation":{"closed":closed,"nativeRasterDigests":hashes,"terminalRasterDigest":terminal,
            "scope":"same-native-vector-renderer-actual-start-and-terminal-pixels; independent export decode pending","width":w,"height":h,
            "digestCodec":"raw-straight-rgba8-row-major-sha256","terminalFrameEmitted":false,
            "continuousPaint":continuous_paint,
            "actualK06ClippedFields":motions.len(),"exactClippedValueAndDerivativeSeam":motion_closed,
            "nativePiecewiseWeightLaws":piecewise,"nativeVectorPigmentLaws":pigment,"observedOriginalVectorHinges":observed_hinges,
            "paintSamples":paint_observations,"revisionRetainedOtherLayerLaws":prior.is_some(),"unchangedClockSamplesExactlyRechecked":protected_frames,
            "protectedPixelSamplesExactlyRechecked":protected_pixels}});
    result["media"]["values"]=media;Ok(result)
}

#[cfg(test)]
mod future {
    use super::*;

    fn vector_fixture() -> (Value, Value) {
        let shape=|id:&str,x:i32,paint:&str|json!({"id":id,"independentPlanar":true,"regions":[{
            "commands":[{"op":"move","point":[x,3]},{"op":"line","point":[x+5,3]},
                {"op":"cubic","control1":[x+5,4],"control2":[x+5,7],"point":[x+5,8]},
                {"op":"line","point":[x,8]},{"op":"close"}],"fill":paint,"closed":true}],"paths":[]});
        let source=json!({"width":24,"height":16,"background":"#000000","parts":[],
            "nativeConstruction":{"schema":"asterion.analytic-drawing-state/1"},
            "layers":[shape("moving-ink",1,"#f00000"),shape("retained-ink",15,"#00f000")]});
        let program=json!({"frames":4,"maximumPixels":384,"maximumActions":2,"maximumDisplacement":20.});
        (source,program)
    }

    #[test]
    fn newly_entering_vector_paint_reaches_native_samples_and_unselected_original_stays_identical() -> Result<()> {
        let (source,program)=vector_fixture();
        let u=json!({"source":source,"actions":[{"layer":"moving-ink","start":0,"reach":1,"release":2,"end":4,
            "target":{"offset":{"x":8,"y":0},"angle":0,"opacity":1},"terminal":{"offset":{"x":0,"y":0},"angle":0,"opacity":1}}]});
        let mut budget=Budget::new(16<<20,16<<20);
        let image=run(&program,&u,&mut budget,&AtomicBool::new(false))?;
        let values=image["media"]["values"].as_array().ok_or("rendered native samples")?;
        let pixel=|channel:usize,frame:usize,x:usize,y:usize|values[(channel*4+frame)*24*16+y*24+x].as_f64().unwrap_or(f64::NAN);
        assert_eq!(image["media"]["shape"],json!([1,4,4,16,24]));
        assert!(pixel(0,0,2,5)>0.8&&pixel(0,1,2,5)< -0.9);
        assert!(pixel(0,1,10,5)>0.8&&pixel(0,0,10,5)< -0.9);
        assert!(pixel(1,0,16,5)>0.8);
        for k in 1..4{assert_eq!(pixel(1,k,16,5),pixel(1,0,16,5));}
        assert_eq!(image["timeline"][0]["layer"],"moving-ink");
        assert_eq!(image["observation"]["closed"],true);
        assert_eq!(image["observation"]["terminalRasterDigest"],image["observation"]["nativeRasterDigests"][0]);
        assert_eq!(u["source"]["layers"][0]["regions"][0]["commands"][2]["control2"],json!([6,7]));
        Ok(())
    }

    #[test]
    fn clipped_weighted_vector_field_moves_the_distal_curve_and_keeps_the_exact_attachment() -> Result<()> {
        let (mut source,program)=vector_fixture();
        source["layers"][0]["motionAnchors"]=json!({
            "attachment":{"command":0,"coordinate":"point"},
            "distal":{"command":1,"coordinate":"point"}});
        let field=json!({"layer":"moving-ink","effect":"displacement","composition":"additive",
            "weightKnots":[[0.,0.],[1.,1.]],"periodChoice":{"valid":true},
            "samples":[{"value":[0.,0.],"derivative":[4.,0.]},{"value":[5.,0.],"derivative":[0.,0.]},
                {"value":[0.,0.],"derivative":[-4.,0.]},{"value":[-1.,0.],"derivative":[0.,0.]},
                {"value":[0.,0.],"derivative":[4.,0.]}]});
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(16<<20,16<<20);
        let input_fields=json!([field]);
        let motions=clip_motion(&input_fields,source["layers"].as_array().ok_or("source layers")?,4,2,20.,&mut budget,&cancel)?;
        let mut matrix=Affine::authored(None,1);matrix.overlay(&motions[0],1,0.5);
        assert_eq!(matrix.point([1.,3.]),[1.,3.]);
        assert_eq!(matrix.point([6.,3.]),[11.,3.]);
        let output=run(&program,&json!({"source":source,"motion":[field],"actions":[]}),&mut budget,&cancel)?;
        assert_eq!(output["observation"]["actualK06ClippedFields"],1);
        assert_eq!(output["observation"]["closed"],true);
        assert_ne!(output["observation"]["nativeRasterDigests"][0],output["observation"]["nativeRasterDigests"][1]);
        Ok(())
    }

    #[test]
    fn compatible_signed_vector_pigment_and_displacement_reopen_as_actual_editable_source_playback()->Result<()>{
        use image::ImageEncoder;
        let (mut source,mut program)=vector_fixture();
        source["layers"][0]["regions"][0]["feature"]=json!("target-ink");
        source["layers"][0]["paths"]=json!([{"role":"other-stroke","strokeColor":"#ffffff","width":2.,
            "commands":[{"op":"move","point":[2,13]},{"op":"line","point":[6,13]}]}]);
        source["layers"][0]["regions"][0]["fill"]=json!("#800000");
        program["maximumActions"]=json!(4);
        let pigment=|role:&str,amount:f64|json!({"layer":"moving-ink","targetRole":role,"effect":"pigment",
            "composition":"additive","units":"srgb-unit","appearanceOperator":"add","appearanceBoundary":"reject",
            "weightKnots":null,"periodChoice":{"valid":true},
            "samples":[{"value":[0.,0.,0.],"derivative":[0.,0.,0.]},
                {"value":[0.,amount,0.],"derivative":[0.,0.,0.]},{"value":[0.,amount,0.],"derivative":[0.,0.,0.]},
                {"value":[0.,0.,0.],"derivative":[0.,0.,0.]},{"value":[0.,0.,0.],"derivative":[0.,0.,0.]}]});
        let displace=json!({"layer":"moving-ink","effect":"displacement","composition":"additive","periodChoice":{"valid":true},
            "samples":[{"value":[0.,0.],"derivative":[0.,0.]},{"value":[4.,0.],"derivative":[0.,0.]},
                {"value":[4.,0.],"derivative":[0.,0.]},{"value":[0.,0.],"derivative":[0.,0.]},{"value":[0.,0.],"derivative":[0.,0.]}]});
        let cancel=AtomicBool::new(false);
        let input=json!({"source":source,"motion":[pigment("target-ink",0.25),pigment("target-ink",0.25),displace],
            "paintObservation":[{"frame":0,"pixelIndex":122},{"frame":1,"pixelIndex":128}],"actions":[]});
        let output=run(&program,&input,&mut Budget::new(16<<20,16<<20),&cancel)?;
        let mut cohort=input.clone();
        cohort["paintObservation"]=json!([{"frame":0,"pixelIndex":122},{"frame":0,"pixelIndex":123},
            {"frame":1,"pixelIndex":128},{"frame":1,"pixelIndex":129}]);
        let observed=run(&program,&cohort,&mut Budget::new(16<<20,16<<20),&cancel)?;
        let rows=observed["observation"]["paintSamples"].as_array().unwrap();
        assert_eq!(rows.len(),4);assert_eq!(rows[2],output["observation"]["paintSamples"][1]);
        let mut selected=program.clone();selected["frameSampling"]=json!(true);
        cohort["frameCount"]=json!(4);cohort["frame"]=json!(1);
        let partial=run(&selected,&cohort,&mut Budget::new(16<<20,16<<20),&cancel)?;
        assert_eq!(partial["observation"]["paintSamples"],json!(rows[2..]));
        cohort["paintObservation"][3]=cohort["paintObservation"][2].clone();
        assert!(run(&selected,&cohort,&mut Budget::new(16<<20,16<<20),&cancel).is_err());
        assert_eq!(output["observation"]["nativeVectorPigmentLaws"],2);
        assert_eq!(output["observation"]["paintSamples"][1]["rgba"],json!([128,128,0,255]));
        assert_eq!(output["observation"]["paintSamples"][1]["withoutClippedPigmentRgba"],json!([128,0,0,255]));

        let mut signed=input.clone();
        let authority=json!({"namespace":"motion-authority","revision":"exact-law"});
        for (index,driver) in ["pigment-one","pigment-two"].iter().enumerate(){
            signed["motion"][index]["source"]=authority.clone();
            signed["motion"][index]["driver"]=json!(driver);
            signed["motion"][index]["nativeLawDigest"]=json!((if index==0{"a"}else{"d"}).repeat(64));
        }
        signed["paintObservation"]=json!([{"frame":1,"pixelIndex":128,"materialRegion":"target-ink",
            "pigmentDrivers":[{"source":authority,"driver":"pigment-one","nativeLawDigest":"a".repeat(64)}]}]);
        let targeted=run(&program,&signed,&mut Budget::new(16<<20,16<<20),&cancel)?;
        let sample=&targeted["observation"]["paintSamples"][0];
        assert_eq!(sample["rgba"],json!([128,128,0,255]));
        assert_eq!(sample["withoutTargetPigmentRgba"],json!([128,64,0,255]));
        assert_eq!(sample["materialRegion"],json!("target-ink"));
        assert!(sample.get("actualRestPixel").is_none());
        let mut layered=signed.clone();
        layered["paintObservation"][0]["restPixel"]=json!([4,5]);
        layered["source"]["layers"][1]["regions"][0]=json!({
            "points":[[8.75,3.],[11.,3.],[11.,8.],[8.75,8.]],
            "fill":"#4060e0","closed":true});
        let observed=run(&program,&layered,&mut Budget::new(16<<20,16<<20),&cancel)?;
        let projection=&observed["observation"]["paintSamples"][0]["restFillProjection"];
        assert_eq!(projection["sourceFill"],json!({"layer":"moving-ink","collection":"regions","index":0}));
        assert_eq!(projection["restPixel"],json!([4,5]));
        assert_eq!(projection["projectedCenterPx"],json!([8.5,5.5]));
        assert_eq!(projection["targetPixel"],json!([8,5]));
        let weight=projection["observedSourceFillWeightByte"].as_u64().unwrap();
        assert!(weight>0&&weight<255);
        let normal=&observed["observation"]["paintSamples"][0];
        let mut distinct_authored_color=false;
        for blend in ["multiply","screen","overlay","darken","lighten","difference"]{
            layered["source"]["layers"][1]["blend"]=json!(blend);
            let mixed=run(&program,&layered,&mut Budget::new(16<<20,16<<20),&cancel)?;
            let sample=&mixed["observation"]["paintSamples"][0];
            assert_eq!(sample["restFillProjection"],*projection);
            assert_ne!(sample["rgba"],sample["withoutTargetPigmentRgba"]);
            distinct_authored_color|=sample["rgba"]!=normal["rgba"];
        }
        assert!(distinct_authored_color);
        layered["source"]["layers"][1]["blend"]=json!("normal");
        layered["paintObservation"][0]["restPixel"]=json!([3,5]);
        assert!(run(&program,&layered,&mut Budget::new(16<<20,16<<20),&cancel).is_err());
        layered["paintObservation"][0]["restPixel"]=json!([4,5]);
        layered["source"]["layers"][1]["regions"][0]["points"]=json!([[8.,3.],[11.,3.],[11.,8.],[8.,8.]]);
        assert!(run(&program,&layered,&mut Budget::new(16<<20,16<<20),&cancel).is_err());

        let mut translucent=signed.clone();
        translucent["paintObservation"][0]["restPixel"]=json!([4,5]);
        translucent["source"]["layers"][0]["opacity"]=json!(0.75);
        translucent["source"]["layers"][0]["regions"][0]["fill"]=json!("#80000080");
        translucent["source"]["layers"][0]["regions"][0]["opacity"]=json!(0.5);
        let reopened_support=run(&program,&translucent,&mut Budget::new(16<<20,16<<20),&cancel)?;
        let projection=&reopened_support["observation"]["paintSamples"][0]["restFillProjection"];
        let support=&projection["restFillSupport"];
        let visible=support["visibleOriginalWeightByte"].as_u64().unwrap();
        assert!(visible>0&&visible<128);
        assert_eq!(support["isolatedIntrinsicWeightByte"],json!(visible));
        assert_eq!(support["auxiliaryGeometricInteriorByte"],json!(255));
        assert_eq!(projection["observedSourceFillWeightByte"],json!(visible));

        let mut occluded_rest=translucent.clone();
        occluded_rest["source"]["layers"][1]["regions"][0]=json!({
            "points":[[4.,3.],[6.,3.],[6.,8.],[4.,8.]],
            "fill":"#ffffff","opacity":0.5,"closed":true});
        assert!(run(&program,&occluded_rest,&mut Budget::new(16<<20,16<<20),&cancel).is_err());
        translucent["source"]["layers"][0]["regions"][0]=json!({
            "feature":"target-ink","fill":"#80000080","opacity":0.5,
            "points":[[4.875,3.],[6.,3.],[6.,8.],[4.875,8.]],"closed":true});
        assert!(run(&program,&translucent,&mut Budget::new(16<<20,16<<20),&cancel).is_err());

        signed["paintObservation"][0]["materialRegion"]=json!("other-stroke");
        assert!(run(&program,&signed,&mut Budget::new(16<<20,16<<20),&cancel).is_err());
        assert_eq!(output["observation"]["closed"],true);
        let value=|ch:usize,t:usize,x:usize,y:usize|->u8{
            let v=output["media"]["values"][(ch*4+t)*24*16+y*24+x].as_f64().unwrap();
            ((v+1.)*127.5).round() as u8
        };
        let mut image=image::RgbaImage::new(24,16);
        for (x,y,pixel) in image.enumerate_pixels_mut(){*pixel=image::Rgba(std::array::from_fn(|ch|value(ch,1,x as usize,y as usize)));}
        let mut bytes=Vec::new();
        image::codecs::png::PngEncoder::new(&mut bytes).write_image(image.as_raw(),24,16,image::ExtendedColorType::Rgba8)?;
        let reopened=image::load_from_memory_with_format(&bytes,image::ImageFormat::Png)?.to_rgba8();
        assert_eq!(reopened.get_pixel(8,5).0,[128,128,0,255]);
        assert_eq!(reopened.get_pixel(16,5).0,[0,240,0,255]);
        assert_eq!(reopened.get_pixel(8,13).0,[255,255,255,255]);
        assert_eq!(input["source"]["layers"][0]["regions"][0]["fill"],"#800000");
        let mut conflict=input.clone();
        conflict["motion"][1]["composition"]=json!("exclusive");
        assert!(run(&program,&conflict,&mut Budget::new(16<<20,16<<20),&cancel).is_err());
        Ok(())
    }

    #[test]
    fn disjoint_motion_in_shared_vector_layer_preserves_unbound_paint_and_reopens_partial_opacity()->Result<()>{
        let (mut source,mut program)=vector_fixture();
        let rectangle=|id:&str,role:&str,x:i32,paint:&str|json!({"id":id,"feature":role,
            "commands":[{"op":"move","point":[x,3]},{"op":"line","point":[x+5,3]},
                {"op":"line","point":[x+5,8]},{"op":"line","point":[x,8]},{"op":"close"}],
            "fill":paint,"closed":true,"motionAnchors":{
                "attachment":{"command":0,"coordinate":"point"},"distal":{"command":1,"coordinate":"point"}}});
        // Put a different native curve first, with horizontal chart. The
        // selected red curve must not borrow this first curve as its anchor.
        source["background"]=json!([0,0,0,0]);
        source["layers"]=json!([{"id":"packed", "independentPlanar":true,
            "regions":[rectangle("retained","stationary",18,"#0000f0"),
                rectangle("owned-red","ribbon",1,"#f00000"),rectangle("owned-green","leaf",10,"#00f000")],"paths":[]}]);
        program["maximumActions"]=json!(4);
        let translation=|selector:&str,x:f64,y:f64,weights:Value|json!({"layer":"packed","targetRole":selector,
            "effect":"displacement","composition":"exclusive","weightKnots":weights,"periodChoice":{"valid":true},
            "samples":[{"value":[0.,0.],"derivative":[0.,0.]},{"value":[x,y],"derivative":[0.,0.]},
                {"value":[0.,0.],"derivative":[0.,0.]},{"value":[0.,0.],"derivative":[0.,0.]},{"value":[0.,0.],"derivative":[0.,0.]}]});
        let opacity=json!({"layer":"packed","targetRole":"owned-green","effect":"opacity","composition":"exclusive","periodChoice":{"valid":true},
            "samples":[{"value":[1.],"derivative":[0.]},{"value":[0.5],"derivative":[0.]},
                {"value":[1.],"derivative":[0.]},{"value":[1.],"derivative":[0.]},{"value":[1.],"derivative":[0.]}]});
        let red=translation("ribbon",4.,0.,json!([[0.,0.],[0.5,0.25],[1.,1.]]));
        let green=translation("owned-green",0.,3.,Value::Null);
        let mut input=json!({"source":source,"motion":[red,green,opacity],"actions":[]});
        let cancel=AtomicBool::new(false);
        let observe=|p:&Value,u:&Value|run(p,u,&mut Budget::new(32<<20,32<<20),&cancel);
        let full=observe(&program,&input)?;
        let samples=full["media"]["values"].as_array().ok_or("actual vector tensor")?;
        let pixel=|frame:usize,x:usize,y:usize|std::array::from_fn::<u8,4,_>(|ch|{
            ((samples[(ch*4+frame)*384+y*24+x].as_f64().unwrap()+1.)*127.5).round() as u8
        });
        assert_eq!(pixel(0,7,5),[0,0,0,0]);
        assert_eq!(pixel(1,7,5),[240,0,0,255]); // Red extends using its own chart.
        assert_eq!(pixel(1,2,5),[240,0,0,255]); // Retains the attachment side.
        assert_eq!(pixel(0,12,9),[0,0,0,0]);
        let moving_leaf=pixel(1,12,9);
        assert!(moving_leaf[0]==0&&moving_leaf[1]>235&&(127..=128).contains(&moving_leaf[3]));
        assert_eq!(pixel(1,12,4),[0,0,0,0]); // No ghost at the initial position.
        assert_eq!(pixel(0,20,5),[0,0,240,255]);
        for frame in 1..4{for y in 0..16{for x in 16..24{assert_eq!(pixel(0,x,y),pixel(frame,x,y));}}}
        let mut staged=program.clone();staged["frameSampling"]=json!(true);
        input["frameCount"]=json!(4);input["frame"]=json!(1);
        let single=observe(&staged,&input)?;
        assert_eq!(single["observation"]["rawDigest"],full["observation"]["nativeRasterDigests"][1]);
        assert_eq!(full["observation"]["closed"],true);
        let mut bad=input.clone();bad["motion"][1]["targetRole"]=json!("owned-red");
        assert!(observe(&staged,&bad).expect_err("same material curve has exclusive overlapping fields").to_string().contains("exclusive"));
        bad=input.clone();bad["motion"][0]["targetRole"]=json!("unknown-curve");
        assert!(observe(&staged,&bad).expect_err("not arbitrary layer or feature").to_string().contains("actual signed editable curves"));
        bad=input.clone();bad["source"]["layers"][0]["regions"][1]["motionAnchors"]=Value::Null;
        bad["source"]["layers"][0]["motionAnchors"]=source["layers"][0]["regions"][0]["motionAnchors"].clone();
        assert!(observe(&staged,&bad).expect_err("cannot inherit wrong curve chart").to_string().contains("signed material anchors"));
        Ok(())
    }

    #[test]
    fn overlapping_nonparallel_material_charts_keep_all_real_bezier_pieces_and_no_folds()->Result<()>{
        let chart=|distal:usize|json!({"attachment":{"command":0,"coordinate":"point"},
            "distal":{"command":distal,"coordinate":"point"}});
        let curve=json!({"id":"crossing","feature":"second-axis","strokeColor":"#fff000",
            "motionAnchors":chart(2),"commands":[{"op":"move","point":[0.,0.]},
            {"op":"cubic","control1":[2.,0.],"control2":[6.,8.],"point":[8.,8.]},
            {"op":"move","point":[0.,8.]},{"op":"line","point":[8.,8.]}]});
        let layer=json!({"id":"material","independentPlanar":true,"motionAnchors":chart(1),
            "paths":[{"id":"first-chart","strokeColor":"#ff0022","commands":[{"op":"move","point":[0.,0.]},
                {"op":"line","point":[8.,0.]}]},curve]});
        let action=|target:&str,weights:Value,x:f64,y:f64|json!({"layer":"material","targetRole":target,
            "effect":"displacement","composition":"additive","weightKnots":weights,"periodChoice":{"valid":true},
            "samples":[{"value":[0.,0.],"derivative":[0.,0.]},{"value":[x,y],"derivative":[0.,0.]},
                {"value":[0.,0.],"derivative":[0.,0.]},{"value":[0.,0.],"derivative":[0.,0.]},{"value":[0.,0.],"derivative":[0.,0.]}]});
        let mut source=json!([action("material",json!([[0.,0.],[0.5,0.25],[1.,1.]]),0.,1.),
            action("second-axis",json!([[0.,0.],[0.84375,0.5],[1.,1.]]),1.,0.)]);
        let cancel=AtomicBool::new(false);let mut b=Budget::new(32<<20,32<<20);
        let layers=[layer];
        let laws=clip_motion(&source,&layers,4,2,20.,&mut b,&cancel)?;
        let frame=GeometryFrame::compose(None,&[&laws[0],&laws[1]],1,20.,&mut b,&cancel)?;
        assert!(matches!(&frame,GeometryFrame::Independent{..}));
        let mut moved=curve.clone();
        frame.apply(&mut moved,false,20.,&mut b,&cancel)?;
        let out=moved["commands"].as_array().ok_or("actual retargeted commands")?;
        assert_eq!(out.iter().filter(|v|v["op"]=="cubic").count(),3);
        for (command,predicted) in out[1..4].iter().zip([[4.+8./27.,4.25],[6.6875,7.41015625],[9.,9.]]){
            let found=pair(&command["point"])?;
            assert!((found[0]-predicted[0]).abs()<1e-12&&(found[1]-predicted[1]).abs()<1e-12);
        }
        assert_eq!(moved["strokeColor"],curve["strokeColor"]);
        frame.release(&mut b);drop(laws);
        source[1]["samples"][1]["value"][0]=json!(-9.);
        let folds=clip_motion(&source,&layers,4,2,20.,&mut b,&cancel)?;
        let error=match GeometryFrame::compose(None,&[&folds[0],&folds[1]],1,20.,&mut b,&cancel){
            Ok(_) => return Err("unadmitted derivative bound incorrectly produced a painted surface".into()),
            Err(e) => e,
        };
        assert!(error.to_string().contains("nonfolding bound"));
        Ok(())
    }

    #[test]
    fn production_vector_observes_whole_native_motion_clock_not_only_nonfolded_raster_frames()->Result<()>{
        let(mut source,mut program)=vector_fixture();
        source["layers"][0]["motionAnchors"]=json!({
            "attachment":{"command":0,"coordinate":"point"},
            "distal":{"command":1,"coordinate":"point"}});
        program["continuousPaint"]=json!(true);
        let times=[(0,1),(1,4),(1,2),(3,4),(1,1)];
        let rows: Vec<Value>=times.into_iter().map(|(n,d)|json!({
            "time":{"numerator":n,"denominator":d},"value":[0.,0.],"derivative":[0.,0.]})).collect();
        // Full period looks stationary at all five exact clock observations,
        // but the order-four harmonic turns over the original material chart
        // inside each emitted interval. No authored sample detects it.
        let law=|amplitude:f64|json!({
            "layer":"moving-ink","effect":"displacement","composition":"additive",
            "weightKnots":[[0.,0.],[1.,1.]],"periodChoice":{"valid":true},"samples":rows,
            "continuousDisplacement":{"basis":"harmonic","period":[1,1],"phase":0.,
                "offset":[-amplitude,0.],"harmonics":[{"order":4,"sin":[0.,0.],"cos":[amplitude,0.]}]}});
        let cancel=AtomicBool::new(false);
        let mut input=json!({"source":source,"motion":[law(4.)],"actions":[]});
        let error=run(&program,&input,&mut Budget::new(32<<20,32<<20),&cancel)
            .expect_err("physical paint cannot turn over between valid emitted images");
        assert!(error.to_string().contains("continuous editable paint nonfolding"));
        input["motion"][0]=law(1.);
        let full=run(&program,&input,&mut Budget::new(32<<20,32<<20),&cancel)?;
        let proof=&full["observation"]["continuousPaint"];
        assert_eq!(proof["startInterval"],0);
        assert_eq!(proof["endInterval"],4);
        assert_eq!(proof["scopedDisplacementCombinations"],1);
        program["frameSampling"]=json!(true);
        input["frameCount"]=json!(4);
        input["frame"]=json!(2);
        let stage=run(&program,&input,&mut Budget::new(32<<20,32<<20),&cancel)?;
        assert_eq!(stage["observation"]["continuousPaint"]["startInterval"],2);
        assert_eq!(stage["observation"]["continuousPaint"]["endInterval"],3);
        assert_eq!(stage["observation"]["rawDigest"],full["observation"]["nativeRasterDigests"][2]);
        input["motion"][0]["continuousDisplacement"]=Value::Null;
        assert!(run(&program,&input,&mut Budget::new(32<<20,32<<20),&cancel)
            .expect_err("a sampled track does not authenticate the law between images")
            .to_string().contains("exact retargeted paint law"));
        Ok(())
    }

    #[test]
    fn uniform_and_composed_vector_motion_respect_the_original_between_frame_displacement_grant()->Result<()>{
        let(source,mut program)=vector_fixture();
        program["continuousPaint"]=json!(true);
        let times=[(0,1),(1,4),(1,2),(3,4),(1,1)];
        let rows:Vec<Value>=times.into_iter().map(|(n,d)|json!({
            "time":{"numerator":n,"denominator":d},"value":[0.,0.],"derivative":[0.,0.]})).collect();
        let law=|amplitude:f64|json!({
            "layer":"moving-ink","effect":"displacement","composition":"additive",
            "periodChoice":{"valid":true},"samples":rows,
            "continuousDisplacement":{"basis":"harmonic","period":[1,1],"phase":0.,
                "offset":[-amplitude,0.],"harmonics":[{"order":4,"sin":[0.,0.],"cos":[amplitude,0.]}]}});
        let c=AtomicBool::new(false);
        let invoke=|p:&Value,v:&Value|run(p,v,&mut Budget::new(32<<20,32<<20),&c);
        let mut input=json!({"source":source,"motion":[law(11.)],"actions":[]});
        // All raster keys are zero, yet actual interior motion reaches 22
        // pixels under a 20 pixel grant. A rigid translation cannot fold,
        // but must still satisfy the admitted continuous displacement.
        assert!(invoke(&program,&input).unwrap_err().to_string().contains("composed displacement envelope"));
        input["motion"]=json!([law(6.),law(6.)]);
        assert!(invoke(&program,&input).unwrap_err().to_string().contains("composed displacement envelope"));
        input["motion"]=json!([law(4.),law(4.)]);
        let valid=invoke(&program,&input)?;
        assert_eq!(valid["observation"]["continuousPaint"]["uniformDisplacementIncluded"],true);
        assert_eq!(valid["observation"]["continuousPaint"]["continuousComposedDisplacementBound"],20.);
        assert_eq!(valid["observation"]["continuousPaint"]["scopedDisplacementCombinations"],1);
        program["frameSampling"]=json!(true);
        input["frameCount"]=json!(4);input["frame"]=json!(1);
        assert_eq!(invoke(&program,&input)?["observation"]["rawDigest"],valid["observation"]["nativeRasterDigests"][1]);
        input["motion"]=json!([law(11.)]);
        assert!(invoke(&program,&input).unwrap_err().to_string().contains("composed displacement envelope"));
        input["motion"][0]["continuousDisplacement"]=Value::Null;
        assert!(invoke(&program,&input).unwrap_err().to_string().contains("exact retargeted paint law"));
        Ok(())
    }

    #[test]
    fn continuous_original_opacity_and_composed_pigment_reject_hidden_invalid_phases()->Result<()>{
        let(mut source,mut program)=vector_fixture();
        program["continuousPaint"]=json!(true);
        source["layers"][0]["regions"][0]["feature"]=json!("owned-ink");
        source["layers"][0]["regions"][0]["fill"]=json!("#800000");
        let times=[(0,1),(1,4),(1,2),(3,4),(1,1)];
        let rows=|value:f64|times.into_iter().map(|(n,d)|json!({
            "time":{"numerator":n,"denominator":d},"value":[value],"derivative":[0.]})).collect::<Vec<_>>();
        let opacity=|amplitude:f64|json!({
            "layer":"moving-ink","effect":"opacity","composition":"exclusive",
            "periodChoice":{"valid":true},"samples":rows(0.5),
            "continuousAppearance":{"basis":"harmonic","period":[1,1],"phase":0.,
                "offset":[0.5-amplitude],"harmonics":[{"order":4,"sin":[0.],"cos":[amplitude]}]}});
        let pigment=|amplitude:f64,boundary:&str|json!({
            "layer":"moving-ink","targetRole":"owned-ink","effect":"pigment","composition":"additive",
            "units":"srgb-unit","appearanceOperator":"add","appearanceBoundary":boundary,
            "periodChoice":{"valid":true},"samples":rows(0.),
            "continuousAppearance":{"basis":"harmonic","period":[1,1],"phase":0.,
                "offset":[amplitude],"harmonics":[{"order":4,"sin":[0.],"cos":[-amplitude]}]}});
        let cancel=AtomicBool::new(false);
        let invoke=|p:&Value,v:&Value|run(p,v,&mut Budget::new(32<<20,32<<20),&cancel);
        let mut input=json!({"source":source,"actions":[],"motion":[opacity(0.4)]});
        assert!(invoke(&program,&input).unwrap_err().to_string().contains("continuous editable appearance domain"));
        input["motion"]=json!([opacity(0.2)]);
        assert!(invoke(&program,&input)?["observation"]["continuousPaint"]["continuousAppearance"]["opacitySlabs"].as_u64().unwrap_or(0)>0);
        // Each individual pigment add stays inside the actual ink domain;
        // together they exceed it only at unsampled phases.
        input["motion"]=json!([pigment(0.15,"reject"),pigment(0.15,"reject")]);
        assert!(invoke(&program,&input).unwrap_err().to_string().contains("continuous editable appearance domain"));
        input["motion"]=json!([pigment(0.1,"reject"),pigment(0.1,"reject")]);
        let valid=invoke(&program,&input)?;
        assert_eq!(valid["observation"]["continuousPaint"]["continuousAppearance"]["originalPigmentScopes"],1);
        assert!(valid["observation"]["continuousPaint"]["continuousAppearance"]["pigmentSlabs"].as_u64().unwrap_or(0)>0);
        input["motion"]=json!([pigment(0.3,"clamp"),pigment(0.3,"clamp")]);
        assert!(invoke(&program,&input).is_ok());
        program["frameSampling"]=json!(true);
        input["frameCount"]=json!(4);input["frame"]=json!(1);
        input["motion"]=json!([pigment(0.1,"reject"),pigment(0.1,"reject")]);
        assert_eq!(invoke(&program,&input)?["observation"]["rawDigest"],valid["observation"]["nativeRasterDigests"][1]);
        input["motion"][0]["continuousAppearance"]=Value::Null;
        assert!(invoke(&program,&input).is_err());
        Ok(())
    }

    #[test]
    fn actual_vector_analytic_derivatives_and_shared_clock_bind_disjoint_original_layers()->Result<()>{
        let(mut source,mut program)=vector_fixture();
        program["continuousPaint"]=json!(true);
        source["layers"][0]["regions"][0]["feature"]=json!("owned-ink");
        let times=[(0,1),(1,4),(1,2),(3,4),(1,1)];
        let rows:Vec<Value>=times.into_iter().zip([0.25,0.5,0.75,0.5,0.25])
            .zip([0.,1.,0.,-1.,0.]).map(|(((n,d),value),derivative)|json!({
                "time":{"numerator":n,"denominator":d},"value":[value],"derivative":[derivative]})).collect();
        let coverage=json!({"layer":"moving-ink","effect":"opacity","composition":"exclusive",
            "periodChoice":{"valid":true},"samples":rows,
            "continuousAppearance":{"basis":"periodic-cubic","period":[1,1],"phase":0.,
                "controls":[[0.25],[0.5],[0.75],[0.5]]}});
        let stationary=|layer:&str|json!({"layer":layer,"effect":"displacement","composition":"additive",
            "periodChoice":{"valid":true},"samples":times.into_iter().map(|(n,d)|json!({
                "time":{"numerator":n,"denominator":d},"value":[0.,0.],"derivative":[0.,0.]})).collect::<Vec<_>>(),
            "continuousDisplacement":{"basis":"harmonic","period":[1,1],"phase":0.,"offset":[0.,0.],"harmonics":[]}});
        let c=AtomicBool::new(false);
        let invoke=|p:&Value,v:&Value|run(p,v,&mut Budget::new(32<<20,32<<20),&c);
        let mut input=json!({"source":source,"actions":[],"motion":[coverage,stationary("retained-ink")]});
        let valid=invoke(&program,&input)?;
        assert_eq!(valid["observation"]["continuousPaint"]["exactAnalyticSampleDerivativeBinding"],true);
        assert_eq!(valid["observation"]["closed"],true);
        input["motion"][0]["samples"][0]["derivative"]=json!([0.5]);
        input["motion"][0]["samples"][4]["derivative"]=json!([0.5]);
        assert!(invoke(&program,&input).unwrap_err().to_string().contains("continuous law (derivative)"));
        input["motion"][0]["samples"][0]["derivative"]=json!([0.]);
        input["motion"][0]["samples"][4]["derivative"]=json!([0.]);
        input["motion"][1]["samples"][2]["time"]=json!({"numerator":3,"denominator":5});
        assert!(invoke(&program,&input).unwrap_err().to_string().contains("exact emitted paint clock"));
        program["frameSampling"]=json!(true);input["frameCount"]=json!(4);input["frame"]=json!(1);
        assert!(invoke(&program,&input).unwrap_err().to_string().contains("exact emitted paint clock"));
        Ok(())
    }

    #[test]
    fn original_finite_hinge_rotates_curves_around_verified_attachment_without_forcing_a_loop()->Result<()>{
        let (mut source,program)=vector_fixture();
        source["layers"][0]["motionAnchors"]=json!({"attachment":{"command":0,"coordinate":"point"},
            "distal":{"command":1,"coordinate":"point"}});
        let theta=std::f64::consts::FRAC_PI_2;
        let mut law=json!({"layer":"moving-ink","effect":"observed-hinge","composition":"exclusive","pivot":[1,3],
            "hingeCalibration":{"sha256":"d".repeat(64)},"periodChoice":{"valid":false},
            "samples":[{"value":[0.],"derivative":[theta]},{"value":[theta],"derivative":[0.]},
                {"value":[theta],"derivative":[-theta]},{"value":[0.],"derivative":[0.]},{"value":[0.],"derivative":[0.]}]});
        let c=AtomicBool::new(false);let mut b=Budget::new(16<<20,16<<20);
        let laws=json!([law]);
        let native=clip_motion(&laws,source["layers"].as_array().ok_or("editable layers")?,4,2,20.,&mut b,&c)?;
        let mut own=Affine::authored(None,1);own.overlay(&native[0],1,0.5);
        let pivot=own.point([1.,3.]);let endpoint=own.point([6.,3.]);
        assert!((pivot[0]-1.).abs()<1e-12&&(pivot[1]-3.).abs()<1e-12);
        assert!((endpoint[0]-1.).abs()<1e-12&&(endpoint[1]-8.).abs()<1e-12);
        let mut input=json!({"source":source,"motion":laws,"actions":[]});
        let output=run(&program,&input,&mut b,&c)?;
        assert_eq!(output["observation"]["observedOriginalVectorHinges"],1);
        assert_eq!(output["observation"]["closed"],false);
        assert_ne!(output["observation"]["nativeRasterDigests"][0],output["observation"]["nativeRasterDigests"][1]);
        law["pivot"]=json!([2,3]);input["motion"]=json!([law]);
        assert!(run(&program,&input,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn selective_edit_replays_signed_unaffected_frames_and_protects_pixels_outside_old_and_new_paths() -> Result<()> {
        let (source,program)=vector_fixture();
        let make=|id:&str,x:f64,y:f64|json!({"layer":id,"start":0,"reach":1,"release":2,"end":4,
            "target":{"offset":{"x":x,"y":y},"angle":0,"opacity":1},
            "terminal":{"offset":{"x":0,"y":0},"angle":0,"opacity":1}});
        let cancel=AtomicBool::new(false);
        let prior=run(&program,&json!({"source":source,"actions":[make("moving-ink",4.,0.),make("retained-ink",0.,2.)]}),
            &mut Budget::new(16<<20,16<<20),&cancel)?;
        let revised=run(&program,&json!({"source":source,"actions":[make("moving-ink",8.,0.)],
            "previous":{"timeline":prior["timeline"],"render":prior["observation"]}}),
            &mut Budget::new(16<<20,16<<20),&cancel)?;
        assert_eq!(revised["timeline"][1],prior["timeline"][1]);
        assert_ne!(revised["observation"]["nativeRasterDigests"][1],prior["observation"]["nativeRasterDigests"][1]);
        assert_eq!(revised["observation"]["unchangedClockSamplesExactlyRechecked"],2);
        assert!(revised["observation"]["protectedPixelSamplesExactlyRechecked"].as_u64().unwrap_or(0)>24*16*3);
        let mut poisoned=prior["observation"].clone();
        poisoned["nativeRasterDigests"][1]=json!("incompatible-old-pixels");
        assert!(run(&program,&json!({"source":source,"actions":[make("moving-ink",8.,0.)],
            "previous":{"timeline":prior["timeline"],"render":poisoned}}),
            &mut Budget::new(16<<20,16<<20),&cancel).expect_err("incorrect saved raster cannot be revised").to_string()
            .contains("no longer reproduce"));

        // The recoverable operator supplies a single authenticated prior raw
        // digest for each stage, not the complete prior raster roster.
        let mut staged=program.clone();
        staged["frameSampling"]=json!(true);
        staged["frames"]=json!(480);
        for frame in 0..=4 {
            let digest=if frame==4{&prior["observation"]["terminalRasterDigest"]}
                else{&prior["observation"]["nativeRasterDigests"][frame]};
            let expected=if frame==4{&revised["observation"]["terminalRasterDigest"]}
                else{&revised["observation"]["nativeRasterDigests"][frame]};
            let mut input=json!({"source":source,"actions":[make("moving-ink",8.,0.)],
                "frameCount":4,"frame":frame,"previous":{"timeline":prior["timeline"],"render":{
                    "digestCodec":"raw-straight-rgba8-row-major-sha256","frame":frame,"rawDigest":digest}}});
            let sample=run(&staged,&input,&mut Budget::new(16<<20,16<<20),&cancel)?;
            assert_eq!(sample["timeline"],revised["timeline"]);
            assert_eq!(&sample["observation"]["rawDigest"],expected);
            assert_eq!(sample["observation"]["revisionRetainedOtherLayerLaws"],true);
            assert!(sample["observation"]["protectedPixelSamplesExactlyRechecked"].as_u64().unwrap_or(0)>0);
            input["previous"]["render"]["frame"]=json!(frame+1);
            assert!(run(&staged,&input,&mut Budget::new(16<<20,16<<20),&cancel)
                .expect_err("the saved witness must bind the actual stage").to_string().contains("selected durable frame"));
            input["previous"]["render"]["frame"]=json!(frame);
            input["previous"]["render"]["rawDigest"]=json!("0".repeat(64));
            assert!(run(&staged,&input,&mut Budget::new(16<<20,16<<20),&cancel).is_err());
        }
        Ok(())
    }

    #[test]
    fn staged_vector_sampling_keeps_only_one_actual_rgba_raster_and_reopens_terminal_pair() -> Result<()> {
        let (source,mut program)=vector_fixture();
        let mut input=json!({"source":source,"actions":[{"layer":1,"start":0,"reach":1,"release":2,"end":4,
            "target":{"offset":{"x":8,"y":0},"angle":0,"opacity":1},"terminal":{"offset":{"x":0,"y":0},"angle":0,"opacity":1}}]});
        let cancel=AtomicBool::new(false);
        let full=run(&program,&input,&mut Budget::new(16<<20,16<<20),&cancel)?;
        program["frameSampling"]=json!(true);program["frames"]=json!(480);input["frameCount"]=json!(4);
        input["frame"]=json!(1);
        let observed=run(&program,&input,&mut Budget::new(16<<20,16<<20),&cancel)?;
        assert_eq!(observed["media"]["width"],24);
        assert_eq!(observed["media"]["height"],16);
        assert_eq!(observed["media"]["frames"].as_array().map(Vec::len),Some(1));
        assert_eq!(observed["media"]["frames"][0]["nativeBytes"].as_array().map(Vec::len),Some(24*16*4));
        assert_eq!(observed["observation"]["rawDigest"],full["observation"]["nativeRasterDigests"][1]);
        assert!(observed["observation"]["closed"].is_null());
        input["frame"]=json!(4);
        let terminal=run(&program,&input,&mut Budget::new(16<<20,16<<20),&cancel)?;
        assert_eq!(terminal["observation"]["rawDigest"],full["observation"]["terminalRasterDigest"]);
        assert_eq!(terminal["observation"]["startRasterDigest"],full["observation"]["nativeRasterDigests"][0]);
        assert_eq!(terminal["observation"]["closed"],true);
        assert_eq!(terminal["observation"]["endpointIsObservationOnly"],true);
        input["frame"]=json!(5);
        assert!(run(&program,&input,&mut Budget::new(16<<20,16<<20),&cancel).is_err());
        input["frame"]=json!(0);input["frameCount"]=json!(481);
        assert!(run(&program,&input,&mut Budget::new(16<<20,16<<20),&cancel).is_err());
        Ok(())
    }

    #[test]
    fn held_end_does_not_get_repeated_even_when_the_edited_layer_is_hidden() -> Result<()> {
        let (mut source,program)=vector_fixture();
        source["layers"][0]["visible"]=json!(false);
        let u=json!({"source":source,"actions":[{"layer":1,"start":0,"reach":1,"release":2,"end":4,
            "target":{"offset":{"x":8,"y":0},"angle":0,"opacity":1},"terminal":{"offset":{"x":8,"y":0},"angle":0,"opacity":1}}]});
        let image=run(&program,&u,&mut Budget::new(16<<20,16<<20),&AtomicBool::new(false))?;
        assert_eq!(image["observation"]["closed"],false);
        assert_eq!(image["observation"]["terminalRasterDigest"],image["observation"]["nativeRasterDigests"][0]);
        Ok(())
    }
}
