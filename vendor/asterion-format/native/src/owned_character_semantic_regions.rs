//! Typed semantic correspondence on the actual independent Character hull.
//! Label authority comes from signed observations restricted to pre-existing
//! Character features. This joins evidence; it does not invent feature names.
use crate::{owned_inference::Budget,owned_mechanics::interval::{sqrt_range,Range},Result};
use serde_json::{json,Value};
#[path="owned_character_semantic_neighborhood.rs"]mod neighborhood;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

type EdgeUses=([usize;2],(usize,usize),Option<(usize,usize)>);
fn original_edge_incidence(triangles:&[[usize;3]],vertices:usize,b:&mut Budget,c:&AtomicBool)
    ->Result<(BTreeMap<[usize;2],EdgeUses>,Vec<[Option<usize>;3]>)>{
    let mut edges=BTreeMap::<[usize;2],EdgeUses>::new();
    let mut adjacency=vec![[None;3];triangles.len()];
    for (face,ids) in triangles.iter().enumerate(){
        b.charge(48,c)?;
        if ids.iter().any(|id|*id>=vertices)||ids[0]==ids[1]||ids[0]==ids[2]||ids[1]==ids[2]{
            return Err("E_BINDING: actual Character semantic surface triangle topology".into());
        }
        for k in 0..3{
            b.charge(64,c)?;
            let directed=[ids[k],ids[(k+1)%3]];
            let mut key=directed;key.sort_unstable();
            if let Some((first,(prior,edge_no),other))=edges.get_mut(&key){
                if other.is_some()||*first!=[directed[1],directed[0]]{
                    return Err("E_EVIDENCE: original Character semantic boundary is nonmanifold or inconsistently oriented".into());
                }
                *other=Some((face,k));
                adjacency[face][k]=Some(*prior);adjacency[*prior][*edge_no]=Some(face);
            }else{b.reserve(192)?;edges.insert(key,(directed,(face,k),None));}
        }
    }
    Ok((edges,adjacency))
}

fn region_boundaries(edges:&BTreeMap<[usize;2],EdgeUses>,vertices:&[[f64;3]],features:&[Option<&str>],
    seeds:&[Option<usize>],states:&[&str],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut by_region=vec![Vec::new();seeds.len()];
    b.reserve(u64::try_from(seeds.len())?.checked_mul(96).ok_or("E_LIMIT: exact Character semantic region incidence")?)?;
    for (directed,(first,_),second) in edges.values(){
        b.charge(48,c)?;
        let src=seeds[*first];let dst=second.and_then(|(face,_)|seeds[face]);
        if src==dst{continue;}
        let a=vertices[directed[0]];let z=vertices[directed[1]];
        let square=(0..3).fold(Range::exact(0.),|sum,k|sum.add(Range::exact(a[k]).sub(Range::exact(z[k])).square()));
        let length=sqrt_range(square,b,c)?;
        if !length.defined||length.low<=0.{return Err("E_EVIDENCE: actual nonzero independently directed Character region boundary length".into());}
        let evidence=|region:usize,face:usize,edge:[usize;2],peer:Option<usize>,neighbor:Option<usize>|{
            json!({"fromRegionSeedFace":region,"fromNativeFace":face,"originalOrientedEdge":edge,
                "otherNativeFace":peer,"otherRegionSeedFace":neighbor,"otherFeature":peer.and_then(|p|features[p]),
                "otherFaceSourceState":peer.map(|p|states[p]),
                "relation":if neighbor.is_some(){"independently-supported-shared-feature-edge"}
                    else if peer.is_some(){"borders-unresolved-native-face"}else{"open-native-boundary"},
                "metricLengthEnclosureMetres":[length.low,length.high]})
        };
        if let Some(region)=src{
            b.reserve(1536)?;
            by_region[region].push(evidence(region,*first,*directed,second.map(|(face,_)|face),dst));
        }
        if let (Some(region),Some((face,_)))=(dst,*second){
            b.reserve(1536)?;
            by_region[region].push(evidence(region,face,[directed[1],directed[0]],Some(*first),src));
        }
    }
    let mut out=Vec::with_capacity(seeds.len());
    for (seed,relations) in by_region.into_iter().enumerate(){
        b.charge(16,c)?;
        out.push(if seeds[seed]!=Some(seed){Value::Null}else{
            json!({"regionSeedFace":seed,"feature":features[seed],"originalIndexedBoundary":relations})
        });
    }
    Ok(json!({"schema":"asterion.character-observed-semantic-boundaries/1","indexedByRegionSeedFace":out,
        "vertexOnlyTouchesNotPromoted":true,"doesNotAssignUnobservedFeatures":true,"canonicalMutation":false}))
}

