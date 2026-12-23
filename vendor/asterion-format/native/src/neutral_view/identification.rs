//! Native inspection of E08's retained evidence. Presentation never resolves
//! a competing interpretation, joins subjects or writes a canonical fact.
//! The same pinned native paths are used by touch, menus and conversation.
use super::{action,available,body,check,frame_memory,image_rect,object,real_array,
    select_action,selected_card,value_memory,Face,Frame,NativeSession,Result,Ui,
    ACCENT,ERROR,INK,MUTED};
use super::media::Grant;
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

const PAGE:usize=24;
pub(super) fn applicable(v:&Value)->bool{
    v["interpretations"].is_array()&&v["pixels"].is_object()&&v["measurements"].is_object()
}
fn ordinal(value:&Value)->Result<usize>{
    usize::try_from(value.as_u64().ok_or("E_TYPE: evidence ordinal")?).map_err(Into::into)
}
fn rows(value:&Value)->Result<&[Value]>{
    value.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: retained evidence array".into())
}
fn caption(value:&Value,fallback:String)->Result<String>{
    let text=value["label"].as_str().or_else(||value["name"].as_str()).unwrap_or(&fallback);
    if text.len()>4096{return Err("E_LIMIT: evidence label".into());}
    Ok(text.to_owned())
}
#[derive(Clone,Copy,Default,PartialEq,Eq,Debug)]
struct Choice{reading:usize,partition:Option<usize>,subject:Option<usize>}
impl Choice{
    fn read(state:&Value,id:&str,revision:&Value)->Result<Self>{
        let value=&state["identification"];
        if value["object"]!=id||&value["revision"]!=revision{return Ok(Self::default());}
        Ok(Self{reading:ordinal(&value["reading"] )?,
            partition:if value["partition"].is_null(){None}else{Some(ordinal(&value["partition"])?)},
            subject:if value["subject"].is_null(){None}else{Some(ordinal(&value["subject"])?)}})
    }
    fn from_path(mut self,path:&str)->Result<Self>{
        // Only actual typed array paths control the evidence viewport. A
        // measurement selection leaves the currently viewed hypotheses intact.
        let mut parts=path.split('/');
        if parts.next()!=Some("")||parts.next()!=Some("interpretations"){return Ok(self);}
        let parse=|part:Option<&str>|->Result<usize>{
            let part=part.ok_or("E_REFERENT: missing evidence ordinal")?;
            let n=part.parse::<usize>()?;
            if n.to_string()!=part{return Err("E_REFERENT: noncanonical evidence ordinal".into());}Ok(n)
        };
        let reading=parse(parts.next())?;
        if reading!=self.reading{self=Self{reading,..Self::default()};}
        match parts.next(){
            Some("partitions")=>{
                if parts.next()!=Some("alternatives"){return Ok(self);}
                let partition=parse(parts.next())?;
                if self.partition!=Some(partition){self.partition=Some(partition);self.subject=None;}
                if parts.next()==Some("subjects"){self.subject=Some(parse(parts.next())?);}
            },
            Some("subjects")=>{self.partition=None;self.subject=Some(parse(parts.next())?);},
            Some("identifications")=>{self.partition=None;},
            None=>{self.partition=None;self.subject=None;},
            _=>{},
        }
        Ok(self)
    }
    fn prefix(self)->String{
        match self.partition{Some(p)=>format!("/interpretations/{}/partitions/alternatives/{p}",self.reading),
            None=>format!("/interpretations/{}",self.reading)}
    }
    fn validate(self,native:&Value)->Result<Self>{
        let interpretations=rows(&native["interpretations"])?;
        if interpretations.is_empty(){
            if self!=Self::default(){return Err("E_STALE: evidence choices no longer exist".into());}return Ok(self);
        }
        let reading=interpretations.get(self.reading).ok_or("E_STALE: retained interpretation")?;
        let scope=if let Some(index)=self.partition{rows(&reading["partitions"]["alternatives"] )?.get(index)
            .ok_or("E_STALE: retained subject partition")?}else{reading};
        let subjects=rows(&scope["subjects"])?;
        if self.subject.is_some_and(|i|i>=subjects.len()){return Err("E_STALE: retained subject choice".into());}
        Ok(self)
    }
    fn store(self,state:&mut Value,id:&str,revision:&Value){
        state["identification"]=json!({"object":id,"revision":revision,"reading":self.reading,
            "partition":self.partition,"subject":self.subject});
    }
}

