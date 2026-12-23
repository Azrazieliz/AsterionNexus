//! Read the exact supplied OBJ bytes in the retained study record. Keep one
//! incidence stamp per possible vertex only while checking a single file.
//! All subsequent passes are over borrowed text; neither two full meshes
//! nor per-face vectors need to coexist. Material and normal indices do not
//! confer a surface-normal, appearance, skinning or correspondence claim.
use super::*;

fn words(line:&str)->std::str::SplitWhitespace<'_>{
    line.split('#').next().unwrap_or_default().split_whitespace()
}
fn index(token:&str)->Result<usize>{
    let i=token.split('/').next().unwrap_or_default().parse::<usize>()?;
    if i==0{return Err("E_TOPOLOGY: positive OBJ indices required".into())}
    Ok(i)
}
fn point(mut fields:std::str::SplitWhitespace<'_>)->Result<Point>{
    let mut p=[0.;3];
    for x in &mut p{
        *x=fields.next().ok_or("E_SHAPE: XYZ position")?.parse::<f64>()?;
        if !x.is_finite()||x.abs()>1e8{return Err("E_RANGE: OBJ coordinate".into())}
    }
    if fields.next().is_some(){return Err("E_SHAPE: only XYZ positions can establish a rest frame".into())}
    Ok(p)
}

pub(crate) struct Mesh<'a>{
    text:&'a str,
    centre:Point,
    pub(crate) count:usize,
    pub(crate) faces:usize,
}
impl<'a> Mesh<'a>{
    pub(crate) fn read(row:&'a Value,b:&mut Budget<'_>)->Result<Self>{
        let text=row["text"].as_str().filter(|s|!s.is_empty()).ok_or("E_TYPE: UTF-8 OBJ")?;
        b.charge((text.len()as u64).checked_mul(256).ok_or("E_LIMIT: OBJ inspection work")?,0)?;
        let mut raw=Sha256::new();
        for part in text.as_bytes().chunks(65536){b.check()?;raw.update(part);}
        if row["sha256"]!=format!("{:x}",raw.finalize()){return Err("E_EVIDENCE: altered OBJ".into())}
        // Even the shortest valid position ("v 0 0 0") takes seven
        // bytes. Refuse before allocating; unused vertices retain stamp 0.
        let mut stamps=Vec::<usize>::new();
        let max=text.len()/7;
        let bytes=max.checked_mul(std::mem::size_of::<usize>()).ok_or("E_LIMIT: OBJ extent")?;
        if bytes as u64>b.limits.memory_bytes/16{return Err("E_RESOURCE_EXHAUSTED: OBJ incidence workspace".into())}
        stamps.try_reserve_exact(max).map_err(|_|"E_RESOURCE_EXHAUSTED: OBJ incidence allocation")?;
        let mut centre=[0.;3];let mut faces=0;
        for (line_no,line) in text.lines().enumerate(){
            if line_no%256==0{b.check()?;}
            let mut fields=words(line);
            match fields.next(){
                Some("v")=>{
                    let p=point(fields)?;
                    if stamps.len()>=max{return Err("E_INTEGRITY: inconsistent OBJ position extent".into())}
                    for k in 0..3{centre[k]+=p[k];}
                    stamps.push(0);
                }
                Some("f")=>{
                    faces+=1;
                    let mut n=0;
                    for field in fields{
                        if n%256==0{b.check()?;}
                        let stamp=stamps.get_mut(index(field)?-1).ok_or("E_TOPOLOGY: missing OBJ vertex")?;
                        if *stamp==faces{return Err("E_TOPOLOGY: repeated face corner".into())}
                        *stamp=faces;n+=1;
                    }
                    if n<3{return Err("E_TOPOLOGY: incomplete face".into())}
                }
                Some("vt"|"vn"|"o"|"g"|"s"|"usemtl"|"mtllib")|None=>{},
                _=>return Err("E_TYPE: unsupported OBJ record".into())
            }
        }
        let count=stamps.len();
        if count<4||stamps.contains(&0){return Err("E_INCOMPLETE: require a face at every position".into())}
        for v in &mut centre{*v/=count as f64;}
        Ok(Self{text,centre,count,faces})
    }
    fn lines(&self)->std::str::Lines<'_>{self.text.lines()}
    pub(crate) fn vertices(&self)->impl Iterator<Item=Result<Point>>+'_{
        let centre=self.centre;
        self.lines().filter_map(move|line|{
            let mut fields=words(line);
            if fields.next()!=Some("v"){return None}
            Some(point(fields).map(|p|std::array::from_fn(|k|p[k]-centre[k])))
        })
    }
    pub(crate) fn incidence(&self)->impl Iterator<Item=Result<usize>>+'_{
        // Zero is an impossible index; retaining it as a separator detects
        // repartitioning identical corner streams into different faces.
        self.lines().filter_map(|line|{
            let mut fields=words(line);
            (fields.next()==Some("f")).then_some(fields)
        }).flat_map(|fields|fields.map(index).chain(std::iter::once(Ok(0))))
    }
    pub(super) fn correspond(&self,other:&Self,b:&mut Budget<'_>)->Result<()>{
        let mut a=self.incidence();let mut z=other.incidence();
        if self.count!=other.count||self.faces!=other.faces{return Err("E_TOPOLOGY: paired OBJ shape".into())}
        loop{
            b.check()?;
            for _ in 0..1024{
                match(a.next().transpose()?,z.next().transpose()?){
                    (None,None)=>return Ok(()),
                    (Some(x),Some(y)) if x==y=>{},
                    _=>return Err("E_TOPOLOGY: inconsistent paired vertex incidence".into()),
                }
            }
        }
    }
}

