//! Direct independent calibrated ray evidence. Faces crossing a particular
//! camera horizon are witnessed in homogeneous camera coordinates, without
//! synthetic clipped geometry or renumbering source face locators.
use super::{Interval,Matrix,Mesh,Pixel};
use super::super::super::{camera_sign,project,trace_with_uncertainty,Hit,Projected};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

type Homogeneous=[Interval;3];
fn camera_coordinates(matrix:&Matrix,p:[f64;3])->Homogeneous{
    matrix.map(|row|(0..3).fold(Interval::exact(row[3]),|sum,i|
        sum.add(Interval::exact(row[i]).mul(Interval::exact(p[i])))))
}

fn det(p:[Homogeneous;3])->Interval{
    let a=p[1][1].mul(p[2][2]).sub(p[1][2].mul(p[2][1]));
    let z=p[1][0].mul(p[2][2]).sub(p[1][2].mul(p[2][0]));
    let u=p[1][0].mul(p[2][1]).sub(p[1][1].mul(p[2][0]));
    p[0][0].mul(a).sub(p[0][1].mul(z)).add(p[0][2].mul(u))
}

pub(super) struct Chart{
    front_vertices:Vec<Projected>,front_faces:Vec<[usize;3]>,front_originals:Vec<usize>,
    mixed:Vec<(usize,[Homogeneous;3],i8)>,behind:usize,sign:i8,near:f64,front_identity:bool,
}
impl Chart{
    pub(super) fn new(mesh:&Mesh,incidence:&[[usize;3]],matrix:&Matrix,near:f64,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let sign=camera_sign(matrix);
        if sign==0||!near.is_finite()||near<0.{return Err("E_EVIDENCE: invertible signed calibrated Character camera and positive projective near bound".into());}
        b.reserve(u64::try_from(mesh.vertices.len())?.checked_mul(320)
            .and_then(|n|n.checked_add(u64::try_from(incidence.len()).ok()?.checked_mul(480)?))
            .ok_or("E_LIMIT: co-resident exact conventional and homogeneous camera incidence")?)?;
        let mut homogeneous=Vec::new();let mut projected=Vec::new();let mut remap=Vec::new();
        for p in &mesh.vertices{
            b.charge(184,c)?;
            let h=camera_coordinates(matrix,p.xyz);
            if h.iter().any(|v|!v.finite()){return Err("E_EVIDENCE: finite admitted original camera projection".into());}
            homogeneous.push(h);
            let p=project(matrix,p.xyz,near);
            remap.push(p.map(|p|{let index=projected.len();projected.push(p);index}));
        }
        let mut front_faces=Vec::new();let mut front_originals=Vec::new();let mut mixed=Vec::new();let mut behind=0;
        for (face,&triangle) in incidence.iter().enumerate(){
            b.charge(64,c)?;
            if triangle.iter().any(|&i|i>=homogeneous.len()){return Err("E_INTEGRITY: invalid original reconstructed triangle incidence".into());}
            if let [Some(a),Some(z),Some(u)]=triangle.map(|i|remap[i]){
                front_faces.push([a,z,u]);front_originals.push(face);
            }else{
                let h=triangle.map(|i|homogeneous[i]);
                if h.iter().all(|p|p[2].hi<=near){behind+=1;}
                else{mixed.push((face,h,det(h).sign()));}
            }
        }
        let front_identity=front_originals.iter().enumerate().all(|(i,&face)|i==face);
        Ok(Self{front_vertices:projected,front_faces,front_originals,mixed,behind,sign,near,front_identity})
    }

