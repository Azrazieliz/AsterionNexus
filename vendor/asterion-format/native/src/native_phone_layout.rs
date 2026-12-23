//! An independent K03 application check on the generated consumer frame.
//! No composition operator, attention map, survey score or issued parameter
//! enters the metric. The reference comes from a separate, booked original
//! and is remeasured from every pixel by the surrounding canvas instrument.
use super::{Budget,Result};
use serde_json::{Value,json};

const SIDE:usize=16;
const N:usize=SIDE*SIDE;
type Channels=[u64;2];

pub(super) struct Frame{
    above:Vec<i64>,left:i64,edges:Vec<Channels>,
}
impl Frame{
    pub(super) fn new(w:usize)->Self{
        Self{above:vec![0;w],left:0,edges:vec![[0;2];N]}
    }

    pub(super) fn record(&mut self,x:usize,y:usize,cell:usize,rgba:&[u8]){
        let light=(54*i64::from(rgba[0])+183*i64::from(rgba[1])+19*i64::from(rgba[2])+128)>>8;
        if x>0{self.edges[cell][0]+=self.left.abs_diff(light);}
        if y>0{self.edges[cell][1]+=self.above[x].abs_diff(light);}
        self.left=light;self.above[x]=light;
    }

    pub(super) fn finish(self,reference:&[[i64;7]],errors:&mut Value,b:&mut Budget<'_>)->Result<()>{
        b.charge(256*N as u64,0)?;
        let truth=reference.iter().map(|r|[r[3]as u64,r[4]as u64]).collect::<Vec<_>>();
        let [structure,drift,order]=compare(&truth,&self.edges)?;
        errors["layoutStructure"]=json!(structure);
        errors["layoutDrift"]=json!(drift);
        errors["layoutOrder"]=json!(order);
        errors["layoutLoss"]=json!((structure+drift+order)/3.);
        Ok(())
    }
}

fn compare(truth:&[Channels],observed:&[Channels])->Result<[f64;3]>{
    if truth.len()!=N||observed.len()!=N{return Err("E_SHAPE: complete directional layout".into())}
    let sum=|v:&[Channels]|v.iter().map(|e|e[0]+e[1]).sum::<u64>();
    let total=sum(truth);let actual=sum(observed);
    if total==0{return Err("E_EVIDENCE: no contrast in independent composition".into())}
    // Contrast-normalization removes gain and global brightness as a route
    // to apparent spatial improvement. Preserve direction within each cell.
    let mut structure=0.;let mut marginal=[[0.;SIDE];2];
    let mut desired=[0u64;16];let mut proposed=[0u64;16];
    for i in 0..N{
        let x=i%SIDE;let y=i/SIDE;let bin=(y/4)*4+x/4;
        for k in 0..2{
            let d=truth[i][k]as f64/total as f64-observed[i][k]as f64/actual.max(1)as f64;
            structure+=d.abs()/2.;marginal[0][x]+=d;marginal[1][y]+=d;
            desired[bin]+=truth[i][k];proposed[bin]+=observed[i][k];
        }
    }
    // Earth mover distance of both full-frame edge marginals. A shift by
    // one cell is cheaper than losing the same support across the frame.
    let mut drift=0.;
    for axis in marginal{
        let mut running=0.0_f64;
        for mass in &axis[..SIDE-1]{running+=mass;drift+=running.abs()/(2*(SIDE-1))as f64;}
    }
    // Relative organization across the 4×4 field. Weight disagreements by
    // the reference's contrast difference; a tie is half a reversal and
    // an indistinguishable reference pair contributes no evidence.
    let mut disagreement=0.;let mut mass=0.;
    for i in 0..16{for j in 0..i{
        let weight=desired[i].abs_diff(desired[j])as f64;
        let target=desired[i].cmp(&desired[j]);let estimate=proposed[i].cmp(&proposed[j]);
        if estimate!=target{disagreement+=if estimate.is_eq(){weight/2.}else{weight};}
        mass+=weight;
    }}
    if mass==0.||desired.iter().filter(|x|**x>0).count()<2{
        return Err("E_EVIDENCE: distinguishable independent layout relationships required".into())
    }
    if actual==0{return Ok([1.;3])}
    Ok([structure.min(1.),drift.min(1.),(disagreement/mass).min(1.)])
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn changing_global_contrast_cannot_pass_as_new_composition(){
        let mut truth=[[0;2];N];truth[0]=[10,12];truth[85]=[3,6];truth[255]=[1,4];
        let amplified=truth.map(|e|[e[0]*2,e[1]*2]);
        assert_eq!(compare(&truth,&amplified).unwrap(),[0.;3]);
        let mut moved=truth;moved.swap(0,255);
        assert!(compare(&truth,&moved).unwrap().iter().all(|x|*x>0.));
        let rotated=truth.map(|e|[e[1],e[0]]);
        assert!(compare(&truth,&rotated).unwrap()[0]>0.);
        assert!(compare(&[[0;2];N],&truth).is_err());
        assert_eq!(compare(&truth,&[[0;2];N]).unwrap(),[1.;3]);
    }
}
