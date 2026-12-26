//! E05 multi-scale time/energy relationships. This representation preserves
//! measured contrasts, contour and recurrence without transcription,
//! recognizable notes, or claims of artistic quality.
use crate::Result;

#[derive(Clone,Copy,Debug,Default)]
pub(crate) struct Cell {
    pub frames:u64,
    pub samples:u64,
    pub power:f64,
    pub derivative_pairs:u64,
    pub derivative_power:f64,
    pub stereo_side:f64,
    pub stereo_joint:f64,
    pub stereo_known:bool,
    pub first_energy:f64,
    pub last_energy:f64,
    pub lowest_energy:f64,
    pub highest_energy:f64,
}
impl Cell {
    pub(crate) fn leaf(frames:u64,samples:u64,power:f64,derivative_pairs:u64,derivative_power:f64,
        stereo_side:f64,stereo_joint:f64,stereo_known:bool)->Self{
        let energy=if samples>0{power/samples as f64}else{0.};
        Self{frames,samples,power,derivative_pairs,derivative_power,stereo_side,stereo_joint,stereo_known,
            first_energy:energy,last_energy:energy,lowest_energy:energy,highest_energy:energy}
    }
    pub(crate) fn merged(a:Self,z:Self)->Self{
        Self{frames:a.frames+z.frames,samples:a.samples+z.samples,power:a.power+z.power,
            derivative_pairs:a.derivative_pairs+z.derivative_pairs,derivative_power:a.derivative_power+z.derivative_power,
            stereo_side:a.stereo_side+z.stereo_side,stereo_joint:a.stereo_joint+z.stereo_joint,
            stereo_known:a.stereo_known&&z.stereo_known,first_energy:a.first_energy,last_energy:z.last_energy,
            lowest_energy:a.lowest_energy.min(z.lowest_energy),highest_energy:a.highest_energy.max(z.highest_energy)}
    }
    fn energy(self)->f64{if self.samples==0{0.}else{self.power/self.samples as f64}}
    fn rough(self)->f64{if self.derivative_pairs>0&&self.energy()>1e-20{
        (self.derivative_power/self.derivative_pairs as f64/(4.*self.energy())).clamp(0.,1.).sqrt()
    }else{0.}}
    fn side(self)->Option<f64>{if self.stereo_known&&self.stereo_joint>1e-20{
        Some((self.stereo_side/(2.*self.stereo_joint)).clamp(0.,1.))
    }else{None}}
}

pub(crate) fn hierarchy_levels(leaves:Vec<Cell>)->Vec<Vec<Cell>>{
    if leaves.is_empty(){return Vec::new();}
    let mut levels=vec![leaves];
    while levels.last().unwrap().len()>1{
        let next=levels.last().unwrap().chunks(2).map(|p|if p.len()==2{Cell::merged(p[0],p[1])}else{p[0]}).collect::<Vec<_>>();
        levels.push(next);
    }
    levels
}

fn digit(x:f64)->char{char::from_digit((x.clamp(0.,1.)*15.).round() as u32,16).unwrap()}
fn signed_transition(a:f64,z:f64)->f64{if a+z>1e-20{(z-a)/(z+a)}else{0.}}

/// Compare actual repeated energy accents, not pitched notes. At least
/// three observed cycles must fit the measured window; otherwise unknown.
/// Return a normalized lag and its centered correlation, not an asserted tempo.
fn recurrence(cells:&[Cell],charge:&dyn Fn(u64)->Result<()>)->Result<Option<(f64,f64)>>{
    if cells.len()<7{return Ok(None);}
    // Accent autocorrelation assumes a regular observed clock. Compacted
    // long history has nonuniform cell durations and cannot claim cadence.
    let shortest=cells.iter().map(|c|c.frames).min().unwrap_or(0);
    if cells.iter().any(|c|c.frames.abs_diff(shortest)>1){return Ok(None);}
    let peak=cells.iter().map(|c|c.energy()).fold(0.,f64::max);
    if peak<=1e-20{return Ok(None);}
    let accents=cells.windows(2).map(|pair|((pair[1].energy()/peak).sqrt()-(pair[0].energy()/peak).sqrt()).max(0.)).collect::<Vec<_>>();
    // A single attack followed by unchanged energy cannot establish a
    // cycle merely because a mostly-flat sequence correlates with itself.
    if accents.iter().filter(|v|**v>0.1).count()<3{return Ok(None);}
    let mean=accents.iter().sum::<f64>()/accents.len() as f64;
    let mut best:Option<(usize,f64)>=None;
    for lag in 2..=accents.len()/3{
        charge((accents.len()-lag) as u64*8)?;
        let(mut aa,mut zz,mut az)=(0f64,0f64,0f64);
        for i in lag..accents.len(){let a=accents[i-lag]-mean;let z=accents[i]-mean;aa+=a*a;zz+=z*z;az+=a*z;}
        if aa<=1e-20||zz<=1e-20{continue;}
        let correlation=(az/(aa*zz).sqrt()).clamp(-1.,1.);
        if correlation>=0.6&&best.is_none_or(|(_,old)|correlation>old+1e-6){best=Some((lag,correlation));}
    }
    Ok(best.map(|(lag,q)|(lag as f64/accents.len()as f64,q)))
}

