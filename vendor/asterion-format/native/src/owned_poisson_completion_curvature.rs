//! Estimate a local second-order continuation from actual visible original
//! positions AND measured normals. The proposed continuation only moves
//! unobserved, anchored patch vertices. Independent first-hit and free-space
//! evidence decides whether any generated candidate can leave proposal state.
use super::*;

struct Observation{point:Point, normal:Point, weight:f64, source:usize}
type Row=[f64;6];

pub(super) struct Model{
    displacements:Vec<Point>,maximum:f64,active:usize,fit_samples:usize,fit_sources:Vec<usize>,depth_residual:f64,
    normal_alignment:f64,minimum_pivot_ratio:f64,clipped:usize,coefficient:Row,normal:Point,
}

fn solve(mut a:[[f64;7];6],minimum_pivot_ratio:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<(Row,f64)>>{
    let scale=a.iter().enumerate().fold(0f64,|m,(i,row)|m.max(row[i].abs()));
    if !scale.is_finite()||scale==0.{return Ok(None);}
    let mut smallest=1f64;
    for k in 0..6{
        b.charge(96,c)?;
        let pivot=(k..6).max_by(|&i,&j|a[i][k].abs().total_cmp(&a[j][k].abs()))
            .ok_or("E_INVARIANT: actual curvature fit pivot")?;
        let relative=a[pivot][k].abs()/scale;
        if !relative.is_finite()||relative<minimum_pivot_ratio{return Ok(None);}
        smallest=smallest.min(relative);a.swap(k,pivot);
        let diagonal=a[k][k];
        for j in k..7{a[k][j]=finite(a[k][j]/diagonal)?;}
        let normalized=a[k];
        for i in 0..6{
            if i==k{continue;}
            let amount=a[i][k];
            for j in k..7{a[i][j]=finite(a[i][j]-amount*normalized[j])?;}
        }
    }
    Ok(Some((std::array::from_fn(|i|a[i][6]),smallest)))
}

fn within_radius(left:Point,right:Point,limit:f64,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    // Source captures and the speculative fit stay floating point, but a
    // proposed moved vertex must really remain within the signed radius.
    Ok(crate::native_geometry::exact_point_radius_order(left,right,limit,b,c)?!=std::cmp::Ordering::Greater)
}

fn identity_scope(base:&Evidence,used:&BTreeSet<usize>,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let mut seen=BTreeSet::new();let mut declared=BTreeSet::new();
    for report in &base.reports{
        b.charge(32,c)?;
        let source=count(&report["source"])?;
        if !used.contains(&source){continue;}
        b.reserve(256)?;
        if report["partition"]!="fit"||report["state"]!="source-asserted-measured"||!declared.insert(source){return Ok(false);}
        let scope=&report["independentCaptureScope"];
        let lines=array(&scope["captureLineage"])?;
        if lines.is_empty(){return Ok(false);}
        for (domain,label) in [(0,&report["sourceGroup"]),(1,&scope["sourceWork"]),(3,&report["sha256"])].into_iter()
            .chain(lines.iter().map(|line|(2,line))){
            b.charge(32,c)?;b.reserve(160)?;
            // Reject aliases instead of counting them as corroboration.
            let value=if domain==3{digest(label)?}else{original_depth_label(label,p)?};
            if !seen.insert((domain,value)){return Ok(false);}
        }
    }
    Ok(declared==*used)
}

pub(super) fn prepare(spec:&Value,baseline:&[Point],faces:&[[usize;3]],anchored:&[bool],
    base:&Evidence,domain:Domain,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Option<Model>>{
    if spec.as_object().map_or(0,|v|v.len())!=11||spec["schema"]!=CURVATURE_FAMILY{
        return Err("E_SCOPE: exact signed measured hidden-curvature plan".into());
    }
    let support=Support{centre:vector(&spec["centreMetres"])?,inner:positive(&spec["fullOffsetRadiusMetres"])?,
        outer:positive(&spec["fixedRimRadiusMetres"])?};
    let radius=support.outer;
    let maximum=positive(&spec["maximumDisplacementMetres"])?;
    let min_count=count(&spec["minimumFitSamples"])?;
    let max_count=count(&spec["maximumFitSamples"])?;
    let minimum_align=positive(&spec["minimumNormalCosine"])?;
    let max_error=positive(&spec["maximumFitResidualMetres"])?;
    let minimum_pivot=positive(&spec["minimumPivotRatio"])?;
    if min_count<6||max_count<min_count||max_count>32768||max_count>p.samples||
        maximum>radius||radius>domain.size||max_error>radius||minimum_align>=1.||minimum_pivot>=0.1||
        support.outer<=support.inner||domain.local(support.centre).iter().any(|v|!v.is_finite()||*v<=0.||*v>=1.){
        return Err("E_SCOPE: bounded calibrated original curvature neighborhood and hidden displacement".into());
    }
    let reached=b.with_live_scope(|b|Ok(harmonic::Continuation::prepare(spec,baseline,faces,anchored,domain,b,c)?
        .map(harmonic::Continuation::into_weights)))?;
    let Some(weights)=reached else{return Ok(None);};
    b.reserve(u64::try_from(weights.len())?.checked_mul(40).ok_or("E_LIMIT: actual anchored curvature vertex domain")?)?;
    let mut original_sources=BTreeSet::new();
    for report in &base.reports{
        b.charge(32,c)?;
        if report["state"]=="source-asserted-measured"&&report["partition"]=="fit"{
            b.reserve(128)?;original_sources.insert(count(&report["source"])?);
        }
    }
    let mut observations=Vec::new();let mut used=BTreeSet::new();let mut facing=[0.;3];
    for sample in &base.samples{
        b.charge(16,c)?;
        if sample.heldout||sample.depth_camera.is_none()||!original_sources.contains(&sample.source){continue;}
        let point=domain.world(sample.point)?;
        let distance=norm(sub(point,support.centre));
        if distance<support.inner||distance>radius{continue;}
        let normal_length=norm(sample.normal);
        let sigma=sample.sigma*domain.size;
        if !normal_length.is_finite()||!(0.99..=1.01).contains(&normal_length)||
            !sigma.is_finite()||sigma<=0.||sigma>max_error||sample.weight<=0.||!sample.weight.is_finite(){continue;}
        if observations.len()>=max_count{return Err("E_LIMIT: exact measured source support for hidden curvature".into());}
        // Bounded inverse uncertainty weighting. A near-zero encoded
        // uncertainty cannot dominate evidence from other real cameras.
        let confidence=(max_error/sigma.max(max_error*0.02)).min(50.);
        let weight=confidence*confidence*sample.weight.min(1.);
        let normal=scale(sample.normal,1./normal_length);
        facing=add(facing,scale(normal,weight));
        b.reserve(192)?;
        used.insert(sample.source);observations.push(Observation{point,normal,weight,source:sample.source});
    }
    if observations.len()<min_count||used.len()<2||!identity_scope(base,&used,p,b,c)?{return Ok(None);}
    let length=norm(facing);
    if !length.is_finite()||length==0.{return Ok(None);}
    let n=scale(facing,1./length);
    let tangent_axis=(0..3).min_by(|&i,&j|n[i].abs().total_cmp(&n[j].abs())).ok_or("E_INVARIANT: curvature tangent frame")?;
    let mut axis=[0.;3];axis[tangent_axis]=1.;
    let tangent=cross(n,axis);
    let tlen=norm(tangent);
    if !tlen.is_finite()||tlen==0.{return Ok(None);}
    let u=scale(tangent,1./tlen);
    let v=cross(n,u);
    let coordinates=|point|{let d=scale(sub(point,support.centre),1./radius);[dot(d,u),dot(d,v),dot(d,n)]};
    let terms=|x,y|[1.,x,y,x*x,x*y,y*y];
    let row_x=|x,y|[0.,1.,0.,2.*x,y,0.];
    let row_y=|x,y|[0.,0.,1.,0.,x,2.*y];
    let mut matrix=[[0.;7];6];
    let mut fit_sources=BTreeSet::new();
    let mut fit_samples=0usize;
    for sample in &observations{
        b.charge(128,c)?;
        let align=dot(sample.normal,n);
        // Reject multiple orientations instead of averaging folded or
        // opposing original observations into a fabricated unseen surface.
        if align<minimum_align{return Ok(None);}
        let [x,y,z]=coordinates(sample.point);
        let observed_x= -dot(sample.normal,u)/align;
        let observed_y= -dot(sample.normal,v)/align;
        for (row,target,w) in [(terms(x,y),z,sample.weight),
            (row_x(x,y),observed_x,0.25*sample.weight),(row_y(x,y),observed_y,0.25*sample.weight)]{
            for i in 0..6{
                for j in 0..6{matrix[i][j]=finite(matrix[i][j]+w*row[i]*row[j])?;}
                matrix[i][6]=finite(matrix[i][6]+w*row[i]*target)?;
            }
        }
        fit_sources.insert(sample.source);fit_samples+=1;
    }
    let Some((coefficient,pivot))=solve(matrix,minimum_pivot,b,c)?else{return Ok(None);};
    let evaluate=|row:Row|row.into_iter().zip(coefficient).map(|(x,a)|x*a).sum::<f64>();
    let mut residual=0f64;let mut normal_alignment=1f64;
    for sample in &observations{
        b.charge(96,c)?;
        let [x,y,z]=coordinates(sample.point);
        let error=finite((evaluate(terms(x,y))-z).abs()*radius)?;
        let direction=sub(n,add(scale(u,evaluate(row_x(x,y))),scale(v,evaluate(row_y(x,y)))));
        let alignment=finite(dot(direction,sample.normal)/norm(direction))?;
        if error>max_error||alignment<minimum_align{return Ok(None);}
        residual=residual.max(error);normal_alignment=normal_alignment.min(alignment);
    }
    let mut displacements=Vec::with_capacity(baseline.len());let mut clipped=0;let mut active=0;
    for (&point,taper) in baseline.iter().zip(weights){
        b.charge(64,c)?;
        let displacement=if taper==0.{[0.;3]}else{
            let [x,y,z]=coordinates(point);
            let derived=finite((evaluate(terms(x,y))-z)*radius)?;
            if derived.abs()>maximum{clipped+=1;}
            let movement=scale(n,taper*derived.clamp(-maximum,maximum));
            if movement==[0.;3]||!within_radius(add(point,movement),point,maximum,b,c)?{[0.;3]}else{active+=1;movement}
        };
        displacements.push(displacement);
    }
    if active==0{return Ok(None);}
    Ok(Some(Model{displacements,maximum,active,fit_samples,fit_sources:fit_sources.into_iter().collect(),depth_residual:residual,
        normal_alignment,minimum_pivot_ratio:pivot,clipped,coefficient,normal:n}))
}

impl Model{
    pub(super) fn point(&self,index:usize,origin:Point,level:usize,b:&mut Budget,c:&AtomicBool)->Result<Point>{
        let movement=self.displacements[index];
        if level==0||movement==[0.;3]{return Ok(origin);}
        let proposed=add(origin,scale(movement,level as f64/4.));
        Ok(if within_radius(proposed,origin,self.maximum,b,c)?{proposed}else{origin})
    }

    pub(super) fn report(&self)->Value{
        json!({"method":"measured-position-and-normal-quadratic-continuation-with-fixed-collar",
            "activeUnobservedVertices":self.active,"actualMeasuredFitSamples":self.fit_samples,"actualMeasuredFitSources":self.fit_sources,
            "maximumFitHeightResidualMetres":self.depth_residual,"minimumObservedNormalAgreement":self.normal_alignment,
            "actualMinimumRelativeFitPivot":self.minimum_pivot_ratio,"verticesAtDisplacementCap":self.clipped,
            "normalizedPatchCoefficients":self.coefficient,"measuredPatchNormal":self.normal,
            "candidateStrengths":[0.,0.25,0.5,0.75,1.],"selectionOriginalsUsedForProposal":false,"topologyChange":false})
    }
}

#[cfg(test)]
mod future_fixtures{
    use super::*;
    #[test]
    fn inferred_curvature_uses_visible_original_normals_and_not_withheld_samples()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let spec=json!({"schema":CURVATURE_FAMILY,"centreMetres":[0.5,0.5,0.65],
            "fullOffsetRadiusMetres":0.18,"fixedRimRadiusMetres":0.42,"maximumDisplacementMetres":0.1,
            "minimumFitSamples":8,"maximumFitSamples":64,"maximumFitResidualMetres":0.01,
            "minimumNormalCosine":0.9,"minimumPivotRatio":1e-10,"selectionDepthSources":[2]});
        let p=Policy::read(&super::super::super::tests::policy())?;
        let points=[[0.2,0.2,0.65],[0.8,0.2,0.65],[0.8,0.8,0.65],[0.2,0.8,0.65],[0.5,0.5,0.60]];
        let faces=[[0,1,4],[1,2,4],[2,3,4],[3,0,4]];
        let anchor=[true,true,true,true,false];
        let mut rows=Vec::new();
        for (i,[x,y]) in [[-0.25,-0.25],[-0.25,0.25],[0.25,0.25],[0.25,-0.25],
            [-0.24,0.],[-0.0,0.24],[0.24,0.],[0.0,-0.24],[-0.18,-0.15],[-0.18,0.15],
            [0.18,0.15],[0.18,-0.15]].into_iter().enumerate(){
            let z=0.65+0.12*x*x+0.2*y*y+0.04*x*y;
            let n=[-0.24*x-0.04*y,-0.4*y-0.04*x,1.];
            rows.push(Sample{point:[0.5+x,0.5+y,z],normal:scale(n,1./norm(n)),sigma:0.0001,weight:1.,
                depth_camera:Some([0.3+(i%2) as f64*0.4,0.5,1.5]),area:0.01,source:i%2,pixel:i,heldout:false});
        }
        let captures=(0..2).map(|i|json!({"source":i,"partition":"fit","state":"source-asserted-measured",
            "sourceGroup":format!("original-{i}"),"sha256":(["a","b"][i].repeat(64)),
            "independentCaptureScope":{"sourceWork":format!("work-{i}"),"captureLineage":[format!("capture-{i}")]}})).collect();
        let domain=Domain{origin:[0.;3],size:1.};
        let mut base=Evidence{samples:rows,rays:vec![],reports:captures};
        let model=prepare(&spec,&points,&faces,&anchor,&base,domain,&p,&mut b,&cancel)?.ok_or("expected measured independent fit")?;
        assert!((model.point(4,points[4],4,&mut b,&cancel)?[2]-0.65).abs()<2e-6);
        for i in 0..4{assert_eq!(model.point(i,points[i],4,&mut b,&cancel)?,points[i]);}
        let mut withheld=base.samples[0].clone();withheld.heldout=true;
        withheld.point[2]+=0.072;base.samples.push(withheld);
        let same=prepare(&spec,&points,&faces,&anchor,&base,domain,&p,&mut b,&cancel)?.ok_or("withheld fixture cannot alter fitting")?;
        assert_eq!(model.report(),same.report());
        base.reports[1]["independentCaptureScope"]["captureLineage"]=json!(["capture-0"]);
        assert!(prepare(&spec,&points,&faces,&anchor,&base,domain,&p,&mut b,&cancel)?.is_none());
        Ok(())
    }
}
