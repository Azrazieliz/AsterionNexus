"""Independently authored constructor exercises, never issued Knowledge.

Each example carries a whole typed proposal and exact context format; the
operative rule is independently evaluated on opposing authored test inputs.
These exercises are not examples of acquired or independently accepted K02
files. The actual retained native proposal route supplies real issued pairs.
"""
from pathlib import Path
import hashlib
import json

from asterion.knowledge_providers import encode_native_candidate, ordinary_contract, Program, R, I, C, Q, G
from asterion.owned.contracts import Budget
from asterion.owned.closure_native import KERNELS
from scripts.generate_creator_knowledge_providers import build

def canonical(x):
    return json.dumps(x,ensure_ascii=False,sort_keys=True,separators=(",",":"))

def pair(work, title, field, minimum):
    text=f"Require at least {minimum} {field} in the draft."
    sha=hashlib.sha256(text.encode()).hexdigest()
    # Teach semantic construction, not the compiler's repeated AST and
    # presentation machinery. These independent rules are executable after
    # the standard lowering. They are not a complete production Laboratory.
    proposal={
        "derivative":"K02","assertions":[],"relations":[],"content":{},
        "objects":[],"mechanisms":[],"operations":{},"exports":{},
        "data":{"methodology":{"purpose":{"title":title,"text":{"authoredMethodSource":True}},"source":{"authoredMethodSourceSha256":True},"minimum":minimum,"field":field,
            "authority":{"nativeOwner":True},"controls":{},
            "taxonomy":{"roots":["root"],"nodes":{"root":{"name":title,"children":[],"leaves":["observed-count"]}},
                "entries":{"observed-count":{"id":"observed-count","name":field,"fragment":{"metric":"count"}}}},
            "invariants":{"minimum":{"scope":"authored-numerical-exercise","authority":{"nativeOwner":True},
                "evidence":[{"authoredMethodSourceSha256":True}],"predicate":Q("ge",G(I("/native"),"/count"),C(minimum))}},
            "writtenPolicy":{"schema":"asterion.written-method-rules/1","rules":[
                {"id":"minimum","kind":"constraint","span":{"startByte":0,"endByte":len(text.encode())},
                 "condition":{"from":"native","path":"/count","op":"ge","value":minimum}}]}}},
        "discovery":{"title":title},"uncertainty":[]}
    tree=encode_native_candidate(proposal,Budget(1<<28,1_000_000_000,1<<28))
    # Derive the exact stable context fields and vocabulary from the current
    # compiler, keeping the objective and source observation independently authored.
    functions=build("K02")["compiler"]["body"]["bindings"]
    capture=next(x["value"]["fields"] for x in functions if x["name"]=="captured_context")
    task_fields=capture["task"]["args"][1]["fields"]
    task={"objective":{"identity":title,"goals":{"writtenMethodology":True},"constraints":{}},
          "evidence":[{"root":sha,"sha256":sha,"mime":"text/plain","bytes":len(text.encode()),
                       "sourceKind":"authored-construction-exercise",
                       "native":{"epistemic":"inferred-from-observed-source","perception":{"modality":"text"},
                                 "authoredWriting":{"schema":"asterion.authored-methodology-source/1","observation":0,
                                     "sha256":sha,"bytes":len(text.encode()),"mime":"text/plain","encoding":"UTF-8","offsetUnit":"original-byte"},
                                 "observations":[{"selection":{"text":text,"start":0,"end":len(text),"units":"Unicode scalar positions"}}]}}]}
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
