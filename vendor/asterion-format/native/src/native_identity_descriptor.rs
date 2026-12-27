//! Expand the actual reviewed subject feature space with independently
//! acquired nonlinear coordinates. Each coordinate has a real fit-only
//! original anchor and learned same/different-identity response boundary.
//! Sparse descriptors avoid materializing inactive coordinate values. A
//! held-out original, its review, or its label can never become an anchor.
use super::{Budget,Result,Value,json,weighted,Sample,identity};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

#[path="native_descriptor_neighborhood.rs"]mod neighborhood;

const SCHEMA:&str="asterion.e08-reviewed-descriptor/1";
struct Anchor{direction:Vec<f64>,boundary:f64,gain:f64,identity:String,source:String}
type Sparse=Vec<(usize,f64)>;
fn dot(a:&[f64],z:&[f64])->f64{a.iter().zip(z).map(|(x,y)|x*y).sum::<f64>().clamp(-1.,1.)}
fn descriptor_indexed(x:&[f64],anchors:&[Anchor],tree:Option<&neighborhood::SupportTree>,b:&mut Budget,c:&AtomicBool)->Result<Option<Sparse>>{
    let mut sparse=Vec::new();
    if let Some(tree)=tree{
        tree.collect(x,anchors,&mut sparse,b,c)?;
        // Restore the exact input coordinate order before summation; the
        // spatial traversal order must not alter numerical ties.
        let n=sparse.len();if n>1{b.charge(n as u64*(u64::from(usize::BITS-(n-1).leading_zeros())+1),c)?;}
        sparse.sort_unstable_by_key(|v|v.0);
    }else{
        for(i,a)in anchors.iter().enumerate(){
            b.charge(x.len()as u64+1,c)?;
            let value=(dot(x,&a.direction)-a.boundary).max(0.)*a.gain;
            if value>0.{b.reserve(16)?;sparse.push((i,value));}
        }
    }
    let squares=sparse.iter().map(|(_,value)|value*value).sum::<f64>();
    if squares==0.||!squares.is_finite(){b.release(sparse.len()as u64*16);return Ok(None);}
    let norm=squares.sqrt();for (_,x)in &mut sparse{*x/=norm;}
    Ok(Some(sparse))
}
fn descriptor(x:&[f64],anchors:&[Anchor],b:&mut Budget,c:&AtomicBool)->Result<Option<Sparse>>{
    descriptor_indexed(x,anchors,None,b,c)
}
fn similarity(a:&Sparse,z:&Sparse,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let(mut i,mut j,mut value)=(0,0,0.);while i<a.len()&&j<z.len(){
        b.charge(1,c)?;match a[i].0.cmp(&z[j].0){
            std::cmp::Ordering::Less=>i+=1,std::cmp::Ordering::Greater=>j+=1,
            std::cmp::Ordering::Equal=>{value+=a[i].1*z[j].1;i+=1;j+=1;}
        }
    }Ok(value.clamp(0.,1.))
}
fn anchors(train:&BTreeMap<&str,Vec<&Sample<'_>>>,weights:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<Anchor>>{
    let mut rows=Vec::new();for(&id,samples)in train{for row in samples{
        b.reserve(row.embedding.len()as u64*8+128)?;let mut x=row.embedding.to_vec();
        if weighted(&mut x,weights)?{rows.push((id,row.source,x));}
    }}
    let neighborhoods=neighborhood::all(&rows,b,c)?;
    let mut result=Vec::new();
    let mut source_counts=BTreeMap::<(&str,&str),usize>::new();
    let mut class_groups=BTreeMap::<&str,BTreeSet<&str>>::new();
    for (id,source,_) in &rows{
        b.charge(1,c)?;
        if !source_counts.contains_key(&(*id,*source)){b.reserve(128)?;}
        *source_counts.entry((*id,*source)).or_default()+=1;
        class_groups.entry(*id).or_default().insert(*source);
    }
    for((id,source,x),(same,other))in rows.iter().zip(neighborhoods){
        let (Some(same),Some(other))=(same,other)else{continue;};
        if same<=other{continue;}
        // This coordinate is supported by a different exact original of
        // its own identity and a contrast from another identity. Ambiguous
        // anchors remain in the base bank; no character is excluded.
        let boundary=(same+other)*0.5;
        let gain=((same-other)/(class_groups[id].len()as f64*source_counts[&(*id,*source)]as f64)).sqrt();
        b.reserve(x.len()as u64*8+source.len()as u64+id.len()as u64+128)?;
        result.push(Anchor{direction:x.clone(),boundary,gain,identity:(*id).to_owned(),source:(*source).to_owned()});
    }
    Ok(result)
}
/// Transpose fit-only sparse descriptors once. A query visits only the
/// posting lists of its nonzero learned coordinates, not every retained
/// original descriptor or every character. All positive scores remain
/// exact, including ties at the priority frontier.
fn inverted(bank:&BTreeMap<&str,Vec<Sparse>>,source_groups:&BTreeMap<&str,Vec<&str>>,count:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.reserve(count as u64*24)?;
    let mut postings=vec![Vec::<Value>::new();count];
    let mut roster=Vec::new();
    for(id,rows)in bank{
        let ordinal=roster.len();let groups=source_groups.get(id).filter(|g|g.len()==rows.len()).ok_or("E_EVIDENCE: exact descriptor view groups")?;
        roster.push(json!({"identity":id,"views":rows.len(),"sourceGroups":groups}));
        for(view,row)in rows.iter().enumerate(){for &(axis,n)in row{
            b.charge(1,c)?;b.reserve(128)?;
            postings[axis].push(json!([ordinal,view,n]));
        }}
    }
    Ok(json!({"roster":roster,"postings":postings}))
}
fn rank_index(index:&Value,query:&Sparse,dimensions:usize,frontier:usize,corroborated:bool,b:&mut Budget,c:&AtomicBool)->Result<Vec<(String,f64)>>{
    let roster=index["roster"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact descriptor roster")?;
    let postings=index["postings"].as_array().filter(|v|v.len()==dimensions).ok_or("E_SHAPE: fitted descriptor postings")?;
    if frontier==0||frontier>roster.len(){return Err("E_EVIDENCE: assessed descriptor frontier".into());}
    let mut seen=BTreeSet::new();
    let mut names=Vec::new();let mut views=Vec::new();let mut groups=Vec::<Vec<&str>>::new();
    for row in roster{
        b.charge(1,c)?;
        let name=row["identity"].as_str().filter(|v|identity(v)&&seen.insert(*v)).ok_or("E_SCOPE: unique descriptor class")?;
        let n=row["views"].as_u64().filter(|v|*v>0).ok_or("E_EVIDENCE: descriptor class examples")?;
        b.reserve(64+name.len()as u64)?;names.push(name);views.push(n);
        if corroborated{
            let values=row["sourceGroups"].as_array().filter(|v|v.len()as u64==n)
                .ok_or("E_EVIDENCE: descriptor group for every retained view")?;
            let values=values.iter().map(|v|v.as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit()))
                .ok_or("E_EVIDENCE: exact descriptor source group")).collect::<std::result::Result<Vec<_>,_>>()?;
            if values.iter().copied().collect::<BTreeSet<_>>().len()<2{return Err("E_EVIDENCE: independent descriptor source groups".into());}
            b.reserve(n.checked_mul(16).ok_or("E_LIMIT: descriptor source groups")?)?;groups.push(values);
        }
    }
    let mut accum=BTreeMap::<(usize,u64),f64>::new();
    for &(axis,value)in query{
        let rows=postings.get(axis).and_then(Value::as_array).ok_or("E_SHAPE: indexed learned coordinate")?;
        let mut previous=None;
        for row in rows{
            b.charge(1,c)?;
            let id=usize::try_from(row[0].as_u64().ok_or("E_SHAPE: descriptor posting class")?)?;
            let view=row[1].as_u64().filter(|v|views.get(id).is_some_and(|n|v<n)).ok_or("E_SHAPE: descriptor posting view")?;
            let n=row[2].as_f64().filter(|n|n.is_finite()&&*n>0.&&*n<=1.).ok_or("E_NUMERIC: descriptor posting value")?;
            let key=(id,view);
            if previous.is_some_and(|old|old>=key){return Err("E_INTEGRITY: duplicate or reordered descriptor posting".into());}previous=Some(key);
            if !accum.contains_key(&key){b.reserve(64)?;}
            *accum.entry(key).or_default()+=value*n;
        }
    }
    let mut best=BTreeMap::<usize,f64>::new();
    let mut per_group=BTreeMap::<(usize,&str),f64>::new();
    for ((id,view),value)in accum{
        if !value.is_finite()||value>1.+1e-8{return Err("E_NUMERIC: learned descriptor dot product".into());}
        if corroborated{
            let group=groups[id][usize::try_from(view)?];
            if !per_group.contains_key(&(id,group)){b.reserve(128)?;}
            let v=per_group.entry((id,group)).or_default();*v=(*v).max(value.clamp(0.,1.));
        }else{let v=best.entry(id).or_default();*v=(*v).max(value.clamp(0.,1.));}
    }
    if corroborated{
        let mut first=BTreeMap::<usize,f64>::new();
        for ((id,_),value) in per_group{
            let top=first.entry(id).or_default();
            let second=best.entry(id).or_default();
            if value>*top{*second=*top;*top=value;}else if value>*second{*second=value;}
        }
    }
    let mut scores=best.into_iter().map(|(id,score)|(names[id].to_owned(),score)).collect::<Vec<_>>();
    scores.sort_by(|a,z|z.1.total_cmp(&a.1).then_with(||a.0.cmp(&z.0)));
    let limit=scores.get(frontier-1).map(|v|v.1).unwrap_or(0.);
    scores.retain(|(_,score)|*score>=limit&&*score>0.);Ok(scores)
}

