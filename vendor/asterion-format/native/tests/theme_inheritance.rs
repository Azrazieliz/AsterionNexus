//! Future native Theme authority regressions. Source only in the code phase.
use asterion_store::derivatives::resolve_theme_bounded;
use asterion_store::knowledge_native::{theme_impact, theme_resolve};
use asterion_store::neutral::ChunkWrite;
use asterion_store::operative::{Budget, Limits};
use serde_json::{json, Value};
use std::sync::atomic::AtomicBool;

fn snapshot()->Value{
    let content=json!({"theme.identity":["identity-one"],"theme.representations":["work-one"],
        "theme.systems":["shared-system"],"theme.relations":["shared-contact"],"theme.versions":["one"]});
    json!({"namespace":"authored-theme","revision":"retained-source-revision","content":content,
        "theme":{"shared":{"rules":{"interaction":{"obligation":"mandatory","scope":"contact","authority":"theme-owner",
            "roles":["host"],"value":"shared-contact","dependencies":[],"verification":"actual-contact",
            "parameters":{"minimum":1.0,"maximum":3.0},
            "variation":{"mode":"extend-role","roles":["visitor"],"parameters":{"minimum":{"mode":"range","minimum":1.0,"maximum":2.0}}}}}},
            "systems":{"shared-system":{"interaction":"actual-contact"}},
            "relations":{"shared-contact":{"type":"contact","ports":{"left":"host","right":"support"}}},
            "versions":{"one":{"identity":{"title":"Authored role scope"},"content":content,
                "delta":{"refinements":{"interaction":{"roles":["visitor"],"parameters":{"minimum":2.0}}}}}}}})
}

#[test]
fn partial_refinement_preserves_shared_native_values_and_roles(){
    let result=theme_resolve(&snapshot(),&json!({"version":"one"})).unwrap();
    assert_eq!(result["state"],"resolved");
    assert_eq!(result["rules"]["interaction"]["roles"],json!(["host","visitor"]));
    assert_eq!(result["rules"]["interaction"]["parameters"],json!({"minimum":2.0,"maximum":3.0}));
    assert_eq!(result["systems"]["shared-system"]["interaction"],"actual-contact");
    assert_eq!(result["relations"]["shared-contact"]["type"],"contact");
}

#[test]
fn conflicting_local_system_retains_the_shared_native_authority(){
    let mut source=snapshot();
    source["theme"]["versions"]["one"]["systems"]=json!({"shared-system":{"interaction":"replacement-without-authority"}});
    let result=theme_resolve(&source,&json!({"version":"one"})).unwrap();
    assert_eq!(result["state"],"conflict");
    assert_eq!(result["systems"]["shared-system"]["interaction"],"actual-contact");
    assert!(result["conflicts"].as_array().unwrap().iter().any(|entry|entry["code"]=="E_SHARED_COMPONENT_SHADOW"));
}

#[test]
fn missing_version_layout_cannot_reuse_the_default_versions_artwork(){
    let mut source=snapshot();
    source["theme"]["versions"]["one"]["content"].as_object_mut().unwrap().remove("theme.representations");
    let result=theme_resolve(&source,&json!({"version":"one"})).unwrap();
    assert_eq!(result["state"],"conflict");
    assert!(result["content"].get("theme.representations").is_none());
}

#[test]
fn preference_override_cannot_change_obligation_and_preserves_untouched_parameters(){
    let mut source=snapshot();
    let rule=&mut source["theme"]["shared"]["rules"]["interaction"];
    rule["obligation"]=json!("preferred");
    rule["variation"]["allowOverridePreference"]=json!(true);
    source["theme"]["versions"]["one"]["delta"]=json!({"overrides":{"interaction":{
        "roles":["visitor"],"parameters":{"minimum":1.5},"authority":"version-owner","rationale":"authorized preference"}}});
    let resolved=theme_resolve(&source,&json!({"version":"one"})).unwrap();
    let cancellation=AtomicBool::new(false);
    let mut budget=Budget::new(Limits::default(),&cancellation);
    let displayed=resolve_theme_bounded(&source,"one",&mut budget).unwrap();
    assert_eq!(resolved["rules"]["interaction"]["parameters"],json!({"minimum":1.5,"maximum":3.0}));
    assert_eq!(displayed["rules"],resolved["rules"]);
    source["theme"]["versions"]["one"]["delta"]["overrides"]["interaction"]["obligation"]=json!("optional");
    assert_eq!(theme_resolve(&source,&json!({"version":"one"})).unwrap()["state"],"conflict");
    let mut budget=Budget::new(Limits::default(),&cancellation);
    assert_eq!(resolve_theme_bounded(&source,"one",&mut budget).unwrap()["state"],"conflict");
}

