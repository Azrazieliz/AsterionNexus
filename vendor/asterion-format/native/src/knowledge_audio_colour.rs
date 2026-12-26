//! K05 timbral articulation. Measure what changes in the following 10 ms
//! when energy rises/falls quickly versus when a phrase has been building.
//! No sample, beat position or envelope from an attributed work enters E05:
//! a small matrix reacts only to the new audio's own causal history.
use super::{Bands, Budget, Proposal, Result, Value, json};

pub(crate) type Response = [Bands; 2];
const LIMIT: f64 = 0.35;
const FIELD: &str = "articulationV1";
const EXTENDED_FIELD: &str = "articulationV2";
pub(crate) type ExtendedResponse = [Bands;4];
#[derive(Clone,Copy,Debug,Default,serde::Serialize)]
pub(crate) struct Observation {pub linear:Option<Response>,pub extended:Option<ExtendedResponse>}
fn basis([change,sustained]:Gesture)->[f64;4]{[change,sustained,change.abs(),change*sustained]}
type Gesture = [f64; 2];

struct Envelope {
    previous: Option<f64>,
    trailing: f64,
    retain: f64,
}

impl Envelope {
    fn new(rate: u32) -> Self {
        Self {
            previous: None,
            trailing: 0.,
            retain: libm::exp(-((rate / 100) as f64) / (rate as f64 * 0.08)),
        }
    }

    fn observe(&mut self, power: f64) -> Option<Gesture> {
        // Do not infer the colour of silence or amplify background hiss.
        // On re-entry, the first audible hop only establishes a reference.
        if power <= 1e-8 {
            self.previous = None;
            return None;
        }
        let current = 0.5 * libm::log(power);
        let Some(last) = self.previous.replace(current) else {
            self.trailing = current;
            return None;
        };
        let change = (current - last).clamp(-1.5, 1.5);
        let sustained = (last - self.trailing).clamp(-1.5, 1.5);
        self.trailing += (current - self.trailing) * (1. - self.retain);
        Some([change, sustained])
    }
}

/// Online, centred normal equations for both gesture slopes together.
/// Marginal slopes would confound a long crescendo with its attacks. A
/// constant, seldom voiced or rank-deficient example supplies neither law.
#[derive(Default)]
struct Fit {
    n: usize,
    mean_x: Gesture,
    mean_y: Bands,
    xx: [f64; 3],
    xy: Response,
}

impl Fit {
    fn add(&mut self, x: Gesture, y: Bands) {
        self.n += 1;
        let n = self.n as f64;
        let dx = [x[0] - self.mean_x[0], x[1] - self.mean_x[1]];
        self.mean_x[0] += dx[0] / n;
        self.mean_x[1] += dx[1] / n;
        self.xx[0] += dx[0] * (x[0] - self.mean_x[0]);
        self.xx[1] += dx[0] * (x[1] - self.mean_x[1]);
        self.xx[2] += dx[1] * (x[1] - self.mean_x[1]);
        for k in 0..4 {
            self.mean_y[k] += (y[k] - self.mean_y[k]) / n;
            self.xy[0][k] += dx[0] * (y[k] - self.mean_y[k]);
            self.xy[1][k] += dx[1] * (y[k] - self.mean_y[k]);
        }
    }

    fn estimate(self) -> Option<Response> {
        let [a, b, d] = self.xx;
        let det = a * d - b * b;
        if self.n < 24 || a.min(d) < self.n as f64 * 0.0025 || det <= 0.05 * a * d {
            return None;
        }
        let mut slopes = [[0.; 4]; 2];
        for k in 0..4 {
            slopes[0][k] = (d * self.xy[0][k] - b * self.xy[1][k]) / det;
            slopes[1][k] = (a * self.xy[1][k] - b * self.xy[0][k]) / det;
        }
        slopes.iter().flatten().all(|v| v.is_finite()).then_some(slopes)
    }
}

