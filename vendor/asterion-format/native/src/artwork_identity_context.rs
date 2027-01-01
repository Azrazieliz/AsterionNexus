//! Independent cross-view support from local contrast geometry in the
//! producer's acquired latent features. Per-view channel normalization is
//! not itself an identity invariant under different occluded silhouettes.
//! Local centered contrasts and circular correlations retain structure
//! under positive channel gain/offset and in-plane orientation changes.
//! No hidden pixel value, coordinate identity or named part is supplied.
use super::{LocalMap,Matches,Nearest};
use crate::{Result,operative::Budget};
use std::collections::{BTreeMap,BTreeSet};

const RING:[(isize,isize);8]=[(-1,-1),(0,-1),(1,-1),(1,0),(1,1),(0,1),(-1,1),(-1,0)];
const FEATURES:usize=12;
struct Descriptor{values:Vec<f64>,active:Vec<bool>}
type Descriptors=Vec<Option<Descriptor>>;

fn complete_ring(map:&LocalMap,i:usize)->Option<[usize;8]>{
    if map.support[i]<=0.{return None;}
    let x=i%map.w;let y=i/map.w;
    if x==0||y==0||x+1>=map.w||y+1>=map.h{return None;}
    let cells=RING.map(|(dx,dy)|((y as isize+dy) as usize)*map.w+(x as isize+dx)as usize);
    cells.iter().all(|&j|map.support[j]>0.).then_some(cells)
}
/// Actual center appearance relative to its independently observed ring.
/// The ring, not the center, fixes the scale so a candidate retake cannot
/// lower its own measured error by changing the normalization denominator.
pub(super) fn center_contrast(map:&LocalMap,k:usize,i:usize)->Option<(f64,f64)>{
    let cells=complete_ring(map,i)?;
    let first=map.value(k,cells[0]);
    let offsets=cells.map(|j|map.value(k,j)-first);
    let extent=offsets.iter().map(|v|v.abs()).fold(0.,f64::max);
    if extent<=0.||!extent.is_finite()||offsets.iter().any(|v|!v.is_finite()){return None;}
    let normalized=offsets.map(|v|v/extent);
    let mean=normalized.iter().sum::<f64>()/8.;
    let deviation=libm::sqrt(normalized.iter().map(|v|(v-mean).powi(2)).sum::<f64>()/8.);
    let scale=extent*deviation;
    let relative=((map.value(k,i)-first)/extent-mean)/deviation;
    (scale.is_finite()&&scale>0.&&relative.is_finite()).then_some((relative,scale))
}

fn descriptors(map:&LocalMap,b:&mut Budget<'_>)->Result<Descriptors>{
    let mut result=Vec::with_capacity(map.support.len());
    for i in 0..map.support.len(){
        b.check()?;
        let Some(ring)=complete_ring(map,i)else{result.push(None);continue};
        let mut values=Vec::with_capacity(map.c.checked_mul(FEATURES).ok_or("E_LIMIT: local contrast channels")?);
        let mut active=Vec::with_capacity(map.c);
        for k in 0..map.c{
            b.charge(160,0)?;
            let center=map.value(k,i);
            let mut radial=ring.map(|j|map.value(k,j)-center);
            if radial.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: contextual feature contrast".into());}
            let magnitude=radial.iter().map(|v|v.abs()).fold(0.,f64::max);
            if magnitude==0.{
                active.push(false);values.extend([0.;FEATURES]);continue
            }
            for v in &mut radial{*v/=magnitude;}
            let norm=libm::sqrt(radial.iter().map(|v|v*v).sum());
            if !norm.is_finite()||norm<=0.{return Err("E_NUMERIC: contextual feature scale".into());}
            for v in &mut radial{*v/=norm;}
            // Sorted signed contrasts retain the local distribution.
            // Circular correlations retain relative arrangement, not just
            // a histogram: cyclic rotations and reflection preserve them.
            let mut sorted=radial;sorted.sort_by(f64::total_cmp);
            values.extend(sorted);
            for lag in 1..=4{values.push((0..8).map(|n|radial[n]*radial[(n+lag)%8]).sum());}
            active.push(true);
        }
        result.push(active.iter().any(|v|*v).then_some(Descriptor{values,active}));
    }
    Ok(result)
}
fn distance(a:&Descriptor,z:&Descriptor)->f64{
    let mut sum=0.;let mut channels=0;
    for k in 0..a.active.len(){
        if !a.active[k]&&!z.active[k]{continue;}
        channels+=1;
        for i in k*FEATURES..(k+1)*FEATURES{sum+=(a.values[i]-z.values[i]).powi(2);}
    }
    if channels==0{f64::INFINITY}else{sum/(channels*FEATURES)as f64}
}
fn reciprocal(a:&Descriptors,z:&Descriptors,c:u64,b:&mut Budget<'_>)->Result<Matches>{
    let mut aa=vec![Nearest::new();a.len()];let mut zz=vec![Nearest::new();z.len()];
    let eligible=z.iter().enumerate().filter_map(|(j,d)|d.as_ref().map(|d|(j,d))).collect::<Vec<_>>();
    for (i,p) in a.iter().enumerate(){let Some(p)=p else{continue};
        b.check()?;
        b.charge((eligible.len()as u64).checked_mul(c.checked_mul(64).and_then(|v|v.checked_add(8)).ok_or("E_LIMIT: contextual pair comparison")?).ok_or("E_LIMIT: contextual complete search")?,0)?;
        for &(j,q) in &eligible{
            let d=distance(p,q);if !d.is_finite(){continue;}
            aa[i].update(j,d);zz[j].update(i,d);
        }
    }
    // Distinct nearest neighbors are insufficient in a large unrelated
    // feature bank. The observed pair must sit inside disjoint
    // uncertainty balls: twice its Euclidean distance is smaller than
    // either endpoint's distance to any alternative. Distances are
    // squared here, hence the factor four. This is geometric separation,
    // not a class-specific confidence threshold or identity label.
    let separated=|m:&Nearest|m.unique()&&m.best*4.<m.second;
    Ok(aa.iter().enumerate().map(|(i,m)|{
        if !separated(m){return None;}
        let z=zz[m.index];
        (separated(&z)&&z.index==i).then(||(m.index,m.confidence().min(z.confidence())))
    }).collect())
}