pub(super) fn select(native:&Value,q:&Value,state:&mut Value,snapshot:&Value)->Result<()>{
    let id=q["object"].as_str().ok_or("E_TYPE: evidence object")?;
    let previous=Choice::read(state,id,&snapshot["revision"])?;
    let choice=if let Some(path)=q["nativePath"].as_str(){previous.from_path(path)?}else{previous};
    choice.validate(native)?.store(state,id,&snapshot["revision"]);Ok(())
}

struct Evidence<'a>{native:&'a Value,choice:Choice,width:usize,height:usize,channels:usize,
    area:usize,values:&'a [Value],mask_width:usize,mask_height:usize,mask_area:usize}
impl<'a> Evidence<'a>{
    fn new(native:&'a Value,choice:Choice,grant:&Grant<'_>)->Result<Self>{
        choice.validate(native)?;
        let shape=rows(&native["pixels"]["shape"])?;
        if shape.len()!=4||shape[0]!=1{return Err("E_TYPE: one retained channel-first source image".into());}
        let channels=ordinal(&shape[1])?;let height=ordinal(&shape[2])?;let width=ordinal(&shape[3])?;
        if !(channels==3||channels==4)||width==0||height==0||width>u32::MAX as usize||height>u32::MAX as usize{
            return Err("E_TYPE: retained source image extent".into());
        }
        let area=width.checked_mul(height).ok_or("E_LIMIT: retained source image area")?;
        let values=rows(&native["pixels"]["values"])?;
        if area.checked_mul(channels)!=Some(values.len()){return Err("E_INTEGRITY: retained source pixel coverage".into());}
        let measured=rows(&native["measurements"]["measurements"])?;
        grant.charge(measured.len()as u64+1)?;
        let shape=measured.first().and_then(|v|v["support"]["maskShape"].as_array());
        let shape=if let Some(shape)=shape{shape.as_slice()}else{
            let all=rows(&native["observations"]["mask_logits"]["shape"])?;
            if all.len()!=4{return Err("E_TYPE: retained mask shape".into());}&all[2..]
        };
        if shape.len()!=2{return Err("E_TYPE: retained mask extent".into());}
        let mask_height=ordinal(&shape[0])?;let mask_width=ordinal(&shape[1])?;
        let mask_area=mask_height.checked_mul(mask_width).filter(|n|*n>0).ok_or("E_LIMIT: retained mask area")?;
        for measurement in measured{
            let support=&measurement["support"];
            if support["sourceExtent"]!=json!([height,width])||support["maskShape"]!=json!([mask_height,mask_width]){
                return Err("E_INTEGRITY: measurement and source coordinate frames disagree".into());
            }
        }
        Ok(Self{native,choice,width,height,channels,area,values,mask_width,mask_height,mask_area})
    }
    fn reading(&self)->Option<&'a Value>{self.native["interpretations"].as_array()?.get(self.choice.reading)}
    fn scope(&self)->Option<&'a Value>{let reading=self.reading()?;match self.choice.partition{
        Some(i)=>reading["partitions"]["alternatives"].as_array()?.get(i),None=>Some(reading)}}
    fn subjects(&self)->Result<&'a [Value]>{self.scope().map_or(Ok(&[][..]),|s|rows(&s["subjects"]))}
    fn subject(&self)->Result<Option<&'a Value>>{let subjects=self.subjects()?;Ok(self.choice.subject.and_then(|i|subjects.get(i)))}
    fn regions(&self,subject:&Value,visit:&mut dyn FnMut(usize)->Result<()>)->Result<()>{
        if let Some(regions)=subject["regions"].as_array(){for region in regions{visit(ordinal(region)?)?;}}
        else if !subject["region"].is_null(){visit(ordinal(&subject["region"])?)?;}
        Ok(())
    }
    fn each_mask(&self,subject:&Value,visit:&mut dyn FnMut(&[Value])->Result<()>)->Result<()>{
        if subject["mask"].is_array(){return visit(rows(&subject["mask"])?);}
        self.regions(subject,&mut|region|{
            let mask=rows(&self.native["masks"])?.get(region).ok_or("E_INTEGRITY: subject references an absent region mask")?;
            visit(rows(mask)?)
        })
    }
    fn union(&self,subject:&Value,grant:&Grant<'_>,c:&AtomicBool)->Result<Vec<u8>>{
        let mut output=Vec::new();output.try_reserve_exact(self.mask_area)?;output.resize(self.mask_area,0);
        self.each_mask(subject,&mut|mask|{
            if mask.len()!=self.mask_area{return Err("E_INTEGRITY: complete subject mask extent".into());}
            grant.charge(mask.len()as u64+1)?;
            for(index,value)in mask.iter().enumerate(){if index%4096==0{check(c)?;}
                output[index]|=u8::from(value.as_bool().ok_or("E_TYPE: actual Boolean subject mask")?);}
            Ok(())
        })?;Ok(output)
    }
}

