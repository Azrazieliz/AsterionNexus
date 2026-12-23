//! Detect a repeatable cross-axis change in aligned rest shapes. For example,
//! a model can widen toward one end without moving the opposite end equally.
//! Only one axis may drive the other axes; no feedback cycle is admitted.
//! The driver remains strictly monotone. At a fixed driver, every other
//! derivative has lower bound g - 4|bend| - |taper| >= 0.28 g. This protects
//! the coordinate map, not individual triangle quality or articulation.
use super::*;

#[derive(Clone,Copy,Default)]
pub(super) struct Product{tt:f64,xt:f64,qt:f64,yt:f64}
impl Product{
    pub(super) fn update(&mut self,t:f64,x:f64,q:f64,y:f64){
        self.tt+=t*t;self.xt+=x*t;self.qt+=q*t;self.yt+=y*t;
    }
    fn coefficient(self,p:&Pair,k:usize,g:f64,q:f64)->Option<f64>{
        // Do not infer a taper from an axis whose conditional variation
        // is indistinguishable from a single gain or a one-axis bend.
        let xx=p.xx[k];let xy=p.xq[k];
        let mut variation=self.tt-self.xt*self.xt/xx;
        let rem=p.qq[k]-xy*xy/xx;
        if rem>xx*1e-5{variation-=(self.qt-self.xt*xy/xx).powi(2)/rem;}
        if variation<=xx*1e-5{return None}
        let t=(self.yt-g*self.xt-q*self.qt)/self.tt;
        (t.is_finite()&&t.abs()<=0.24*g).then_some(t)
    }
    fn error(self,p:&Pair,k:usize,g:f64,q:f64,t:f64)->f64{
        (p.curved(k,g,q)+(t*t*self.tt+2.*t*(g*self.xt+q*self.qt-self.yt))/p.yy[k]).max(0.)
    }
}

pub(super) fn basis(x:f64,driver:f64,sigma:f64)->f64{
    if sigma<=1e-10{return 0.}
    x*(driver/(2.*sigma)).clamp(-1.,1.)
}

#[derive(Clone,Copy,Default)]
pub(super) struct Control{pub(super) driver:usize,pub(super) slope:Point}
impl Control{
    pub(super) fn active(&self)->bool{self.slope.iter().any(|&s|s!=0.)}
    pub(super) fn project(&self,k:usize,x:f64,driver:f64,sigma:f64,mean:f64)->f64{
        self.slope[k]*(basis(x,driver,sigma)-mean)
    }
    pub(super) fn read(law:&Value)->Result<Self>{
        if law["schema"]!="asterion.centered-proportions/3"{
            if law.get("driver").is_some()||law.get("taper").is_some(){return Err("E_TYPE: unexpected shape interaction".into())}
            return Ok(Self::default())
        }
        let driver=law["driver"].as_u64().filter(|&i|i<3).ok_or("E_SHAPE: taper axis")? as usize;
        let slope:Point=serde_json::from_value(law["taper"].clone())?;
        let value=Self{driver,slope};
        if slope[driver]!=0.||!value.active(){return Err("E_SHAPE: self-coupled or empty taper".into())}
        for k in 0..3{
            let g=law["scale"][k].as_f64().ok_or("E_SHAPE: taper scale")?;
            if !slope[k].is_finite()||slope[k].abs()>0.24*g{return Err("E_RANGE: non-monotone taper".into())}
        }
        Ok(value)
    }
}

