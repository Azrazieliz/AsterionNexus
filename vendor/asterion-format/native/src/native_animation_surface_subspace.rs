//! Full-rank reconciliation of independently encoded positional morph
//! subspaces. No metadata or guessed anatomy: each candidate must explain
//! actual reciprocal geometry displacement vectors on spatially disjoint
//! fit and validation regions and every original witness.
use super::*;

pub(super) struct Fit{
    pub rows:Vec<(usize,usize,f64)>,pub target_rank:usize,pub fit_witnesses:usize,
    pub held_witnesses:usize,pub validated_witnesses:usize,pub maximum_relative_error:f64,
}
/// Solve normalized normal equations with a rank-revealing row pivot.
/// Geometry is binary32; nearly dependent independent morph controls do
/// not support a stable receiving coefficient law. Reject, don't select an
/// arbitrary nullspace representative.
fn solve(mut gram:Vec<f64>,mut rhs:Vec<f64>,width:usize,outputs:usize,b:&mut Numeric,c:&AtomicBool)->Result<Option<Vec<f64>>>{
    for k in 0..width{
        let pivot=(k..width).max_by(|&a,&z|gram[a*width+k].abs().total_cmp(&gram[z*width+k].abs())).unwrap();
        let magnitude=gram[pivot*width+k].abs();
        if !magnitude.is_finite()||magnitude<=TOL{return Ok(None)}
        b.charge((width as u64+outputs as u64).checked_mul(64).ok_or("E_LIMIT: positional basis pivot")?,c)?;
        if pivot!=k{for j in 0..width{gram.swap(k*width+j,pivot*width+j);}for j in 0..outputs{rhs.swap(k*outputs+j,pivot*outputs+j);}}
        let denominator=gram[k*width+k];for j in k..width{gram[k*width+j]/=denominator;}for j in 0..outputs{rhs[k*outputs+j]/=denominator;}
        for i in 0..width{if i==k{continue}let ratio=gram[i*width+k];
            b.charge((width as u64+outputs as u64).checked_mul(48).ok_or("E_LIMIT: actual positional basis elimination")?,c)?;
            for j in k..width{gram[i*width+j]-=ratio*gram[k*width+j];}
            for j in 0..outputs{rhs[i*outputs+j]-=ratio*rhs[k*outputs+j];}
        }
    }
    Ok(rhs.iter().all(|v|v.is_finite()).then_some(rhs))
}
fn active_targets(z:&Shape,b:&mut Numeric,c:&AtomicBool)->Result<Vec<usize>>{
    // Structurally zero positional bases cannot contribute and are not an
    // ambiguous nonzero physical control. Every actual nonzero target field
    // is included in rank qualification, even when inactive in the donor.
    b.reserve((z.default.len()as u64).checked_mul(8).ok_or("E_LIMIT: positional target basis roster")?)?;
    let mut result=Vec::new();for index in 0..z.default.len(){let mut observed=false;
        for part in &z.parts{if let Some(field)=&part.deltas[index]{for &v in field{
            b.charge(16,c)?;if v!=ZERO{observed=true;break}
        }}if observed{break}}
        if observed{result.push(index)}
    }Ok(result)
}
enum Attempt{Unfit,Rejected,Qualified(Fit)}
pub(super) fn fit(relation:&Relation,a:&Shape,z:&Shape,active:&BTreeSet<usize>,b:&mut Numeric,c:&AtomicBool)->Result<Option<Fit>>{
    let targets=active_targets(z,b,c)?;b.reserve((active.len()as u64).checked_mul(8).ok_or("E_LIMIT: positional source basis roster")?)?;let sources=active.iter().copied().collect::<Vec<_>>();
    let width=targets.len();let outputs=sources.len();if width<2||outputs==0{return Ok(None)}
    let cells=(width as u64).checked_mul((width as u64).checked_add(outputs as u64).ok_or("E_LIMIT: positional subspace dimensions")?).ok_or("E_LIMIT: positional basis equations")?;
    // Independent spatial half-regions, separated by a numeric tolerance
    // band. No adjacent or duplicate witness at the same position can
    // participate in both sets. The middle band is still fully qualified.
    for axis in 0..3{for sign in [1.,-1.]{
        let attempt=b.with_live_scope(|b|->Result<Attempt>{
            let needed=cells.checked_mul(32).and_then(|n|n.checked_add((width as u64+outputs as u64).checked_mul(256)?)).ok_or("E_LIMIT: positional subspace workset")?;
            b.reserve(needed)?;
            let mut gram=vec![0.;width.checked_mul(width).ok_or("E_LIMIT: positional basis gram extent")?];
            let mut rhs=vec![0.;width.checked_mul(outputs).ok_or("E_LIMIT: positional basis rhs extent")?];
            let mut fit_witnesses=0usize;let mut held_witnesses=0usize;
            let mut extent=vec![0f64;outputs];let mut held_extent=vec![0f64;outputs];
            for &(x,y) in &relation.witnesses{
                b.charge((outputs as u64).checked_mul(96).and_then(|n|n.checked_add(96)).ok_or("E_LIMIT: actual field region evidence")?,c)?;
                let side=x.point(a,relation.frames[0])[axis]*sign;
                let source=sources.iter().map(|&i|x.field(a,i,relation.frames[0])).collect::<Vec<_>>();
                for (i,&v) in source.iter().enumerate(){extent[i]=extent[i].max(norm(v));if side>8.*TOL{held_extent[i]=held_extent[i].max(norm(v));}}
                if side>8.*TOL{held_witnesses+=1;continue}if side>=-8.*TOL{continue}
                b.charge(cells.checked_mul(16).and_then(|n|n.checked_add((width as u64).checked_mul(96)?)).ok_or("E_LIMIT: actual positional field equations")?,c)?;
                let target=targets.iter().map(|&i|y.field(z,i,relation.frames[1])).collect::<Vec<_>>();
                for i in 0..width{for j in 0..width{gram[i*width+j]+=dot(target[i],target[j]);}
                    for j in 0..outputs{rhs[i*outputs+j]+=dot(target[i],source[j]);}}
                fit_witnesses+=1;
            }
            // Every source basis must actually move something in the held
            // region, rather than passing only because its support is absent.
            if fit_witnesses==0||held_witnesses==0||extent.iter().zip(&held_extent).any(|(&all,&held)|all<=0.||held<=TOL*all){return Ok(Attempt::Unfit)}
            let energy=(0..width).map(|i|gram[i*width+i].sqrt()).collect::<Vec<_>>();
            if energy.iter().any(|e|!e.is_finite()||*e<=0.){return Ok(Attempt::Unfit)}
            b.charge(cells.checked_mul(32).ok_or("E_LIMIT: normalized positional equations")?,c)?;
            for i in 0..width{for j in 0..width{gram[i*width+j]/=energy[i]*energy[j];}
                for j in 0..outputs{rhs[i*outputs+j]/=energy[i];}}
            let Some(mut solved)=solve(gram,rhs,width,outputs,b,c)?else{return Ok(Attempt::Unfit)};
            for j in 0..width{for i in 0..outputs{solved[j*outputs+i]/=energy[j];}}
            if solved.iter().any(|x|!x.is_finite()){return Ok(Attempt::Unfit)}
            let mut maximum=0f64;let mut checked=0usize;
            // Never retain an inferred coefficient from fit residual alone.
            // First evaluate the independent held-out side, then repeat for
            // the complete reciprocal roster including both sides and seam.
            for held_only in [true,false]{for &(x,y) in &relation.witnesses{
                b.charge(64,c)?;if held_only&&x.point(a,relation.frames[0])[axis]*sign<=8.*TOL{continue}
                b.charge((width as u64).checked_mul(outputs as u64).and_then(|n|n.checked_mul(48)).and_then(|n|n.checked_add((width as u64+outputs as u64).checked_mul(96)?)).ok_or("E_LIMIT: independent positional basis verification")?,c)?;
                let target=targets.iter().map(|&i|y.field(z,i,relation.frames[1])).collect::<Vec<_>>();
                for (i,&source) in sources.iter().enumerate(){
                    let expected=x.field(a,source,relation.frames[0]);
                    let candidate=target.iter().enumerate().fold(ZERO,|sum,(j,&value)|add(sum,scale(value,solved[j*outputs+i])));
                    let discrepancy=norm(sub(expected,candidate))/extent[i].max(norm(candidate));
                    if !discrepancy.is_finite()||discrepancy>TOL{return Ok(Attempt::Rejected)}maximum=maximum.max(discrepancy);
                }
                if !held_only{checked+=1;}
            }}
            let mut rows=Vec::new();b.reserve((width as u64).checked_mul(outputs as u64).and_then(|n|n.checked_mul(32)).ok_or("E_LIMIT: retained positional coefficient law")?)?;
            for (i,&source) in sources.iter().enumerate(){for (j,&target) in targets.iter().enumerate(){
                let value=solved[j*outputs+i];if value!=0.{rows.push((source,target,value));}
            }}
            Ok(Attempt::Qualified(Fit{rows,target_rank:width,fit_witnesses,held_witnesses,validated_witnesses:checked,maximum_relative_error:maximum}))
        })?;
        match attempt{
            Attempt::Unfit=>continue,
            // Structural rank/support can choose a fit region, but a
            // qualified fit whose independent held result disagrees must
            // not be rescued by choosing a more favorable held region.
            Attempt::Rejected=>return Ok(None),
            Attempt::Qualified(fit)=>{
                b.reserve((fit.rows.len()as u64).checked_mul(32).ok_or("E_LIMIT: retained qualified positional law")?)?;
                return Ok(Some(fit))
            }
        }
    }}Ok(None)
}
