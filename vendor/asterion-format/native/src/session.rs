//! Host-owned file grants and immutable snapshot selection. Opening performs no package computation.
use crate::{executor::Environment, profiles, Package, Result};
use serde_json::{json, Value};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::io::Read;

struct ResourceInput<'a> {
    file: std::fs::File,
    cancel: &'a AtomicBool,
}
impl Read for ResourceInput<'_> {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        if self.cancel.load(Ordering::Relaxed) {
            return Err(std::io::Error::other("E_CANCELLED: resource import"));
        }
        self.file.read(buf)
    }
}
fn array_field<'a>(q: &'a Value, key: &str, max: usize) -> Result<&'a [Value]> {
    match q.get(key) {
        None => Ok(&[]),
        Some(v) => v.as_array()
            .filter(|a| a.len() <= max)
            .map(Vec::as_slice)
            .ok_or_else(|| format!("E_TYPE or E_LIMIT: {key}").into()),
    }
}

pub struct Session {
    pub package: Package,
    pub dependencies: Vec<Package>,
    pub manifest: Value,
    pub revision: String,
    pub selected: String,
    pub inputs: Value,
    pub tick: u32,
    pub playing: bool,
    pub active: bool,
    pub yaw: f32,
    pub scroll: usize,
    pub wasm: bool,
    pub writable: bool,
    pub branch: String,
    pub(crate) root: String,
    pub(crate) cache: crate::compute::Cache,
    pub(crate) model_cache: crate::model_graph::ActivationCache,
    pub(crate) scene_budget: crate::scene_asset::RenderBudget,
    pub(crate) scene_cache: std::cell::RefCell<crate::scene_asset::AssetCache>,
    pub reading: bool,
    pub text_scale: u32,
    pub publication_page: usize,
    pub contents_open: bool,
    pub(crate) context: Value,
    pub(crate) reader_redo: Vec<String>,
    pub(crate) publication_results: std::collections::BTreeMap<usize, Value>,
    pub(crate) workspace_section: usize,
    pub(crate) workspace_scroll: u32,
    pub(crate) workspace_results: std::collections::BTreeMap<String,Value>,
    pub(crate) workspace_trails: std::collections::BTreeMap<String,Vec<String>>,
    pub(crate) workspace_pages: std::collections::BTreeMap<String,usize>,
    pub(crate) workspace_live: std::collections::BTreeSet<String>,
    pub(crate) workspace_transport: Option<String>,
}