#[test]
fn shared_change_marks_actual_affected_resolved_versions_without_publication(){
    let source=snapshot();
    let mut rule=source["theme"]["shared"]["rules"]["interaction"].clone();
    rule["parameters"]["maximum"]=json!(4.0);
    let result=theme_impact(&source,&json!({"changes":{"interaction":rule}})).unwrap();
    assert_eq!(result["affectedVersions"],json!(["one"]));
    assert_eq!(result["unaffectedVersions"],json!([]));
    assert_eq!(result["coherentHeadRetained"],true);
    assert_eq!(source["theme"]["shared"]["rules"]["interaction"]["parameters"]["maximum"],3.0);
}


#[test]
fn empty_or_malformed_version_slots_are_not_complete_theme_views(){
    let mut source=snapshot();
    let version=&mut source["theme"]["versions"]["one"];
    version["content"]["theme.representations"]=json!([]);
    version["content"]["theme.systems"]=json!(["shared-system","shared-system"]);
    version["content"]["theme.identity"]=json!({"placeholder":"identity-one"});
    let resolved=theme_resolve(&source,&json!({"version":"one"})).unwrap();
    assert_eq!(resolved["state"],"conflict");
    for role in ["theme.identity","theme.representations","theme.systems"]{
        assert!(resolved["conflicts"].as_array().unwrap().iter().any(|issue|
            issue["role"]==role&&issue["code"]=="E_INCOMPLETE_RESOLVED_VERSION"));
    }
    let mut materialized=snapshot();
    materialized["theme"]["versions"]["one"]["content"]["theme.relations"]=json!([]);
    materialized["theme"]["relations"]=json!({});
    assert_eq!(theme_resolve(&materialized,&json!({"version":"one"})).unwrap()["state"],"resolved");
}

