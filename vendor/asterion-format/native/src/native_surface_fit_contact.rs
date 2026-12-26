//! Actual contact-driven local correction, not a new inferred contact law.
//! The original triangle universe is reused through every correction round.
//! No image/heldout observation enters the independent geometric predicate.
use super::*;
use crate::native_geometry::Bvh;
pub(super) struct Guard{
    original:Bvh,
    candidate:Bvh,
    faces:Vec<[usize;3]>,
    domains:Vec<usize>,
    vertices:usize,
    scans:usize,freeze:Vec<bool>,
}
impl Guard{
    pub(super) fn new(original:&[V3],faces:&[Face],domains:Vec<usize>,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if faces.len()!=domains.len(){return Err("E_SCOPE: actual component face domain roster".into());}
        b.reserve((faces.len()as u64).checked_mul(std::mem::size_of::<[usize;3]>()as u64).ok_or("E_LIMIT: retained original face incidence")?)?;
        let ids=faces.iter().map(|f|f.vertices).collect::<Vec<_>>();
        let source=|i:usize|Ok(ids[i].map(|v|original[v]));
        let first=Bvh::build(ids.len(),8,source,b,c)?;
        let second=Bvh::build(ids.len(),8,source,b,c)?;
        b.reserve(original.len()as u64)?;let freeze=vec![false;original.len()];
        Ok(Self{original:first,candidate:second,faces:ids,domains,vertices:original.len(),scans:0,freeze})
    }
    pub(super) fn check(&mut self,posed:&[V3],b:&mut Budget,c:&AtomicBool)->Result<Value>{
        if posed.len()!=self.vertices{return Err("E_SCOPE: actual editable contact vertex roster".into());}
        self.freeze.fill(false);let faces=&self.faces;let freeze=&mut self.freeze;
        // Keep the original spatial partition and exact face ordering.
        // Refit only actual triangle coordinates/bounds after each
        // geometric correction; never rebuild the acquired original.
        self.candidate.refit(|i|Ok(faces[i].map(|v|posed[v])),b,c)?;
        self.scans=self.scans.checked_add(1).ok_or("E_LIMIT: actual contact correction scans")?;
        self.original.cross_contact_delta_visit(&self.candidate,faces,&self.domains,&mut |pair,_,b|{
            b.charge(6,c)?;for face in pair{for vertex in faces[face]{freeze[vertex]=true;}}Ok(())
        },b,c)
    }
    pub(super) fn freeze(&self)->&[bool]{&self.freeze}
    pub(super) fn scans(&self)->usize{self.scans}
    pub(super) fn release(self,b:&mut Budget){
        let bytes=self.original.resident_bytes().saturating_add(self.candidate.resident_bytes())
            .saturating_add((self.faces.len()as u64).saturating_mul(std::mem::size_of::<[usize;3]>()as u64))
            .saturating_add(self.vertices as u64);
        drop(self);b.release(bytes);
    }
}
