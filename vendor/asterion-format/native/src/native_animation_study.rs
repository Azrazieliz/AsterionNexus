//! Bounded, read-only motion inspection. No resampling the producer, no key
//! edits, no invented 3D projections and no overlay burned into output pixels.
use super::*;
use operative::contracts::Rational;

const TAIL:usize=16;
type XY=[f64;2];

fn number(v:&Value)->Result<f64>{
    v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_INTEGRITY: finite retained motion observation".into())
}
fn xy(v:&Value)->Result<XY>{
    let a=v.as_array().filter(|a|a.len()==2).ok_or("E_INTEGRITY: actual planar point")?;
    Ok([number(&a[0])?,number(&a[1])?])
}
fn exact(v:&Value)->Result<Rational>{
    let time=Rational{numerator:v["numerator"].as_i64().ok_or("E_INTEGRITY: actual time numerator")?,
        denominator:v["denominator"].as_u64().ok_or("E_INTEGRITY: actual time denominator")?};
    time.validate()?;Ok(time)
}
fn label(v:&Value)->String{v.as_str().unwrap_or("").chars().take(48).collect()}
fn normalized([x,y]:XY,[w,h]:[usize;2])->XY{[x/w as f64,y/h as f64]}
fn stroke(ink:&mut Vec<Value>,kind:u8,p:XY,q:XY){
    // Off-screen samples are gaps, not clamped path segments.
    if p.iter().chain(q.iter()).all(|n|(0.0..=1.0).contains(n)){
        ink.push(json!([kind,p[0],p[1],q[0],q[1]]));
    }
}
fn phase(driver:&Value,time:Rational)->Result<f64>{
    // Match motion.phase-rational: reduce before floating display, including
    // negative placements; do not infer a phase from the frame ordinal.
    let period=&driver["period"];
    let n=period[0].as_i64().filter(|n|*n>0).ok_or("E_INTEGRITY: positive native period")?;
    let d=period[1].as_u64().filter(|d|*d>0).ok_or("E_INTEGRITY: positive native period")?;
    let modulus=i128::from(time.denominator)*i128::from(n);
    let ticks=(i128::from(time.numerator)*i128::from(d)).rem_euclid(modulus);
    let origin=match driver.get("phase"){Some(v)=>number(v)?,None=>0.};
    let cycle=(ticks as f64)/(modulus as f64)+(origin-origin.floor());
    Ok(cycle-cycle.floor())
}
fn phase_marker(field:&Value,time:Rational,ink:&mut Vec<Value>,notes:&mut Vec<String>)->Result<()>{
    if field["nativeDriver"]["period"].is_null(){return Ok(());}
    let f=phase(&field["nativeDriver"],time)?;
    stroke(ink,2,[0.04,0.055],[0.96,0.055]);
    let x=0.04+0.92*f;
    stroke(ink,3,[x,0.025],[x,0.085]);
    notes.push(format!("{} · phase {:.5} cycles",label(&field["id"]),f));
    Ok(())
}
fn participant(art:&Value,row:&Value,points:&[Value],b:&mut Budget<'_>)->Result<XY>{
    let regions=art["regions"].as_array().ok_or("E_INTEGRITY: retained participant roster")?;
    b.charge(regions.len()as u64+1,0)?;
    let region=regions.iter().find(|r|r["id"]==row["region"]).ok_or("E_INTEGRITY: retained contact region")?;
    let offset=usize::try_from(region["pointOffset"].as_u64().ok_or("E_INTEGRITY: retained region offset")?)?;
    let count=region["points"].as_array().ok_or("E_INTEGRITY: retained region points")?.len();
    let mut result=[0.;2];
    for part in row["points"].as_array().filter(|r|!r.is_empty()).ok_or("E_INTEGRITY: actual contact support")?{
        b.charge(1,0)?;
        let local=usize::try_from(part["point"].as_u64().ok_or("E_INTEGRITY: retained contact point")?)?;
        let i=offset.checked_add(local).filter(|_|local<count).ok_or("E_INTEGRITY: contact outside retained region")?;
        let p=xy(points.get(i).ok_or("E_INTEGRITY: missing retained contact point")?)?;
        let w=number(&part["weight"])?;
        for j in 0..2{result[j]+=p[j]*w;}
    }
    if result.iter().any(|v|!v.is_finite()){return Err("E_RANGE: retained contact projection overflow".into());}
    Ok(result)
}
fn study(frame:usize,index:usize,count:usize,ink:Vec<Value>,notes:Vec<String>)->Value{
    json!({"schema":"asterion.native-motion-overlay/1","frame":frame,"track":index,
        "trackCount":count,"strokes":ink,"notes":notes})
}
// Keep only stable source identities, never grants or complete input bodies.
// These are joined to the selected frame or declared whole-sequence scope;
// a whole-scene dependency is not a claim about a particular visible pixel.
fn pin(rows:&mut Vec<String>,role:&str,source:&Value){
    if let (Some(ns),Some(rev))=(source["namespace"].as_str(),source["revision"].as_str()){
        if !ns.is_empty()&&!rev.is_empty()&&ns.len()<=128&&rev.len()<=128&&!ns.chars().chain(rev.chars()).any(char::is_control){
            rows.push(format!("{} · {} @ {}",role,ns,rev));
        }
    }
}
fn contextual(mut view:Value,rows:Vec<String>)->Value{
    if !rows.is_empty(){
        if view["trackCount"]==0{view["trackCount"]=json!(1);}
        if view["track"].as_u64()<view["trackCount"].as_u64(){view["dependencies"]=json!(rows);}
    }
    view
}

