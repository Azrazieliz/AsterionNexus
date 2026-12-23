"""Future source fixtures for same-object original K01 plate backing publication."""
from copy import deepcopy

import pytest

from asterion.knowledge_character_plate_backing import BITMAP_SLOT,DOMAIN,FIELD,READ,RECONCILE,STAGE,install
from asterion.knowledge_providers import _validate_program
from asterion.owned.contracts import OwnedFault


class Assembly:
    namespace="character"
    def __init__(self,plate,object_id,role):
        self.data={}
        self.content={role:[object_id]}
        self.records={"objects":{object_id:{"payload":deepcopy(plate)}}}
        self.programs={}
    def identity(self,name):
        return "character:"+name
    def operation(self,name):
        return self.identity(name)
    def program(self,name,program,contract,**flags):
        self.programs[name]=(program,contract,flags)
        return self.operation(name)


def terms(value):
    yield value
    for child in value.values() if isinstance(value,dict) else value if isinstance(value,list) else ():
        yield from terms(child)


@pytest.mark.parametrize("name,role",[
    ("canonical","character.canonical"),("clinical","character.clinical"),("detail/hair","character.details"),
])
def test_original_backing_runs_from_the_existing_native_2d_role_and_retains_exact_semantic_path(name,role):
    scope={"layer":"source-ink","evidenceRoot":"raw-sheet","sha256":"b"*64,"encodedBytes":256,"width":16,"height":16,
        "source":{"namespace":"original","revision":"immutable","object":"original:plate-png"}}
    slot={key:scope[key] for key in ("evidenceRoot","sha256","encodedBytes","width","height")}
    slot["schema"]=BITMAP_SLOT
    path={"id":"clipped-lock","closed":True,"points":[[1,1],[10,1],[1,10]],"fill":"#b8a090"}
    native={"kind":"native-illustration","independent":True,"frame":"registered-plate","units":"px","width":16,"height":16,
        "paths":[path],"layers":[{"id":"source-ink","registeredBitmapSource":slot}],"palette":[{"rgb":[184,160,144]}],
        "legend":[{"text":"Anatomical region independently represented on the plate"}]}
    object_id="character:actual-"+name;feature="character:actual-feature"
    character={"features":{feature:{"role":"region"}},"correspondences":[{"feature":feature,"representation":object_id,
        "frame":"registered-plate","locator":{"path":"/paths/0"},"evidence":["independent-semantic-registration"]}]}
    witness={"feature":"enrolled","path":"/paths/0","bitmapLayer":"source-ink","correspondenceEvidence":"independent-semantic-registration",
        "inside":[{"pixel":[2,2],"rgba":[184,160,144,255]}],"outside":[{"pixel":[13,13],"rgba":[255,255,255,255]}]}
    policy={"schema":"asterion.character-independent-plate-originals/1","maximumEncodedBytes":1024,"maximumDecodedPixels":256,
        "maximumPointSamples":16,"plates":{name:{"originalBitmapLayers":[scope],"semanticWitnesses":[witness]}}}
    roots={"raw-sheet","independent-semantic-registration"}
    a=Assembly(native,object_id,role)
    install(a,policy,character,roots,{name:object_id},{"enrolled":feature})
    assert RECONCILE in a.data["mandatoryReconciliation"]
    assert a.records["objects"][object_id]["payload"][FIELD]["state"]=="unacquired"
    assert a.records["objects"][object_id]["payload"]["paths"]==native["paths"]
    assert a.programs["character.plate.verify-backing-pixels"][0]["format"]=="png-pixels"
    for op in [STAGE,RECONCILE,READ]:
        program,_,_=a.programs[op]
        _validate_program(program,set())
    reconcile=list(terms(a.programs[RECONCILE][0]["body"]))
    assert "actual-signed-inside-and-outside-original-Character-png-witnesses" in reconcile
    assert "media.verify-plate-coverage" in reconcile
    assert "media.verify-independent-element-plate" in reconcile
    assert feature in reconcile and DOMAIN in reconcile and "/paths/0" in reconcile
    read=list(terms(a.programs[READ][0]["body"]))
    assert "offline-read-exact-original-backed-editable-Character-plate" in read
    assert "readResource" not in read and "native.invoke" not in read

    with pytest.raises(OwnedFault,match="distinct admitted original"):
        install(Assembly(native,object_id,role),policy,character,roots-{"raw-sheet"},{name:object_id},{"enrolled":feature})
    invalid=deepcopy(character)
    invalid["correspondences"][0]["evidence"]=["raw-sheet"]
    with pytest.raises(OwnedFault,match="existing exact canonical semantic correspondence"):
        install(Assembly(native,object_id,role),policy,invalid,roots,{name:object_id},{"enrolled":feature})