/// Complete reciprocal searches for every pair of actual source maps;
/// every admitted parent cell must close all of its observed reference
/// cycles (not just one convenient pair). The result carries confidence
/// only as a local feature witness, not a semantic acceptance claim.
pub(super) fn consensus(parent:&LocalMap,references:&[LocalMap],b:&mut Budget<'_>)->Result<Option<Vec<Matches>>>{
    if parent.w<3||parent.h<3||references.len()<2{return Ok(None);}
    let maps=std::iter::once(parent).chain(references).collect::<Vec<_>>();
    let n=parent.support.len()as u64;let c=parent.c as u64;let views=maps.len()as u64;
    let Some(census)=n.checked_mul(views).and_then(|v|v.checked_mul(16))else{return Ok(None)};
    if census>b.limits.work.saturating_sub(b.work){return Ok(None);}
    b.charge(census,0)?;
    let mut counts=Vec::with_capacity(maps.len());
    for map in &maps{
        let mut count=0u64;
        for i in 0..map.support.len(){
            if i%map.w==0{b.check()?;}
            count+=u64::from(complete_ring(map,i).is_some());
        }
        counts.push(count);
    }
    // Account for descriptor construction, all pair searches and scratch;
    // no partially evaluated best match escapes on an insufficient grant.
    let estimate=(||->Option<(u64,u64)>{
        let descriptors=counts.iter().try_fold(0u64,|sum,&x|sum.checked_add(x))?;
        let mut work=descriptors.checked_mul(c.checked_mul(160)?)?;
        let mut pair_count=0u64;
        for i in 0..counts.len(){for j in i+1..counts.len(){
            work=work.checked_add(counts[i].checked_mul(counts[j])?.checked_mul(c.checked_mul(64)?.checked_add(8)?)?)?;
            pair_count=pair_count.checked_add(1)?;
        }}
        work=work.checked_add(n.checked_mul(pair_count)?.checked_mul(16)?)?
            .checked_add(n.checked_mul(views)?.checked_mul(100)?)?;
        let bytes=descriptors.checked_mul(c.checked_mul((FEATURES*8+1)as u64)?.checked_add(64)?)?
            .checked_add(n.checked_mul(views)?.checked_mul(128)?)?.checked_add(n.checked_mul(pair_count)?.checked_mul(48)?)?.checked_add(1024)?;
        Some((work,bytes))
    })();
    if estimate.is_none_or(|(work,bytes)|work>b.limits.work.saturating_sub(b.work)||bytes>b.limits.memory_bytes){return Ok(None);}
    let fields=maps.iter().map(|m|descriptors(m,b)).collect::<Result<Vec<_>>>()?;
    let mut pairs=BTreeMap::<(usize,usize),Matches>::new();
    for i in 0..fields.len(){for j in i+1..fields.len(){
        if i==0||!fields[i].iter().all(Option::is_none)&&!fields[j].iter().all(Option::is_none){
            pairs.insert((i,j),reciprocal(&fields[i],&fields[j],c,b)?);
        }
    }}
    let mut result=vec![vec![None;parent.support.len()];references.len()];
    for i in 0..parent.support.len(){
        b.check()?;
        let seen=(1..maps.len()).filter_map(|view|pairs.get(&(0,view))?[i].map(|(j,c)|(view,j,c))).collect::<Vec<_>>();
        if seen.len()<2{continue;}
        let mut trust=seen.iter().map(|(_,_,c)|*c).fold(1.,f64::min);let mut consistent=true;
        for (u,&(view,cell,_)) in seen.iter().enumerate(){for &(next,target,_) in &seen[u+1..]{
            let Some((observed,confidence))=pairs.get(&(view,next)).and_then(|rows|rows[cell])else{consistent=false;continue};
            if observed!=target{consistent=false;}trust=trust.min(confidence);
        }}
        if consistent&&trust>0.{for (view,cell,_) in seen{result[view-1][i]=Some((cell,trust));}}
    }
    b.charge(n.checked_mul(views.checked_mul(views-1).ok_or("E_LIMIT: contextual cycle extent")?/2).and_then(|v|v.checked_mul(16)).ok_or("E_LIMIT: contextual cycle work")?,0)?;
    Ok(Some(result))
}

