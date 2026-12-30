//! Align signed adaptive K06 evidence with real local recipient motion.
//! Correspondence at an equivalent screen location is only a temporal
//! hypothesis. The recipient's own visible pixels and reciprocal checks
//! decide its motion, never the donor's identity or an invented dense field.
use super::*;
pub(crate) type XY=[f64;2];

pub(super) struct Clock<'a>{bank:&'a RasterAnchors,first:u64,num:u64,den:u64,cyclic:bool,interval_start:usize,interval_total:usize}
impl<'a> Clock<'a>{
    pub(super) fn new(law:&'a Motion,first:u64,num:u64,den:u64)->Result<Option<Self>>{
        let Some(bank)=law.adaptive_anchors.as_ref()else{return Ok(None);};
        if num==0||den==0{return Err("E_CLOCK: adaptive original Motion ratio".into());}
        let cyclic=law.cycle==Some(true);
        // Only actual closed material paths can wrap a source clock.
        if cyclic&&bank.periodic_paths.is_empty(){return Ok(None);}
        Ok(Some(Self{bank,first,num,den,cyclic,interval_start:0,interval_total:bank.intervals.len()}))
    }
    pub(super) fn finite_window(bank:&'a RasterAnchors,first:u64,num:u64,den:u64,start:usize,total:usize)->Result<Self>{
        if num==0||den==0||start.checked_add(bank.intervals.len()).is_none_or(|n|n>total)||!bank.periodic_paths.is_empty(){
            return Err("E_CLOCK: exact finite adaptive original window".into())}
        bank.validate_finite_window()?;
        Ok(Self{bank,first,num,den,cyclic:false,interval_start:start,interval_total:total})
    }
    fn interval(&self,global:usize)->Option<&super::motion_adaptive::RasterInterval>{
        self.bank.intervals.get(global.checked_sub(self.interval_start)?)
    }
    fn at(&self,index:usize)->Result<u64>{self.first.checked_add(index as u64).and_then(|v|v.checked_mul(self.num))
        .ok_or_else(||"E_LIMIT: exact adaptive Motion original clock".into())}
    fn candidates(&self)->Result<usize>{
        if self.cyclic{return Ok(self.bank.periodic_paths.len());}
        let i=self.at(0)?/self.den;
        Ok(self.interval(usize::try_from(i)?).map_or(0,|v|v.anchors.len()))
    }
    fn desired(&self,index:usize,frames:usize,b:&mut Budget<'_>)->Result<Option<(XY,Vec<XY>)>>{
        if frames<2{return Ok(None);}
        let start=self.at(0)?;
        let mut rows=Vec::new();rows.try_reserve_exact(frames-1)?;
        if self.cyclic{
            let path=&self.bank.periodic_paths[index];let count=self.bank.intervals.len()as u64;
            let sample=|tick:u64|{
                let cell=(tick/self.den%count)as usize;let frac=(tick%self.den)as f64/self.den as f64;
                let origin=path.origin_pixels;
                std::array::from_fn(|axis|(origin[axis]as f64+
                    ((1.-frac)*path.controls_half_pixels[cell][axis]as f64+frac*path.controls_half_pixels[cell+1][axis]as f64)*0.5)/self.bank.extent[axis]as f64)
            };
            let rest=sample(start);let mut prior=rest;
            for i in 1..frames{b.charge(32,0)?;let point=sample(self.at(i)?);rows.push(sub(point,prior));prior=point;}
            return Ok(Some((rest,rows)));
        }
        let count=self.interval_total as u64;
        let mut cell=start/self.den;if cell>=count{return Ok(None);}
        let initial=self.interval(cell as usize).and_then(|row|row.anchors.get(index)).ok_or("E_INTEGRITY: exact adaptive opening interval")?;
        let mut delta=initial.displacement;
        let mut point=std::array::from_fn(|axis|initial.origin_pixels[axis]as f64/self.bank.extent[axis]as f64+
            delta[axis]*(start%self.den)as f64/self.den as f64);
        let rest=point;let mut at=start;
        for i in 1..frames{
            let end=self.at(i)?;let before=point;
            while at<end{
                let next=at/self.den;if next>=count{return Ok(None);}
                if next!=cell{
                    let row=self.interval(next as usize).ok_or("E_INTEGRITY: exact adaptive source interval")?;
                    let n=row.anchors.len()as u64;
                    b.charge(n.checked_mul(32).and_then(|v|v.checked_add(256)).ok_or("E_LIMIT: adaptive source field clock")?,0)?;
                    let Some(v)=self.bank.step((next as usize).checked_sub(self.interval_start).ok_or("E_INTEGRITY: adaptive local interval range")?,point)else{return Ok(None);};delta=v;cell=next;
                }
                let boundary=end.min((cell+1).checked_mul(self.den).ok_or("E_LIMIT: adaptive source boundary")?);
                let overlap=(boundary-at)as f64/self.den as f64;
                for axis in 0..2{point[axis]+=overlap*delta[axis];}
                if point.iter().any(|v|!(0. ..=1.).contains(v)){return Ok(None);}
                at=boundary;
            }
            rows.push(sub(point,before));
        }
        Ok(Some((rest,rows)))
    }
}
pub(crate) trait DesiredClock{
    fn candidates(&self)->Result<usize>;
    fn desired(&self,index:usize,frames:usize,b:&mut Budget<'_>)->Result<Option<(XY,Vec<XY>)>>;
    fn witness(&self)->Value;
}
impl DesiredClock for Clock<'_>{
    fn candidates(&self)->Result<usize>{Clock::candidates(self)}
    fn desired(&self,index:usize,frames:usize,b:&mut Budget<'_>)->Result<Option<(XY,Vec<XY>)>>{Clock::desired(self,index,frames,b)}
    fn witness(&self)->Value{json!({"firstProjectFrame":self.first,"sourceIntervalNumerator":self.num,"sourceIntervalDenominator":self.den,
        "verifiedPeriodicPaths":self.cyclic})}
}
pub(crate) struct CyclicPagedClock<'a>{
    first:u64,num:u64,den:u64,count:u64,paths:usize,extent:[i32;2],
    origin:&'a dyn Fn(usize,&mut Budget<'_>)->Result<[i32;2]>,
    control:&'a dyn Fn(usize,usize,&mut Budget<'_>)->Result<[i64;2]>,
}
impl<'a> CyclicPagedClock<'a>{
    pub(super) fn new(first:u64,num:u64,den:u64,count:u64,paths:usize,extent:[i32;2],
        origin:&'a dyn Fn(usize,&mut Budget<'_>)->Result<[i32;2]>,
        control:&'a dyn Fn(usize,usize,&mut Budget<'_>)->Result<[i64;2]>)->Result<Self>{
        if num==0||den==0||count<3||paths==0||extent.iter().any(|n|*n<=0){return Err("E_CLOCK: exact paged cyclic source".into())}
        Ok(Self{first,num,den,count,paths,extent,origin,control})
    }
}
impl DesiredClock for CyclicPagedClock<'_>{
    fn candidates(&self)->Result<usize>{Ok(self.paths)}
    fn desired(&self,index:usize,frames:usize,b:&mut Budget<'_>)->Result<Option<(XY,Vec<XY>)>>{
        if frames<2{return Ok(None)}
        let origin=(self.origin)(index,b)?;
        let sample=|tick:u64,b:&mut Budget<'_>|->Result<XY>{
            let cell=usize::try_from(tick/self.den%self.count)?;let frac=(tick%self.den)as f64/self.den as f64;
            let a=(self.control)(index,cell,b)?;let z=(self.control)(index,cell+1,b)?;
            Ok(std::array::from_fn(|axis|(origin[axis]as f64+
                ((1.-frac)*a[axis]as f64+frac*z[axis]as f64)*0.5)/self.extent[axis]as f64))
        };
        let tick=|i:usize|self.first.checked_add(i as u64).and_then(|n|n.checked_mul(self.num)).ok_or("E_LIMIT: exact adaptive Motion original clock");
        let rest=sample(tick(0)?,b)?;let mut prior=rest;let mut rows=Vec::new();rows.try_reserve_exact(frames-1)?;
        for i in 1..frames{b.charge(32,0)?;let point=sample(tick(i)?,b)?;rows.push(sub(point,prior));prior=point;}
        Ok(Some((rest,rows)))
    }
    fn witness(&self)->Value{json!({"firstProjectFrame":self.first,"sourceIntervalNumerator":self.num,"sourceIntervalDenominator":self.den,"verifiedPeriodicPaths":true})}
}
fn sub(a:XY,z:XY)->XY{[a[0]-z[0],a[1]-z[1]]}
fn length(v:XY)->f64{v[0].hypot(v[1])}
fn loss(a:XY,z:XY)->f64{
    let x=length(a);let y=length(z);
    if x==0.||y==0.{return if x==y{0.}else{1.};}
    1.-(a[0]/x*z[0]/y+a[1]/x*z[1]/y).clamp(-1.,1.)+(x-y).abs()/(x+y)
}
#[derive(Clone,Copy)]
pub(super) struct Anchor{pub(super) pixel:[i32;2],pub(super) displacement:XY,pub(super) margin:f64}
struct Trace{rest:XY,desired:Vec<XY>,observed:Vec<Anchor>}
pub(super) struct Alignment{pub(super) bank:Vec<Vec<Anchor>>,pub(super) candidate:Option<Vec<f64>>,pub(super) proof:Value,pub(super) resident:u64}
fn cumulative(values:impl Iterator<Item=XY>,n:usize)->Result<Vec<f64>>{
    let mut out=Vec::new();out.try_reserve_exact(n+1)?;out.push(0.);
    for value in values{let length=out.last().copied().unwrap()+length(value);if !length.is_finite(){return Err("E_NUMERIC: adaptive motion activity".into());}out.push(length);}
    Ok(out)
}
fn inverse(path:&[f64],distance:f64)->f64{
    let i=path.partition_point(|&v|v<distance).clamp(1,path.len()-1);
    (i-1)as f64+((distance-path[i-1])/(path[i]-path[i-1]).max(1e-12)).clamp(0.,1.)
}
fn integrated(trace:&Trace,from:f64,to:f64,b:&mut Budget<'_>)->Result<XY>{
    if !from.is_finite()||!to.is_finite()||from<0.||from>to||to>trace.observed.len()as f64{return Err("E_CLOCK: adaptive recipient interval".into());}
    let mut at=from;let mut delta=[0.;2];
    while at<to{b.charge(8,0)?;let i=at.floor()as usize;let end=to.min((i+1)as f64);for axis in 0..2{delta[axis]+=(end-at)*trace.observed[i].displacement[axis];}at=end;}
    Ok(delta)
}
fn partition_support(traces:&[Trace],group:usize)->bool{
    let mut origin=None;let mut second=None;
    for trace in traces.iter().skip(group).step_by(2){
        let p=trace.rest;
        if let Some(x)=origin{if let Some(y)=second{
            let a=sub(y,x);let z=sub(p,x);
            if (a[0]*z[1]-a[1]*z[0]).abs()>f64::EPSILON*(a[0]*a[0]+a[1]*a[1]+z[0]*z[0]+z[1]*z[1]){return true;}
        }else if x!=p{second=Some(p);}}else{origin=Some(p);}
    }
    false
}
fn optional(e:&dyn std::error::Error)->bool{["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|p|e.to_string().starts_with(p))}
pub(super) fn align(clock:&dyn DesiredClock,source:&warp::Surface<'_>,w:usize,h:usize,t:usize,
    baseline:&[f64],gain:f64,available:u64,b:&mut Budget<'_>)->Result<Option<Alignment>>{
    let candidates=clock.candidates()?;if candidates==0{return Ok(None);}
    let pixels=w.checked_mul(h).ok_or("E_LIMIT: adaptive target raster")?;let plane=pixels.checked_mul(t).ok_or("E_LIMIT: adaptive target clock")?;
    let old=b.limits.work;
    // The full-resolution registered renderer has its own existing charge.
    // Do not spend that on optional recipient evidence.
    let render=(pixels as u64).saturating_mul(t as u64).saturating_mul(2000);
    let room=old.saturating_sub(b.work).saturating_sub(render);
    if room==0{return Ok(None);}
    b.limits.work=b.work.saturating_add(room/2);
    let max=usize::try_from(available/8/(t as u64).saturating_mul(192).max(1))?.min(candidates);
    let mut traces=Vec::new();let mut attempted=0usize;let mut unsupported=0usize;let mut duplicates=0usize;
    let mut recipient_origins=std::collections::BTreeSet::new();
    let attempt=(||->Result<()>{
        for i in 0..candidates{
            b.check()?;if traces.len()>=max{break;}
            attempted+=1;
            let Some((rest,desired))=clock.desired(i,t,b)?else{unsupported+=1;continue;};
            if desired.iter().all(|v|length(*v)<=1e-12){unsupported+=1;continue;}
            let opening=[(rest[0]*w as f64).round()as i64,(rest[1]*h as f64).round()as i64];
            if (recipient_origins.len()as u64).saturating_mul(128)>=available/8{break;}
            if !recipient_origins.insert(opening){duplicates+=1;continue;}
            let recipient_rest=[opening[0]as f64/w as f64,opening[1]as f64/h as f64];
            let mut observed=Vec::new();observed.try_reserve_exact(t-1)?;
            let mut position=recipient_rest;
            for f in 0..t-1{
                let pixel=[(position[0]*w as f64).round()as i64,(position[1]*h as f64).round()as i64];
                let read=|offset:usize,p:usize|{let at=(f+offset)*pixels+p;if source.at(3*plane+at,plane)<0.{return None;}
                    Some(std::array::from_fn(|c|source.at(c*plane+at,plane)as f32))};
                let Some((displacement,margin))=crate::owned_animation_corpus::borrowed_motion_point(w,h,&read,pixel,b)?else{break;};
                if !margin.is_finite()||margin<=0.||displacement.iter().any(|v|!v.is_finite()){break;}
                observed.push(Anchor{pixel:[pixel[0]as i32,pixel[1]as i32],displacement,margin});
                for axis in 0..2{position[axis]+=displacement[axis];}
                if position.iter().any(|v|!(0. ..=1.).contains(v)){break;}
            }
            if observed.len()==t-1{traces.push(Trace{rest:recipient_rest,desired,observed});}else{unsupported+=1;}
        }
        Ok(())
    })();
    b.limits.work=old;
    match attempt{Ok(())=>{},Err(e)if optional(e.as_ref())=>{b.check()?;},Err(e)=>return Err(e)}
    if traces.is_empty(){return Ok(None);}
    let resident=(traces.len()as u64).checked_mul(t as u64).and_then(|v|v.checked_mul(192))
        .and_then(|v|v.checked_add(traces.len()as u64*9*128)).ok_or("E_LIMIT: adaptive recipient bank and local hint workspace")?;
    let bank=(0..t-1).map(|i|traces.iter().map(|trace|trace.observed[i]).collect::<Vec<_>>()).collect::<Vec<_>>();
    let mut proof=json!({"schema":"asterion.e04-adaptive-original-local-alignment/1","sourceClock":clock.witness(),
        "attemptedSourceLocations":attempted,"unsupportedOrIncompleteLocations":unsupported,"duplicateRecipientOpeningLocations":duplicates,
        "completeActualRecipientTracks":traces.len(),"admittedRecipientRegistrationHints":traces.len()*(t-1),
        "actualRecipientReciprocalPixels":true,"recipientCoordinateAssociationOnly":true,"semanticIdentityEstablished":false,
        "unobservedLocationsInvented":false,"heldoutSameRasterNotIndependentCapture":true,"authoredEndpointsRetained":true,"clockChanged":false});
    let mut candidate=None;
    // Separate actual spatial points, not withheld copies of the same
    // regional average. Reuse the previously admitted complete target paths.
    if traces.len()>=6&&partition_support(&traces,0)&&partition_support(&traces,1){
        let head=old.saturating_sub(b.work).saturating_sub(render)/2;
        b.limits.work=b.work.saturating_add(head);
        let fit=(||->Result<Option<(Vec<f64>,[f64;2],[f64;2],[usize;2])>>{
            let mut map=vec![0.;t];let mut weights=0.;
            for trace in traces.iter().step_by(2){
                b.charge(t as u64*64,0)?;
                let target=cumulative(trace.desired.iter().copied(),t-1)?;
                let observed=cumulative(trace.observed.iter().map(|a|a.displacement),t-1)?;
                let a=*target.last().unwrap();let z=*observed.last().unwrap();
                if a<=1e-12||z<=1e-12{continue;}
                let margin=trace.observed.iter().map(|a|a.margin.min(1.)).fold(1.,f64::min);
                let weight=(a*z).sqrt()*margin;weights+=weight;
                for i in 1..t-1{map[i]+=weight*inverse(&observed,target[i]/a*z);}
            }
            if !(weights>0.){return Ok(None);}
            for i in 1..t-1{map[i]=(1.-gain)*baseline[i]+gain*map[i]/weights;}
            map[0]=0.;map[t-1]=(t-1)as f64;
            if map==baseline||map.windows(2).any(|p|!p[0].is_finite()||p[0]>p[1]){return Ok(None);}
            let mut before=[0.;2];let mut after=[0.;2];let mut samples=[0usize;2];
            for (i,trace) in traces.iter().enumerate(){b.check()?;for f in 0..t-1{
                let old=integrated(trace,baseline[f],baseline[f+1],b)?;
                let new=integrated(trace,map[f],map[f+1],b)?;
                let p=i%2;let d=trace.desired[f];
                if length(d)==0.&&length(old)==0.&&length(new)==0.{continue;}
                before[p]+=loss(d,old);after[p]+=loss(d,new);samples[p]+=1;
            }}
            if samples.contains(&0)||!(after[0]<before[0]&&after[1]<before[1]){return Ok(None);}
            Ok(Some((map,before,after,samples)))
        })();
        b.limits.work=old;
        match fit{Ok(Some((map,before,after,samples)))=>{
            proof["fitLocalLossBefore"]=json!(before[0]);proof["fitLocalLossAfter"]=json!(after[0]);
            proof["heldoutLocalLossBefore"]=json!(before[1]);proof["heldoutLocalLossAfter"]=json!(after[1]);
            proof["matchedIntervals"]=json!(samples);proof["clockChanged"]=json!(true);candidate=Some(map);
        },Ok(None)=>{},Err(e)if optional(e.as_ref())=>{b.check()?;},Err(e)=>return Err(e)}
    }
    Ok(Some(Alignment{bank,candidate,proof,resident}))
}