#[test]
fn d27_parameter_only_ratio_changes_preserve_shared_value_and_version_scope(){
    let mut baseline=snapshot();
    let mut second=baseline["theme"]["versions"]["one"].clone();
    second["content"]["theme.versions"]=json!(["two"]);
    second["content"]["theme.representations"]=json!(["work-two"]);
    second["delta"]["refinements"]["light"]=json!({"parameters":{"ratio":3.5}});
    baseline["theme"]["versions"]["two"]=second;
    baseline["theme"]["versions"]["one"]["delta"]["refinements"]["light"]=json!({"parameters":{"ratio":2.5}});
    baseline["theme"]["shared"]["rules"]["light"]=json!({"obligation":"preferred","scope":"lighting","authority":"theme-owner",
        "roles":["host"],"value":2.0,"dependencies":["interaction"],"verification":"observe-light-ratio",
        "parameters":{"ratio":2.0},"variation":{"mode":"range","minimum":2.0,"maximum":4.0,
            "parameters":{"ratio":{"mode":"range","minimum":2.0,"maximum":4.0}}}});
    let focal=&mut baseline["theme"]["shared"]["rules"];
    focal["focal"]=json!({"obligation":"mandatory","scope":"composition","authority":"theme-owner",
        "roles":["host"],"value":true,"dependencies":[],"verification":"observe-focal-visibility"});

    let cancellation=AtomicBool::new(false);
    let resolve=|source:&Value,id:&str|{
        let mut budget=Budget::new(Limits::default(),&cancellation);
        let displayed=resolve_theme_bounded(source,id,&mut budget).unwrap();
        let direct=theme_resolve(source,&json!({"version":id})).unwrap();
        assert_eq!(displayed["state"],"resolved");
        assert_eq!(direct["state"],"resolved");
        assert_eq!(displayed["rules"],direct["rules"]);
        assert_eq!(displayed["rules"]["light"]["value"],2.0);
        assert!(direct["requiredVerification"].as_array().unwrap().iter().any(|rule|
            rule["id"]=="focal"&&rule["verification"]=="observe-focal-visibility"));
        displayed
    };
    let first=resolve(&baseline,"one");
    assert_eq!(first["rules"]["light"]["parameters"]["ratio"],2.5);
    assert_eq!(resolve(&baseline,"two")["rules"]["light"]["parameters"]["ratio"],3.5);
    let mut local=baseline.clone();
    local["theme"]["versions"]["two"]["delta"]["refinements"]["light"]["parameters"]["ratio"]=json!(3.0);
    assert_eq!(resolve(&local,"one"),first);
    assert_eq!(resolve(&local,"two")["rules"]["light"]["parameters"]["ratio"],3.0);

    let mut light=baseline["theme"]["shared"]["rules"]["light"].clone();
    light["variation"]["maximum"]=json!(3.0);
    light["variation"]["parameters"]["ratio"]["maximum"]=json!(3.0);
    let change=json!({"changes":{"light":light}});
    let blocked=theme_impact(&baseline,&change).unwrap();
    assert_eq!(blocked["state"],"blocked");
    assert_eq!(blocked["coherentHeadRetained"],true);
    assert_eq!(blocked["conflicts"][0]["version"],"two");
    assert_eq!(resolve(&baseline,"two")["rules"]["light"]["parameters"]["ratio"],3.5);
    let staged=theme_impact(&local,&change).unwrap();
    assert_eq!(staged["state"],"staged-for-native-reconciliation");
    assert_eq!(staged["affectedVersions"],json!(["one","two"]));
    assert_eq!(staged["publication"],"requires-shared-authority-and-all-affected-version-validation");
}

#[test]
fn parameter_only_refinement_inherits_an_admissible_alternative(){
    let mut source=snapshot();
    source["theme"]["shared"]["rules"]["interaction"]["variation"]=json!({"mode":"alternatives","values":["shared-contact"],
        "parameters":{"minimum":{"mode":"range","minimum":1.0,"maximum":2.0}}});
    source["theme"]["versions"]["one"]["delta"]["refinements"]["interaction"]=json!({"parameters":{"minimum":2.0}});
    let cancellation=AtomicBool::new(false);
    let mut budget=Budget::new(Limits::default(),&cancellation);
    let result=resolve_theme_bounded(&source,"one",&mut budget).unwrap();
    assert_eq!(result["state"],"resolved");
    assert_eq!(result["rules"]["interaction"]["value"],"shared-contact");
    assert_eq!(result["rules"]["interaction"]["parameters"],json!({"minimum":2.0,"maximum":3.0}));
}