pub(crate) fn vector(q:&Value,body:&Value,frame:usize)->Result<Value>{
    let index=track(q)?;let mut rows=Vec::new();let clips=&body["motionClips"];
    pin(&mut rows,"Original editable paths",&body["sourcePin"]);
    if let Some(clip)=clips.get(index){
        pin(&mut rows,"Motion clip",&clip["source"]);
        rows.push(format!("Driver {} · layer {}",label(&clip["driver"]),label(&clip["layer"])));
    }
    Ok(contextual(study(frame,index,clips.as_array().map_or(0,Vec::len),Vec::new(),Vec::new()),rows))
}
fn track(q:&Value)->Result<usize>{Ok(usize::try_from(q["studyTrack"].as_u64().ok_or("E_TYPE: actual motion track index")?)?)}

pub(crate) fn planar(q:&Value,body:&Value,frame:usize,delay:&Value,extent:[usize;2],b:&mut Budget<'_>)->Result<Value>{
    let index=track(q)?;let mut ink=Vec::new();let mut notes=Vec::new();
    let motion=&body["motionConstruction"];
    let state=&body["animationSourceState"];
    let mut sources=Vec::new();
    pin(&mut sources,"Whole-sequence Theme",&state["themeBinding"]["theme"]["source"]);
    if let Some(digest)=state["sourceSha256"].as_str().or_else(||body["nativeRaster"]["sourceSha256"].as_str())
        .filter(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_hexdigit())){
        sources.push(format!("Original artwork SHA-256 {}",digest));
    }
    let pixels=&body["nativeRaster"]["frameProvenance"][frame];
    if pixels["frame"]==frame as u64{
        if let Some(count)=pixels["inferredPixels"].as_u64(){sources.push(format!("{} inferred pixels at this frame",count));}
    }
    if motion["solved"]["converged"]!=true{
        return Ok(contextual(study(frame,index,0,ink,notes),sources));
    }
    let art=&motion["artwork"];
    let poses=motion["solved"]["frames"].as_array().ok_or("E_INTEGRITY: actual solved motion samples")?;
    let points=poses.get(frame).and_then(|row|row["points"].as_array()).ok_or("E_INTEGRITY: retained point samples")?;
    let sampled=&motion["sampled"];
    let tick=exact(delay)?;
    let time=exact(&sampled["times"][frame])?;
    if time!=Rational::new(tick.numerator.checked_mul(i64::try_from(frame)?).ok_or("E_LIMIT: actual inspection clock")?,tick.denominator)?{
        return Err("E_INTEGRITY: motion and retained image clocks differ".into());
    }
    let contacts=art["contacts"].as_array().ok_or("E_INTEGRITY: actual planar contacts")?;
    let fields=sampled["fields"].as_array().ok_or("E_INTEGRITY: actual sampled fields")?;
    if index<points.len(){
        let mut previous=None;
        for pose in &poses[frame.saturating_sub(TAIL)..=frame]{
            b.charge(1,0)?;
            let p=normalized(xy(&pose["points"][index])?,extent);
            if let Some(last)=previous{stroke(&mut ink,0,last,p);}
            previous=Some(p);
        }
        let p=xy(&points[index])?;let end=normalized(p,extent);
        stroke(&mut ink,0,end,end);
        notes.push(format!("Solved point {} · ({:.3}, {:.3}) px",index,p[0],p[1]));
    }
    if let Some(contact)=contacts.get(index){
        let left=participant(art,&contact["left"],points,b)?;
        let right=if contact["right"].is_null(){[0.,0.]}else{participant(art,&contact["right"],points,b)?};
        let off=xy(&contact["offset"])?;
        let mut target=[right[0]+off[0],right[1]+off[1]];
        let delta=[left[0]-target[0],left[1]-target[1]];
        let (kind,error)=match contact["kind"].as_str(){
            Some("attachment")=>("attachment residual",delta[0].hypot(delta[1])),
            Some("halfspace")=>{let n=xy(&contact["normal"])?;
                let length=n[0].hypot(n[1]);
                let gap=(delta[0]*n[0]+delta[1]*n[1])/length;
                target=[left[0]-gap*n[0]/length,left[1]-gap*n[1]/length];
                ("signed halfspace gap",gap)},
            _=>return Err("E_INTEGRITY: actual planar contact kind".into()),
        };
        if !error.is_finite(){return Err("E_RANGE: nonfinite contact projection".into());}
        let p=normalized(left,extent);let z=normalized(target,extent);
        stroke(&mut ink,1,p,z);stroke(&mut ink,1,p,p);
        notes.push(format!("{} · {} {:.5} px",label(&contact["id"]),kind,error));
    }
    if let Some(field)=fields.get(index){
        let sample=&field["samples"][frame];
        let at=if !field["placement"].is_null(){exact(&sample["sourceTime"])?}else{time};
        phase_marker(field,at,&mut ink,&mut notes)?;
        if let Some(source)=field["sourceIndex"].as_u64(){
            let source=&motion["sources"][usize::try_from(source)?]["pin"];
            if field["source"].is_object()&&(source["namespace"]!=field["source"]["namespace"]||
                source["revision"]!=field["source"]["revision"]){
                return Err("E_INTEGRITY: planar field and retained Motion source differ".into());
            }
            pin(&mut sources,"Motion driver at this sample",source);
        }
    }
    Ok(contextual(study(frame,index,points.len().max(contacts.len()).max(fields.len()),ink,notes),sources))
}