fn selection(snapshot:&Value,id:&str,path:&str,details:bool)->Value{
    let mut request=select_action(snapshot,id);request["nativePath"]=json!(path);
    request["pane"]=json!(if details{"knowledge"}else{"representation"});request
}
fn menu_action(snapshot:&Value,id:&str,group:&str,offset:usize)->Value{
    let mut request=action(snapshot,"viewMenu");request["object"]=json!(id);
    request["kind"]=json!("identification");request["group"]=json!(group);request["offset"]=json!(offset);request
}

fn raster(evidence:&Evidence<'_>,subject:Option<&Value>,grant:&Grant<'_>,c:&AtomicBool)->Result<image::RgbaImage>{
    let mask=subject.map(|subject|evidence.union(subject,grant,c)).transpose()?;
    let mut rgba=Vec::new();rgba.try_reserve_exact(evidence.area.checked_mul(4).ok_or("E_LIMIT: evidence pixels")?)?;
    for pixel in 0..evidence.area{
        if pixel%4096==0{check(c)?;}
        let mut sample=[255u8;4];
        for channel in 0..evidence.channels{
            let value=evidence.values[channel*evidence.area+pixel].as_f64().filter(|v|v.is_finite()&&(-1. ..=1.).contains(v))
                .ok_or("E_INTEGRITY: source pixels exceed their signed-unit domain")?;
            sample[channel]=((value+1.)*127.5).round()as u8;
        }
        if let Some(mask)=&mask{
            // Same pixel-centre correspondence used by the owned observer.
            // Integer quotients avoid moving exact mask-cell boundaries.
            let x=((2*(pixel%evidence.width)as u128+1)*evidence.mask_width as u128/(2*evidence.width as u128))as usize;
            let y=((2*(pixel/evidence.width)as u128+1)*evidence.mask_height as u128/(2*evidence.height as u128))as usize;
            if mask[y*evidence.mask_width+x]!=0{for channel in 0..3{sample[channel]=((u32::from(sample[channel])*165+u32::from(ACCENT[channel])*90+127)/255)as u8;}}
        }
        rgba.extend_from_slice(&sample);
    }
    image::RgbaImage::from_raw(evidence.width as u32,evidence.height as u32,rgba).ok_or_else(||"E_INTEGRITY: evidence pixel extent".into())
}
pub(super) fn draw_retained_subject(s:&NativeSession,_snapshot:&Value,native:&Value,subject:&Value,f:&mut Frame,r:[f32;4],grant:&Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    let evidence=Evidence::new(native,Choice::default(),grant)?;
    let live=held.checked_add(frame_memory(f)?).ok_or("E_LIMIT: retained subject viewport")?;let _cap=grant.cap(available(s,live)?)?;
    let _raster=grant.hold((evidence.area as u64).checked_mul(4).and_then(|n|n.checked_add(evidence.mask_area as u64+65536)).ok_or("E_LIMIT: retained source mask raster")?)?;
    grant.charge((evidence.area as u64).checked_mul(40).ok_or("E_LIMIT: actual source mask pixels")?)?;
    let image=raster(&evidence,Some(subject),grant,c)?;let rect=image_rect(&image,r,&Value::Null);
    Ui{session:s,grant,held:live,cancel:c}.blit(f,image.as_raw(),image.width(),image.height(),rect,r)
}