/// Source-disjoint response fit of four independent causal axes. Opposite
/// transients and the trajectory that preceded them can have distinct
/// timbral responses, even at the same instantaneous level. No sample or
/// time location is stored. Singular or unexcited gesture dimensions never
/// produce a law.
#[derive(Default)]
struct ExtendedFit{
    n:usize,mean_x:[f64;4],mean_y:Bands,xx:[[f64;4];4],xy:ExtendedResponse,
}
impl ExtendedFit{
    fn add(&mut self,x:[f64;4],y:Bands){
        self.n+=1;let n=self.n as f64;
        let dx=std::array::from_fn::<_,4,_>(|i|x[i]-self.mean_x[i]);
        let dy=std::array::from_fn::<_,4,_>(|i|y[i]-self.mean_y[i]);
        for i in 0..4{self.mean_x[i]+=dx[i]/n;self.mean_y[i]+=dy[i]/n;}
        for i in 0..4{for j in 0..4{
            self.xx[i][j]+=dx[i]*(x[j]-self.mean_x[j]);
            self.xy[i][j]+=dx[i]*(y[j]-self.mean_y[j]);
        }}
    }
    fn estimate(self)->Option<ExtendedResponse>{
        if self.n<40{return None;}
        let scale=std::array::from_fn::<_,4,_>(|i|self.xx[i][i].sqrt());
        if scale.iter().any(|v|!v.is_finite()||*v< (self.n as f64*0.0004).sqrt()){return None;}
        let mut a=[[0.;8];4];
        for i in 0..4{for j in 0..4{
            a[i][j]=self.xx[i][j]/(scale[i]*scale[j]);
            a[i][j+4]=self.xy[i][j]/scale[i];
        }}
        // Pivot on the observed correlation matrix. Reject unsupported
        // multicollinear laws rather than regularizing fabricated evidence.
        for k in 0..4{
            let pivot=(k..4).max_by(|&i,&j|a[i][k].abs().total_cmp(&a[j][k].abs()))?;
            if !a[pivot][k].is_finite()||a[pivot][k].abs()<0.025{return None;}
            a.swap(k,pivot);let magnitude=a[k][k];for j in k..8{a[k][j]/=magnitude;}
            for i in 0..4{if i!=k{
                let q=a[i][k];for j in k..8{a[i][j]-=q*a[k][j];}
            }}
        }
        let result=std::array::from_fn(|i|std::array::from_fn(|j|a[i][j+4]/scale[i]));
        result.iter().flatten().all(|v|v.is_finite()).then_some(result)
    }
}
pub(super) struct Survey {
    envelope: Envelope,
    from: Option<Gesture>,
    to: Option<Gesture>,
    fit: Fit,
    extended:ExtendedFit,
}

impl Survey {
    pub(super) fn new(rate: u32) -> Self {
        Self { envelope: Envelope::new(rate), from: None, to: None, fit: Fit::default(),extended:ExtendedFit::default() }
    }

    pub(super) fn hop(&mut self, power: f64, energy: Bands) {
        let next = self.envelope.observe(power);
        if let (Some(a), Some(z), Some(_)) = (self.from, self.to, next) {
            let total = energy.iter().sum::<f64>();
            if total > 1e-12 {
                // Geometric-centre log ratios remove overall level from
                // the response. Fit against the same mean interpolation
                // phase as the production clock, not the current target.
                let y = energy.map(|e| 0.5 * libm::log((e / total).max(1e-8)));
                let centre = y.iter().sum::<f64>() / 4.;
                let centered=y.map(|v|v-centre);
                self.fit.add([(a[0]+z[0])*0.5,(a[1]+z[1])*0.5],centered);
                let a=basis(a);let z=basis(z);
                self.extended.add(std::array::from_fn(|i|(a[i]+z[i])*0.5),centered);
            }
        }
        self.from = self.to;
        self.to = next;
    }

    pub(super) fn finish(self) -> Observation {
        Observation{linear:self.fit.estimate(),extended:self.extended.estimate()}
    }
}

/// The two-slot interpolation is causal. All channels advance together;
/// applying a different detector per channel would move the stereo image.
pub(super) struct Clock {
    envelope: Envelope,
    law: ExtendedResponse,
    extended:bool,
    step: usize,
    samples: usize,
    power: f64,
    from: Bands,
    to: Bands,
}