    pub(super) fn trace(&self,rows:&mut BTreeMap<usize,Vec<Pixel<'_>>>,width:usize,height:usize,radius:f64,
        b:&mut Budget,c:&AtomicBool)->Result<()>{
        trace_with_uncertainty(&self.front_vertices,&self.front_faces,self.sign,rows,width,height,radius,b,c)?;
        // The fast front-geometry rasterizer returns local face ordinals;
        // restore original IDs before the mixed-projective blockers enter.
        if !self.front_identity{
            for row in rows.values_mut(){for pixel in row{
                b.charge(12,c)?;
                if let Some(hit)=&mut pixel.nearest{hit.face=self.front_originals[hit.face];}
            }}
        }
        for &(face,vertices,winding) in &self.mixed{
            b.charge(64,c)?;
            for (&y,row) in rows.iter_mut(){for pixel in row{
                b.charge(320,c)?;
                let position=[pixel.x,y].map(|i|{
                    let centre=i as f64+0.5;
                    if radius==0.{Interval::exact(centre)}else{Interval::enclosing(centre-radius,centre+radius)}
                });
                // By subtracting projected pixel coordinates times camera
                // depth, solve the two constraints for barycentric location
                // on the unmodified observed-world triangle. This never
                // divides by a negative or zero per-vertex projective depth.
                let q=vertices.map(|p|[p[0].sub(position[0].mul(p[2])),p[1].sub(position[1].mul(p[2]))]);
                let cross=|a:usize,z:usize|q[a][0].mul(q[z][1]).sub(q[a][1].mul(q[z][0]));
                let weights=[cross(1,2),cross(2,0),cross(0,1)];
                let sum=weights[0].add(weights[1]).add(weights[2]);let sign=sum.sign();
                let positive=weights.iter().any(|v|v.sign()>0);let negative=weights.iter().any(|v|v.sign()<0);
                if positive&&negative||sign!=0&&weights.iter().any(|v|v.sign()==-sign){continue;}
                let low=vertices.iter().map(|p|p[2].lo).fold(f64::INFINITY,f64::min).max(self.near);
                if sign==0||winding==0||weights.iter().any(|v|v.sign()!=sign){pixel.uncertain(low);continue;}
                let barycentric=weights.map(|w|w.div(sum));
                let axial=(0..3).fold(Interval::exact(0.),|acc,i|acc.add(barycentric[i].mul(vertices[i][2])));
                if !axial.finite(){pixel.uncertain(low);continue;}
                if axial.hi<=self.near{continue;}
                if axial.lo<=self.near{pixel.uncertain(low);continue;}
                let coverage=(0..3).fold(0u8,|mask,i|if barycentric[i].lo>0.5{mask|(1<<i)}else{mask});
                pixel.trace(Hit{face,axial,outward:winding==-self.sign,coverage,barycentric});
            }}
        }
        Ok(())
    }

    pub(super) fn receipt(&self)->Value{
        json!({"positiveDepthFaces":self.front_faces.len(),"directHomogeneousRayFaces":self.mixed.len(),
            "outsideOriginalCameraNearFaces":self.behind,"originalFaceIndexPreserved":true})
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    use super::super::{Backprojected,Face};

    #[test]
    fn visible_fragment_of_a_mixed_camera_plane_triangle_keeps_the_original_face_ordinal(){
        let points=[[0.,0.,-1.],[1.,0.,-1.],[0.,1.,-1.],[2.,0.,3.],[0.,2.,3.]];
        let faces=[[0,2,1],[0,3,4]];
        let mesh=Mesh{vertices:points.into_iter().enumerate().map(|(pixel,xyz)|Backprojected{
            xyz,uncertainty:0.,pixel,depth:[xyz[2];2],
        }).collect(),faces:faces.into_iter().map(|vertices|Face{vertices,region:0,complete_fit_cell_depth_bound:0.,complete_fit_rays:0}).collect()};
        let mut rows=BTreeMap::from([(0,vec![Pixel{x:0,depth:[0.9999,1.0001],rgb:None,semantic:None,
            nearest:None,other_lower:f64::INFINITY}])]);
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<25);
        let chart=Chart::new(&mesh,&faces,&[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.]],0.1,&mut b,&cancel).unwrap();
        chart.trace(&mut rows,1,1,1e-6,&mut b,&cancel).unwrap();
        let hit=rows[&0][0].nearest.unwrap();
        assert_eq!(hit.face,1);
        assert!(hit.outward&&hit.axial.lo<1.&&hit.axial.hi>1.);
        assert!(hit.axial.hi-hit.axial.lo<0.001);
        assert_eq!(chart.receipt()["outsideOriginalCameraNearFaces"],1);
        assert_eq!(chart.receipt()["directHomogeneousRayFaces"],1);
    }
}
