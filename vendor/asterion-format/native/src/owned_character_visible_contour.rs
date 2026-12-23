//! Independent lattice contour construction from actual visible raster
//! interfaces after a separate signed semantic correspondence. The native
//! prototype never enters geometry construction; hidden fronts remain open.
use crate::{owned_inference::Budget,Result};
use image::RgbaImage;
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
type Point=[i64;2];
type Edge=[Point;2];

#[derive(Clone,Copy)]
enum Interface{Interior,Visible(&'static str),Unknown(&'static str)}
struct Policy{max_edges:usize,max_paths:usize,min_edges:usize,min_alpha:u8,contrast_squared:f64}
impl Policy{
    fn read(value:&Value)->Result<Self>{
        let count=|key:&str|->Result<usize>{Ok(usize::try_from(value[key].as_u64().ok_or("E_TYPE: actual visible contour grant")?)?)};
        let contrast=value["minimumAdjacentLinearRgbContrast"].as_f64().filter(|v|v.is_finite()&&*v>0.&&*v<=3f64.sqrt())
            .ok_or("E_TYPE: bounded positive calibrated color contrast")?;
        let result=Self{max_edges:count("maximumBoundaryEdges")?,max_paths:count("maximumPaths")?,
            min_edges:count("minimumObservedPathEdges")?,min_alpha:u8::try_from(count("minimumOpaqueAlpha")?)?,contrast_squared:contrast*contrast};
        if value["schema"]!="asterion.character-visible-feature-contour-policy/1"||result.max_edges<4||result.max_paths==0
            ||result.max_paths>result.max_edges||result.min_edges==0||result.min_edges>result.max_edges||result.min_alpha==0{
            return Err("E_TYPE: actual signed Character contour procedure and bounded support".into());
        }
        Ok(result)
    }
}
fn srgb(n:u8)->f64{
    let n=f64::from(n)/255.;
    if n<=0.04045{n/12.92}else{((n+0.055)/1.055).powf(2.4)}
}
struct Raster<'a>{image:&'a RgbaImage,owners:&'a[usize],occlusion:Option<&'a[u8]>,width:i64,height:i64,policy:&'a Policy}
impl Raster<'_>{
    fn index(&self,[x,y]:Point)->Option<usize>{
        if x<0||y<0||x>=self.width||y>=self.height{return None;}
        usize::try_from(y*self.width+x).ok()
    }
    fn visible(&self,i:usize)->bool{self.occlusion.is_none_or(|v|v[i]==0)}
    fn shape(&self,region:usize,inside:Point,outside:Point)->Interface{
        let Some(i)=self.index(inside)else{return Interface::Unknown("unobserved-inside-pixel");};
        if !self.visible(i){return Interface::Unknown("unknown-hidden-interior-support");}
        let Some(j)=self.index(outside)else{return Interface::Unknown("outside-recorded-canvas");};
        if !self.visible(j){return Interface::Unknown("occluded-or-unknown-neighbor");}
        if self.owners[j]==region{return Interface::Interior;}
        let own=self.image.get_pixel(inside[0]as u32,inside[1]as u32).0;
        let other=self.image.get_pixel(outside[0]as u32,outside[1]as u32).0;
        if own[3]<self.policy.min_alpha{return Interface::Unknown("uncertain-inside-alpha");}
        if other[3]==0{return Interface::Visible("measured-opaque-to-transparent-pixel-interface");}
        if other[3]<self.policy.min_alpha{return Interface::Unknown("uncertain-adjacent-alpha");}
        let delta=(0..3).map(|k|(srgb(own[k])-srgb(other[k])).powi(2)).sum::<f64>();
        if delta>=self.policy.contrast_squared*(1.+64.*f64::EPSILON){
            return Interface::Visible("measured-calibrated-adjacent-color-interface");
        }
        Interface::Unknown("insufficient-independent-visible-contrast")
    }
    fn verify(&self,region:usize,edge:Edge,expected:&str)->Result<[Point;2]>{
        let [[x,y],[a,z]]=edge;
        // Reconstruct the owned and outside cell independently from the
        // emitted oriented lattice edge, not its generating pixel location.
        let (inside,outside)=match (a-x,z-y){
            (1,0)=>([x,y],[x,y-1]),(0,1)=>([x-1,y],[x,y]),
            (-1,0)=>([x-1,y-1],[x-1,y]),(0,-1)=>([x,y-1],[x-1,y-1]),
            _=>return Err("E_INTEGRITY: native visible contour step is not an actual source pixel interface".into()),
        };
        let i=self.index(inside).ok_or("E_INTEGRITY: actual visible interface interior")?;
        if self.owners[i]!=region||!matches!(self.shape(region,inside,outside),Interface::Visible(kind) if kind==expected){
            return Err("E_INTEGRITY: emitted contour edge disagrees with independently re-enumerated source coverage".into());
        }
        Ok([inside,outside])
    }
}
#[derive(Default)]
struct RegionEdges{
    visible:BTreeMap<Edge,&'static str>,frontier:BTreeMap<Point,BTreeSet<&'static str>>,
    unknown_edges:usize,
}
fn native_paths(region:usize,actual:&RegionEdges,raster:&Raster<'_>,paths_used:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Value>,usize,usize)>{
    let mut incoming=BTreeMap::<Point,usize>::new();let mut outgoing=BTreeMap::<Point,Vec<Edge>>::new();
    for &edge in actual.visible.keys(){
        b.charge(32,c)?;b.reserve(320)?;
        *incoming.entry(edge[1]).or_default()+=1;
        outgoing.entry(edge[0]).or_default().push(edge);
    }
    let unambiguous=|vertex:Point|incoming.get(&vertex)==Some(&1)&&outgoing.get(&vertex).is_some_and(|v|v.len()==1)
        &&!actual.frontier.contains_key(&vertex);
    let at_frontier=|v:Point|->Value{
        if let Some(reasons)=actual.frontier.get(&v){json!(reasons)}
        else{json!(["ambiguous-raster-junction-or-unsupported-interface"])}
    };
    let mut visited=BTreeSet::<Edge>::new();let mut output=Vec::new();
    let mut below_minimum=0usize;let mut independently_verified=0usize;
    let preferred=actual.visible.keys().copied().filter(|e|!unambiguous(e[0]));
    for start in preferred.chain(actual.visible.keys().copied()){
        if visited.contains(&start){continue;}
        let mut next=start;let mut chain=vec![start[0]];let mut closed=false;let mut witness=Vec::new();
        loop{
            b.charge(48,c)?;b.reserve(320)?;
            if !visited.insert(next){return Err("E_INTEGRITY: actual visible edges cannot be consumed twice".into());}
            let [from,to]=next;let method=actual.visible[&next];
            let checked=raster.verify(region,next,method)?;
            independently_verified+=1;
            witness.push(json!({"from":from,"to":to,"insideAndAdjacentPixels":checked,"method":method}));
            if to==start[0]&&unambiguous(to){closed=true;break;}
            chain.push(to);
            if !unambiguous(to){break;}
            next=outgoing[&to][0];
        }
        if witness.len()<raster.policy.min_edges{below_minimum+=witness.len();continue;}
        *paths_used=paths_used.checked_add(1).filter(|n|*n<=raster.policy.max_paths).ok_or("E_LIMIT: actual native observed feature path count")?;
        let ends=if closed{Value::Null}else{json!([at_frontier(chain[0]),at_frontier(*chain.last().ok_or("E_INTEGRITY: observed open contour endpoint")?)])};
        output.push(json!({"id":format!("observed-feature-contour-{}",*paths_used),"points":chain,"closed":closed,
            "stroke":"#ffffffff","strokeWidth":1.0,"scope":"observed native geometry; white overlay is diagnostic, not source appearance",
            "observedRasterInterfaces":witness,"openEndpointEvidence":ends,"derivedFromPrototype":false}));
    }
    if independently_verified!=actual.visible.len(){return Err("E_INTEGRITY: incomplete independent source replay of actual visible contour edges".into());}
    Ok((output,independently_verified,below_minimum))
}
pub(super) fn acquire(image:&RgbaImage,owners:&[usize],occlusion:Option<&[u8]>,assignments:&[Value],source:&Value,frame:&Value,
    policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Option<Value>>>{
    b.charge(0,c)?;
    let policy=Policy::read(policy)?;
    let count=u64::from(image.width()).checked_mul(u64::from(image.height())).ok_or("E_LIMIT: actual visible contour extent")?;
    if owners.len()!=usize::try_from(count)?||occlusion.is_some_and(|v|v.len()!=owners.len())||count==0{
        return Err("E_INTEGRITY: visible contour source pixels, ownership and occlusion must share an exact extent".into());
    }
    let raster=Raster{image,owners,occlusion,width:i64::from(image.width()),height:i64::from(image.height()),policy:&policy};
    let mut regions=Vec::new();
    b.reserve(u64::try_from(assignments.len())?.checked_mul(384).ok_or("E_LIMIT: observed feature contour matching workspace")?)?;
    for assignment in assignments{
        b.charge(8,c)?;
        regions.push((assignment["state"]=="candidate-registered-visible-feature"&&assignment["feature"].is_string()).then(RegionEdges::default));
    }
    let mut total=0usize;
    for (i,&region) in owners.iter().enumerate(){
        if i%256==0{b.charge(256,c)?;}
        if region==usize::MAX{continue;}
        let Some(boundary)=regions.get_mut(region).ok_or("E_INTEGRITY: unmapped actual source contour owner")?.as_mut()else{continue;};
        let x=i64::try_from(i%image.width()as usize)?;let y=i64::try_from(i/image.width()as usize)?;
        // Only confirmed visible source cells can originate feature paths.
        if !raster.visible(i){continue;}
        for (next,edge) in [
            ([x,y-1],[[x,y],[x+1,y]]),([x+1,y],[[x+1,y],[x+1,y+1]]),
            ([x,y+1],[[x+1,y+1],[x,y+1]]),([x-1,y],[[x,y+1],[x,y]])]{
            b.charge(32,c)?;
            let observed=raster.shape(region,[x,y],next);
            if matches!(observed,Interface::Interior){continue;}
            total=total.checked_add(1).filter(|n|*n<=policy.max_edges).ok_or("E_LIMIT: observed feature boundary and unavailable frontier ledger")?;
            b.reserve(416)?;
            match observed{
                Interface::Visible(kind)=>{
                    if boundary.visible.insert(edge,kind).is_some(){return Err("E_INTEGRITY: repeated actual observed pixel interface".into());}
                }
                Interface::Unknown(reason)=>{
                    boundary.unknown_edges+=1;
                    for vertex in edge{boundary.frontier.entry(vertex).or_default().insert(reason);}
                }
                Interface::Interior=>return Err("E_INVARIANT: underlying labeled pixel is not a contour".into()),
            }
        }
    }
    let mut paths_used=0usize;let mut out=Vec::new();
    for (region,slot) in regions.into_iter().enumerate(){
        let Some(edges)=slot else{out.push(None);continue;};
        let (paths,checked,discarded)=native_paths(region,&edges,&raster,&mut paths_used,b,c)?;
        let state=if paths.is_empty(){"unresolved-no-observed-contour"}else if edges.unknown_edges>0||discarded>0||paths.iter().any(|p|p["closed"]!=true){
            "partially-observed-editable-contour"
        }else{"observed-closed-raster-interface-candidate"};
        let representation=if paths.is_empty(){Value::Null}else{json!({"width":image.width(),"height":image.height(),"units":"px","frame":frame,"paths":paths})};
        out.push(Some(json!({"schema":"asterion.character-observed-feature-contour-candidate/1","state":state,
            "feature":assignments[region]["feature"],"localCandidate":assignments[region]["component"],"actualSourceSha256":source,"frame":frame,
            "independentlyRecheckedInterfaces":checked,"undeterminedFrontierInterfaces":edges.unknown_edges,"observedInterfacesBelowPathSupport":discarded,
            "precision":"measured native raster-cell interface; no exact subpixel or concealed anatomical point claim",
            "unobservedContour":null,"geometryOrigin":"original observed target pixels, not the semantic prototype",
            "representation":representation,"canonicalMutation":false})));
    }
    Ok(out)
}

#[cfg(test)]
mod tests{
    use super::*;
    fn scope()->Value{json!({"schema":"asterion.character-visible-feature-contour-policy/1","maximumBoundaryEdges":128,
        "maximumPaths":24,"minimumObservedPathEdges":2,"minimumOpaqueAlpha":240,"minimumAdjacentLinearRgbContrast":0.2})}
    fn raster()->(RgbaImage,Vec<usize>){
        let mut image=RgbaImage::new(8,8);let mut owners=vec![usize::MAX;64];
        for y in 2..6{for x in 2..6{
            image.put_pixel(x,y,image::Rgba([255,0,0,255]));
            owners[(y*8+x)as usize]=0;
        }}
        (image,owners)
    }
    fn matches()->Vec<Value>{vec![json!({"feature":"actual-existing-feature","component":"unseeded-source-region",
        "state":"candidate-registered-visible-feature"})]}
    #[test]
    fn actual_observed_cut_stays_open_across_occlusion_and_never_uses_prototype_shape(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let (image,owners)=raster();let mut occlusion=vec![0u8;64];
        for y in 1..7{for x in 4..7{occlusion[y*8+x]=255;}}
        let result=acquire(&image,&owners,Some(&occlusion),&matches(),&json!("independently-hashed-target"),&json!("actual-raster-frame"),&scope(),&mut b,&c).unwrap();
        let actual=result[0].as_ref().unwrap();
        assert_eq!(actual["state"],"partially-observed-editable-contour");
        assert_eq!(actual["independentlyRecheckedInterfaces"],8);
        assert_eq!(actual["undeterminedFrontierInterfaces"],4);
        assert!(actual["unobservedContour"].is_null());
        let paths=actual["representation"]["paths"].as_array().unwrap();
        assert_eq!(paths.len(),1);
        assert_eq!(paths[0]["closed"],false);
        assert!(paths[0]["openEndpointEvidence"].as_array().unwrap().iter().all(|v|v.as_array().unwrap().iter().any(|r|r=="occluded-or-unknown-neighbor")));
        assert!(paths[0]["observedRasterInterfaces"].as_array().unwrap().iter().all(|edge|
            edge["insideAndAdjacentPixels"].as_array().unwrap().iter().all(|p|p[0].as_i64().unwrap()<4)));
        let unavailable=|_:&str,_:usize,_:&AtomicBool|->Result<Vec<u8>>{Err("no external source needed".into())};
        let mut work=0u64;
        let (preview,_)=crate::neutral_view::rasterize_illustration_observed(&actual["representation"],Some([8,8]),
            &unavailable,&c,1<<22,1<<22,&mut work).unwrap();
        assert!(preview.pixels().any(|pixel|pixel.0[3]>0));
        let closed=acquire(&image,&owners,None,&matches(),&json!("observed-target"),&json!("same-frame"),&scope(),&mut b,&c).unwrap();
        let actual=closed[0].as_ref().unwrap();
        assert_eq!(actual["state"],"observed-closed-raster-interface-candidate");
        assert_eq!(actual["independentlyRecheckedInterfaces"],16);
        assert_eq!(actual["representation"]["paths"][0]["closed"],true);
    }
    #[test]
    fn an_identity_assignment_or_segmentation_id_is_not_permission_to_invent_a_missing_edge(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let (_,owners)=raster();
        let image=RgbaImage::from_pixel(8,8,image::Rgba([255,0,0,255]));
        let result=acquire(&image,&owners,None,&matches(),&json!("observed-target"),&json!("same-frame"),&scope(),&mut b,&c).unwrap();
        let actual=result[0].as_ref().unwrap();
        assert_eq!(actual["state"],"unresolved-no-observed-contour");
        assert!(actual["representation"].is_null());
        assert_eq!(actual["undeterminedFrontierInterfaces"],16);
        let unknown=vec![json!({"component":"maybe","state":"unresolved"})];
        assert!(acquire(&image,&owners,None,&unknown,&json!("observed-target"),&json!("same-frame"),&scope(),&mut b,&c).unwrap()[0].is_none());
    }
}