impl Clock {
    pub(super) fn new(model: &Value, rate: u32, strength: f64) -> Result<Option<Self>> {
        let extended=model.get(EXTENDED_FIELD).is_some();
        let Some(raw) = model.get(EXTENDED_FIELD).or_else(||model.get(FIELD)) else { return Ok(None) };
        let rows = raw.as_array().filter(|v| v.len() == if extended{4}else{2})
            .ok_or("E_SHAPE: Artist articulation rows")?;
        let mut law = [[0.; 4]; 4];
        for (row, parameters) in rows.iter().zip(&mut law) {
            let bands = row.as_array().filter(|v| v.len() == 4)
                .ok_or("E_SHAPE: Artist articulation bands")?;
            for (value, gain) in bands.iter().zip(parameters) {
                let v = value.as_f64().filter(|v| (-LIMIT..=LIMIT).contains(v))
                    .ok_or("E_RANGE: Artist timbral response")?;
                *gain = v * strength;
            }
        }
        Ok(Some(Self {
            envelope: Envelope::new(rate), law, extended, step: rate as usize / 100,
            samples: 0, power: 0., from: [1.; 4], to: [1.; 4],
        }))
    }

    pub(super) fn sample(&mut self, mono: f64) -> Bands {
        let phase = (self.samples as f64 + 0.5) / self.step as f64;
        let gains = std::array::from_fn(|k| self.from[k] + phase * (self.to[k] - self.from[k]));
        self.power += mono * mono;
        self.samples += 1;
        if self.samples == self.step {
            let action = self.envelope.observe(self.power / self.step as f64);
            self.from = self.to;
            self.to = match action {
                None => [1.; 4],
                Some(gesture) => std::array::from_fn(|k| {
                    let features=basis(gesture);
                    let delta=if self.extended{(0..4).map(|i|features[i]*self.law[i][k]).sum::<f64>()}
                        else{features[0]*self.law[0][k]+features[1]*self.law[1][k]};
                    libm::exp(delta.clamp(-LIMIT, LIMIT))
                }),
            };
            self.samples = 0;
            self.power = 0.;
        }
        gains
    }
}

fn fit(training: &[[Option<Response>; 2]], b: &mut Budget<'_>) -> Result<Option<Response>> {
    if training.len() < 2 || training.iter().any(|pair| pair.iter().any(Option::is_none)) {
        return Ok(None);
    }
    let mut response = [[0.; 4]; 2];
    let mut contrasts = Vec::new();
    contrasts.try_reserve_exact(training.len())?;
    for (axis, gains) in response.iter_mut().enumerate() {
        for (band, gain) in gains.iter_mut().enumerate() {
            b.charge(training.len() as u64 * 96, 0)?;
            contrasts.clear();
            for pair in training {
                let [Some(control), Some(target)] = pair else { return Ok(None) };
                contrasts.push(target[axis][band] - control[axis][band]);
            }
            contrasts.sort_unstable_by(f64::total_cmp);
            let n = contrasts.len();
            // The held recording is not used to select even the sign.
            if contrasts[0] * contrasts[n - 1] > 0. {
                *gain = (0.5 * (contrasts[n / 2] + contrasts[(n - 1) / 2])).clamp(-LIMIT, LIMIT);
            }
        }
    }
    Ok(response.iter().flatten().any(|v| *v != 0.).then_some(response))
}