/// Encode a complete ordered hierarchy using a fixed byte alphabet. Highest
/// scale retains duration-weighted contrast and directional contour; smaller
/// scales retain local sound changes. It is intentionally not an audio codec.
pub(crate) fn encode(levels:&[Vec<Cell>],capacity:usize,charge:&dyn Fn(u64)->Result<()>)->Result<String>{
    let leaves=levels.first().filter(|v|!v.is_empty()).ok_or("E_SHAPE: observed temporal form")?;
    let peak=leaves.iter().map(|c|c.energy()).fold(0.,f64::max);
    let rel=|e:f64|if peak>1e-20{(e/peak).sqrt().clamp(0.,1.)}else{0.};
    let mut text=String::from("F2:");
    for(index,level)in levels.iter().enumerate(){
        if index>0{text.push('/');}
        let mut previous=None;
        for (i,&cell) in level.iter().enumerate(){
            charge(24)?;
            if i>0{text.push(';');}
            let energy=cell.energy();
            text.push(digit(rel(energy)));text.push(digit(cell.rough()));
            text.push(previous.map(|v|digit((signed_transition(v,energy)+1.)*0.5)).unwrap_or('?'));
            text.push(cell.side().map(digit).unwrap_or('?'));
            if index>0{
                // Contrasting halves and sustained directional development
                // differ even when global energy and spectrum are identical.
                text.push(digit(rel(cell.highest_energy)-rel(cell.lowest_energy)));
                text.push(digit((signed_transition(cell.first_energy,cell.last_energy)+1.)*0.5));
            }
            previous=Some(energy);
        }
    }
    text.push_str("#R");
    if let Some((lag,strength))=recurrence(leaves,charge)?{text.push(digit(lag));text.push(digit(strength));}
    else{text.push_str("??");}
    if text.len().checked_add(2).is_none_or(|n|n>capacity){return Err("E_CAPACITY: complete measured Sound hierarchy".into());}
    Ok(text)
}

/// A gain-independent contour comparison at every dyadic time scale. Equal
/// scale weighting prevents a long phrase's many small changes from hiding a
/// wrong macro-accent. This is a relative reference measurement only.
pub(crate) fn contour_distance(base:&[f64],candidate:&[f64],charge:&dyn Fn(u64)->Result<()>)->Result<f64>{
    if base.is_empty()||base.len()!=candidate.len()||base.iter().chain(candidate).any(|x|!x.is_finite()){
        return Err("E_SHAPE: matched temporal contour".into());
    }
    let normalize=|x:&[f64]|{
        let mean=x.iter().sum::<f64>()/x.len()as f64;
        x.iter().map(|v|(*v-mean,1usize)).collect::<Vec<_>>()
    };
    let mut a=normalize(base);let mut z=normalize(candidate);
    let(mut total,mut count)=(0f64,0usize);
    while !a.is_empty(){
        charge(a.len() as u64*12)?;
        let local=a.iter().zip(&z).map(|(x,y)|(x.0-y.0).abs()).sum::<f64>()/a.len()as f64;
        let movement=if a.len()>1{
            a.windows(2).zip(z.windows(2)).map(|(x,y)|((x[1].0-x[0].0)-(y[1].0-y[0].0)).abs()).sum::<f64>()/(a.len()-1)as f64
        }else{0.};
        if a.len()>1{total+=(local+movement)*0.5;count+=1;}
        if a.len()==1{break;}
        let merge=|values:&[(f64,usize)]|values.chunks(2).map(|p|{
            if p.len()==1{p[0]}else{
                let n=p[0].1+p[1].1;
                ((p[0].0*p[0].1 as f64+p[1].0*p[1].1 as f64)/n as f64,n)
            }
        }).collect::<Vec<_>>();
        a=merge(&a);z=merge(&z);
    }
    Ok(total/count.max(1)as f64)
}