pub(super) fn draw(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],expanded:bool,
    grant:&Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    if super::recognition_pages::draw(s,snapshot,card,f,r,grant,held,c)?{return Ok(());}
    let id=card["id"].as_str().ok_or("E_TYPE: evidence result identity")?;let native=&card["native"];
    let choice=Choice::read(&s.view_state,id,&snapshot["revision"])?;let evidence=Evidence::new(native,choice,grant)?;
    let live=held.checked_add(frame_memory(f)?).ok_or("E_LIMIT: evidence viewport retention")?;
    let _cap=grant.cap(available(s,live)?)?;
    let allocation=(evidence.area as u64).checked_mul(4).and_then(|n|n.checked_add(evidence.mask_area as u64))
        .and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: evidence raster memory")?;
    let _raster=grant.hold(allocation)?;
    grant.charge((evidence.area as u64).checked_mul(40).ok_or("E_LIMIT: source pixel projection work")?)?;
    let subject=evidence.subject()?;
    let image=raster(&evidence,subject,grant,c)?;
    let ui=Ui{session:s,grant,held:live,cancel:c};
    let toolbar=if expanded{42.}else{0.};let viewport=[r[0],r[1]+toolbar,r[2],(r[3]-toolbar-78.).max(1.)];
    if expanded{
        let width=(r[2]-18.)/4.;
        for(index,(group,label))in[("readings","Readings"),("partitions","Partitions"),("subjects","Subjects"),("evidence","Evidence")].into_iter().enumerate(){
            ui.button(f,[r[0]+index as f32*(width+6.),r[1],width,32.],label,menu_action(snapshot,id,group,0),false)?;
        }
    }
    let state=if expanded{&s.view_state}else{&Value::Null};let rect=image_rect(&image,viewport,state);
    ui.blit(f,image.as_raw(),image.width(),image.height(),rect,viewport)?;
    let mut pick=action(snapshot,"imagePick");pick["object"]=json!(id);pick["imageRect"]=json!(rect);
    pick["imageExtent"]=json!([evidence.width,evidence.height]);pick["pan"]=json!(expanded);
    pick["imagePanX"]=state["imagePanX"].as_f64().unwrap_or(0.).into();pick["imagePanY"]=state["imagePanY"].as_f64().unwrap_or(0.).into();
    ui.interaction(f,viewport,pick,Some(("image","Retained source pixels and subject evidence")))?;
    if let Some(subject)=subject{
        let measured=rows(&native["measurements"]["measurements"])?;
        evidence.regions(subject,&mut|region|{
            for(measurement_index,measurement)in measured.iter().enumerate(){
                grant.charge(1)?;if measurement["region"].as_u64()!=Some(region as u64){continue;}
                for(index,landmark)in rows(&measurement["landmarks"])?.iter().enumerate(){
                    grant.charge(1)?;if landmark["status"]!="observed-inferred"{continue;}
                    let point=real_array::<2>(&landmark["position"])?;
                    if point.iter().any(|v|!(0. ..=1.).contains(v)){return Err("E_INTEGRITY: normalized measured landmark".into());}
                    let x=rect[0]+point[0]as f32*rect[2];let y=rect[1]+point[1]as f32*rect[3];
                    if x<viewport[0]||y<viewport[1]||x>=viewport[0]+viewport[2]||y>=viewport[1]+viewport[3]{continue;}
                    let marker=[x-3.,y-3.,6.,6.];ui.fill(f,marker,INK)?;
                    let path=format!("/measurements/measurements/{measurement_index}/landmarks/{index}");
                    ui.interaction(f,[x-9.,y-9.,18.,18.],selection(snapshot,id,&path,false),Some(("button","Measured landmark")))?;
                }
            }Ok(())
        })?;
    }
    let y=r[1]+r[3]-58.;let total=rows(&native["interpretations"])?.len();
    let status=if total==0{"No complete interpretation retained".to_owned()}else{
        format!("Interpretation {} of {} · {}",choice.reading+1,total,if evidence.reading().is_some_and(|v|v["partitions"]["complete"]==false){"partition search incomplete"}else{"retained evidence"})};
    ui.text(f,r[0],y+12.,12.,&status,MUTED,r[2],Face::Sans)?;
    if let Some(subject)=subject{
        let decisions=evidence.scope().map(|v|rows(&v["identifications"])).transpose()?.unwrap_or(&[]);
        let decision=decisions.iter().find(|v|v["subject"]==subject["identity"]);
        let status=decision.and_then(|v|v["status"].as_str()).unwrap_or("unresolved");
        let identity=decision.and_then(|v|v["identity"].as_str()).unwrap_or("Identity unresolved");
        let title=format!("{} · {}",identity,status.replace('-'," "));
        ui.text(f,r[0],y+36.,14.,&title,if decision.is_some_and(|v|v["complete"]==true){INK}else{ERROR},r[2],Face::Sans)?;
    }else{
        ui.text(f,r[0],y+36.,14.,"Select a subject region to inspect its observations",INK,r[2],Face::Sans)?;
    }
    Ok(())
}

