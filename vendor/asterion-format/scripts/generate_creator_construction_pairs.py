"""Independently authored constructor exercises, never issued Knowledge.

Each example carries a whole typed proposal and exact context format; the
operative rule is independently evaluated on opposing authored test inputs.
These exercises are not examples of acquired or independently accepted
Knowledge files. The actual retained native proposal route supplies real issued pairs.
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
    return captured_pair("K02",work,title,text,proposal,written=True)

def captured_pair(profile,work,title,text,proposal,written=False):
    sha=hashlib.sha256(text.encode()).hexdigest()
    tree=encode_native_candidate(proposal,Budget(1<<28,1_000_000_000,1<<28))
    # Derive the exact stable context fields and vocabulary from each actual
    # compiler, keeping objectives and observations independently authored.
    functions=build(profile)["compiler"]["body"]["bindings"]
    capture=next(x["value"]["fields"] for x in functions if x["name"]=="captured_context")
    task_fields=capture["task"]["args"][1]["fields"]
    native={"epistemic":"inferred-from-observed-source","perception":{"modality":"text"},
        "observations":[{"selection":{"text":text,"start":0,"end":len(text),"units":"Unicode scalar positions"}}]}
    if written:
        native["authoredWriting"]={"schema":"asterion.authored-methodology-source/1","observation":0,
            "sha256":sha,"bytes":len(text.encode()),"mime":"text/plain","encoding":"UTF-8","offsetUnit":"original-byte"}
    task={"objective":{"identity":title,"goals":{"writtenMethodology":True} if written else {},"constraints":{}},
          "evidence":[{"root":sha,"sha256":sha,"mime":"text/plain","bytes":len(text.encode()),
                       "sourceKind":"authored-construction-exercise","native":native}]}
    task.update({k:v["value"] for k,v in task_fields.items()})
    context={"task":task,"availableAssets":{},"availableResources":{},"fittedKnowledge":{},"fittedResources":{},
             "nativeKernels":list(KERNELS),"observedMechanisms":[],"retainedVocalKnowledge":{},
             "semanticReferences":capture["semanticReferences"]["value"]}
    return {"work":work,"pair":{"schema":"asterion.creator-construction-pair/1","context":context,"tree":tree}}

# These are distinct owner-neutral analytic construction studies with actual
# operative predicates, not media, discovered facts, or Library entries.
# The separate native tests exercise each rule against opposing observations.
def domain_exercises(sealed):
    from asterion.knowledge_providers import DOMAIN,A,Both
    native=lambda name:G(I("/native"),"/"+name)
    # Numerical equality across typed integer and evaluated real values.
    exact=lambda left,right:Both(Q("ge",left,right),Q("le",left,right))
    if sealed:
        rows=[
            ("K01","held-character-column","Column mascot","An authored geometric mascot uses three support columns.",
             {"identity":{"name":"Column mascot","canonicalForm":"fixture-column"},"features":{"supports":{"count":3,"role":"support"}}},
             Q("eq",native("supports"),C(3)),{"supports":3},{"supports":2}),
            ("K03","held-theme-canopy","Canopy arrangement","The overhead form is above the central figure.",
             {"shared":{"relationship":"overhead","roles":["canopy","figure"]},"versions":{"one":{"relationship":"above"}}},
             Q("lt",native("canopyY"),native("figureY")),{"canopyY":1,"figureY":3},{"canopyY":4,"figureY":3}),
            ("K04","held-style-outline","Outline variation","The treatment has three times the measured neutral outline width.",
             {"identity":{"name":"Outline variation"},"rules":{"outline":{"scale":3,"units":"same-width"}}},
             Both(Q("ge",native("treated"),A("mul",native("neutral"),C(3))),Q("le",native("treated"),A("mul",native("neutral"),C(3)))),{"neutral":2,"treated":6},{"neutral":2,"treated":5}),
            ("K05","held-artist-decay","Decay balance","In this abstract dynamic study, the final level is lower than the central level.",
             {"identity":{"name":"Decay balance"},"eras":{"fixture":{"dynamics":{"relationship":"end-below-middle"}}}},
             Q("lt",native("end"),native("middle")),{"end":1,"middle":3},{"end":4,"middle":3}),
            ("K06","held-motion-rise","Rise and return","An authored vertical motion returns to the measured starting position.",
             {"identity":{"name":"Rise and return"},"drivers":{"height":{"samples":[0,3,0],"units":"coordinate"}}},
             Q("eq",native("start"),native("finish")),{"start":0,"finish":0},{"start":0,"finish":1}),
        ]
    else:
        rows=[
            ("K01","character-block","Block mascot","An authored neutral geometric mascot has two lateral supports.",
             {"identity":{"name":"Block mascot","canonicalForm":"fixture-block"},"features":{"supports":{"count":2,"role":"lateral"}}},
             Q("eq",native("supports"),C(2)),{"supports":2},{"supports":1}),
            ("K03","theme-table","Table arrangement","The figure lies to the left of the table object.",
             {"shared":{"relationship":"left-of","roles":["figure","table"]},"versions":{"one":{"relationship":"left-of"}}},
             Q("lt",native("figureX"),native("tableX")),{"figureX":1,"tableX":3},{"figureX":4,"tableX":3}),
            ("K04","style-affine","Width treatment","The treatment doubles the measured neutral width.",
             {"identity":{"name":"Width treatment"},"rules":{"width":{"scale":2,"units":"same-width"}}},
             Both(Q("ge",native("treated"),A("mul",native("neutral"),C(2))),Q("le",native("treated"),A("mul",native("neutral"),C(2)))),{"neutral":3,"treated":6},{"neutral":3,"treated":4}),
            ("K05","artist-accent","Dynamic accent","In this abstract dynamic study, the peak level exceeds the entrance.",
             {"identity":{"name":"Dynamic accent"},"eras":{"fixture":{"dynamics":{"relationship":"peak-above-start"}}}},
             Q("gt",native("peak"),native("start")),{"peak":3,"start":1},{"peak":1,"start":3}),
            ("K06","motion-return","Horizontal return","An authored horizontal motion returns exactly to the starting position.",
             {"identity":{"name":"Horizontal return"},"drivers":{"offset":{"samples":[1,2,1],"units":"coordinate"}}},
             Q("eq",native("start"),native("finish")),{"start":1,"finish":1},{"start":1,"finish":2}),
        ]
    # Add qualitatively different operative studies per specialist, so a
    # later autonomous session can select a genuinely new context and law.
    # These are neutral original analytic cases, never copied artwork,
    # songs, character references or generated production files.
    if sealed:
        rows.extend([
            ("K01","held-character-pillar-ratio","Pillar mascot proportions",
             "The central pillar of this invented geometric mascot is exactly twice the side pillar height.",
             {"identity":{"name":"Pillar mascot","canonicalForm":"fixture-pillar"},
              "features":{"central":{"relativeHeight":2,"reference":"side"}}},
             exact(native("centralHeight"),A("mul",native("sideHeight"),C(2))),
             {"centralHeight":8,"sideHeight":4},{"centralHeight":7,"sideHeight":4}),
            ("K03","held-theme-window-spacing","Window interval",
             "Two invented scene elements have a window between them, with the window to the right of the first element.",
             {"shared":{"relationship":"between","roles":["elementA","window","elementB"]},
              "versions":{"one":{"relationship":"ordered-between"}}},
             Both(Q("lt",native("firstX"),native("windowX")),Q("lt",native("windowX"),native("lastX"))),
             {"firstX":0,"windowX":2,"lastX":5},{"firstX":0,"windowX":6,"lastX":5}),
            ("K04","held-style-tone-order","Tone hierarchy",
             "In this authored treatment the mid-tone must remain between the darkest and lightest sample.",
             {"identity":{"name":"Tone hierarchy"},"rules":{"contrast":{"ordering":["dark","mid","light"]}}},
             Both(Q("lt",native("dark"),native("mid")),Q("lt",native("mid"),native("light"))),
             {"dark":0.1,"mid":0.45,"light":0.8},{"dark":0.1,"mid":0.9,"light":0.8}),
            ("K05","held-artist-phrase-gap","Measured phrase interval",
             "This abstract timing study places the second onset at least two measured units after the first offset.",
             {"identity":{"name":"Measured phrase interval"},"eras":{"fixture":{"timing":{"minimumGap":2,"unit":"time-unit"}}}},
             Q("ge",A("sub",native("secondOnset"),native("firstOffset")),C(2)),
             {"secondOnset":8,"firstOffset":5},{"secondOnset":6,"firstOffset":5}),
            ("K06","held-motion-period","Measured oscillation period",
             "Two successive equivalent phases of this authored motion are separated by exactly four time units.",
             {"identity":{"name":"Measured oscillation"},"drivers":{"phase":{"period":4,"units":"time-unit"}}},
             exact(A("sub",native("second"),native("first")),C(4)),
             {"first":2,"second":6},{"first":2,"second":5}),
        ])
    else:
        rows.extend([
            ("K01","character-geometric-symmetry","Symmetric emblem mascot",
             "Two invented lateral landmarks are at equal distances on either side of the central axis.",
             {"identity":{"name":"Symmetric emblem mascot","canonicalForm":"fixture-emblem"},
              "features":{"landmarks":{"left":"left-support","right":"right-support","reference":"axis","relation":"symmetric"}}},
             exact(A("sub",native("axisX"),native("leftX")),A("sub",native("rightX"),native("axisX"))),
             {"axisX":3,"leftX":1,"rightX":5},{"axisX":3,"leftX":1,"rightX":6}),
            ("K03","theme-distance-order","Foreground arrangement",
             "In this authored scene the foreground feature is closer than the figure, which is closer than the backdrop.",
             {"shared":{"relationship":"depth-order","roles":["foreground","figure","backdrop"]},
              "versions":{"scene":{"relationship":"near-to-far"}}},
             Both(Q("lt",native("foregroundDepth"),native("figureDepth")),Q("lt",native("figureDepth"),native("backdropDepth"))),
             {"foregroundDepth":1,"figureDepth":3,"backdropDepth":8},{"foregroundDepth":4,"figureDepth":3,"backdropDepth":8}),
            ("K04","style-independent-contrast","Contrast-preserving treatment",
             "An original tonal transformation preserves the intensity difference between the two sample levels.",
             {"identity":{"name":"Contrast-preserving treatment"},
              "rules":{"contrast":{"law":"preserve-difference","units":"relative-intensity"}}},
             exact(A("sub",native("resultHigh"),native("resultLow")),A("sub",native("sourceHigh"),native("sourceLow"))),
             {"resultHigh":0.75,"resultLow":0.25,"sourceHigh":0.5,"sourceLow":0.0},
             {"resultHigh":0.75,"resultLow":0.5,"sourceHigh":0.5,"sourceLow":0.0}),
            ("K05","artist-neutral-duration","Measured relative durations",
             "This abstract performance study uses an ending duration twice the entrance duration.",
             {"identity":{"name":"Measured relative durations"},"eras":{"fixture":{"phrasing":{"endingToEntrance":2,"unit":"time-ratio"}}}},
             exact(native("endingDuration"),A("mul",native("entranceDuration"),C(2))),
             {"endingDuration":6,"entranceDuration":3},{"endingDuration":5,"entranceDuration":3}),
            ("K06","motion-bounded-amplitude","Reversible amplitude envelope",
             "In this authored excursion, the measured middle coordinate stays within two units of the start and the end returns to the start.",
             {"identity":{"name":"Reversible amplitude envelope"},
              "drivers":{"offset":{"bounds":[-2,2],"units":"coordinate","returnToStart":True}}},
             Both(Q("ge",A("sub",native("middle"),native("start")),C(-2)),
                  Q("le",A("sub",native("middle"),native("start")),C(2)),Q("eq",native("finish"),native("start"))),
             {"start":3,"middle":5,"finish":3},{"start":3,"middle":6,"finish":3}),
        ])
    result=[]
    for profile,work,title,text,knowledge,predicate,positive,negative in rows:
        knowledge={**knowledge,"studyCase":{"predicate":predicate,"scope":"independently authored analytic observation"}}
        proposal={"derivative":profile,"assertions":[],"relations":[],"content":{},"objects":[],
                  "mechanisms":[],"operations":{},"exports":{},"data":{DOMAIN[profile]:knowledge},
                  "discovery":{"title":title},"uncertainty":[]}
        result.append((captured_pair(profile,work,title,text,proposal),positive,negative))
    return result

def build_bank():
    return {"schema":"nexus.creator-construction-pair-exercises/1",
            "construction":[pair("authored-dialogue-method","Dialogue drafting","dialogue lines",2),
                            pair("authored-verse-method","Verse drafting","verses",3),
                            *[row[0] for row in domain_exercises(False)]],
            "sealed":[pair("authored-chapter-method-heldout","Chapter drafting","scenes",4),
                      *[row[0] for row in domain_exercises(True)],
                      pair("authored-dialogue-turns-heldout","Dialogue exchange","speaking turns",5)]}

if __name__=="__main__":
    root=Path(__file__).resolve().parents[3]
    target=root/"app/src/main/assets/asterion/creator-construction-pairs-v1.json"
    target.write_text(canonical(build_bank()),encoding="utf-8")
    print(target,target.stat().st_size)
