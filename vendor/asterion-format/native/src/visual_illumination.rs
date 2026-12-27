//! Conditional colour from luminance, not a copied palette or texture.
//! A Theme can associate the position of brighter/darker masses with
//! opposite or neighbouring parts of a composition. A Style instead learns
//! a local tonal response conditioned on relief and surround. No semantic
//! label, physical light source, material or author is inferred here.
use super::{Budget,Field,Result,Rgb,Value,json};

type Pair=[f64;2];
type Features=[f64;6];
type Tint=[Pair;16];
type Grid=[[f64;14];16];

#[derive(Clone,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Study{
    role:String,
    selection:[String;2],
    law:Option<Law>,
}
#[derive(Clone,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
struct Law{
    terms:usize,
    range:[Pair;6],
    coefficients:[Features;2],
}
impl Study{
    pub(super) fn check(&self,role:&str)->bool{
        self.role==role&&matches!(role,"K03"|"K04")&&self.selection[0]!=self.selection[1]&&
            self.selection.iter().all(|v|v.parse::<crate::neutral::Digest>().is_ok())&&
            self.law.as_ref().is_none_or(Law::valid)
    }
}
impl Law{
    fn valid(&self)->bool{
        matches!(self.terms,1|4|6)&&self.coefficients.iter().all(|v|
            v.iter().enumerate().all(|(k,x)|x.is_finite()&&x.abs()<=8.&&(k<self.terms||*x==0.)))&&
            self.range.iter().all(|[a,z]|a.is_finite()&&z.is_finite()&&a<=z&&*a>= -4.&&*z<=4.)
    }
    fn predict(&self,x:&Features)->Option<Pair>{
        for (k,&v) in x.iter().enumerate().take(self.terms){
            if self.coefficients.iter().all(|axis|axis[k]==0.){continue}
            let [lo,hi]=self.range[k];
            if v<lo||v>hi{return None}
        }
        let t=self.coefficients.map(|r|r.iter().zip(x).map(|(a,b)|a*b).sum::<f64>());
        t.iter().all(|v|v.is_finite()&&v.abs()<=2.).then_some(t)
    }
}

struct Scene{luma:[f64;16],texture:[f64;16],tint:Tint}
fn luma([r,g,b]:Rgb)->f64{0.2126*r+0.7152*g+0.0722*b}
impl Scene{
    fn from_grid(grid:&Grid)->Option<Self>{
        let mut l=[0.;16];let mut texture=[0.;16];let mut tint=[[0.;2];16];
        let mut mean=[0.;2];
        for (i,c) in grid.iter().enumerate(){
            if c[0]<=0.||c[1..4].iter().any(|v|!v.is_finite()||*v<0.||*v>1.+1e-9){return None}
            l[i]=luma([c[1],c[2],c[3]]);
            let variance=c[9]-l[i]*l[i];
            if !variance.is_finite()||variance< -1e-9||c[9]>l[i]+1e-9{return None}
            texture[i]=libm::sqrt(variance.max(0.));
            tint[i]=[c[1]-c[2],c[3]-c[2]];
            for k in 0..2{mean[k]+=tint[i][k]/16.;}
        }
        for v in &mut tint{for k in 0..2{v[k]-=mean[k];}}
        Some(Self{luma:l,texture,tint})
    }
    fn features(&self,role:&str)->[Features;16]{
        let l=&self.luma;
        let centre=l.iter().sum::<f64>()/16.;
        let detail=self.texture.iter().sum::<f64>()/16.;
        let mut rows:[Features;16]=std::array::from_fn(|i|{
            let x=i%4;let y=i/4;
            let (a,b)=(l[i-usize::from(x>0)],l[i+usize::from(x<3)]);
            let (u,d)=(l[i-4*usize::from(y>0)],l[i+4*usize::from(y<3)]);
            let surround=l[i]-0.25*(a+b+u+d);
            let light=l[i]-centre;
            if role=="K03"{
                // Scene key, counterpoint, horizontal & vertical flow,
                // local isolation and interaction with the opposite mass.
                [light,l[i]-l[15-i],b-a,d-u,surround,surround*(l[i]-l[15-i])]
            }else{
                let relief=self.texture[i]-detail;
                [light,light*light.abs(),surround,relief,relief*light,surround*light]
            }
        });
        // Exclude a whole-work cast. That remains with the existing
        // Layout/Tone operator rather than being applied a second time.
        for j in 0..6{
            let mean=rows.iter().map(|r|r[j]).sum::<f64>()/16.;
            for row in &mut rows{row[j]-=mean;}
        }
        rows
    }
}

