//! Independently bounded multi-influence shape from real registered native
//! poses. Held-out data cannot influence normal equations or weight choices.
use super::*;
use crate::owned_mechanics::interval::Range;

fn world(matrix:&Matrix,p:Point)->[Range;3]{
    std::array::from_fn(|axis|(0..3).fold(Range::exact(matrix[axis][3]),|sum,k|
        sum.add(Range::exact(matrix[axis][k]).mul(Range::exact(p[k])))))
}
fn verified_sqrt_upper(value:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    if !value.is_finite()||value<0.{return Ok(None);}
    let mut candidate=libm::sqrt(value);
    for _ in 0..8{
        b.charge(16,c)?;
        let exact=Range::exact(candidate).square();
        if exact.defined&&exact.low>=value{return Ok(Some(candidate));}
        candidate=outward(candidate,true);
    }
    Ok(None)
}
fn center(x:Range)->f64{0.5*x.low+0.5*x.high}
fn upper_abs(x:Range)->f64{x.low.abs().max(x.high.abs())}

fn nominal_inverse(mut left:Vec<f64>,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
    let cells=left.len();
    let mut right=vec![0.;cells];
    for i in 0..n{right[i*n+i]=1.;}
    for k in 0..n{
        b.charge(u64::try_from(n)?.checked_mul(u64::try_from(n)?).and_then(|v|v.checked_mul(36))
            .ok_or("E_LIMIT: admitted multi-joint numerical inverse work")?,c)?;
        let pivot=(k..n).max_by(|&a,&z|left[a*n+k].abs().total_cmp(&left[z*n+k].abs())).unwrap_or(k);
        for j in 0..n{left.swap(k*n+j,pivot*n+j);right.swap(k*n+j,pivot*n+j);}
        let value=left[k*n+k];
        if !value.is_finite()||value==0.{return Ok(None);}
        for j in 0..n{left[k*n+j]/=value;right[k*n+j]/=value;}
        for i in 0..n{
            if i==k{continue;}
            let scale=left[i*n+k];
            for j in 0..n{
                let a=left[k*n+j];let z=right[k*n+j];
                left[i*n+j]-=scale*a;right[i*n+j]-=scale*z;
            }
        }
    }
    Ok(right.iter().all(|v|v.is_finite()).then_some(right))
}