/// A bounded causal history of exclusively observed PCM. Recent fixed-clock
/// cells retain articulation. Older adjacent cells merge progressively
/// without forgetting their duration, direction, or occupied source time.
/// Storage depends on admitted history token capacity, not work duration.
#[derive(Clone,Debug)]
pub(crate) struct CausalHistory {
    pub frames:u64,
    pub channels:usize,
    pub cell_frames:u64,
    pub maximum_cells:usize,
    pub cells:Vec<Cell>,
    pub partial:Cell,
    pub last:[f64;2],
}
pub(crate) fn history_cells(capacity:usize)->Option<usize>{
    capacity.checked_sub(12).map(|v|v/16).filter(|v|*v>0)
}
impl CausalHistory {
    pub(crate) fn new(rate:u64,channels:usize,capacity:usize)->Result<Self>{
        if rate==0||!(1..=2).contains(&channels){return Err("E_CLOCK: causal Sound history".into());}
        let maximum_cells=history_cells(capacity).ok_or("E_MODEL: admitted causal Sound history capacity")?;
        Ok(Self{frames:0,channels,cell_frames:(rate/50).max(1),maximum_cells,cells:Vec::new(),partial:Cell::default(),last:[0.;2]})
    }
    fn finish(cell:Cell)->Cell{
        Cell::leaf(cell.frames,cell.samples,cell.power,cell.derivative_pairs,cell.derivative_power,
            cell.stereo_side,cell.stereo_joint,cell.stereo_known)
    }
    fn compact(cells:&mut Vec<Cell>,maximum:usize,charge:&dyn Fn(u64)->Result<()>)->Result<()>{
        while cells.len()>maximum{
            charge((cells.len()as u64).checked_mul(4).ok_or("E_LIMIT: causal history compaction")?)?;
            // Prefer equal-resolution oldest neighbours. A late small bin
            // never displaces older observed time; the coarsest oldest
            // pair is merged if no equal pair exists.
            let i=cells.windows(2).position(|p|p[0].frames==p[1].frames).unwrap_or(0);
            let z=cells.remove(i+1);cells[i]=Cell::merged(cells[i],z);
        }
        Ok(())
    }
    pub(crate) fn append(&mut self,frame:&[f64],charge:&dyn Fn(u64)->Result<()>)->Result<()>{
        if frame.len()!=self.channels||frame.iter().any(|v|!v.is_finite()||v.abs()>1.){
            return Err("E_EVIDENCE: actual causal Sound samples".into());
        }
        charge(24*self.channels as u64)?;
        let p=&mut self.partial;
        p.stereo_known=self.channels==2;
        for(ch,&v)in frame.iter().enumerate(){
            p.power+=v*v;p.samples+=1;
            if self.frames>0{let delta=v-self.last[ch];p.derivative_power+=delta*delta;p.derivative_pairs+=1;}
            self.last[ch]=v;
        }
        if self.channels==2{let l=frame[0];let r=frame[1];p.stereo_side+=(l-r)*(l-r);p.stereo_joint+=l*l+r*r;}
        p.frames+=1;
        self.frames=self.frames.checked_add(1).ok_or("E_LIMIT: causal Sound frame clock")?;
        if p.frames==self.cell_frames{
            self.cells.push(Self::finish(*p));*p=Cell::default();
            Self::compact(&mut self.cells,self.maximum_cells,charge)?;
        }
        Ok(())
    }
    pub(crate) fn descriptor(&self,capacity:usize,charge:&dyn Fn(u64)->Result<()>)->Result<Option<String>>{
        let Some(maximum)=history_cells(capacity)else{return Ok(None);};
        let mut cells=self.cells.clone();
        if self.partial.frames>0{cells.push(Self::finish(self.partial));}
        if cells.is_empty(){return Ok(None);}
        Self::compact(&mut cells,maximum,charge)?;
        // Each compact cell carries its observed duration scale relative
        // to the largest. Older long aggregates cannot masquerade as
        // equally spaced current accent bins.
        let longest=cells.iter().map(|c|c.frames).max().unwrap_or(1) as f64;
        let mut scales=String::from("@");
        let log=longest.max(1.).log2();
        for c in &cells{
            charge(8)?;
            scales.push(digit(if log>0.{(c.frames.max(1) as f64).log2()/log}else{1.}));
        }
        let inner=capacity.checked_sub(scales.len()).ok_or("E_LIMIT: causal history duration scales")?;
        let mut text=encode(&hierarchy_levels(cells),inner,charge)?;
        text.push_str(&scales);
        Ok(Some(text))
    }
}

