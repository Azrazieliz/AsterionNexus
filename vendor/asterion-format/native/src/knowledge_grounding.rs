//! Automatic construction evidence for the existing semantic reasoner.
//! Scopes are content-specific. No hypothesis becomes a canonical identity.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value,Map};

struct Grounding{
    scope:String,
    signatures:Map<String,Value>,
    facts:Vec<Value>,
    hypotheses:usize,
    held:u64,
}
impl Grounding{
    fn add(&mut self,predicate:&str,terms:&[(&str,Value)],sources:Vec<&str>,hypothesis:bool,b:&mut Budget<'_>)->Result<()>{
        b.branch()?;
        let types=json!(terms.iter().map(|(kind,_)|kind).collect::<Vec<_>>());
        let name=format!("projection.{predicate}");
        if self.signatures.get(&name).is_some_and(|v|v!=&types){return Err("E_TYPE: incompatible observation roles".into())}
        self.signatures.insert(name.clone(),types);
        let args=terms.iter().map(|(kind,value)|json!({"type":kind,"literal":value})).collect::<Vec<_>>();
        let row=json!({"id":format!("{}:observation:{}",self.scope,self.facts.len()),"sources":sources,
            "origin":if hypothesis{"hypothesis"}else{"observed"},
            "atom":{"predicate":name,"scope":self.scope,"negative":false,"arguments":args}});
        let extent=crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?;
        self.held=self.held.checked_add(extent).filter(|n|*n<=b.limits.memory_bytes/32).ok_or("E_RESOURCE_EXHAUSTED: semantic observations")?;
        b.charge(extent,0)?;
        self.facts.push(row);
        self.hypotheses+=usize::from(hypothesis);
        Ok(())
    }
}

