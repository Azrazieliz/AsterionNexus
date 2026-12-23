//! Evidence-seeded visible regions; no canonical assignment or occluded fill.
use super::{count,finite,linear_rgb};
use crate::{owned_inference::Budget,Result};
use image::RgbaImage;
use serde_json::{json,Value};
use std::collections::{BTreeMap,VecDeque};
use std::sync::atomic::AtomicBool;

const UNKNOWN:usize=usize::MAX;

fn distance_squared(a:[f64;3],z:[f64;3])->f64{
    (0..3).map(|k|(a[k]-z[k]).powi(2)).sum()
}

pub(super) fn observe(image:&RgbaImage,seeds:&[&Value],root:&str,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let cutoff=finite(&policy["maximumLinearColorDistance"])?;
    let separation=finite(&policy["minimumLinearColorMargin"])?;
    let alpha=u8::try_from(count(policy,"minimumRegionAlpha")?)?;
    let max_spans=count(policy,"maximumSpans")?;
    if !(0.<cutoff&&cutoff<=3_f64.sqrt()&&0.<separation&&separation<=3_f64.sqrt()){
        return Err("E_RANGE: calibrated Character region appearance model".into());
    }
    if seeds.is_empty()||seeds.len()>count(policy,"maximumSeeds")?{return Err("E_LIMIT: actual named region seed scope".into());}
    let width=usize::try_from(image.width())?;let height=usize::try_from(image.height())?;
    let extent=width.checked_mul(height).ok_or("E_LIMIT: real source region pixel domain")?;
    // One label, one queue slot and one visited bit per actual pixel. The
    // worst-case queue is reserved before any propagation begins.
    let scratch=u64::try_from(extent)?.checked_mul(24).and_then(|v|v.checked_add(u64::try_from(seeds.len()).ok()?.checked_mul(320)?))
        .ok_or("E_LIMIT: source region model scratch")?;
    b.reserve(scratch)?;
    let mut retained=0u64;
    let result=(||->Result<Value>{
        let mut names=BTreeMap::<&str,usize>::new();
        let mut centers=Vec::new();centers.try_reserve_exact(seeds.len())?;
        let mut hints=Vec::new();hints.try_reserve_exact(seeds.len())?;
        for seed in seeds{
            b.charge(96,c)?;
            let id=seed["region"].as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_TYPE: actual named region seed")?;
            let coordinates=seed["pixel"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: registered actual region pixel")?;
            let x=u32::try_from(coordinates[0].as_u64().ok_or("E_TYPE: actual region seed x")?)?;
            let y=u32::try_from(coordinates[1].as_u64().ok_or("E_TYPE: actual region seed y")?)?;
            if x>=image.width()||y>=image.height(){return Err("E_RANGE: actual region seed outside source".into());}
            let rgba=image.get_pixel(x,y).0;
            if rgba[3]<alpha{return Err("E_EVIDENCE: actual region seed has insufficient visible coverage".into());}
            let next=names.len();let label=*names.entry(id).or_insert(next);
            let pixel=usize::try_from(y)?.checked_mul(width).and_then(|n|n.checked_add(usize::try_from(x).ok()?))
                .ok_or("E_LIMIT: regional seed index")?;
            centers.push((label,linear_rgb(rgba)));hints.push((label,pixel));
        }
        let mut labels=Vec::new();labels.try_reserve_exact(extent)?;
        let mut scores=vec![f64::INFINITY;names.len()];
        let distance_limit=cutoff*cutoff;
        for row in 0..height{
            b.charge(u64::try_from(width)?.checked_mul(u64::try_from(seeds.len())?.checked_mul(16).and_then(|n|n.checked_add(24))
                .ok_or("E_LIMIT: actual visible region classification rate")?).ok_or("E_LIMIT: actual visible region row work")?,c)?;
            for col in 0..width{
                let rgba=image.get_pixel(col as u32,row as u32).0;
                if rgba[3]<alpha{labels.push(UNKNOWN);continue;}
                let pixel=linear_rgb(rgba);
                scores.fill(f64::INFINITY);
                for (id,center) in &centers{scores[*id]=scores[*id].min(distance_squared(pixel,*center));}
                let mut best=(UNKNOWN,f64::INFINITY);let mut second=f64::INFINITY;
                for (id,&score) in scores.iter().enumerate(){
                    if score<best.1{second=best.1;best=(id,score);}else if score<second{second=score;}
                }
                labels.push(if best.1<=distance_limit&&(second.sqrt()-best.1.sqrt())>=separation{best.0}else{UNKNOWN});
            }
        }
        let mut connected=vec![false;extent];let mut queue=VecDeque::new();queue.try_reserve_exact(extent)?;
        for (id,pixel) in hints{
            if labels[pixel]==id&&!connected[pixel]{connected[pixel]=true;queue.push_back(pixel);}
        }
        while let Some(pixel)=queue.pop_front(){
            b.charge(12,c)?;
            let x=pixel%width;let y=pixel/width;
            let neighbours=[(x>0).then(||pixel-1),(x+1<width).then(||pixel+1),
                (y>0).then(||pixel-width),(y+1<height).then(||pixel+width)];
            for other in neighbours.into_iter().flatten(){
                if labels[other]==labels[pixel]&&!connected[other]{connected[other]=true;queue.push_back(other);}
            }
        }
        let mut spans=vec![Vec::<[usize;3]>::new();names.len()];let mut counts=vec![0usize;names.len()];let mut represented=0usize;
        for y in 0..height{
            b.charge(u64::try_from(width)?.checked_mul(3).ok_or("E_LIMIT: actual region span traversal")?,c)?;
            let mut x=0usize;
            while x<width{
                let index=y*width+x;
                if !connected[index]{x+=1;continue;}
                let id=labels[index];let left=x;x+=1;
                while x<width&&connected[y*width+x]&&labels[y*width+x]==id{x+=1;}
                represented=represented.checked_add(1).ok_or("E_LIMIT: actual region span count")?;
                if represented>max_spans{return Err("E_LIMIT: actual visible region result exceeds its span grant".into());}
                b.reserve(384)?;retained+=384;spans[id].push([y,left,x]);counts[id]+=x-left;
            }
        }
        let unmapped=extent-counts.iter().sum::<usize>();
        let regions=names.into_iter().map(|(name,id)|json!({"region":name,"visiblePixels":counts[id],"spans":spans[id],
            "state":if counts[id]>0{"source-connected-appearance-candidate"}else{"unresolved"}})).collect::<Vec<_>>();
        let output=u64::try_from(regions.len())?.checked_mul(768).and_then(|n|n.checked_add(2048)).ok_or("E_LIMIT: actual region result metadata")?;
        b.reserve(output)?;retained+=output;
        Ok(json!({"schema":"asterion.character-visible-regions/1","source":root,"extent":[width,height],
            "encoding":"row-start-inclusive-end-exclusive","regions":regions,"unmappedPixels":unmapped,
            "connectivity":"actual four-connected seed support; nonseed islands and ambiguous colors stay unmapped",
            "canonicalMutation":false,"occludedPixelsInferred":false}))
    })();
    b.release(scratch);
    if result.is_err(){b.release(retained);}
    result
}

/// Partition actual visible pixels using measured local color continuity.
/// The output is useful geometric evidence, not an assignment of identities.
pub(super) fn discover(image:&RgbaImage,root:&str,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let limit=finite(&policy["maximumNeighbourDistance"])?;
    if !(0.<limit&&limit<=3_f64.sqrt()){return Err("E_RANGE: calibrated unseeded region-edge distance".into());}
    let maximum=count(policy,"maximumComponents")?;let minimum=count(policy,"minimumPixels")?;
    let max_spans=count(policy,"maximumSpans")?;let alpha=u8::try_from(count(policy,"minimumRegionAlpha")?)?;
    let width=usize::try_from(image.width())?;let height=usize::try_from(image.height())?;
    let extent=width.checked_mul(height).ok_or("E_LIMIT: actual unseeded region raster")?;
    let bytes_per_pixel=std::mem::size_of::<Option<[f64;3]>>()+2*std::mem::size_of::<usize>();
    let scratch=u64::try_from(extent)?.checked_mul(u64::try_from(bytes_per_pixel)?).and_then(|v|v.checked_add(4096))
        .ok_or("E_LIMIT: actual unseeded region scratch")?;
    b.reserve(scratch)?;
    let mut retained=0u64;
    let result=(||->Result<Value>{
        let mut labels=vec![UNKNOWN;extent];let mut colors=Vec::new();colors.try_reserve_exact(extent)?;
        let squared=limit*limit;
        for row in 0..height{
            b.charge(u64::try_from(width)?.checked_mul(48).ok_or("E_LIMIT: unseeded color scan")?,c)?;
            for col in 0..width{
                let p=image.get_pixel(col as u32,row as u32).0;
                colors.push(if p[3]>=alpha{Some(linear_rgb(p))}else{None});
            }
        }
        let mut queue=VecDeque::new();queue.try_reserve_exact(extent)?;
        let mut admitted=BTreeMap::<usize,usize>::new();
        for start in 0..extent{
            b.charge(1,c)?;
            if labels[start]!=UNKNOWN||colors[start].is_none(){continue;}
            labels[start]=start;queue.push_back(start);let mut size=0usize;
            while let Some(p)=queue.pop_front(){
                b.charge(54,c)?;size+=1;
                let x=p%width;let y=p/width;let local=colors[p].ok_or("E_INVARIANT: actual visible component")?;
                let neighbors=[(x>0).then(||p-1),(x+1<width).then(||p+1),
                    (y>0).then(||p-width),(y+1<height).then(||p+width)];
                for next in neighbors.into_iter().flatten(){
                    if labels[next]==UNKNOWN&&colors[next].is_some_and(|rgb|distance_squared(local,rgb)<=squared){
                        labels[next]=start;queue.push_back(next);
                    }
                }
            }
            if size>=minimum{
                if admitted.len()>=maximum{return Err("E_LIMIT: actual unseeded component count exceeds its bound".into());}
                b.reserve(1024)?;retained+=1024;admitted.insert(start,size);
            }
        }
        let mut records=BTreeMap::<usize,Vec<[usize;3]>>::new();let mut represented=0usize;
        for row in 0..height{
            b.charge(u64::try_from(width)?.checked_mul(12).ok_or("E_LIMIT: actual unseeded sparse region spans")?,c)?;
            let mut x=0usize;
            while x<width{
                let id=labels[row*width+x];let left=x;x+=1;
                while x<width&&labels[row*width+x]==id{x+=1;}
                if !admitted.contains_key(&id){continue;}
                represented+=1;
                if represented>max_spans{return Err("E_LIMIT: actual unseeded region spans exceed their output grant".into());}
                b.reserve(384)?;retained+=384;records.entry(id).or_default().push([row,left,x]);
            }
        }
        let visible=admitted.values().sum::<usize>();
        let regions=admitted.into_iter().map(|(id,size)|json!({"localCandidate":format!("appearance-component:{id}"),
            "visiblePixels":size,"semanticState":"unassigned","spans":records.remove(&id)})).collect::<Vec<_>>();
        b.reserve(2048)?;retained+=2048;
        Ok(json!({"schema":"asterion.character-visible-regions/1","source":root,"extent":[width,height],
            "mode":"unseeded-local-linear-color-connectivity","encoding":"row-start-inclusive-end-exclusive",
            "regions":regions,"unmappedPixels":extent-visible,"canonicalMutation":false,"occludedPixelsInferred":false}))
    })();
    b.release(scratch);
    if result.is_err(){b.release(retained);}
    result
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn only_seed_connected_unambiguous_actual_pixels_enter_region_candidates(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let source=RgbaImage::from_fn(6,1,|x,_|image::Rgba(match x{0|1|5=>[255,0,0,255],2=>[0,0,0,0],_=>[0,0,255,255]}));
        let red=json!({"region":"cloak","pixel":[0,0]});let blue=json!({"region":"trim","pixel":[3,0]});
        let policy=json!({"maximumSeeds":8,"maximumSpans":8,"maximumLinearColorDistance":0.3,"minimumLinearColorMargin":0.05,"minimumRegionAlpha":255});
        let observed=observe(&source,&[&red,&blue],"actual-root",&policy,&mut b,&c).unwrap();
        assert_eq!(observed["regions"][0]["spans"],json!([[0,0,2]]));
        assert_eq!(observed["regions"][1]["spans"],json!([[0,3,5]]));
        assert_eq!(observed["unmappedPixels"],2);
    }

    #[test]
    fn indistinguishable_seed_labels_are_never_resolved_by_sort_order(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let source=RgbaImage::from_pixel(2,1,image::Rgba([128,25,50,255]));
        let first=json!({"region":"cloak","pixel":[0,0]});let second=json!({"region":"hair","pixel":[1,0]});
        let policy=json!({"maximumSeeds":8,"maximumSpans":8,"maximumLinearColorDistance":0.3,"minimumLinearColorMargin":0.05,"minimumRegionAlpha":255});
        let observed=observe(&source,&[&first,&second],"actual-root",&policy,&mut b,&c).unwrap();
        assert_eq!(observed["unmappedPixels"],2);
        assert!(observed["regions"].as_array().unwrap().iter().all(|region|region["state"]=="unresolved"));
    }


    #[test]
    fn unseeded_components_preserve_distinct_topology_without_naming_semantics(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let source=RgbaImage::from_fn(5,1,|x,_|image::Rgba(match x{0|1|4=>[255,0,0,255],2=>[0,0,0,0],_=>[0,0,255,255]}));
        let policy=json!({"maximumComponents":5,"minimumPixels":1,"maximumSpans":8,
            "maximumNeighbourDistance":0.2,"minimumRegionAlpha":255});
        let output=discover(&source,"actual-source",&policy,&mut b,&c).unwrap();
        assert_eq!(output["unmappedPixels"],1);
        assert_eq!(output["regions"].as_array().unwrap().len(),3);
        assert_eq!(output["regions"][0]["spans"],json!([[0,0,2]]));
        assert_eq!(output["regions"][2]["spans"],json!([[0,4,5]]));
        assert!(output["regions"].as_array().unwrap().iter().all(|region|region["semanticState"]=="unassigned"));
    }

}
