//! Multiscale structure in the same coordinate system as visual.transfer.
//! Examples contribute independent statistics. No source pixels are sampled
//! during synthesis. A band is always measured against the unchanged input.
use crate::{operative::Budget,visual_transfer::Rgb,Result};
use serde_json::{json,Value};

#[path="visual_contour.rs"] pub(crate) mod contour;
const LEVELS:usize=3;
const BINS:usize=16;
const D:usize=7;
type Features=[f64;D];
type Matrix=[[f64;D];3];
#[derive(Clone,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Structure {
    role:String,
    #[serde(default,skip_serializing_if="Option::is_none")]
    pub(crate) field:Option<crate::visual_field::Field>,
    #[serde(default,skip_serializing_if="Vec::is_empty")]
    couplings:Vec<Coupling>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    contour:Option<contour::ContourGrammar>,
    // RMS detail conditioned on scale and spatial cell (theme), or on
    // illumination, orientation and polarity (style).
    energy:Vec<f64>,
    dispersion:Vec<f64>,
    support:Vec<usize>,
    regression:Matrix,
    mix:f64,
}
impl Structure{
    pub(crate) fn check(&self,role:&str)->Result<()>{
        if self.contour.as_ref().is_some_and(|law|role!="K04"||!law.check())||self.field.as_ref().is_some_and(|f|!f.check(role))||self.role!=role || !matches!(role,"K02"|"K03"|"K04") ||
            self.energy.len()!=LEVELS*BINS||self.dispersion.len()!=LEVELS*BINS||
            self.support.len()!=LEVELS*BINS||self.support.iter().any(|&v|v>16)||
            self.energy.iter().chain(&self.dispersion).any(|x|!(0.0..=1.0).contains(x))||
            !(0.0..=1.0).contains(&self.mix)||self.regression.iter().flatten().any(|v|!v.is_finite()||v.abs()>8.){
            return Err("E_TYPE: invalid multiscale visual mechanism".into())
        }
        let mut seen=[false;BINS];
        for law in &self.couplings{
            if role=="K02"||law.bin>=BINS||seen[law.bin]||self.support[law.bin]<2||
                !(2..=16).contains(&law.examples)||law.coefficients.iter().any(|v|!v.is_finite()||v.abs()>8.)||
                (0..2).any(|k|!(0.0..=6.).contains(&law.min[k])||!(law.min[k]..=6.).contains(&law.max[k])){
                return Err("E_TYPE: invalid cross-scale dependence".into())
            }
            seen[law.bin]=true;
        }
        Ok(())
    }
}
fn light(v:Rgb)->f64{v[0]*0.2126+v[1]*0.7152+v[2]*0.0722}
// The same fine-edge class may be accented in large masses yet suppressed
// in otherwise similar small features. Predict log fine contrast jointly
// from the intermediate and broad bands, with a nested interaction term.
#[derive(Clone,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
struct Coupling{
    bin:usize,
    coefficients:[f64;4],
    examples:usize,
    min:[f64;2],
    max:[f64;2],
}
#[derive(Clone,Copy,Default)]
struct Moments{normal:[[f64;5];5],n:usize,min:[f64;2],max:[f64;2]}
fn contrast(v:f64)->f64{libm::log(1.+255.*v.abs())}
fn basis(u:f64,v:f64)->[f64;4]{[1.,u,v,u*v]}
impl Moments{
    fn push(&mut self,a:&Local){
        let [x,y,z]=a.bands.map(|p|contrast(light(p)));
        let sample=[1.,y,z,y*z,x];
        for i in 0..5{for j in 0..5{self.normal[i][j]+=sample[i]*sample[j];}}
        for (i,t) in [y,z].into_iter().enumerate(){
            if self.n==0{self.min[i]=t;self.max[i]=t;}
            self.min[i]=self.min[i].min(t);self.max[i]=self.max[i].max(t);
        }
        self.n+=1;
    }
    fn fit(&self,cols:usize)->[f64;4]{
        let mut a=self.normal;
        for i in 1..cols{a[i][i]+=0.001*self.n as f64;}
        for k in 0..cols{
            let d=a[k][k];for v in &mut a[k]{*v/=d;}
            let pivot=a[k];
            for (i,r) in a.iter_mut().enumerate().take(cols){
                if k==i{continue}
                let scale=r[k];
                for j in 0..5{r[j]-=scale*pivot[j];}
            }
        }
        std::array::from_fn(|i|if i<cols{a[i][4]}else{0.})
    }
    fn loss(&self,coef:[f64;4])->f64{
        let errors=[coef[0],coef[1],coef[2],coef[3],-1.];
        let mut sum=0.;
        for i in 0..5{for j in 0..5{sum+=errors[i]*errors[j]*self.normal[i][j];}}
        (sum/self.n as f64).max(0.)
    }
}
fn hierarchy(m:&mut Structure,images:&[Vec<Rgb>],side:usize,b:&mut Budget<'_>)->Result<Value>{
    let mut measurements=Vec::new();
    for image in images{
        b.charge(image.len() as u64*900,0)?;
        let mut groups=[Moments::default();BINS];
        for i in 0..image.len(){
            let a=local(image,side,side,i);
            groups[a.key(&m.role,0)].push(&a);
        }
        measurements.push(groups);
    }
    let check=measurements.pop().ok_or("E_INCOMPLETE: hierarchy comparison")?;
    let mut results=Vec::new();
    for j in 0..BINS{
        if m.support[j]<2||check[j].n<12{continue}
        let mut fitted=Moments::default();let mut count=0;
        for observed in &measurements{
            let row=&observed[j];if row.n<12{continue}
            // Give each work equal mass, regardless of subject area.
            for k in 0..5{for l in 0..5{fitted.normal[k][l]+=row.normal[k][l]/row.n as f64;}}
            for i in 0..2{
                fitted.min[i]=if count==0{row.min[i]}else{fitted.min[i].min(row.min[i])};
                fitted.max[i]=fitted.max[i].max(row.max[i]);
            }
            count+=1;
        }
        if count<2{continue}
        fitted.n=count;
        let models=[1,3,4].map(|n|fitted.fit(n));
        let errors=models.map(|model|check[j].loss(model));
        let mut best=0;
        for k in 1..3{
            if errors[k]>=errors[best]||models[k].iter().any(|v|!v.is_finite()||v.abs()>8.){continue}
            let support=measurements.iter().filter(|v|v[j].n>=12&&v[j].loss(models[k])<v[j].loss(models[0])).count();
            if support>=2&&support*2>count{best=k;}
        }
        results.push(json!({"group":j,"logContrastMSE":errors,"selected":best,"works":count}));
        if best>0{
            m.couplings.push(Coupling{bin:j,coefficients:models[best],examples:count,min:fitted.min,max:fitted.max});
        }
    }
    Ok(Value::Array(results))
}