pub(super) fn fit(p:Point,id:usize,palette:&[usize],poses:&[Pose<'_>],s:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Option<Acquired>>{
    let n=palette.len().checked_sub(1).ok_or("E_BINDING: actual multi-joint palette")?;
    let fit_poses=poses.iter().filter(|v|!v.heldout).count();
    let maximum_rank=fit_poses.checked_mul(3).ok_or("E_LIMIT: actual alternate pose equations")?;
    if n<2||n>maximum_rank{return Ok(None);}
    let cells=n.checked_mul(n).ok_or("E_LIMIT: directed multi-joint Gram matrix extent")?;
    b.reserve(u64::try_from(cells)?.checked_mul(96).and_then(|v|v.checked_add(u64::try_from(n).ok()?.checked_mul(416)?))
        .ok_or("E_LIMIT: actual directed multi-joint fit, preconditioner and interval support memory")?)?;
    let mut gram=vec![Range::exact(0.);cells];let mut rhs=vec![Range::exact(0.);n];
    let mut probed=vec![[Range::exact(0.);3];palette.len()];
    let mut a=vec![Range::exact(0.);n];
    let row_work=u64::try_from(cells)?.checked_mul(64).and_then(|v|v.checked_add(u64::try_from(n).ok()?.checked_mul(96)?))
        .ok_or("E_LIMIT: actual measured multi-joint normal-equation row work")?;
    for pose in poses.iter().filter(|v|!v.heldout){
        let Some(sample)=pose.samples.get(id).and_then(Option::as_ref)else{return Ok(None);};
        b.charge(u64::try_from(palette.len())?.checked_mul(256).ok_or("E_LIMIT: actual multi-joint source transforms")?,c)?;
        for (i,&joint) in palette.iter().enumerate(){probed[i]=world(&pose.bank[joint],p);}
        for axis in 0..3{
            b.charge(row_work,c)?;
            let one=probed[0][axis];
            for i in 0..n{a[i]=probed[i+1][axis].sub(one);}
            let z=Range::exact(sample.point[axis]).add(Range::interval(-sample.error,sample.error)).sub(one);
            for i in 0..n{
                rhs[i]=rhs[i].add(a[i].mul(z));
                for j in 0..n{gram[i*n+j]=gram[i*n+j].add(if i==j{a[i].square()}else{a[i].mul(a[j])});}
            }
        }
    }
    if gram.iter().chain(&rhs).any(|x|!x.defined){return Ok(None);}
    let Some(preconditioner)=nominal_inverse(gram.iter().copied().map(center).collect(),n,b,c)?else{return Ok(None);};
    let mut nominal=vec![0f64;n];
    for i in 0..n{
        b.charge(u64::try_from(n)?*18,c)?;
        nominal[i]=(0..n).map(|j|preconditioner[i*n+j]*center(rhs[j])).sum::<f64>();
        if !nominal[i].is_finite(){return Ok(None);}
        nominal[i]=nominal[i].max(0.);
    }
    let denominator=nominal.iter().copied().sum::<f64>().max(1.);
    if !denominator.is_finite(){return Ok(None);}
    for value in &mut nominal{*value/=denominator;}

    let mut contraction=0f64;let mut inv_bound=0f64;
    for i in 0..n{
        b.charge(row_work,c)?;
        let mut row=Range::exact(0.);let mut inv=Range::exact(0.);
        for k in 0..n{
            inv=inv.add(Range::exact(preconditioner[i*n+k].abs()));
            let product=(0..n).fold(Range::exact(0.),|v,j|v.add(Range::exact(preconditioner[i*n+j]).mul(gram[j*n+k])));
            let mismatch=Range::exact(f64::from(u8::from(i==k))).sub(product);
            if !mismatch.defined{return Ok(None);}
            row=row.add(Range::exact(upper_abs(mismatch)));
        }
        if !row.defined||!inv.defined{return Ok(None);}
        contraction=contraction.max(row.high);inv_bound=inv_bound.max(inv.high);
    }
    if contraction>=1.||inv_bound<=0.{return Ok(None);}
    let stability=Range::exact(1.).sub(Range::exact(contraction));
    // Symmetry of the original Gram matrix makes the inverse infinity
    // norm a valid upper bound on its inverse spectral norm.
    let excitation=stability.div(Range::exact(inv_bound));
    if !excitation.defined||excitation.low<Range::exact(s.excitation).square().high{return Ok(None);}

    let mut residual=vec![Range::exact(0.);n];
    for i in 0..n{
        b.charge(u64::try_from(n)?*48,c)?;
        residual[i]=rhs[i].sub((0..n).fold(Range::exact(0.),|v,j|v.add(gram[i*n+j].mul(Range::exact(nominal[j])))));
    }
    let mut bound=0f64;
    for row in preconditioner.chunks_exact(n){
        b.charge(u64::try_from(n)?*48,c)?;
        let delta=(0..n).fold(Range::exact(0.),|v,j|v.add(Range::exact(row[j]).mul(residual[j])));
        if !delta.defined{return Ok(None);}
        bound=bound.max(upper_abs(delta));
    }
    let enclosure=Range::exact(bound).div(stability);
    if !enclosure.defined{return Ok(None);}
    let radius=enclosure.high;
    let mut weights=vec![0f64;palette.len()];let mut intervals=vec![[0f64;2];palette.len()];
    let mut sum=Range::exact(0.);
    for i in 0..n{
        b.charge(96,c)?;
        weights[i+1]=nominal[i];
        let fitted=Range::exact(nominal[i]).add(Range::interval(-radius,radius));
        if !fitted.defined{return Ok(None);}
        intervals[i+1]=[fitted.low.max(0.),fitted.high.min(1.)];
        sum=sum.add(fitted);
    }
    weights[0]=1.-nominal.iter().sum::<f64>();
    if weights[0]<0.{return Ok(None);}
    let base=Range::exact(1.).sub(sum);
    if !base.defined{return Ok(None);}
    intervals[0]=[base.low.max(0.),base.high.min(1.)];
    if intervals.iter().any(|i|i[0]>i[1]||Range::exact(i[1]).sub(Range::exact(i[0])).high>s.width){
        return Ok(None);
    }
    let mut out=Acquired{ids:palette.to_vec(),weights,count:palette.len(),weight_enclosure:intervals[1],
        per_joint_enclosure:intervals,max_fit:0.,max_check:0.};
    if !verify(p,id,&mut out,poses,s,b,c)?{return Ok(None);}
    Ok(Some(out))
}

// This independent observer consumes frozen weights. The caller may give
// only withheld poses after selecting an identifiable fit-only palette.
pub(super) fn verify(p:Point,id:usize,out:&mut Acquired,poses:&[Pose<'_>],s:&Settings,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for pose in poses{
        b.charge(256+u64::try_from(out.count)?.checked_mul(256).ok_or("E_LIMIT: actual heldout weight application work")?,c)?;
        let Some(sample)=pose.samples.get(id).and_then(Option::as_ref)else{return Ok(false);};
        let mut predicted=[Range::exact(0.);3];
        for (k,&joint) in out.ids[..out.count].iter().enumerate(){
            let q=world(&pose.bank[joint],p);
            for axis in 0..3{predicted[axis]=predicted[axis].add(q[axis].mul(Range::exact(out.weights[k])));}
        }
        let square=(0..3).fold(Range::exact(0.),|v,axis|
            v.add(predicted[axis].sub(Range::exact(sample.point[axis])).square()));
        if !square.defined{return Ok(false);}
        let Some(distance)=verified_sqrt_upper(square.high,b,c)?else{return Ok(false);};
        let error=outward(distance+sample.error,true);
        if !error.is_finite()||error>(if pose.heldout{s.heldout}else{s.fit}){return Ok(false);}
        if pose.heldout{out.max_check=out.max_check.max(error);}else{out.max_fit=out.max_fit.max(error);}
    }
    Ok(true)
}

// An unresolved/ill-conditioned candidate is not automatically disproved.
// This independent convex envelope excludes a support only when its
// positive-weight range cannot meet an actual fit pose measurement.
pub(super) fn support_excluded(p:Point,id:usize,palette:&[usize],fit:&[Pose<'_>],minimum:f64,s:&Settings,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let minimum=Range::exact(minimum);
    let rest=Range::exact(1.).sub(minimum.mul(Range::exact(palette.len() as f64)));
    if !rest.defined{return Ok(false);}
    if rest.high<0.{return Ok(true);}
    let rest=Range::interval(rest.low.max(0.),rest.high);
    for pose in fit{
        b.charge(768,c)?;
        let Some(sample)=pose.samples.get(id).and_then(Option::as_ref)else{return Ok(false);};
        let mut sum=[Range::exact(0.);3];
        let mut extremes=[[f64::INFINITY,f64::NEG_INFINITY];3];
        for &joint in palette{
            b.charge(384,c)?;
            let points=world(&pose.bank[joint],p);
            if points.iter().any(|v|!v.defined){return Ok(false);}
            for k in 0..3{
                sum[k]=sum[k].add(minimum.mul(points[k]));
                extremes[k][0]=extremes[k][0].min(points[k].low);
                extremes[k][1]=extremes[k][1].max(points[k].high);
            }
        }
        let margin=Range::exact(s.fit).add(Range::exact(sample.error));
        for k in 0..3{
            let [a,z]=extremes[k];
            let model=sum[k].add(rest.mul(Range::interval(a,z)));
            let observed=Range::exact(sample.point[k]).add(Range::interval(-margin.high,margin.high));
            if model.defined&&observed.defined&&(model.high<observed.low||observed.high<model.low){
                return Ok(true);
            }
        }
    }
    Ok(false)
}

// Find a candidate separating direction in the product space of all fit
// poses, then certify it by outward dot products on every vertex of the
// minimum-weight simplex. Approximation only chooses the direction. It
// cannot itself reject a source palette or use any withheld evidence.
pub(super) fn joint_fit_separation(p:Point,id:usize,palette:&[usize],poses:&[Pose<'_>],minimum:f64,
    iterations:usize,s:&Settings,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if iterations==0{return Ok(false);}
    let dimensions=poses.len().checked_mul(3).ok_or("E_LIMIT: complete registered pose fit space")?;
    let corner_count=palette.len();
    if corner_count<2||dimensions==0{return Ok(false);}
    let lower=Range::exact(minimum);
    let rest=Range::exact(1.).sub(lower.mul(Range::exact(corner_count as f64)));
    if !rest.defined{return Ok(false);}
    if rest.high<0.{return Ok(true);}
    let remaining=Range::interval(rest.low.max(0.),rest.high);
    b.with_live_scope(|b|{
        let extent=dimensions.checked_mul(corner_count+4).ok_or("E_LIMIT: coupled source fit support extent")?;
        b.reserve(u64::try_from(extent)?.checked_mul(96).ok_or("E_LIMIT: actual coupled joint evidence vectors")?)?;
        let mut corners=(0..corner_count).map(|_|Vec::<Range>::with_capacity(dimensions)).collect::<Vec<_>>();
        let mut observations=Vec::with_capacity(dimensions);let mut centers=Vec::with_capacity(dimensions);
        for pose in poses{
            b.charge(u64::try_from(corner_count)?.checked_mul(384).ok_or("E_LIMIT: actual coupled source fit transforms")?,c)?;
            let Some(sample)=pose.samples.get(id).and_then(Option::as_ref)else{return Ok(false);};
            let margin=Range::exact(s.fit).add(Range::exact(sample.error));
            if !margin.defined{return Ok(false);}
            // Nominal values are not used as certificate endpoints.
            let beam=palette.iter().map(|&joint|world(&pose.bank[joint],p)).collect::<Vec<_>>();
            if beam.iter().flatten().any(|n|!n.defined){return Ok(false);}
            for k in 0..3{
                let base=beam.iter().fold(Range::exact(0.),|v,row|v.add(lower.mul(row[k])));
                for (j,corner) in corners.iter_mut().enumerate(){corner.push(base.add(remaining.mul(beam[j][k])));}
                observations.push(Range::exact(sample.point[k]).add(Range::interval(-margin.high,margin.high)));
                centers.push(sample.point[k]);
            }
        }
        let mut current=corners[0].iter().copied().map(center).collect::<Vec<_>>();
        let mut direction=vec![0.;dimensions];
        for _ in 0..iterations{
            let per=u64::try_from(dimensions)?.checked_mul(u64::try_from(corner_count+3)?)
                .and_then(|v|v.checked_mul(160)).ok_or("E_LIMIT: directed coupled alternative comparison work")?;
            b.charge(per,c)?;
            let mut scale=0f64;
            for i in 0..dimensions{direction[i]=current[i]-centers[i];scale=scale.max(direction[i].abs());}
            if !scale.is_finite()||scale==0.{return Ok(false);}
            for value in &mut direction{*value/=scale;}
            let projection=|values:&[Range]|direction.iter().zip(values).fold(Range::exact(0.),|v,(w,z)|v.add(Range::exact(*w).mul(*z)));
            let measured=projection(&observations);
            let mut minimum_lower=f64::INFINITY;let mut lowest_nominal=f64::INFINITY;let mut next=0;
            for (j,corner) in corners.iter().enumerate(){
                let projected=projection(corner);
                if !projected.defined{return Ok(false);}
                minimum_lower=minimum_lower.min(projected.low);
                let nominal=center(projected);
                if nominal<lowest_nominal{lowest_nominal=nominal;next=j;}
            }
            if measured.defined&&minimum_lower>measured.high{return Ok(true);}
            // Search the actual simplex, not the coordinate-box approximation.
            let selected=&corners[next];
            let mut numerator=0f64;let mut denominator=0f64;
            for i in 0..dimensions{
                let step=center(selected[i])-current[i];
                numerator+=(centers[i]-current[i])*step;
                denominator+=step*step;
            }
            if !numerator.is_finite()||!denominator.is_finite()||numerator<=0.||denominator<=0.{return Ok(false);}
            let parameter=(numerator/denominator).clamp(0.,1.);
            if parameter==0.{return Ok(false);}
            let mut changed=false;
            for i in 0..dimensions{
                let update=current[i]+parameter*(center(selected[i])-current[i]);
                changed|=update!=current[i];current[i]=update;
            }
            if !changed{return Ok(false);}
        }
        Ok(false)
    })
}

#[cfg(test)]
mod future_original_multi_joint_rig_fixtures{
    use super::*;
    fn transform_by(v:Point)->Matrix{
        [[1.,0.,0.,v[0]],[0.,1.,0.,v[1]],[0.,0.,1.,v[2]],[0.,0.,0.,1.]]
    }

    #[test]
    fn measured_joint_catalog_with_five_influences_is_bounded_by_rank_and_signed_scope_not_four(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<27);
        let p=[0.25,0.5,0.75];
        let weights=[0.125,0.125,0.25,0.125,0.375];
        let mut offsets=[
            [[0.;3],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.],[0.;3]],
            [[0.;3],[0.,1.,0.],[0.,0.,1.],[1.,0.,0.],[0.,0.,1.]],
            [[0.;3],[0.25,0.125,0.],[0.,0.375,0.],[0.125,0.,1.],[0.,0.75,0.25]],
        ];
        let scope=json!("independently captured five-joint poses");
        let s=Settings{excitation:0.1,measurement:1e-5,fit:1e-4,heldout:1e-4,width:0.01,vertices:8,samples:20,pairs:32};
        let observe=|offsets:[[Point;5];3],limit:usize,b:&mut Budget|{
            let transforms=offsets.map(|row|row.map(transform_by));
            let records=offsets.map(|q|[Some(Observation{point:std::array::from_fn(|axis|
                p[axis]+(0..5).map(|joint|weights[joint]*q[joint][axis]).sum::<f64>()),error:1e-7})]);
            let poses=(0..3).map(|i|Pose{scope:&scope,bank:&transforms[i],samples:&records[i],heldout:i==2}).collect::<Vec<_>>();
            fit_vertex(p,0,&json!([0,1,2,3,4]),&poses,&s,limit,b,&c)
        };
        let result=observe(offsets,5,&mut b).unwrap().unwrap();
        assert_eq!(result.count,5);
        for (i,expected) in weights.into_iter().enumerate(){
            assert!((result.weights[i]-expected).abs()<1e-8);
            assert!(result.per_joint_enclosure[i][0]<=expected&&expected<=result.per_joint_enclosure[i][1]);
        }
        assert!(observe(offsets,4,&mut b).unwrap().is_none());
        for row in &mut offsets{row[4]=row[3];}
        assert!(observe(offsets,5,&mut b).unwrap().is_none());
    }

    #[test]
    fn independent_alternate_capture_separates_four_joint_weights_and_refuses_collinear_support(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<24);
        let p=[0.25,0.5,0.75];
        let truth=[0.25,0.125,0.375,0.25];
        let mut offsets=[[[0.;3],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]],
            [[0.;3],[0.,1.,0.],[0.,0.,1.],[1.,0.,0.]],
            [[0.;3],[0.5,0.,0.25],[0.,0.75,0.],[0.125,0.25,1.]]];
        let scope=json!({});
        let s=Settings{excitation:0.1,measurement:1e-5,fit:1e-4,heldout:1e-4,width:0.01,vertices:8,samples:20,pairs:64};
        let candidate=|offsets:[[Point;4];3],palette:&[usize],corrupt:bool,b:&mut Budget|{
            let bank=offsets.map(|row|row.map(transform_by));
            let mut observations=offsets.map(|row|[Some(Observation{
                point:std::array::from_fn(|k|p[k]+row[1][k]/8.+3.*row[2][k]/8.+row[3][k]/4.),
                error:1e-6})]);
            if corrupt{observations[2][0].as_mut().unwrap().point[1]+=0.125;}
            let poses=(0..3).map(|i|Pose{scope:&scope,bank:&bank[i],samples:&observations[i],heldout:i==2}).collect::<Vec<_>>();
            fit(p,0,palette,&poses,&s,b,&c)
        };
        let observed=candidate(offsets,&[0,1,2,3],false,&mut b).unwrap().unwrap();
        assert_eq!(observed.count,4);
        for (i,expected) in truth.into_iter().enumerate(){
            assert!((observed.weights[i]-expected).abs()<1e-8);
            assert!(observed.per_joint_enclosure[i][0]<=expected&&expected<=observed.per_joint_enclosure[i][1]);
        }
        assert!(candidate(offsets,&[0,1,2,3],true,&mut b).unwrap().is_none());
        for row in &mut offsets{row[3]=row[2];}
        assert!(candidate(offsets,&[0,1,2,3],false,&mut b).unwrap().is_none());
        for row in &mut offsets{row[3]=row[0];}
        let observed=candidate(offsets,&[0,1,2],false,&mut b).unwrap().unwrap();
        assert_eq!(observed.count,3);
        assert!((observed.weights[0]-0.5).abs()<1e-8);
    }
}
