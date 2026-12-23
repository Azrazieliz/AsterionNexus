//! Smooth scalar functions used by actual rotation exponential charts. These
//! are functions of squared angle, so their derivatives exist at zero without
//! dividing by an arbitrary small-angle epsilon. Interval certificates use
//! their own enclosing series in `owned_mechanics_interval`, not these rounded
//! numerical evaluations.
use crate::Result;

/// A fixed conservative source work reservation for the bounded scalar path.
pub(crate) const WORK: u64 = 256;

/// `sinc-sqrt(s) = sin(sqrt(s))/sqrt(s)` and
/// `cos-sqrt(s) = cos(sqrt(s))`, with their analytic derivatives with respect
/// to `s`. The domain is finite `s >= 0`; the exact zero limits are explicit.
pub(crate) fn value_derivative(operator: &str, s: f64) -> Result<(f64, f64)> {
    if !s.is_finite() || s < 0. {
        return Err("E_NUMERIC: smooth squared-angle function requires finite nonnegative input".into());
    }
    let cosine = match operator {
        "sinc-sqrt" => false,
        "cos-sqrt" => true,
        _ => return Err("E_UNSUPPORTED: smooth squared-angle scalar function".into()),
    };
    if s == 0. {
        return Ok((1., if cosine { -0.5 } else { -1. / 6. }));
    }
    let (value, derivative) = if s <= 1. {
        // The entire Taylor series is well-conditioned on this interval.
        // Derivative terms are advanced directly; no division by s makes
        // subnormal positive arguments or the exact zero limit singular.
        let mut term = 1.;
        let mut sum = 1.;
        let mut derivative_term = if cosine { -0.5 } else { -1. / 6. };
        let mut derivative_sum = 0.;
        for k in 1..=18usize {
            let n = 2 * k;
            let denominator = if cosine { n * (n - 1) } else { n * (n + 1) };
            term *= -s / denominator as f64;
            sum += term;
            derivative_sum += derivative_term;
            let next_n = n + 2;
            let next_denominator = if cosine { next_n * (next_n - 1) } else { next_n * (next_n + 1) };
            derivative_term *= (-s / next_denominator as f64) * ((k + 1) as f64 / k as f64);
        }
        (sum, derivative_sum)
    } else {
        let angle = libm::sqrt(s);
        let sinc = libm::sin(angle) / angle;
        if cosine {
            (libm::cos(angle), -0.5 * sinc)
        } else {
            // Divide before multiplying by 1/2 so 2*s cannot overflow.
            (sinc, ((libm::cos(angle) - sinc) / s) * 0.5)
        }
    };
    if !value.is_finite() || !derivative.is_finite() {
        return Err("E_NUMERIC: smooth squared-angle evaluation is nonfinite".into());
    }
    Ok((value, derivative))
}
