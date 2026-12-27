//! Disjoint original skin palettes establish independent subject roots.
//! Do not average different actors' locomotion or move unrelated static
//! scene geometry. Missing root evidence carries only its last pose.
use super::*;
pub(super) struct Roots{pub roots:Vec<usize>,pub owner:Vec<usize>,inverse_parent:Vec<Matrix>}
impl Roots{
    pub(super) fn read(rig:&Rig,doc:&gltf::Document,b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        let mut owner=Vec::<usize>::new();let mut roots=Vec::<usize>::new();
        for(i,p)in rig.joint_parents.iter().enumerate(){b.charge(12,c)?;if let Some(p)=p{owner.push(owner[*p]);}else{owner.push(roots.len());roots.push(i);}}
        if roots.len()<2{return Ok(None);}
        let active=rig.order.iter().copied().collect::<BTreeSet<_>>();let mut supported=BTreeSet::new();
        for n in doc.nodes().filter(|n|active.contains(&n.index())){if let Some(skin)=n.skin(){
            let mut subject=None;
            for joint in skin.joints(){b.charge(16,c)?;let Some(j)=rig.joint_index[joint.index()]else{return Ok(None)};let slot=owner[j];
                if subject.is_some_and(|old|old!=slot){return Ok(None);}subject=Some(slot);
            }
            if let Some(s)=subject{supported.insert(s);}
        }}
        if supported.len()!=roots.len(){return Ok(None);}
        let inverse_parent=roots.iter().map(|i|rig.parents[rig.joints[*i]].map_or(Ok(identity()),|p|inverse(rig.rest[p]))).collect::<Result<Vec<_>>>()?;
        b.reserve((roots.len()as u64).checked_mul(256).and_then(|v|v.checked_add((owner.len()as u64).checked_mul(8)?)).ok_or("E_LIMIT: independent skin root roster")?)?;
        Ok(Some(Self{roots,owner,inverse_parent}))
    }
    pub(super) fn initial(&self,rig:&Rig)->Vec<Vec3>{self.roots.iter().map(|i|rig.animated[rig.joints[*i]].unwrap().translation).collect()}
    pub(super) fn desired(&self,slot:usize,rig:&Rig,world:Vec3)->Vec3{
        let parent=self.inverse_parent[slot];let delta:Vec3=std::array::from_fn(|i|(0..3).map(|k|parent[i][k]*world[k]).sum());
        add(rig.animated[rig.joints[self.roots[slot]]].unwrap().translation,delta)
    }
    pub(super) fn advance(&self,slot:usize,current:Vec3,world_increment:Vec3)->Vec3{
        let parent=self.inverse_parent[slot];
        let delta:Vec3=std::array::from_fn(|i|(0..3).map(|k|parent[i][k]*world_increment[k]).sum());
        add(current,delta)
    }
    pub(super) fn update(&self,rig:&Rig,posed:&mut Rig,translation:&[Vec3]){
        for(i,j)in self.roots.iter().enumerate(){let node=rig.joints[*j];posed.animated[node].as_mut().unwrap().translation=translation[i];}
    }
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn opposite_observed_subject_travel_creates_two_portable_tracks_without_shared_wrapper()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<26);
        let a=identity();let z=reconstruct([1.,0.,0.],QID,[1.;3]);
        let l=|translation|Local{translation,rotation:QID,scale:[1.;3]};
        let rig=Rig{scene:0,order:vec![0,1],parents:vec![None,None],locals:vec![a,z],animated:vec![Some(l(ZERO)),Some(l([1.,0.,0.]))],
            joints:vec![0,1],joint_index:vec![Some(0),Some(1)],joint_parents:vec![None,None],rest:vec![a,z],bind_error:0.};
        let subjects=Roots{roots:vec![0,1],owner:vec![0,1],inverse_parent:vec![a,a]};
        let field=(0..16).map(|i|if i%4<2{[0.1,0.]}else{[-0.1,0.]}).collect::<Vec<_>>();
        let laws=json!([{"strength":1.,"model":{"kind":"Motion","fps":1.,"cycle":false,"tracks":[field]}}]);
        let(tracks,travel,witness)=motion_with_response(&rig,&laws,2,1,false,false,None,None,None,None,Some(&subjects),None,None,None,&mut b,&c)?;
        assert!(travel.is_empty());assert_eq!(tracks.len(),2);assert!(tracks.iter().all(|t|t.path=="translation"&&t.node!=usize::MAX));
        let left=tracks.iter().find(|t|t.node==0).unwrap();let right=tracks.iter().find(|t|t.node==1).unwrap();
        assert!((left.values[3]-0.125).abs()<1e-6);assert!((right.values[3]-0.875).abs()<1e-6);
        assert_eq!(witness["independentSkinRootMotion"]["actualRootChannels"],2);Ok(())
    }
    #[test]fn two_occluded_source_roots_recover_opposite_travel_from_exclusive_withheld_branches()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<25);
        let locals=[[-1.5,0.,0.],[0.,1.,0.],[0.,-1.,0.],[1.5,0.,0.],[0.,1.,0.],[0.,-1.,0.]];
        let rest=[[-1.5,0.,0.],[-1.5,1.,0.],[-1.5,-1.,0.],[1.5,0.,0.],[1.5,1.,0.],[1.5,-1.,0.]];
        let matrices=locals.map(|p|reconstruct(p,QID,[1.;3]));
        let parents=vec![None,Some(0),Some(0),None,Some(3),Some(3)];
        let rig=Rig{scene:0,order:(0..6).collect(),parents:parents.clone(),locals:matrices.to_vec(),
            animated:locals.iter().map(|&translation|Some(Local{translation,rotation:QID,scale:[1.;3]})).collect(),
            joints:(0..6).collect(),joint_index:(0..6).map(Some).collect(),joint_parents:parents.clone(),
            rest:rest.iter().map(|&p|reconstruct(p,QID,[1.;3])).collect(),bind_error:0.};
        let roots=Roots{roots:vec![0,3],owner:vec![0,0,0,1,1,1],inverse_parent:vec![identity(),identity()]};
        let label=root_continuation::labels(&parents);let mut posed=rig.clone();let mut local=roots.initial(&rig);
        let mut screen=[[0.15,0.5],[0.15,0.2],[0.15,0.8],[0.85,0.5],[0.85,0.2],[0.85,0.8]];
        let evidence=[None,Some([0.04,0.]),Some([0.04,0.]),None,Some([-0.04,0.]),Some([-0.04,0.])];
        let first=root_continuation::infer_subjects(&posed,&[QID;6],&roots,&label,&evidence,&screen,&rest,4.,None,&mut b,&c)?;
        for (i,continuation) in first.into_iter().enumerate(){let proof=continuation.expect("exclusive actor branches");
            assert!(proof.withheld<proof.baseline&&proof.applied<proof.baseline&&proof.branches==2);
            local[i]=roots.advance(i,local[i],proof.travel);
        }
        assert!((local[0][0]+1.3).abs()<1e-12);assert!((local[1][0]-1.3).abs()<1e-12);
        roots.update(&rig,&mut posed,&local);
        let next=[None,Some([0.06,0.]),Some([0.06,0.]),None,Some([-0.06,0.]),Some([-0.06,0.])];
        let second=root_continuation::infer_subjects(&posed,&[QID;6],&roots,&label,&next,&screen,&rest,4.,None,&mut b,&c)?;
        assert!((second[0].as_ref().unwrap().travel[0]-0.1).abs()<1e-12);assert!((second[1].as_ref().unwrap().travel[0]+0.1).abs()<1e-12);
        // A source region shared by a second skin no longer supports an
        // independent locomotion conclusion for either actor's upper branch.
        screen[4]=screen[1];
        let ambiguous=root_continuation::infer_subjects(&posed,&[QID;6],&roots,&label,&next,&screen,&rest,4.,None,&mut b,&c)?;
        assert!(ambiguous.iter().all(Option::is_none));Ok(())
    }
    #[test]fn independent_subject_motion_preserves_actual_parent_basis_and_stationary_subject(){
        let inv=reconstruct(ZERO,[0.,0.,0.,1.],[0.5,2.,1.]);
        let roots=Roots{roots:vec![0,1],owner:vec![0,1],inverse_parent:vec![inv,identity()]};
        let l=|translation|Local{translation,rotation:QID,scale:[1.;3]};
        let rig=Rig{scene:0,order:vec![0,1],parents:vec![None,None],locals:vec![identity(),identity()],animated:vec![Some(l([1.,1.,0.])),Some(l([3.,0.,0.]))],
            joints:vec![0,1],joint_index:vec![Some(0),Some(1)],joint_parents:vec![None,None],rest:vec![identity(),identity()],bind_error:0.};
        let mut posed=rig.clone();let mut local=roots.initial(&rig);local[0]=roots.desired(0,&rig,[2.,1.,0.]);
        roots.update(&rig,&mut posed,&local);assert_eq!(posed.animated[0].unwrap().translation,[2.,3.,0.]);
        assert_eq!(posed.animated[1].unwrap().translation,[3.,0.,0.]);assert_eq!(rig.animated[0].unwrap().translation,[1.,1.,0.]);
    }
}
