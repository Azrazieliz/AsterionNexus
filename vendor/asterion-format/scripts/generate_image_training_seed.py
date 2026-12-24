"""Generate deterministic source-only E01/E02 enrollment, not trained weights."""
import gzip
import json
from pathlib import Path
from asterion.owned.synthesis_native import artwork_corpus_template, artwork_corpus_architecture_program
from asterion.owned.tokenization import ByteTokenizer
from asterion.owned.preparation_native import source_program, native_record_program, preparation_contract
from asterion.owned.portable_acquisition import compile_architecture_acquisition
from asterion.owned.closure_native import full_file_program
from asterion.owned.resolver_native import native_role

def contract(name, inputs, outputs):
    return {"id":name+"/1","version":1,"owner_revision":"self",
            "inputs":{p:native_role("asterion:input:"+p,"native:record") for p in inputs},
            "outputs":{p:native_role("asterion:output:"+p,"native:record") for p in outputs},
            "effects":[],"preconditions":[],"postconditions":[],"numeric_policy":"strict-reference-v1",
            "fidelity":{},"reference_checks":[],"applicability":"owned-independent-image-training"}

def build(profile):
    limits={"maximum_nodes":15000,"maximum_parameters":12000,
            "maximum_tensor_elements":64<<20,"maximum_total_elements":512<<20}
    template=artwork_corpus_template({"architecture_limits":limits},ByteTokenizer([]),profile)
    assert template is not None
    image=template["architecture"]["source"]["imageProfile"]
    h,w=image["extent"]
    name=f"construct/architecture/{profile}/main/artwork-corpus"
    construction=f"construct/file/{profile}/main"
    prep=f"acquire/prepare/observe/image/standalone/{profile}/{h}x{w}/artwork-texture"
    metadata="acquire/prepare/native-record"
    plan={"kind":"native-architecture-synthesis","derivative":profile,"operation":name,
          "architecture_limits":limits,"artwork_corpus_template":template}
    enrollment=compile_architecture_acquisition([plan])
    original={"modality":"image","source_extent":[4,h,w],"artwork_multiscale":True,
              "artwork_selected_only":True,"artwork_texture":True,
              "maximum_source_pixels":1<<31,"maximum_source_bytes":1<<40,"entries":{"decode":"decode"}}
    programs=[
        {"operation":name,"program":artwork_corpus_architecture_program("@owner",plan),"kernel":"native.program",
         "contract":contract(name,["evidence","objective","seed","revision","deterministic"],
                               ["architectureProposal","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed","requiredVerification"])},
        {"operation":construction,"program":full_file_program("@owner",
             {"derivative":profile,"standalone_image_training":True,"construction_asset_catalog":{},"mechanism_max_input_bytes":64<<20},{}),
         "kernel":"native.program",
         "contract":contract(construction,["evidence","objective","seed","revision","deterministic","mediaAssets","acquiredAssets","acquiredGraphs","fittedKnowledge","reconstruction","retainedVocalKnowledge","inductionCheckpoints"],["nativeCandidate","derivative","sourceRevision","state","canonicalWrite","acquisitionPerformed"])},
        {"operation":prep,"program":source_program("@owner",original,{"decode":"@unused"}),"kernel":"native.program","contract":preparation_contract(prep)},
        {"operation":metadata,"program":native_record_program(),"kernel":"native.program","contract":preparation_contract(metadata)},
        {"operation":enrollment["operation"],"program":enrollment["program"],"kernel":"tensor.acquire","contract":enrollment["contract"]},
    ]
    return {"profile":profile,"architecture":name,"construction":construction,"preparation":prep,"metadata":metadata,
            "imageProfile":image,"sourceExtent":[4,h,w],"programs":programs,
            "profileContract":{"id":f"asterion.{profile.lower()}.profile/1","version":1,"owner_revision":"self",
              "inputs":{},"outputs":{"native":native_role(f"asterion:{profile.lower()}/native",f"{profile.lower()}:native")},
              "effects":[],"preconditions":[],"postconditions":[],"numeric_policy":"strict-reference-v1","fidelity":{},
              "reference_checks":[],"applicability":f"owned-{profile.lower()}-profile"}}

if __name__=="__main__":
    out=Path(__file__).resolve().parents[1]/"native/src/image_training_seeds.json.gz"
    data=json.dumps({p:build(p) for p in ("E01","E02")},sort_keys=True,separators=(",",":"),ensure_ascii=False).encode()
    out.write_bytes(gzip.compress(data,compresslevel=9,mtime=0))
    print("Source-only seed definitions:",len(data),"bytes; compressed:",out.stat().st_size)
