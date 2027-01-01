//! Geometric grounding of ordinary E08 apertures. This stage uses only the
//! frozen acquired feature field and exact original coordinate rectangles.
//! It does not import tags, a semantic interpretation of a component, or
//! a prior signed recognition continuation. Components are provisional
//! appearance-support proposals, never canonical subject masks/identities.
use super::{n, normalize, similarity, Rows};
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

#[derive(Clone,Copy,Debug)]
struct Rect{left:u64,top:u64,right:u64,bottom:u64}
impl Rect{
    fn parse(value:&Value,extent:[u64;2])->Result<Self>{
        let [x,y,w,h]:[u64;4]=serde_json::from_value(value.clone())?;
        let right=x.checked_add(w).filter(|r|w>0&&*r<=extent[1]).ok_or("E_SCOPE: ordinary aperture horizontal support")?;
        let bottom=y.checked_add(h).filter(|r|h>0&&*r<=extent[0]).ok_or("E_SCOPE: ordinary aperture vertical support")?;
        Ok(Self{left:x,top:y,right,bottom})
    }
    fn area(self)->Result<u64>{Ok((self.right-self.left).checked_mul(self.bottom-self.top).ok_or("E_LIMIT: aperture area")?)}
    fn join(self,other:Self)->Self{Self{left:self.left.min(other.left),top:self.top.min(other.top),right:self.right.max(other.right),bottom:self.bottom.max(other.bottom)}}
    fn wire(self)->Value{json!([self.left,self.top,self.right-self.left,self.bottom-self.top])}
    fn touches(self,extent:[u64;2])->bool{self.left==0||self.top==0||self.right==extent[1]||self.bottom==extent[0]}
}
struct Edge{a:usize,z:usize,weight:f64,boundary:u64}
struct Components{parent:Vec<usize>,size:Vec<usize>}
impl Components{
    fn new(count:usize)->Self{Self{parent:(0..count).collect(),size:vec![1;count]}}
    fn root(&mut self,mut x:usize)->usize{while self.parent[x]!=x{self.parent[x]=self.parent[self.parent[x]];x=self.parent[x];}x}
    fn join(&mut self,a:usize,z:usize){let(mut a,mut z)=(self.root(a),self.root(z));if a==z{return;}
        if self.size[a]<self.size[z]||(self.size[a]==self.size[z]&&a>z){std::mem::swap(&mut a,&mut z);}
        self.parent[z]=a;self.size[a]+=self.size[z];}
}
#[derive(Clone,Copy)]
struct Span{low:u64,high:u64,region:usize}
type Boundaries=BTreeMap<u64,(Vec<Span>,Vec<Span>)>;
fn boundaries(index:&mut Boundaries,at:u64,end:bool,span:Span){let pair=index.entry(at).or_default();if end{pair.1.push(span)}else{pair.0.push(span)}}

/// The field's rectangles partition the sampled feature lattice. Match
/// coincident source-coordinate edges by an ordered interval merge, not a
/// quadratic all-region comparison or a full-original-sized raster mask.
fn edges(mut index:Boundaries,rows:&Rows,out:&mut Vec<Edge>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    for (starts,ends) in index.values_mut().map(|(a,z)|(a,z)){
        b.charge((starts.len()+ends.len())as u64*usize::BITS as u64,c)?;
        starts.sort_unstable_by_key(|s|(s.low,s.high,s.region));ends.sort_unstable_by_key(|s|(s.low,s.high,s.region));
        // Same-side overlapping spans cannot arise from the disjoint raw
        // aperture partition. Do not silently form a false topology if a
        // malformed or differently scoped input repeats source support.
        if starts.windows(2).chain(ends.windows(2)).any(|w|w[0].high>w[1].low){return Err("E_SCOPE: overlapping ordinary aperture boundaries".into())}
        let(mut i,mut j)=(0,0);
        while i<starts.len()&&j<ends.len(){
            b.charge(1,c)?;
            let(a,z)=(starts[i],ends[j]);let extent=a.high.min(z.high).saturating_sub(a.low.max(z.low));
            if extent>0&&a.region!=z.region{
                let weight=similarity(&rows.local[a.region].1,&rows.local[z.region].1,b,c)?;
                b.reserve(64)?;
                out.push(Edge{a:a.region,z:z.region,weight,boundary:extent});
            }
            if a.high<=z.high{i+=1;}if z.high<=a.high{j+=1;}
        }
    }
    Ok(())
}

