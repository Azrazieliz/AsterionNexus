//! A Nexus private construction grant may request one real, fully shadowed
//! forward matrix per operator in this signed slice. It is *not* a driver
//! qualification, a permissive tolerance or an endorsement of a backend.
//! No proposal can supply its own acceleration policy through this path.
use super::*;

const GPU: &str = "vulkan-f32-exact-forward/1";
const BOTH: &str = "htp-f16-vulkan-f32-exact-forward/1";

pub(crate) fn matrix_trial_policy(mode: &Value) -> Result<Value> {
    let mut routes = match mode.as_str() {
        Some(GPU) => Vec::new(),
        Some(BOTH) => vec![json!({"backend":"qnn-htp","precision":"float16"})],
        _ => return Err("E_PERMISSION: unknown private matrix check".into()),
    };
    routes.push(json!({"backend":"vulkan","precision":"float32"}));
    let rule = json!({"routes":routes,"required":false,"verification":"all-output-elements",
        "absoluteTolerance":0,"relativeTolerance":0,"maximumDispatchNanoseconds":2_000_000_000u64});
    Ok(json!({"schema":"asterion.acceleration-policy/1","operations":{
        "linear":{"forward":rule},"batch_matmul":{"forward":rule}
    }}))
}

// Called both before the signed result leaves private storage and on every
// resume, catalog verification and edition preparation. No prior grant gains
// an accelerated route by importing metadata from a later job.
pub(crate) fn check_matrix_receipt(request: &Value, receipt: &Value) -> Result<()> {
    let choice = request["authority"].get("matrixDeviceCheck");
    if choice != receipt.get("matrixDeviceCheck") {
        return Err("E_STALE: private matrix grant changed".into());
    }
    let Some(mode) = choice else { return Ok(()) };
    let policy = &receipt["checkpoint"]["numericalPolicy"];
    let dispatch = &receipt["dispatch"];
    if request["proposal"]["acquisition"]["device"] != "native"
        || policy["reference"] != "native-f32-edges-f64-adjoints-adamw-v1"
        || policy["acceleration"] != matrix_trial_policy(mode)?
        || dispatch["schema"] != "asterion.actual-dispatch-receipt/1"
        || dispatch["productionCompetenceEstablished"] != false
        || dispatch["qnnOptimizer"] != false || dispatch["qnnParameterAcquisition"] != false
    {
        return Err("E_STALE: altered private matrix verification policy".into());
    }
    let paths = dispatch["paths"].as_array().ok_or("E_TYPE: actual matrix dispatch paths")?;
    let mut seen = [[false; 2]; 2];
    let mut used = [false; 2];
    for row in paths {
        let mut path = row["path"].as_str().ok_or("E_TYPE: actual dispatch path")?.split('/');
        let (Some(op), Some(phase), Some(route), Some(precision), Some(status), None) =
            (path.next(), path.next(), path.next(), path.next(), path.next(), path.next())
            else { return Err("E_INTEGRITY: malformed dispatch receipt".into()) };
        if route == "cpu-reference" { continue; }
        let i = match op {
            "linear" => 0, "batch_matmul" => 1,
            _ => return Err("E_PERMISSION: unexpected device operation".into()),
        };
        let j = match (route, precision) {
            ("vulkan", "float32") => 0,
            ("qnn-htp", "float16") if mode == BOTH => 1,
            _ => return Err("E_PERMISSION: unsupported private matrix route".into()),
        };
        if seen[i][j] || phase != "forward" || row["calls"] != 1
            || row["qualifiedCallsWithoutRepeatedOracle"] != 0
            || !matches!(status, "0" | "1" | "2" | "3" | "5" | "6")
            || row["rejectedComparisons"].as_u64().is_none_or(|v| v > u64::from(status == "0"))
        {
            return Err("E_INTEGRITY: unexpected private matrix dispatch".into());
        }
        seen[i][j] = true;
        if status == "0" && row["rejectedComparisons"] == 0 {
            let device = &row["actualDevice"];
            if used[i] || row["submittedWork"].as_u64().is_none_or(|n| n == 0)
                || row["maximumAbsoluteError"].as_f64() != Some(0.)
                || row["maximumRelativeError"].as_f64() != Some(0.)
                || device["backend"] != route || device["precision"] != precision
                || device["runtimeAbi"] != 1
                || device["codeDigest"].as_str().is_none_or(|s| s.len()!=64 || !s.bytes().all(|c| c.is_ascii_hexdigit()))
                || device["backendBuild"].as_str().is_none_or(str::is_empty)
                || device["hardwareIdentity"].as_str().is_none_or(str::is_empty)
            {
                return Err("E_INTEGRITY: private device publication without an exact observation".into());
            }
            used[i] = true;
        }
    }
    Ok(())
}