// The last supplied pair first selects between fitted corrections. On
// later additions never silently reuse that selection pair as fitting data.
pub(super) fn selector(rows:&[Value],pinned:&Value)->Result<usize>{
    let n=rows.len()/2;
    if n<3||rows.len()%2!=0{return Err("E_INCOMPLETE: at least three ordered corresponding OBJ pairs".into())}
    let ordinal=if pinned.is_null(){n}else{usize::try_from(pinned.as_u64().ok_or("E_TYPE: selector ordinal")?)?};
    if ordinal<3||ordinal>n{return Err("E_EVIDENCE: selector outside paired roster".into())}
    Ok(ordinal-1)
}
pub(super) fn sources(rows:&[Value],pair:usize)->Value{
    json!({"before":rows[2*pair]["sha256"],"after":rows[2*pair+1]["sha256"]})
}

pub(crate) fn preserve(prev:&Value,next:&Value)->Result<()>{
    let Some(rows)=next["meshes"].as_array()else{return Ok(())};
    let old=&prev["evaluation"]["proportions"];
    let selected=if let Some(before)=prev["meshes"].as_array(){
        let held=selector(before,&old["selectorOrdinal"])?;
        if !rows.starts_with(before)||old.get("selectorSources").is_some_and(|v|*v!=sources(before,held)){
            return Err("E_EVIDENCE: earlier paired geometry or comparison changed".into())
        }
        held
    }else{selector(rows,&Value::Null)?};
    let report=&next["evaluation"]["proportions"];
    if report["selectorOrdinal"]!=selected+1||report["selectorSources"]!=sources(rows,selected)||
        report["pairCount"]!=rows.len()/2||rows.len()%2!=0{
        return Err("E_EVIDENCE: retain the same comparison pair outside geometry fitting".into())
    }
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    use crate::operative::Limits;

    fn row(text:String)->Value{
        json!({"text":text,"sha256":format!("{:x}",Sha256::digest(text.as_bytes()))})
    }
    fn source(n:usize,scale:usize,after:bool)->Value{
        let mut text=String::new();
        for i in 1..=n{
            text+=&format!("v {} {} {}\n",i*scale*if after{2}else{1},i%7,i%13);
        }
        for i in 3..=n{text+=&format!("f 1 {} {i}\n",i-1);}
        row(text)
    }
    #[test]
    fn larger_study_carries_the_exact_first_selector_across_additions()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:2_000_000_000,..Default::default()},&cancel);
        let rows=(0..8).flat_map(|i|[false,true].map(|after|source(2048,3+i*2,after))).collect::<Vec<_>>();
        let first=json!(&rows[..6]);
        let (_,old)=discover(&first,&Value::Null,&mut b)?;
        let all=Value::Array(rows);
        let (law,new)=discover(&all,&old["selectorOrdinal"],&mut b)?;
        assert_eq!(new["fitPositions"],7*2048);
        assert_eq!(new["selectorOrdinal"],3);
        assert_eq!(new["selectorSources"],old["selectorSources"]);
        assert_eq!(law["scale"],json!([2.,1.,1.]));
        let prior=json!({"meshes":first,"evaluation":{"proportions":old}});
        let mut next=json!({"meshes":all,"evaluation":{"proportions":new}});
        preserve(&prior,&next)?;
        next["evaluation"]["proportions"]["selectorOrdinal"]=json!(8);
        assert!(preserve(&prior,&next).is_err());
        Ok(())
    }
    #[test]
    fn face_separators_and_late_repeated_corners_are_not_lost()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:100_000_000,..Default::default()},&cancel);
        let mut text=String::new();
        for i in 1..=20{text+=&format!("v {i} {} {}\n",i%5,i%7);}
        let make=|split:usize|{
            let mut raw=text.clone();
            for i in 1..=20{
                if i==1{raw.push('f');}else if i==split{raw+="\nf";}
                raw+=&format!(" {i}");
            }
            row(raw)
        };
        let a=make(4);let z=make(5);
        let first=Mesh::read(&a,&mut b)?;
        let changed=Mesh::read(&z,&mut b)?;
        assert!(first.correspond(&changed,&mut b).is_err());
        let invalid=row(format!("{} 20\n",a["text"].as_str().unwrap()));
        assert!(Mesh::read(&invalid,&mut b).is_err());
        Ok(())
    }
}
