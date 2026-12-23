//! Synthetic policy-level fixtures only. These are neither signed receipts
//! nor production topology examples; no evaluator or acquisition runs here.
use super::*;
use crate::operative::Limits;
use std::sync::atomic::AtomicBool;

fn sha(label: &str) -> String {
    format!("{:x}", Sha256::digest(label.as_bytes()))
}
fn uuid(n: usize) -> String {
    format!("5c324512-3255-47e1-a26e-{n:012x}")
}

struct Bindings {
    request: Value,
    progress: Value,
    lineage: Value,
    checked: Checked,
}
impl Bindings {
    fn check(&self) -> Result<()> {
        let c = AtomicBool::new(false);
        let mut b = Budget::new(Limits::default(), &c);
        admit(
            &self.request,
            &self.progress,
            &self.lineage,
            &self.checked,
            &mut b,
        )
    }
    fn edit_result(&mut self, edit: impl FnOnce(&mut Value)) {
        let signed = &mut self.lineage["preCreator"]["signed"];
        let mut message: Value = serde_json::from_str(signed.as_str().unwrap()).unwrap();
        edit(&mut message);
        *signed = json!(message.to_string());
    }
}

fn witness(lineage: &Value) -> Value {
    let mut instruments = json!({});
    let mut observed = json!({});
    for (i, key) in METRICS.iter().enumerate() {
        let owner = format!("observer-{i}");
        let identity = if i < 2 {
            format!("G11/D23/K06/{key}")
        } else {
            key.to_string()
        };
        instruments[*key] =
            json!({"owner":owner,"revision":sha(&owner),"identity":identity,"kind":"exact"});
        observed[*key] = json!({"owner":owner,"revision":sha(&owner),"inputDigest":sha(key),"receipt":format!("observation-{i}")});
    }
    let frozen = json!({"profile":"K06","gate":"G11","fixtures":["D23"],"identity":"task-1",
        "requestDigest":sha("evaluation"),"truthDigest":sha("sealed"),"workedEquations":&METRICS[2..],"instruments":instruments});
    let message = json!({"schema":"nexus.pre-creator-observation/1","creatorNamespace":lineage["namespace"],
        "seed":lineage["predecessors"][5],"seedObservation":{"task":"task-1","requestDigest":sha("evaluation"),
        "truthDigest":sha("sealed"),"observedSeedDigest":sha("seed-output"),"instruments":observed}});
    // Shape tests for already-authenticated messages, not valid DER keys.
    json!({"frozen":frozen,"signed":message.to_string(),"signatureDerHex":"0123456789abcdef","checkerSpkiHex":"abcd"})
}

fn bindings(profile: &str) -> Bindings {
    let mut predecessors = vec![];
    for (i, name) in ORDER
        .iter()
        .take_while(|name| **name != profile)
        .enumerate()
    {
        predecessors.push(json!({"profile":name,"namespace":uuid(i),"revision":sha(&format!("{name}-head")),
            "manifestChunk":sha(&format!("{name}-manifest")),"closureDigest":sha(&format!("{name}-closure")),
            "candidateSha256":sha(&format!("{name}-bytes"))}));
    }
    let mut lineage = json!({"schema":"asterion.initial-native-genesis-lineage/1","job":uuid(31),"profile":profile,
        "namespace":uuid(32),"requestSha256":sha("request"),"checkpointSha256":sha("result"),
        "signerSha256":sha("evidence"),"approvalBinding":sha("approval"),"operatorSpkiPin":sha("operator"),
        "modelRevision":sha("model"),"selectorDigest":sha("selector"),"planSha256":sha("plan"),
        "heldOutSha256":[sha("held")],"predecessors":predecessors,"preCreator":null});
    if profile == "E09" {
        lineage["preCreator"] = witness(&lineage);
    }
    let params = json!({"u":{"shape":[1]},"v":{"shape":[1]}});
    let request = json!({"schema":storage::DOMAIN,"job":uuid(31),"profile":profile,
        "authority":{"partition":"construction","learningAllowed":true,"sealedTruth":false,"maximumStorageBytes":134217728,
            "originals":[sha("a"),sha("b")]},
        "proposal":{"architecture":{"profile":profile,"parameters":params,"source":{"author":"asterion-developed",
            "purpose":"initial-owned-acquisition","approvalBinding":sha("approval"),"ownedArchitecture":{"profile":profile}}},
            "acquisition":{"steps":2,"stages":[{"weight":1},{"weight":1}]}},
        "samples":[{"stage":"stage-0","evidence":[sha("a")],"sampleSha256":sha("sample-a")},
            {"stage":"stage-1","evidence":[sha("b")],"sampleSha256":sha("sample-b")}]});
    let stages = json!([
        {"name":"stage-0","graph":"left","objectives":[{"target":"/left"}]},
        {"name":"stage-1","graph":"right","objectives":[{"target":"/right"}]}]);
    let checked = Checked {
        graphs: BTreeMap::from([
            ("left".into(), json!({"parameters":{"u":{}}})),
            ("right".into(), json!({"parameters":{"v":{}}})),
        ]),
        program: json!({"profile":profile}),
        parameters: params,
        recipe: json!({"steps":2,"stages":stages}),
    };
    let obj = |i: usize| {
        operative::digest(
            "native-acquisition-objectives",
            &json!({"graph":stages[i]["graph"],"objectives":stages[i]["objectives"]}),
        )
        .unwrap()
    };
    let bank = json!({"corpus":{"schema":storage::DOMAIN,"requestSha256":sha("request")},"stageCounts":{"stage-0":1,"stage-1":1}});
    let mut progress = json!({"schema":storage::RECEIPT,"storage":"native-spans","job":uuid(31),"profile":profile,
        "signerSha256":sha("evidence"),"sourceRevision":sha("request"),"requestSha256":sha("request"),
        "phase":"private-component-acquisition","maximumStorageBytes":134217728,"complete":true,
        "gradientMovement":true,"movedParameters":["u","v"],"acquisitionPerformed":true,"sealedTruthConsumed":false,
        "accepted":false,"packageCreated":false,"qualityVerified":false,"canonicalWrite":false,"tensorSha256":{"u":sha("u"),"v":sha("v")},
        "last":{"step":2,"stage":"stage-1","objective":obj(1),"sample":0,"evidence":[sha("b")]}});
    progress["checkpoint"] = json!({"schema":"asterion.native-acquisition-checkpoint/1","step":2,
        "sourceRevision":sha("request"),"cursors":{"stage-0":1,"stage-1":1},
        "program":operative::digest("native-acquisition-program",&checked.program).unwrap(),
        "recipe":operative::digest("native-acquisition-recipe",&checked.recipe).unwrap(),
        "samples":operative::digest("native-acquisition-samples",&bank).unwrap(),
        "parameters":{"u":{"tensor":{"shape":[1],"sha256":sha("u")},"step":1,
            "acquisition":{"updates":1,"evidence":[sha("a")],"objectives":[obj(0)]}},
         "v":{"tensor":{"shape":[1],"sha256":sha("v")},"step":1,
            "acquisition":{"updates":1,"evidence":[sha("b")],"objectives":[obj(1)]}}}});
    Bindings {
        request,
        progress,
        lineage,
        checked,
    }
}