fn same_probe(probe:&Value,current:&Value)->bool{
    ["id","component","role","triangle","orientedVertexIndices","barycentric"].iter().all(|&key|
        !current[key].is_null()&&probe[key]==current[key])
}
fn observed_pixel(probe:&Value,current:&Value,extent:[usize;2])->Result<Option<XY>>{
    if !same_probe(probe,current)||probe["state"]!="observed-target-raster-fragment"{return Ok(None);}
    let [x,y]=xy(&probe["pixel"])?;
    if x.fract()!=0.||y.fract()!=0.||x<0.||y<0.||x>=extent[0]as f64||y>=extent[1]as f64{
        return Err("E_INTEGRITY: retained probe outside original camera frame".into());
    }
    Ok(Some(normalized([x+0.5,y+0.5],extent)))
}
// The strip is a graph in solved interval order, not a fictional projection of
// the rig against the camera. Its markers denote interval boundary events only.
fn solved_strip(body:&Value,step:usize,index:usize,ink:&mut Vec<Value>,notes:&mut Vec<String>,b:&mut Budget<'_>)->Result<usize>{
    let solved=&body["mechanicalResult"];
    let rows=solved["frames"].as_array().ok_or("E_INTEGRITY: actual mechanical trajectory")?;
    let units=&solved["definitions"][step]["coordinateUnits"];
    let count=rows[step]["state"]["coordinates"].as_array().map_or(0,Vec::len);
    if index>=count{return Ok(count);}
    let first=step.saturating_sub(TAIL-1);
    let at=|i:usize|->Result<f64>{number(if i==0{&solved["initial"]["coordinates"][index]}else{&rows[i-1]["state"]["coordinates"][index]})};
    let mut lo=at(first)?;let mut hi=lo;
    for i in first..=step{
        b.charge(1,0)?;let value=at(i+1)?;lo=lo.min(value);hi=hi.max(value);
    }
    let spread=hi-lo;
    if !spread.is_finite(){return Err("E_RANGE: spatial coordinate display".into());}
    let point=|i:usize|->Result<XY>{
        let x=0.04+0.92*((i-first)as f64)/((step+1-first)as f64);
        Ok([x,if spread==0.{0.9}else{0.965-0.13*((at(i)?-lo)/spread)}])
    };
    let mut events=0;
    for i in first..=step{
        let a=point(i)?;let z=point(i+1)?;
        stroke(ink,2,a,z);
        let boundary=&rows[i]["integration"];
        for (impact,p) in [(&boundary["initialContactImpact"],a),(&boundary["terminalContactImpact"],z)]{
            if impact.is_object(){stroke(ink,1,p,p);events+=1;}
        }
    }
    notes.push(format!("Solved intervals {}–{} · q{} [{:.5}, {:.5}] {} · {} impact markers",
        first+1,step+1,index,lo,hi,label(&units[index]),events));
    Ok(count)
}

