//! Same-row, dimensionless centered association for the native program VM.
//! Origin and scale come from THIS input only. A constant coordinate has
//! undefined correlation; neither zero nor a learned prior is substituted.
//! Discovery and replay share all numeric, type and work checks.
use super::{numeric,Budget,Result,Value};

#[derive(Clone,Copy)]
pub(super) struct Axis<'a>{pub(super) path:&'a str,integer:bool}
impl<'a> Axis<'a>{
    pub(super) fn parse(v:&'a Value)->Result<Self>{
        if v.as_object().is_none_or(|o|o.len()!=2){return Err("E_TYPE: two typed coordinate fields".into())}
        let path=v["path"].as_str().filter(|s|s.starts_with('/')&&s.len()<=512)
            .ok_or("E_TYPE: relative measured coordinate path")?;
        let integer=match v["kind"].as_str(){
            Some("integer")=>true,Some("number")=>false,_=>return Err("E_TYPE: numeric measured coordinate".into())
        };
        Ok(Self{path,integer})
    }
    pub(super) fn read(self,row:&Value)->Result<Option<f64>>{
        let value=row.pointer(self.path).ok_or("E_EVIDENCE: missing joint measurement")?;
        if !value.is_number()||self.integer&&!value.is_i64()&&!value.is_u64(){
            return Err("E_TYPE: actual paired measurements required".into())
        }
        // Allow a partial law to be rejected during discovery, but never
        // turn a nonexact integer into a claimed scalar observation.
        Ok(numeric(value).ok())
    }
}
fn axes(term:&Value)->Result<[Axis<'_>;2]>{
    if term.as_object().is_none_or(|o|o.len()!=4)||term["op"]!="statistics.row-correlation"||!term["value"].is_object(){
        return Err("E_TYPE: exact same-row correlation expression".into())
    }
    let a=Axis::parse(&term["left"])?;let z=Axis::parse(&term["right"])?;
    if a.path==z.path{return Err("E_TYPE: distinct measurement ports required".into())}
    Ok([a,z])
}
pub(super) fn check(term:&Value)->Result<()>{axes(term).map(|_|())}
fn cost(axes:&[Axis<'_>;2])->u64{64+(axes[0].path.len()+axes[1].path.len())as u64}
pub(super) fn work(term:&Value,rows:u64)->Result<u64>{
    let unit=cost(&axes(term)?);
    rows.checked_mul(unit*3).ok_or_else(||"E_LIMIT: same-row association work".into())
}

#[derive(Default,Clone,Copy)]
pub(super) struct Sum{value:f64,correction:f64}
impl Sum{
    pub(super) fn add(&mut self,x:f64){
        let t=self.value+x;
        self.correction+=if self.value.abs()>=x.abs(){(self.value-t)+x}else{(x-t)+self.value};
        self.value=t;
    }
    pub(super) fn total(self)->f64{self.value+self.correction}
}
fn relative(x:f64,base:f64,scale:f64)->f64{
    let d=x-base;
    if d.is_finite(){d/scale}else{x/scale-base/scale}
}
pub(super) fn measure(term:&Value,rows:&[Value],b:&mut Budget<'_>)->Result<Option<f64>>{
    let pair=axes(term)?;
    if rows.len()<2{return Ok(None)}
    let charge=cost(&pair);
    let mut scale=[0f64;2];let mut anchor=[0.;2];let mut varying=[false;2];
    let mut sum=[Sum::default();2];let mut square=[Sum::default();2];let mut joint=Sum::default();
    let n=rows.len()as f64;
    for pass in 0..3{
        let mean=sum.map(|s|s.total()/n);
        for (block_id,block) in rows.chunks(128).enumerate(){
            b.charge(charge*block.len()as u64,0)?;
            for (i,row) in block.iter().enumerate(){
                let mut centered=[0.;2];
                for k in 0..2{
                    let Some(x)=pair[k].read(row)?else{return Ok(None)};
                    if pass==0{
                        if block_id==0&&i==0{anchor[k]=x}
                        varying[k]|=x!=anchor[k];
                        scale[k]=scale[k].max(x.abs());
                    }else{
                        let value=relative(x,anchor[k],scale[k]);
                        if pass==1{sum[k].add(value)}
                        else{
                            let u=value-mean[k];
                            centered[k]=u;
                            square[k].add(u*u);
                        }
                    }
                }
                if pass==2{joint.add(centered[0]*centered[1]);}
            }
        }
        if !varying[0]||!varying[1]{return Ok(None)}
    }
    let denominator=libm::sqrt(square[0].total())*libm::sqrt(square[1].total());
    if !(denominator>0.&&denominator.is_finite()){return Ok(None)}
    let answer=joint.total()/denominator;
    if !answer.is_finite()||answer.abs()>1.+64.*f64::EPSILON{return Ok(None)}
    Ok(Some(answer.clamp(-1.,1.)))
}