/// Each articulated candidate is paired with an otherwise identical
/// non-articulated control. The separate prior must always stay last.
pub(super) fn extend(
    models: &mut Vec<Proposal>, observations: &[Observation], pair_count: usize,
    prior: &Value, report: &mut Value, b: &mut Budget<'_>,
) -> Result<Observation> {
    if observations.len() != pair_count.checked_mul(2).ok_or("E_LIMIT: Artist observations")? || pair_count < 3 {
        return Err("E_INTEGRITY: incomplete Artist timbre observations".into());
    }
    let (teach, held) = observations.split_at(observations.len() - 2);
    let pairs = teach.chunks_exact(2).map(|p| [p[0].linear, p[1].linear]).collect::<Vec<_>>();
    let fitted = fit(&pairs, b)?;
    report["articulation"] = json!({
        "rows":["change","sustained"], "trailingMs":80, "hopFrames":"floor(sampleRate/100)",
        "quantity":"next-hop centred log band RMS per log RMS change and trailing contrast",
        "teachingPairs":pairs.len(), "teachingResponse":fitted, "selectionResponse":held.iter().map(|v|v.linear).collect::<Vec<_>>(),
        "independentQuality":"unevaluated"
    });
    let target = held[1];
    if prior.get(FIELD).is_some() && (target.linear.is_none() || held[0].linear.is_none()) ||
        prior.get(EXTENDED_FIELD).is_some() && (target.extended.is_none()||held[0].extended.is_none()) {
        return Err("E_INCONCLUSIVE: preceding timbre response cannot be checked".into());
    }
    let linear_available=fitted.is_some()&&held[0].linear.is_some()&&target.linear.is_some();
    if let (Some(response), Some(_), Some(_)) = (fitted, held[0].linear, target.linear) {
        let previous = if prior.is_object() { models.pop() } else { None };
        let n = models.len();
        for i in 0..n {
            if models[..i].iter().any(|(_, model)| *model == models[i].1) { continue; }
            let mut variant = models[i].clone();
            variant.1[FIELD] = json!(response);
            models.push(variant);
        }
        if let Some(old) = previous { models.push(old); }
    }
    // Independently fit the complete richer response from teaching pairs
    // only. Hold-out source never determines even the coefficient sign.
    let mut extended=[[0.;4];4];let mut supported=true;
    for axis in 0..4{for band in 0..4{
        let mut contrasts=Vec::new();
        for p in teach.chunks_exact(2){
            b.charge(96,0)?;
            if let (Some(a),Some(z))=(p[0].extended,p[1].extended){contrasts.push(z[axis][band]-a[axis][band]);}
            else{supported=false;break;}
        }
        if !supported{break;}
        contrasts.sort_unstable_by(f64::total_cmp);
        let n=contrasts.len();
        if n>1&&contrasts[0]*contrasts[n-1]>0.{
            extended[axis][band]=(0.5*(contrasts[n/2]+contrasts[(n-1)/2])).clamp(-LIMIT,LIMIT);
        }
    }}
    let curved=supported&&extended[2..].iter().flatten().any(|v|*v!=0.);
    report["articulation"]["extended"]=json!({"rows":["change","sustained","transient-asymmetry","trajectory-interaction"],
        "teachingResponse":if curved{json!(extended)}else{Value::Null},"selectionResponse":held.iter().map(|v|v.extended).collect::<Vec<_>>(),
        "selectionUsedForFit":false});
    if curved&&held[0].extended.is_some()&&target.extended.is_some(){
        let previous=if prior.is_object(){models.pop()}else{None};
        let count=models.len();
        for i in 0..count{
            // Prefer a real linear ablation for every enhanced candidate
            // when the teaching data admitted a linear law as well.
            if linear_available&&models[i].1.get(FIELD).is_none(){continue;}
            if models[..i].iter().any(|(_,m)|*m==models[i].1){continue;}
            let mut variant=models[i].clone();variant.1[EXTENDED_FIELD]=json!(extended);models.push(variant);
        }
        if let Some(old)=previous{models.push(old);}
    }
    Ok(target)
}