#[derive(Default)]
struct Corpus{works:usize,normal:[[f64;8];6],range:[Pair;6],layout:Tint}
impl Corpus{
    fn observe(&mut self,role:&str,scene:&Scene){
        for (i,x) in scene.features(role).iter().enumerate(){
            for r in 0..6{
                if self.works==0&&i==0{self.range[r]=[x[r],x[r]];}
                self.range[r][0]=self.range[r][0].min(x[r]);
                self.range[r][1]=self.range[r][1].max(x[r]);
                for c in 0..6{self.normal[r][c]+=x[r]*x[c]/16.;}
                for c in 0..2{self.normal[r][6+c]+=x[r]*scene.tint[i][c]/16.;}
            }
            for c in 0..2{self.layout[i][c]+=scene.tint[i][c];}
        }
        self.works+=1;
    }
    fn fit(&self,terms:usize)->Option<Law>{
        let mut a=self.normal;
        for (k,row) in a.iter_mut().enumerate().take(terms){row[k]+=self.works as f64*0.0001;}
        for k in 0..terms{
            let pivot=a[k][k];
            if !pivot.is_finite()||pivot<=1e-12{return None}
            for x in &mut a[k]{*x/=pivot;}
            let p=a[k];
            for (j,row) in a.iter_mut().enumerate().take(terms){
                if k==j{continue}
                let t=row[k];
                for i in 0..8{row[i]-=t*p[i];}
            }
        }
        let coefficients=std::array::from_fn(|c|std::array::from_fn(|i|if i<terms{a[i][c+6]}else{0.}));
        let law=Law{terms,coefficients,range:self.range};
        law.valid().then_some(law)
    }
}

// Convert an opponent shift to a zero-luminance sRGB vector. Scale the
// entire vector into the gamut before applying it; independent channel
// clipping would change luminance and hue near black, white or saturation.
fn shift(p:Rgb,[r,b]:Pair)->Rgb{
    let g= -0.2126*r-0.0722*b;
    let delta=[r+g,g,b+g];
    let mut gain=1f64;
    for i in 0..3{
        if delta[i]>0.{gain=gain.min((1.-p[i])/delta[i]);}
        if delta[i]<0.{gain=gain.min(-p[i]/delta[i]);}
    }
    std::array::from_fn(|i|(p[i]+gain.max(0.)*delta[i]).clamp(0.,1.))
}

// Controls are complete surveys reduced to cell centres. Remove their
// relative chroma, preserve only luminance and texture as predictors, then
// compare the rendered colour to the actual held observation. This tests
// one relation, not the illustration, not independent qualification.
fn loss(scene:&Scene,mut predict:impl FnMut(usize)->Option<Pair>)->(Pair,usize){
    let mut errors=[0.;2];let mut covered=0;
    for i in 0..16{
        let prediction=predict(i);
        if prediction.is_some(){covered+=1;}
        let [r,g,b]=shift([scene.luma[i];3],prediction.unwrap_or_default().map(|v|v*0.5));
        for (k,d) in [r-g,b-g].into_iter().enumerate(){errors[k]+=(d-scene.tint[i][k]).powi(2)/16.;}
    }
    (errors,covered)
}
fn sum(p:Pair)->f64{p[0]+p[1]}
fn scene(row:&Value,b:&mut Budget<'_>)->Result<Option<Scene>>{
    b.charge(8192,0)?;
    Ok(Scene::from_grid(&serde_json::from_value::<Grid>(row["cells"].clone())?))
}