struct Local{bands:[Rgb;3],bins:[usize;3],supported:[bool;LEVELS],cell:usize}
impl Local{
    fn features(&self)->Features{
        let [a,b,c]=self.bands.map(light);
        [a,b,c,a.abs(),b.abs(),c.abs(),a*b]
    }
    fn key(&self,role:&str,s:usize)->usize{s*BINS+if role=="K03"{self.cell}else{self.bins[s]}}
}
fn local(v:&[Rgb],w:usize,h:usize,i:usize)->Local{
    local_visible(v,w,h,i,None)
}
fn local_visible(v:&[Rgb],w:usize,h:usize,i:usize,visible:Option<&[bool]>)->Local{
    let (x,y)=(i%w,i/w);
    let at=|a:usize,d:usize|d.min(h-1)*w+a.min(w-1);
    let center_visible=visible.is_none_or(|mask|mask[i]);
    let mut previous_supported=center_visible;
    let mut supported=[false;LEVELS];
    let mut previous=v[i];
    let mut bins=[0;LEVELS];
    let bands=std::array::from_fn(|s|{
        let r=((w.min(h)*(1usize<<(s*2))+32)/64).max(1);
        let (l,t)=(x.saturating_sub(r),y.saturating_sub(r));
        let indices=[at(l,y),at(x+r,y),at(x,t),at(x,y+r),at(l,t),at(l,y+r),at(x+r,t),at(x+r,y+r)];
        let low_supported=center_visible&&visible.is_none_or(|mask|indices.iter().all(|&j|mask[j]));
        supported[s]=low_supported&&previous_supported;
        previous_supported=low_supported;
        let p=indices.map(|j|v[j]);
        let low:Rgb=std::array::from_fn(|c|(4.*v[i][c]+2.*p[..4].iter().map(|q|q[c]).sum::<f64>()+
            p[4..].iter().map(|q|q[c]).sum::<f64>())/16.);
        let band=std::array::from_fn(|c|previous[c]-low[c]);
        let dx=light(p[1])-light(p[0]);let dy=light(p[3])-light(p[2]);
        let dir=if dx.abs()>2.*dy.abs(){0}else if dy.abs()>2.*dx.abs(){1}else if dx*dy<0.{2}else{3};
        bins[s]=dir+4*usize::from(light(band)>0.)+8*usize::from(light(low)>=0.5);
        previous=low;if supported[s]{band}else{[0.;3]}
    });
    Local{bands,bins,supported,cell:(4*y/h)*4+4*x/w}
}
fn signature(v:&[Rgb],w:usize,h:usize,role:&str)->Vec<Option<f64>>{
    signature_visible(v,w,h,role,None)
}
fn signature_visible(v:&[Rgb],w:usize,h:usize,role:&str,visible:Option<&[bool]>)->Vec<Option<f64>>{
    let mut sum=[0.;LEVELS*BINS];let mut count=[0usize;LEVELS*BINS];
    for i in 0..v.len(){
        let a=local_visible(v,w,h,i,visible);
        for s in 0..LEVELS{
            if !a.supported[s]{continue}
            let j=a.key(role,s);
            count[j]+=1;sum[j]+=light(a.bands[s]).powi(2);
        }
    }
    (0..sum.len()).map(|i|(count[i]>=4).then(||(sum[i]/count[i] as f64).sqrt().min(1.))).collect()
}
fn median(v:&mut [f64])->f64{
    if v.is_empty(){return 0.}
    v.sort_by(f64::total_cmp);(v[v.len()/2]+v[(v.len()-1)/2])*0.5
}
fn adjust(m:&Structure,a:&Local,c:usize)->f64{
    m.regression[c].iter().zip(a.features()).map(|(x,y)|x*y).sum::<f64>().clamp(-0.5,0.5)*m.mix
}
pub(crate) fn paired(before:&[Vec<Rgb>],after:&[Vec<Rgb>],baseline:&[Vec<Rgb>],side:usize,
    b:&mut Budget<'_>)->Result<(Structure,Value)>{
    let last=before.len()-1;
    let mut normal=[[0.;D+3];D];
    for k in 0..last{
        b.charge((side*side*640)as u64,0)?;
        for (i,p) in after[k].iter().enumerate(){
            let f=local(&before[k],side,side,i).features();
            for r in 0..D{
                for j in 0..D{normal[r][j]+=f[r]*f[j]}
                for c in 0..3{normal[r][D+c]+=f[r]*(p[c]-baseline[k][i][c]);}
            }
        }
    }
    let unchanged:Rgb=std::array::from_fn(|c|before[last].iter().zip(&after[last])
        .map(|(x,y)|(x[c]-y[c]).abs()).sum::<f64>()/(side*side)as f64);
    let mut best=None;let mut alternatives=Vec::new();
    for penalty in [0.,0.00001,0.001,0.1]{
        let mut a=normal;
        let mut regression=[[0.;D];3];
        if penalty>0.{
            for i in 0..D{a[i][i]+=penalty*(side*side*last)as f64;}
            for i in 0..D{
                let d=a[i][i];
                if d<=0.{return Err("E_NUMERIC: singular detail fit".into())}
                for v in &mut a[i]{*v/=d}
                let pivot=a[i];
                for (j,row) in a.iter_mut().enumerate(){
                    if j!=i{let scale=row[i];for t in i..D+3{row[t]-=pivot[t]*scale;}}
                }
            }
            regression=std::array::from_fn(|c|std::array::from_fn(|r|a[r][D+c].clamp(-8.,8.)));
        }
        let m=Structure{field:None,couplings:Vec::new(),contour:None,role:"K02".into(),regression,energy:vec![0.;48],dispersion:vec![0.;48],support:vec![0;48],
            mix:if penalty==0.{0.}else{1.}};
        b.charge((side*side*600)as u64,0)?;
        let mut errors=[0.;3];
        for (i,p) in after[last].iter().enumerate(){
            let a=local(&before[last],side,side,i);
            for c in 0..3{
                let out=(baseline[last][i][c]+adjust(&m,&a,c)).clamp(0.,1.);
                errors[c]+=(p[c]-out).abs()/(side*side)as f64;
            }
        }
        let loss=errors.iter().copied().sum::<f64>();
        let safe=(0..3).all(|c|errors[c]<=unchanged[c]+1./255.)&&(0..3).any(|c|errors[c]+1./255. < unchanged[c]);
        alternatives.push(json!({"ridge":penalty,"channelMAE":errors,"preservesChannels":safe}));
        if !safe{continue}
        if best.as_ref().is_none_or(|(e,_,_) : &(f64,usize,Structure)|loss<*e){
            best=Some((loss,alternatives.len()-1,m))
        }
    }
    let (_,choice,model)=best.ok_or("E_INCONCLUSIVE: paired structural corrections did not improve the preserved channels")?;
    Ok((model,json!({"method":"aligned band residual regression","selected":choice,"alternatives":alternatives,
        "active":choice!=0,"independentQuality":"unevaluated"})))
}
pub(crate) fn observe(role:&str,images:&[Vec<Rgb>],side:usize,b:&mut Budget<'_>)->Result<(Structure,Value)>{
    let mut signatures=Vec::new();
    for image in images{
        b.charge((side*side*600) as u64,0)?;
        signatures.push(signature(image,side,side,role));
    }
    let check=signatures.pop().ok_or("E_INCOMPLETE: visual comparison")?;
    let mut m=Structure{field:None,couplings:Vec::new(),contour:None,role:role.to_owned(),energy:Vec::new(),dispersion:Vec::new(),support:Vec::new(),
        regression:[[0.;D];3],mix:1.};
    let mut unstable=Vec::new();let mut missing=Vec::new();
    for (i,observed) in check.iter().enumerate(){
        let mut v=signatures.iter().filter_map(|s|s[i]).collect::<Vec<_>>();
        let center=median(&mut v);
        for x in &mut v{*x=(*x-center).abs();}
        let spread=median(&mut v);
        m.energy.push(center);m.dispersion.push(spread);
        let mut count=v.len();
        if count<2||observed.is_none(){missing.push(i);count=0}
        else if (observed.unwrap_or_default()-center).abs()>3.*spread.max(1./255.)+center*0.5{
            unstable.push(i);count=0
        }
        m.support.push(count);
    }
    let active=m.support.iter().filter(|&&v|v>0).count();
    let dependence=hierarchy(&mut m,images,side,b)?;
    let contour_comparison=if role=="K04"{
        let (law,report)=contour::fit(images,side,b)?;m.contour=law;report
    }else{Value::Null};
    let report=json!({"scaleComparison":dependence,"contourComparison":contour_comparison,"method":if role=="K03"{"spatial hierarchy"}else{"oriented shading and edge grammar"},
        "supported":active,"unobserved":missing,"contradictions":unstable,"cellsPerScale":16,
        "detailRms":m.energy,"medianAbsoluteDeviation":m.dispersion,"independentQuality":"unevaluated"});
    Ok((m,report))
}

