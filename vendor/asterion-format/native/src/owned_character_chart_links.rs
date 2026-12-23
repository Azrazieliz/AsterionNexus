//! Metered connectivity of already independently observed source charts.
//! The root is a graph identity, not a vote or a replacement authority.
use crate::{owned_inference::Budget,Result};
use std::sync::atomic::AtomicBool;

pub(super) struct ChartLinks{
    parent:Vec<usize>,
    remaining:usize,
}
impl ChartLinks{
    pub(super) fn new(count:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if count==0{return Err("E_BINDING: actual independent chart roster is empty".into());}
        b.reserve(u64::try_from(count)?.checked_mul(std::mem::size_of::<usize>()as u64).ok_or("E_LIMIT: retained original chart links")?)?;
        b.charge(u64::try_from(count)?,c)?;
        let mut parent=Vec::new();parent.try_reserve_exact(count)?;
        parent.extend(0..count);
        Ok(Self{parent,remaining:count})
    }
    fn root(&mut self,mut index:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        if index>=self.parent.len(){return Err("E_BINDING: chart link leaves actual original roster".into());}
        while self.parent[index]!=index{
            b.charge(8,c)?;
            self.parent[index]=self.parent[self.parent[index]];
            index=self.parent[index];
        }
        Ok(index)
    }
    pub(super) fn link(&mut self,first:usize,last:usize,b:&mut Budget,c:&AtomicBool)->Result<()> {
        b.charge(16,c)?;
        let a=self.root(first,b,c)?;let z=self.root(last,b,c)?;
        if a!=z{self.parent[a.max(z)]=a.min(z);self.remaining-=1;}
        Ok(())
    }
    /// Reopen cross-original seams from the actual reversed oriented edges.
    /// No distance join, unknown vertex identity, or face coverage claim
    /// can create a link. Shared-face links remain separate.
    pub(super) fn link_exact_boundaries(&mut self,faces:&[[usize;3]],owners:&[Vec<usize>],
        b:&mut Budget,c:&AtomicBool)->Result<Option<usize>>{
        use std::collections::BTreeMap;
        if faces.len()!=owners.len()||faces.is_empty(){return Ok(None);}
        b.with_live_scope(|b|{
            let mut edges=BTreeMap::<[usize;2],(usize,bool,bool)>::new();
            let mut seams=0usize;
            for (face,&tri) in faces.iter().enumerate(){
                if owners[face].is_empty(){return Ok(None);}
                for corner in 0..3{
                    b.charge(48,c)?;
                    let (a,z)=(tri[corner],tri[(corner+1)%3]);
                    if a==z{return Ok(None);}
                    let key=[a.min(z),a.max(z)];
                    let forward=a<z;
                    if let Some((other,direction,complete))=edges.get_mut(&key){
                        if *complete||*direction==forward||*other==face{return Ok(None);}
                        *complete=true;
                        let prior=&owners[*other];let next=&owners[face];
                        let lookup=u64::from(usize::BITS-next.len().leading_zeros())+1;
                        b.charge(u64::try_from(prior.len())?.checked_mul(lookup)
                            .ok_or("E_LIMIT: actual independent original seam ownership")?,c)?;
                        if prior.iter().all(|owner|next.binary_search(owner).is_err()){
                            self.link(prior[0],next[0],b,c)?;
                            seams=seams.checked_add(1).ok_or("E_LIMIT: actual cross-original measured seams")?;
                        }
                    }else{
                        b.reserve(144)?;
                        edges.insert(key,(face,forward,false));
                    }
                }
            }
            Ok(Some(seams))
        })
    }

    pub(super) fn connected(&self)->bool{self.remaining==1}
}