pub(super) fn learn(rows:&[Value],ids:&[usize],role:&str,prior:&Value,b:&mut Budget<'_>)->Result<(Option<Study>,Value)>{
    let old=prior.pointer("/structure/field/illumination")
        .map(|v|serde_json::from_value::<Study>(v.clone())).transpose()?;
    if old.as_ref().is_some_and(|s|!s.check(role)){return Err("E_INTEGRITY: previous light relationship".into())}
    let mut selected=Vec::new();
    if let Some(old)=&old{
        selected.extend(old.selection.iter().cloned());
    }else{
        for &i in ids.iter().rev(){
            if scene(&rows[i],b)?.is_some(){
                selected.push(crate::operative::field(&rows[i],"sha256")?.to_owned());
                if selected.len()==2{break}
            }
        }
        selected.reverse();
    }
    let mut corpus=Corpus::default();
    let mut controls:[Option<Scene>;2]=[None,None];
    let mut incomplete=0usize;
    for &i in ids{
        let key=crate::operative::field(&rows[i],"sha256")?;
        let Some(view)=scene(&rows[i],b)? else{incomplete+=1;continue};
        if let Some(j)=selected.iter().position(|id|id==key){
            controls[j]=Some(view);
        }else{
            b.charge(8192,0)?;corpus.observe(role,&view);
        }
    }
    if old.is_some()&&(controls.iter().any(Option::is_none)||corpus.works<4){
        return Err("E_EVIDENCE: retain the exact earlier lighting controls and complete fitting views".into())
    }
    let mut report=json!({"decision":"need four distinct fitting views and two complete controls",
        "groups":corpus.works,"incomplete":incomplete,"independentQualification":false});
    if corpus.works<4||controls.iter().any(Option::is_none){return Ok((None,report))}
    let selection:[String;2]=selected.try_into().map_err(|_|"E_INTEGRITY: lighting selection")?;
    let previous=old.as_ref().and_then(|s|s.law.as_ref());
    let mut alternatives=Vec::new();let mut best=None;let mut score=f64::INFINITY;
    for terms in [1,4,6]{
        b.charge(65_536,0)?;
        let Some(candidate)=corpus.fit(terms)else{continue};
        let mut safe=true;let mut worst=0f64;let mut observations=Vec::new();
        for (j,view) in controls.iter().enumerate(){
            let view=view.as_ref().ok_or("E_INTEGRITY: missing light control")?;
            let x=view.features(role);
            let (base,_)=loss(view,|_|None);
            let (fixed,_)=loss(view,|i|Some(corpus.layout[i].map(|c|c/corpus.works as f64)));
            let (before,_)=loss(view,|i|previous.and_then(|law|law.predict(&x[i])));
            let (after,covered)=loss(view,|i|candidate.predict(&x[i]));
            let control=sum(base).min(sum(fixed)).min(sum(before));
            safe&=covered>=8&&sum(after)+1e-6<0.95*control&&
                (0..2).all(|k|after[k]<=base[k].min(before[k])+1e-6);
            worst=worst.max(sum(after)/control.max(1e-12));
            observations.push(json!({"source":selection[j],"supportedCells":covered,"neutral":base,
                "fixedLayout":fixed,"prior":before,"candidate":after}));
        }
        alternatives.push(json!({"terms":terms,"admissible":safe,"observations":observations}));
        if safe&&worst<score{score=worst;best=Some(candidate);}
    }
    report["decision"]=json!(if best.is_some(){"updated"}else if previous.is_some(){"retained"}else{"withheld"});
    let law=best.or_else(||previous.cloned());
    report["terms"]=json!(law.as_ref().map_or(0,|x|x.terms));
    report["alternatives"]=Value::Array(alternatives);
    report["controls"]=json!(selection);
    let study=Study{role:role.to_string(),selection,law};
    if !study.check(role){return Err("E_INTEGRITY: illumination model or selector".into())}
    Ok((Some(study),report))
}