// A clipped silhouette, occluder or sparse reference need not contain
// every neighboring sample. Compare only the actual shared observations
// under each square-grid orientation. Neither hidden bytes nor a guessed
// missing part may participate. At least five ring samples are required
// for redundant observation beyond a two-dimensional four-sector chart.
fn partial_ring(map:&LocalMap,i:usize)->[Option<usize>;8]{
    if map.support[i]<=0.{return [None;8];}
    let x=(i%map.w)as isize;let y=(i/map.w)as isize;
    RING.map(|(dx,dy)|{
        let xx=x+dx;let yy=y+dy;
        if xx<0||yy<0||xx>=map.w as isize||yy>=map.h as isize{return None;}
        let j=yy as usize*map.w+xx as usize;
        (map.support[j]>0.).then_some(j)
    })
}
fn partial_distance(a:&LocalMap,i:usize,ar:&[Option<usize>;8],z:&LocalMap,j:usize,zr:&[Option<usize>;8])->f64{
    let mut best=f64::INFINITY;
    // Do not assume the reference rotates/reflects in the same orientation.
    // These are the eight coordinate symmetries of a square sampling grid.
    for flip in [false,true]{for shift in [0,2,4,6]{
        let mut aligned=[(0usize,0usize);8];let mut count=0;
        for u in 0..8{
            let v=if flip{(shift+8-u)%8}else{(shift+u)%8};
            if let (Some(a),Some(z))=(ar[u],zr[v]){aligned[count]=(a,z);count+=1;}
        }
        if count<5{continue;}
        let mut sum=0.;let mut channels=0;
        for k in 0..a.c{
            let(mut x,mut y)=([0.;8],[0.;8]);
            let (mut mx,mut my)=(0f64,0f64);
            for (q,&(u,v)) in aligned[..count].iter().enumerate(){
                x[q]=a.value(k,u)-a.value(k,i);y[q]=z.value(k,v)-z.value(k,j);
                mx=mx.max(x[q].abs());my=my.max(y[q].abs());
            }
            if !mx.is_finite()||!my.is_finite(){return f64::INFINITY;}
            if mx==0.&&my==0.{continue;}
            if mx==0.||my==0.{sum+=4.;channels+=1;continue;}
            let nx=libm::sqrt(x[..count].iter().map(|v|(v/mx).powi(2)).sum());
            let ny=libm::sqrt(y[..count].iter().map(|v|(v/my).powi(2)).sum());
            sum+=(0..count).map(|q|(x[q]/mx/nx-y[q]/my/ny).powi(2)).sum::<f64>();
            channels+=1;
        }
        // Every missing sample reduces confidence, even though its actual
        // value cannot be measured. A smaller intersection must not win
        // simply because it has fewer residuals.
        if channels>0{best=best.min(sum/channels as f64*8./count as f64);}
    }}
    best
}
fn partial_reciprocal(a:&LocalMap,ar:&[[Option<usize>;8]],z:&LocalMap,zr:&[[Option<usize>;8]],b:&mut Budget<'_>)->Result<Matches>{
    let aa_indices=ar.iter().enumerate().filter(|(_,r)|r.iter().flatten().count()>=5).collect::<Vec<_>>();
    let zz_indices=zr.iter().enumerate().filter(|(_,r)|r.iter().flatten().count()>=5).collect::<Vec<_>>();
    let mut aa=vec![Nearest::new();ar.len()];let mut zz=vec![Nearest::new();zr.len()];
    let pair_work=(a.c as u64).checked_mul(1024).and_then(|v|v.checked_add(256)).ok_or("E_LIMIT: partial local pair work")?;
    for &(i,r) in &aa_indices{
        b.check()?;b.charge(pair_work.checked_mul(zz_indices.len()as u64).ok_or("E_LIMIT: partial local complete search")?,0)?;
        for &(j,s) in &zz_indices{
            let d=partial_distance(a,i,r,z,j,s);
            if d.is_finite(){aa[i].update(j,d);zz[j].update(i,d);}
        }
    }
    let separated=|m:&Nearest|m.unique()&&m.best*4.<m.second;
    Ok(aa.iter().enumerate().map(|(i,m)|{
        if !separated(m){return None;}let q=zz[m.index];
        (separated(&q)&&q.index==i).then(||(m.index,m.confidence().min(q.confidence())))
    }).collect())
}
pub(super) fn partial_consensus(parent:&LocalMap,references:&[LocalMap],b:&mut Budget<'_>)->Result<Option<Vec<Matches>>>{
    if references.len()<2{return Ok(None);}
    let maps=std::iter::once(parent).chain(references).collect::<Vec<_>>();
    let n=parent.support.len()as u64;let c=parent.c as u64;let views=maps.len()as u64;
    let census=n.checked_mul(views).and_then(|n|n.checked_mul(32)).ok_or("E_LIMIT: partial ring census")?;
    let ring_bytes=n.checked_mul(views).and_then(|v|v.checked_mul(std::mem::size_of::<[Option<usize>;8]>()as u64)).ok_or("E_LIMIT: partial ring storage")?;
    if census>b.limits.work.saturating_sub(b.work)||ring_bytes>b.limits.memory_bytes{return Ok(None);}
    b.charge(census,0)?;
    let rings=maps.iter().map(|m|(0..m.support.len()).map(|i|partial_ring(m,i)).collect::<Vec<_>>()).collect::<Vec<_>>();
    let counts=rings.iter().map(|g|g.iter().filter(|r|r.iter().flatten().count()>=5).count()as u64).collect::<Vec<_>>();
    if !rings.iter().flatten().any(|r|(5..8).contains(&r.iter().flatten().count())){return Ok(None);}
    let estimate=(||->Option<(u64,u64)>{
        let mut work=0u64;let mut pairs=0u64;
        for i in 0..counts.len(){for j in i+1..counts.len(){
            work=work.checked_add(counts[i].checked_mul(counts[j])?.checked_mul(c.checked_mul(1024)?.checked_add(256)?)?)?;
            pairs=pairs.checked_add(1)?;
        }}
        work=work.checked_add(n.checked_mul(pairs)?.checked_mul(128)?)?.checked_add(n.checked_mul(views)?.checked_mul(128)?)?;
        let bytes=n.checked_mul(views)?.checked_mul(192)?.checked_add(n.checked_mul(pairs)?.checked_mul(48)?)?.checked_add(1024)?;
        Some((work,bytes))
    })();
    if estimate.is_none_or(|(work,bytes)|work>b.limits.work.saturating_sub(b.work)||bytes>b.limits.memory_bytes){return Ok(None);}
    let mut pairs=BTreeMap::<(usize,usize),Matches>::new();
    for i in 0..maps.len(){for j in i+1..maps.len(){pairs.insert((i,j),partial_reciprocal(maps[i],&rings[i],maps[j],&rings[j],b)?);}}
    let mut result=vec![vec![None;parent.support.len()];references.len()];
    for i in 0..parent.support.len(){
        b.check()?;
        let seen=(1..maps.len()).filter_map(|v|pairs[&(0,v)][i].map(|(j,c)|(v,j,c))).collect::<Vec<_>>();
        if seen.len()<2{continue;}
        if rings[0][i].iter().all(Option::is_some)&&seen.iter().all(|(v,j,_)|rings[*v][*j].iter().all(Option::is_some)){continue;}
        let mut trust=seen.iter().map(|(_,_,c)|*c).fold(1.,f64::min);let mut consistent=true;
        for (u,&(view,cell,_)) in seen.iter().enumerate(){for &(next,target,_) in &seen[u+1..]{
            let Some((observed,confidence))=pairs[&(view,next)][cell]else{consistent=false;continue};
            if observed!=target{consistent=false;}trust=trust.min(confidence);
        }}
        if consistent&&trust>0.{for (v,j,_) in seen{result[v-1][i]=Some((j,trust));}}
    }
    b.charge(n.checked_mul(views.checked_mul(views-1).ok_or("E_LIMIT: partial cycles")?/2).and_then(|v|v.checked_mul(128)).ok_or("E_LIMIT: partial cycle work")?,0)?;
    Ok(Some(result))
}

