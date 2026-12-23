//! Future native regressions, intentionally unexecuted in the code-only phase.
//! These authored structural counterexamples are not Character quality evidence.
use asterion_store::derivatives;
use asterion_store::operative::{Budget, Limits};
use serde_json::{json, Value};
use std::sync::atomic::AtomicBool;

fn partial_character() -> Value {
    let availability = json!({"schema":"asterion.character-vocal-availability/1","canonicalIdentity":"CH-authored-fixture",
        "state":"missing-evidence","scope":"currently-retained-authorized-knowledge","sampleObjects":[],"mechanismObjects":[],
        "sampleCount":0,"playbackAvailable":false,"identityRealizationAvailable":false,"identityMechanism":null,
        "constructionComplete":false,"independentAcceptance":"required","evidenceScope":["authored-visual-only-source"],
        "summary":"No attributed recordings are retained in this revision.","missingObligations":[
            {"role":"character.voice.samples","state":"missing-evidence"}, {"role":"character.voice.mechanisms","state":"not-acquired"}]});
    let mut snapshot = json!({"profile":"K01","namespace":"authored-owner","revision":"authored-revision",
        "objects":{"identity":{"id":"identity","type":"character:identity","payload":{"canonicalForm":"CH-authored-fixture",
            "name":"Authored structural counterexample","voice":{"availability":availability}}},
            "model":{"id":"model","payload":{"vertices":[[0,0,0],[1,0,0],[0,1,0]],"faces":[[0,1,2]]}}},
        "content":{"character.identity":["identity"],"character.model":["model"],"character.canonical":["canonical"],
            "character.clinical":["clinical"],"character.details":["detail"],"character.voice.samples":[],"character.voice.mechanisms":[]},
        "resources":{},"mechanisms":{},"operations":{},"assertions":{},"relations":[],"data":{}});
    for role in ["canonical", "clinical", "detail"] {
        snapshot["objects"][role] = json!({"id":role,"payload":{"paths":[{"id":"actual-test-path","points":[[0,0],[1,1]]}],
            "palette":{"foreground":[0,0,0]},"legend":{"path":"authored structural evidence only"},"independent":true}});
    }
    snapshot
}

#[test]
fn missing_voice_preserves_structural_visual_admission_without_accepting_vocal_obligations() {
    let source = partial_character(); let before = source.clone(); let cancel = AtomicBool::new(false);
    let mut grant = Budget::new(Limits::default(), &cancel);
    let result = derivatives::validate_bounded(&source, &json!({}), &mut grant).unwrap();
    assert_eq!(source, before);
    assert_eq!(result["state"], "structurally-admissible");
    assert_eq!(result["vocalAvailability"]["constructionComplete"], false);
    assert_eq!(result["vocalAvailability"]["independentVocalAcceptance"], "incomplete");
    assert_eq!(result["incompleteCapabilities"].as_array().unwrap().len(), 2);
    assert_eq!(result["implementationComplete"], false); assert_eq!(result["runtimeVerified"], false);
    let mut grant = Budget::new(Limits::default(), &cancel);
    let card = derivatives::select_bounded(&source, &json!({"object":"identity"}), &mut grant).unwrap();
    assert!(card["content"]["voiceSamples"].as_array().unwrap().is_empty());
    assert_eq!(card["content"]["voiceAvailability"]["canonicalIdentity"], "CH-authored-fixture");
    assert_eq!(card["content"]["voiceAvailability"]["state"], "missing-evidence");
}

#[test]
fn empty_roles_cannot_hide_missing_voice_as_complete_inapplicable_or_unrecorded() {
    let cancel = AtomicBool::new(false);
    for state in [Some("acquired"), Some("inapplicable"), None] {
        let mut source = partial_character();
        if let Some(state) = state { source["objects"]["identity"]["payload"]["voice"]["availability"]["state"] = json!(state); }
        else { source["objects"]["identity"]["payload"]["voice"] = json!({}); }
        source["applicability"] = json!({"character.voice.samples":{"status":"inapplicable"},"character.voice.mechanisms":{"status":"inapplicable"}});
        let mut grant = Budget::new(Limits::default(), &cancel);
        let result = derivatives::validate_bounded(&source, &json!({}), &mut grant).unwrap();
        assert_eq!(result["state"], "incomplete");
        assert!(!result["failures"].as_array().unwrap().is_empty());
        assert_eq!(result["vocalAvailability"]["constructionComplete"], false);
    }
}

#[test]
fn forged_recording_availability_is_not_a_playable_sample() {
    let mut source = partial_character();
    source["objects"]["identity"]["payload"]["voice"]["availability"]["sampleCount"] = json!(1);
    source["objects"]["identity"]["payload"]["voice"]["availability"]["playbackAvailable"] = json!(true);
    source["objects"]["identity"]["payload"]["voice"]["availability"]["sampleObjects"] = json!(["absent-recording"]);
    let cancel = AtomicBool::new(false); let mut grant = Budget::new(Limits::default(), &cancel);
    let result = derivatives::validate_bounded(&source, &json!({}), &mut grant).unwrap();
    assert_eq!(result["state"], "incomplete");
    assert_eq!(result["vocalAvailability"]["sampleCount"], 0);
    assert_eq!(result["vocalAvailability"]["playbackAvailable"], false);
}