pub(super) fn private(program: &Value) -> Result<bool> {
    let Some(mode) = program.get("policy").and_then(|p| p.get("matrixDeviceCheck"))
        else { return Ok(false) };
    if program["schema"] != "asterion.native-acquisition/1"
        || program["origin"] != "asterion-developed"
        || program["source"] != "owned-architecture-corpus"
        || program.get("accelerationPolicy").is_some()
        || program["policy"]["acceleration"] != matrix_trial_policy(mode)?
    {
        return Err("E_PERMISSION: altered private matrix check policy".into());
    }
    Ok(true)
}

impl State {
    pub(crate) fn private_matrix_trial(&self) -> bool { self.matrix_trial }

    // Consume on first eligible full reduction, even if admission then elects
    // the CPU. Never repeatedly assemble a candidate in a large paged loop.
    pub(super) fn matrix_available(&self, op: &str) -> bool {
        if !self.matrix_trial { return true; }
        cfg!(target_os = "android") && match op {
            "linear" => !self.matrix_seen[0],
            "batch_matmul" => !self.matrix_seen[1],
            _ => false,
        }
    }

    pub(super) fn begin_matrix(&mut self, op: &str, args: &[&Tensor], count: usize,
                               bytes: u64, free: u64) -> bool {
        if !self.matrix_available(op) { return false; }
        self.matrix_seen[usize::from(op == "batch_matmul")] = true;
        if u32::try_from(count).is_err()
            || args.iter().any(|t| t.shape.len() > 16 || u32::try_from(t.values.len()).is_err()
                || t.shape.iter().any(|&n| u32::try_from(n).is_err()))
            || bytes.saturating_mul(4).saturating_add(64 << 10) > free
        {
            return false;
        }
        // Missing/unknown thermal information is not headroom for an
        // optional experiment. Critical pressure during work still aborts
        // through the normal driver and host cancellation paths.
        #[cfg(target_os = "android")]
        if unsafe { asterion_accel_thermal_status_v1() } > 2 { return false; }
        true
    }
}

pub(super) fn fits(r: &Request, budget: &Budget) -> Result<bool> {
    let transfer = transfer_ceiling(r)?;
    let debit = r.maximum_work.saturating_add(transfer)
        .saturating_add(r.output.count.saturating_mul(2)).saturating_add(1);
    // At most two operators and two routes each. Even the worst case
    // retains over three quarters of the remaining work for the CPU path.
    Ok(debit <= budget.max_work.saturating_sub(budget.work) / 16
        && transfer <= r.maximum_bytes)
}

pub(super) fn exact(candidate: &[f32], reference: &[f32], c: &AtomicBool) -> Result<bool> {
    if candidate.len() != reference.len() { return Ok(false); }
    for (xs, ys) in candidate.chunks(4096).zip(reference.chunks(4096)) {
        cancellation(c)?;
        if xs.iter().zip(ys).any(|(x, y)| !x.is_finite() || x.to_bits() != y.to_bits()) {
            return Ok(false);
        }
    }
    Ok(true)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn private_forward_only_requires_exact_policy_and_no_overrides() {
        let mode = json!(BOTH);
        let policy = matrix_trial_policy(&mode).unwrap();
        let mut program = json!({"schema":"asterion.native-acquisition/1","origin":"asterion-developed",
            "source":"owned-architecture-corpus","policy":{"matrixDeviceCheck":mode,"acceleration":policy}});
        let mut state = State::default();
        state.configure(&program).unwrap();
        assert!(state.private_matrix_trial());
        assert_eq!(state.rules.len(), 2);
        assert!(!state.rules["linear/forward"].qualified);
        assert!(!state.rules.contains_key("linear/backward"));
        assert_eq!(state.rules["batch_matmul/forward"].routes[0].backend, 2);
        program["accelerationPolicy"] = policy;
        assert!(state.configure(&program).is_err());
        program.as_object_mut().unwrap().remove("accelerationPolicy");
        program["policy"]["acceleration"]["operations"]["linear"]["forward"]["relativeTolerance"] = json!(0.001);
        assert!(state.configure(&program).is_err());
        assert!(matrix_trial_policy(&json!("any-device")).is_err());
    }

    #[test]
    fn private_check_rejects_non_finites_signed_zero_and_cancelled_comparisons() {
        let c = AtomicBool::new(false);
        assert!(exact(&[1., -0.], &[1., -0.], &c).unwrap());
        assert!(!exact(&[0.], &[-0.], &c).unwrap());
        assert!(!exact(&[f32::NAN], &[f32::NAN], &c).unwrap());
        c.store(true, Ordering::Relaxed);
        assert!(exact(&[1.], &[1.], &c).is_err());
    }
}
