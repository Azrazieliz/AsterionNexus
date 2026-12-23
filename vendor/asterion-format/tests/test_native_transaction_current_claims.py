"""Future host-routing tests; independent native evidence comes from D22."""
from asterion.native_transactions import NativeCoordinator
from asterion.store import Fault


class Participant:
    def __init__(self, identity):
        self.identity = identity
        self.options = {"journal": "/fixture/" + identity, "files": {"owner": "/fixture/package"}}

    def proposal_digest(self, proposal):
        return "prepared-" + self.identity

    def prepare(self, proposal):
        return self.proposal_digest(proposal)

    def apply_decision(self, receipt):
        return {"status": "decided", "vector": {"epoch": 2, "transaction": "later-edit"}}


class Journal:
    options = {"journal": "/fixture/coordinator"}

    def __init__(self):
        self.record = None
        self.current_error = None
        self.observed = []

    def request(self, operation, **arguments):
        self.observed.append((operation, arguments))
        if operation == "coordinatorDecision":
            return {"found": self.record is not None, "record": self.record}
        if operation in {"signCoordinator", "signDecision"}:
            return {"proof": {"fixture": "not native cryptographic evidence"}}
        if operation == "recordCoordinator":
            self.record = arguments["record"]
            return {"durable": True}
        if operation == "coherentState":
            if self.current_error:
                raise Fault(self.current_error, "exact read-set footprint advanced")
            return {"status": "coherent_current", "claimsCurrent": True,
                    "transaction": arguments["transaction"], "commonDecisionDigest": "0"*64,
                    "heads": {"owner": "new-revision"}}
        raise AssertionError(operation)


def test_commit_acknowledgements_do_not_claim_current_after_replay():
    journal = Journal()
    coordinator = NativeCoordinator(journal, namespace="coordinator", signing_key_file="/fixture/coordinator-key")
    participants = {identity: Participant(identity) for identity in ("local-a", "local-b")}
    proposals = {identity: {"id": "edit", "coordinator": "coordinator"} for identity in participants}
    initial = coordinator.publish(proposals, participants)
    assert initial["complete"] and initial["currentCoherent"]
    assert initial["currentConsistency"]["heads"] == {"owner": "new-revision"}

    journal.current_error = "E_PENDING"
    for replay in (coordinator.publish(proposals, participants), coordinator.recover("edit", participants)):
        assert replay["complete"] and not replay["currentCoherent"]
        assert replay["currentConsistency"] == {"status": "reconciliation_pending", "claimsCurrent": False, "code": "E_PENDING"}
        assert all(result["vector"]["transaction"] == "later-edit" for result in replay["participants"].values())
    reads = [args for operation,args in journal.observed if operation == "coherentState"]
    assert len(reads) == 3
    assert all(set(args["participants"]) == set(participants) and args["transaction"] == "edit" for args in reads)