#[test]
fn executable_prefixes_follow_the_canonical_sixteen_role_order() {
    for profile in &ORDER[7..] {
        let mut s = bindings(profile);
        s.check().unwrap();
        s.lineage["predecessors"].as_array_mut().unwrap().pop();
        assert!(
            s.check().is_err(),
            "{profile} missing immediate predecessor"
        );
        let mut s = bindings(profile);
        s.lineage["predecessors"].as_array_mut().unwrap().swap(0, 1);
        assert!(s.check().is_err(), "{profile} misordered prefix");
    }
    assert!(bindings("K06").check().is_err());
    let mut s = bindings("E08");
    s.lineage["preCreator"] = witness(&s.lineage);
    assert!(s.check().is_err());
}

#[test]
fn circular_substituted_or_extra_predecessors_never_complete_the_prefix() {
    for field in ["namespace", "candidateSha256"] {
        let mut s = bindings("E09");
        s.lineage["predecessors"][11][field] = s.lineage["predecessors"][4][field].clone();
        assert!(s.check().is_err(), "{field}");
    }
    let mut s = bindings("E09");
    s.lineage["predecessors"][8]["namespace"] = s.lineage["namespace"].clone();
    assert!(s.check().is_err());
    let mut s = bindings("E09");
    s.lineage["predecessors"]
        .as_array_mut()
        .unwrap()
        .push(json!({"profile":"E09"}));
    assert!(s.check().is_err());
    let mut s = bindings("E09");
    s.lineage["predecessors"][5]["closureDigest"] = json!(sha("foreign"));
    assert!(s.check().is_err());
}

#[test]
fn exact_cross_stage_membership_is_stronger_than_a_global_original_set() {
    for field in ["evidence", "objectives"] {
        let mut s = bindings("E03");
        let params = &mut s.progress["checkpoint"]["parameters"];
        let before = params["u"]["acquisition"][field].clone();
        params["u"]["acquisition"][field] = params["v"]["acquisition"][field].take();
        params["v"]["acquisition"][field] = before;
        assert!(s.check().is_err(), "exchanged stage {field}");
    }
    let mut s = bindings("E03");
    s.progress["checkpoint"]["parameters"]["u"]["step"] = json!(2);
    s.progress["checkpoint"]["parameters"]["u"]["acquisition"]["updates"] = json!(2);
    assert!(s.check().is_err());
    let mut s = bindings("E03");
    s.progress["last"]["sample"] = json!(26);
    assert!(s.check().is_err());
    let mut s = bindings("E03");
    s.progress["checkpoint"]["cursors"]["stage-0"] = json!(0);
    assert!(s.check().is_err());
}