pub(crate) fn spatial(q:&Value,body:&Value,frame:usize,step:usize,now:Rational,extent:[usize;2],b:&mut Budget<'_>)->Result<Value>{
    let index=track(q)?;let mut ink=Vec::new();let mut notes=Vec::new();
    let journal=body["frameJournal"].as_array().ok_or("E_INTEGRITY: actual spatial samples")?;
    let current=&journal[frame];
    let mut sources=Vec::new();
    pin(&mut sources,"Rest-scene Character",&body["spatialRevision"]["restScene"]["nativeCharacterSource"]);
    pin(&mut sources,"Retained scene",&body["retainedE03Scene"]);
    pin(&mut sources,"Whole-sequence Theme",&body["themeBinding"]["theme"]["source"]);
    let style=&current["nativeStyleObservation"];
    let binding=&body["nativeStyleBinding"];
    if style.is_object(){
        if exact(&style["clock"])?!=now||style["namespace"]!=binding["namespace"]||style["revision"]!=binding["revision"]{
            return Err("E_INTEGRITY: posed style source or sample clock changed".into());
        }
        pin(&mut sources,"Style observed on this posed frame",style);
    }else{
        pin(&mut sources,"Style bound · not sampled on this frame",binding);
    }
    let probes=&current["sampledSurfacePointObservation"]["points"];
    let probe_count=probes.as_array().map_or(0,Vec::len);
    if let Some(selected)=probes.get(index){
        let mut last=None;
        let tick=exact(&current["duration"])?;
        for i in frame.saturating_sub(TAIL)..=frame{
            b.charge(1,0)?;
            let row=&journal[i];
            let t=Rational::new(tick.numerator.checked_mul(i64::try_from(i)?).ok_or("E_LIMIT: probe clock")?,tick.denominator)?;
            if row["index"]!=i as u64||row["duration"]!=current["duration"]||exact(&row["time"])?!=t{
                return Err("E_INTEGRITY: probe sequence clock changed".into());
            }
            let p=observed_pixel(&row["sampledSurfacePointObservation"]["points"][index],selected,extent)?;
            if let (Some(a),Some(z))=(last,p){stroke(&mut ink,0,a,z);}
            last=p; // never connect across occlusion, role changes or missing observations
        }
        if let Some(p)=last{stroke(&mut ink,0,p,p);}
        notes.push(format!("{} / {} · {}",label(&selected["component"]),label(&selected["role"]),label(&selected["state"])));
    }
    let q_count=solved_strip(body,step,index,&mut ink,&mut notes,b)?;
    let mut drivers=0usize;
    for call in body["mechanicalResult"]["definitions"][step]["controlReceipts"].as_array().into_iter().flatten(){
        b.charge(1,0)?;
        if let Some(fields)=call["result"]["fields"].as_array(){
            if index>=drivers{
                if let Some(field)=fields.get(index-drivers){
                    phase_marker(field,now,&mut ink,&mut notes)?;
                    let pin_at_step=&call["result"]["source"];
                    if pin_at_step.is_object()&&field["source"].is_object()&&
                        (pin_at_step["namespace"]!=field["source"]["namespace"]||pin_at_step["revision"]!=field["source"]["revision"]){
                        return Err("E_INTEGRITY: spatial field and retained Motion source differ".into());
                    }
                    pin(&mut sources,"Motion driver for this interval",if pin_at_step.is_object(){pin_at_step}else{&field["source"]});
                }
            }
            drivers=drivers.checked_add(fields.len()).ok_or("E_LIMIT: spatial driver count")?;
        }
    }
    Ok(contextual(study(frame,index,probe_count.max(q_count).max(drivers),ink,notes),sources))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn vector_sources_follow_the_selected_clip_without_disclosing_a_live_handle()->Result<()>{
        let body=json!({"sourcePin":{"namespace":"paths","revision":"r1","lease":"secret"},
            "motionClips":[{"source":{"namespace":"motion-a","revision":"r2"},"driver":"a","layer":"first"},
                {"source":{"namespace":"motion-b","revision":"r3"},"driver":"b","layer":"second"}]});
        let view=vector(&json!({"studyTrack":1}),&body,4)?;
        assert_eq!(view["frame"],4);assert_eq!(view["trackCount"],2);
        let text=view["dependencies"].to_string();
        assert!(text.contains("paths")&&text.contains("motion-b")&&text.contains("second"));
        assert!(!text.contains("secret")&&!text.contains("motion-a"));
        assert!(vector(&json!({"studyTrack":2}),&body,4)?["dependencies"].is_null());Ok(())
    }
    #[test]fn phase_reduces_the_source_clock_before_display()->Result<()>{
        let driver=json!({"period":[2,1],"phase":0.125});
        assert_eq!(phase(&driver,Rational::new(9007199254740993,1)?)?,0.625);
        assert_eq!(phase(&driver,Rational::new(-1,2)?)?,0.875);
        Ok(())
    }
    #[test]fn hidden_or_reassigned_material_point_breaks_the_trail()->Result<()>{
        let p=json!({"id":"mark","component":"cloth","role":"trim","triangle":2,"orientedVertexIndices":[2,4,7],
            "barycentric":[0.25,0.5,0.25],"pixel":[1,2],"state":"observed-target-raster-fragment"});
        assert_eq!(observed_pixel(&p,&p,[4,4])?,Some([0.375,0.625]));
        let mut hidden=p.clone();hidden["state"]=json!("observed-opaque-foreground-raster-occlusion");
        assert_eq!(observed_pixel(&hidden,&p,[4,4])?,None);
        let mut changed=p.clone();changed["role"]=json!("ribbon");
        assert_eq!(observed_pixel(&changed,&p,[4,4])?,None);
        Ok(())
    }
}
