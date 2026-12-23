//! The existing File Creator surface starts and inspects a granted population.
//! The canonical source, goals, publication authority and resource policy come
//! from the opening host; neither prose nor form fields can supply new ones.
use super::*;

impl NativeSession{
    pub(in crate::native_session) fn collection_conversation_actions(&self,utterance:&str,b:&mut Budget<'_>)->Result<BTreeMap<String,Value>>{
        if self.task_runtime.as_ref().is_none_or(|runtime|runtime["collection"]["collectionGrant"]!=true){return Ok(BTreeMap::new());}
        let configuration=self.collection_configuration()?;let scope=self.collection_scope(&configuration)?;
        let profile=self.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual E09 profile")?.object.to_string();
        let profile=self.source.record("objects",&profile,b)?.ok_or("E_INCOMPLETE: actual E09 production content")?;let mut result=BTreeMap::new();
        for object in profile["payload"]["content"]["executable.production"].as_array().into_iter().flatten(){
            let object=object.as_str().ok_or("E_TYPE: actual collection production object identity")?.to_owned();let record=self.source.record("objects",&object,b)?.ok_or("E_INCOMPLETE: actual collection action object")?;
            for(name,action)in record["payload"]["actions"].as_object().into_iter().flatten(){
                if action["hostOperation"]!="nativeCollection"||action["operation"]!=configuration["operation"]{continue;}
                let key=operative::digest("native-collection-conversation-action",&json!({"object":object,"action":name}))?;
                let run=format!("population-{}",&scope[..40]);
                result.insert(key,json!({"object":object,"action":name,"title":record["payload"]["title"],"derivative":"K01","operation":action["operation"],
                    "hostOperation":"nativeCollection","referents":[object],"canonicalSource":{"namespace":configuration["taxonomy"]["namespace"],"revision":configuration["taxonomy"]["revision"]},
                    "input_schema":{"type":"object","properties":{"run":{"const":run},"instruction":{"const":utterance}},"required":["run","instruction"],"additionalProperties":false},
                    "scope":"Maintain the complete granted canonical Character population through actual independent File Creator operations."}));
            }
        }Ok(result)
    }
    pub(in crate::native_session) fn collection_action(&mut self,source:&PackageSnapshot,object:&Value,action:&Value,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let configuration=self.collection_configuration()?;
        if source.namespace()!=self.source.namespace()||source.revision()!=self.source.revision()||action["hostOperation"]!="nativeCollection"||
            action["operation"]!=configuration["operation"]||action["derivative"]!="K01"{
            return Err("E_PERMISSION: actual signed E09 population action differs from the current opening host grant".into());
        }
        let scope=self.collection_scope(&configuration)?;let run=format!("population-{}",&scope[..40]);
        if q["operation"]=="prepare"{
            let mut result=json!({"actionPrompt":{"execution":"single","hostOperation":"nativeCollection","namespace":source.namespace(),"revision":source.revision(),"object":q["object"],"action":q["action"],
                "title":object["payload"]["title"],"instructionPlaceholder":"The authorized canonical collection and maintenance goals are already selected.","hideInstruction":true,
                "inputDefaults":{"run":run,"instruction":""},"parameterControls":[{"id":"run","label":"Collection work name","type":"text","default":run}],
                "inputSlots":[],"cooperationSlots":[],"selection":self.view_state["selected"],"derivative":"K01","ownedOperation":configuration["operation"],
                "source":{"namespace":configuration["taxonomy"]["namespace"],"revision":configuration["taxonomy"]["revision"]}}});
            b.output(&result)?;result["budget"]=b.receipt();return Ok(result);
        }
        if q["operation"]!="invoke"||q["inputs"].as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"run"|"instruction"))){
            return Err("E_PERMISSION: the collection action selects only its durable work identity".into());
        }
        self.collection(&json!({"operation":"start","run":q["inputs"]["run"].as_str().unwrap_or(&run)}),b,cancel)
    }
}
