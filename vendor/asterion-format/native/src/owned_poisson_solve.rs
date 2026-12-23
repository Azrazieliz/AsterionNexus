//! Sparse FEM assembly and symmetric multigrid-preconditioned conjugate
//! gradients. Boundary/free-space Dirichlet unknowns are eliminated exactly.
//! Held-out depth values enter only the final frozen-field measurement.
use super::*;
use tree::{Tree,Grid};
struct Sparse{rows:Vec<Vec<(usize,f64)>>,diagonal:Vec<f64>,damping:f64}
impl Sparse{
    fn from_rows(rows:Vec<BTreeMap<usize,f64>>,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mut count_=0usize;let mut diagonal=Vec::new();let mut out=Vec::new();let mut bound=0f64;
        for(i,row)in rows.into_iter().enumerate(){b.charge(row.len()as u64+1,c)?;
            let row=row.into_iter().filter(|(_,v)|*v!=0.).collect::<Vec<_>>();count_=count_.checked_add(row.len()).ok_or("E_LIMIT: actual sparse field matrix")?;
            if row.len()>p.stencil||count_>p.nonzeros{return Err("E_LIMIT: complete bounded-stencil Poisson matrix".into());}
            let d=row.iter().find(|(j,_)|*j==i).map(|(_,v)|*v).filter(|x|x.is_finite()&&*x>0.).ok_or("E_SINGULAR: positive screened Poisson diagonal")?;
            let absolute=row.iter().try_fold(0.,|sum,(_,v)|finite(sum+v.abs()))?;bound=bound.max(absolute/d);diagonal.push(d);out.push(row);
        }
        if !bound.is_finite()||bound<=0.{return Err("E_NUMERIC: bounded positive Poisson smoother".into());}
        Ok(Self{rows:out,diagonal,damping:1./(1.+bound)})
    }
    fn product(&self,x:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        if x.len()!=self.rows.len(){return Err("E_INVARIANT: complete Poisson matrix vector".into());}
        let mut out=Vec::with_capacity(x.len());for row in &self.rows{b.charge((row.len()*3+1)as u64,c)?;out.push(accurate_sum(row.iter().map(|(j,v)|*v*x[*j]))?);}Ok(out)
    }
    fn residual(&self,x:&[f64],rhs:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{let product=self.product(x,b,c)?;rhs.iter().zip(product).map(|(a,z)|finite(*a-z)).collect()}
    fn smooth(&self,x:&mut[f64],rhs:&[f64],sweeps:usize,b:&mut Budget,c:&AtomicBool)->Result<()> {
        for _ in 0..sweeps{let residual=self.residual(x,rhs,b,c)?;b.charge((x.len()*4)as u64,c)?;
            for i in 0..x.len(){x[i]=finite(x[i]+self.damping*residual[i]/self.diagonal[i])?;}}
        Ok(())
    }
}
fn accurate_sum(values:impl Iterator<Item=f64>)->Result<f64>{let(mut sum,mut correction)=(0.,0.);for value in values{let add=value-correction;let next=sum+add;correction=(next-sum)-add;sum=next;}finite(sum)}
fn scalar_product(a:&[f64],z:&[f64],b:&mut Budget,c:&AtomicBool)->Result<f64>{b.charge((a.len()*4)as u64,c)?;accurate_sum(a.iter().zip(z).map(|(a,z)|a*z))}
fn magnitude(a:&[f64],b:&mut Budget,c:&AtomicBool)->Result<f64>{b.charge(a.len()as u64,c)?;finite(a.iter().fold(0f64,|s,x|s.hypot(*x)))}
fn insert(rows:&mut[BTreeMap<usize,f64>],i:usize,j:usize,value:f64,p:&Policy)->Result<()> {
    let row=&mut rows[i];let current=row.entry(j).or_insert(0.);*current=finite(*current+value)?;
    if row.len()>p.stencil{return Err("E_LIMIT: actual Poisson node stencil exceeds its bound".into());}Ok(())
}
struct Level{matrix:Sparse,parents:Option<Vec<usize>>}
fn hierarchy(matrix:Sparse,keys:Vec<[u32;3]>,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Vec<Level>>{
    let mut levels=vec![Level{matrix,parents:None}];let mut keys=keys;let mut width=2u32;
    while levels.len()<p.levels&&keys.len()>8{
        let mut grouped=BTreeMap::<[u32;3],usize>::new();let mut parents=Vec::with_capacity(keys.len());let mut coarse_keys=Vec::new();
        for key in &keys{b.charge(8,c)?;let coarse=key.map(|v|v/width);let next=grouped.len();let parent=*grouped.entry(coarse).or_insert(next);if parent==coarse_keys.len(){coarse_keys.push(coarse.map(|v|v*width));}parents.push(parent);}
        if grouped.len()>=keys.len(){width=width.checked_mul(2).ok_or("E_LIMIT: actual geometric multigrid aggregation")?;continue;}
        let mut rows=vec![BTreeMap::new();grouped.len()];let previous=&levels.last().ok_or("E_INVARIANT: Poisson hierarchy")?.matrix;
        let mut upper=BTreeMap::<(usize,usize),f64>::new();for(i,row)in previous.rows.iter().enumerate(){b.charge((row.len()*4+1)as u64,c)?;for &(j,value)in row{if j<i{continue;}
            let a=parents[i];let z=parents[j];let key=if a<z{(a,z)}else{(z,a)};let factor=if a==z&&i!=j{2.}else{1.};let entry=upper.entry(key).or_insert(0.);*entry=finite(*entry+factor*value)?;
            if upper.len()>p.nonzeros{return Err("E_LIMIT: actual Galerkin sparse assembly".into());}
        }}for((a,z),value)in upper{insert(&mut rows,a,z,value,p)?;if a!=z{insert(&mut rows,z,a,value,p)?;}}
        let coarse=Sparse::from_rows(rows,p,b,c)?;levels.last_mut().ok_or("E_INVARIANT: Poisson hierarchy")?.parents=Some(parents);levels.push(Level{matrix:coarse,parents:None});keys=coarse_keys;
        width=width.checked_mul(2).ok_or("E_LIMIT: actual multigrid spatial scale")?;
    }
    Ok(levels)
}
fn cycle(levels:&[Level],index:usize,rhs:&[f64],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let level=&levels[index];let mut x=vec![0.;rhs.len()];
    if let Some(parents)=&level.parents{level.matrix.smooth(&mut x,rhs,p.smoothing,b,c)?;let residual=level.matrix.residual(&x,rhs,b,c)?;let mut coarse_rhs=vec![0.;levels[index+1].matrix.rows.len()];
        for(i,value)in residual.into_iter().enumerate(){b.charge(2,c)?;coarse_rhs[parents[i]]=finite(coarse_rhs[parents[i]]+value)?;}
        let coarse=cycle(levels,index+1,&coarse_rhs,p,b,c)?;for(i,value)in x.iter_mut().enumerate(){b.charge(2,c)?;*value=finite(*value+coarse[parents[i]])?;}
        level.matrix.smooth(&mut x,rhs,p.smoothing,b,c)?;
    }else{level.matrix.smooth(&mut x,rhs,p.coarse_sweeps,b,c)?;}Ok(x)
}

pub(super) struct Solution{pub values:Vec<f64>,pub report:Value}
impl Solution{
    pub fn retained(&self,grid:&Grid)->Value{json!({"schema":"asterion.screened-poisson-field/1","coordinates":"normalized owned domain cube","latticeExtent":grid.extent,
        "nodes":grid.keys,"values":self.values,"tetrahedra":grid.tetrahedra.iter().map(|t|t.nodes).collect::<Vec<_>>(),"fixedZero":grid.fixed,
        "representation":"auxiliary reconstructed potential; accepted output remains the actual explicit mesh"})}
}
fn field(tree:&Tree,samples:&[Sample],target:f64,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Vec<Point>>{
    let mut vectors=vec![[0.;3];tree.cells.len()];let mut density=vec![0.;tree.cells.len()];
    for sample in samples.iter().filter(|s|!s.heldout){let leaf=tree.locate(sample.point,b,c)?;let h=tree.cells[leaf].width as f64/tree.extent as f64;
        let radius=(h*1.75).max(target*p.support_scale).max(sample.sigma*p.resolution_sigma);let leaves=tree.support(sample.point,radius,p.support,b,c)?;
        let mut supported=false;for cell in leaves{b.charge(48,c)?;let cell_=&tree.cells[cell];let center:Point=std::array::from_fn(|i|(cell_.origin[i]as f64+cell_.width as f64*0.5)/tree.extent as f64);
            let r=norm(sub(center,sample.point))/radius;if r>=1.{continue;}let kernel=(1.-r*r).powi(2);let weight=sample.area*sample.weight*kernel;
            density[cell]=finite(density[cell]+weight)?;vectors[cell]=add(vectors[cell],scale(sample.normal,-weight*p.normal_scale/(2.*radius)));supported=true;
        }if !supported{return Err("E_RESOLUTION: oriented sample has no actual vector-field support".into());}
    }
    for &cell in &tree.leaves{b.charge(4,c)?;if density[cell]>0.{vectors[cell]=scale(vectors[cell],1./density[cell]);}if vectors[cell].iter().any(|x|!x.is_finite()){return Err("E_NUMERIC: finite normalized normal field".into());}}
    Ok(vectors)
}
fn sample_metric(tree:&Tree,grid:&Grid,values:&[f64],samples:&[Sample],heldout:bool,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut rows=Vec::new();let(mut squared,mut weight)=(0.,0.);
    for sample in samples.iter().filter(|v|v.heldout==heldout){let(element,phi)=grid.locate(tree,sample.point,p.barycentric,b,c)?;let tet=&grid.tetrahedra[element];b.charge(32,c)?;
        let potential=accurate_sum((0..4).map(|i|phi[i]*values[tet.nodes[i]]))?;let error=potential-p.iso;let gradient=(0..4).fold([0.;3],|g,i|add(g,scale(tet.gradients[i],values[tet.nodes[i]])));let magnitude=norm(gradient);
        squared=finite(squared+sample.weight*error*error)?;weight+=sample.weight;
        rows.push(json!({"source":sample.source,"pixel":sample.pixel,"position":sample.point,"potential":potential,"potentialResidual":error,
            "linearizedSurfaceDistance":if magnitude>0.{Some(error.abs()/magnitude)}else{None},"normalizedDepthSigma":sample.sigma,
            "distanceScope":"first-order implicit-field residual, not an independently measured mesh Hausdorff distance"}));
    }
    let rms=if weight>0.{Some((squared/weight).sqrt())}else{None};Ok(json!({"count":rows.len(),"potentialRms":rms,"observations":rows,"independentAcceptance":false}))
}

pub(super) fn solve(tree:&Tree,grid:&Grid,samples:&[Sample],target:f64,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Solution>{
    let vectors=field(tree,samples,target,p,b,c)?;let mut unknown=vec![None;grid.points.len()];let mut keys=Vec::new();for(i,fixed)in grid.fixed.iter().enumerate(){b.charge(1,c)?;if !fixed{unknown[i]=Some(keys.len());keys.push(grid.keys[i]);}}
    if keys.is_empty(){return Err("E_CONFLICT: observed free space leaves no admissible solid field unknowns".into());}
    let mut rows=vec![BTreeMap::new();keys.len()];let mut rhs=vec![0.;keys.len()];
    for tet in &grid.tetrahedra{b.charge(128,c)?;let v=vectors[tet.cell];for i in 0..4{if let Some(a)=unknown[tet.nodes[i]]{
        rhs[a]=finite(rhs[a]+tet.volume*dot(v,tet.gradients[i]))?;
        for j in i..4{if let Some(z)=unknown[tet.nodes[j]]{let value=tet.volume*dot(tet.gradients[i],tet.gradients[j]);insert(&mut rows,a,z,value,p)?;if a!=z{insert(&mut rows,z,a,value,p)?;}}}
    }}}
    let mut screen_terms=Vec::new();
    for sample in samples.iter().filter(|v|!v.heldout){let(index,phi)=grid.locate(tree,sample.point,p.barycentric,b,c)?;let tet=&grid.tetrahedra[index];let h=tree.cells[tet.cell].width as f64/tree.extent as f64;
        let weight=finite(p.screen*sample.area*sample.weight/h)?;if weight<=0.{return Err("E_NUMERIC: positive weighted screen constraint".into());}
        if (0..4).all(|i|phi[i]==0.||unknown[tet.nodes[i]].is_none()){return Err("E_CONFLICT: observed free space contradicts a screened surface sample at the admitted resolution".into());}
        for i in 0..4{if let Some(a)=unknown[tet.nodes[i]]{b.charge(24,c)?;rhs[a]=finite(rhs[a]+weight*p.iso*phi[i])?;
            for j in i..4{if let Some(z)=unknown[tet.nodes[j]]{let value=weight*phi[i]*phi[j];insert(&mut rows,a,z,value,p)?;if a!=z{insert(&mut rows,z,a,value,p)?;}}}
        }}screen_terms.push((index,phi,weight));
    }
    let matrix=Sparse::from_rows(rows,p,b,c)?;let levels=hierarchy(matrix,keys,p,b,c)?;let matrix=&levels[0].matrix;let mut x=vec![0.;rhs.len()];let mut residual=rhs.clone();
    let initial=magnitude(&rhs,b,c)?;let threshold=p.absolute_residual.max(initial*p.residual);let mut residual_norm=initial;let mut z=cycle(&levels,0,&residual,p,b,c)?;let mut direction=z.clone();let mut rho=scalar_product(&residual,&z,b,c)?;
    let mut iterations=0;
    for iteration in 0..p.iterations{if residual_norm<=threshold{break;}if rho<=0.{return Err("E_NUMERIC: positive multigrid-preconditioned residual".into());}
        let q=matrix.product(&direction,b,c)?;let curvature=scalar_product(&direction,&q,b,c)?;if curvature<=0.{return Err("E_SINGULAR: screened Poisson positive curvature".into());}let alpha=finite(rho/curvature)?;
        for(i,value)in x.iter_mut().enumerate(){b.charge(3,c)?;*value=finite(*value+alpha*direction[i])?;}
        // Recompute from the actual complete matrix, so a drifting recursive
        // residual cannot satisfy a convergence gate by itself.
        residual=matrix.residual(&x,&rhs,b,c)?;residual_norm=magnitude(&residual,b,c)?;iterations=iteration+1;if residual_norm<=threshold{break;}
        z=cycle(&levels,0,&residual,p,b,c)?;let next=scalar_product(&residual,&z,b,c)?;if next<=0.{return Err("E_NUMERIC: multigrid residual lost positive definiteness".into());}let beta=finite(next/rho)?;
        for(i,value)in direction.iter_mut().enumerate(){b.charge(3,c)?;*value=finite(z[i]+beta*(*value))?;}rho=next;
    }
    if residual_norm>threshold{return Err("E_INCOMPLETE: actual full screened Poisson matrix residual exceeds its convergence bound".into());}
    let values=unknown.iter().map(|i|i.map_or(0.,|i|x[i])).collect::<Vec<_>>();let mut energy=0.;for tet in &grid.tetrahedra{b.charge(48,c)?;
        let gradient=(0..4).fold([0.;3],|g,i|add(g,scale(tet.gradients[i],values[tet.nodes[i]])));let error=sub(gradient,vectors[tet.cell]);energy=finite(energy+tet.volume*dot(error,error))?;}
    let mut screening=0.;for(index,phi,weight)in screen_terms{b.charge(12,c)?;let potential=accurate_sum((0..4).map(|i|phi[i]*values[grid.tetrahedra[index].nodes[i]]))?;screening=finite(screening+weight*(potential-p.iso).powi(2))?;}
    let fit=sample_metric(tree,grid,&values,samples,false,p,b,c)?;let heldout=sample_metric(tree,grid,&values,samples,true,p,b,c)?;
    if fit["potentialRms"].as_f64().is_none_or(|r|r>p.fit_rms)||heldout["potentialRms"].as_f64().is_some_and(|r|r>p.heldout_rms){return Err("E_UNACCEPTED: frozen potential disagrees with actual fitting or held-out depth observations".into());}
    Ok(Solution{values,report:json!({"solver":"symmetric-spatial-aggregation-multigrid-preconditioned-conjugate-gradients","iterations":iterations,
        "relativeResidual":if initial>0.{residual_norm/initial}else{0.},"absoluteResidual":residual_norm,"residualRecomputedFromActualMatrix":true,
        "unknowns":rhs.len(),"levels":levels.iter().map(|l|json!({"unknowns":l.matrix.rows.len(),"nonzeros":l.matrix.rows.iter().map(|r|r.len()).sum::<usize>(),"smoothingDamping":l.matrix.damping})).collect::<Vec<_>>(),
        "gradientEnergy":energy,"screeningEnergy":screening,"objective":energy+screening,"fit":fit,"heldout":heldout,
        "heldoutUsedForFitOrSpatialRefinement":false,"freeSpace":grid.free_cells,"numericEvidenceScope":"actual frozen numerical fit; no independent visual/canonical acceptance"})})
}
