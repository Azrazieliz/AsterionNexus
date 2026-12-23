//! Broadband specular identification against source-separated original IRs.
//! The measured direct waveform is retained as the excitation of each receiver
//! capture; the inverse learns material filtering, not the excitation shape.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::f64::consts::PI;
use std::sync::atomic::AtomicBool;

type Event=(usize,usize,f64,f64);
fn rows(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: broadband reflection row".into())}
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: bounded measured reflection count")?)?)}
fn finite(v:&Value)->Result<f64>{v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_TYPE: finite measured reflection PCM".into())}
fn extent(n:usize,m:usize)->Result<usize>{n.checked_mul(m).ok_or_else(||"E_LIMIT: broadband acoustic inverse extent".into())}
fn amount(n:usize,m:usize)->Result<u64>{Ok(u64::try_from(extent(n,m)?)?)}
fn width(radius:usize)->Result<usize>{extent(radius,2)?.checked_add(1).ok_or_else(||"E_LIMIT: acoustic inverse window".into())}

struct Design {
    support:usize, degree:usize, radius:usize, cap:usize,
    basis:Vec<f64>, shift:Vec<f64>, dry:Vec<f64>, shifted:Vec<f64>, mix:Vec<f64>,
    matrix:Vec<f64>, rhs:Vec<f64>,
}
impl Design {
    fn new(support:usize,degree:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let cap=degree+1;
        let radius=extent(support,2)?.checked_add(degree).ok_or("E_LIMIT: broadband reflection window support")?;
        let source_width=width(support)?;
        let bw=width(degree)?;
        let basis_count=extent(bw,cap)?;
        let mix_count=extent(width(radius)?,cap)?;
        let matrix_count=extent(cap,cap)?;
        let bytes=[basis_count,source_width,source_width,width(extent(support,2)?)?,mix_count,matrix_count,cap]
            .iter().try_fold(0u64,|sum,&n|->Result<u64>{sum.checked_add(amount(n,8)?).ok_or_else(||"E_LIMIT: broadband reflection fitting memory".into())})?;
        b.reserve(bytes)?;
        let scratch=amount(bw,16)?;
        b.reserve(scratch)?;
        let mut basis=vec![0.;basis_count];
        let mut x=vec![0.;bw];let mut y=vec![0.;bw];
        for (k,v) in basis.chunks_exact_mut(bw).enumerate(){
            crate::owned_signal::room_spectral::primary_basis(degree,k,&mut x,&mut y,b,c)?;
            v.copy_from_slice(&x);
        }
        drop((x,y));
        b.release(scratch);
        Ok(Self{support,degree,radius,cap,basis,shift:vec![0.;source_width],dry:vec![0.;source_width],
            shifted:vec![0.;width(extent(support,2)?)?],mix:vec![0.;mix_count],matrix:vec![0.;matrix_count],rhs:vec![0.;cap]})
    }
    fn prepare<'a>(&mut self,signal:&'a[Value],direct:Event,echo:Event,latency:usize, minimum:f64,b:&mut Budget,c:&AtomicBool)
        ->Result<Option<&'a[Value]>> {
        let d=direct.2+latency as f64;
        let r=echo.2+latency as f64;
        if d<self.support as f64||d+self.support as f64>=signal.len() as f64||
            r<self.radius as f64||r+self.radius as f64>=signal.len() as f64{return Ok(None);}
        let(dc,rc)=(d.floor() as usize,r.floor() as usize);
        let phase=(r-rc as f64)-(d-dc as f64);
        let physical_gain=echo.3/direct.3;
        let mut peak=0f64;
        for (i,v) in self.dry.iter_mut().enumerate(){
            b.charge(5,c)?;
            *v=finite(&signal[dc-self.support+i])?;
            peak=peak.max(v.abs());
        }
        if peak<minimum||!physical_gain.is_finite()||physical_gain<=0.{return Ok(None);}
        // Align the original direct sample waveform by the geometry-derived
        // fractional difference. The integer difference is already captured
        // by the two physical sample windows.
        let mut sum=0.;
        for (i,value) in self.shift.iter_mut().enumerate(){
            b.charge(18,c)?;
            let t=i as f64-self.support as f64-phase;
            *value=if t.abs()>=self.support as f64{0.}else{
                let u=PI*t;
                let sinc=if t.abs()<1e-14{1.}else{libm::sin(u)/u};
                sinc*(0.5+0.5*libm::cos(u/self.support as f64))
            };
            sum+=*value;
        }
        if !sum.is_finite()||sum.abs()<=1e-15 {return Err("E_NUMERIC: measured reflection fractional clock".into());}
        self.shifted.fill(0.);
        for (i,&sample) in self.dry.iter().enumerate(){
            for (j,&tap) in self.shift.iter().enumerate(){
                b.charge(4,c)?;
                self.shifted[i+j]+=sample*tap*physical_gain/sum;
            }
        }
        self.mix.fill(0.);
        for (band,basis) in self.basis.chunks_exact(width(self.degree)?).enumerate(){
            for (i,&sample) in self.shifted.iter().enumerate(){
                for (j,&tap) in basis.iter().enumerate(){
                    b.charge(4,c)?;
                    self.mix[(i+j)*self.cap+band]+=sample*tap;
                }
            }
        }
        if self.mix.iter().any(|v|!v.is_finite()){return Ok(None);}
        let observed=&signal[rc-self.radius..=rc+self.radius];
        let mut peak=0f64;
        for value in observed{b.charge(3,c)?;peak=peak.max(finite(value)?.abs());}
        if peak<minimum{return Ok(None);}
        Ok(Some(observed))
    }

    fn solve(&mut self,actual:&[Value],pivot_floor:f64,out:&mut[f64],b:&mut Budget,c:&AtomicBool)->Result<bool>{
        self.matrix.fill(0.);self.rhs.fill(0.);
        let n=self.cap;
        let contribution=amount(n,n.checked_add(3).ok_or("E_LIMIT: broadband fit work")?)?;
        for (x,y) in self.mix.chunks_exact(n).zip(actual){
            b.charge(contribution,c)?;
            let observed=finite(y)?;
            for i in 0..n{
                self.rhs[i]+=x[i]*observed;
                for j in i..n{self.matrix[i*n+j]+=x[i]*x[j];}
            }
        }
        // Symmetric Gram diagonally scaled Cholesky. An unsupported or
        // ill-conditioned excitation must not manufacture spectral freedom.
        // Fixed bounded dimensions (≤25) avoid an unmetered solver workspace.
        let mut diag=[0.;25];
        let reference=(0..n).map(|i|self.matrix[i*n+i]).fold(0.,f64::max);
        if !reference.is_finite()||reference<=0.{return Ok(false);}
        for i in 0..n{
            let d=self.matrix[i*n+i];
            if !d.is_finite()||d<reference*pivot_floor{return Ok(false);}
            diag[i]=d.sqrt();
        }
        for i in 0..n{
            for j in 0..=i{
                b.charge(amount(j+1,3)?,c)?;
                let sum=(0..j).map(|k|self.matrix[i*n+k]*self.matrix[j*n+k]).sum::<f64>();
                let x=self.matrix[j*n+i]/(diag[i]*diag[j])-sum;
                if i==j{
                    if !x.is_finite()||x<pivot_floor{return Ok(false);}
                    self.matrix[i*n+i]=x.sqrt();
                }else{self.matrix[i*n+j]=x/self.matrix[j*n+j];}
            }
        }
        for i in 0..n{
            b.charge(amount(i+2,3)?,c)?;
            let accrued=(0..i).map(|j|self.matrix[i*n+j]*out[j]).sum::<f64>();
            out[i]=(self.rhs[i]/diag[i]-accrued)/self.matrix[i*n+i];
        }
        for i in (0..n).rev(){
            b.charge(amount(n-i+1,3)?,c)?;
            let accrued=(i+1..n).map(|j|self.matrix[j*n+i]*out[j]).sum::<f64>();
            out[i]=(out[i]-accrued)/self.matrix[i*n+i];
        }
        for i in 0..n{out[i]/=diag[i];}
        Ok(out.iter().all(|x|x.is_finite()))
    }
    fn residual(&self,actual:&[Value],coeff:&[f64],b:&mut Budget,c:&AtomicBool)->Result<f64>{
        let(mut error,mut energy)=(0.,0.);
        for (x,y) in self.mix.chunks_exact(self.cap).zip(actual){
            b.charge(amount(self.cap+3,4)?,c)?;
            let y=finite(y)?;
            let prediction=x.iter().zip(coeff).map(|(x,a)|x*a).sum::<f64>();
            error+=(y-prediction).powi(2);
            energy+=y*y;
        }
        let r=(error/energy).sqrt();
        if !r.is_finite(){return Ok(f64::INFINITY);}
        Ok(r)
    }
}