fn sample(grid:&Tint,blocked:&[bool;16],x:usize,y:usize,w:usize,h:usize)->Pair{
    let axis=|index:usize,count:usize|{
        let z=(4.*(index as f64+0.5)/count as f64-0.5).clamp(0.,3.);
        let i=(z as usize).min(2);(i,z-i as f64)
    };
    let (u,a)=axis(x,w);let (v,b)=axis(y,h);let i=v*4+u;
    // Do not bleed an adjacent law into an unobserved or opposed cell.
    // C1 fade from the last supported centre to the excluded boundary.
    let mut fade=1f64;
    for (j,dx,dy) in [(i,a,b),(i+1,1.-a,b),(i+4,a,1.-b),(i+5,1.-a,1.-b)]{
        if blocked[j]{
            let t=(2.*dx.max(dy)-1.).clamp(0.,1.);
            fade=fade.min(t*t*(3.-2.*t));
        }
    }
    std::array::from_fn(|c|fade*((1.-b)*((1.-a)*grid[i][c]+a*grid[i+1][c])+
        b*((1.-a)*grid[i+4][c]+a*grid[i+5][c])))
}

pub(super) fn apply(target:&mut [Rgb],w:usize,h:usize,fields:&[(&str,&Field,f64)],b:&mut Budget<'_>)->Result<()>{
    if !fields.iter().any(|(_,f,_)|f.illumination.as_ref().is_some_and(|s|s.law.is_some())){return Ok(())}
    b.charge(65_536+(target.len()as u64)*256,0)?;
    let mut grid=[[0.;14];16];
    for (i,p) in target.iter().enumerate(){
        if i%1024==0{b.check()?;}
        let c=&mut grid[4*(4*(i/w)/h)+4*(i%w)/w];
        c[0]+=1.;for k in 0..3{c[1+k]+=p[k];}
        c[9]+=luma(*p).powi(2);
    }
    for cell in &mut grid{
        if cell[0]==0.{return Ok(())}
        let n=cell[0];
        for x in cell{*x/=n;}
    }
    let Some(scene)=Scene::from_grid(&grid)else{return Ok(())};
    let mut deltas:Tint=[[0.;2];16];let mut mass=[1.;16];let mut conflict=[false;16];
    for &(role,field,gain) in fields{
        let Some(law)=field.illumination.as_ref().and_then(|s|s.law.as_ref())else{continue};
        for (i,x) in scene.features(role).iter().enumerate(){
            let Some(aim)=law.predict(x)else{continue};
            let d:Pair=std::array::from_fn(|k|gain*(aim[k]-scene.tint[i][k]));
            if d[0]*deltas[i][0]+d[1]*deltas[i][1]< -1./(255.*255.){conflict[i]=true;}
            for k in 0..2{deltas[i][k]+=d[k];}
            mass[i]+=gain;
        }
    }
    for (i,d) in deltas.iter_mut().enumerate(){
        conflict[i]|=mass[i]<=1.;
        *d=if conflict[i]{[0.;2]}else{(*d).map(|v|v/mass[i])};
    }
    for (i,p) in target.iter_mut().enumerate(){
        if i%1024==0{b.check()?;}
        if conflict[4*(4*(i/w)/h)+4*(i%w)/w]{continue}
        *p=shift(*p,sample(&deltas,&conflict,i%w,i/w,w,h));
    }
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::operative::Limits;
    use std::sync::atomic::AtomicBool;

    fn examples()->Vec<Value>{
        // The light changes direction between works; a fixed layout has
        // zero mean tint. Only the relation to light remains reproducible.
        [0.10,-0.10,0.08,-0.08,0.09,-0.09,0.07,-0.07].into_iter().enumerate().map(|(k,scale)|{
            let mut grid:Grid=[[0.;14];16];
            for (i,c) in grid.iter_mut().enumerate(){
                let y=0.5+scale*((i%4)as f64-1.5);
                let rgb=shift([y;3],[0.6*(y-0.5),-0.3*(y-0.5)]);
                c[0]=1.;c[1..4].copy_from_slice(&rgb);c[9]=y*y;
            }
            json!({"sha256":format!("{:064x}",k+1),"cells":grid})
        }).collect()
    }

    #[test]
    fn fixed_comparisons_are_excluded_across_extensions_and_profiles()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000_000,..Limits::default()},&cancel);
        let rows=examples();
        assert!(learn(&rows,&[0,1,2,3,4],"K03",&Value::Null,&mut b)?.0.is_none());
        let (chosen,r)=learn(&rows,&[0,1,2,3,4,5],"K03",&Value::Null,&mut b)?;
        let study=chosen.unwrap();
        assert!(study.law.is_some()&&study.check("K03")&&!study.check("K04"));
        assert_eq!(r["groups"],4);
        assert_eq!(r["controls"],json!([rows[4]["sha256"],rows[5]["sha256"]]));
        let old=json!({"structure":{"field":{"illumination":study}}});
        let (next,n)=learn(&rows,&[0,1,2,3,4,5,6,7],"K03",&old,&mut b)?;
        assert!(next.unwrap().law.is_some());
        assert_eq!(n["groups"],6);
        assert_eq!(r["controls"],n["controls"]);
        assert!(learn(&rows,&[0,1,2,3,5,6,7],"K03",&old,&mut b).is_err());
        assert!(learn(&rows,&[0,1,2,3,4,5,6,7],"K04",&old,&mut b).is_err());
        Ok(())
    }

    #[test]
    fn learned_light_preserves_luma_and_honours_opposition_footprint_and_range()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000_000,..Limits::default()},&cancel);
        let (chosen,_)=learn(&examples(),&[0,1,2,3,4,5],"K03",&Value::Null,&mut b)?;
        let mut f=Field{lift:None,chroma_lift:None,native_contour:None,program:None,illumination:chosen,estimates:vec![None;16]};
        assert!(f.check("K03"));
        let original=(0..256).map(|i|[0.5+0.09*(((i%16)/4)as f64-1.5);3]).collect::<Vec<_>>();
        let mut output=original.clone();
        apply(&mut output,16,16,&[("K03",&f,1.)],&mut b)?;
        assert!(output[0][0]<output[0][2]&&output[15][0]>output[15][2]);
        for (p,q) in original.iter().zip(output){assert!((luma(*p)-luma(q)).abs()<1e-12);}
        let mut reverse=f.clone();
        let other=reverse.illumination.as_mut().unwrap();
        other.role="K04".into();
        let law=other.law.as_mut().unwrap();
        law.terms=1;law.coefficients=[[0.;6];2];
        law.coefficients[0][0]= -0.6;law.coefficients[1][0]=0.3;
        assert!(law.predict(&[2.;6]).is_none());
        reverse.estimates.truncate(4);
        assert!(reverse.check("K04"));
        let mut refused=original.clone();
        apply(&mut refused,16,16,&[("K03",&f,1.),("K04",&reverse,1.)],&mut b)?;
        assert_eq!(refused,original);
        f.local_only();
        apply(&mut refused,16,16,&[("K03",&f,1.)],&mut b)?;
        assert_eq!(refused,original);
        assert!(serde_json::to_value(&f)?.get("illumination").is_none());
        let mut blocked=[false;16];blocked[5]=true;
        for i in 4..8{for j in 4..8{assert_eq!(sample(&[[1.;2];16],&blocked,i,j,16,16),[0.;2]);}}
        for p in [[1.,0.,0.1],[0.1,0.,1.],[0.,0.,0.],[0.4,0.5,0.2],[1.,1.,1.]]{
            let q=shift(p,[2.,-2.]);
            assert!(q.into_iter().all(|v|(0.0..=1.0).contains(&v)));
            assert!((luma(p)-luma(q)).abs()<1e-12);
        }
        Ok(())
    }
}