#[derive(Clone,Copy,Debug,Default,serde::Serialize)]
pub(super) struct Errors{pub linear:Option<Gesture>,pub extended:Option<[f64;4]>}
impl Errors{
    pub fn rank(self)->[f64;6]{
        let x=self.linear.unwrap_or([f64::INFINITY;2]);let y=self.extended.unwrap_or([f64::INFINITY;4]);
        [x[0],x[1],y[0],y[1],y[2],y[3]]
    }
    pub fn complete_for(self,model:&Value)->bool{
        (!model.get(FIELD).is_some()||self.linear.is_some())&&(!model.get(EXTENDED_FIELD).is_some()||self.extended.is_some())
    }
}
pub(super) fn distance(goal:Observation,observed:Observation)->Errors{
    let distance=|x: Bands,y:Bands|x.iter().zip(y).map(|(a,z)|(a-z).abs()).sum::<f64>()/4.;
    Errors{linear:goal.linear.zip(observed.linear).map(|(a,z)|std::array::from_fn(|i|distance(a[i],z[i]))),
        extended:goal.extended.zip(observed.extended).map(|(a,z)|std::array::from_fn(|i|distance(a[i],z[i])))}
}
fn compare_axes<const N:usize>(new:Option<[f64;N]>,old:Option<[f64;N]>)->(bool,bool){
    match(new,old){
        (Some(a),Some(z))=>{let safe=a.iter().zip(z).all(|(a,z)|*a<=z+1e-6);
            (safe,safe&&a.iter().zip(z).any(|(a,z)|*a+1e-6<z))},
        (None,Some(_))=>(false,false),(_,None)=>(true,false),
    }
}
pub(super) fn comparison(new:Errors,old:Errors)->(bool,bool){
    let (a,b)=compare_axes(new.linear,old.linear);let (x,y)=compare_axes(new.extended,old.extended);
    (a&&x,a&&x&&(b||y))
}
pub(super) fn own_benefit(model:&Value,new:Errors,old:Errors)->bool{
    let (safe,_)=comparison(new,old);
    if model.get(EXTENDED_FIELD).is_some(){
        // A truly richer model has to improve a nonlinear axis against
        // the actual linear-only control, not merely its existing slopes.
        safe&&new.extended.zip(old.extended).is_some_and(|(a,z)|a[2]+1e-6<z[2]||a[3]+1e-6<z[3])
    }else{safe&&compare_axes(new.linear,old.linear).1}
}
pub(super) fn active(model:&Value)->bool{model.get(FIELD).is_some()||model.get(EXTENDED_FIELD).is_some()}
pub(super) fn ablation(model:&Value,options:&[Proposal])->Result<usize>{
    let mut plain=model.clone();let field=if model.get(EXTENDED_FIELD).is_some(){EXTENDED_FIELD}else{FIELD};
    plain.as_object_mut().ok_or("E_TYPE: Artist timbre model")?.remove(field);
    options.iter().position(|(_,previous)|*previous==plain).ok_or_else(||"E_INTEGRITY: missing non-articulated control".into())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;

    fn plain() -> Value {
        json!({"kind":"ArtistContrast","offset":[0,0,0,0],"levelExponent":0})
    }

    fn coloured() -> Value {
        let mut m = plain();
        m[FIELD] = json!([[0.15, 0.1, -0.1, -0.15], [0.2, 0., 0., -0.2]]);
        m
    }

    #[test]
    fn correlated_gestures_need_joint_fit_and_distinct_excitation() {
        let mut fit = Fit::default();
        let mut singular = Fit::default();
        for i in 0..64 {
            let x = (i % 7) as f64 * 0.1 - 0.3;
            let y = x + (i % 5) as f64 * 0.15;
            fit.add([x, y], [1. + 0.2 * x - 0.15 * y, 0., 0., -x]);
            singular.add([x, 2. * x], [x; 4]);
        }
        let response = fit.estimate().unwrap();
        assert!((response[0][0] - 0.2).abs() < 1e-10);
        assert!((response[1][0] + 0.15).abs() < 1e-10);
        assert!(singular.estimate().is_none());
    }

    #[test]
    fn held_pair_is_not_fitted_and_conflicts_do_not_survive_by_averaging() {
        let cancel = AtomicBool::new(false);
        let mut b = Budget::new(crate::operative::Limits::default(), &cancel);
        let base = Some([[0.; 4]; 2]);
        let mut one = [[0.1; 4]; 2];
        let mut two = [[0.2; 4]; 2];
        one[0][0] = 0.7;
        two[0][0] = 0.6;
        two[1][3] = -0.3;
        let old = coloured();
        for held in [-0.5, 0.9] {
            let rows = [base, Some(one), base, Some(two), base, Some([[held; 4]; 2])].map(|linear|Observation{linear,extended:None});
            let mut candidates = vec![(0., plain()), (0., old.clone())];
            extend(&mut candidates, &rows, 3, &old, &mut json!({}), &mut b).unwrap();
            assert_eq!(candidates.len(), 3);
            assert_eq!(candidates[2].1, old);
            let law = &candidates[1].1[FIELD];
            assert_eq!(law[0][0], LIMIT);
            assert_eq!(law[1][3], 0.);
            assert!((law[0][2].as_f64().unwrap() - 0.15).abs() < 1e-10);
        }
    }

    #[test]
    fn articulation_needs_its_own_gain_without_losing_either_held_axis() {
        let options = || vec![(0., plain()), (0., coloured()), (0., plain())];
        let old = (0.25, Some(0.1), Some(0.1), Some(0.1));
        let baseline = Some([0.3, 0.2]);
        let prior = Some([0.2, 0.1]);
        let select = |tone| super::super::choose(
            options(), vec![old; 3], json!({"articulation":{}}), &[], true, true,
            Some([baseline,tone,prior].map(|linear|Errors{linear,extended:None}).to_vec()),
        );
        assert!(select(None).is_err());
        assert!(select(Some([0.1, 0.15])).is_err());
        let (model, assessment) = select(Some([0.1, 0.1])).unwrap();
        assert_eq!(model, coloured());
        assert_eq!(assessment["alternatives"][1]["withoutArticulation"], 0);
        assert_eq!(assessment["articulation"]["selected"], true);
    }

    #[test]
    fn stereo_render_follows_new_material_and_rejects_bad_laws() {
        let cancel = AtomicBool::new(false);
        let mut b = Budget::new(crate::operative::Limits::default(), &cancel);
        let mut bad = coloured();
        bad[FIELD][1][2] = json!(0.36);
        assert!(Clock::new(&bad, 8_000, 1.).is_err());
        bad[FIELD] = json!([[0., 0., 0., 0.]]);
        assert!(Clock::new(&bad, 8_000, 1.).is_err());
        let mono = (0..640).map(|i| if i < 160 {0.05} else {0.2}).collect::<Vec<_>>();
        let mut planar = mono.clone();
        planar.extend_from_slice(&mono);
        let wave = json!({"shape":[1,2,640],"values":planar});
        let render = |strength: f64, b: &mut Budget<'_>| {
            super::super::apply(wave.clone(), &json!([{"model":coloured(),"strength":strength}]), 8_000, false, b).unwrap()
        };
        assert_eq!(render(0., &mut b), wave);
        let output = render(1., &mut b);
        let values = output["values"].as_array().unwrap();
        assert_eq!(&values[..640], &values[640..]);
        // The new level at frame 160 cannot change preceding audio,
        // or act before its own complete 80-sample hop is observed.
        for i in 0..240 {
            assert!((values[i].as_f64().unwrap() - mono[i]).abs() < 1e-6);
        }
        assert!(values[319].as_f64().unwrap() > 0.21);
    }
    #[test]fn nonlinear_trajectory_response_uses_independent_excitation_and_held_pair_ablation(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let mut fit=ExtendedFit::default();let mut singular=ExtendedFit::default();
        for i in 0..150{
            let x=(i%11) as f64*0.12-0.60;let y=(i%7) as f64*0.18-0.54;
            let [a,z,u,v]=basis([x,y]);
            fit.add([a,z,u,v],[0.2*a-0.1*z+0.3*u-0.16*v,0.,0.,0.]);
            singular.add(basis([x,x]),[a,0.,0.,0.]);
        }
        let solved=fit.estimate().unwrap();
        for (i,want)in [0.2,-0.1,0.3,-0.16].iter().enumerate(){assert!((solved[i][0]-want).abs()<1e-10);}
        assert!(singular.estimate().is_none());
        let base=Observation{linear:Some([[0.;4];2]),extended:Some([[0.;4];4])};
        let teach=Observation{linear:Some([[0.1;4];2]),extended:Some([[0.15;4];4])};
        let mut variants=vec![(0.,plain())];
        let held=Observation{linear:Some([[0.8;4];2]),extended:Some([[-0.8;4];4])};
        extend(&mut variants,&[base,teach,base,teach,base,held],3,&Value::Null,&mut json!({}),&mut b).unwrap();
        assert_eq!(variants.len(),3);
        assert!(variants[2].1.get(EXTENDED_FIELD).is_some());
        assert_eq!(variants[2].1[EXTENDED_FIELD][2][0],0.15);
        assert_eq!(ablation(&variants[2].1,&variants[..2]).unwrap(),1);
        let old=Errors{linear:Some([0.3,0.2]),extended:Some([0.4,0.2,0.3,0.5])};
        let gain=Errors{linear:Some([0.3,0.2]),extended:Some([0.4,0.2,0.1,0.4])};
        let only_linear=Errors{linear:Some([0.1,0.1]),extended:Some([0.3,0.1,0.3,0.5])};
        let sacrifice=Errors{linear:Some([0.4,0.2]),extended:Some([0.4,0.2,0.1,0.4])};
        assert!(own_benefit(&variants[2].1,gain,old));
        assert!(!own_benefit(&variants[2].1,only_linear,old));
        assert!(!own_benefit(&variants[2].1,sacrifice,old));
        assert!(!own_benefit(&variants[2].1,Errors{linear:gain.linear,extended:None},old));
        // New causal waveform changes only after an observed hop; never
        // replay a teaching recording's event time or sample values.
        let mut v1=Clock::new(&variants[1].1,8000,1.).unwrap().unwrap();
        let mut v2=Clock::new(&variants[2].1,8000,1.).unwrap().unwrap();
        let mut distinct=false;
        for i in 0..640{
            let x=if i<160{0.05}else if i<320{0.2}else{0.07};
            let a=v1.sample(x);let z=v2.sample(x);
            if i<240{assert_eq!(a,z);}else if a!=z{distinct=true;}
        }
        assert!(distinct);
    }

}