/// Choose the common axis using fitting pairs only. The original selection
/// pair can veto an axis, never propose a replacement or fit coefficients.
pub(super) fn select(pairs:&[Pair],selector:&Pair,gain:Point,bend:Point,errors:&mut Point,
                     b:&mut Budget<'_>)->Result<Control>{
    let mut best=Control::default();
    let mut improvement=0.;
    for driver in 0..3{
        let mut candidate=Control{driver,slope:[0.;3]};
        let mut proposal=0.;
        for k in 0..3{
            if driver==k{continue}
            let g=gain[k];let q=bend[k];
            b.charge((pairs.len()as u64).checked_mul(1024).ok_or("E_LIMIT: paired rest residuals")?,0)?;
            let Some(mut fits)=pairs.iter().map(|p|p.link[k][driver].coefficient(p,k,g,q))
                .collect::<Option<Vec<_>>>()else{continue};
            fits.sort_by(f64::total_cmp);
            let t=(fits[fits.len()/2]+fits[(fits.len()-1)/2])*0.5;
            if fits.iter().any(|&v|v*t<=0.){continue}
            let mut measured=0.;
            let mut supported=true;
            for (i,p) in pairs.iter().enumerate(){
                if i%128==0{b.check()?;}
                let old=p.curved(k,g,q).min(p.curved(k,1.,0.));
                let new=p.link[k][driver].error(p,k,g,q,t);
                if !new.is_finite()||new+1e-9>=0.92*old{supported=false;break}
                measured+=old-new;
            }
            if supported{candidate.slope[k]=t;proposal+=measured;}
        }
        if proposal>improvement{improvement=proposal;best=candidate;}
    }
    for k in 0..3{
        let t=best.slope[k];if t==0.{continue}
        let old=errors[k].min(selector.curved(k,1.,0.));
        let next=selector.link[k][best.driver].error(selector,k,gain[k],bend[k],t);
        if !next.is_finite()||next+1e-9>=0.92*old{best.slope[k]=0.;}
        else{errors[k]=next;}
    }
    Ok(best)
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::operative::Limits;
    use std::sync::atomic::AtomicBool;

    fn original(width:i32,delta:i32)->Value{
        let mut text=String::new();
        for z in [-1,1]{for y in [-1,1]{for x in [-1,1]{
            text+=&format!("v {} {y} {z}\n",x*width*(10+delta*y));
        }}}
        text+="f 1 2 4 3\nf 5 6 8 7\nf 1 2 6 5\nf 3 4 8 7\nf 1 3 7 5\nf 2 4 8 6\n";
        json!({"text":text,"sha256":format!("{:x}",Sha256::digest(text.as_bytes()))})
    }

    #[test]
    fn symmetric_width_change_with_height_needs_both_axes_and_an_agreeing_selector()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:100_000_000,..Default::default()},&cancel);
        let mut rows=json!([original(1,0),original(1,1),original(2,0),original(2,1),original(3,0),original(3,1)]);
        let (law,report)=discover(&rows,&Value::Null,&mut b)?;
        assert_eq!(law["schema"],"asterion.centered-proportions/3");
        assert_eq!(law["driver"],1);
        assert!((law["taper"][0].as_f64().unwrap()-0.2).abs()<1e-10);
        assert_eq!(report["selected"],4);
        assert_eq!(report["independentQualification"],false);
        rows[5]=original(3,-1);
        assert!(discover(&rows,&Value::Null,&mut b).is_err());
        Ok(())
    }
    #[test]
    fn deformation_reuses_rest_pivot_across_joints_and_leaves_padding_untouched()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&cancel);
        let mut joints=vec![0.;48];
        joints[0]=1.;joints[1]=1.;joints[16]=1.;joints[17]= -1.;joints[32]=12.;
        let input=json!({"coordinates":{"values":[-1,-1,-1,1,-1,1,-1,1,1,1,1,-1,7,8,9]},"joint":{"values":joints}});
        let operation=json!({"vertices":4,"joints":2});
        let mut models=json!([{"model":{"kind":"Affine"},"strength":1,"proportions":{
            "schema":"asterion.centered-proportions/3","scale":[1,1,1],"bend":[0,0,0],
            "taper":[0.2,0,0],"driver":1,"frame":"aligned-xyz"}}]);
        let output=apply(input.clone(),&models,&operation,&mut b)?;
        let y=&output["joint"]["values"];let x=&output["coordinates"]["values"];
        assert_eq!(x[9],y[0]);assert_eq!(x[3],y[16]);
        assert!(y[0].as_f64().unwrap()>1.&&y[16].as_f64().unwrap()<1.);
        assert_eq!(y[32],input["joint"]["values"][32]);assert_eq!(x[12],7);
        models[0]["proportions"]["driver"]=json!(0);
        assert!(apply(input.clone(),&models,&operation,&mut b).is_err());
        models[0]["proportions"]["driver"]=json!(1);
        models[0]["proportions"]["taper"][0]=json!(0.241);
        assert!(apply(input,&models,&operation,&mut b).is_err());
        Ok(())
    }
}