/// Verify nonoverlap of the sampled source rectangles via a sweep line.
/// End events precede starts at the same coordinate, so touching half-open
/// source support is legal. The active y intervals remain disjoint, making
/// two adjacent checks enough; no image-sized occupancy bitmap is needed.
fn independent_rectangles(rectangles:&[Rect],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let mut events=Vec::with_capacity(rectangles.len().checked_mul(2).ok_or("E_LIMIT: aperture sweep events")?);
    b.reserve((rectangles.len()as u64).checked_mul(128).ok_or("E_LIMIT: aperture sweep workspace")?)?;
    for (i,rect) in rectangles.iter().enumerate(){events.push((rect.left,true,i));events.push((rect.right,false,i));}
    b.charge(events.len()as u64*usize::BITS as u64,c)?;events.sort_unstable();
    let mut active=BTreeMap::<(u64,usize),u64>::new();
    for (_,start,i) in events{b.charge(1,c)?;let rect=rectangles[i];let key=(rect.top,i);
        if start{
            if active.range(..key).next_back().is_some_and(|(_,bottom)|*bottom>rect.top)||
               active.range(key..).next().is_some_and(|(next,_)|next.0<rect.bottom){
                return Err("E_SCOPE: overlapping sampled source apertures".into())
            }
            active.insert(key,rect.bottom);
        }else if active.remove(&key).is_none(){return Err("E_INVARIANT: unmatched source aperture sweep".into())}
    }
    if !active.is_empty(){return Err("E_INVARIANT: unclosed source aperture sweep".into())}Ok(())
}