pub(super) fn menu(s:&NativeSession,snapshot:&Value,q:&Value,card:&Value,grant:&Grant<'_>,c:&AtomicBool)->Result<Value>{
    let id=card["id"].as_str().ok_or("E_TYPE: evidence object")?;let native=&card["native"];
    let choice=Choice::read(&s.view_state,id,&snapshot["revision"])?;let evidence=Evidence::new(native,choice,grant)?;
    let group=q["group"].as_str().unwrap_or("evidence");let offset=q.get("offset").map(ordinal).transpose()?.unwrap_or(0);
    let mut options=Vec::new();let _items=grant.hold(512<<10)?;options.try_reserve_exact(PAGE+2)?;
    let mut count=0usize;
    let mut push=|label:String,request:Value|->Result<()>{
        check(c)?;grant.charge(label.len()as u64+32)?;
        if count>=offset&&count-offset<PAGE{
            if value_memory(&[&request])?>8192||label.len()>4096{return Err("E_LIMIT: bounded evidence menu entry".into());}
            options.push(json!({"label":label,"request":request}));
        }
        count=count.checked_add(1).ok_or("E_LIMIT: evidence choices")?;Ok(())
    };
    match group{
        "readings"=>{for(i,_)in rows(&native["interpretations"])?.iter().enumerate(){
            push(format!("Interpretation {}",i+1),selection(snapshot,id,&format!("/interpretations/{i}"),false))?;
        }},
        "partitions"=>{if let Some(reading)=evidence.reading(){
            push("Individual observed regions".into(),selection(snapshot,id,&format!("/interpretations/{}",choice.reading),false))?;
            for(i,alternative)in rows(&reading["partitions"]["alternatives"])?.iter().enumerate(){
                push(format!("Partition {} · {} subjects",i+1,rows(&alternative["subjects"])?.len()),
                    selection(snapshot,id,&format!("/interpretations/{}/partitions/alternatives/{i}",choice.reading),false))?;
            }
            for(i,page)in reading["partitions"]["alternativePages"].as_array().into_iter().flatten().enumerate(){
                push(format!("Retained partition page {} · {} alternatives",i+1,page["selection"]["count"]),
                    super::recognition_pages::open(snapshot,id,&format!("/interpretations/{}/partitions/alternativePages/{i}",choice.reading)))?;
            }
        }},
        "subjects"=>{for(i,subject)in evidence.subjects()?.iter().enumerate(){
            push(caption(subject,format!("Subject {}",i+1))?,selection(snapshot,id,&format!("{}/subjects/{i}",choice.prefix()),false))?;
        }},
        "evidence"|"representation"=>{
            if let Some(subject)=evidence.subject()?{
                let index=choice.subject.ok_or("E_INVARIANT: selected subject ordinal")?;
                push("Subject observations".into(),selection(snapshot,id,&format!("{}/subjects/{index}",choice.prefix()),true))?;
                if let Some(scope)=evidence.scope(){for(i,decision)in rows(&scope["identifications"])?.iter().enumerate(){
                    if decision["subject"]==subject["identity"]{push("Identity candidates and evidence".into(),
                        selection(snapshot,id,&format!("{}/identifications/{i}",choice.prefix()),true))?;}
                }}
                evidence.regions(subject,&mut|region|{for(i,row)in rows(&native["measurements"]["measurements"])?.iter().enumerate(){
                    if row["region"].as_u64()==Some(region as u64){push(format!("Region {} source measurements",region+1),
                        selection(snapshot,id,&format!("/measurements/measurements/{i}"),true))?;}
                }Ok(())})?;
            }
            if let Some(reading)=evidence.reading(){
                for(i,decision)in rows(&reading["identifications"])?.iter().enumerate(){
                    let applies=evidence.subject()?.is_none_or(|subject|subject["identity"]==decision["subject"]||
                        subject["members"].as_array().is_some_and(|members|members.iter().any(|member|member["identity"]==decision["subject"])));
                    if applies{for(j,page)in decision["candidatePages"].as_array().into_iter().flatten().enumerate(){
                        push(format!("Region {} comparison page {} · {} candidates",i+1,j+1,page["selection"]["count"]),
                            super::recognition_pages::open(snapshot,id,&format!("/interpretations/{}/identifications/{i}/candidatePages/{j}",choice.reading)))?;
                    }}
                }
                for(field,label)in[("imageObservations","Image observations"),("sceneRelations","Scene relationships"),("scene","Ordered taxonomy traversal")]{
                    if !reading[field].is_null(){push(label.into(),selection(snapshot,id,&format!("/interpretations/{}/{field}",choice.reading),true))?;}
                }
            }
            for(field,label)in[("source","Source and provenance"),("correction","Recorded corrections"),("calibrations","Observation calibration")]{
                if !native[field].is_null(){push(label.into(),selection(snapshot,id,&format!("/{field}"),true))?;}
            }
            for(zoom,label)in[(1.,"Fit source image"),(2.,"2× source detail"),(4.,"4× source detail"),(8.,"8× source detail")]{
                let mut request=action(snapshot,"viewImage");request["imageZoom"]=json!(zoom);request["imagePanX"]=json!(0);request["imagePanY"]=json!(0);push(label.into(),request)?;
            }
        },
        _=>return Err("E_SCOPE: native evidence menu".into()),
    }
    drop(push);
    if offset>count{return Err("E_STALE: evidence menu page".into());}
    if offset>0{options.insert(0,json!({"label":"Previous choices","request":menu_action(snapshot,id,group,offset.saturating_sub(PAGE))}));}
    if offset.saturating_add(PAGE)<count{options.push(json!({"label":"More choices","request":menu_action(snapshot,id,group,offset+PAGE)}));}
    Ok(json!({"nativeMenu":{"title":"Identification evidence","revision":snapshot["revision"],"options":options,
        "offset":offset,"total":count,"complete":offset.saturating_add(PAGE)>=count}}))
}