/// A corroborated contextual assignment may replace a per-view nearest
/// point (whose global whitening can depend on occlusion). Never overwrite
/// an independently fitted geometric chart or allow the same reference cell
/// to support two parent cells.
pub(super) fn reconcile(base:&mut [Matches],context:&[Matches],protected:&BTreeSet<(usize,usize)>,b:&mut Budget<'_>)->Result<BTreeSet<usize>>{
    let n=base.first().map_or(0,Vec::len);
    let mut accepted=BTreeSet::new();
    if !context.iter().any(|r|r.iter().any(Option::is_some)){return Ok(accepted);}
    b.charge((n as u64).checked_mul(base.len()as u64).and_then(|v|v.checked_mul(100)).ok_or("E_LIMIT: contextual reconciliation work")?,0)?;
    let mut occupied=vec![BTreeMap::<usize,usize>::new();base.len()];
    for (view,rows) in base.iter().enumerate(){for (i,m) in rows.iter().enumerate(){if let Some((j,_))=m{occupied[view].insert(*j,i);}}}
    for i in 0..n{
        b.check()?;
        let supported=(0..base.len()).filter_map(|view|context[view][i].map(|m|(view,m))).collect::<Vec<_>>();
        if supported.len()<2{continue;}
        if (0..base.len()).any(|view|protected.contains(&(i,view))&&context[view][i].map(|m|m.0)!=base[view][i].map(|m|m.0))||
            supported.iter().any(|&(view,(j,_))|occupied[view].get(&j).is_some_and(|&owner|owner!=i&&protected.contains(&(owner,view)))){
            continue;
        }
        // Replace the entire inconsistent multi-reference assignment, not
        // only its convenient members. Other observations cannot establish
        // a coherent identity direction without this cycle witness.
        for view in 0..base.len(){
            if let Some((j,_))=base[view][i].take(){occupied[view].remove(&j);}
        }
        for (view,m) in supported{
            if let Some(old)=occupied[view].insert(m.0,i){if old!=i{base[view][old]=None;}}
            base[view][i]=Some(m);
        }
        accepted.insert(i);
    }
    Ok(accepted)
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn synthetic(seed:u64,view:usize)->(LocalMap,Vec<Option<usize>>){
        let w=17;let h=17;let c=3;let n=w*h;
        let mut values=vec![0.;n*c];let mut support=vec![0.;n];let mut truth=vec![None;n];
        // Unseen random structured feature fields, not hand-labelled parts.
        // Each view independently changes gain/offset and observed support,
        // and rotates or reflects the same observed local structures.
        let random=|x:usize,y:usize,k:usize|{
            let mut s=seed.wrapping_add((x as u64+1)*131071).wrapping_add((y as u64+1)*8191).wrapping_add(k as u64*104729);
            s=(s^(s>>30)).wrapping_mul(0xbf58476d1ce4e5b9);s=(s^(s>>27)).wrapping_mul(0x94d049bb133111eb);
            ((s^(s>>31))%100003)as f64/100003.
        };
        for y in 1..16{for x in 1..16{
            if (view==1&&x<6)||(view==2&&y>11){continue;}
            let i=y*w+x;
            let (qx,qy)=match view{1=>(16-y,x),2=>(16-x,y),_=>(x,y)};
            let j=qy*w+qx;truth[i]=Some(j);support[j]=1.;
            for k in 0..c{
                let base=2.*x as f64+0.9*y as f64+1.6*random(x,y,k);
                // Mild independent perturbations are smaller than the
                // authored variation, and are not supplied to the matcher.
                let noise=if view==0{0.}else{(random(x+57,y+23,k+view)-0.5)*0.004};
                values[k*n+j]=(base+noise)*(1.+0.7*view as f64+0.2*k as f64)+17.*view as f64;
            }
        }}
        let mut mean=Vec::new();let mut spread=Vec::new();let count=support.iter().sum::<f64>();
        for k in 0..c{
            let m=(0..n).map(|i|support[i]*values[k*n+i]).sum::<f64>()/count;
            mean.push(m);spread.push(libm::sqrt((0..n).map(|i|support[i]*(values[k*n+i]-m).powi(2)).sum::<f64>()/count));
        }
        (LocalMap{w,h,c,values,support,moments:super::super::Moments{mean,spread}},truth)
    }
    #[test]fn masked_unseen_contrast_cycles_improve_cross_view_correspondence()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut correct_before=0;let mut wrong_before=0;let mut correct_after=0;let mut wrong_after=0;let mut applicable=0;
        for seed in [29u64,631,4093,53717]{
            let (p,_)=synthetic(seed,0);
            let(a,at)=synthetic(seed,1);let(z,zt)=synthetic(seed,2);
            let sources=[a,z];let truth=[at,zt];
            let mut b=Budget::new(crate::operative::Limits{work:500_000_000,..Default::default()},&cancel);
            let mut initial=sources.iter().map(|r|super::super::reciprocal(&p,r,&mut b)).collect::<Result<Vec<_>>>()?;
            let score=|rows:&[Matches]|{
                let mut correct=0;let mut wrong=0;
                for i in 0..p.support.len(){if let (Some(a),Some(z))=(rows[0][i],rows[1][i]){
                    if Some(a.0)==truth[0][i]&&Some(z.0)==truth[1][i]{correct+=1;}else{wrong+=1;}
                }}
                (correct,wrong)
            };
            let(before,bad)=score(&initial);correct_before+=before;wrong_before+=bad;
            applicable+=(0..p.support.len()).filter(|&i|truth[0][i].is_some()&&truth[1][i].is_some()).count();
            let cycle=consensus(&p,&sources,&mut b)?.expect("complete context grant");
            let (context_correct,context_wrong)=score(&cycle);
            assert!(context_correct>0&&context_wrong==0,"seed {seed}: {context_correct} direct cycles, {context_wrong} errors");
            reconcile(&mut initial,&cycle,&BTreeSet::new(),&mut b)?;
            let(after,bad)=score(&initial);correct_after+=after;wrong_after+=bad;
            // Exact source support: neither hidden parent nor hidden
            // reference cells may be promoted by this feature path.
            for (v,rows) in initial.iter().enumerate(){for(i,m) in rows.iter().enumerate(){if let Some((j,_))=m{
                assert!(p.support[i]>0.&&sources[v].support[*j]>0.);
            }}}
        }
        println!("held-out latent map pairs: {applicable} applicable; ordinary reciprocal {correct_before} correct/{wrong_before} false; context-reconciled {correct_after} correct/{wrong_after} false");
        assert!(correct_after>correct_before&&wrong_after<=wrong_before);
        assert!(correct_after as f64/applicable as f64>0.35);
        Ok(())
    }
    #[test]fn ordinary_k01_plan_preserves_contextually_corroborated_witnesses()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:500_000_000,..Default::default()},&cancel);
        let (mut p,_)=synthetic(973,0);
        let (mut a,_)=synthetic(973,1);let (mut z,_)=synthetic(973,2);
        // Keep actual reference appearance comparable while their visible
        // spatial supports differ. The parent's candidate color direction
        // still needs independent reference evidence before being applied.
        let normalize=|map:&mut LocalMap,view:usize,shift:f64|{
            let n=map.support.len();let mass=map.support.iter().sum::<f64>();
            for k in 0..map.c{
                for i in 0..n{if map.support[i]>0.{
                    map.values[k*n+i]=(map.values[k*n+i]-17.*view as f64)/(1.+0.7*view as f64+0.2*k as f64)+shift;
                }}
                let m=(0..n).map(|i|map.support[i]*map.values[k*n+i]).sum::<f64>()/mass;
                map.moments.mean[k]=m;map.moments.spread[k]=libm::sqrt((0..n).map(|i|map.support[i]*(map.values[k*n+i]-m).powi(2)).sum::<f64>()/mass);
            }
        };
        normalize(&mut p,0,0.7);normalize(&mut a,1,0.);normalize(&mut z,2,0.);
        let sources=[a,z];
        let exact=consensus(&p,&sources,&mut b)?.unwrap();
        let result=super::super::plan(&sources,&p,&mut b)?;
        let rows=result["cells"].as_array().unwrap();
        let mut matched=0;
        for row in rows{
            let i=row["index"].as_u64().unwrap()as usize;
            if let (Some((a,_)),Some((z,_)))=(exact[0][i],exact[1][i]){
                assert_eq!(row["witnesses"],serde_json::json!([[0,a],[1,z]]));
                matched+=1;
            }
        }
        assert!(matched>=20,"only {matched} observed context directions materialized");
        assert_eq!(result["claimsIdentity"],false);
        super::super::Field::parse(&result,p.c,2)?;
        Ok(())
    }
    #[test]fn relative_source_appearance_survives_view_gain_and_independently_reduces_local_residual()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:500_000_000,..Default::default()},&cancel);
        let (mut parent,_)=synthetic(7119,0);
        let (a,_)=synthetic(7119,1);let (z,_)=synthetic(7119,2);
        let sources=[a,z];
        let index=8*parent.w+8;let n=parent.support.len();
        // An unfamiliar local retake has displaced the center's observed
        // latent feature relative to its neighbors, while references have
        // different gain/offset and independently missing regions.
        for k in 0..parent.c{parent.values[k*n+index]+=0.12;}
        let result=super::super::plan_assessed(&sources,&parent,&mut b)?;
        let interval=result["assessment"]["cells"].as_array().unwrap().iter().find(|r|r["index"]==index).expect("actual relative source interval");
        assert_eq!(interval["observation"],"source-ring-contrast/1");
        let delta=result["cells"].as_array().unwrap().iter().find(|r|r["index"]==index).expect("actual relative feature correction");
        let before=super::super::assess(&result,&parent,2,&mut b)?.unwrap();
        let k=interval["channel"].as_u64().unwrap()as usize;
        assert!(delta["delta"][k].as_f64().unwrap()<0.);
        let mut improved=parent.clone();
        for k in 0..parent.c{improved.values[k*n+index]+=delta["delta"][k].as_f64().unwrap();}
        let after=super::super::assess(&result,&improved,2,&mut b)?.unwrap();
        let distance=|v:&serde_json::Value|v["cells"].as_array().unwrap().iter().find(|r|r["index"]==index).unwrap()["distance"].as_f64().unwrap();
        println!("held-out local relative observation residual {} -> {}",distance(&before),distance(&after));
        assert!(distance(&after)<distance(&before));
        // Removing the actual neighboring evidence does not establish a
        // conveniently smaller score: that comparison becomes unavailable.
        improved.support[index+1]=0.;
        let hidden=super::super::assess(&result,&improved,2,&mut b)?.unwrap();
        assert!(hidden["cells"].as_array().unwrap().iter().all(|r|r["index"]!=index));
        let mut tampered=result.clone();
        let row=tampered["assessment"]["cells"].as_array_mut().unwrap().iter_mut().find(|r|r["index"]==index).unwrap();
        row["observation"]=serde_json::json!("unobserved-magic");
        assert!(super::super::Field::parse(&tampered,parent.c,2).is_err());
        Ok(())
    }
    #[test]fn partial_visible_neighborhoods_recover_held_out_correspondence_without_hidden_pixels()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut totals=[0usize;5];
        for seed in [8019u64,21957,37793,40831]{
            let (mut p,_)=synthetic(seed,0);
            let(mut a,mut at)=synthetic(seed,1);let(mut z,mut zt)=synthetic(seed,2);
            // Independently placed partial occlusions on top of broad,
            // differently transformed and cropped source views.
            for i in 0..p.support.len(){
                let x=i%p.w;let y=i/p.w;
                if (x+3*y)%11==0{p.support[i]=0.;}
                if (2*x+3*y+1)%11==0{if let Some(j)=at[i].take(){a.support[j]=0.;}}
                if (3*x+y+2)%11==0{if let Some(j)=zt[i].take(){z.support[j]=0.;}}
            }
            let sources=[a,z];let truth=[at,zt];
            let mut b=Budget::new(crate::operative::Limits{work:1_300_000_000,..Default::default()},&cancel);
            let complete=consensus(&p,&sources,&mut b)?.unwrap();
            let partial=partial_consensus(&p,&sources,&mut b)?.expect("complete partial evidence grant");
            let score=|rows:&[Matches]|{
                let mut correct=0;let mut wrong=0;
                for i in 0..p.support.len(){if let(Some(a),Some(z))=(rows[0][i],rows[1][i]){
                    if Some(a.0)==truth[0][i]&&Some(z.0)==truth[1][i]{correct+=1;}else{wrong+=1;}
                }}
                (correct,wrong)
            };
            let (a,z)=score(&complete);let (pa,pz)=score(&partial);
            totals[0]+=a;totals[1]+=z;totals[2]+=pa;totals[3]+=pz;
            totals[4]+=(0..p.support.len()).filter(|&i|p.support[i]>0.&&truth.iter().all(|t|t[i].is_some())).count();
            // The complete ring path and partial path admit disjoint
            // observations. The latter must not read any hidden bytes.
            for i in 0..p.support.len(){if partial[0][i].is_some()&&partial[1][i].is_some(){
                assert!(p.support[i]>0.);
                for(v,rows)in partial.iter().enumerate(){assert!(sources[v].support[rows[i].unwrap().0]>0.);}
            }}
            let mut hidden=sources.clone();
            for map in &mut hidden{for j in 0..map.support.len(){if map.support[j]==0.{for k in 0..map.c{let n=map.support.len();map.values[k*n+j]=99999.+k as f64*j as f64;}}}}
            let mut b=Budget::new(crate::operative::Limits{work:1_300_000_000,..Default::default()},&cancel);
            assert_eq!(partial,partial_consensus(&p,&hidden,&mut b)?.unwrap());
        }
        println!("partially occluded held-out cells: {} applicable, complete {} true/{} false, additional partial {} true/{} false",totals[4],totals[0],totals[1],totals[2],totals[3]);
        assert!(totals[2]>0&&totals[3]*10<totals[2]);
        Ok(())
    }
    #[test]fn ordinary_creation_plan_applies_only_corroborated_partially_visible_source_directions()->Result<()>{
        let cancel=AtomicBool::new(false);
        let (mut p,_)=synthetic(92771,0);
        let(mut a,at)=synthetic(92771,1);let(mut z,zt)=synthetic(92771,2);
        // Produce independent observations whose color/lighting envelopes
        // agree, while parent composition still has a small local error.
        for (view,map) in [&mut p,&mut a,&mut z].into_iter().enumerate(){
            let n=map.support.len();
            for k in 0..map.c{for i in 0..n{if map.support[i]>0.{
                map.values[k*n+i]=(map.values[k*n+i]-17.*view as f64)/(1.+0.7*view as f64+0.2*k as f64);
                if view==0{map.values[k*n+i]+=0.12;}
            }}}
        }
        let n=p.support.len();
        for i in 0..n{
            let x=i%p.w;let y=i/p.w;
            if (x+3*y)%11==0{p.support[i]=0.;}
            if (2*x+3*y+1)%11==0{if let Some(j)=at[i]{a.support[j]=0.;}}
            if (3*x+y+2)%11==0{if let Some(j)=zt[i]{z.support[j]=0.;}}
        }
        for map in [&mut p,&mut a,&mut z]{
            let sum=map.support.iter().sum::<f64>();
            for k in 0..map.c{
                let m=(0..n).map(|i|map.support[i]*map.values[k*n+i]).sum::<f64>()/sum;
                map.moments.mean[k]=m;map.moments.spread[k]=libm::sqrt((0..n).map(|i|map.support[i]*(map.values[k*n+i]-m).powi(2)).sum::<f64>()/sum);
            }
        }
        let sources=[a,z];let mut b=Budget::new(crate::operative::Limits{work:1_300_000_000,..Default::default()},&cancel);
        let full=consensus(&p,&sources,&mut b)?.unwrap();
        let partial=partial_consensus(&p,&sources,&mut b)?.unwrap();
        let plan=super::super::plan_assessed(&sources,&p,&mut b)?;
        let mut count=0;let mut before=0.;let mut after=0.;
        super::super::Field::parse(&plan,p.c,2)?;
        for row in plan["cells"].as_array().unwrap(){
            let i=row["index"].as_u64().unwrap()as usize;
            if full[0][i].is_some()||full[1][i].is_some(){continue;}
            if let (Some((a,_)),Some((z,_)))=(partial[0][i],partial[1][i]){
                if at[i]!=Some(a)||zt[i]!=Some(z){continue;}
                assert_eq!(row["witnesses"],serde_json::json!([[0,a],[1,z]]));
                count+=1;
                for k in 0..p.c{
                    let target=(sources[0].value(k,a)+sources[1].value(k,z))*0.5;
                    let delta=row["delta"][k].as_f64().unwrap();
                    before+=(p.value(k,i)-target).powi(2);
                    after+=(p.value(k,i)+delta-target).powi(2);
                }
            }
        }
        println!("actual local creation plan: {count} partially visible corroborated directions, squared residual {before} -> {after}");
        assert!(count>=10&&after<before);
        Ok(())
    }
    #[test]fn contradictory_reference_cycles_and_hidden_ring_bytes_do_not_create_identity()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:500_000_000,..Default::default()},&cancel);
        let(p,_)=synthetic(101,0);let(mut a,_)=synthetic(101,1);let(z,_)=synthetic(101,2);
        let before=consensus(&p,&[a.clone(),z.clone()],&mut b)?.unwrap();
        let n=a.support.len();
        for j in 0..n{if a.support[j]==0.{for k in 0..a.c{a.values[k*n+j]=12345.+j as f64;}}}
        let after=consensus(&p,&[a,z],&mut b)?.unwrap();assert_eq!(before,after);
        let(a,_)=synthetic(101,1);let(z,_)=synthetic(99999,2);
        let unrelated=consensus(&p,&[a,z],&mut b)?.unwrap();
        // A random corpus may have incidental cycle coincidences; a cycle
        // is not a semantic acceptance rule. The independent contradiction
        // must, however, eliminate most of the admitted same-source support.
        let count=|x:&[Matches]|x[0].iter().flatten().count();
        assert!(count(&unrelated)*4<count(&before));
        Ok(())
    }
}
