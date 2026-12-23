//! Candidate regional reflectance from independently registered linear
//! first-hit radiance, not intrinsic diffuse samples or an authored BRDF.
use super::super::{count,positive,scalar,tuple,Point,View};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
const PI:f64=std::f64::consts::PI;
fn dot(a:Point,z:Point)->f64{(0..3).map(|i|a[i]*z[i]).sum()}
fn difference(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i]-z[i])}
fn cross(a:Point,z:Point)->Point{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn unit(v:Point)->Option<Point>{let n=dot(v,v).sqrt();(n.is_finite()&&n>1e-12).then(||v.map(|x|x/n))}
fn normal(ids:[usize;3],vertices:&[Point])->Option<Point>{
    let a=difference(vertices[ids[1]],vertices[ids[0]]);
    let z=difference(vertices[ids[2]],vertices[ids[0]]);
    unit(cross(a,z))
}
#[derive(Clone,Copy,Debug,PartialEq,Eq,PartialOrd,Ord)]
struct TangentLobe { axis:usize, attenuation:[u32;2] }

pub(super) struct Settings{
    exponents:Vec<u32>,maximum_faces:usize,min_fit:usize,min_check:usize,min_pixels:usize,
    max_fit:f64,max_check:f64,max_uncertainty:f64,radius:f64,rank_margin:f64,peak_min:f64,gap:f64,spectral:bool,oriented:Vec<TangentLobe>,
}
impl Settings{
    pub(super) fn uses_oriented(&self)->bool{!self.oriented.is_empty()}
    pub(super) fn read(scope:&Value)->Result<Self>{
        if scope["schema"]!="asterion.character-controlled-reflectance-policy/1"{return Err("E_SCOPE: native photometric policy".into());}
        let mut exponents=Vec::new();
        for row in scope["exponents"].as_array().filter(|v|(2..=16).contains(&v.len())).ok_or("E_LIMIT: admitted directional material lobes")?{
            let value=u32::try_from(count(row)?)?;
            if !(1..=128).contains(&value)||exponents.last().is_some_and(|last|*last>=value){
                return Err("E_TYPE: ordered distinct directional lobe exponents".into());
            }
            exponents.push(value);
        }
        let mut oriented=Vec::new();
        if let Some(bank)=scope.get("orientedLobeAlternatives"){
            for row in bank.as_array().filter(|v|!v.is_empty()&&v.len()<=12).ok_or("E_LIMIT: signed oriented reflectance alternatives")?{
                let pair=row["attenuation"].as_array().filter(|v|v.len()==2).ok_or("E_SCOPE: two signed tangent attenuation coefficients")?;
                let lobe=TangentLobe{axis:count(&row["worldAxis"])?,attenuation:[u32::try_from(count(&pair[0])?)?,u32::try_from(count(&pair[1])?)?]};
                if lobe.axis>2||lobe.attenuation[0]==lobe.attenuation[1]||lobe.attenuation.iter().any(|x|*x>128)
                    ||oriented.contains(&lobe){
                    return Err("E_SCOPE: unique oriented reflectance alternatives with unequal bounded tangent attenuation".into());
                }
                oriented.push(lobe);
            }
        }
        let s=Self{exponents,maximum_faces:count(&scope["maximumRegionFaces"])?,min_fit:count(&scope["minimumFitViews"])?,
            min_check:count(&scope["minimumHeldoutViews"])?,min_pixels:count(&scope["minimumPixelsPerFacePerView"])?,
            max_fit:positive(&scope["maximumFitChannelError"])?,max_check:positive(&scope["maximumHeldoutChannelError"])?,
            max_uncertainty:positive(&scope["maximumCalibratedChannelUncertainty"])?,radius:positive(&scope["maximumCameraCenterResidualMetres"])?,
            rank_margin:positive(&scope["minimumRelativeDesignRank"])?,peak_min:positive(&scope["minimumSupportedSpecularStrength"])?,
            gap:positive(&scope["minimumFitRmsSeparation"])?,
            spectral:match scope.get("allowCalibratedSpectralLobe"){
                None=>false,Some(value)=>value.as_bool().ok_or("E_TYPE: signed calibrated spectral lobe authority")?,
            },oriented};
        if s.maximum_faces<2||s.min_fit<3||s.min_check==0||s.min_pixels<3||s.max_fit>1.||s.max_check>1.
            ||s.max_uncertainty>=s.max_fit.min(s.max_check)||s.rank_margin>=1.||s.peak_min>=1.||s.gap>=1.{
            return Err("E_TYPE: bounded evidence and identifiability policy".into());
        }
        Ok(s)
    }
}
pub(super) struct Capture<'a>{
    root:&'a str,work:&'a str,original:&'a str,calibration:&'a str,photometry:&'a str,lineage:Vec<&'a str>,
    heldout:bool,center:Point,center_error:f64,light:Point,intensity:f64,uncertainty:f64,
}
impl<'a> Capture<'a>{
    pub(super) fn read(settings:&Settings,record:&'a Value,source:&'a Value,view:&View<'a>,original:&'a str)->Result<Self>{
        let digest=|value:&'a Value|super::digest_pin(value);
        if record["colorSpace"]!="linear-srgb"||record["radianceConvention"]!="incident-normalized-neutral-controlled-light/1"
            ||record["uncertaintyConvention"]!="joint-radiometric-angular-registration/1"
            ||record["illuminationVisibilityConvention"]!="measured-unoccluded-neutral-control/1"{
            return Err("E_EVIDENCE: exact calibrated first-hit radiance and total uncertainty convention".into());
        }
        let center=tuple::<3>(&record["cameraCenterMetres"])?;
        let axis=view.matrix.map(|r|[r[0],r[1],r[2]]);
        let mut a=[[0.;3];3];let mut rhs=[0.;3];
        for i in 0..3{
            let scale=dot(axis[i],axis[i]).sqrt();
            if !scale.is_finite()||scale<=0.{return Err("E_EVIDENCE: actual nondegenerate photometric camera".into());}
            a[i]=axis[i].map(|v|v/scale);rhs[i]=-view.matrix[i][3]/scale;
        }
        let inverse_rows=[cross(a[1],a[2]),cross(a[2],a[0]),cross(a[0],a[1])];
        let determinant=dot(a[0],inverse_rows[0]);
        if !determinant.is_finite()||determinant.abs()<1e-10{
            return Err("E_EVIDENCE: independently located perspective camera center is rank-degenerate".into());
        }
        let solved=std::array::from_fn(|k|(0..3).map(|i|rhs[i]*inverse_rows[i][k]).sum::<f64>()/determinant);
        let disagreement=difference(center,solved);
        let center_error=dot(disagreement,disagreement).sqrt()
            +(1.+rhs.iter().map(|x|x.abs()).sum::<f64>())*256.*f64::EPSILON/determinant.abs();
        if !center_error.is_finite()||center_error>settings.radius{
            return Err("E_EVIDENCE: photometric camera center disagrees with actual perspective projection".into());
        }
        let direction=tuple::<3>(&record["directionToNeutralIlluminant"])?;
        if (dot(direction,direction)-1.).abs()>1e-9{return Err("E_EVIDENCE: calibrated unit direction to illuminant".into());}
        let light=unit(direction).ok_or("E_EVIDENCE: finite calibrated illuminant direction")?;
        let intensity=positive(&record["incidentRadianceScale"])?;
        let uncertainty=scalar(&record["calibratedChannelUncertainty"])?;
        if intensity>1.||!(0. ..=settings.max_uncertainty).contains(&uncertainty){
            return Err("E_EVIDENCE: admitted normalized radiometry and propagated uncertainty".into());
        }
        let lineage=source["captureLineage"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: photometric capture lineage")?.iter()
            .map(|v|v.as_str().filter(|s|!s.is_empty()).ok_or("E_EVIDENCE: exact photometric lineage pin")).collect::<std::result::Result<Vec<_>,_>>()?;
        Ok(Self{root:view.source,work:source["sourceWork"].as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: material source work")?,
            original,calibration:digest(&record["calibrationSha256"])?,photometry:digest(&record["photometrySha256"])?,
            lineage,heldout:view.heldout,center,center_error,light,intensity,uncertainty})
    }
}
#[derive(Clone,Copy)]
pub(super) struct Sample{diffuse:f64,cos_half:f64,light_cosine:f64,view_cosine:f64,rgb:Point,coverage:u8,error:f64,tangent_squared:[Option<[f64;2]>;3]}
impl Sample{
    pub(super) fn at(capture:&Capture<'_>,vertices:&[Point],ids:[usize;3],weight:Point,localization:f64,rgb:Point,coverage:u8,oriented:bool)
        ->Option<(Self,crate::native_geometry::Ray)>{
        let normal=normal(ids,vertices)?;
        let location=std::array::from_fn(|k|(0..3).map(|i|vertices[ids[i]][k]*weight[i]).sum());
        let delta=difference(capture.center,location);let view=unit(delta)?;
        let span=[difference(vertices[ids[1]],vertices[ids[0]]),difference(vertices[ids[2]],vertices[ids[0]])].into_iter()
            .map(|v|dot(v,v).sqrt()).fold(0.,f64::max);
        let distance=dot(delta,delta).sqrt();let displacement=span*localization+capture.center_error;
        // The fit uses the evidence's registered point and accounts for its
        // certified barycentric spread. It never credits a silhouette edge.
        if !displacement.is_finite()||displacement>=distance*0.25{return None;}
        let ray_error=2.*displacement/(distance-displacement);
        let h:Point=std::array::from_fn(|k|capture.light[k]+view[k]);
        let hlen=dot(h,h).sqrt();
        let half=unit(h)?;
        let view_cosine=dot(normal,view);let light_cosine=dot(normal,capture.light);
        if hlen<=ray_error||view_cosine<=ray_error{return None;}
        let diffuse=capture.intensity*light_cosine;
        if diffuse<=1e-6{return None;}
        let cosine=dot(normal,half).clamp(0.,1.);
        let error=4.*ray_error/(hlen-ray_error)+128.*f64::EPSILON;
        let tangent_squared=if oriented{std::array::from_fn(|axis|{
            let reference=std::array::from_fn(|k|f64::from(u8::from(k==axis)));
            let tangent=difference(reference,normal.map(|x|x*normal[axis]));
            if dot(tangent,tangent)<0.0625{return None;}
            let tangent=unit(tangent)?;
            let binormal=cross(normal,tangent);
            Some([dot(half,tangent).powi(2).min(1.),dot(half,binormal).powi(2).min(1.)])
        })}else{[None;3]};
        error.is_finite().then_some((Self{diffuse,cos_half:cosine,light_cosine,view_cosine,rgb,coverage,error,tangent_squared},
            crate::native_geometry::Ray{origin:location,direction:capture.light}))
    }
    fn basis(self,exponent:u32,oriented:Option<TangentLobe>)->Option<(f64,f64)>{
        let attenuation=if let Some(lobe)=oriented{
            let [u,v]=self.tangent_squared[lobe.axis]?;
            libm::exp(-(f64::from(lobe.attenuation[0])*u+f64::from(lobe.attenuation[1])*v))
        }else{1.};
        Some((self.diffuse/PI,self.diffuse*f64::from(exponent+2)/(2.*PI)*self.cos_half.powi(exponent as i32)*attenuation))
    }
}
struct Row{capture:usize,samples:Vec<Sample>}
pub(super) struct Collector<'a>{settings:Settings,captures:Vec<Capture<'a>>,rows:Vec<Vec<Row>>}
impl<'a> Collector<'a>{
    pub(super) fn new(settings:Settings,count:usize,b:&mut Budget)->Result<Self>{
        b.reserve(u64::try_from(count)?.checked_mul(96).ok_or("E_LIMIT: retained regional material incidence")?)?;
        Ok(Self{settings,captures:Vec::new(),rows:(0..count).map(|_|Vec::new()).collect()})
    }
    pub(super) fn settings(&self)->&Settings{&self.settings}
    pub(super) fn retain(&mut self,capture:Capture<'a>,measured:BTreeMap<usize,Vec<Sample>>,b:&mut Budget,c:&AtomicBool)->Result<u64>{
        if self.captures.iter().any(|v|v.calibration!=capture.calibration||v.photometry==capture.photometry){
            return Err("E_EVIDENCE: incompatible radiometry or repeated photometric capture calibration record".into());
        }
        let amount=u64::try_from(capture.lineage.len())?.checked_mul(64).and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: regional material capture")?;
        b.reserve(amount)?;
        let mut retained=amount;let index=self.captures.len();self.captures.push(capture);
        for (face,samples) in measured{
            b.charge(u64::try_from(samples.len())?,c)?;
            if samples.len()<self.settings.min_pixels||samples.iter().fold(0,|x,s|x|s.coverage)!=0b111{continue;}
            let amount=u64::try_from(samples.capacity())?.checked_mul(192).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: retained actual regional samples")?;
            b.reserve(amount)?;retained=retained.checked_add(amount).ok_or("E_LIMIT: material retained samples")?;
            self.rows[face].push(Row{capture:index,samples});
        }
        Ok(retained)
    }
    fn independent<'r>(&self,rows:&[&'r Row],b:&mut Budget,c:&AtomicBool)->Result<Vec<&'r Row>>{
        let mut roots=BTreeSet::new();let mut works=BTreeSet::new();let mut lineage=BTreeSet::new();let mut result=Vec::new();
        for &row in rows{
            let cap=&self.captures[row.capture];
            b.charge(32+u64::try_from(cap.lineage.len())?*8,c)?;
            if roots.contains(cap.root)||works.contains(cap.work)||lineage.contains(cap.original)
                ||cap.lineage.iter().any(|v|lineage.contains(v)){continue;}
            roots.insert(cap.root);works.insert(cap.work);lineage.insert(cap.original);lineage.extend(cap.lineage.iter().copied());result.push(row);
        }
        Ok(result)
    }
    fn disjoint(&self,fit:&[&Row],verify:&[&Row],b:&mut Budget,c:&AtomicBool)->Result<bool>{
        for a in fit{for z in verify{
            let f=&self.captures[a.capture];let h=&self.captures[z.capture];
            b.charge(64+u64::try_from(f.lineage.len())?.checked_mul(u64::try_from(h.lineage.len())?+2).ok_or("E_LIMIT: independent capture comparison")?,c)?;
            if f.root==h.root||f.work==h.work||f.original==h.original||f.lineage.contains(&h.original)||h.lineage.contains(&f.original)
                ||f.lineage.iter().any(|v|h.lineage.contains(v)){return Ok(false);}
        }}
        Ok(true)
    }
    fn errors(&self,faces:&[Face<'_>],material:&Material,heldout:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<(f64,f64,f64)>>{
        let mut max=0f64;let mut measurement_margin=0f64;let mut square=0f64;let mut n=0usize;
        for (face,diffuse) in faces.iter().zip(&material.diffuse){
            let rows=if heldout{&face.check}else{&face.fit_all};
            for row in rows{for &pixel in &row.samples{
                b.charge(if material.oriented.is_some(){208}else{80},c)?;
                let Some((d,s))=pixel.basis(material.exponent,material.oriented)else{return Ok(None);};
                let capture=&self.captures[row.capture];
                let angular=material.oriented.map_or(0,|lobe|2*(lobe.attenuation[0]+lobe.attenuation[1]));
                let drift=pixel.error*pixel.diffuse*f64::from((material.exponent+angular)*(material.exponent+2))/(2.*PI);
                for k in 0..3{
                    let predicted=d*diffuse[k]+s*material.specular[k];
                    let nominal=(predicted-pixel.rgb[k]).abs();
                    if !predicted.is_finite()||!(0. ..=1.).contains(&predicted)||!drift.is_finite(){return Ok(None);}
                    let uncertainty=capture.uncertainty+drift*material.specular[k]+128.*f64::EPSILON;
                    square+=nominal*nominal;measurement_margin=measurement_margin.max(uncertainty);max=max.max(nominal+uncertainty);n+=1;
                }
            }}
        }
        let rms=(square/n as f64).sqrt();Ok((n>0&&rms.is_finite()).then_some((max,rms,measurement_margin)))
    }
    pub(super) fn finish(&self,semantic:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let mut results=Vec::new();
        for region in semantic["regions"].as_array().into_iter().flatten(){
            b.charge(1,c)?;let ids=region["faces"].as_array().ok_or("E_INVARIANT: actual observed feature region")?;
            if !(2..=self.settings.maximum_faces).contains(&ids.len()){continue;}
            let result=b.with_live_scope(|b|self.region(region,ids,b,c))?;
            let bytes=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(bytes.checked_add(128).ok_or("E_LIMIT: retained photometric region proposal")?)?;results.push(result);
        }
        let supported=results.iter().filter(|r|r["state"]=="independently-tested-material-candidate").count();
        Ok(json!({"schema":"asterion.character-regional-reflectance/1","regions":results,"supportedRegions":supported,
            "state":if supported>0{"partially-identified-appearance"}else{"unresolved"},
            "calibrationSha256":self.captures.first().map(|capture|capture.calibration),
            "modelScope":"Lambert diffuse per face and a distinguishable calibrated isotropic or explicitly admitted oriented directional lobe under controlled unshadowed captures; each nominal first-hit point separately ray-checked for self-shadow; no transmission, multilayer composition, global energy proof, or unobserved surface claim",
            "canonicalMutation":false}))
    }
    fn region(&self,region:&Value,ids:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let unresolved=|state:&str|json!({"state":state,"feature":region["feature"],"regionSeedFace":region["regionSeedFace"],"faces":ids,"material":null});
        let mut faces=Vec::new();
        for id in ids{
            let id=count(id)?;let rows=self.rows.get(id).ok_or("E_INVARIANT: actual reflectance face incidence")?;
            b.reserve(rows.iter().try_fold(512u64,|sum,row|sum.checked_add(256+64*self.captures[row.capture].lineage.len()as u64))
                .ok_or("E_LIMIT: independently identified face capture workspace")?)?;
            let (check,fit_all):(Vec<_>,Vec<_>)=rows.iter().partition(|row|self.captures[row.capture].heldout);
            let fit=self.independent(&fit_all,b,c)?;
            if fit.len()<self.settings.min_fit||self.independent(&check,b,c)?.len()<self.settings.min_check
                ||!self.disjoint(&fit_all,&check,b,c)?{
                return Ok(unresolved("unresolved-insufficient-independent-angle-and-visible-face-support"));
            }
            faces.push(Face{fit,fit_all,check});
        }
        let mut proposed=[Vec::<LobeScore>::new(),Vec::new()];
        let mut oriented_proposed=Vec::<LobeScore>::new();
        let spectra=if self.settings.spectral{2}else{1};
        let groups=self.settings.exponents.len().checked_mul(spectra)
            .ok_or("E_LIMIT: calibrated reflectance candidate groups")?;
        let alternatives=groups.checked_mul(self.settings.oriented.len()+1)
            .ok_or("E_LIMIT: calibrated reflectance candidate count")?;
        b.reserve(u64::try_from(alternatives)?.checked_mul(u64::try_from(2*std::mem::size_of::<LobeScore>())?)
            .and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: retained reflectance score banks")?)?;
        for bank in proposed.iter_mut().take(spectra){bank.try_reserve_exact(self.settings.exponents.len())?;}
        oriented_proposed.try_reserve_exact(alternatives-groups)?;
        let scratch=u64::try_from(faces.len())?.checked_mul(128).and_then(|n|n.checked_add(1024))
            .ok_or("E_LIMIT: one actual regional lobe fit")?;
        for &exponent in &self.settings.exponents{
            for spectral in [false,true].into_iter().take(spectra){
                for oriented in std::iter::once(None).chain(self.settings.oriented.iter().copied().map(Some)){
                    let scored=b.with_live_scope(|b|->Result<Option<LobeScore>>{
                        b.reserve(scratch)?;
                        let Some(material)=estimate(exponent,oriented,&faces,self.settings.rank_margin,spectral,b,c)?else{return Ok(None);};
                        Ok(self.errors(&faces,&material,false,b,c)?.map(|(error,rms,uncertainty)|LobeScore{
                            rms,error,uncertainty,exponent,oriented,spectral,
                            strength:material.specular.into_iter().fold(0.,f64::max),
                        }))
                    })?;
                    if let Some(score)=scored{
                        if oriented.is_some(){oriented_proposed.push(score);}
                        else{proposed[usize::from(spectral)].push(score);}
                    }
                }
            }
        }
        b.charge(u64::try_from(alternatives)?.checked_mul(u64::from(usize::BITS-alternatives.leading_zeros())+1)
            .ok_or("E_LIMIT: sorting calibrated reflectance alternatives")?,c)?;
        // At equal RMS retain the old signed candidate enumeration order.
        // Compact score vectors still carry the complete competing bank.
        oriented_proposed.sort_by(|a,z|a.rms.total_cmp(&z.rms));
        for bank in &mut proposed{bank.sort_by(|a,z|a.rms.total_cmp(&z.rms));}
        let neutral=proposed[0].first();
        let spectral=proposed[1].first();
        let spectral_wins=neutral.zip(spectral).is_some_and(|(neutral,spectral)|
            neutral.rms-spectral.rms>=self.settings.gap+neutral.uncertainty+spectral.uncertainty);
        let best_isotropic=neutral.into_iter().chain(spectral).min_by(|a,z|a.rms.total_cmp(&z.rms));
        let oriented_choice=oriented_proposed.first().and_then(|best|{
            if !best.spectral{return Some(best);}
            match oriented_proposed.iter().find(|r|!r.spectral&&r.oriented==best.oriented&&r.exponent==best.exponent){
                Some(simple) if simple.rms-best.rms<self.settings.gap+simple.uncertainty+best.uncertainty=>Some(simple),
                Some(_)=>Some(best),
                None=>oriented_proposed.iter().find(|r|!r.spectral)
            }
        });
        let oriented_wins=best_isotropic.zip(oriented_choice).is_some_and(|(iso,ori)|
            iso.rms-ori.rms>=self.settings.gap+iso.uncertainty+ori.uncertainty);
        let (selected,rival)=if oriented_wins{
            let selected=oriented_choice.ok_or("E_INVARIANT: selected oriented reflectance")?;
            let competing=oriented_proposed.iter().find(|r|r.oriented!=selected.oriented||r.exponent!=selected.exponent);
            (selected,best_isotropic.into_iter().chain(competing).min_by(|a,z|a.rms.total_cmp(&z.rms)))
        }else{
            let Some(selected)=(if spectral_wins{spectral}else{neutral})else{return Ok(unresolved("unresolved-rank-or-physical-domain"));};
            let rival=if spectral_wins{
                neutral.into_iter().chain(proposed[1].get(1)).min_by(|a,z|a.rms.total_cmp(&z.rms))
            }else{proposed[0].get(1)};
            (selected,rival)
        };
        let Some(rival)=rival else{return Ok(unresolved("unresolved-no-observed-alternative-comparison"));};
        let LobeScore{rms,error:fit_error,uncertainty,exponent,oriented,spectral:use_spectral,strength}=*selected;
        if strength<self.settings.peak_min||rival.rms-rms<self.settings.gap+uncertainty+rival.uncertainty
            ||fit_error>self.settings.max_fit{return Ok(unresolved("unresolved-no-distinguishable-fitted-material-lobe"));}
        let material=b.with_live_scope(|b|->Result<Material>{
            b.reserve(scratch)?;
            // Reconstruct only the winning coefficient field from exactly the
            // same retained fit rays. No original decoding or held-out fit.
            estimate(exponent,oriented,&faces,self.settings.rank_margin,use_spectral,b,c)?
                .ok_or_else(||"E_INVARIANT: calibrated reflectance winner no longer materializes".into())
        })?;
        b.reserve(u64::try_from(material.diffuse.capacity())?.checked_mul(u64::try_from(std::mem::size_of::<Point>())?)
            .and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: selected material coefficient field")?)?;
        if material.specular.into_iter().fold(0.,f64::max).to_bits()!=strength.to_bits(){
            return Err("E_INVARIANT: materialized reflectance winner changed its exact fit strength".into());
        }
        let Some((heldout,_,_))=self.errors(&faces,&material,true,b,c)?else{return Ok(unresolved("unresolved-invalid-heldout-prediction"));};
        if heldout>self.settings.max_check{return Ok(unresolved("unresolved-independent-photometry-conflict"));}
        let mut source=Vec::new();
        for (i,face) in faces.iter().enumerate(){
            // The operative candidate retains its acquired angular support.
            // Separate fit/check extrema expose where the equation is an
            // interpolating hypothesis, not a directly observed new view.
            let extent=|rows:&[&Row],b:&mut Budget|->Result<Value>{
                let mut low=[f64::INFINITY;6];let mut high=[f64::NEG_INFINITY;6];
                for row in rows{
                    for pixel in &row.samples{
                        b.charge(16,c)?;
                        let values=[pixel.cos_half,pixel.light_cosine,pixel.view_cosine,self.captures[row.capture].intensity];
                        for k in 0..4{low[k]=low[k].min(values[k]);high[k]=high[k].max(values[k]);}
                        if let Some(lobe)=material.oriented{
                            let squared=pixel.tangent_squared[lobe.axis].ok_or("E_INVARIANT: retained fitted tangent angles")?;
                            for k in 0..2{low[k+4]=low[k+4].min(squared[k]);high[k+4]=high[k+4].max(squared[k]);}
                        }
                    }
                }
                let mut result=json!({"halfCosine":[low[0],high[0]],"lightCosine":[low[1],high[1]],"viewCosine":[low[2],high[2]],
                    "incidentRadianceScale":[low[3],high[3]]});
                if material.oriented.is_some(){
                    result["tangentSquared"] = json!([[low[4],high[4]],[low[5],high[5]]]);
                }
                Ok(result)
            };
            let fit_envelope=extent(&face.fit,b)?;let check_envelope=extent(&face.check,b)?;
            source.push(json!({"face":ids[i],"linearDiffuseAlbedo":material.diffuse[i],"fitAngularEnvelope":fit_envelope,
                "independentCheckAngularEnvelope":check_envelope,
                "fitCaptures":face.fit.iter().map(|r|&self.captures[r.capture]).map(|cap|json!({"root":cap.root,"originalSha256":cap.original,"photometrySha256":cap.photometry})).collect::<Vec<_>>(),
                "heldoutCaptures":face.check.iter().map(|r|&self.captures[r.capture]).map(|cap|json!({"root":cap.root,"originalSha256":cap.original,"photometrySha256":cap.photometry})).collect::<Vec<_>>()}));
        }
        let mut result=json!({"state":"independently-tested-material-candidate","feature":region["feature"],"regionSeedFace":region["regionSeedFace"],"faces":ids,
            "fitWorstChannelWithUncertainty":fit_error,"heldoutWorstChannelWithUncertainty":heldout,
            "material":{"directionalLobeExponent":material.exponent,
                "specularModel":if use_spectral{"spectrally-varying-controlled-lobe"}else{"neutral-controlled-lobe"},
                "neutralSpecularStrength":(!use_spectral).then_some(material.specular[0]),
                "spectralSpecularStrength":use_spectral.then_some(material.specular),"diffuseFaces":source},
            "rankAndAlternativeEvidence":{"fitRms":rms,"nextFitRms":rival.rms,"bestNeutralFitRms":neutral.map(|row|row.rms),
                "fitWorstObservedUncertainty":uncertainty,"identifiedOnlyAmongAdmittedLobes":true}});
        if let Some(lobe)=material.oriented{
            result["material"]["orientationModel"]=json!({"schema":"asterion.character-oriented-controlled-lobe/1",
                "worldAxis":lobe.axis,"attenuation":lobe.attenuation});
            result["rankAndAlternativeEvidence"]["bestIsotropicFitRms"]=json!(best_isotropic.map(|r|r.rms));
        }
        Ok(result)
    }
}
struct Face<'a>{fit:Vec<&'a Row>,fit_all:Vec<&'a Row>,check:Vec<&'a Row>}
#[derive(Clone,Copy)]
struct LobeScore{rms:f64,error:f64,uncertainty:f64,exponent:u32,oriented:Option<TangentLobe>,spectral:bool,strength:f64}
struct Material{exponent:u32,oriented:Option<TangentLobe>,specular:Point,diffuse:Vec<Point>}
fn estimate(exponent:u32,oriented:Option<TangentLobe>,faces:&[Face<'_>],rank:f64,spectral:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Material>>{
    // Eliminate each face's three diffuse unknowns. The Schur complement
    // of the joint least-squares normal matrix identifies the one shared
    // neutral lobe independently of scene color and face incidence.
    let mut normal=0.;let mut rhs=[0.;3];let mut full=0.;let mut fields=Vec::new();
    for face in faces{
        let(mut dd,mut ds,mut ss)=(0.,0.,0.);
        let(mut dy,mut sy)=([0.;3],[0.;3]);
        for row in &face.fit{for &pixel in &row.samples{
            b.charge(if oriented.is_some(){192}else{64},c)?;
            let Some((d,s))=pixel.basis(exponent,oriented)else{return Ok(None);};let w=1./row.samples.len()as f64;
            dd+=w*d*d;ds+=w*d*s;ss+=w*s*s;
            for k in 0..3{dy[k]+=w*d*pixel.rgb[k];sy[k]+=w*s*pixel.rgb[k];}
        }}
        if !dd.is_finite()||dd<=1e-14{return Ok(None);}
        let residual=ss-ds*ds/dd;if !residual.is_finite()||residual<=ss*rank{return Ok(None);}
        full+=ss;normal+=residual;
        for k in 0..3{rhs[k]+=sy[k]-ds*dy[k]/dd;}
        fields.push((dd,ds,dy));
    }
    if !normal.is_finite()||normal<=full*rank{return Ok(None);}
    let specular=if spectral{rhs.map(|channel|channel/normal)}else{[rhs.into_iter().sum::<f64>()/(3.*normal);3]};
    if specular.iter().any(|v|!v.is_finite()||!(0. ..1.).contains(v)){return Ok(None);}
    let diffuse=fields.iter().map(|(dd,ds,dy)|std::array::from_fn::<_,3,_>(|k|(dy[k]-specular[k]*ds)/dd)).collect::<Vec<_>>();
    if diffuse.iter().any(|row|row.iter().zip(specular).any(|(&v,lobe)|!v.is_finite()||v<0.||v+lobe>1.)){return Ok(None);}
    Ok(Some(Material{exponent,oriented,specular,diffuse}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn field(c:&AtomicBool,b:&mut Budget,bad_heldout:bool,unseen_face:bool,spectral:Option<Point>,oriented:bool)->Value{
        let mut policy=json!({"schema":"asterion.character-controlled-reflectance-policy/1","exponents":[1,6,16],
            "maximumRegionFaces":4,"minimumFitViews":3,"minimumHeldoutViews":1,"minimumPixelsPerFacePerView":3,
            "maximumFitChannelError":0.001,"maximumHeldoutChannelError":0.002,
            "maximumCalibratedChannelUncertainty":0.00005,"maximumCameraCenterResidualMetres":0.0001,
            "minimumRelativeDesignRank":0.000001,"minimumSupportedSpecularStrength":0.01,"minimumFitRmsSeparation":0.0001,
            "allowCalibratedSpectralLobe":spectral.is_some()});
        if oriented{
            policy["orientedLobeAlternatives"]=json!([{"worldAxis":0,"attenuation":[0,11]},
                {"worldAxis":0,"attenuation":[11,0]},{"worldAxis":0,"attenuation":[0,2]}]);
        }
        let mut field=Collector::new(Settings::read(&policy).unwrap(),2,b).unwrap();
        let names=["fit-near","fit-mid","fit-wide","fit-grazing","heldout-new"];
        let cosines=[0.99,0.84,0.69,0.43,0.92];
        for i in 0..5{
            let capture=Capture{root:names[i],work:names[i],lineage:vec![names[i]],original:names[i],photometry:names[i],
                calibration:"fixture-calibration",heldout:i==4,center:[0.;3],center_error:0.,light:[0.,0.,1.],intensity:1.,uncertainty:0.00001};
            let mut rows=BTreeMap::new();
            for face in 0..2{
                if unseen_face&&i==4&&face==1{continue;}
                let mut samples=Vec::new();
                for coverage in [1,2,4]{
                    let mut sample=Sample{diffuse:0.7,cos_half:cosines[i],light_cosine:0.7,view_cosine:0.75,rgb:[0.;3],coverage,error:0.,tangent_squared:[None;3]};
                    let intrinsic=if face==0{[0.3,0.5,0.7]}else{[0.4,0.1,0.2]};
                    let independently_illuminated=cosines[i]*cosines[i]*cosines[i];
                    let strength=spectral.unwrap_or([0.08;3]);
                    let azimuth=if oriented{
                        let span=1.-cosines[i]*cosines[i];
                        let fraction=[0.55,0.91,0.12,0.78,0.35][i];
                        sample.tangent_squared[0]=Some([span*(1.-fraction),span*fraction]);
                        (-11.*span*fraction).exp()
                    }else{1.};
                    sample.rgb=std::array::from_fn(|k|0.7*(intrinsic[k]+4.*strength[k]*independently_illuminated*independently_illuminated*azimuth)/std::f64::consts::PI);
                    if bad_heldout&&i==4&&face==0{sample.rgb[0]+=0.025;}
                    samples.push(sample);
                }
                rows.insert(face,samples);
            }
            field.retain(capture,rows,b,c).unwrap();
        }
        field.finish(&json!({"regions":[{"regionSeedFace":0,"feature":"coat-cuff","faces":[0,1]}]}),b,c).unwrap()
    }
    #[test]
    fn independently_revealed_region_distinguishes_material_and_keeps_each_face_pigment(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let answer=field(&c,&mut b,false,false,None,false);let region=&answer["regions"][0];
        assert_eq!(region["state"],"independently-tested-material-candidate");
        let material=&region["material"];
        assert_eq!(material["directionalLobeExponent"],6);
        assert!((material["neutralSpecularStrength"].as_f64().unwrap()-0.08).abs()<1e-9);
        assert!((material["diffuseFaces"][1]["linearDiffuseAlbedo"][1].as_f64().unwrap()-0.1).abs()<1e-9);
        assert_eq!(material["diffuseFaces"][0]["heldoutCaptures"][0]["root"],"heldout-new");
    }
    #[test]
    fn independently_measured_colored_lobe_must_beat_a_neutral_alternative_and_pass_original_holdout(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<25);
        let truth=[0.018,0.08,0.14];
        let result=field(&c,&mut b,false,false,Some(truth),false);
        let region=&result["regions"][0];
        assert_eq!(region["state"],"independently-tested-material-candidate");
        assert_eq!(region["material"]["directionalLobeExponent"],6);
        assert_eq!(region["material"]["specularModel"],"spectrally-varying-controlled-lobe");
        assert!(region["material"]["neutralSpecularStrength"].is_null());
        for (actual,expected) in region["material"]["spectralSpecularStrength"].as_array().unwrap().iter().zip(truth){
            assert!((actual.as_f64().unwrap()-expected).abs()<1e-9);
        }
        let neutral=field(&c,&mut b,false,false,Some([0.08;3]),false);
        assert_eq!(neutral["regions"][0]["material"]["specularModel"],"neutral-controlled-lobe");
        assert_eq!(field(&c,&mut b,true,false,Some(truth),false)["regions"][0]["state"],"unresolved-independent-photometry-conflict");
    }

    #[test]
    fn failure_or_unseen_facet_rejects_the_whole_joint_material_region(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        assert_eq!(field(&c,&mut b,true,false,None,false)["regions"][0]["state"],"unresolved-independent-photometry-conflict");
        assert_eq!(field(&c,&mut b,false,true,None,false)["regions"][0]["state"],"unresolved-insufficient-independent-angle-and-visible-face-support");
    }
    #[test]
    fn asymmetric_azimuth_must_beat_both_isotropic_and_rotated_material_hypotheses(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<26);
        let result=field(&c,&mut b,false,false,None,true);
        let region=&result["regions"][0];
        assert_eq!(region["state"],"independently-tested-material-candidate");
        assert_eq!(region["material"]["directionalLobeExponent"],6);
        assert_eq!(region["material"]["orientationModel"]["attenuation"],json!([0,11]));
        assert!(region["material"]["diffuseFaces"][0]["fitAngularEnvelope"]["tangentSquared"].is_array());
        assert_eq!(field(&c,&mut b,true,false,None,true)["regions"][0]["state"],"unresolved-independent-photometry-conflict");
    }

}