// Theme and Style constrain the same band simultaneously. Fit a shared
// log-gain by least squares, with a unit-gain prior. A flat region cannot
// acquire a fictitious edge. The paired procedure is a residual of this solve.
pub(crate) fn render(source:&[Rgb],target:&mut [Rgb],w:usize,h:usize,models:&[(Structure,f64)],
    b:&mut Budget<'_>)->Result<()>{
    render_visible(source,target,w,h,models,None,b)
}
pub(crate) fn render_visible(source:&[Rgb],target:&mut [Rgb],w:usize,h:usize,models:&[(Structure,f64)],visible:Option<&[bool]>,
    b:&mut Budget<'_>)->Result<()>{
    if models.is_empty(){return Ok(())}
    if visible.is_some_and(|mask|mask.len()!=source.len()){return Err("E_SHAPE: visibility extent".into())}
    let visible=visible.filter(|mask|mask.iter().any(|v|!*v));
    let mut goals=Vec::new();
    for (m,gain) in models{
        b.charge(source.len() as u64*700,0)?;
        if m.role=="K02"{continue}
        let current=signature_visible(source,w,h,&m.role,visible);
        let mut weights=[(0.,0.);48];
        for (j,item) in current.iter().enumerate(){
            if let Some(actual)=item{
                if m.support[j]<2||*actual<1./255.{continue}
                let precision=m.energy[j]/(m.energy[j]+m.dispersion[j]+1./255.);
                let ratio=(m.energy[j]/actual).clamp(0.35,2.5);
                weights[j]=(precision*gain*libm::log(ratio),precision*gain);
            }
        }
        let mut laws=[None;BINS];
        for law in &m.couplings{laws[law.bin]=Some(law);}
        goals.push((&m.role,weights,laws));
    }
    b.charge(source.len() as u64*1600,0)?;
    for (i,out) in target.iter_mut().enumerate(){
        if i%1024==0{b.check()?}
        if visible.is_some_and(|mask|!mask[i]){continue}
        let a=local_visible(source,w,h,i,visible);
        let mut scales=[1.;LEVELS];
        for s in (0..LEVELS).rev(){
            if !a.supported[s]{continue}
            let (mut sum,mut mass)=(0f64,1f64);
            for (role,weights,laws) in &goals{
                let key=a.key(role,s);
                let (v,p)=weights[key];sum+=v;mass+=p;
                if s!=0||p<=0.||!a.supported.iter().all(|v|*v){continue}
                if let Some(law)=laws[key]{
                    // Both coarser gains already include the other files.
                    // Extrapolation beyond the observed ranges is disabled.
                    let y=contrast(light(a.bands[1])*scales[1]);
                    let z=contrast(light(a.bands[2])*scales[2]);
                    if y<law.min[0]||y>law.max[0]||z<law.min[1]||z>law.max[1]{continue}
                    let expected=law.coefficients.iter().zip(basis(y,z)).map(|(c,v)|c*v).sum::<f64>();
                    let actual=contrast(light(a.bands[0]));
                    sum+=p*(expected-actual).clamp(-1.,0.9);
                    mass+=p;
                }
            }
            scales[s]=libm::exp(sum/mass);
        }
        for s in 0..LEVELS{
            for c in 0..3{out[c]+=(scales[s]-1.)*a.bands[s][c]}
        }
        for (m,g) in models{
            if m.role=="K02"&&a.supported.iter().all(|v|*v){for c in 0..3{out[c]+=g*adjust(m,&a,c);}}
        }
        for v in out{*v=v.clamp(0.,1.);}
    }
    let fields=models.iter().filter_map(|(m,g)|m.field.as_ref().map(|f|(m.role.as_str(),f,*g))).collect::<Vec<_>>();
    crate::visual_field::render_visible(source,target,w,h,&fields,visible,b)?;
    for (m,gain) in models{
        if let Some(grammar)=m.field.as_ref().and_then(|f|f.native_contour.as_ref()).filter(|_|(source.len()as u64).saturating_mul(contour::ORIGINAL_RENDER_WORK)<=b.limits.work.saturating_sub(b.work)/2){
            contour::render_original(grammar,m.contour.as_ref(),source,target,w,h,visible,*gain,b)?;
        }else if let Some(grammar)=&m.contour{contour::render_visible(grammar,source,target,w,h,visible,*gain,b)?;}
    }
    Ok(())
}