#[test]
fn held_out_truth_and_samples_cannot_be_used_as_training_data() {
    for leaked in ["a", "sample-b"] {
        let mut s = bindings("E09");
        s.lineage["heldOutSha256"] = json!([sha(leaked)]);
        assert!(s.check().is_err());
    }
    let mut s = bindings("E09");
    s.lineage["preCreator"]["frozen"]["truthDigest"] = json!(sha("a"));
    s.edit_result(|v| v["seedObservation"]["truthDigest"] = json!(sha("a")));
    assert!(s.check().is_err());
    let mut s = bindings("E09");
    s.edit_result(|v| {
        v["seedObservation"]["instruments"][METRICS[2]]["inputDigest"] = json!(sha("b"))
    });
    assert!(s.check().is_err());
}

#[test]
fn no_private_study_or_unapproved_claim_can_self_promote() {
    for key in [
        "accepted",
        "qualityVerified",
        "canonicalWrite",
        "packageCreated",
        "sealedTruthConsumed",
        "gradientMovement",
        "complete",
    ] {
        let mut s = bindings("E07");
        s.progress[key] = json!(!s.progress[key].as_bool().unwrap());
        assert!(s.check().is_err(), "{key}");
    }
    let mut s = bindings("E07");
    s.request["proposal"]["architecture"]["source"]["purpose"] = json!("private-component-study");
    assert!(s.check().is_err());
    let mut s = bindings("E07");
    s.progress["movedParameters"] = json!(["u", "u"]);
    assert!(s.check().is_err());
    let mut s = bindings("E07");
    s.progress["tensorSha256"]["foreign"] = json!(sha("foreign"));
    assert!(s.check().is_err());
}

#[test]
fn stale_topology_approval_or_impossible_receipts_fail() {
    for k in ["recipe", "program", "samples", "sourceRevision"] {
        let mut s = bindings("E01");
        s.progress["checkpoint"][k] = json!(sha("elsewhere"));
        assert!(s.check().is_err(), "{k}");
    }
    for k in [
        "signerSha256",
        "requestSha256",
        "approvalBinding",
        "operatorSpkiPin",
        "selectorDigest",
        "planSha256",
        "checkpointSha256",
        "modelRevision",
    ] {
        let mut s = bindings("E01");
        s.lineage[k] = json!("0".repeat(64));
        assert!(s.check().is_err(), "{k}");
    }
    let mut s = bindings("E01");
    s.lineage["operatorSpkiPin"] = s.lineage["signerSha256"].clone();
    assert!(s.check().is_err());
}

#[test]
fn creator_requires_distinct_checker_and_exact_frozen_observation() {
    let mut s = bindings("E09");
    s.lineage["preCreator"] = Value::Null;
    assert!(s.check().is_err());
    let mut s = bindings("E09");
    s.lineage["operatorSpkiPin"] = json!(checker_digest("abcd").unwrap().to_string());
    assert!(s.check().is_err());
    let mut s = bindings("E09");
    s.lineage["preCreator"]["frozen"]["gate"] = json!("G10");
    assert!(s.check().is_err());
    let mut s = bindings("E09");
    s.lineage["preCreator"]["frozen"]["workedEquations"] = json!([]);
    assert!(s.check().is_err());
    let mut s = bindings("E09");
    s.edit_result(|v| v["creatorNamespace"] = json!(uuid(76)));
    assert!(s.check().is_err());
    let mut s = bindings("E09");
    s.edit_result(|v| {
        v["seedObservation"]["instruments"][METRICS[0]]["revision"] = json!(sha("other"))
    });
    assert!(s.check().is_err());
    let mut s = bindings("E09");
    let message = s.lineage["preCreator"]["signed"].as_str().unwrap();
    s.lineage["preCreator"]["signed"] =
        json!(format!(r#"{{"schema":"duplicated",{}"#, &message[1..]));
    assert!(s.check().is_err());
}

#[test]
fn cancellation_and_tiny_grants_restore_budget_without_proceeding() {
    let s = bindings("E09");
    for (cancel, maximum) in [(true, 4 << 20), (false, 16)] {
        let c = AtomicBool::new(cancel);
        let mut b = Budget::new(
            Limits {
                memory_bytes: maximum,
                ..Limits::default()
            },
            &c,
        );
        assert!(admit(&s.request, &s.progress, &s.lineage, &s.checked, &mut b).is_err());
        assert_eq!(b.limits.memory_bytes, maximum);
    }
}

#[test]
fn private_inspection_cannot_relabel_a_fit_or_import_another_stage_bank() {
    let c = AtomicBool::new(false);
    let inspect = |s: &Bindings| {
        check_model(
            &s.request,
            &s.progress,
            &s.checked,
            &mut Budget::new(Limits::default(), &c),
        )
    };
    let mut s = bindings("E07");
    inspect(&s).unwrap();
    s.checked.program["architecture"] = json!({"source":"relabelled"});
    assert!(inspect(&s).is_err());
    let mut s = bindings("E07");
    s.progress["requestSha256"] = json!(sha("different sample bank"));
    assert!(inspect(&s).is_err());
    let mut s = bindings("E07");
    let row = s.request["samples"][0].clone();
    s.request["samples"].as_array_mut().unwrap().push(row);
    assert!(inspect(&s).is_err());
}
