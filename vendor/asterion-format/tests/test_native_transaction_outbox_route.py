"""Future host-route tests; independent native attestations are tested in the Rust fixture."""
from asterion.native_transactions import NativeCoordinator
from asterion.store import Fault


class CoordinatorHost:
    def __init__(self):
        self.options = {"journal": "/fixture/coordinator", "participantVoteAuthorities": {"a": "owner-a", "b": "owner-b"}}
        self.record = None
        self.receipts = {}
        self.calls = []
        self.offline = False

    def request(self, operation, **q):
        self.calls.append(operation)
        if self.offline:
            raise OSError("coordinator unavailable")
        if operation == "coordinatorDecision":
            return {"found": self.record is not None, "record": self.record}
        if operation in {"signCoordinator", "signDecision"}:
            assert q["signingKeyFile"] == "/fixture/coordinator-key"
            return {"proof": {"notNativeEvidence": operation}}
        if operation == "recordCoordinatorOutbox":
            self.record, self.receipts = q["record"], q["receipts"]
            assert set(self.receipts) == {"a", "b"}
            return {"status": "coordinator_outbox_staged"}
        if operation == "coordinatorDelivery":
            return {"found": True, "delivery": {"participant": q["participant"], "receipt": self.receipts[q["participant"]]}}
        if operation == "coherentState":
            raise Fault("E_PENDING", "No current vector proof in this host-routing fixture")
        raise AssertionError(operation)


class Participant:
    def __init__(self, identity):
        self.identity = identity
        self.owner = "owner-" + identity
        self.participant = self
        self.options = {"journal": "/fixture/" + identity, "files": {self.owner: "/fixture/" + identity + ".asterion"}}
        self.staged = None
        self.accepted = False
        self.defer = identity == "b"

    def proposal_digest(self, proposal):
        return "digest-" + self.identity

    def prepare(self, proposal):
        return self.proposal_digest(proposal)

    def prepare_vote(self, transaction):
        return {"body": {"participant": self.identity, "issuer": self.owner,
                         "proposalDigest": self.proposal_digest(None), "transaction": transaction}}

    def stage_decision_delivery(self, delivery, *, vote_authorities):
        assert vote_authorities[self.identity] == self.owner
        assert delivery["participant"] == self.identity
        self.staged = delivery

    def accept_staged(self, transaction):
        assert self.staged["receipt"]["transaction"] == transaction
        self.accepted = True
        return {"status": "participant_decision_accepted", "published": False}

    def recover_accepted(self, transaction):
        if not self.accepted:
            return {"status": "participant_acceptance_pending", "transaction": transaction}
        if self.defer:
            raise OSError("participant interrupted after seal before publication")
        return {"status": "participant_completion_already_durable", "decision": "commit", "transaction": transaction}


def test_explicit_outbox_retries_use_local_acceptance_without_fresh_coordinator_signing():
    host = CoordinatorHost()
    coordinator = NativeCoordinator(host, namespace="coordinator", signing_key_file="/fixture/coordinator-key")
    participants = {identity: Participant(identity) for identity in ("a", "b")}
    proposals = {identity: {"id": "safe-edit", "coordinator": "coordinator"} for identity in participants}
    result = coordinator.publish(proposals, participants, decision_acceptors=participants)
    assert result["decision"] == "commit" and not result["complete"]
    assert [entry["participant"] for entry in result["pending"]] == ["b"]
    assert host.calls.count("recordCoordinatorOutbox") == 1
    assert "recordCoordinator" not in host.calls
    assert host.calls.count("signDecision") == 2
    assert participants["b"].accepted
    host.offline = True
    participants["b"].defer = False
    local = coordinator.recover("safe-edit", participants, decision_acceptors=participants)
    assert local["localComplete"] and not local["currentCoherent"]
    assert set(local["participants"]) == {"a", "b"}
    assert host.calls.count("signDecision") == 2