pub(super) struct Graph{
    extent:[u64;2],
    regions:Vec<usize>,
    rectangles:Vec<Rect>,
    index:BTreeMap<usize,usize>,
    edges:Vec<Edge>,
    incident:Vec<Vec<usize>>,
}
impl Graph{
    pub(super) fn read(projection:&Value,rows:&Rows,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let Some(extent)=projection.get("sourceExtent")else{return Ok(None)};
        let extent:[u64;2]=serde_json::from_value(extent.clone())?;
        if extent.contains(&0){return Err("E_SHAPE: ordinary spatial source extent".into())}
        let all=projection["regions"].as_array().ok_or("E_SHAPE: ordinary spatial regions")?;
        if all.len()!=rows.local.len(){return Err("E_SHAPE: reconciled ordinary aperture geometry".into())}
        if all.is_empty(){return Ok(None)}
        b.reserve((all.len()as u64).checked_mul(384).ok_or("E_LIMIT: spatial aperture graph")?)?;
        let(mut horizontal,mut vertical)=(Boundaries::new(),Boundaries::new());
        let mut rectangles=Vec::with_capacity(all.len());let mut regions=Vec::with_capacity(all.len());let mut index=BTreeMap::new();
        let mut covered=0u64;
        for (i,(row,(region,_))) in all.iter().zip(&rows.local).enumerate(){
            b.charge(1,c)?;
            if n(&row["region"])?!=*region{return Err("E_INVARIANT: reconciled spatial region order".into())}
            let rect=Rect::parse(&row["sourceBounds"],extent)?;
            covered=covered.checked_add(rect.area()?).ok_or("E_LIMIT: ordinary aperture coverage")?;
            let y=Span{low:rect.top,high:rect.bottom,region:i};let x=Span{low:rect.left,high:rect.right,region:i};
            boundaries(&mut horizontal,rect.left,false,y);boundaries(&mut horizontal,rect.right,true,y);
            boundaries(&mut vertical,rect.top,false,x);boundaries(&mut vertical,rect.bottom,true,x);
            rectangles.push(rect);regions.push(*region);index.insert(*region,i);
        }
        if covered>extent[0].checked_mul(extent[1]).ok_or("E_LIMIT: ordinary source area")?{return Err("E_SCOPE: excess sampled region coverage".into())}
        b.with_live_scope(|b|independent_rectangles(&rectangles,b,c))?;
        let mut connected=Vec::new();
        edges(horizontal,rows,&mut connected,b,c)?;edges(vertical,rows,&mut connected,b,c)?;
        b.reserve((regions.len()as u64).checked_mul(32).and_then(|v|v.checked_add(connected.len()as u64*24)).ok_or("E_LIMIT: aperture adjacency index")?)?;
        let mut incident=vec![Vec::<usize>::new();regions.len()];
        for (i,e) in connected.iter().enumerate(){b.charge(1,c)?;incident[e.a].push(i);incident[e.z].push(i);}
        Ok(Some(Self{extent,regions,rectangles,index,edges:connected,incident}))
    }
    /// A deterministic, rotation-independent contextual visual descriptor.
    /// Keep the central aperture distinct from its immediate boundary
    /// neighbours and two-hop neighbourhood. Actual shared boundary length
    /// weights each contribution, avoiding bias from small adaptive cells;
    /// no annotation or previously predicted label enters this graph.
    /// Importantly, the same appearance may acquire different, independently
    /// qualified modes when the adjacent structures differ. The exact
    /// descriptor family is retained alongside each learned prototype.
    pub(super) fn contextual_rows(&self,rows:&Rows,b:&mut Budget,c:&AtomicBool)->Result<Rows>{
        let d=rows.d;let count=self.regions.len();
        let width=d.checked_mul(3).ok_or("E_LIMIT: contextual descriptor dimension")?;
        let retained=(count as u64).checked_add(1).and_then(|n|n.checked_mul((width as u64).checked_mul(8)?.checked_add(256)?)).ok_or("E_LIMIT: contextual descriptor rows")?;
        b.reserve(retained)?;
        b.with_live_scope(|b|{
            let temporary=(count as u64).checked_mul((d as u64).checked_mul(8).and_then(|v|v.checked_add(64)).ok_or("E_LIMIT: contextual neighbour rows")?).ok_or("E_LIMIT: contextual neighbour rows")?;
            b.reserve(temporary)?;
            let neighbour=|i:usize,features:&[Vec<f64>],b:&mut Budget|->Result<Vec<f64>>{
                let mut out=vec![0.;d];let mut weights=0.;
                for &edge in &self.incident[i]{
                    let e=&self.edges[edge];let j=if e.a==i{e.z}else{e.a};
                    let weight=e.boundary as f64;
                    b.charge(d as u64,c)?;
                    for(a,z)in out.iter_mut().zip(&features[j]){*a+=z*weight;}
                    weights+=weight;
                }
                if weights>0.{for v in &mut out{*v/=weights;}}
                Ok(out)
            };
            // Borrow from the original rows in the first hop; no copy of
            // the entire acquired field is required.
            let mut first=Vec::with_capacity(count);
            for i in 0..count{
                let mut out=vec![0.;d];let mut weights=0.;
                for &edge in &self.incident[i]{
                    let e=&self.edges[edge];let j=if e.a==i{e.z}else{e.a};let weight=e.boundary as f64;
                    b.charge(d as u64,c)?;
                    for(a,z)in out.iter_mut().zip(&rows.local[j].1){*a+=z*weight;}
                    weights+=weight;
                }
                if weights>0.{for v in &mut out{*v/=weights;}}
                first.push(out);
            }
            let mut local=Vec::with_capacity(count);let mut whole=vec![0.;width];
            for i in 0..count{
                let second=neighbour(i,&first,b)?;
                let mut combined=Vec::with_capacity(width);
                combined.extend_from_slice(&rows.local[i].1);combined.extend_from_slice(&first[i]);combined.extend(second);
                // The two neighbourhood blocks retain coherence magnitude:
                // diverse or absent support is not normalized into stronger
                // evidence. Only the complete descriptor shares unit scale.
                if !normalize(&mut combined){return Err("E_NUMERIC: contextual feature direction".into())}
                b.charge(width as u64,c)?;
                for(a,z)in whole.iter_mut().zip(&combined){*a+=z;}
                local.push((rows.local[i].0,combined));
            }
            let whole=if normalize(&mut whole){Some(whole)}else{None};
            Ok(Rows{d:width,local,whole})
        })
    }
    // Empirical edge affinity separation. A single uniform appearance has
    // no learned foreground/background threshold. We keep no invented
    // border there; genuinely disconnected support remains disconnected.
    fn separation(&self,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
        b.reserve((self.edges.len()as u64).checked_mul(32).ok_or("E_LIMIT: affinity distribution")?)?;
        let mut ordered=self.edges.iter().map(|e|(e.weight,e.boundary as f64)).collect::<Vec<_>>();
        b.charge(ordered.len()as u64*usize::BITS as u64,c)?;
        ordered.sort_by(|a,z|a.0.total_cmp(&z.0));
        if ordered.len()<2||ordered.last().unwrap().0-ordered[0].0<1e-6{return Ok(None)}
        let(total,sum)=ordered.iter().fold((0.,0.),|(n,s),(v,w)|(n+w,s+v*w));
        let(mut left,mut accum,mut best,mut split)=(0.,0.,0.,None);
        for i in 0..ordered.len()-1{
            b.charge(1,c)?;let(v,w)=ordered[i];left+=w;accum+=v*w;
            if v==ordered[i+1].0||left>=total{continue;}
            let right=total-left;let distance=accum/left-(sum-accum)/right;
            let variance=(left/total)*(right/total)*distance*distance;
            if variance>best{best=variance;split=Some(v+(ordered[i+1].0-v)*0.5);}
        }
        Ok(split)
    }
    fn support(&self,indices:&[usize])->Result<(Rect,u64,Vec<usize>)>{
        let first=*indices.first().ok_or("E_EVIDENCE: empty ordinary connected support")?;
        let(mut rect,mut pixels)=(self.rectangles[first],0u64);let mut regions=Vec::with_capacity(indices.len());
        for &i in indices{rect=rect.join(self.rectangles[i]);pixels=pixels.checked_add(self.rectangles[i].area()?).ok_or("E_LIMIT: connected aperture area")?;regions.push(self.regions[i]);}
        regions.sort_unstable();Ok((rect,pixels,regions))
    }
    /// Appearance graph proposals are independent of the concept model.
    /// Every retained disconnected component reports exact aperture members,
    /// border contact and measured cut strength. None is a human identity,
    /// a complete foreground mask or certified anatomical segmentation.
    pub(super) fn proposals(&self,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let split=b.with_live_scope(|b|self.separation(b,c))?;
        b.reserve((self.regions.len()as u64).checked_mul(128).ok_or("E_LIMIT: connected support")?)?;
        let mut sets=Components::new(self.regions.len());
        for e in &self.edges{b.charge(1,c)?;if split.is_none_or(|threshold|e.weight>=threshold){sets.join(e.a,e.z)}}
        let mut groups=BTreeMap::<usize,Vec<usize>>::new();
        for i in 0..self.regions.len(){b.charge(1,c)?;groups.entry(sets.root(i)).or_default().push(i);}
        if groups.len()<=1{return Ok(json!([]))}
        let mut cuts=BTreeMap::<usize,(f64,f64)>::new();
        for e in &self.edges{b.charge(1,c)?;let a=sets.root(e.a);let z=sets.root(e.z);if a==z{continue;}
            for k in [a,z]{let cut=cuts.entry(k).or_default();cut.0+=(1.-e.weight)*0.5*e.boundary as f64;cut.1+=e.boundary as f64;}}
        let mut out=Vec::new();
        for (root,indices) in groups{
            let (rect,pixels,regions)=self.support(&indices)?;
            let touch=indices.iter().any(|i|self.rectangles[*i].touches(self.extent));
            let contrast=cuts.get(&root).filter(|x|x.1>0.).map_or(0.,|x|(x.0/x.1).clamp(0.,1.));
            let id=*regions.first().unwrap();
            let proposal=json!({"id":id,"sourceBounds":rect.wire(),"regions":regions,"coveredPixels":pixels,"touchesFrame":touch,
                "boundaryContrast":contrast,"supportKind":"connected-frozen-feature-apertures","coverageKind":"sampled-aperture-area","subjectEstablished":false,
                "canonicalWrite":false,"localizedRegionGroundTruth":false});
            b.reserve(crate::operative::canonical(&proposal)?.len()as u64+64)?;out.push(proposal);
        }
        out.sort_unstable_by_key(|row|row["id"].as_u64().unwrap());Ok(json!(out))
    }
    /// Reconcile hits of the same concept in connected source apertures.
    /// Repeated hits from different qualified modes do not invent repeated
    /// instances. Disjoint supports remain separate, and ambiguous overlap
    /// with unlabeled appearance-component proposals stays a roster rather
    /// than a forced subject attribution. Exact source pixel support remains
    /// the aperture union, not the enclosing rectangle.
    pub(super) fn instances(&self,observations:&[Value],proposals:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
        let mut concept_hits=BTreeMap::<&str,BTreeMap<usize,f64>>::new();
        for row in observations{
            b.charge(1,c)?;
            let concept=row["concept"].as_str().ok_or("E_TYPE: ordinary concept instance")?;
            let index=*self.index.get(&n(&row["region"])?).ok_or("E_SCOPE: actual connected aperture")?;
            let confidence=row["confidence"].as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<=1.).ok_or("E_NUMERIC: instance confidence")?;
            let map=concept_hits.entry(concept).or_default();if !map.contains_key(&index){b.reserve(96)?;}
            let slot=map.entry(index).or_insert(confidence);*slot=slot.max(confidence);
        }
        let mut proposal_by_region=BTreeMap::<usize,usize>::new();
        for proposal in proposals.as_array().ok_or("E_SHAPE: spatial proposals")?{
            let id=n(&proposal["id"])?;
            for region in proposal["regions"].as_array().ok_or("E_SHAPE: proposal regions")?{b.charge(1,c)?;b.reserve(48)?;proposal_by_region.insert(n(region)?,id);}
        }
        struct Instance{id:String,rect:Rect,regions:Vec<usize>}
        let mut instances=Vec::<Instance>::new();let mut result=Vec::new();
        let mut per_region=BTreeMap::<usize,Vec<usize>>::new();
        for(concept,hits)in concept_hits{
            // Process a concept sparsely: never allocate one full-image
            // union/find roster for every concept and every raw region.
            let indices=hits.keys().copied().collect::<Vec<_>>();
            let groups=b.with_live_scope(|b|{
                b.reserve(indices.len()as u64*160)?;
                let local=indices.iter().copied().enumerate().map(|(i,region)|(region,i)).collect::<BTreeMap<_,_>>();
                let mut sets=Components::new(indices.len());
                for &index in &indices{for &edge in &self.incident[index]{b.charge(1,c)?;let e=&self.edges[edge];
                    if e.a!=index{continue;}
                    if let(Some(&a),Some(&z))=(local.get(&e.a),local.get(&e.z)){sets.join(a,z);}
                }}
                let mut components=BTreeMap::<usize,Vec<usize>>::new();
                for (i,index) in indices.iter().copied().enumerate(){b.charge(1,c)?;components.entry(sets.root(i)).or_default().push(index);}
                Ok(components)
            })?;
            for indices in groups.into_values(){
                let (rect,pixels,regions)=self.support(&indices)?;
                let confidence=indices.iter().map(|i|hits[i]).fold(1.,f64::min);
                let subject_candidates=regions.iter().filter_map(|i|proposal_by_region.get(i).copied()).collect::<BTreeSet<_>>();
                let mut hash=Sha256::new();hash.update(b"e08-connected-local-candidate/1\0");hash.update(concept.as_bytes());hash.update([0]);
                for region in &regions{hash.update((*region as u64).to_be_bytes());}
                let id=format!("{:x}",hash.finalize());
                let at=instances.len();
                for &index in &indices{b.reserve(48)?;per_region.entry(index).or_default().push(at);}
                let wire=json!({"id":id,"concept":concept,"sourceBounds":rect.wire(),"regions":regions,"coveredPixels":pixels,
                    "confidence":confidence,"subjectCandidates":subject_candidates,"coverageKind":"sampled-aperture-area","semanticLabelEstablished":false,
                    "canonicalWrite":false,"localizedRegionGroundTruth":false});
                b.reserve(crate::operative::canonical(&wire)?.len()as u64+regions.len()as u64*16+128)?;
                instances.push(Instance{id,rect,regions});result.push(wire);
            }
        }
        // Shared or edge-adjacent source apertures are strong geometric
        // witnesses, not a learned assignment that everything in the same
        // frame interacts. Consecutive center order along the two actual
        // source axes also provides a sparse directional graph for disjoint
        // support. No all-pairs expansion, and no inferred contact from
        // enclosing rectangles or from relative center order alone.
        let mut relations=BTreeMap::<(usize,usize),u8>::new();
        let mut add=|a:usize,z:usize,kind:u8,b:&mut Budget|->Result<()>{if a==z{return Ok(())}let key=(a.min(z),a.max(z));
            if !relations.contains_key(&key){b.reserve(64)?;}let slot=relations.entry(key).or_default();*slot=(*slot).max(kind);Ok(())};
        for roster in per_region.values(){for(i,&a)in roster.iter().enumerate(){for &z in &roster[i+1..]{b.charge(1,c)?;add(a,z,2,b)?;}}}
        for edge in &self.edges{if let(Some(a),Some(z))=(per_region.get(&edge.a),per_region.get(&edge.z)){
            for &a in a{for &z in z{b.charge(1,c)?;add(a,z,1,b)?;}}
        }}
        let center_x=|i:usize|instances[i].rect.left as u128+instances[i].rect.right as u128;
        let center_y=|i:usize|instances[i].rect.top as u128+instances[i].rect.bottom as u128;
        b.reserve((instances.len()as u64).checked_mul(16).ok_or("E_LIMIT: sparse spatial ordering")?)?;
        let mut ordered=(0..instances.len()).collect::<Vec<_>>();
        for horizontal in [true,false]{
            b.charge((ordered.len()as u64).checked_mul(usize::BITS as u64).ok_or("E_LIMIT: spatial ordering work")?,c)?;
            ordered.sort_unstable_by_key(|i|if horizontal{(center_x(*i),center_y(*i),*i)}else{(center_y(*i),center_x(*i),*i)});
            for pair in ordered.windows(2){b.charge(1,c)?;if center_x(pair[0])!=center_x(pair[1])||center_y(pair[0])!=center_y(pair[1]){add(pair[0],pair[1],0,b)?;}}
        }
        let mut relation_wire=Vec::new();
        for((a,z),kind)in relations{
            let(a,z)=(&instances[a],&instances[z]);
            let horizontal=a.rect.right.min(z.rect.right).saturating_sub(a.rect.left.max(z.rect.left));
            let vertical=a.rect.bottom.min(z.rect.bottom).saturating_sub(a.rect.top.max(z.rect.top));
            let hgap=if horizontal>0{0}else{a.rect.left.max(z.rect.left).saturating_sub(a.rect.right.min(z.rect.right))};
            let vgap=if vertical>0{0}else{a.rect.top.max(z.rect.top).saturating_sub(a.rect.bottom.min(z.rect.bottom))};
            let wire=json!({"a":a.id,"b":z.id,"kind":match kind{2=>"overlap",1=>"adjacent",_=>"ordered-neighbor"},
                "leftOf":(a.rect.left as u128+a.rect.right as u128)<(z.rect.left as u128+z.rect.right as u128),
                "above":(a.rect.top as u128+a.rect.bottom as u128)<(z.rect.top as u128+z.rect.bottom as u128),
                "horizontalGap":hgap,"verticalGap":vgap,"semanticRelationEstablished":false,"canonicalWrite":false});
            // 'overlap' means shared exact sampled region, not merely two
            // enclosing rectangles intersecting. There is no inferred depth.
            b.reserve(crate::operative::canonical(&wire)?.len()as u64+32)?;relation_wire.push(wire);
        }
        // Keep the regions roster alive for all relation proofs above, so no
        // relation can ever refer to a discarded or reconstructed instance.
        debug_assert!(instances.iter().all(|i|!i.regions.is_empty()));
        Ok((json!(result),json!(relation_wire)))
    }
}
