"""Independently authored constructor exercises, never issued Knowledge.

Each example carries a whole typed proposal and exact context format; the
operative rule is independently evaluated on opposing authored test inputs.
These exercises are not examples of acquired or independently accepted K02
files. The actual retained native proposal route supplies real issued pairs.
"""
from pathlib import Path
import hashlib
import json

from asterion.knowledge_providers import encode_native_candidate, ordinary_contract, Program, R, I, C, Q
from asterion.owned.contracts import Budget
from asterion.owned.closure_native import KERNELS
from scripts.generate_creator_knowledge_providers import build

def canonical(x):
    return json.dumps(x,ensure_ascii=False,sort_keys=True,separators=(",",":"))

def pair(work, title, field, minimum):
    text=f"Require at least {minimum} {field} in the draft."
    sha=hashlib.sha256(text.encode()).hexdigest()
    contract=ordinary_contract("methodology","exercise-evaluate",["count"],["satisfied"])
    program=Program(R(satisfied=Q("ge",I("/count"),C(minimum))))
    ref=lambda name:{"nativeRef":name}
    name="methodology.exercise.evaluate"
    proposal={
        "derivative":"K02","assertions":[],"relations":[],
        "content":{"methodology.purpose":ref("purpose"),"methodology.rules":[ref("rule")],
                   "methodology.taxonomy":ref("taxonomy"),"methodology.controls":[ref("control")],
                   "methodology.laboratory":ref("lab")},
        "objects":[{"key":"purpose","type":"knowledge:purpose","payload":{"title":title,"source":text}},
                   {"key":"rule","type":"knowledge:rule","payload":{"operation":ref("evaluate"),"source":sha}},
                   {"key":"taxonomy","type":"knowledge:taxonomy","payload":{"terms":[field]}},
                   {"key":"control","type":"knowledge:control","payload":{"name":"minimum","value":minimum}},
                   {"key":"lab","type":"knowledge:laboratory","payload":{"trials":[minimum-1,minimum,minimum+1],"operation":ref("evaluate")}}],
        "mechanisms":[{"key":"evaluate","kernel":"native.program","mode":"deterministic","program":program,"contract":contract}],
        "operations":{name:ref("evaluate")},
        "exports":{name:{"object":ref("evaluate"),"contract":contract,"policy":{},
                    "closureRoots":[{"table":"mechanisms","id":ref("evaluate")}]}},
        "data":{"methodology":{"purpose":title,"source":sha,"minimum":minimum,"field":field}},
        "discovery":{"title":title},"uncertainty":["Independent authored numerical exercise, not accepted Knowledge."]}
    tree=encode_native_candidate(proposal,Budget(1<<28,1_000_000_000,1<<28))
    # Derive the exact stable context fields and vocabulary from the current
    # compiler, keeping the objective and source observation independently authored.
    functions=build("K02")["compiler"]["body"]["bindings"]
    capture=next(x["value"]["fields"] for x in functions if x["name"]=="captured_context")
    task_fields=capture["task"]["args"][1]["fields"]
    task={"objective":{"identity":title,"goals":{"writtenMethodology":True},"constraints":{}},
          "evidence":[{"root":sha,"sha256":sha,"mime":"text/plain","bytes":len(text.encode()),
                       "sourceKind":"authored-construction-exercise",
                       "native":{"observations":[{"selection":{"text":text}}]}}]}
    task.update({k:v["value"] for k,v in task_fields.items()})
    context={"task":task,"availableAssets":{},"availableResources":{},"fittedKnowledge":{},"fittedResources":{},
             "nativeKernels":list(KERNELS),"observedMechanisms":[],"retainedVocalKnowledge":{},
             "semanticReferences":capture["semanticReferences"]["value"]}
    return {"work":work,"pair":{"schema":"asterion.creator-construction-pair/1","context":context,"tree":tree}}

def build_bank():
    return {"schema":"nexus.creator-construction-pair-exercises/1",
            "construction":[pair("authored-dialogue-method","Dialogue drafting","dialogue lines",2),
                            pair("authored-verse-method","Verse drafting","verses",3)],
            "sealed":[pair("authored-chapter-method-heldout","Chapter drafting","scenes",4)]}

if __name__=="__main__":
    root=Path(__file__).resolve().parents[3]
    target=root/"app/src/main/assets/asterion/creator-construction-pairs-v1.json"
    target.write_text(canonical(build_bank()),encoding="utf-8")
    print(target,target.stat().st_size)
