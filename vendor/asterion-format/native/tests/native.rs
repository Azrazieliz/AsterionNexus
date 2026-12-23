use asterion_store::{
    canonical, compiler, component, executor::Environment, host, persistence::hash, scene,
    session::Session, Package,
};
use serde_json::{json, Value};
use std::{
    path::{Path, PathBuf},
    sync::atomic::AtomicBool,
};
fn fixture(path: &str) -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("../samples")
        .join(path)
}
fn sample(name: &str) -> PathBuf {
    fixture(&format!("packages/{name}"))
}
fn session(name: &str) -> Session {
    Session::open(&sample(name), &[], false, false).unwrap()
}
fn ask(s: &mut Session, q: Value) -> Value {
    s.request(&q, &AtomicBool::new(false)).unwrap()
}
#[test]
fn all_profiles_open_without_activation() {
    for e in std::fs::read_dir(fixture("packages")).unwrap() {
        let path = e.unwrap().path();
        let s = Session::open(&path, &[], false, false).unwrap();
        assert!(!s.active && !s.wasm && !s.writable);
        assert!(!s.manifest["id"].is_null());
        let _ = scene::render(&s, 640, 420, &AtomicBool::new(false)).unwrap();
    }
    let mut s = session("Acoustics.astk");
    ask(&mut s, json!({"method":"embedded","id":"Echo"}));
    assert_eq!(s.manifest["profile"], "asset");
    assert_eq!(
        ask(
            &mut s,
            json!({"method":"run","entry":"Echo/sampleTime","inputs":{"seconds":2}})
        )["result"],
        16000
    );
}
#[test]
fn compilation_matches_external_snapshot_goldens() {
    let d = tempfile::tempdir().unwrap();
    for (stem, rev) in [
        (
            "estimator",
            "84f44f07c5856d62322784756f91dd10cba51104e293ded2d0a98d37ab8853dc",
        ),
        (
            "cells",
            "ac396ffd9271dbc918f6982ce519e48f98658134584b1ca28eb0209d662bbd5b",
        ),
        (
            "waves",
            "439f5baa15759d9477e23cbd7a42917848f70a114739d20381b9428e85840fe9",
        ),
        (
            "archive",
            "a03fade0c36a07ef0d03fd71091ef4dfcde6320946e53b643719eec44cc4b62b",
        ),
    ] {
        let src = std::fs::read_to_string(fixture(&format!("source/{stem}.ast"))).unwrap();
        assert_eq!(
            compiler::compile(&src, &d.path().join(stem), &[]).unwrap(),
            rev
        );
        assert!(compiler::compile(&src, &d.path().join(stem), &[]).is_err());
    }
}
#[test]
fn deduction_inference_and_explicit_gaps() {
    let mut p = session("Inclusion.asterion");
    for (id, want) in [
        ("transmit", "proven"),
        ("square", "proven"),
        ("unresolved", "undefined"),
    ] {
        assert_eq!(
            ask(&mut p, json!({"method":"proof","id":id}))["state"],
            want
        );
    }
    let mut m = session("Projection.astmodel");
    let result = ask(
        &mut m,
        json!({"method":"infer","id":"linear","adapter":"adapter","conditioning":{"interface":"feature-pair/v1","values":[2,1]}}),
    );
    assert_eq!(result["values"].as_array().unwrap().len(), 2);
}
#[test]
fn wasm_requires_grant_and_a_compatible_pin() {
    let main = Package::open(fixture("native/Cranial.asterion")).unwrap();
    let deps = [
        Package::open(sample("ConceptMechanics.astk")).unwrap(),
        Package::open(sample("Ione.astk")).unwrap(),
    ];
    let env = Environment::new(&main, &deps).unwrap();
    let cancel = AtomicBool::new(false);
    let mut faces = vec![];
    for i in 0..3 {
        let params = json!({"strategy":i,"expression":65,"divergence":35});
        assert!(env
            .run("Cranial/construct", &params, 0)
            .unwrap_err()
            .to_string()
            .contains("E_PERMISSION"));
        let result = env
            .run_with("Cranial/construct", &params, 0, true, &cancel)
            .unwrap();
        assert!(result["trace"]
            .as_array()
            .unwrap()
            .iter()
            .any(|e| e["backend"] == component::BACKEND));
        faces.push(result["result"]["faces"].as_array().unwrap().len());
    }
    faces.sort();
    faces.dedup();
    assert_eq!(faces.len(), 3);
    let old = Package::open(sample("Cranial.asterion")).unwrap();
    let env = Environment::new(&old, &deps).unwrap();
    assert!(env
        .run_with(
            "Cranial/construct",
            &json!({"strategy":0,"expression":65,"divergence":35}),
            0,
            true,
            &cancel
        )
        .unwrap_err()
        .to_string()
        .contains("backend pin"));
}
#[test]
fn view_hits_motion_video_and_audio() {
    let mut s = session("Waves.asterion");
    let cancel = AtomicBool::new(false);
    let first = scene::render(&s, 920, 560, &cancel).unwrap();
    let hit = first
        .hits
        .iter()
        .find(|h| h.action["method"] == "activate")
        .unwrap();
    ask(
        &mut s,
        first.hit(hit.rect[0] + 5., hit.rect[1] + 5.).unwrap(),
    );
    let mut fingerprints = vec![];
    for n in [0, 5] {
        ask(&mut s, json!({"method":"tick","tick":n}));
        let f = scene::render(&s, 920, 560, &cancel).unwrap();
        assert!(f.diagnostic.is_none());
        fingerprints.push(hash(f.pixels.data()));
    }
    assert_ne!(fingerprints[0], fingerprints[1]);
    let mut clip = Session::open(&fixture("native/Phase.astk"), &[], false, false).unwrap();
    let mut center = vec![];
    for n in [0, 9] {
        ask(&mut clip, json!({"method":"tick","tick":n}));
        let img = scene::render(&clip, 640, 420, &cancel).unwrap();
        assert_eq!(img.diagnostic, None);
        center.push(hash(&img.pixels.data()[640 * 150 * 4..640 * 280 * 4]));
    }
    assert_ne!(center[0], center[1]);
    ask(&mut clip, json!({"method":"embedded","id":"SignalMedia"}));
    let pcm = ask(
        &mut clip,
        json!({"method":"pcm","resource":"tone","start":100,"frames":400}),
    );
    assert_eq!(pcm["frames"], 400);
    assert!(pcm["samples"]
        .as_array()
        .unwrap()
        .iter()
        .any(|n| n.as_i64().unwrap() > 500));
}
#[test]
fn branch_evolve_replay_rollback() {
    let d = tempfile::tempdir().unwrap();
    let copy = d.path().join("state.astmodel");
    std::fs::copy(sample("Calibration.astmodel"), &copy).unwrap();
    let dep = sample("Evaluator.asterion");
    let mut s = Session::open(&copy, &[dep], true, false).unwrap();
    let policy: Value =
        serde_json::from_slice(&std::fs::read(fixture("source/calibration-policy.json")).unwrap())
            .unwrap();
    let original = s.revision.clone();
    let root = s.manifest["parent"].as_str().unwrap().to_string();
    ask(&mut s, json!({"method":"branch","name":"trial"}));
    ask(
        &mut s,
        json!({"method":"rollback","expected":original,"target":root}),
    );
    assert_eq!(s.package.object(&root, "slope").unwrap()["value"], 1);
    let grant = hash(canonical(&policy).unwrap().as_bytes());
    let report = ask(
        &mut s,
        json!({"method":"evolve","expected":root,"policy":policy,"policyGrant":grant}),
    );
    assert_eq!(report["improved"], true);
    assert_eq!(report["selected"], 3);
    assert_eq!(report["revision"], original);
    assert_eq!(report["trials"].as_array().unwrap().len(), 6);
    let replay = ask(&mut s, json!({"method":"replay","id":report["experiment"]}));
    assert_eq!(replay["trials"], report["trials"]);
    ask(
        &mut s,
        json!({"method":"rollback","expected":report["revision"],"target":root}),
    );
    assert_eq!(s.package.head("trial").unwrap(), root);
    assert_eq!(s.package.head("main").unwrap(), original);
}
#[test]
fn shared_handle_closes_and_preserves_input_grants() {
    let id = host::open(sample("Acoustics.astk").to_str().unwrap(), &json!({})).unwrap();
    host::request(id, &json!({"method":"embedded","id":"Echo"})).unwrap();
    let bytes = host::range(id, "sound", 0, 4).unwrap();
    assert_eq!(&bytes, b"RIFF");
    assert_eq!(host::frame(id, 400, 240).unwrap().len(), 400 * 240 * 4);
    host::close(id);
    assert!(host::request(id, &json!({"method":"inspect"})).is_err());
}
#[test]
fn legacy_pins_open_and_execute_directly() {
    let base = Path::new(env!("CARGO_MANIFEST_DIR")).join("../examples/kinetic");
    let p = Package::open(base.join("Aperture.asterion")).unwrap();
    let deps = [
        Package::open(base.join("Motion.astk")).unwrap(),
        Package::open(base.join("Mechanism.astk")).unwrap(),
        Package::open(base.join("Palette.asta")).unwrap(),
    ];
    let env = Environment::new(&p, &deps).unwrap();
    for tick in 0..21 {
        let r = env.run("Aperture/frame", &json!({"tick":tick}), 0).unwrap();
        assert!(r["result"].is_object());
    }
    assert_eq!(p.manifest(&p.head("main").unwrap()).unwrap()["version"], 1);
}
#[test]
fn native_inverse_persists_only_the_selected_editable_vertex() {
    let d = tempfile::tempdir().unwrap();
    let path = d.path().join("section.astk");
    std::fs::copy(sample("Section.astk"), &path).unwrap();
    let mut s = Session::open(&path, &[], true, false).unwrap();
    let original = s.revision.clone();
    let f = scene::render(&s, 800, 540, &AtomicBool::new(false)).unwrap();
    let hit = f
        .hits
        .iter()
        .find(|h| h.action["inverse"]["index"] == 2)
        .unwrap();
    let start = [hit.rect[0] + 8., hit.rect[1] + 8.];
    let end = [start[0] + 45., start[1] - 27.];
    let event = scene::gesture(&f.hits, start, end).unwrap();
    assert_eq!(event["method"], "vertex");
    ask(&mut s, event.clone());
    assert!(s.request(&event, &AtomicBool::new(false)).is_err());
    let old = s.package.object(&original, "ridge").unwrap();
    let new = s.package.object(&s.revision, "ridge").unwrap();
    for i in [0, 1, 3, 4] {
        assert_eq!(old["value"]["points"][i], new["value"]["points"][i])
    }
    assert_ne!(old["value"]["points"][2], new["value"]["points"][2]);
}
#[test]
fn native_streamed_checkpoint_preserves_shared_chunks_and_survives_a_failed_write() {
    use asterion_store::persistence::Delta;
    use std::io::{Cursor, Read};
    let d = tempfile::tempdir().unwrap();
    let path = d.path().join("snap.astmodel");
    let bytes = vec![0x7e; 2 * 1024 * 1024 + 7];
    let mut stream = Cursor::new(&bytes);
    let root = Package::create(
        &path,
        "Snapshot",
        "model",
        "initial",
        Delta {
            resources: vec![("weights", &mut stream)],
            ..Default::default()
        },
    )
    .unwrap();
    let p = Package::open(&path).unwrap();
    let m = p.manifest(&root).unwrap();
    assert_eq!(
        m["resources"]["weights"]["chunks"][0],
        m["resources"]["weights"]["chunks"][1]
    );
    struct Fail;
    impl Read for Fail {
        fn read(&mut self, _: &mut [u8]) -> std::io::Result<usize> {
            Err(std::io::Error::other("interrupted upstream"))
        }
    }
    assert!(p
        .commit(
            "main",
            &root,
            "partial",
            Delta {
                resources: vec![("state", &mut Fail)],
                ..Default::default()
            }
        )
        .is_err());
    assert_eq!(p.head("main").unwrap(), root);
    let mut payload = Cursor::new(&bytes);
    let next = p
        .commit(
            "main",
            &root,
            "checkpoint",
            Delta {
                resources: vec![("checkpoint", &mut payload)],
                ..Default::default()
            },
        )
        .unwrap();
    let n = p.manifest(&next).unwrap();
    assert_eq!(n["resources"]["weights"], n["resources"]["checkpoint"]);
    let mut got = vec![];
    p.range(&next, "weights", 1048574, 1048579, &mut got)
        .unwrap();
    assert_eq!(got, vec![0x7e; 5]);
}
#[test]
fn authored_board_binds_raster_series_and_semantic_edges() {
    let mut s = Session::open(&fixture("native/Transect.asterion"), &[], false, false).unwrap();
    let f = scene::render(&s, 920, 560, &AtomicBool::new(false)).unwrap();
    assert_eq!(f.diagnostic, None);
    let h = f
        .hits
        .iter()
        .rev()
        .find(|h| h.action["id"] == "section")
        .unwrap();
    ask(&mut s, f.hit(h.rect[0] + 4., h.rect[1] + 4.).unwrap());
    assert_eq!(s.selected, "section");
}
#[cfg(feature = "desktop")]
#[test]
fn selected_clip_supplies_the_audio_device_clock() {
    // The CI/test host can choose SDL's software dummy device. No physical speaker is required.
    std::env::set_var("SDL_AUDIODRIVER", "dummy");
    let mut s = Session::open(&fixture("native/Phase.astk"), &[], false, false).unwrap();
    ask(&mut s, json!({"method":"toggle"}));
    let mut clock = asterion_store::playback::Playback::start(&s)
        .unwrap()
        .unwrap();
    let mut ticks = std::collections::BTreeSet::new();
    for _ in 0..15 {
        ticks.insert(clock.pump(&s).unwrap());
        std::thread::sleep(std::time::Duration::from_millis(20));
    }
    assert!(ticks.len() >= 2, "PCM queue did not advance");
}
#[test]
fn inspect_reports_requirements_queries_revisions_and_verified_resources() {
    let mut p = session("Cranial.asterion");
    let req = ask(&mut p, json!({"method":"requirements","id":"grow"}));
    assert!(req["requirements"]
        .as_array()
        .unwrap()
        .iter()
        .any(|g| g["code"] == "E_PERMISSION"));
    let m = ask(
        &mut p,
        json!({"method":"query","type":"core:representation"}),
    );
    assert_eq!(m["items"][0]["address"], "Cranial/study");
    let q = ask(
        &mut p,
        json!({"method":"relations","target":"Ione/identity"}),
    );
    assert_eq!(q["items"][0]["address"], "Cranial/construct");
    let mut file = session("FieldNotes.asterion");
    let report = ask(&mut file, json!({"method":"verify"}));
    assert!(report["snapshots"].as_u64().unwrap() >= 4);
    let mut model = session("Projection.astmodel");
    let parent = model.manifest["parent"].clone();
    assert!(
        ask(&mut model, json!({"method":"compare","revision":parent}))["objects"]
            .as_array()
            .unwrap()
            .contains(&json!("adapter"))
    );
}