// Structural publication coverage is separate from the independent rendering
// and qualitative review required by D27/G15. The native journal and signed
// package here are real; the authored rule parameters are deliberately small.
#[test]
fn d27_signed_shared_theme_narrowing_cannot_publish_half_resolved_versions()->asterion_store::Result<()>{
    use asterion_store::{
        native_session::{native_value,PackageSnapshot},
        native_transactions::{self,publish_local,publish_local_witnessed_bounded},
        neutral::{self,cbor,ChunkKind,container::{Writer,Reader,ReadLimits},
            identity::{AuthorityScope,DependencyClass,Digest,Export,Genesis,NamespaceId,Profile,
                RevisionManifest,SemanticId,SignedManifest,TrustedKeys},merkle::MerkleMap},
        operative::{Snapshot,transactions::Journal},
    };
    use ed25519_dalek::SigningKey;
    use std::{collections::{BTreeMap,BTreeSet},sync::Arc};
    let root=tempfile::tempdir()?;
    let package=root.path().join("two-versions.asterion");
    let journal=Journal::open(root.path().join("publication"))?;
    let key=SigningKey::from_bytes(&[111;32]); // independently authored fixture key
    let owner=NamespaceId([0x6f,0x6f,0x6f,0x6f,0x6f,0x6f,0x4f,0x6f,0xaf,0x6f,0x6f,0x6f,0x6f,0x6f,0x6f,0x6f]);
    let owner_text=owner.to_string();
    let profile=SemanticId::mint(owner)?;
    let mut trust=TrustedKeys::default();
    trust.keys.insert(owner,BTreeSet::from([key.verifying_key().to_bytes()]));
    let cancel=AtomicBool::new(false);
    let mut scene=snapshot()["theme"].clone();
    let mut other=scene["versions"]["one"].clone();
    other["content"]["theme.versions"]=json!(["two"]);
    other["content"]["theme.representations"]=json!(["work-two"]);
    scene["versions"]["two"]=other;
    scene["shared"]["rules"]["light"]=json!({"obligation":"preferred","scope":"lighting","authority":"theme-owner",
        "roles":["host"],"value":2.0,"dependencies":[],"verification":"observe-light-ratio","parameters":{"ratio":2.0},
        "variation":{"mode":"range","minimum":2.0,"maximum":4.0,"parameters":{"ratio":{"mode":"range","minimum":2.0,"maximum":4.0}}}});
    scene["versions"]["one"]["delta"]["refinements"]["light"]=json!({"parameters":{"ratio":2.5}});
    scene["versions"]["two"]["delta"]["refinements"]["light"]=json!({"parameters":{"ratio":3.5}});

    let stage=|writer:&mut Writer,mut manifest:RevisionManifest,content:&Value|->asterion_store::Result<Digest>{
        let row=json!({"id":profile.to_string(),"type":"asterion:profile","kind":"Object","authority":owner_text,
            "payload":{"data":{"theme":content},"content":{},"operations":{}}});
        let hash=writer.put(ChunkKind::OBJECT,&cbor::encode(&native_value(&row)?,Default::default())?)?;
        let map=MerkleMap::default().insert(writer,&profile.key(),hash)?;
        manifest.semantic_roots.insert("objects".into(),map.root.ok_or("fixture Theme profile index")?);
        let edge=neutral::closure::Edge{target:writer.reference(hash)?,class:DependencyClass::Operative,scope:"asterion.profile".into()};
        let contract=writer.put(ChunkKind::NATIVE,&cbor::encode(&cbor::Value::Null,Default::default())?)?;
        let closure=writer.put(ChunkKind::CLOSURE,&neutral::closure::Closure{operation:"asterion.profile".into(),roots:vec![edge]}.bytes()?)?;
        manifest.exports.insert("asterion.profile".into(),Export{object:profile,contract,closure,policy:cbor::Value::Null});
        let signed=SignedManifest::sign(manifest,AuthorityScope::publication(owner,0),&key)?;
        let revision=signed.manifest.digest()?;
        writer.commit(signed,|row|trust.authorize(row),&cancel)?;
        Ok(revision)
    };
    let mut writer=Writer::create(&package,ReadLimits::default())?;
    let genesis=writer.put(ChunkKind::AUTHORITY,&Genesis::bind(owner,"D27-signed-Theme-fixture",&key)?.bytes()?)?;
    let initial=stage(&mut writer,RevisionManifest::new(owner,genesis,Some(Profile::parse("K03")?))?,&scene)?;
    drop(writer);
    journal.initialize(BTreeMap::from([(owner_text.clone(),initial.to_string())]),|_|Ok(()))?;
    let root_manifest=Reader::open_revision(&package,ReadLimits::default(),initial,|row|trust.authorize(row))?
        .manifest().manifest.clone();
    let read=|revision:Digest,version:&str|->asterion_store::Result<Value>{
        let reader=Reader::open_revision(&package,ReadLimits::default(),revision,|row|trust.authorize(row))?;
        let snapshot=PackageSnapshot::new(Arc::new(reader));
        let mut b=Budget::new(Limits::default(),&cancel);
        let record=snapshot.record("objects",&profile.to_string(),&mut b)?.ok_or("Theme profile readback")?;
        resolve_theme_bounded(&json!({"namespace":owner_text,"revision":revision.to_string(),"data":record["payload"]["data"]}),version,&mut b)
    };
    let publish=|revision:Digest|->asterion_store::Result<_>{
        let mut limits=Limits::default();limits.work=450_000_000;
        publish_local(&journal,"D27",journal.current()?,&owner_text,&revision.to_string(),
            BTreeMap::from([(owner_text.clone(),package.clone())]),trust.clone(),&key,
            BTreeSet::from([profile.to_string()]),limits,&cancel)
    };
    let baseline=journal.current()?;
    assert_eq!(read(initial,"one")?["rules"]["light"]["parameters"]["ratio"],2.5);
    assert_eq!(read(initial,"two")?["rules"]["light"]["parameters"]["ratio"],3.5);
    let mut next=root_manifest.clone();next.parents=vec![initial];
    scene["shared"]["rules"]["light"]["variation"]["maximum"]=json!(3.0);
    scene["shared"]["rules"]["light"]["variation"]["parameters"]["ratio"]["maximum"]=json!(3.0);
    let mut writer=Writer::append(&package,ReadLimits::default(),initial,|row|trust.authorize(row))?;
    let unresolved=stage(&mut writer,next.clone(),&scene)?;drop(writer);
    assert_eq!(read(unresolved,"one")?["state"],"resolved");
    assert_eq!(read(unresolved,"two")?["state"],"conflict");
    let failure=publish(unresolved).err().ok_or("incompatible second version incorrectly published")?;
    assert!(failure.to_string().contains("unresolved version: two"));
    assert_eq!(journal.current()?,baseline);

    scene["versions"]["two"]["delta"]["refinements"]["light"]["parameters"]["ratio"]=json!(3.0);
    let mut writer=Writer::append_branch(&package,ReadLimits::default(),unresolved,initial,|row|trust.authorize(row))?;
    let repaired=stage(&mut writer,next,&scene)?;drop(writer);
    let finished=publish(repaired)?;
    assert_eq!(finished.heads[&owner_text],repaired.to_string());
    assert_eq!(finished.epoch,baseline.epoch+1);
    let reopened=Journal::open(root.path().join("publication"))?.current()?;
    assert_eq!(reopened,finished);
    assert_eq!(read(repaired,"one")?["rules"]["light"]["parameters"]["ratio"],2.5);
    assert_eq!(read(repaired,"two")?["rules"]["light"]["parameters"]["ratio"],3.0);
    assert_eq!(read(initial,"two")?["rules"]["light"]["parameters"]["ratio"],3.5);

    let coherent_request=|head:&asterion_store::operative::transactions::HeadVector|->asterion_store::Result<Value>{
        let id=head.transaction.as_deref().ok_or("Theme publication transaction identity")?;
        let path=root.path().join("publication");
        let files=BTreeMap::from([(owner_text.clone(),package.clone())]);
        let key_hex=key.verifying_key().to_bytes().iter().map(|value|format!("{value:02x}")).collect::<String>();
        let keys=BTreeMap::from([(owner_text.clone(),vec![key_hex])]);
        Ok(json!({"operation":"coherentState","journal":path,"participant":"D27","files":files,
            "trustedKeys":keys,"coordinators":[owner_text],"transaction":id,"coordinatorJournal":path,
            "budget":Limits{work:600_000_000,..Limits::default()},
            "participants":{"D27":{"journal":path,"files":files}}}))
    };
    let mut repaired_request=coherent_request(&finished)?;
    let repaired_current=native_transactions::request(&repaired_request,&cancel)?;
    assert_eq!(repaired_current["status"],"coherent_current");
    assert_eq!(repaired_current["heads"][&owner_text],repaired.to_string());
    let repaired_digest=repaired_current["commonDecisionDigest"].clone();

    let denied=publish(initial).err().ok_or("old Theme package head was repointed directly")?;
    assert!(denied.to_string().contains("exact published head"));
    assert_eq!(journal.current()?,finished);
    // Retain every original operative root and add a fresh signed revision
    // above the actual current head. No historical manifest is overwritten.
    let mut restored=root_manifest;
    restored.parents=vec![repaired,initial];
    let mut writer=Writer::append(&package,ReadLimits::default(),repaired,|row|trust.authorize(row))?;
    let signed=SignedManifest::sign(restored,AuthorityScope::publication(owner,0),&key)?;
    let rollback=signed.manifest.digest()?;
    writer.commit(signed,|row|trust.authorize(row),&cancel)?;drop(writer);
    assert_ne!(rollback,repaired);assert_ne!(rollback,initial);

    let submit_rollback=|ancestor:Digest|->asterion_store::Result<_>{
        let mut budget=Budget::new(Limits{work:600_000_000,..Limits::default()},&cancel);
        let path=BTreeMap::from([(owner_text.clone(),vec![repaired.to_string(),ancestor.to_string()])]);
        publish_local_witnessed_bounded(&journal,"D27",journal.current()?,&owner_text,&rollback.to_string(),
            BTreeMap::from([(owner_text.clone(),package.clone())]),trust.clone(),&key,
            BTreeSet::from([profile.to_string()]),BTreeSet::new(),BTreeSet::new(),
            vec![json!({"op":"eq","left":{"path":"/nativeRollback/verifiedPaths"},"right":{"literal":path}})],&mut budget)
    };
    // Physical storage ancestry is not published semantic ancestry.
    let denied=submit_rollback(unresolved).err().ok_or("non-ancestor Theme stage incorrectly admitted as rollback source")?;
    assert!(denied.to_string().contains("not a retained signed ancestry"));
    assert_eq!(journal.current()?,finished);
    let restored=submit_rollback(initial)?;
    assert_eq!(restored.epoch,finished.epoch+1);
    let verified=native_transactions::request(&coherent_request(&restored)?,&cancel)?;
    assert_eq!(verified["heads"][&owner_text],rollback.to_string());
    assert_eq!(verified["participants"]["D27"]["rollback"]["verifiedPaths"][&owner_text],
        json!([repaired.to_string(),initial.to_string()]));
    assert_eq!(read(rollback,"one")?["rules"]["light"]["parameters"]["ratio"],2.5);
    assert_eq!(read(rollback,"two")?["rules"]["light"]["parameters"]["ratio"],3.5);

    // Independent historical replay still selects the exact earlier decision
    // and both version values, rather than relabeling the restored head.
    repaired_request["operation"]=json!("coherentHistorical");
    repaired_request["commonDecisionDigest"]=repaired_digest;
    let historic=native_transactions::request(&repaired_request,&cancel)?;
    assert_eq!(historic["status"],"coherent_historical");
    assert_eq!(historic["heads"][&owner_text],repaired.to_string());
    assert_eq!(read(repaired,"two")?["rules"]["light"]["parameters"]["ratio"],3.0);
    Ok(())
}