pub fn string<'a>(v: &'a Value, k: &str) -> Result<&'a str> {
    v[k].as_str()
        .ok_or_else(|| format!("E_TYPE: expected {k}").into())
}
impl Session {
    pub fn open(path: &Path, deps: &[PathBuf], edit: bool, wasm: bool) -> Result<Self> {
        let p = Package::open(path)?;
        let root = p.head("main")?;
        let manifest = p.manifest(&root)?;
        let mut s = Self {
            package: p,
            dependencies: deps.iter().map(Package::open).collect::<Result<_>>()?,
            manifest,
            root: root.clone(),
            revision: root,
            selected: String::new(),
            inputs: json!({}),
            tick: 0,
            playing: false,
            active: false,
            yaw: 0.35,
            scroll: 0,
            wasm,
            writable: edit,
            branch: "main".into(),
            cache: Default::default(),
            model_cache:Default::default(),
            scene_budget:Default::default(),
            scene_cache:Default::default(),
            reading: false,
            text_scale:100,
            publication_page: 0,
            contents_open: false,
            context: Value::Null,
            reader_redo:Vec::new(),
            publication_results: Default::default(),
            workspace_section:0,
            workspace_scroll:0,
            workspace_results:Default::default(),
            workspace_trails:Default::default(),
            workspace_pages:Default::default(),
            workspace_live:Default::default(),
            workspace_transport:None,
        };
        s.home()?;
        Ok(s)
    }
    pub fn home(&mut self) -> Result<()> {
        let id = string(&self.manifest, "id")?;
        let home = self.manifest["metadata"]["studio"]["home"]
            .as_str()
            .and_then(|a| a.split_once('/'))
            .filter(|(p, k)| *p == id && self.manifest["objects"].get(k).is_some())
            .map(|(_, k)| k.to_string())
            .or_else(|| self.manifest["objects"].as_object()?.keys().next().cloned());
        self.selected.clear();
        self.reset_publication();
        self.active = false;
        self.playing = false;
        self.tick = 0;
        self.scroll = 0;
        if let Some(k) = home {
            self.select(&k)?
        }
        if self.reading { self.reading_home()?; }
        Ok(())
    }
    pub fn select(&mut self, id: &str) -> Result<()> {
        let o = self.package.object(&self.revision, id)?;
        self.inputs = o["value"]
            .get("inputs")
            .filter(|v| v.is_object())
            .cloned()
            .unwrap_or(json!({}));
        if let Some(k) = o["value"]["parameter"].as_str() {
            self.inputs[k] = o["value"]["initial"].clone()
        }
        self.selected = id.to_owned();
        self.reset_publication();
        self.active = false;
        self.playing = false;
        self.tick = 0;
        Ok(())
    }
    fn reset_publication(&mut self) {
        self.publication_page = 0;
        self.contents_open = false;
        self.context = Value::Null;
        self.publication_results.clear();
        self.workspace_section=0;
        self.workspace_scroll=0;
        self.workspace_results.clear();
        self.workspace_trails.clear();
        self.workspace_pages.clear();
        self.workspace_live.clear();
        self.workspace_transport=None;
    }
    /// A human-facing entrypoint is optional. Honor a declared local home;
    /// otherwise offer available representations without ranking their kinds.
    pub fn reading_home(&mut self) -> Result<()> {
        let home=self.manifest["metadata"]["studio"]["home"].as_str().and_then(|a|a.split_once('/'));
        if let Some((owner,id))=home{
            if self.manifest["id"]==owner&&self.manifest["objects"].get(id).is_some()&&
                self.package.object(&self.revision,id)?["type"]=="core:representation"{
                if self.selected!=id{let id=id.to_owned();self.select(&id)?;}
                return Ok(());
            }
        }
        let mut first=None;
        for id in self.manifest["objects"].as_object().ok_or("E_SCHEMA")?.keys().take(4096){
            let o=self.package.object(&self.revision,id)?;
            if o["type"]!="core:representation" {continue;}
            if first.is_some(){
                // No declared home and multiple authored representations: let
                // the reader select a section. Do not rank kinds implicitly.
                self.selected.clear();self.contents_open=true;return Ok(());
            }
            first=Some(id.clone());
        }
        if let Some(id)=first{self.select(&id)?;}
        Ok(())
    }
    pub fn presentation_title(&self) -> String {
        if let Ok(o) = self.package.object(&self.revision, &self.selected) {
            if let Some(title) = o["value"]["title"].as_str() {
                return title.chars().take(180).collect();
            }
        }
        "Asterion document".into()
    }
    pub fn env(&self) -> Result<Environment<'_>> {
        Environment::at(&self.package, &self.dependencies, &self.revision)
    }
    pub fn switch(&mut self, revision: &str) -> Result<()> {
        let m = self.package.manifest(revision)?;
        self.revision = revision.into();
        self.manifest = m;
        self.reader_redo.clear();
        self.home()
    }
    fn edit(&mut self, q: &Value) -> Result<Value> {
        if !self.writable || self.revision != self.root {
            return Err("E_PERMISSION: writable root required".into());
        }
        if string(q, "expected")? != self.revision {
            return Err("E_CONFLICT: stale edit".into());
        }
        let id = string(q, "id")?;
        let mut obj = self.package.object(&self.revision, id)?;
        if obj["authority"] != "editable"
            || obj["type"] == "core:operator"
            || obj.get("schema").is_some()
        {
            return Err("E_AUTHORITY: edit unavailable".into());
        }
        let val = q.get("value").ok_or("E_TYPE: missing value")?;
        if std::mem::discriminant(&obj["value"]) != std::mem::discriminant(val) {
            return Err("E_TYPE: value kind".into());
        }
        obj["value"] = val.clone();
        crate::scene::workspace::validate_authored(&obj)?;
        let representation=obj["type"]=="core:representation";
        let rev =
            self.package
                .revise(&self.branch, string(q, "expected")?, &[obj], "native-edit")?;
        self.root = rev.clone();
        self.revision = rev.clone();
        self.manifest = self.package.manifest(&rev)?;
        self.context=Value::Null;
        self.workspace_results.clear();
        self.workspace_live.clear();
        self.workspace_transport=None;
        self.workspace_trails.clear();
        self.workspace_pages.clear();
        self.active=false;self.playing=false;
        if representation { self.workspace_section=0;self.workspace_scroll=0; }
        self.reader_redo.clear();
        Ok(json!({"revision":rev}))
    }
    /// One host-authorized transaction over new objects, permitted value edits,
    /// imported resources, exact pins, and embedded package snapshots.
    /// Paths are supplied by the host, never by document execution.
    fn author(&mut self, q: &Value, cancel: &AtomicBool) -> Result<Value> {
        use crate::persistence::{ident, Delta};
        use std::collections::BTreeSet;
        self.require_root_write()?;
        let expected = string(q, "expected")?;
        if expected != self.revision {
            return Err("E_CONFLICT: stale authoring revision".into());
        }
        if cancel.load(Ordering::Relaxed) {
            return Err("E_CANCELLED".into());
        }
        let mut objects = array_field(q, "objects", 4096)?.to_vec();
        let edits = array_field(q, "edits", 4096)?;
        let sources = array_field(q, "resources", 64)?;
        let bundles = array_field(q, "embedded", 64)?;
        if objects.len() + edits.len() > 4096 {
            return Err("E_LIMIT: authoring batch".into());
        }
        let mut seen = BTreeSet::new();
        for object in &objects {
            crate::schema::object(object)?;
            crate::scene::workspace::validate_authored(object)?;
            let id = string(object, "id")?;
            if !seen.insert(id.to_owned()) || self.manifest["objects"].get(id).is_some() {
                return Err("E_COLLISION: use an authorized edit for existing objects".into());
            }
            if object["type"] == "core:operator" {
                return Err("E_AUTHORITY: use compileAdd for source operators".into());
            }
        }
        for edit in edits {
            let id = string(edit, "id")?;
            if !seen.insert(id.to_owned()) {
                return Err("E_COLLISION: repeated object edit".into());
            }
            let mut object = self.package.object(expected, id)?;
            if object["authority"] != "editable" || object["type"] == "core:operator"
                || object.get("schema").is_some()
            {
                return Err("E_AUTHORITY: edit unavailable".into());
            }
            let value = edit.get("value").ok_or("E_TYPE: missing value")?;
            if std::mem::discriminant(&object["value"]) != std::mem::discriminant(value) {
                return Err("E_TYPE: value kind".into());
            }
            object["value"] = value.clone();
            crate::scene::workspace::validate_authored(&object)?;
            objects.push(object);
        }
        let mut files = Vec::new();
        let mut names = BTreeSet::new();
        for resource in sources {
            let name = string(resource, "name")?;
            if !ident(name) || !names.insert(name) || self.manifest["resources"].get(name).is_some() {
                return Err("E_COLLISION: resource name already exists or is invalid".into());
            }
            let path = Path::new(string(resource, "path")?);
            if !std::fs::metadata(path)?.is_file() {
                return Err("E_IO: resource must be a regular file".into());
            }
            let file = std::fs::File::open(path)?;
            if !file.metadata()?.is_file() {
                return Err("E_IO: resource must be a regular file".into());
            }
            files.push((name, ResourceInput { file, cancel }));
        }
        let mut embedded = Vec::new();
        let mut embedded_names = BTreeSet::new();
        let mut dependencies = self.manifest["dependencies"].clone();
        if let Some(pins) = q.get("dependencies") {
            let pins = pins.as_object().filter(|p| p.len() <= 256).ok_or("E_TYPE: dependency pins")?;
            for (id, pin) in pins {
                if !ident(id) || id == string(&self.manifest, "id")? || !crate::schema::digest(pin) {
                    return Err("E_DEP: invalid dependency pin".into());
                }
                if dependencies.get(id).is_some_and(|p| p != pin) {
                    return Err("E_CONFLICT: immutable dependency pin".into());
                }
                dependencies[id] = pin.clone();
            }
        }
        for bundle in bundles {
            if cancel.load(Ordering::Relaxed) {
                return Err("E_CANCELLED".into());
            }
            let source = Package::open(string(bundle, "path")?)?;
            let pin = string(bundle, "revision")?;
            let manifest = source.manifest(pin)?;
            let id = string(&manifest, "id")?;
            if !embedded_names.insert(id.to_owned()) || self.manifest["embedded"].get(id).is_some()
                || id == string(&self.manifest, "id")?
            {
                return Err("E_COLLISION: embedded package identity".into());
            }
            if bundle["link"] == true {
                if dependencies.get(id).is_some_and(|p| p.as_str() != Some(pin)) {
                    return Err("E_CONFLICT: immutable dependency pin".into());
                }
                dependencies[id] = json!(pin);
            }
            embedded.push((source, pin.to_owned()));
        }
        let mut metadata = self.manifest["metadata"].clone();
        if let Some(home) = q.get("home") {
            let id = home.as_str().ok_or("E_TYPE: home object ID")?;
            if !seen.contains(id) && self.manifest["objects"].get(id).is_none() {
                return Err("E_DEFINITION: home object".into());
            }
            if metadata.get("studio").is_some_and(|v| !v.is_object()) {
                return Err("E_SCHEMA: studio metadata".into());
            }
            metadata["studio"]["home"] = json!(format!("{}/{}", string(&self.manifest, "id")?, id));
        }
        if objects.is_empty() && files.is_empty() && embedded.is_empty()
            && dependencies == self.manifest["dependencies"]
            && metadata == self.manifest["metadata"]
        {
            return Err("E_TYPE: empty transaction".into());
        }
        let resources = files.iter_mut().map(|(name, input)| (*name, input as &mut dyn Read)).collect();
        let embedded = embedded.iter().map(|(p, pin)| (p, pin.as_str())).collect();
        let rev = self.package.commit(&self.branch, expected, "native-author", Delta {
            objects: &objects,
            resources,
            embedded,
            dependencies: Some(dependencies),
            metadata: Some(metadata),
            ..Default::default()
        })?;
        self.root = rev.clone();
        self.switch(&rev)?;
        Ok(json!({"revision":rev}))
    }

    pub fn request(&mut self, q: &Value, cancel: &AtomicBool) -> Result<Value> {
        let method = string(q, "method")?;
        match method {
            "verify" | "compare" | "heads" | "requirements" | "query" | "relations" | "history" => {
                self.inspect_request(q, cancel)
            }
            "inspect" => Ok(
                json!({"manifest":self.manifest,"revision":self.revision,"selected":self.selected}),
            ),
            "textScale"=>{
                self.text_scale=u32::try_from(q["percent"].as_u64().filter(|n|(75..=200).contains(n)).ok_or("E_RANGE: text scale")?)?;
                self.publication_page=0;
                Ok(json!({"percent":self.text_scale}))
            }
            "viewState" => Ok(
                json!({"selected":self.selected,"active":self.active,"tick":self.tick,"playing":self.playing,"inputs":self.inputs,"reading":self.reading,"textScale":self.text_scale,"presentationTitle":self.presentation_title(),"page":self.publication_page,"contents":self.contents_open,"workspaceSection":self.workspace_section,"workspaceScroll":self.workspace_scroll}),
            ),
            "capabilities" => Ok(
                json!({"version":1,"profiles":["safe-int-v1","native-scene/1","mp/1","integer-sign/1","linear-entailment/1","dense-linear/f32-v1","tensor-graph/reference-cpu-v1",crate::component::BACKEND],
        "grants":{"compute.wasm":self.wasm,"edit":self.writable},"authoring":["blank","author","compileAdd","edit","saveAs","templateCheck","instantiateTemplate","publishLocal","branch","rollback","undo","redo","history","semanticPreview","semanticModify","semanticDiff","impact"],"dependencies":self.dependencies_status(),
        "platform":["mergePreview","mergeApply","profileExecution","jobPlan","jobExecute","jobCollect","compressValue","decompressValue"],
        "trust":["generateKey","signRevision","verifySignature","sealValue","openSealed","verifyComponent","certifiedRun"],
        "models":["tensorDescribe","tensorRead","tensorVerify","tensorExport","modelGraph","modelRun","modelRunCached","modelCacheStats","modelCacheClear","modelState","modelCheckpoint","modelMaterialize","modelCompose","modelReconstruct","hybridRun"],
        "knowledge":["knowledgeDescribe","knowledgeCompose","knowledgeApply","knowledgeReplay"],
        "components":["binaryDescribe","binaryVerify","binaryExport","componentDescribe","componentMaterialize"],
        "optionalModels":["externalModelDescribe"],
        "operationalAssets":["sceneDescribe","scenePick","sceneBudget"],
        "computational":["runCached","virtual","tools","invokeTool","inverse","objectRef","controlledExperiment","representationPlan","constraintSolve","constraintSolvePage","constraintCollect","simulationAdvance","simulationVerify"],
        "embedded":self.manifest["embedded"],"videoBackends":["vp8-indexed/1","host"],"representations":["publication","page","table","layers","curve","mesh","rig","lattice","clip","media","board","workspace"],"entrypoints":self.manifest["entrypoints"]}),
            ),
            "object" => self.package.object(&self.revision, string(q, "id")?),
            "embedded" => {
                let id = string(q, "id")?;
                let rev = self.manifest["embedded"][id]
                    .as_str()
                    .ok_or("E_DEP: embedded name")?
                    .to_owned();
                if self.package.manifest(&rev)?["id"] != id {
                    return Err("E_INTEGRITY: embedded identity".into());
                }
                self.switch(&rev)?;
                Ok(json!({"revision":rev}))
            }
            "root" => {
                self.switch(&self.root.clone())?;
                Ok(json!({"revision":self.revision}))
            }
            "select" => {
                self.select(string(q, "id")?)?;
                Ok(json!({"selected":self.selected}))
            }
            "run" => self.env()?.run_budget(
                string(q, "entry")?,
                &q["inputs"],
                u32::try_from(
                    q.get("seed")
                        .map_or(Ok(0), |v| v.as_u64().ok_or("E_TYPE"))?,
                )?,
                self.wasm,
                cancel,
                &crate::execution_budget::ExecutionBudget::from_request(q.get("executionBudget"))?,
            ),
            "proof" => profiles::proof_with(&self.package.object(&self.revision, string(q, "id")?)?,cancel),
            "pose" | "simulate" => {
                let env = self.env()?;
                let a = string(q, "address")?;
                let tick = u32::try_from(q["tick"].as_u64().ok_or("E_TYPE")?)?;
                if method == "pose" {
                    profiles::pose(&env, a, tick)
                } else {
                    profiles::simulate_with(&env, a, tick,cancel)
                }
            }
            "simulationAdvance"=>crate::simulation::advance(self,q,cancel),
            "simulationVerify"=>crate::simulation::verify(self,q,cancel),
            "knowledgeDescribe"|"knowledgeCompose"|"knowledgeApply"|"knowledgeReplay"=>crate::knowledge::request(self,q,cancel),
            "componentMaterialize"=>crate::component_binary::materialize(self,q,cancel),
            "binaryDescribe"|"binaryVerify"|"componentDescribe"=>crate::component_binary::request(self,q,cancel),
            "externalModelDescribe"|"binaryExport"=>crate::external_model::request(self,q,cancel),
            "sceneDescribe"|"scenePick"|"sceneBudget"=>crate::scene_asset::request(self,q,cancel),
            "modelCheckpoint"=>crate::model_graph::checkpoint(self,q,cancel),
            "modelMaterialize"=>crate::model_graph::materialize(self,q,cancel),
            "modelCompose"|"modelReconstruct"=>crate::model_graph::reconstruct(self,q,cancel),
            "tensorDescribe" | "tensorRead" | "tensorVerify" | "tensorExport" | "modelGraph" | "modelRun" | "modelRunCached" | "modelCacheStats" | "modelCacheClear" | "modelState" | "hybridRun" => {
                crate::model_graph::request(self,q,cancel)
            }
            "infer" => profiles::infer(
                &self.package,
                &self.revision,
                string(q, "id")?,
                &q["conditioning"],
                q["adapter"].as_str(),
            ),
            "audio" => self.audio(
                u32::try_from(q["start"].as_u64().ok_or("E_TYPE")?)?,
                u32::try_from(q["frames"].as_u64().ok_or("E_TYPE")?)?,
            ),
            "pcm" => crate::media::pcm(
                &self.package,
                &self.revision,
                string(q, "resource")?,
                u32::try_from(q["start"].as_u64().ok_or("E_TYPE")?)?,
                u32::try_from(q["frames"].as_u64().ok_or("E_TYPE")?)?,
            ),
            "experiment" | "evolve" | "replay" => {
                let policy = if method == "replay" {
                    self.package.object(&self.revision, string(q, "id")?)?["value"]["policy"]
                        .clone()
                } else {
                    q["policy"].clone()
                };
                let pin = string(&policy, "evaluator")?;
                let evaluator = self
                    .dependencies
                    .iter()
                    .find(|p| p.head("main").ok().as_deref() == Some(pin))
                    .ok_or("E_DEP: pinned evaluator")?;
                let env = Environment::new(evaluator, &[])?;
                if method == "evolve" {
                    self.require_root_write()?;
                    if string(q, "expected")? != self.revision {
                        return Err("E_CONFLICT".into());
                    }
                    let result = crate::evolution::evolve(
                        &self.package,
                        &self.branch,
                        &self.revision,
                        &env,
                        &policy,
                        string(q, "policyGrant")?,
                        cancel,
                    )?;
                    self.root = string(&result, "revision")?.into();
                    self.switch(&self.root.clone())?;
                    return Ok(result);
                }
                if method == "replay" {
                    let log = self.package.object(&self.revision, string(q, "id")?)?;
                    let from = string(&log["value"], "from")?;
                    let original = self.package.object(from, string(&policy, "target")?)?;
                    let report =
                        crate::evolution::experiment(&env, &policy, &original["value"], cancel)?;
                    if report != log["value"]["report"] {
                        return Err("E_CONFLICT: replay".into());
                    }
                    return Ok(report);
                }
                let current = self
                    .package
                    .object(&self.revision, string(&policy, "target")?)?;
                crate::evolution::experiment(&env, &policy, &current["value"], cancel)
            }
            "vertex" => {
                self.require_root_write()?;
                let id = string(q, "id")?;
                let mut o = self.package.object(&self.revision, id)?;
                if o["type"] != "geometry:polyline" || o["authority"] != "editable" {
                    return Err("E_AUTHORITY: inverse mapping".into());
                }
                let point: [i32; 2] = serde_json::from_value(q["point"].clone())?;
                let group = o["value"]["points"].as_array_mut().ok_or("E_TYPE")?;
                let index = usize::try_from(q["index"].as_u64().ok_or("E_TYPE")?)?;
                *group.get_mut(index).ok_or("E_RANGE")? = json!(point);
                self.edit(&json!({"id":id,"expected":q["expected"],"value":o["value"]}))
            }
            "workspaceDescribe" | "workspaceSection" | "workspaceScroll" | "workspacePan" | "workspaceSelect" | "workspaceAdjust" | "workspaceRun" | "workspaceOrbit" | "workspaceSeek" | "workspaceToggle" | "workspaceActivate" | "workspaceCommandPrompt" | "workspaceCommand" | "workspaceUndo" | "workspaceRedo" | "workspaceFollow" | "workspaceRelationBack" | "workspacePage" |
            "workspaceEditorPrompt" | "workspaceEditorApply" | "workspaceEditorPreview" | "workspaceRevisionPreview" |
            "workspaceRevisionApply" | "workspaceRevisionCancel" | "workspaceTextSelect" => {
                crate::scene::workspace::request(self,q,cancel)
            }
            "contextModify" | "contextPreview" if self.context["workspace"]==true => {
                crate::scene::workspace::request(self,q,cancel)
            }
            "contextCommand" if crate::scene::workspace::current(self)?.is_some() => {
                crate::scene::workspace::request(self,q,cancel)
            }
            "presentation" | "publicationPage" | "contents" | "contextSelect" | "contextText" | "contextModify" | "contextPreview" | "publicationRun" | "contextCommand" | "commandPrompt" | "readerUndo" | "readerRedo" | "revisionPreview" | "revisionApply" | "revisionCancel" | "editorPrompt" | "editorPreview" | "editorApply" | "editorAdjust" => {
                crate::scene::presentation::request(self, q, cancel)
            }
            "semanticPreview" | "semanticModify" => crate::semantic::modify(self, q, cancel),
            "semanticDiff" => crate::semantic::diff(self, q, cancel),
            "mergePreview" | "mergeApply" => crate::collaboration::request(self,q,cancel),
            "profileExecution" | "jobPlan" | "jobExecute" | "jobCollect" | "compressValue" | "decompressValue" =>
                crate::platform::request(self,q,cancel),
            "generateKey" | "signRevision" | "verifySignature" | "sealValue" | "openSealed" |
            "verifyComponent" | "certifiedRun" => crate::trust::request(self,q,cancel),
            "constraintSolve" => crate::search::solve(self,&q["problem"],&q["inputs"],cancel),
            "constraintSolvePage" => crate::search::solve_page(self,q,cancel),
            "constraintCollect" => crate::search::collect(self,q,cancel),
            "runCached" | "virtual" | "tools" | "invokeTool" | "inverse" | "objectRef" | "controlledExperiment" | "representationPlan" => {
                crate::compute::request(self, q, cancel)
            }
            "impact" => crate::semantic::inspect_impact(self, q, cancel),
            "edit" => self.edit(q),
            "author" => self.author(q, cancel),
            "compileAdd" => {
                self.require_root_write()?;
                let expected = string(q, "expected")?;
                if expected != self.revision {
                    return Err("E_CONFLICT: stale compilation revision".into());
                }
                if cancel.load(std::sync::atomic::Ordering::Relaxed) {
                    return Err("E_CANCELLED".into());
                }
                let revision = crate::compiler::compile_add(
                    string(q, "source")?,
                    &self.package,
                    &self.branch,
                    expected,
                    &self.dependencies,
                )?;
                self.root = revision.clone();
                self.switch(&revision)?;
                Ok(json!({"revision":revision}))
            }
            "templateCheck" | "instantiateTemplate" => crate::template::request(self,q,cancel),
            "publishLocal" => {
                self.require_root_write()?;
                let expected=string(q,"expected")?;
                if self.branch!="main"||expected!=self.revision{return Err("E_CONFLICT: current main root required".into());}
                // The path is authorized exclusively by the native host, not
                // by package content or an external provider's raw URI.
                let destination=Package::open(string(q,"path")?)?;
                let mut limits=Package::compatibility_copy_limits();
                if let Some(request)=q.get("budget"){limits=limits.intersection(&<crate::operative::Limits as serde::Deserialize>::deserialize(request)?);}
                let mut budget=crate::operative::Budget::new(limits,cancel);
                let revision=destination.publish_from_bounded(&self.package,string(q,"base")?,expected,&mut budget)?;
                Ok(json!({"revision":revision,"base":q["base"],"published":true,"budget":budget.receipt()}))
            }
            "saveAs" => {
                // A request from the trusted host, not a document operation or component import.
                let expected = string(q, "expected")?;
                if self.branch != "main" || self.revision != self.root || expected != self.revision {
                    return Err("E_CONFLICT: current main root required for Save As".into());
                }
                let mut limits=Package::compatibility_copy_limits();
                if let Some(request)=q.get("budget"){limits=limits.intersection(&<crate::operative::Limits as serde::Deserialize>::deserialize(request)?);}
                let maximum=q["maximumBytes"].as_u64().unwrap_or(limits.output_bytes);
                let mut budget=crate::operative::Budget::new(limits,cancel);
                let revision=self.package.duplicate_bounded(Path::new(string(q,"path")?),expected,maximum,&mut budget)?;
                Ok(json!({"revision":revision,"budget":budget.receipt()}))
            }
            "branch" => {
                self.require_root_write()?;
                let name = string(q, "name")?;
                self.package.branch(name, &self.revision)?;
                self.branch = name.into();
                Ok(json!({"branch":name,"revision":self.revision}))
            }
            "undo" | "redo" => {
                self.require_root_write()?;
                let expected = string(q, "expected")?;
                if expected != self.revision {
                    return Err("E_CONFLICT: stale revision".into());
                }
                let target = if method == "undo" {
                    self.manifest["parent"].as_str().ok_or("E_RANGE: no parent revision")?.to_owned()
                } else {
                    string(q, "target")?.to_owned()
                };
                if method == "undo" {
                    self.package.rollback(&self.branch, expected, &target)?;
                } else {
                    self.package.redo(&self.branch, expected, &target)?;
                }
                self.root = target.clone();
                self.switch(&target)?;
                Ok(json!({"revision":target,"previous":expected}))
            }
            "rollback" => {
                self.require_root_write()?;
                let target = string(q, "target")?;
                self.package
                    .rollback(&self.branch, string(q, "expected")?, target)?;
                self.root = target.into();
                self.switch(target)?;
                Ok(json!({"revision":target}))
            }
            "activate" => {
                self.active = true;
                Ok(json!(true))
            }
            "toggle" => {
                self.active = true;
                self.playing = !self.playing;
                Ok(json!(self.playing))
            }
            "tick" => {
                self.tick = self.clock_tick(u32::try_from(q["tick"].as_u64().ok_or("E_TYPE")?)?)?;
                self.active = true;
                Ok(json!(self.tick))
            }
            "parameter" => {
                let k = string(q, "name")?;
                if self.inputs.get(k).is_none() {
                    return Err("E_DEFINITION: parameter".into());
                }
                self.inputs[k] = q.get("value").ok_or("E_TYPE")?.clone();
                self.active = true;
                Ok(self.inputs.clone())
            }
            _ => Err("E_CAPABILITY: unsupported request".into()),
        }
    }
    pub(crate) fn require_root_write(&self) -> Result<()> {
        if !self.writable || self.revision != self.root {
            return Err("E_PERMISSION: writable root required".into());
        }
        Ok(())
    }
    pub fn dependencies_status(&self) -> Value {
        let mut result = json!({});
        if let Some(d) = self.manifest["dependencies"].as_object() {
            for (k, pin) in d {
                let available = self.manifest["embedded"][k] == *pin
                    || self.dependencies.iter().any(|p| {
                        pin.as_str().is_some_and(|r| p.manifest(r).is_ok_and(|m| m["id"] == *k))
                    });
                result[k] = json!({"pin":pin,"available":available});
            }
        }
        result
    }
    pub fn clock_tick(&self,next:u32)->Result<u32>{crate::scene::workspace::clock_tick(self,next)}
    pub fn audio(&self, start: u32, frames: u32) -> Result<Value> {
        let o = self.package.object(&self.revision, &self.selected)?;
        let v = &o["value"];
        if o["type"] != "core:representation" {
            return Ok(Value::Null);
        }
        let env = self.env()?;
        match v["kind"].as_str() {
            Some("workspace") => crate::scene::workspace::audio(self,start,frames),
            Some("clip") => {
                let src = string(v, "source")?;
                let obj = env.resolve(env.root_id(), src)?;
                let d = &obj["value"]["audio"];
                if d.is_null() {
                    return Ok(Value::Null);
                }
                if obj["type"] != "media:clip" || d["codec"] != "pcm16-wav" {
                    return Err("E_CAPABILITY: audio track".into());
                }
                let (p, rev, _) = env.snapshot(src.split_once('/').ok_or("E_SCOPE")?.0)?;
                crate::media::pcm(p, rev, string(d, "resource")?, start, frames)
            }
            Some("media") => {
                let Some(item) = v["items"]
                    .as_array()
                    .and_then(|a| a.iter().find(|i| i["mime"] == "audio/wav"))
                else {
                    return Ok(Value::Null);
                };
                let (p, rev, m) = env.snapshot(string(item, "package")?)?;
                let pin = if let Some(name) = item["embedded"].as_str() {
                    m["embedded"][name]
                        .as_str()
                        .ok_or("E_DEP: embedded media")?
                } else {
                    rev
                };
                crate::media::pcm(p, pin, string(item, "resource")?, start, frames)
            }
            _ => Ok(Value::Null),
        }
    }
    pub fn resource(&self,id:&str,start:u64,end:u64)->Result<Vec<u8>>{
        let cancel=AtomicBool::new(false);
        self.resource_bounded(id,start,end,&mut crate::operative::Budget::new(crate::operative::Limits::default(),&cancel))
    }
    pub(crate) fn resource_bounded(&self,id:&str,start:u64,end:u64,b:&mut crate::operative::Budget<'_>)->Result<Vec<u8>>{
        let length=end.checked_sub(start).filter(|bytes|*bytes<=4<<20).ok_or("E_LIMIT: SDK range window")?;
        let retained=crate::native_program::value_bytes(&self.manifest,b.limits.memory_bytes,0)?;
        let scratch=b.limits.memory_bytes.checked_sub(retained).and_then(|bytes|bytes.checked_sub(length))
            .ok_or("E_RESOURCE_EXHAUSTED: legacy session, range output and decoder workspace")?;
        let mut output=Vec::new();output.try_reserve_exact(usize::try_from(length)?)?;
        if output.capacity()as u64>length{return Err("E_LIMIT: compatibility range capacity".into());}
        b.with_memory_cap(scratch,|b|self.package.range_bounded(&self.revision,id,start,end,&mut output,b))?;
        Ok(output)
    }

}
