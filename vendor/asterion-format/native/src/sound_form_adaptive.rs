//! Causal adaptation of abstract, self-authored acoustic directions. Recent
//! phrase behaviour can differ from the whole work. Treat discounted clocks
//! as competing probabilistic experts, score their one-step predictions
//! before updating, and retain the established predictor unless the past
//! itself has earned a likelihood gain. No audio, notes or imported score.
const N:usize=12;
const PRIOR:[f64;3]=[0.6,0.2,0.2];
const DECAY:[f64;2]=[0.98,0.9];
#[derive(Clone,Copy,Default)]struct Count{value:f64,at:u64}
impl Count{
    fn current(self,at:u64,decay:f64)->f64{self.value*decay.powf(at.saturating_sub(self.at)as f64)}
    fn add(&mut self,at:u64,decay:f64){self.value=self.current(at,decay)+1.;self.at=at;}
}
struct Clock{decay:f64,marginal:[Count;N],first:Vec<[Count;N]>,second:Vec<[Count;N]>}
impl Clock{
    fn new(decay:f64)->Self{Self{decay,marginal:[Count::default();N],first:vec![[Count::default();N];N],second:vec![[Count::default();N];N*N]}}
    fn predict(&self,at:u64,last:usize,older:Option<usize>)->[f64;N]{
        let at=at.saturating_sub(1); // before the next observation decays counts
        let mut m=self.marginal.map(|n|n.current(at,self.decay)+1.);let sum=m.iter().sum::<f64>();for p in &mut m{*p/=sum;}
        let one=self.first[last].map(|n|n.current(at,self.decay));let support=one.iter().sum::<f64>();
        let first:[f64;N]=std::array::from_fn(|i|(one[i]+4.*m[i])/(support+4.));
        let two=older.map(|a|self.second[a*N+last].map(|n|n.current(at,self.decay))).unwrap_or([0.;N]);let support=two.iter().sum::<f64>();
        std::array::from_fn(|i|(two[i]+4.*first[i])/(support+4.))
    }
    fn add(&mut self,at:u64,now:usize,last:Option<usize>,older:Option<usize>){
        self.marginal[now].add(at,self.decay);
        if let Some(a)=last{self.first[a][now].add(at,self.decay);if let Some(z)=older{self.second[z*N+a][now].add(at,self.decay);}}
    }
}
pub(super) struct Adaptive{clocks:[Clock;2],weights:[f64;3],at:u64,compared:u64,base_loss:f64,mix_loss:f64}
impl Adaptive{
    // Two clock states, heap-backed. Every history visit evaluates at most
    // two 12-state distributions and updates exactly six decaying counters.
    pub(super) const MEMORY:u64=2*(12+12*12+12*12*12)*16+4096;
    pub(super) const WORK_PER_OBSERVATION:u64=22000;
    pub(super) fn new()->Self{Self{clocks:DECAY.map(Clock::new),weights:PRIOR,at:0,compared:0,base_loss:0.,mix_loss:0.}}
    fn experts(&self,base:[f64;N],last:usize,older:Option<usize>)->[[f64;N];3]{
        [base,self.clocks[0].predict(self.at,last,older),self.clocks[1].predict(self.at,last,older)]
    }
    fn mixture(&self,experts:&[[f64;N];3])->[f64;N]{std::array::from_fn(|i|(0..3).map(|k|self.weights[k]*experts[k][i]).sum())}
    pub(super) fn add(&mut self,now:Option<usize>,last:Option<usize>,older:Option<usize>,base:Option<[f64;N]>){
        if let Some(y)=now{
            if let (Some(a),Some(p))=(last,base){
                let experts=self.experts(p,a,older);let mixed=self.mixture(&experts);
                self.base_loss-=p[y].ln();self.mix_loss-=mixed[y].ln();self.compared+=1;
                let next=self.weights;let sum=(0..3).map(|k|next[k]*experts[k][y]).sum::<f64>();
                if sum>0.{self.weights=std::array::from_fn(|k|0.995*next[k]*experts[k][y]/sum+0.005*PRIOR[k]);}
            }
            for clock in &mut self.clocks{clock.add(self.at,y,last,older);}
        }
        // Missing/unsupported directions consume elapsed position, not
        // examples, and the calling history breaks the lexical transition.
        self.at=self.at.saturating_add(1);
    }
    pub(super) fn benefit(&self)->f64{self.base_loss-self.mix_loss}
    pub(super) fn compared(&self)->u64{self.compared}
    pub(super) fn weights(&self)->[f64;3]{self.weights}
    pub(super) fn prediction(&self,base:[f64;N],last:usize,older:Option<usize>)->Option<[f64;N]>{
        // Earn at least a two-to-one likelihood advantage on strictly
        // preceding causal comparisons before changing the next decision.
        (self.benefit()>=std::f64::consts::LN_2).then(||self.mixture(&self.experts(base,last,older)))
    }
    #[cfg(test)]pub(super) fn exploratory(&self,base:[f64;N],last:usize,older:Option<usize>)->[f64;N]{self.mixture(&self.experts(base,last,older))}
}
