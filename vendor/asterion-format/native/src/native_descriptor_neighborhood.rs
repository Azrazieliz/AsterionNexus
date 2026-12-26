//! Exact angular neighborhood search using conservative coordinate
//! envelopes. No approximate nearest-neighbor recall promise, no fixed
//! roster bound and no loss of distinct source/class eligibility.
use super::{Budget,Result,dot};
use std::sync::atomic::AtomicBool;

pub(super) type Row<'a>=(&'a str,&'a str,Vec<f64>);
struct Node<'a>{
    min:Vec<f64>,max:Vec<f64>,
    uniform_class:Option<&'a str>,uniform_source:Option<&'a str>,
    children:Option<(Box<Node<'a>>,Box<Node<'a>>)>,leaves:Vec<usize>,
}
impl<'a> Node<'a>{
    fn build(rows:&[Row<'a>],mut indices:Vec<usize>,d:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        b.reserve(d as u64*16+128)?;
        let mut min=vec![f64::INFINITY;d];let mut max=vec![f64::NEG_INFINITY;d];
        let first=&rows[indices[0]];let mut uniform_class=Some(first.0);let mut uniform_source=Some(first.1);
        for &i in &indices{
            let row=&rows[i];b.charge(d as u64+1,c)?;
            if uniform_class!=Some(row.0){uniform_class=None;}
            if uniform_source!=Some(row.1){uniform_source=None;}
            for (j,&v)in row.2.iter().enumerate(){min[j]=min[j].min(v);max[j]=max[j].max(v);}
        }
        let axis=(0..d).max_by(|&a,&z|(max[a]-min[a]).total_cmp(&(max[z]-min[z]))).ok_or("E_SHAPE: angular search extent")?;
        // This is a leaf storage tuning parameter, not a limit on
        // learned coordinates or matches. Every leaf retains every row.
        let children=if indices.len()>8&&max[axis]>min[axis]{
            let n=indices.len();b.charge((n as u64).checked_mul(u64::from(usize::BITS-(n-1).leading_zeros())+1).ok_or("E_LIMIT: angular tree ordering")?,c)?;
            indices.sort_unstable_by(|&a,&z|rows[a].2[axis].total_cmp(&rows[z].2[axis]).then_with(||a.cmp(&z)));
            let right=indices.split_off(n/2);
            let left=std::mem::take(&mut indices);
            Some((Box::new(Self::build(rows,left,d,b,c)?),Box::new(Self::build(rows,right,d,b,c)?)))
        }else{None};
        Ok(Self{min,max,uniform_class,uniform_source,children,leaves:indices})
    }
    fn bound(&self,x:&[f64],b:&mut Budget,c:&AtomicBool)->Result<f64>{
        b.charge(x.len()as u64,c)?;
        let(mut sum,mut magnitude)=(0.,0.);
        for (j,&v)in x.iter().enumerate(){let n=v*if v>=0.{self.max[j]}else{self.min[j]};sum+=n;magnitude+=n.abs();}
        // Inflate by a conservative accumulation/multiplication error
        // envelope. Borderline scores always descend to actual dot
        // evaluations, preserving exact ties. Unit finite inputs only.
        let slack=f64::EPSILON*(x.len()as f64+2.)*8.*(1.+magnitude);
        Ok((sum+slack).clamp(-1.,1.))
    }
    fn visit(&self,rows:&[Row<'a>],query:&Row<'a>,upper:f64,best:&mut (Option<f64>,Option<f64>),b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(1,c)?;
        if self.uniform_source==Some(query.1){return Ok(());}
        let same_possible=self.uniform_class.is_none_or(|id|id==query.0)&&best.0.is_none_or(|v|upper>=v);
        let other_possible=self.uniform_class.is_none_or(|id|id!=query.0)&&best.1.is_none_or(|v|upper>=v);
        if !same_possible&&!other_possible{return Ok(());}
        if let Some((left,right))=&self.children{
            let a=left.bound(&query.2,b,c)?;let z=right.bound(&query.2,b,c)?;
            if a>=z{left.visit(rows,query,a,best,b,c)?;right.visit(rows,query,z,best,b,c)?;}
            else{right.visit(rows,query,z,best,b,c)?;left.visit(rows,query,a,best,b,c)?;}
        }else{
            for &i in &self.leaves{
                let row=&rows[i];if row.1==query.1{continue;}
                let same=row.0==query.0;if (same&&!same_possible)||(!same&&!other_possible){continue;}
                b.charge(query.2.len()as u64+1,c)?;
                let score=dot(&query.2,&row.2);let slot=if same{&mut best.0}else{&mut best.1};
                *slot=Some(slot.map_or(score,|prior|prior.max(score)));
            }
        }
        Ok(())
    }
}
/// One immutable numerical representation per fit original. The tree
/// contains only references plus conservative bounds; no duplicated point
/// coordinates. Queries exclude every aperture of the same original.
pub(super) fn all(rows:&[Row<'_>],b:&mut Budget,c:&AtomicBool)->Result<Vec<(Option<f64>,Option<f64>)>>{
    if rows.is_empty(){return Ok(Vec::new());}
    let d=rows[0].2.len();
    let n=rows.len()as u64;
    let extent=n.checked_mul(32).ok_or("E_LIMIT: angular results")?;
    b.reserve(extent)?;
    // Reserve for replacement index vectors during balanced partitioning.
    // Avoid allocating an index that cannot fit the caller's actual grant;
    // a streaming scan remains exactly equivalent.
    let tree_extent=n.checked_mul(d as u64*32+288).ok_or("E_LIMIT: angular search storage")?;
    if tree_extent>b.max_bytes.saturating_sub(b.live_bytes){return streaming(rows,b,c);}
    b.with_live_scope(|b|{
        b.reserve(n*16)?;
        let tree=Node::build(rows,(0..rows.len()).collect(),d,b,c)?;
        let mut out=Vec::new();
        for row in rows{
            let upper=tree.bound(&row.2,b,c)?;
            let mut best=(None,None);
            tree.visit(rows,row,upper,&mut best,b,c)?;out.push(best);
        }
        Ok(out)
    })
}
fn streaming(rows:&[Row<'_>],b:&mut Budget,c:&AtomicBool)->Result<Vec<(Option<f64>,Option<f64>)>>{
    let mut out=Vec::new();for row in rows{
        let(mut same,mut other):(Option<f64>,Option<f64>)=(None,None);
        for candidate in rows{if candidate.1==row.1{continue;}
            b.charge(row.2.len()as u64+1,c)?;
            let value=dot(&row.2,&candidate.2);let slot=if row.0==candidate.0{&mut same}else{&mut other};
            *slot=Some(slot.map_or(value,|prior|prior.max(value)));
        }out.push((same,other));
    }Ok(out)
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_source_disjoint_neighbors_match_streaming_and_prune_separated_roster()->Result<()>{
        let cancel=AtomicBool::new(false);let mut rows=Vec::new();
        let sources=(0..384).map(|i|format!("{i:064x}")).collect::<Vec<_>>();
        let names=["CH1","CH2","CH3","CH4","CH5","CH6","CH7","CH8"];
        for i in 0..384{
            let mut x=vec![0.;8];let id=i%8;x[id]=1.;
            x[(id+1)%8]=(i/8)as f64*0.0001;
            let norm=x.iter().map(|n|n*n).sum::<f64>().sqrt();for v in &mut x{*v/=norm;}
            rows.push((names[id],sources[if i==8{0}else{i}].as_str(),x));
        }
        let mut indexed_budget=Budget::new(1<<24,100_000_000);
        let mut scan_budget=Budget::new(1<<24,100_000_000);
        let indexed=all(&rows,&mut indexed_budget,&cancel)?;
        let scan=streaming(&rows,&mut scan_budget,&cancel)?;
        assert_eq!(indexed,scan);
        assert!(indexed_budget.work<scan_budget.work,"{} >= {}",indexed_budget.work,scan_budget.work);
        let mut small=Budget::new(384*32,100_000_000);
        assert_eq!(all(&rows,&mut small,&cancel)?,scan);
        Ok(())
    }
}

/// Exact index of potentially nonzero learned coordinates. For many fit
/// and held-out projections, immutable anchor envelopes are built once.
/// A node can be skipped only when even its conservative angular upper
/// bound is below every real learned activation boundary it contains.
pub(super) struct SupportTree{
    min:Vec<f64>,max:Vec<f64>,minimum_boundary:f64,
    children:Option<(Box<SupportTree>,Box<SupportTree>)>,leaves:Vec<usize>,
}
impl SupportTree{
    pub(super) fn build(anchors:&[super::Anchor],b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let Some(first)=anchors.first()else{return Ok(None);};
        let n=anchors.len()as u64;let d=first.direction.len();
        let extent=n.checked_mul(d as u64*32+256).ok_or("E_LIMIT: sparse coordinate tree storage")?;
        if extent>b.max_bytes.saturating_sub(b.live_bytes)/2{return Ok(None);}
        b.reserve(n*16)?;
        Ok(Some(Self::node(anchors,(0..anchors.len()).collect(),d,b,c)?))
    }
    fn node(anchors:&[super::Anchor],mut indices:Vec<usize>,d:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        b.reserve(d as u64*16+128)?;
        let mut min=vec![f64::INFINITY;d];let mut max=vec![f64::NEG_INFINITY;d];let mut minimum_boundary=1_f64;
        for &i in &indices{
            let row=&anchors[i];b.charge(d as u64+1,c)?;
            minimum_boundary=minimum_boundary.min(row.boundary);
            for (j,&v)in row.direction.iter().enumerate(){min[j]=min[j].min(v);max[j]=max[j].max(v);}
        }
        let axis=(0..d).max_by(|&a,&z|(max[a]-min[a]).total_cmp(&(max[z]-min[z]))).ok_or("E_SHAPE: sparse coordinate search")?;
        let children=if indices.len()>8&&max[axis]>min[axis]{
            let n=indices.len();b.charge(n as u64*(u64::from(usize::BITS-(n-1).leading_zeros())+1),c)?;
            indices.sort_unstable_by(|&a,&z|anchors[a].direction[axis].total_cmp(&anchors[z].direction[axis]).then_with(||a.cmp(&z)));
            let right=indices.split_off(n/2);let left=std::mem::take(&mut indices);
            Some((Box::new(Self::node(anchors,left,d,b,c)?),Box::new(Self::node(anchors,right,d,b,c)?)))
        }else{None};
        Ok(Self{min,max,minimum_boundary,children,leaves:indices})
    }
    pub(super) fn collect(&self,x:&[f64],anchors:&[super::Anchor],out:&mut super::Sparse,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(x.len()as u64,c)?;
        let(mut sum,mut magnitude)=(0.,0.);
        for(j,&v)in x.iter().enumerate(){let n=v*if v>=0.{self.max[j]}else{self.min[j]};sum+=n;magnitude+=n.abs();}
        let slack=f64::EPSILON*(x.len()as f64+2.)*8.*(1.+magnitude);
        if (sum+slack).clamp(-1.,1.)<=self.minimum_boundary{return Ok(());}
        if let Some((left,right))=&self.children{
            left.collect(x,anchors,out,b,c)?;right.collect(x,anchors,out,b,c)?;
        }else{
            for &i in &self.leaves{
                b.charge(x.len()as u64+1,c)?;
                let a=&anchors[i];let value=(dot(x,&a.direction)-a.boundary).max(0.)*a.gain;
                if value>0.{b.reserve(16)?;out.push((i,value));}
            }
        }
        Ok(())
    }
}