// A missing observation cannot disprove a formerly supported band.
// Explicitly contradicted bands remain inactive, including on revision.
pub(crate) fn reconcile(next:&mut Structure,prior:&Value,report:&mut Value)->Result<()>{
    if prior.is_null(){return Ok(())}
    let old:Structure=serde_json::from_value(prior.clone())?;
    old.check(&next.role)?;
    if next.role=="K02"{return Ok(())}
    let mut retained=Vec::new();let mut disabled=Vec::new();let mut added=Vec::new();
    for i in 0..48{
        if old.support[i]>=2&&next.support[i]==0{
            if report["unobserved"].as_array().is_some_and(|v|v.contains(&json!(i))){
                next.support[i]=old.support[i];next.energy[i]=old.energy[i];next.dispersion[i]=old.dispersion[i];
                if i<BINS{
                    if let Some(law)=old.couplings.iter().find(|law|law.bin==i){next.couplings.push(law.clone());}
                }
                retained.push(i);
            }else{disabled.push(i);}
        }else if old.support[i]==0&&next.support[i]>=2{added.push(i);}
    }
    if next.role=="K04"{contour::reconcile(&mut next.contour,&old.contour,&mut report["contourComparison"]);}
    report["detailRms"]=json!(next.energy);
    report["medianAbsoluteDeviation"]=json!(next.dispersion);
    report["carried"]=json!(retained);
    report["disabled"]=json!(disabled);
    report["added"]=json!(added);
    Ok(())
}