pub(super) fn surface_studies(request:&Value,field:&Value,diffuse:&Value,vertices:&[[f64;3]],triangles:&[[usize;3]],
    frame:&str,component:&str,limit:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let selected=request.as_array().filter(|rows|rows.len()<=limit).ok_or("E_LIMIT: exact native Character semantic surface selection")?;
    if selected.is_empty(){return Ok(Value::Null);}
    if field.is_null(){return Ok(json!({"state":"unresolved-no-independently-qualified-native-semantic-surface","regions":[]}));}
    let qualified=field["faceAssignments"].as_array().filter(|rows|rows.len()==triangles.len())
        .ok_or("E_BINDING: exact measured Character semantic face population")?;
    let regions=field["regions"].as_array().ok_or("E_BINDING: measured native Character component regions")?;
    b.reserve(u64::try_from(regions.len())?.checked_mul(160).ok_or("E_LIMIT: actual measured region source catalog")?)?;
    let mut region_by_seed=BTreeMap::new();
    let ordinal=|v:&Value|->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_BINDING: exact original semantic source face")?)?)};
    for region in regions{
        b.charge(32,c)?;
        if region_by_seed.insert(ordinal(&region["regionSeedFace"])?,region).is_some(){
            return Err("E_BINDING: duplicate actual Character semantic seed".into());
        }
    }
    let mut selected_once=BTreeSet::new();let mut out=Vec::new();
    for wanted in selected{
        b.charge(48,c)?;b.reserve(256)?;
        let seed=ordinal(wanted)?;
        if seed>=triangles.len()||!selected_once.insert(seed){
            return Err("E_BINDING: select each original Character semantic region at most once".into());
        }
        let Some(region)=region_by_seed.get(&seed)else{
            out.push(json!({"regionSeedFace":seed,"state":"unresolved-no-observed-semantic-region","mesh":null}));
            continue;
        };
        let feature=label(&region["feature"])?;
        let faces=region["faces"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: nonempty original Character semantic face domain")?;
        let color=diffuse["faceMaterials"].as_array().filter(|v|v.len()==triangles.len());
        if color.is_some()&&diffuse["colorSpace"]!="linear-srgb"{return Err("E_SCOPE: actual independently fitted native linear diffuse appearance".into());}
        let mut local=BTreeMap::new();let mut points=Vec::new();let mut source_vertices=Vec::new();let mut source_faces=Vec::new();
        let mut indices=Vec::new();let mut materials=vec![json!({"baseColor":[0.5,0.5,0.5,1.],"unlit":true})];
        let mut material_ordinal=BTreeMap::new();let mut face_material=Vec::new();let mut fitted=Vec::new();
        for source in faces{
            b.charge(192,c)?;b.reserve(960)?;
            let face=ordinal(source)?;
            if face>=triangles.len()||source_faces.last().is_some_and(|previous|*previous>=face)
                ||qualified[face]["feature"]!=feature||qualified[face]["regionSeedFace"]!=json!(seed){
                return Err("E_BINDING: exact independently observed semantic source face incidence".into());
            }
            source_faces.push(face);
            let mut ids=[0;3];
            for (i,vertex) in triangles[face].into_iter().enumerate(){
                if vertex>=vertices.len(){return Err("E_BINDING: semantic study must use actual original indexed vertices".into());}
                ids[i]=*local.entry(vertex).or_insert_with(||{
                    let id=points.len();points.push(vertices[vertex]);source_vertices.push(vertex);id
                });
            }
            indices.push(ids);
            let material=color.map(|rows|&rows[face]).filter(|v|!v.is_null())
                .map(ordinal).transpose()?;
            if let Some(material)=material{
                let actual=diffuse["materials"].as_array().and_then(|v|v.get(material))
                    .filter(|v|v["model"]=="piecewise-constant-diffuse-albedo").ok_or("E_BINDING: exact independent semantic study diffuse source")?;
                let rgb=actual["linearRgb"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual native linear diffuse channels")?;
                let values=[unit(&rgb[0])?,unit(&rgb[1])?,unit(&rgb[2])?];
                let current=*material_ordinal.entry(material).or_insert_with(||{
                    let at=materials.len();materials.push(json!({"baseColor":[values[0],values[1],values[2],1.],"unlit":true}));at
                });
                face_material.push(current);fitted.push(Some(material));
            }else{face_material.push(0);fitted.push(None);}
        }
        b.with_live_scope(|b|{
            let (reopened,_)=original_edge_incidence(&indices,points.len(),b,c)?;
            let expected=field["regionBoundaryGraph"]["indexedByRegionSeedFace"][seed]["originalIndexedBoundary"].as_array()
                .ok_or("E_BINDING: independently checked original native region boundaries")?;
            b.reserve(u64::try_from(expected.len())?.checked_mul(128).ok_or("E_LIMIT: actual semantic selection edge proof")?)?;
            let mut directed=BTreeSet::new();
            for row in expected{
                b.charge(96,c)?;
                let pair=row["originalOrientedEdge"].as_array().filter(|v|v.len()==2)
                    .ok_or("E_BINDING: actual original directed semantic edge")?;
                if !directed.insert([ordinal(&pair[0])?,ordinal(&pair[1])?]){
                    return Err("E_BINDING: duplicate independently checked native region boundary".into());
                }
            }
            for (edge,_,peer) in reopened.values(){
                if peer.is_some(){continue;}
                b.charge(48,c)?;
                if !directed.remove(&edge.map(|index|source_vertices[index])){
                    return Err("E_BINDING: measured semantic study changes original boundary winding or incidence".into());
                }
            }
            if !directed.is_empty(){return Err("E_BINDING: measured semantic study omits an original boundary".into());}
            Ok(())
        })?;
        let id=format!("measured-feature-{seed}");
        b.reserve(1536)?;
        out.push(json!({"regionSeedFace":seed,"feature":feature,"state":"native-measured-character-semantic-surface",
            "frame":frame,"units":"m","originalComponent":component,"originalNativeVertices":source_vertices,"originalNativeFaces":source_faces,
            "originalIndependentlyFittedDiffuseMaterials":fitted,"unknownAppearanceUsesNeutralDiagnosticOnly":true,
            "mesh":{"schema":"asterion.native-model/1","materials":materials,"components":[{
                "id":id,"vertices":points,"triangles":indices,"material":0,"faceMaterials":face_material}]},
            "noUnobservedGeometryAdded":true,"canonicalMutation":false}));
    }
    Ok(json!({"schema":"asterion.character-observed-semantic-surface-studies/1",
        "state":"actual-selected-native-character-surface-studies","regions":out,"canonicalMutation":false,
        "characterForm":field["characterForm"],"layer":field["layer"],"frame":frame,"originalComponent":component}))
}

const MAX_LABEL:usize=256;
fn label(value:&Value)->Result<&str>{
    value.as_str().filter(|v|!v.is_empty()&&v.len()<=MAX_LABEL)
        .ok_or_else(||"E_EVIDENCE: exact registered feature, semantic layer or Character form".into())
}
fn positive_size(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().filter(|v|*v>0).ok_or("E_LIMIT: actual positive semantic region support")?)?)}
fn unit(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()&&(0. ..=1.).contains(v)).ok_or_else(||"E_EVIDENCE: calibrated semantic observation confidence".into())}

