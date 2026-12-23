//! Evidence-anchored, local, bounded discrete harmonic continuation. The
//! solver only proposes geometry; original depth/free-space adjudicates it.
use super::*;

pub(super) struct Continuation{
    points:Vec<Point>,
    next:Vec<Point>,
    neighbours:Vec<Vec<usize>>,
    weights:Vec<f64>,
    maximum:f64,
    iteration:usize,
    active_vertices:usize,
    measured_neighbours:usize,
}

impl Continuation{
    pub(super) fn prepare(spec:&Value,baseline:&[Point],faces:&[[usize;3]],anchored:&[bool],
        domain:Domain,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let support=Support{centre:vector(&spec["centreMetres"])?,inner:positive(&spec["fullOffsetRadiusMetres"])?,
            outer:positive(&spec["fixedRimRadiusMetres"])?};
        if support.outer<=support.inner||domain.local(support.centre).iter().any(|v|!v.is_finite()||*v<=0.||*v>=1.){
            return Err("E_SCOPE: registered interior and fixed rim of the generated hidden continuation".into());
        }
        let maximum=positive(&spec["maximumDisplacementMetres"])?;
        b.reserve(u64::try_from(baseline.len())?.checked_mul(192)
            .and_then(|v|v.checked_add(u64::try_from(faces.len()).ok()?.checked_mul(96)?))
            .ok_or("E_LIMIT: actual hidden harmonic mesh adjacency")?)?;
        let mut weights=Vec::with_capacity(baseline.len());
        let mut active_vertices=0;
        for (i,p) in baseline.iter().enumerate(){
            b.charge(32,c)?;
            let w=if anchored[i]{0.}else{support.weight(*p)?};
            if w>0.{active_vertices+=1;}
            weights.push(w);
        }
        if active_vertices==0{return Ok(None);}
        let mut neighbours=vec![Vec::<usize>::new();baseline.len()];
        for f in faces{
            b.charge(24,c)?;
            for k in 0..3{
                let [i,j]=[f[k],f[(k+1)%3]];
                if weights[i]>0.{neighbours[i].push(j);}
                if weights[j]>0.{neighbours[j].push(i);}
            }
        }
        let mut reached=vec![false;baseline.len()];
        let mut in_anchor_frontier=vec![false;baseline.len()];
        let mut pending=Vec::new();
        for (i,row) in neighbours.iter_mut().enumerate(){
            let n=u64::try_from(row.len())?;
            b.charge(n.checked_mul(u64::from(n.checked_ilog2().unwrap_or(0)+1))
                .ok_or("E_LIMIT: actual hidden continuation adjacency order")?,c)?;
            row.sort_unstable();row.dedup();
            for &j in row.iter().filter(|&&j|anchored[j]){
                in_anchor_frontier[j]=true;
                if !reached[i]{pending.push(i);reached[i]=true;}
            }
        }
        let mut visited=0;
        while let Some(i)=pending.pop(){
            b.charge(u64::try_from(neighbours[i].len())?.checked_add(1).ok_or("E_LIMIT: measured hidden support connectivity")?,c)?;
            visited+=1;
            for &j in &neighbours[i]{
                if weights[j]>0.&&!reached[j]{reached[j]=true;pending.push(j);}
            }
        }
        // A geometric rim with no path to a genuinely measured, retained
        // face cannot seed a disconnected inferred patch.
        if visited!=active_vertices{return Ok(None);}
        Ok(Some(Self{points:baseline.to_vec(),next:baseline.to_vec(),neighbours,weights,maximum,iteration:0,
            active_vertices,measured_neighbours:in_anchor_frontier.into_iter().filter(|v|*v).count()}))
    }

    pub(super) fn advance(&mut self,iteration:usize,base:&[Point],b:&mut Budget,c:&AtomicBool)->Result<()>{
        if iteration<self.iteration{return Err("E_INVARIANT: monotone hidden geometry proposal schedule".into());}
        while self.iteration<iteration{
            b.charge(32,c)?;
            for (i,origin) in base.iter().copied().enumerate(){
                b.charge(16,c)?;
                let w=self.weights[i];
                if w==0.{continue;}
                let mut average=[0.;3];
                let neighbours=&self.neighbours[i];
                for &j in neighbours{
                    b.charge(24,c)?;
                    average=add(average,sub(self.points[j],self.points[i]));
                }
                let candidate=add(self.points[i],scale(average,0.5*w/neighbours.len() as f64));
                let delta=sub(candidate,origin);
                let length=finite(norm(delta))?;
                let radius=self.maximum*w;
                let proposed=if length==0.{origin}
                    else if length>radius{add(origin,scale(delta,radius/length))}else{candidate};
                // Cancellation of a sub-ULP edit must never turn it into an
                // out-of-scope motion when the rounded point is re-materialized.
                self.next[i]=if crate::native_geometry::exact_point_radius_order(proposed,origin,radius,b,c)?==std::cmp::Ordering::Greater{
                    self.points[i]
                }else{proposed};
            }
            std::mem::swap(&mut self.next,&mut self.points);
            self.iteration+=1;
        }
        Ok(())
    }

    pub(super) fn into_weights(self)->Vec<f64>{self.weights}

    pub(super) fn point(&self,index:usize)->Point{self.points[index]}

    pub(super) fn report(&self)->Value{
        json!({"method":"fixed-collar-underrelaxed-discrete-harmonic-continuation",
            "activeUnobservedVertices":self.active_vertices,"retainedMeasuredNeighbourVertices":self.measured_neighbours,
            "completedIterations":self.iteration,"selectionOriginalsUsedForProposal":false,"topologyChange":false})
    }
}