#[cfg(test)]
mod visible_structure_tests{
    use super::*;
    use crate::operative::Limits;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn opaque_interiors_transfer_but_hidden_rgb_never_changes_visible_structure()->Result<()>{
        let side=64usize;
        let visible:Vec<bool>=(0..side*side).map(|i|{let (x,y)=(i%side,i/side);x>=8&&x<56&&y>=8&&y<56}).collect();
        let a:Vec<Rgb>=(0..side*side).map(|i|if visible[i]{let x=(i%side)as f64;[0.5+0.12*libm::sin(x*0.8);3]}else{[0.;3]}).collect();
        let z:Vec<Rgb>=a.iter().enumerate().map(|(i,&p)|if visible[i]{p}else{[1.,0.8,0.3]}).collect();
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits{work:1_000_000_000,..Limits::default()},&cancel);
        // Active fitted laws with nonzero regional energy + conditional field.
        let m:Structure=serde_json::from_value(json!({"role":"K04","energy":vec![0.25;48],"dispersion":vec![0.01;48],"support":vec![3;48],"regression":([[0.;7];3]),"mix":1.,
            "field":{"estimates":vec![Some([0.9,0.8,0.6]);4]},
            "contour":{"bins":vec![Some(json!({"spread":0.1,"dispersion":0.01,"works":3}));8]}}))?;
        m.check("K04")?;
        let(mut out_a,mut out_z)=(a.clone(),z.clone());
        render_visible(&a,&mut out_a,side,side,&[(m.clone(),1.)],Some(&visible),&mut b)?;
        render_visible(&z,&mut out_z,side,side,&[(m.clone(),1.)],Some(&visible),&mut b)?;
        let mut changed=0;
        for i in 0..a.len(){if visible[i]{assert_eq!(out_a[i],out_z[i]);changed+=usize::from(out_a[i]!=a[i]);}else{assert_eq!(out_a[i],a[i]);assert_eq!(out_z[i],z[i]);}}
        assert!(changed>100,"must still enact visible style, not disable transfer");
        let mut full=a.clone();let mut all=a.clone();render(&a,&mut full,side,side,&[(m.clone(),1.)],&mut b)?;
        render_visible(&a,&mut all,side,side,&[(m,1.)],Some(&vec![true;a.len()]),&mut b)?;
        assert_eq!(all,full);Ok(())
    }
}