pub(super) fn pick(snapshot:&Value,q:&Value,grant:&Grant<'_>,state:&mut Value,c:&AtomicBool)->Result<Value>{
    let id=q["object"].as_str().ok_or("E_TYPE: evidence object")?;let native=body(object(snapshot,id)?);
    let choice=Choice::read(state,id,&snapshot["revision"])?;let evidence=Evidence::new(native,choice,grant)?;
    let rect=real_array::<4>(&q["imageRect"])?;let extent=real_array::<2>(&q["imageExtent"])?;
    if extent!=[evidence.width as f64,evidence.height as f64]||rect[2]<=0.||rect[3]<=0.{return Err("E_INTEGRITY: evidence viewport extent".into());}
    let x=q["x"].as_f64().filter(|x|x.is_finite()).ok_or("E_TYPE: evidence pick x")?;
    let y=q["y"].as_f64().filter(|y|y.is_finite()).ok_or("E_TYPE: evidence pick y")?;
    let point=[(x-rect[0])/rect[2],(y-rect[1])/rect[3]];
    if point.iter().any(|v|!v.is_finite()||*v<0.||*v>=1.){return Ok(json!({"selection":null,"state":"outside-source-evidence"}));}
    let at=(point[1]*evidence.mask_height as f64).floor()as usize*evidence.mask_width+(point[0]*evidence.mask_width as f64).floor()as usize;
    let subjects=evidence.subjects()?;let mut matches=Vec::new();
    let _choices=grant.hold((subjects.len()as u64).checked_mul(16).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: evidence picks")?)?;
    matches.try_reserve_exact(subjects.len())?;
    for(index,subject)in subjects.iter().enumerate(){
        let mut hit=false;
        evidence.each_mask(subject,&mut|mask|{
            if mask.len()!=evidence.mask_area{return Err("E_INTEGRITY: subject mask extent".into());}
            grant.charge(mask.len()as u64+1)?;
            for(i,value)in mask.iter().enumerate(){if i%4096==0{check(c)?;}
                let observed=value.as_bool().ok_or("E_TYPE: actual Boolean subject mask")?;if i==at{hit|=observed;}}
            Ok(())
        })?;
        if hit{matches.push(index);}
    }
    if matches.len()==1{
        let index=matches[0];let path=format!("{}/subjects/{index}",choice.prefix());let request=selection(snapshot,id,&path,false);
        let result=selected_card(snapshot,&request,grant)?;
        let _result=grant.hold(value_memory(&[&result])?.checked_mul(2).ok_or("E_LIMIT: selected evidence retention")?)?;
        state["selected"]=result["selection"].clone();state["detailPane"]=json!("representation");state["detailScroll"]=json!(0);
        Choice{subject:Some(index),..choice}.store(state,id,&snapshot["revision"]);return Ok(result);
    }
    // Overlapping observed masks are a real selection ambiguity. The menu
    // exposes each retained subject; ordering never chooses a canonical ID.
    let _menu=grant.hold((matches.len()as u64).checked_mul(16384).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: overlap choices")?)?;
    let mut options=Vec::new();options.try_reserve_exact(matches.len())?;
    for index in matches{
        options.push(json!({"label":caption(&subjects[index],format!("Subject {}",index+1))?,
            "request":selection(snapshot,id,&format!("{}/subjects/{index}",choice.prefix()),false)}));
    }
    if options.is_empty(){return Ok(json!({"state":"no-observed-subject-at-point","selection":null}));}
    Ok(json!({"state":"ambiguous-subject-selection","nativeMenu":{"title":"Overlapping subject evidence",
        "revision":snapshot["revision"],"options":options}}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_selection_keeps_competing_partitions_separate(){
        let first=Choice::default().from_path("/interpretations/2/partitions/alternatives/3/subjects/1").unwrap();
        assert_eq!(first,Choice{reading:2,partition:Some(3),subject:Some(1)});
        assert_eq!(first.from_path("/measurements/measurements/9/landmarks/1").unwrap(),first);
        assert_eq!(first.from_path("/interpretations/2/subjects/0").unwrap(),Choice{reading:2,partition:None,subject:Some(0)});
        assert_eq!(first.from_path("/interpretations/4").unwrap(),Choice{reading:4,..Choice::default()});
        assert!(first.from_path("/interpretations/02").is_err());
    }
    #[test]
    fn view_choice_is_bound_to_actual_result_and_revision(){
        let mut state=json!({});let choice=Choice{reading:3,partition:Some(2),subject:Some(1)};
        choice.store(&mut state,"result-a",&json!("revision-a"));
        assert_eq!(Choice::read(&state,"result-a",&json!("revision-a")).unwrap(),choice);
        assert_eq!(Choice::read(&state,"result-b",&json!("revision-a")).unwrap(),Choice::default());
        assert_eq!(Choice::read(&state,"result-a",&json!("revision-b")).unwrap(),Choice::default());
    }
    #[test]
    fn unavailable_subjects_are_not_silently_selected(){
        let native=json!({"interpretations":[{"subjects":[{"identity":"a"}],"partitions":{"alternatives":[]}}]});
        assert!(Choice{subject:Some(1),..Choice::default()}.validate(&native).is_err());
        assert!(Choice{partition:Some(0),..Choice::default()}.validate(&native).is_err());
        assert_eq!(Choice::default().validate(&native).unwrap().subject,None);
    }
}