pub(super) fn fit(train:&BTreeMap<&str,Vec<&Sample<'_>>>,held:&[(&Sample<'_>,usize,usize,usize)],weights:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let anchors=anchors(train,weights,b,c)?;
        let classes=anchors.iter().map(|a|a.identity.as_str()).collect::<BTreeSet<_>>();
        let mut receipt=json!({"schema":SCHEMA,"state":"insufficient-fit-evidence","descriptorDimension":anchors.len(),
            "activeRepresentation":"sparse-supervised-angular-landmarks","sourceDisjoint":true,"confidenceCalibrated":false,
            "canonicalWrite":false,"exclusionAuthority":false,"qualityAccepted":false});
        if classes.len()<2{return Ok(receipt);}
        let before_tree=b.live_bytes;
        let support=neighborhood::SupportTree::build(&anchors,b,c)?;
        let tree_bytes=b.live_bytes.saturating_sub(before_tree);
        receipt["fitProjection"]=json!(if support.is_some(){"exact-angular-support-tree"}else{"streaming-exact-coordinates"});
        let mut bank=BTreeMap::<&str,Vec<Sparse>>::new();
        let mut source_groups=BTreeMap::<&str,Vec<&str>>::new();
        for(&id,samples)in train{for row in samples{
            let mut x=row.embedding.to_vec();if !weighted(&mut x,weights)?{continue;}
            if let Some(projected)=descriptor_indexed(&x,&anchors,support.as_ref(),b,c)?{b.reserve(128)?;bank.entry(id).or_default().push(projected);source_groups.entry(id).or_default().push(row.source);}
        }}
        // Coverage must match the complete fitted identity roster. A
        // specialist lacking representation of a class cannot replace it.
        if bank.len()!=train.len(){receipt["state"]=json!("incomplete-fit-roster");return Ok(receipt);}
        let can_corroborate=source_groups.values().all(|g|g.iter().copied().collect::<BTreeSet<_>>().len()>=2);
        let mut sources=BTreeMap::<&str,(bool,bool)>::new();let mut held_classes=BTreeSet::new();let mut frontier=0usize;
        let mut corroborated_sources=BTreeMap::<&str,(bool,bool)>::new();let mut corroborated_frontier=0usize;
        for &(row,raw,baseline,diagonal) in held{
            let mut x=row.embedding.to_vec();if !weighted(&mut x,weights)?{continue;}
            let searched=descriptor_indexed(&x,&anchors,support.as_ref(),b,c)?;
            let source=sources.entry(row.source).or_default();held_classes.insert(row.identity);
            let Some(searched)=searched else{source.0=true;corroborated_sources.entry(row.source).or_default().0=true;continue;};
            let mut scores=BTreeMap::<&str,f64>::new();
            let mut corroborated_scores=BTreeMap::<&str,f64>::new();
            for(&id,rows)in &bank{
                let mut best=0_f64;let mut groups=BTreeMap::<&str,f64>::new();
                for (i,z) in rows.iter().enumerate(){
                    let score=similarity(&searched,z,b,c)?;best=best.max(score);
                    if can_corroborate{
                        let group=source_groups[id][i];
                        if !groups.contains_key(group){b.reserve(128)?;}
                        let old=groups.entry(group).or_default();*old=(*old).max(score);
                    }
                }
                scores.insert(id,best);
                if can_corroborate{
                    let(mut first,mut second)=(0_f64,0_f64);
                    for &score in groups.values(){if score>first{second=first;first=score;}else{second=second.max(score);}}
                    corroborated_scores.insert(id,second);b.release(groups.len()as u64*128);
                }
            }
            b.release(searched.len()as u64*16);
            let own=*scores.get(row.identity).ok_or("E_EVIDENCE: exact fit descriptor roster")?;
            let rank=1+scores.iter().filter(|(id,value)|**id!=row.identity&&**value>=own).count();
            frontier=frontier.max(rank);
            source.0|=rank>raw||rank>baseline||rank>diagonal;
            source.1|=rank<diagonal;
            if can_corroborate{
                let own=corroborated_scores[row.identity];
                let next=1+corroborated_scores.iter().filter(|(id,value)|**id!=row.identity&&**value>=own).count();
                let outcome=corroborated_sources.entry(row.source).or_default();
                outcome.0|=own<=0.||next>raw||next>baseline||next>diagonal||next>rank;
                outcome.1|=next<diagonal&&next<rank;
                corroborated_frontier=corroborated_frontier.max(next);
            }
        }
        drop(support);b.release(tree_bytes);
        let regressed=sources.values().filter(|v|v.0).count();let improved=sources.values().filter(|v|!v.0&&v.1).count();
        receipt["heldOutOriginals"]=json!(sources.len());receipt["heldOutIdentities"]=json!(held_classes.len());
        receipt["regressedOriginals"]=json!(regressed);receipt["improvedOriginals"]=json!(improved);
        let corroborated_gains=corroborated_sources.values().filter(|v|!v.0&&v.1).count();
        let corroborated=can_corroborate&&corroborated_gains>0&&corroborated_sources.values().all(|v|!v.0);
        receipt["sourceCorroboratedDescriptor"]=json!(corroborated);
        receipt["sourceCorroborationImprovedGroups"]=json!(corroborated_gains);
        receipt["heldOutRecallFrontier"]=json!(if corroborated{corroborated_frontier}else{frontier});
        receipt["assessment"]=json!("exact source-disjoint reviewed-original ranking against raw, population and diagonal geometry");
        if held_classes.len()<2||(!corroborated&&(regressed>0||improved==0)){receipt["state"]=json!("unresolved-retrieval-gain");return Ok(receipt);}
        if corroborated{
            receipt["nearestViewImprovedOriginals"]=json!(improved);
            receipt["nearestViewRegressedOriginals"]=json!(regressed);
            receipt["improvedOriginals"]=json!(corroborated_gains);
            receipt["regressedOriginals"]=json!(0);
        }
        receipt["state"]=json!("qualified-descriptor-priority");
        receipt["learnedCoordinateValues"]=json!((anchors.len()as u64).checked_mul(weights.len()as u64+2).ok_or("E_LIMIT: fitted descriptor capacity")?);
        receipt["storedNonzeroFitCoordinates"]=json!(bank.values().flatten().map(|z|z.len()as u64).try_fold(0u64,|sum,n|sum.checked_add(n).ok_or("E_LIMIT: fitted sparse descriptor capacity"))?);
        receipt["baseFeatureDimension"]=json!(weights.len());
        receipt["weights"]=json!(weights);
        receipt["anchors"]=json!(anchors.iter().map(|a|json!({"direction":a.direction,"boundary":a.boundary,"gain":a.gain,"identity":a.identity,"source":a.source})).collect::<Vec<_>>());
        receipt["fitIndex"]=inverted(&bank,&source_groups,anchors.len(),b,c)?;
        Ok(receipt)
    })
}
/// Query the exact held-out-assessed descriptor; these results are only
/// additional priority candidates for existing K07/K01 comparison.
pub(super) fn retrieve(model:&Value,embedding:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<(String,f64)>>{
    if model["state"]!="qualified-descriptor-priority"{return Ok(Vec::new());}
    if model["schema"]!=SCHEMA||model["confidenceCalibrated"]!=false||model["canonicalWrite"]!=false
        ||model["exclusionAuthority"]!=false||model["sourceDisjoint"]!=true{return Err("E_SCOPE: exact uncalibrated descriptor authority".into());}
    b.with_live_scope(|b|{
        let weights=super::vector(&model["weights"])?;let mut x=embedding.to_vec();
        if !weighted(&mut x,&weights)?{return Ok(Vec::new());}
        let rows=model["anchors"].as_array().filter(|r|!r.is_empty()&&model["descriptorDimension"].as_u64()==Some(r.len()as u64))
            .ok_or("E_SHAPE: fitted nonlinear descriptor coordinates")?;
        let mut anchors=Vec::new();for row in rows{
            let direction=super::vector(&row["direction"])?;
            let boundary=row["boundary"].as_f64().filter(|v|v.is_finite()&&(-1.0..1.0).contains(v)).ok_or("E_NUMERIC: learned angular response boundary")?;
            let gain=row["gain"].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or("E_NUMERIC: learned response gain")?;
            let identity=row["identity"].as_str().filter(|v|identity(v)).ok_or("E_SCOPE: learned anchor class")?;
            let source=row["source"].as_str().filter(|v|v.len()==64&&v.bytes().all(|v|v.is_ascii_hexdigit())).ok_or("E_SCOPE: learned anchor original")?;
            if direction.len()!=x.len()||(direction.iter().map(|v|v*v).sum::<f64>()-1.).abs()>1e-8{return Err("E_SHAPE: exact feature edition descriptor".into());}
            b.reserve(direction.len()as u64*8+256)?;anchors.push(Anchor{direction,boundary,gain,identity:identity.to_owned(),source:source.to_owned()});
        }
        let Some(query)=descriptor(&x,&anchors,b,c)?else{return Ok(Vec::new());};
        let roster=model["fitIndex"]["roster"].as_array().ok_or("E_EVIDENCE: fitted descriptor roster")?;
        let ids=roster.iter().filter_map(|row|row["identity"].as_str()).collect::<BTreeSet<_>>();
        if anchors.iter().any(|a|!ids.contains(a.identity.as_str())){return Err("E_EVIDENCE: anchor outside descriptor class roster".into());}
        let frontier=usize::try_from(model["heldOutRecallFrontier"].as_u64().ok_or("E_EVIDENCE: assessed descriptor frontier")?)?;
        rank_index(&model["fitIndex"],&query,anchors.len(),frontier,model["sourceCorroboratedDescriptor"]==true,b,c)
    })
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn learns_expanded_sparse_geometry_and_qualifies_against_independent_queries()->Result<()>{
        let training=[
            [[0.810678,0.025747,-0.584926],[-0.108276,0.534235,-0.838373],[-0.515389,-0.550851,-0.656458],[-0.008808,0.687750,-0.725894]],
            [[0.235344,-0.706357,-0.667587],[0.202110,0.672890,0.711597],[0.337494,-0.221975,0.914781],[0.388248,0.849392,0.357488]],
            [[-0.023771,-0.758845,-0.650837],[-0.455427,0.491949,0.742005],[-0.262035,0.496744,0.827395],[-0.384490,-0.210421,0.898827]]];
        let held=[[0.089393,-0.347727,-0.933325],[0.342048,0.904764,0.253782],[-0.530374,-0.713692,0.457544]];
        // Exact fixture vectors from independent simulated originals, not
        // a claim of real artwork or device quality.
        let ids=["CH1","CH2","CH3"];
        let fit_sources=(0..12).map(|i|format!("1{i:063x}")).collect::<Vec<_>>();
        let hold_sources=(0..3).map(|i|format!("4{i:063x}")).collect::<Vec<_>>();
        let samples=training.iter().enumerate().flat_map(|(j,rows)|rows.iter().enumerate().map({
            let sources=&fit_sources;
            move|(k,x)|Sample{identity:ids[j],source:&sources[j*4+k],embedding:x}
        })).collect::<Vec<_>>();
        let held_samples=held.iter().enumerate().map(|(i,x)|Sample{identity:ids[i],source:&hold_sources[i],embedding:x}).collect::<Vec<_>>();
        let mut train=BTreeMap::<&str,Vec<&Sample<'_>>>::new();
        for row in &samples{train.entry(row.identity).or_default().push(row);}
        let mut independent=Vec::new();
        for row in &held_samples{
            let scores=train.iter().map(|(&id,rows)|(id,rows.iter().map(|r|dot(row.embedding,r.embedding)).fold(-2.,f64::max))).collect::<BTreeMap<_,_>>();
            let rank=1+scores.iter().filter(|(id,score)|**id!=row.identity&&**score>=scores[row.identity]).count();
            independent.push((row,rank,rank,rank));
        }
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let model=fit(&train,&independent,&[1.,1.,1.],&mut b,&cancel)?;
        assert_eq!(model["state"],"qualified-descriptor-priority","{model}");
        assert!(model["descriptorDimension"].as_u64().unwrap()>3);
        assert!(model["improvedOriginals"].as_u64().unwrap()>0);
        assert_eq!(model["regressedOriginals"],0);
        assert!(model["anchors"].as_array().unwrap().iter().all(|r|!hold_sources.contains(&r["source"].as_str().unwrap().to_owned())));
        for row in &held_samples{
            let result=retrieve(&model,row.embedding,&mut b,&cancel)?;
            assert_eq!(result[0].0,row.identity);
        }
        assert_eq!(model["confidenceCalibrated"],false);assert_eq!(model["canonicalWrite"],false);
        let insufficient=fit(&train,&[],&[1.,1.,1.],&mut b,&cancel)?;
        assert_ne!(insufficient["state"],"qualified-descriptor-priority");
        assert!(retrieve(&insufficient,held_samples[0].embedding,&mut b,&cancel)?.is_empty());
        Ok(())
    }
    #[test]fn sparse_source_corroboration_cannot_count_repeated_same_group_as_second_support(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let g=|n:char|n.to_string().repeat(64);
        let index=json!({"roster":[{"identity":"CH1","views":2,"sourceGroups":[g('1'),g('2')]},
            {"identity":"CH2","views":3,"sourceGroups":[g('3'),g('3'),g('5')]}],
            "postings":[[[0,0,0.8],[0,1,0.75],[1,0,0.99],[1,1,0.97],[1,2,0.1]]]});
        let q=vec![(0,1.)];
        let nearest=rank_index(&index,&q,1,1,false,&mut b,&c).unwrap();
        let corroborated=rank_index(&index,&q,1,1,true,&mut b,&c).unwrap();
        assert_eq!(nearest[0].0,"CH2");
        assert_eq!(corroborated[0],("CH1".into(),0.75));
    }
    #[test]fn exact_sparse_support_tree_matches_streamed_coordinates(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,10_000_000);
        let mut anchors=Vec::new();
        for i in 0..192{
            let mut direction=vec![0.;8];direction[i%8]=1.;direction[(i+1)%8]=(i/8)as f64*0.001;
            let _=super::super::normalize(&mut direction);
            anchors.push(Anchor{direction,boundary:0.95,gain:0.8,identity:"CH1".into(),source:format!("{i:064x}")});
        }
        let tree=neighborhood::SupportTree::build(&anchors,&mut b,&c).unwrap().unwrap();
        for axis in 0..8{
            let mut x=vec![0.;8];x[axis]=1.;
            let indexed=descriptor_indexed(&x,&anchors,Some(&tree),&mut b,&c).unwrap();
            let streamed=descriptor(&x,&anchors,&mut b,&c).unwrap();
            assert_eq!(indexed,streamed);
        }
    }

}
