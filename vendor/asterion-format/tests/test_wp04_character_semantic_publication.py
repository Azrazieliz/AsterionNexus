"""Future source fixtures for signed K01 correspondence publication/readback."""

from asterion.knowledge_character_semantic_publication import (
    BODY, OBSERVE, PREPARE, READ, RECONCILE, SCHEMA, STAGE, install_publication,
)
from asterion.knowledge_providers import _validate_program


class Enrollment:
    namespace = "character-namespace"

    def __init__(self):
        self.operations = {}
        self.records = {}
        self.data = {"mandatoryReconciliation": ["previous.reconcile"]}

    def object(self, name, kind, value, **fields):
        slot = "character:" + name
        self.records[slot] = (kind, value, fields)
        return slot

    def identity(self, name):
        return "character:" + name

    def operation(self, name):
        assert name in (BODY, OBSERVE)
        return "character:" + name

    def program(self, name, program, contract, **fields):
        self.operations[name] = (program, contract, fields)


def _walk(value):
    yield value
    for child in value.values() if isinstance(value,dict) else value if isinstance(value,list) else ():
        yield from _walk(child)


def test_owned_publication_prepares_native_cas_and_offline_readback():
    a=Enrollment()
    sources=[{"evidence":"first-signed-fit","partition":"fit"},
             {"evidence":"second-signed-fit","partition":"fit"},
             {"evidence":"independent-heldout","partition":"heldout"}]
    install_publication(a,{"existing-features":{}},sources)
    assert set(a.operations)=={STAGE,PREPARE,RECONCILE,READ}
    assert a.data["retainedReconstructedSemantics"]["prepare"]==PREPARE
    prepared,declared,_=a.operations[PREPARE]
    _validate_program(prepared,set())
    assert set(declared["inputs"])=={"request","revision"}
    assert "prepared-original-bound-semantic-reconciliation" in list(_walk(prepared))
    assert "character:"+OBSERVE in list(_walk(prepared))
    assert "character:"+BODY in list(_walk(prepared))
    assert set(a.data["mandatoryReconciliation"])=={"previous.reconcile",RECONCILE}
    slot=a.data["retainedReconstructedSemantics"]["record"]
    assert a.records[slot][1]=={"correspondence":{"schema":SCHEMA,"state":"unacquired"}}
    assert list(a.records[slot][2]["evidence"])==[row["evidence"] for row in sources]
    stage,reconcile,read=(a.operations[operation][0] for operation in (STAGE,RECONCILE,READ))
    for program in (stage,reconcile,read):
        _validate_program(program,set())
    assert "acquisition-request" in list(_walk(stage))
    assert "no-caller-supplied-Character-correspondence-or-geometry" in list(_walk(reconcile))
    assert "character:"+OBSERVE in list(_walk(reconcile))
    assert "character:"+BODY in list(_walk(reconcile))
    assert "actually-reopened-portable-Character-correspondence" in list(_walk(reconcile))
    assert "ordinary-profile-edits-preserve-retained-Character-semantic-authority" in list(_walk(reconcile))
    assert "original-pixel" in list(_walk(read))
    assert "feature" in list(_walk(read))
    assert "face" in list(_walk(read))
    assert "fitOriginals" in [key for row in _walk(read) if isinstance(row,dict) for key in row]
    assert all(not isinstance(row,dict) or row.get("op")!="native.invoke" for row in _walk(read))