#[test]
fn shared_system_change_traces_actual_relations_without_mutating_the_theme(){
    let mut source=snapshot();
    let system=json!({"id":"shared-system","requirements":[],"dependencies":[],"variation":{},
        "interaction":"contact","verification":"actual observed relationship"});
    source["theme"]["systems"]["shared-system"]=system.clone();
    source["theme"]["systems"]["dependent-system"]=json!({"id":"dependent-system","requirements":[],
        "dependencies":["shared-system"],"variation":{},"interaction":"response","verification":"actual response"});
    source["theme"]["relations"]["shared-contact"]["ports"]=json!({"left":"shared-system","right":"dependent-system"});
    let mut updated=system.clone();updated["interaction"]=json!("changed contact");
    let impact=theme_impact(&source,&json!({"systemChanges":{"shared-system":updated}})).unwrap();
    assert_eq!(impact["coherentHeadRetained"],true);
    assert_eq!(source["theme"]["systems"]["shared-system"],system);
    assert_eq!(impact["affectedVersions"],json!(["one"]));
    let connected=impact["componentImpact"][0]["connected"].as_array().unwrap();
    assert!(connected.iter().any(|id|id=="shared-system"));
    assert!(connected.iter().any(|id|id=="dependent-system"));
    assert!(connected.iter().any(|id|id=="shared-contact"));
}