pub(crate) fn attach(relations:&mut Value,request:&Value,profile:&str,spatial:&Value,
    bands:&[[f64;4]],report:&Value,links:&[Value],b:&mut Budget<'_>)->Result<()>{
    let input=request["originals"].as_array().ok_or("E_TYPE: study observations")?;
    let excluded=match profile{"K02"|"K05"=>2,"K03"|"K04"=>1,_=>0};
    let teaching:Vec<_>=if profile=="K03"&&report["ordinaryLibraryThemeStudy"]==true{
        let selected=spatial["teachingSources"].as_array().ok_or("E_INTEGRITY: ordinary Theme spatial teaching roster")?;
        selected.iter().map(|root|input.iter().find(|row|row["sha256"]==*root)
            .ok_or("E_INTEGRITY: ordinary Theme spatial source missing")).collect::<std::result::Result<Vec<_>,_>>()?
    }else{input[..input.len().checked_sub(excluded).ok_or("E_EVIDENCE: missing study controls")?].iter().collect()};
    let roots=teaching.iter().map(|r|operative::field(r,"sha256")).collect::<Result<Vec<_>>>()?;
    let projections=teaching.iter().enumerate().map(|(index,row)|{
        if profile=="K05"{return Ok(roots[index].to_owned())}
        let rgba=operative::field(row,"rgba")?;
        b.charge(rgba.len()as u64,0)?;
        operative::digest("study-projection/1",&json!([index,roots[index],rgba]))
    }).collect::<Result<Vec<_>>>()?;
    let scope=if profile=="K06"&&request.get("motionRegions").is_some(){
        operative::digest("study-grounding/motion-regions/1",&json!([profile,request["target"],projections,
            request["fps"],request["motionRegions"]]))?
    }else{operative::digest("study-grounding/1",&json!([profile,request["target"],projections,request["fps"]]))?};
    let mut g=Grounding{scope,signatures:Map::new(),facts:Vec::new(),hypotheses:0,held:0};
    if let Some(regions)=spatial["regions"].as_array(){
        for (i,region) in regions.iter().enumerate(){
            if region["area"].as_f64().unwrap_or(0.)<=0.{continue}
            g.add("region",&[("region",json!(i)),("areaFraction",region["area"].clone()),
                ("x",region["centroid"][0].clone()),("y",region["centroid"][1].clone()),
                ("red",region["color"][0].clone()),("green",region["color"][1].clone()),("blue",region["color"][2].clone())],
                vec![roots[0]],false,b)?;
        }
        // Canonical region indices are local to the first image. Never
        // treat an absent correspondence as a negative observation.
        for (i,map) in spatial["correspondence"].as_array().into_iter().flatten().enumerate().skip(1){
            for (base,other) in map.as_array().into_iter().flatten().enumerate(){
                if other.is_null(){continue}
                g.add("possibleCorrespondence",&[("region",json!(base)),("projection",json!(projections[i])),
                    ("localRegion",other.clone())],vec![roots[0],roots[i]],true,b)?;
            }
        }
        for pattern in spatial["patterns"].as_array().into_iter().flatten(){
            let mut sources=Vec::new();
            for index in pattern["examples"].as_array().into_iter().flatten(){
                let i=usize::try_from(index.as_u64().ok_or("E_TYPE: alignment observation")?)?;
                sources.push(*roots.get(i).ok_or("E_SCOPE: alignment source")?);
            }
            let relation=operative::field(pattern,"relation")?;
            let terms=[("region",pattern["from"].clone()),("region",pattern["to"].clone())];
            g.add(relation,&terms,sources,true,b)?;
            let mut opposed=Vec::new();
            for index in pattern["opposingExamples"].as_array().into_iter().flatten(){
                let i=usize::try_from(index.as_u64().ok_or("E_TYPE: opposing observation")?)?;
                opposed.push(*roots.get(i).ok_or("E_SCOPE: opposing source")?);
            }
            if !opposed.is_empty(){
                g.add(relation,&terms,opposed,true,b)?;
                g.facts.last_mut().ok_or("E_INTEGRITY: missing contrary observation")?["atom"]["negative"]=json!(true);
            }
        }
    }
    if profile=="K01"{
        for edge in report["appearance"]["contrasts"].as_array().into_iter().flatten(){
            let i=usize::try_from(edge["pair"][0].as_u64().ok_or("E_SHAPE: contrast pair")?)?;
            let j=usize::try_from(edge["pair"][1].as_u64().ok_or("E_SHAPE: contrast pair")?)?;
            let mut sources=vec![roots[0]];
            for (k,map) in report["appearance"]["correspondence"].as_array().into_iter().flatten().enumerate(){
                if map[i].is_number()&&map[j].is_number(){sources.push(roots[k+1]);}
            }
            g.add("recurringColourOffset",&[("region",json!(i)),("region",json!(j)),("redDelta",edge["centre"][0].clone()),
                ("greenDelta",edge["centre"][1].clone()),("blueDelta",edge["centre"][2].clone())],sources,true,b)?;
        }
    }
    if profile=="K05"{
        // Use the teaching pairs only. The last audio pair is a comparator.
        for (i,pair) in bands[..bands.len()-2].chunks_exact(2).enumerate(){
            for k in 0..4{
                g.add("relativeBandShift",&[("pair",json!(i)),("band",json!(k)),("logRmsDelta",json!(pair[1][k]-pair[0][k]))],
                    vec![roots[i*2],roots[i*2+1]],false,b)?;
            }
        }
    }
    if profile=="K05"{
        // Matched pairs can reveal relative emphasis even when an entire
        // recording simply got louder. Preserve competing directions.
        for lo in 0..4{for hi in lo+1..4{
            let mut signs:[Vec<&str>;2]=[Vec::new(),Vec::new()];
            for (i,pair) in bands[..bands.len()-2].chunks_exact(2).enumerate(){
                let change=(pair[1][hi]-pair[1][lo])-(pair[0][hi]-pair[0][lo]);
                if change.abs()<=1e-6{continue}
                signs[usize::from(change>0.)].extend([roots[2*i],roots[2*i+1]]);
            }
            if signs.iter().all(|v|v.len()<4){continue}
            for (direction,sources) in signs.into_iter().enumerate(){
                if sources.is_empty(){continue}
                g.add("relativeEmphasis",&[("band",json!(hi)),("band",json!(lo))],sources,true,b)?;
                if direction==0{g.facts.last_mut().ok_or("E_INTEGRITY: spectral fact")?["atom"]["negative"]=json!(true);}
            }
        }}
    }
    if profile=="K06"{
        let motion=&report["motion"];
        for (i,frame) in motion["activity"].as_array().into_iter().flatten().enumerate(){
            let pair=vec![projections[i].as_str(),projections[i+1].as_str()];
            if frame["moving"]==true{
                g.add("motionFocus",&[("frame",json!(i)),("x",frame["centre"][0].clone()),("y",frame["centre"][1].clone()),
                    ("directionalAgreement",frame["directionalAgreement"].clone()),("support",frame["support"].clone())],pair,false,b)?;
            }else{
                g.add("noMeasuredTravel",&[("frame",json!(i)),("support",frame["support"].clone())],pair,false,b)?;
            }
            if i>0&&frame["sharedMotion"].as_u64().unwrap_or(0)>=2{
                let common=frame["sharedMotion"].as_u64().unwrap_or(0);
                let reversed=frame["opposingDirections"].as_u64().unwrap_or(0);
                let sources=vec![projections[i-1].as_str(),projections[i].as_str(),projections[i+1].as_str()];
                g.add("opposition",&[("frame",json!(i)),("support",json!(common)),("reversed",json!(reversed))],sources.clone(),false,b)?;
                if reversed*2>common{g.add("possibleReversal",&[("frame",json!(i))],sources,true,b)?;}
            }
        }
        for (i,speed) in motion["rmsSpeed"].as_array().into_iter().flatten().enumerate(){
            if let Some(groups)=motion["coordination"][i]["adjacentGroups"].as_array(){
                for group in groups.iter().filter_map(Value::as_array).filter(|v|v.len()>1){
                    for tile in &group[1..]{
                        g.add("similarMovement",&[("frame",json!(i)),("tile",group[0].clone()),("tile",tile.clone())],
                            vec![&projections[i],&projections[i+1]],true,b)?;
                    }
                }
            }
            g.add("screenInterval",&[("frame",json!(i)),("frame",json!(i+1)),("fractionPerSecond",speed.clone()),
                ("unmatchedTiles",motion["unresolvedTiles"][i].clone())],vec![roots[i],roots[i+1],&projections[i],&projections[i+1]],false,b)?;
        }
    }
    if let Some(meshes)=request["meshes"].as_array(){
        let ids=meshes.iter().map(|r|operative::field(r,"sha256")).collect::<Result<Vec<_>>>()?;
        for k in 0..3{
            g.add("alignedShapeLaw",&[("axis",json!(["x","y","z"][k])),("gain",report["proportions"]["scale"][k].clone()),
                ("bend",report["proportions"]["bend"][k].clone())],ids.clone(),true,b)?;
            if let Some(driver)=report["proportions"]["driver"].as_u64(){
                let driving=["x","y","z"].get(usize::try_from(driver)?).copied().ok_or("E_SHAPE: shape driving axis")?;
                let slope=report["proportions"]["taper"][k].as_f64().ok_or("E_TYPE: learned taper")?;
                if slope!=0.{
                    g.add("alignedShapeTaper",&[("axis",json!(["x","y","z"][k])),("axis",json!(driving)),
                        ("slope",json!(slope))],ids.clone(),true,b)?;
                }
            }
        }
    }
    for link in links{
        let document=operative::field(link,"document")?;
        let image=operative::field(link,"image")?;
        g.add("contextAffinity",&[("document",json!(document)),("projection",json!(image)),
            ("cosine",link["cosine"].clone()),("margin",link["margin"].clone())],vec![document,image],true,b)?;
    }
    if g.facts.is_empty(){return Ok(())}
    if relations.is_null(){
        *relations=json!({"schema":"asterion.observed-associations/1","originals":[],"rules":[],"omittedTerms":0,
            "canonical":false,"causality":"unknown","semanticOnly":true});
    }
    let previous=&relations["semanticMemory"];
    let result=crate::native_program::semantic_memory::reason(previous,&json!({"baseRevision":previous["revision"],
        "signatures":g.signatures,"addFacts":g.facts}),b)?;
    relations["semanticMemory"]=result["memory"].clone();
    // Preserve authored proofs without duplicating a second complete memory
    // in the readback. The revision is recomputed by the ordinary kernel.
    if !relations["semanticReasoning"].is_null(){
        relations["semanticReasoning"]=result;
    }
    relations["grounding"]=json!({"schema":"asterion.study-grounding/1","scope":g.scope,
        "observations":g.facts.len()-g.hypotheses,"hypotheses":g.hypotheses,
        "originalRoots":roots,"projectionRoots":projections,"spatial":spatial,"contextCandidates":links,
        "canonicalIdentity":false,"independentQualification":false});
    Ok(())
}
