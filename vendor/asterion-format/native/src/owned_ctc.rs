//! Metered blank-0 CTC for an owned acoustic alignment graph. Training
//! evidence supplies its actual time and label extents; absent or
//! impossible observations never count as acquired competence.
use crate::{owned_inference::{Budget, Tensor}, Result};
use std::sync::atomic::AtomicBool;

fn log_add(a: f64, z: f64) -> f64 {
    if a == f64::NEG_INFINITY { return z; }
    if z == f64::NEG_INFINITY { return a; }
    let top = a.max(z);
    top + libm::log1p(libm::exp(a.min(z) - top))
}
fn bound_integer(value: f32, limit: usize) -> Result<usize> {
    if !value.is_finite() || value < 0.0 || value.fract() != 0.0 || value as f64 > limit as f64 {
        return Err("E_EVIDENCE: exact nonnegative CTC index/length required".into());
    }
    Ok(value as usize)
}
fn extent(a: usize, z: usize) -> Result<usize> {
    a.checked_mul(z).ok_or_else(|| "E_LIMIT: CTC state extent".into())
}

/// BTC logits. Each target row is [valid_frames, phoneme_count, ...codes]
/// with zero padding past the observed nonblank phonemes. The two
/// lengths must be measured inputs; neither is inferred from logits.
pub(super) fn loss(
    prediction: &Tensor, target: &Tensor, weight: f64, gradient: &mut [f64],
    b: &mut Budget, cancelled: &AtomicBool,
) -> Result<f64> {
    let [batch, frames, classes] = prediction.shape.as_slice() else {
        return Err("E_MODEL: CTC requires BTC logits".into());
    };
    let [target_batch, width] = target.shape.as_slice() else {
        return Err("E_EVIDENCE: CTC requires a rows tensor".into());
    };
    let (batch, frames, classes, width) = (*batch, *frames, *classes, *width);
    if batch == 0 || frames == 0 || classes < 2 || width < 3 || *target_batch != batch ||
        target.values.len() != extent(batch, width)? || gradient.len() != extent(extent(batch, frames)?, classes)? ||
        prediction.values.len() != gradient.len() || !weight.is_finite() || weight <= 0.0 {
        return Err("E_EVIDENCE: CTC topology does not match the observed labels".into());
    }
    let mut total = 0.0;
    for row in 0..batch {
        total += b.with_live_scope(|b| {
            let encoded = &target.values[row * width..(row + 1) * width];
            b.charge(u64::try_from(width)?, cancelled)?;
            let t = bound_integer(encoded[0], frames)?;
            let n = bound_integer(encoded[1], width - 2)?;
            if n == 0 || t == 0 || encoded[n + 2..].iter().any(|v| *v != 0.0) {
                return Err("E_EVIDENCE: CTC requires observed phonemes and zero-only padding".into());
            }
            let mut required = n;
            for (i, &label) in encoded[2..n + 2].iter().enumerate() {
                if bound_integer(label, classes - 1)? == 0 {
                    return Err("E_EVIDENCE: blank is not an observed phoneme".into());
                }
                if i > 0 && label == encoded[i + 1] {
                    required = required.checked_add(1).ok_or("E_LIMIT: CTC repeated observations")?;
                }
            }
            if t < required { return Err("E_EVIDENCE: phonemes cannot align to the measured clock".into()); }
            let states = extent(2, n)?.checked_add(1).ok_or("E_LIMIT: CTC states")?;
            let ac = extent(t, states)?;
            let lc = extent(t, classes)?;
            let scratch = ac.checked_add(lc)
                .and_then(|x| x.checked_add(3usize.checked_mul(states)?))
                .and_then(|x| x.checked_mul(8))
                .ok_or("E_LIMIT: CTC scratch extent")?;
            b.reserve(u64::try_from(scratch)?)?;
            let base = row * frames * classes;
            let logits = &prediction.values[base..base + lc];
            let out = &mut gradient[base..base + lc];
            let mut logp = vec![0.0; lc];
            for time in 0..t {
                b.charge(u64::try_from(classes)?.checked_mul(6).ok_or("E_LIMIT: CTC softmax work")?, cancelled)?;
                let k = time * classes;
                let values = &logits[k..k + classes];
                if values.iter().any(|x| !x.is_finite()) { return Err("E_NUMERIC: CTC logits".into()); }
                let maximum = values.iter().copied().fold(f32::NEG_INFINITY, f32::max) as f64;
                let log_sum = libm::log(values.iter().map(|x| libm::exp(*x as f64 - maximum)).sum());
                for i in 0..classes {
                    logp[k + i] = values[i] as f64 - maximum - log_sum;
                    out[k + i] = libm::exp(logp[k + i]);
                }
            }
            let labels: Vec<usize> = (0..states).map(|s| if s % 2 == 0 { 0 } else { encoded[s / 2 + 2] as usize }).collect();
            let step_work = u64::try_from(states)?.checked_mul(12).ok_or("E_LIMIT: CTC recurrence work")?;
            let neg = f64::NEG_INFINITY;
            let mut alpha = vec![neg; ac];
            alpha[0] = logp[0];
            alpha[1] = logp[labels[1]];
            for time in 1..t {
                b.charge(step_work, cancelled)?;
                let at = time * states;
                let prior = at - states;
                for s in 0..states {
                    let mut sum = alpha[prior + s];
                    if s > 0 { sum = log_add(sum, alpha[prior + s - 1]); }
                    if s > 1 && labels[s] != 0 && labels[s] != labels[s - 2] {
                        sum = log_add(sum, alpha[prior + s - 2]);
                    }
                    alpha[at + s] = sum + logp[time * classes + labels[s]];
                }
            }
            let normalizer = log_add(alpha[ac - 1], alpha[ac - 2]);
            if !normalizer.is_finite() { return Err("E_EVIDENCE: no admissible CTC alignment".into()); }
            let scale = weight / batch as f64 / n as f64;
            let mut beta = vec![neg; states];
            let mut next = vec![neg; states];
            beta[states - 1] = 0.0;
            beta[states - 2] = 0.0;
            for time in (0..t).rev() {
                b.charge(step_work, cancelled)?;
                let k = time * classes;
                for s in 0..states {
                    out[k + labels[s]] -= libm::exp(alpha[time * states + s] + beta[s] - normalizer);
                }
                b.charge(u64::try_from(classes)?, cancelled)?;
                for value in &mut out[k..k + classes] { *value *= scale; }
                if time > 0 {
                    let advance = |s: usize| beta[s] + logp[k + labels[s]];
                    for s in 0..states {
                        let mut sum = advance(s);
                        if s + 1 < states { sum = log_add(sum, advance(s + 1)); }
                        if s + 2 < states && labels[s + 2] != 0 && labels[s] != labels[s + 2] {
                            sum = log_add(sum, advance(s + 2));
                        }
                        next[s] = sum;
                    }
                    std::mem::swap(&mut beta, &mut next);
                }
            }
            Ok(-normalizer * scale)
        })?;
    }
    if !total.is_finite() || gradient.iter().any(|x| !x.is_finite()) {
        return Err("E_NUMERIC: nonfinite CTC objective".into());
    }
    Ok(total)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn tested(shape: Vec<usize>, logits: Vec<f32>, width: usize, code: Vec<f32>,
              work: u64, memory: u64, cancel: bool) -> Result<(f64, Vec<f64>)> {
        let batch = shape[0];
        let mut grad = vec![0.0; logits.len()];
        let prediction = Tensor::new(shape, logits)?;
        let target = Tensor::new(vec![batch, width], code)?;
        let mut b = Budget::new(memory, work);
        let got = loss(&prediction, &target, 1.0, &mut grad, &mut b, &AtomicBool::new(cancel))?;
        assert_eq!(b.live_bytes, 0);
        Ok((got, grad))
    }
    #[test]
    fn ctc_sums_all_valid_paths_and_ignores_padded_frames() -> Result<()> {
        // With two frames and three equiprobable classes, the paths
        // [blank,1], [1,blank] and [1,1] each contribute 1/9.
        let (l, g) = tested(vec![1,3,3], vec![0.0;9], 4, vec![2.0,1.0,1.0,0.0], 4096, 4096, false)?;
        assert!((l - libm::log(3.0)).abs() < 1e-12);
        for (i,want) in [0.,-1./3.,1./3.,0.,-1./3.,1./3.,0.,0.,0.].iter().enumerate() {
            assert!((g[i] - want).abs() < 1e-12);
        }
        Ok(())
    }
    #[test]
    fn ctc_repeated_phoneme_requires_blank_and_gradient_matches_difference() -> Result<()> {
        // Three frames allow exactly one valid collapse to [1,1]: [1,blank,1].
        let x = vec![0.2,-0.1,0.4,0.5,-0.3,0.25];
        let run = |values| tested(vec![1,3,2], values, 4, vec![3.,2.,1.,1.], 4096,4096,false);
        let (l,g) = run(x.clone())?;
        let expected = ((libm::log(libm::exp(x[0] as f64) + libm::exp(x[1] as f64)) - x[1] as f64)
            + (libm::log(libm::exp(x[2] as f64) + libm::exp(x[3] as f64)) - x[2] as f64)
            + (libm::log(libm::exp(x[4] as f64) + libm::exp(x[5] as f64)) - x[5] as f64)) / 2.0;
        assert!((l - expected).abs() < 1e-12);
        for i in 0..x.len() {
            let mut plus = x.clone(); plus[i] += 0.001;
            let mut minus = x.clone(); minus[i] -= 0.001;
            let delta = plus[i] as f64 - minus[i] as f64;
            let numerical = (run(plus)?.0 - run(minus)?.0) / delta;
            assert!((g[i] - numerical).abs() < 1e-6);
        }
        Ok(())
    }
    #[test]
    fn ctc_batch_reduces_by_each_observed_label_count() -> Result<()> {
        // One frame with one observed phoneme: P=1/3. Three frames with
        // repeated phonemes: sole valid alignment has P=1/27 and length 2.
        let (l, g) = tested(vec![2,3,3], vec![0.0;18], 4,
            vec![1.,1.,2.,0., 3.,2.,1.,1.], 4096,4096,false)?;
        assert!((l - 1.25 * libm::log(3.0)).abs() < 1e-12);
        assert!(g[3..9].iter().all(|v| *v == 0.0));
        for row in g.chunks_exact(3) { assert!(row.iter().sum::<f64>().abs() < 1e-12); }
        Ok(())
    }
    #[test]
    fn ctc_rejects_bad_evidence_and_respects_budget_cancel() {
        let run = |code, work, mem, cancel| tested(vec![1,2,3], vec![0.0;6],4,code,work,mem,cancel);
        for code in [vec![2.,2.,1.,1.], vec![2.,1.,0.,0.], vec![2.,1.,1.,2.], vec![3.,1.,1.,0.],
                     vec![2.,1.5,1.,0.], vec![2.,1.,3.,0.], vec![2.,0.,0.,0.]] {
            assert!(run(code,4096,4096,false).is_err());
        }
        let good = vec![2.,1.,1.,0.];
        assert!(run(good.clone(),1,4096,false).is_err());
        assert!(run(good.clone(),4096,1,false).is_err());
        assert!(run(good,4096,4096,true).is_err());
    }
}