#[derive(Clone,Copy)]pub(super) struct Observation<'a>{feature:&'a str,confidence:f64}
pub(super) struct Settings<'a>{
    layer:&'a str,form:&'a str,features:&'a serde_json::Map<String,Value>,
    minimum_pixels:usize,minimum_confidence:f64,minimum_fit:usize,minimum_check:usize,
    complementary_coverage:bool,corroborate:bool,recovery:Option<neighborhood::Policy>,
}
impl<'a> Settings<'a>{
    pub(super) fn read(scope:&'a Value,layer:&'a Value)->Result<Self>{
        let layer=label(layer)?;
        let policy=scope["layers"].get(layer).ok_or("E_SCOPE: semantic surface layer not enrolled for this Character")?;
        let features=policy["features"].as_object().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual existing Character features by semantic layer")?;
        let result=Self{layer,form:label(&scope["characterForm"])?,features,
            minimum_pixels:positive_size(&scope["minimumPixelsPerFacePerView"])?,
            minimum_confidence:unit(&scope["minimumRegisteredConfidence"])?,
            minimum_fit:positive_size(&scope["minimumFitViews"])?,
            minimum_check:positive_size(&scope["minimumHeldoutViews"])?,
            recovery:neighborhood::Policy::read(&scope["measuredNeighborhoodRecovery"])?,
            complementary_coverage:match scope.get("allowComplementaryIndependentCoverage"){
                None=>false,Some(v)=>v.as_bool().ok_or("E_TYPE: signed complementary semantic coverage authority")?
            },corroborate:match scope.get("corroborateLocalizedFeatureAnchors"){
                None=>false,Some(v)=>v.as_bool().ok_or("E_TYPE: signed localized feature-anchor corroboration authority")?,
            }};
        if result.minimum_pixels<3||result.minimum_fit<2||result.minimum_confidence<=0.{
            return Err("E_EVIDENCE: semantic face classification requires spatial and independent original support".into());
        }
        Ok(result)
    }
    pub(super) fn uses_measured_neighborhood(&self)->bool{self.recovery.is_some()}
    pub(super) fn validate_capture(&self,source:&Value)->Result<()>{
        if source["characterForm"]!=self.form{
            return Err("E_SCOPE: signed first-hit semantic evidence is not for this exact Character form".into());
        }
        Ok(())
    }
    pub(super) fn observation(&self,sample:&Value)->Result<Option<Observation<'a>>>{
        let Some(observations)=sample.get("semanticLayers").filter(|row|!row.is_null())else{return Ok(None);};
        let layers=observations.as_object().ok_or("E_EVIDENCE: typed signed per-pixel semantic layers")?;
        let Some(row)=layers.get(self.layer).filter(|row|!row.is_null())else{return Ok(None);};
        if row["state"]!="registered-visible-feature"{
            return Err("E_EVIDENCE: cannot lower a predicted or hidden semantic label to observed face evidence".into());
        }
        let name=label(&row["feature"])?;
        let feature=label(self.features.get(name).ok_or("E_SCOPE: unregistered Character feature in the chosen layer")?)?;
        let confidence=unit(&row["confidence"])?;
        Ok((confidence>=self.minimum_confidence).then_some(Observation{feature,confidence}))
    }
}