fn median(v:&mut[f64],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    if v.is_empty(){return Err("E_INSUFFICIENT_EVIDENCE: broadband material independent work".into());}
    b.charge(amount(v.len(),usize::try_from(v.len().ilog2())?+2)?,c)?;
    v.sort_unstable_by(f64::total_cmp);
    let mid=v.len()/2;
    Ok(if v.len()%2==1{v[mid]}else{v[mid-1]*0.5+v[mid]*0.5})
}

pub(super) fn fit(config:&Value,obs:&[Value],paths:&[Vec<Event>],policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|fit_scoped(config,obs,paths,policy,b,c))
}
fn fit_scoped(config:&Value,obs:&[Value],paths:&[Vec<Event>],policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let bounds=&policy["specularCalibration"];
    let room=&config["room"];
    let degree=count(&config["spectralCalibrationDegree"])?;
    let pivot=finite(&bounds["minimumSpectralRelativePivot"])?;
    let limit=finite(&bounds["maximumHeldOutWaveformResidual"])?;
    let train_limit=finite(&bounds["maximumResidualFraction"])?;
    let minimum=finite(&bounds["minimumDirectPressure"])?;
    let required_fit=count(&policy["minimumFitWorks"])?;
    let required_selection=count(&policy["minimumSelectionWorks"])?;
    let support=count(&config["captureSupport"])?;
    let latency=count(&config["captureLatencySamples"])?;
    let facets=rows(&room["facets"])?;
    if degree==0||degree>24||degree>count(&bounds["maximumSpectralDegree"])?
        ||(room["spectralReflectionDegree"].as_u64().is_some()&&count(&room["spectralReflectionDegree"])?!=degree)
        ||!(1e-12..=1e-2).contains(&pivot)||limit<=0.||limit>1.||obs.is_empty(){
        return Err("E_SCOPE: admitted source-separated broadband calibration policy".into());
    }
    let longest=extent(degree,count(&room["reflectionOrder"])?)?;
    if longest>count(&bounds["maximumSpectralDelaySamples"])?||longest>=count(&policy["maximumSamples"])?{
        return Err("E_SCOPE: acquired spectral reflection must fit its production delay frontier".into());
    }
    let mut design=Design::new(support,degree,b,c)?;
    let isolation=longest.checked_add(extent(support,2)?)
        .ok_or("E_LIMIT: broadband capture path-collision radius")?;
    let cap=design.cap;
    let row_capacity=obs.len().checked_add(paths.len()).ok_or("E_LIMIT: broadband fit work and receiver rows")?;
    let scratch=[amount(facets.len(),2048)?,amount(extent(facets.len(),row_capacity)?,std::mem::size_of::<Vec<f64>>())?,
        amount(extent(extent(facets.len(),paths.len())?,cap)?,8)?,
        amount(extent(extent(facets.len(),obs.len())?,cap)?,8)?,amount(paths.len(),64)?,
        amount(extent(facets.len(),cap)?,16)?,amount(obs.len().max(paths.len()),16)?]
        .into_iter().try_fold(0u64,|sum,x|sum.checked_add(x).ok_or("E_LIMIT: broadband capture fit storage"))?;
    b.reserve(scratch)?;
    let mut windows=Vec::with_capacity(paths.len());
    for path in paths{
        b.reserve(amount(path.len(),2*std::mem::size_of::<Event>())?)?;
        let mut direct=None;
        let mut targets=Vec::new();
        for (i,&p) in path.iter().enumerate(){
            if p.0<=1&&super::isolated(i,path,isolation,b,c)?{
                if p.0==0{direct=Some(p);}else{targets.push(p);}
            }
        }
        windows.push((direct,targets));
    }
    let count_by=|partition:&str|obs.iter().filter(|r|r["partition"]==partition).count();
    let fit_count=count_by("fit");
    let selection_count=count_by("selection");
    b.charge(amount(obs.len(),4)?,c)?;
    let eligible_fit=(0..facets.len()).map(|_|Vec::<Vec<f64>>::with_capacity(fit_count)).collect::<Vec<_>>();
    let mut estimates=eligible_fit;
    let mut per_work=(0..facets.len()).map(|_|Vec::<Vec<f64>>::with_capacity(paths.len())).collect::<Vec<_>>();
    let mut temp=Vec::with_capacity(obs.len().max(paths.len()));
    let mut candidate=[0.;25];
    let mut bound=Vec::with_capacity(facets.len());
    for facet in facets{
        b.charge(12,c)?;
        let diffuse=finite(&facet["pressureReflection"])?.powi(2)*finite(&facet["scatteringEnergy"])?;
        if !(0. ..=1.).contains(&diffuse){return Err("E_STABILITY: admitted retained diffuse material energy".into());}
        bound.push((1.-diffuse).sqrt());
    }
    for row in obs.iter().filter(|r|r["partition"]=="fit"){
        for p in &mut per_work{p.clear();}
        let values=rows(&row["signal"]["values"])?;
        let n=count(&row["signal"]["shape"][2])?;
        if n==0||paths.len().checked_mul(n)!=Some(values.len()){
            return Err("E_SHAPE: complete receiver waveform for broadband fitting".into());
        }
        for (samples,(direct,targets)) in values.chunks_exact(n).zip(&windows){
            let Some(direct)=direct else{continue;};
            for &echo in targets{
                let Some(samples)=design.prepare(samples,*direct,echo,latency,minimum,b,c)?else{continue;};
                if design.solve(samples,pivot,&mut candidate[..cap],b,c)?
                    &&candidate[..cap].iter().all(|x|x.abs()<=bound[echo.1])
                    &&design.residual(samples,&candidate[..cap],b,c)?<=train_limit{
                    per_work[echo.1].push(candidate[..cap].to_vec());
                }
            }
        }
        for (facet,estimate) in per_work.iter().enumerate(){
            if estimate.is_empty(){continue;}
            let mut coefficient=Vec::with_capacity(cap);
            for k in 0..cap{temp.clear();temp.extend(estimate.iter().map(|r|r[k]));coefficient.push(median(&mut temp,b,c)?);}
            estimates[facet].push(coefficient);
        }
    }
    let mut coefficients=vec![None;facets.len()];
    for (facet,works) in estimates.iter().enumerate(){
        if works.len()<required_fit{continue;}
        let mut coefficient=Vec::with_capacity(cap);
        for k in 0..cap{temp.clear();temp.extend(works.iter().map(|r|r[k]));coefficient.push(median(&mut temp,b,c)?);}
        coefficients[facet]=Some(coefficient);
    }
    let mut heldout=vec![0usize;facets.len()];
    let mut errors=vec![0f64;facets.len()];
    let mut seen=vec![false;facets.len()];
    for row in obs.iter().filter(|r|r["partition"]=="selection"){
        seen.fill(false);
        let values=rows(&row["signal"]["values"])?;
        let n=count(&row["signal"]["shape"][2])?;
        if n==0||paths.len().checked_mul(n)!=Some(values.len()){
            return Err("E_SHAPE: complete receiver waveform for broadband selection".into());
        }
        for (samples,(direct,targets)) in values.chunks_exact(n).zip(&windows){
            let Some(direct)=direct else{continue;};
            for &echo in targets{
                let Some(coefficient)=&coefficients[echo.1] else{continue;};
                let Some(samples)=design.prepare(samples,*direct,echo,latency,minimum,b,c)?else{continue;};
                // Holdout evaluates the actual independent waveform using the
                // fit coefficients; there is no heldout coefficient update.
                let prediction=design.residual(samples,coefficient,b,c)?;
                errors[echo.1]=errors[echo.1].max(prediction);
                seen[echo.1]=true;
            }
        }
        for (i,&yes) in seen.iter().enumerate(){if yes{heldout[i]+=1;}}
    }
    let mut results=Vec::with_capacity(facets.len());
    let mut good=0;
    for (facet,coeff) in coefficients.into_iter().enumerate(){
        let accepted=coeff.is_some()&&heldout[facet]>=required_selection&&errors[facet]<=limit;
        if accepted{good+=1;}
        results.push(json!({"facet":facet,"state":if accepted{"fitted"}else{"unresolved"},
            "spectralSpecularPressure":if accepted{coeff}else{None},"fitWorks":estimates[facet].len(),
            "holdoutWorks":heldout[facet],"maximumHeldOutWaveformRelativeResidual":errors[facet].is_finite().then_some(errors[facet]),
            "unresolvedReason":if accepted{None}else if estimates[facet].len()<required_fit{Some("insufficient-independent-ranked-passive-fit-windows")}
                else if heldout[facet]<required_selection{Some("insufficient-independent-source-separated-holdout-windows")}
                else{Some("independent-heldout-waveform-rejected")}}));
    }
    Ok(json!({"method":"source-separated-direct-waveform-and-passive-geometry-aligned-broadband-inverse",
        "roomRevision":room["roomRevision"],"spectralReflectionDegree":degree,"fitWorkFrontier":fit_count,
        "selectionWorkFrontier":selection_count,"facets":results,"validatedFacetCount":good,
        "unresolvedFacetCount":facets.len()-good,"boundedReflectionIsolationOrder":room["reflectionOrder"],
        "arbitraryDispersivePhaseIdentified":false,"separateScatteringAbsorptionIdentified":false,
        "independentAcousticAcceptance":"required"}))
}