#[cfg(test)]mod tests{
    use super::*;
    fn cells(values:&[f64])->Vec<Cell>{
        values.iter().map(|v|Cell::leaf(3,3,3.*v*v,2,0.,0.,0.,false)).collect()
    }
    #[test]fn signed_capacity_selection_never_discards_last_measured_cell()->Result<()>{
        for capacity in 28..2048{
            let count=((capacity-14)/14).max(1);
            let data=vec![0.4;count];
            let levels=hierarchy_levels(cells(&data));
            let text=encode(&levels,capacity,&|_|Ok(()))?;
            assert!(text.len()+2<=capacity);
            assert_eq!(levels.last().unwrap()[0].frames,count as u64*3);
        }
        Ok(())
    }
    #[test]fn causal_history_fits_each_admitted_budget_without_losing_elapsed_time()->Result<()>{
        let charge=|_|Ok(());
        for capacity in 28..513{
            let mut state=CausalHistory::new(1000,1,capacity)?;
            for i in 0..1234{state.append(&[if i%80<10{0.8}else{0.1}],&charge)?;}
            let text=state.descriptor(capacity,&charge)?.unwrap();
            assert!(text.len()+2<=capacity);
            assert_eq!(state.cells.iter().map(|c|c.frames).sum::<u64>()+state.partial.frames,1234);
        }
        Ok(())
    }
    #[test]fn causal_history_is_chunk_invariant_and_keeps_all_elapsed_time_with_bounded_cells()->Result<()>{
        let charge=|_|Ok(());
        let mut a=CausalHistory::new(1000,2,128)?;
        let mut z=CausalHistory::new(1000,2,128)?;
        let frames=(0..12345).map(|i|if i%200<20{[0.8,-0.8]}else{[0.1,0.2]}).collect::<Vec<_>>();
        for frame in &frames{a.append(frame,&charge)?;}
        for block in frames.chunks(137){for frame in block{z.append(frame,&charge)?;}}
        assert_eq!(a.descriptor(128,&charge)?,z.descriptor(128,&charge)?);
        assert!(a.cells.len()<=a.maximum_cells);
        assert_eq!(a.cells.iter().map(|c|c.frames).sum::<u64>()+a.partial.frames,a.frames);
        let mut changed=CausalHistory::new(1000,2,128)?;
        for frame in frames.iter().rev(){changed.append(frame,&charge)?;}
        assert_ne!(a.descriptor(128,&charge)?,changed.descriptor(128,&charge)?);
        Ok(())
    }
    #[test]fn hierarchy_recovers_odd_tail_and_distinguishes_accent_and_contour()->Result<()>{
        let charge=|_|Ok(());
        let source=(0..35).map(|i|if i%4==0{0.9}else{0.2}).collect::<Vec<_>>();
        let mut altered=source.clone();altered.sort_by(|a,b|f64::total_cmp(a,b));
        let h=hierarchy_levels(cells(&source));let z=hierarchy_levels(cells(&altered));
        let root=&h.last().unwrap()[0];
        assert_eq!(root.frames,105);
        assert!((root.power-z.last().unwrap()[0].power).abs()<1e-10);
        let form=encode(&h,512,&charge)?;
        let alternate=encode(&z,512,&charge)?;
        assert_ne!(form,alternate);assert!(!form.ends_with("??"));assert!(alternate.ends_with("??"));
        let gain=source.iter().map(|v|v+2.).collect::<Vec<_>>();
        assert!(contour_distance(&source,&gain,&charge)?<1e-12);
        assert!(contour_distance(&source,&altered,&charge)?>0.1);
        Ok(())
    }
}