#[derive(Clone,Copy)]pub(super) struct Locator{
    pub pixel:[usize;2],pub barycentric:Option<[f64;3]>,pub bounds:[[f64;2];3],
    pub shell_depth:[f64;2],pub observed_depth:[f64;2],
}
impl Locator{
    fn payload(self)->Value{
        json!({"pixel":self.pixel,"sampleConvention":"top-left-pixel-centre",
            "barycentric":self.barycentric,"barycentricEnclosure":self.bounds,
            "shellAxialDepthMetres":self.shell_depth,"measuredAxialDepthMetres":self.observed_depth,
            "scope":"observed first-hit ray; a center in the enclosure is not an exact anatomical anchor"})
    }
}
#[derive(Clone,Copy)]struct LabelStats{pixels:usize,coverage:u8,min_confidence:f64,corners:[Option<Locator>;3]}
#[derive(Clone,Copy)]
struct Measured{pixels:usize,coverage:u8,corners:[Option<Locator>;3]}
pub(super) struct PixelVotes<'a>{faces:BTreeMap<usize,BTreeMap<&'a str,LabelStats>>,measured:BTreeMap<usize,Measured>}
impl<'a> PixelVotes<'a>{
    pub(super) fn new()->Self{Self{faces:BTreeMap::new(),measured:BTreeMap::new()}}
    pub(super) fn measure(&mut self,face:usize,coverage:u8,locator:Locator,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(48,c)?;
        if !self.measured.contains_key(&face){b.reserve(416)?;}
        let row=self.measured.entry(face).or_insert(Measured{pixels:0,coverage:0,corners:[None;3]});
        row.pixels=row.pixels.checked_add(1).ok_or("E_LIMIT: exact independent regional depth pixel count")?;
        row.coverage|=coverage;
        for (corner,value) in row.corners.iter_mut().enumerate(){
            if coverage&(1<<corner)!=0&&value.is_none(){*value=Some(locator);}
        }
        Ok(())
    }
    pub(super) fn add(&mut self,face:usize,observation:Observation<'a>,coverage:u8,locator:Option<Locator>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(32,c)?;
        if !self.faces.contains_key(&face){b.reserve(128)?;}
        let votes=self.faces.entry(face).or_default();
        if !votes.contains_key(observation.feature){b.reserve(768)?;}
        let field=votes.entry(observation.feature).or_insert(LabelStats{pixels:0,coverage:0,min_confidence:1.,corners:[None;3]});
        field.pixels=field.pixels.checked_add(1).ok_or("E_LIMIT: actual semantic pixel support")?;
        field.coverage|=coverage;field.min_confidence=field.min_confidence.min(observation.confidence);
        for (corner,witness) in field.corners.iter_mut().enumerate(){
            if coverage&(1<<corner)!=0&&witness.is_none(){*witness=locator;}
        }
        Ok(())
    }
}
#[derive(Clone,Copy)]enum Vote<'a>{Supported(&'a str,LabelStats),Incomplete(&'a str,LabelStats),Mixed}
struct Capture<'a>{root:&'a str,work:&'a str,original:&'a str,heldout:bool,lineage:Vec<&'a str>,matrix:Option<super::Matrix>}
struct Record<'a>{capture:usize,vote:Vote<'a>}
pub(super) struct Collector<'a>{
    settings:Settings<'a>,views:Vec<Capture<'a>>,rows:Vec<Vec<Record<'a>>>,
    measured:Option<Vec<Vec<(usize,Measured)>>>,
}
impl<'a> Collector<'a>{
    pub(super) fn new(settings:Settings<'a>,faces:usize,b:&mut Budget)->Result<Self>{
        b.reserve(u64::try_from(faces)?.checked_mul(384).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: semantic face evidence domain")?)?;
        let measured=settings.recovery.map(|_|(0..faces).map(|_|Vec::new()).collect());
        Ok(Self{settings,views:Vec::new(),rows:(0..faces).map(|_|Vec::new()).collect(),measured})
    }
    pub(super) fn settings(&self)->&Settings<'a>{&self.settings}
    pub(super) fn retain(&mut self,source:&'a Value,root:&'a str,original:&'a str,heldout:bool,pixels:PixelVotes<'a>,
        b:&mut Budget,c:&AtomicBool)->Result<u64>{
        let lineage=source["captureLineage"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_EVIDENCE: original semantic capture lineage")?;
        let mut reserved=u64::try_from(lineage.len())?.checked_add(2).and_then(|n|n.checked_mul(32))
            .and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: retained semantic capture provenance")?;
        b.reserve(reserved)?;
        let mut pins=Vec::with_capacity(lineage.len()+2);
        for pin in lineage{
            b.charge(32,c)?;pins.push(label(pin)?);
        }
        pins.push(original);pins.push(root);
        let capture=self.views.len();
        let matrix=if self.settings.recovery.is_some(){
            let rows=super::values(&source["camera"],3)?;
            Some([super::tuple(&rows[0])?,super::tuple(&rows[1])?,super::tuple(&rows[2])?])
        }else{None};
        self.views.push(Capture{root,heldout,original,work:label(&source["sourceWork"])?,lineage:pins,matrix});
        if let Some(ledger)=self.measured.as_mut(){for (face,entry) in pixels.measured{
            b.charge(64,c)?;b.reserve(416)?;
            reserved=reserved.checked_add(416).ok_or("E_LIMIT: actual regional retained depth incidence")?;
            ledger.get_mut(face).ok_or("E_INTEGRITY: measured original outside editable face domain")?.push((capture,entry));
        }}
        for (face,votes) in pixels.faces{
            b.charge(64,c)?;
            let vote=if votes.len()!=1{Vote::Mixed}else{
                let (feature,stats)=votes.into_iter().next().ok_or("E_INVARIANT: retained semantic evidence")?;
                if stats.pixels>=self.settings.minimum_pixels&&stats.coverage==0b111{Vote::Supported(feature,stats)}
                else{Vote::Incomplete(feature,stats)}
            };
            b.reserve(1024)?;reserved=reserved.checked_add(1024).ok_or("E_LIMIT: retained semantic votes and ray locators")?;
            self.rows[face].push(Record{capture,vote});
        }
        Ok(reserved)
    }

    fn qualify(&self,row:&[Record<'a>],all_fit_works:&BTreeSet<&'a str>,all_fit_lineage:&BTreeSet<&'a str>,b:&mut Budget,c:&AtomicBool)->Result<(&'static str,Option<&'a str>,usize,usize,[u8;2])>{
        let capture_extent=row.iter().try_fold(0u64,|acc,record|->Result<u64>{
            b.charge(1,c)?;
            let extra=u64::try_from(self.views[record.capture].lineage.len())?.checked_add(1).and_then(|n|n.checked_mul(128))
                .ok_or("E_LIMIT: independent semantic support workspace")?;
            Ok(acc.checked_add(extra).ok_or("E_LIMIT: independent semantic support workspace")?)
        })?;
        b.reserve(capture_extent)?;
        let result=(||->Result<_>{
            let mut selected=None;
            let mut works=[BTreeSet::new(),BTreeSet::new()];let mut lineage=[BTreeSet::new(),BTreeSet::new()];
            let mut coverage=[0u8;2];let mut combined=false;
            for phase in 0..2{
                for record in row{
                    let capture=&self.views[record.capture];
                    b.charge(u64::try_from(capture.lineage.len())?.checked_mul(64).and_then(|n|n.checked_add(64))
                        .ok_or("E_LIMIT: exact semantic provenance work")?,c)?;
                    if capture.heldout!=(phase==1){continue;}
                    let (feature,complete,stats)=match record.vote{
                        Vote::Mixed=>return Ok((if phase==0{"ambiguous-fit-features"}else{"conflicting-heldout-features"},
                            None,works[0].len(),works[1].len(),coverage)),
                        Vote::Supported(id,stats) => (id,true,stats),
                        Vote::Incomplete(id,stats) => (id,false,stats),
                    };
                    if selected.is_some_and(|id|id!=feature){
                        return Ok((if phase==0{"ambiguous-fit-features"}else{"conflicting-heldout-features"},
                            None,works[0].len(),works[1].len(),coverage));
                    }
                    // A held-out observation may veto; it never creates
                    // the candidate or counts as independently sourced
                    // when it derives from any of that face's fit banks.
                    if phase==0{selected=Some(feature);}else if selected.is_none()
                        ||all_fit_works.contains(capture.work)||capture.lineage.iter().any(|pin|all_fit_lineage.contains(pin)){continue;}
                    let witnessed=stats.corners.iter().enumerate().fold(0u8,|m,(i,ray)|m|if ray.is_some(){1<<i}else{0});
                    let mask=if complete{0b111}else if self.settings.complementary_coverage&&stats.pixels>=self.settings.minimum_pixels{
                        witnessed
                    }else{0};
                    if mask!=0&&!works[phase].contains(capture.work)&&capture.lineage.iter().all(|pin|!lineage[phase].contains(pin)){
                        works[phase].insert(capture.work);lineage[phase].extend(capture.lineage.iter().copied());
                        coverage[phase]|=mask;combined|=!complete;
                    }
                }
            }
            let fit=works[0].len();let check=works[1].len();
            if fit<self.settings.minimum_fit||check<self.settings.minimum_check||coverage!=[0b111;2]{
                Ok(("insufficient-independent-visible-semantic-support",None,fit,check,coverage))
            }else{
                Ok((if combined{"inferred-complementary-heldout-supported-feature"}else{"inferred-heldout-supported-feature"},
                    selected,fit,check,coverage))
            }
        })();
        b.release(capture_extent);result
    }

    fn localized_corroboration(&self,face:usize,label:&str,all_fit_works:&BTreeSet<&'a str>,all_fit_lineage:&BTreeSet<&'a str>,
        b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
        let rows=&self.rows[face];
        let ray_for=|record:&Record<'a>,corner:usize|->Option<Locator>{
            match record.vote{
                Vote::Supported(id,stats)|Vote::Incomplete(id,stats) if id==label
                    &&stats.pixels>=self.settings.minimum_pixels=>stats.corners[corner],
                _=>None,
            }
        };
        let bounds=|r:Locator|->Option<[[f64;2];3]>{
            let intervals=r.bounds.map(|[a,z]|[a.max(0.),z.min(1.)]);
            intervals.iter().all(|[lo,hi]|lo.is_finite()&&hi.is_finite()&&lo<=hi).then_some(intervals)
        };
        let possible=|intervals:[[f64;2];3]|{
            let sum=|side|intervals.iter().fold(Range::exact(0.),|acc,interval|acc.add(Range::exact(interval[side])));
            let lower=sum(0);let upper=sum(1);
            lower.defined&&upper.defined&&lower.high<=1.&&upper.low>=1.
        };
        let mut selected:Option<(f64,Value)>=None;
        for corner in 0..3{
            for (seed,entry) in rows.iter().enumerate(){
                b.charge(48,c)?;
                let observation=&self.views[entry.capture];
                let Some(base)=ray_for(entry,corner).and_then(bounds).filter(|_|!observation.heldout)else{continue;};
                let candidate=b.with_live_scope(|b|->Result<Option<(f64,Value)>>{
                    let workspace=u64::try_from(rows.len())?.checked_mul(6144).ok_or("E_LIMIT: signed localized feature support bank")?;
                    b.reserve(workspace)?;
                    let mut fit_works=BTreeSet::new();let mut fit_lineage=BTreeSet::new();
                    let mut fit=Vec::new();let mut holdout=Vec::new();
                    let mut check_works=BTreeSet::new();let mut check_lineage=BTreeSet::new();
                    let mut location=base;
                    // The exact source fit intersection is fixed before
                    // any held-out observation may accept or veto it.
                    for (index,record) in rows.iter().enumerate().skip(seed){
                        let capture=&self.views[record.capture];
                        b.charge(u64::try_from(capture.lineage.len())?.checked_mul(64).and_then(|n|n.checked_add(128))
                            .ok_or("E_LIMIT: checked original anchor bank independence")?,c)?;
                        if capture.heldout||fit_works.contains(capture.work)||capture.lineage.iter().any(|p|fit_lineage.contains(p)){continue;}
                        let Some(ray)=ray_for(record,corner)else{continue;};
                        let Some(around)=bounds(ray)else{continue;};
                        let overlap=std::array::from_fn::<_,3,_>(|k|
                            [location[k][0].max(around[k][0]),location[k][1].min(around[k][1])]);
                        if overlap.iter().any(|[l,h]|l>h)||!possible(overlap){continue;}
                        location=overlap;fit_works.insert(capture.work);fit_lineage.extend(capture.lineage.iter().copied());
                        fit.push(json!({"originalViewOrdinal":index,"evidenceRoot":capture.root,"sourceMediaSha256":capture.original,"ray":ray.payload()}));
                    }
                    if fit.len()<self.settings.minimum_fit{return Ok(None);}
                    for record in rows{
                        let capture=&self.views[record.capture];
                        b.charge(u64::try_from(capture.lineage.len())?.checked_mul(64).and_then(|n|n.checked_add(128))
                            .ok_or("E_LIMIT: held-out localized feature bank independence")?,c)?;
                        if !capture.heldout||all_fit_works.contains(capture.work)||check_works.contains(capture.work)
                            ||capture.lineage.iter().any(|p|all_fit_lineage.contains(p)||check_lineage.contains(p)){continue;}
                        let Some(ray)=ray_for(record,corner)else{continue;};
                        let Some(around)=bounds(ray)else{continue;};
                        if (0..3).all(|k|around[k][0]<=location[k][0]&&around[k][1]>=location[k][1]){
                            check_works.insert(capture.work);check_lineage.extend(capture.lineage.iter().copied());
                            holdout.push(json!({"evidenceRoot":capture.root,"sourceMediaSha256":capture.original,"ray":ray.payload()}));
                        }
                    }
                    if holdout.len()<self.settings.minimum_check{return Ok(None);}
                    let width=location.into_iter().map(|[lo,hi]|hi-lo).sum::<f64>();
                    Ok(Some((width,json!({"triangle":face,"nearCorner":corner,"feature":label,
                        "barycentricEnclosure":location,"fitOriginals":fit,"heldoutOriginals":holdout,
                        "state":"source-localized-feature-anchor-with-independent-heldout-containment",
                        "nominalPointSubstituted":false,"canonicalMutation":false}))))
                })?;
                if let Some((width,value))=candidate{
                    if selected.as_ref().is_none_or(|(prior,_)|width<*prior){
                        let bytes=crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                        b.reserve(bytes)?;
                        if let Some((_,old))=selected.take(){
                            let hold=crate::native_program::value_bytes(&old,b.max_bytes,0)?;
                            drop(old);b.release(hold);
                        }
                        selected=Some((width,value));
                    }
                }
            }
        }
        Ok(selected.map(|(_,value)|value))
    }

    pub(super) fn finish(self,vertices:&[[f64;3]],triangles:&[[usize;3]],b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let size=u64::try_from(triangles.len())?;
        b.reserve(size.checked_mul(1280).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: semantic region native incidence")?)?;
        let mut assignments=Vec::with_capacity(triangles.len());
        let mut qualifications=Vec::with_capacity(triangles.len());
        let mut diagnostics=Vec::with_capacity(triangles.len());
        // Derivatives of any fitting bank cannot count as held-outs
        // even if the other view happened not to see this exact face.
        let mut all_fit_works=BTreeSet::new();let mut all_fit_lineage=BTreeSet::new();
        let mut index_storage=0u64;
        for view in &self.views{
            b.charge(16,c)?;
            if view.heldout{continue;}
            let bytes=u64::try_from(view.lineage.len())?.checked_add(1).and_then(|n|n.checked_mul(96))
                .ok_or("E_LIMIT: aggregate semantic fit bank authority indexes")?;
            b.reserve(bytes)?;index_storage=index_storage.checked_add(bytes).ok_or("E_LIMIT: semantic fit bank authority")?;
            all_fit_works.insert(view.work);
            for &pin in &view.lineage{b.charge(48,c)?;all_fit_lineage.insert(pin);}
        }
        for (face,rows) in self.rows.iter().enumerate(){
            b.charge(64,c)?;
            let (state,label,fit,check,coverage)=self.qualify(rows,&all_fit_works,&all_fit_lineage,b,c)?;
            assignments.push(label);qualifications.push(state);
            b.reserve(u64::try_from(rows.len())?.checked_mul(6144).and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: retained semantic correspondence diagnostics")?)?;
            let actual=rows.iter().map(|record|{
                let view=&self.views[record.capture];
                let kind=match record.vote{
                    Vote::Supported(id,stats)=>json!({"state":"full-corner-support","feature":id,
                        "pixels":stats.pixels,"minimumRegisteredConfidence":stats.min_confidence,
                        "matchedCornerRays":stats.corners.map(|locator|locator.map(Locator::payload))}),
                    Vote::Incomplete(id,stats)=>json!({"state":"partial-face-support","feature":id,
                        "pixels":stats.pixels,"minimumRegisteredConfidence":stats.min_confidence,
                        "matchedCornerRays":stats.corners.map(|locator|locator.map(Locator::payload))}),
                    Vote::Mixed=>json!({"state":"mixed-registered-features"}),
                };
                json!({"root":view.root,"sourceMediaSha256":view.original,
                    "partition":if view.heldout{"heldout"}else{"fit"},"observation":kind})
            }).collect::<Vec<_>>();
            diagnostics.push(json!({"face":face,"state":state,"fitIndependentViews":fit,"heldoutIndependentViews":check,"independentCornerCoverageMasks":coverage,"views":actual}));
        }
        // A temporary second edge use never retires the original
        // incidence: a third (nonmanifold) face must still be detected.
        let (edges,adjacency)=original_edge_incidence(triangles,vertices.len(),b,c)?;
        if let Some(policy)=self.settings.recovery{
            neighborhood::resolve(&self,policy,vertices,triangles,&adjacency,&all_fit_works,&all_fit_lineage,
                &mut assignments,&mut qualifications,&mut diagnostics,b,c)?;
        }
        let mut assigned_regions=vec![None;assignments.len()];let mut regions=Vec::new();
        for seed in 0..assignments.len(){
            b.charge(8,c)?;
            let Some(label)=assignments[seed].filter(|_|assigned_regions[seed].is_none())else{continue;};
            let region=seed;let mut pending=vec![seed];let mut faces=Vec::new();assigned_regions[seed]=Some(region);
            while let Some(face)=pending.pop(){
                b.charge(24,c)?;faces.push(face);
                for neighbor in adjacency[face].into_iter().flatten(){
                    if assignments[neighbor]==Some(label)&&assigned_regions[neighbor].is_none(){
                        assigned_regions[neighbor]=Some(region);pending.push(neighbor);
                    }
                }
            }
            let extent=u64::try_from(faces.len())?;
            b.charge(extent.checked_mul(u64::from(u64::BITS-extent.leading_zeros())+1).ok_or("E_LIMIT: connected semantic face ordering")?,c)?;
            faces.sort_unstable();
            let mut observed_link=Value::Null;
            for &face in &faces{
                for record in &self.rows[face]{
                    b.charge(32,c)?;
                    let capture=&self.views[record.capture];
                    if capture.heldout{continue;}
                    let support=match record.vote{
                        Vote::Supported(id,stats)=>Some((id,stats)),
                        Vote::Incomplete(id,stats) if self.settings.complementary_coverage&&stats.pixels>=self.settings.minimum_pixels=>Some((id,stats)),
                        _=>None,
                    };
                    if let Some((id,stats))=support{
                        if id!=label{continue;}
                        if let Some(ray)=stats.corners.into_iter().flatten().next(){
                            b.reserve(3072)?;
                            observed_link=json!({"feature":label,
                                "locator":{"triangle":face,"barycentric":ray.barycentric,"barycentricEnclosure":ray.bounds},
                                "observedPeer":{"evidenceRoot":capture.root,"sourceMediaSha256":capture.original,"ray":ray.payload()},
                                "scope":"actual fit observation on an independently heldout-supported native region; no canonical feature assignment"});
                            break;
                        }
                    }
                }
                if !observed_link.is_null(){break;}
            }
            let mut linked=Value::Null;
            if self.settings.corroborate{
                for &face in &faces{
                    if let Some(corroborated)=self.localized_corroboration(face,label,&all_fit_works,&all_fit_lineage,b,c)?{
                        linked=corroborated;break;
                    }
                }
            }
            regions.push(json!({"regionSeedFace":region,"feature":label,"faces":faces,"correspondenceCandidate":observed_link,
                "independentLocalizedAnchor":linked}));
        }
        let boundaries=region_boundaries(&edges,vertices,&assignments,&assigned_regions,&qualifications,b,c)?;
        drop((all_fit_works,all_fit_lineage));b.release(index_storage);
        let faces=(0..assignments.len()).map(|face|assignments[face].map(|feature|{
            let mut row=json!({"face":face,"feature":feature,"regionSeedFace":assigned_regions[face],"sourceQualification":qualifications[face]});
            if let Some(proof)=diagnostics[face].get("measuredNeighborhoodRecovery"){
                row["measuredNeighborhoodRecovery"]=proof.clone();
            }
            row
        })).collect::<Vec<_>>();
        let supported=assigned_regions.iter().filter(|v|v.is_some()).count();
        Ok(json!({"schema":"asterion.character-visible-surface-semantics/1","layer":self.settings.layer,"characterForm":self.settings.form,
            "state":if supported==0{"unresolved"}else if supported==assignments.len(){"all-faces-supported"}else{"partially-supported"},
            "faceAssignments":faces,"regions":regions,"faceObservations":diagnostics,"regionBoundaryGraph":boundaries,"canonicalMutation":false,
            "scope":"signed observed semantic supports reconciled by actual visibility over the inferred hull; unobserved classification remains unknown"}))
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn actual_typed_boundary_keeps_both_directions_and_never_accepts_a_third_incident_face(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let vertices=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,-1.,0.]];
        let triangles=[[0,1,2],[1,0,3]];
        let (edges,_)=original_edge_incidence(&triangles,vertices.len(),&mut b,&c).unwrap();
        let graph=region_boundaries(&edges,&vertices,&[Some("hand"),Some("sleeve")],
            &[Some(0),Some(1)],&["fitted","heldout"],&mut b,&c).unwrap();
        for face in 0..2{
            let rows=graph["indexedByRegionSeedFace"][face]["originalIndexedBoundary"].as_array().unwrap();
            let adjacent=rows.iter().find(|row|row["relation"]=="independently-supported-shared-feature-edge").unwrap();
            assert_eq!(adjacent["originalOrientedEdge"],if face==0{json!([0,1])}else{json!([1,0])});
            assert_eq!(adjacent["otherRegionSeedFace"],1-face);
            assert!(adjacent["metricLengthEnclosureMetres"][0].as_f64().unwrap()<=1.);
        }
        assert!(original_edge_incidence(&[[0,1,2],[1,0,3],[0,1,4]],5,&mut b,&c).is_err());
    }

    #[test]
    fn complementary_corner_rays_need_full_fit_and_heldout_coverage_and_disjoint_original_lineage(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let layer=json!("surface");
        let run=|complement:bool,reuse:bool,b:&mut Budget|->Value{
            let policy=json!({"characterForm":"form","layers":{"surface":{"features":{"eye":"char:eye"}}},
                "minimumPixelsPerFacePerView":3,"minimumFitViews":2,"minimumHeldoutViews":2,
                "minimumRegisteredConfidence":0.8,"allowComplementaryIndependentCoverage":complement});
            let sources=(0..4).map(|i|json!({"sourceWork":format!("work-{i}"),
                "captureLineage":[format!("lineage-{}",if reuse&&i==3{1}else{i})]})).collect::<Vec<_>>();
            let mut collector=Collector::new(Settings::read(&policy,&layer).unwrap(),1,b).unwrap();
            let sample=json!({"semanticLayers":{"surface":{"state":"registered-visible-feature","feature":"eye","confidence":0.95}}});
            for (i,source) in sources.iter().enumerate(){
                let mut votes=PixelVotes::new();
                for pixel in 0..3{
                    let corner=if i%2==0{pixel%2}else{2};
                    let bounds=std::array::from_fn(|axis|if axis==corner{[0.59,0.61]}else{[0.19,0.21]});
                    let ray=Locator{pixel:[i,pixel],barycentric:None,bounds,shell_depth:[1.,1.],observed_depth:[1.,1.]};
                    votes.add(0,collector.settings().observation(&sample).unwrap().unwrap(),1<<corner,Some(ray),b,&c).unwrap();
                }
                collector.retain(source,["a","b","c","d"][i],["A","B","C","D"][i],i>=2,votes,b,&c).unwrap();
            }
            collector.finish(&[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],&[[0,1,2]],b,&c).unwrap()
        };
        let supported=run(true,false,&mut b);
        assert_eq!(supported["faceAssignments"][0]["sourceQualification"],"inferred-complementary-heldout-supported-feature");
        assert_eq!(supported["faceObservations"][0]["independentCornerCoverageMasks"],json!([7,7]));
        assert_eq!(supported["regions"][0]["correspondenceCandidate"]["observedPeer"]["evidenceRoot"],"a");
        assert!(run(false,false,&mut b)["faceAssignments"][0].is_null());
        let reused=run(true,true,&mut b);
        assert!(reused["faceAssignments"][0].is_null());
        assert_eq!(reused["faceObservations"][0]["independentCornerCoverageMasks"],json!([7,3]));
    }

    #[test]
    fn typed_regions_only_merge_shared_edges_and_keep_heldout_conflicts_unresolved(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let policy=json!({"characterForm":"exact-form-1","layers":{"surface":{"features":{"cloak":"char:feature-1","clasp":"char:feature-2"}}},
            "minimumPixelsPerFacePerView":3,"minimumFitViews":2,"minimumHeldoutViews":1,"minimumRegisteredConfidence":0.8,
            "corroborateLocalizedFeatureAnchors":true});
        let layer=json!("surface");let settings=Settings::read(&policy,&layer).unwrap();
        let triangles=[[0,1,2],[2,1,3],[2,4,5],[3,1,6]];
        let mut collector=Collector::new(settings,triangles.len(),&mut b).unwrap();
        let sources=[json!({"sourceWork":"fit-a","captureLineage":["camera-a"]}),
            json!({"sourceWork":"fit-b","captureLineage":["camera-b"]}),
            json!({"sourceWork":"check","captureLineage":["camera-c"]})];
        for i in 0..3{
            let mut votes=PixelVotes::new();
            for face in 0..4{
                let feature=if i==2&&face==3{"clasp"}else{"cloak"};
                let sample=json!({"semanticLayers":{"surface":{"state":"registered-visible-feature","feature":feature,"confidence":0.95}}});
                let observation=collector.settings().observation(&sample).unwrap().unwrap();
                for corner in 0..3{
                    let center=std::array::from_fn(|axis|if axis==corner{0.6}else{0.2});
                    let bounds=std::array::from_fn(|axis|if axis==corner{[0.59,0.61]}else{[0.19,0.21]});
                    let locator=Locator{pixel:[face+corner,i],barycentric:Some(center),bounds,
                        shell_depth:[2.49,2.51],observed_depth:[2.48,2.52]};
                    votes.add(face,observation,1<<corner,Some(locator),&mut b,&c).unwrap();
                }
            }
            collector.retain(&sources[i],["fit-a","fit-b","check"][i],["original-a","original-b","original-c"][i],i==2,votes,&mut b,&c).unwrap();
        }
        let positions=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[1.,1.,0.],[-1.,1.,0.],[0.,2.,0.],[2.,1.,0.]];
        let result=collector.finish(&positions,&triangles,&mut b,&c).unwrap();
        assert_eq!(result["state"],"partially-supported");
        assert_eq!(result["regions"][0]["feature"],"char:feature-1");
        assert_eq!(result["regions"][0]["faces"],json!([0,1]));
        assert_eq!(result["regions"][1]["faces"],json!([2]));
        assert_eq!(result["regions"][0]["correspondenceCandidate"]["observedPeer"]["evidenceRoot"],"fit-a");
        assert_eq!(result["regions"][0]["correspondenceCandidate"]["observedPeer"]["ray"]["pixel"],json!([0,0]));
        assert_eq!(result["regions"][0]["correspondenceCandidate"]["locator"]["barycentricEnclosure"][0],json!([0.59,0.61]));
        let anchor=&result["regions"][0]["independentLocalizedAnchor"];
        assert_eq!(anchor["state"],"source-localized-feature-anchor-with-independent-heldout-containment");
        assert_eq!(anchor["fitOriginals"].as_array().unwrap().len(),2);
        assert_eq!(anchor["heldoutOriginals"][0]["evidenceRoot"],"check");
        assert_eq!(anchor["nominalPointSubstituted"],false);
        assert!(result["faceAssignments"][3].is_null());
        assert_eq!(result["faceObservations"][3]["state"],"conflicting-heldout-features");
        let graph=&result["regionBoundaryGraph"]["indexedByRegionSeedFace"];
        let links=graph[0]["originalIndexedBoundary"].as_array().unwrap();
        assert!(links.iter().any(|v|v["relation"]=="borders-unresolved-native-face"&&v["otherNativeFace"]==3));
        assert!(!links.iter().any(|v|v["otherRegionSeedFace"]==2));
        assert_eq!(result["canonicalMutation"],false);
        let diffuse=json!({"colorSpace":"linear-srgb","faceMaterials":[0,null,null,null],
            "materials":[{"model":"piecewise-constant-diffuse-albedo","linearRgb":[0.1,0.2,0.3]}]});
        let study=surface_studies(&json!([0]),&result,&diffuse,&positions,&triangles,"observed-pose","source-shell",4,&mut b,&c).unwrap();
        let measured=&study["regions"][0];
        assert_eq!(measured["originalNativeFaces"],json!([0,1]));
        assert_eq!(measured["mesh"]["components"][0]["triangles"],json!([[0,1,2],[2,1,3]]));
        assert_eq!(measured["originalIndependentlyFittedDiffuseMaterials"],json!([0,null]));
        assert_eq!(measured["mesh"]["components"][0]["faceMaterials"],json!([1,0]));
    }
}
