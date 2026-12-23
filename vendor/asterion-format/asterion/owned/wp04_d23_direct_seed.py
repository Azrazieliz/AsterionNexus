"""Private direct K06 authoring before File Creator admission (D23).

This is a constrained use of the existing Knowledge assembly and neutral
writer. It never uses an E09 proposal, acquired Creator session or publication
authority. The actual held-out loop is withheld until independent qualification.
"""
from copy import deepcopy
from dataclasses import dataclass

from ..knowledge_providers import FileEvidenceResolver, KnowledgeProvider, keyed
from .conformance import rational
from .contracts import OwnedFault
from .creator import WorkItem
from .initial_seed import stage_authored_initial_seed
from .native_experiments import ExperimentFile
from .package import OwnedNeutralMaterializer


@dataclass(frozen=True)
class PreparedK06Seed:
    file: ExperimentFile
    source: dict
    authored: dict


def _fail(detail):
    raise OwnedFault("incomplete_worked_fixture","D23 direct pre-Creator Motion seed: "+detail)


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(char in "0123456789abcdef" for char in value)


def prepare_d23_direct_motion_seed(item,evidence,materializer,*,resolver,driver,observed_root,withheld_root,
                                    maximum_signed_bytes,open_options,budget,phase_grants):
    if not {"private_fixture_construction","product_execution","independent_evaluation"}<=set(phase_grants):
        raise OwnedFault("execution_not_authorized","The actual direct seed may only be signed privately during separately authorized qualification")
    if (type(item) is not WorkItem or item.derivative!="K06" or item.mode!="original" or item.expected_revision is not None
            or type(evidence) is not FileEvidenceResolver or type(materializer) is not OwnedNeutralMaterializer
            or materializer.session is not None or materializer.registration is not None or materializer.checkpoint is not None
            or not isinstance(resolver,dict) or not resolver.get("owned_model")
            or type(maximum_signed_bytes) is not int or maximum_signed_bytes<=0
            or not isinstance(open_options,dict) or not open_options.get("trustedKeys")
            or any(open_options.get(k) for k in ("inspectUntrusted","construct","edit","dependencies","publication","signingKeyFile"))):
        _fail("ordinary owner-authored direct candidate, isolated neutral writer and read-only native reopen are required")
    if (not _sha(observed_root) or not _sha(withheld_root) or observed_root==withheld_root
            or observed_root not in item.evidence_roots or withheld_root in item.evidence_roots
            or any(row.get("sha256")==withheld_root for row in evidence.manifests.values())):
        _fail("measured construction loop and independently withheld raw capture must remain separate even under source aliases")
    proposal=item.objective.get("native_knowledge")
    if (not isinstance(proposal,dict) or proposal.get("derivative")!="K06" or not isinstance(driver,str) or not driver
            or any(proposal.get(key) for key in ("retainedOperations","owned_models"))
            or any(item.objective.get(k) for k in ("retainedKnowledge","counterexamples","previous_native_state"))):
        _fail("the direct ordinary author must supply actual native feature/motion content without Creator-generated or retained state")
    fields=keyed(proposal["knowledge"]["drivers"])
    selected=fields.get(driver)
    if (not isinstance(selected,dict) or selected.get("basis")!="harmonic"
            or selected.get("units")!="rad" or rational(selected.get("period"))!=2 or selected.get("phase",0)!=0
            or selected.get("offset")!=[0] or selected.get("harmonics")!=[{"order":1,"sin":[.1],"cos":[0]}]):
        _fail("the owner-authored construction must establish the actual two-second D23 harmonic hinge law")
    captured=evidence.manifests.get(observed_root,{})
    raw_capture=captured.get("sha256")
    if not _sha(raw_capture) or captured.get("mime")!="image/apng":
        _fail("the authorized measured construction cycle cannot be replaced by a procedure description")
    # No live context, E09 acquirer, foreign representation producer, model
    # resolver or callback can supply missing ordinary Motion intelligence.
    author=KnowledgeProvider("K06",evidence,resolver=deepcopy(resolver))
    candidate=author.construct(item,None,budget)
    native=candidate["native"]
    roles=native["content"]
    if (not set(("motion.identity","motion.dynamics","motion.loops","motion.interactions","motion.variation"))<=set(roles)
            or native.get("dependencies") or native.get("owned_models")
            or any(operation not in native["operations"] for operation in ("motion.evaluate","motion.trace","motion.sample-fields"))):
        _fail("direct source is not an ordinary independent operational K06 file")
    profile=native["profile_id"]
    measured_media=[]
    for object_id in roles["motion.loops"]:
        payload=native["records"]["objects"][object_id]["payload"]
        resource=payload.get("resource")
        raw=native["records"]["objects"].get(resource,{}).get("payload",{})
        if raw.get("sha256")==raw_capture and raw.get("mime")==captured["mime"] and observed_root in payload.get("evidence",()):
            measured_media.append((object_id,resource))
    if len(measured_media)!=1:
        _fail("ordinary Motion-loop role must retain the actual measured raw cycle, not an operator label")
    loop,resource=measured_media[0]
    asset=native["data"]["motion"]["retargeting"]["prototypes"].get(driver)
    if not isinstance(asset,str) or asset not in native["records"]["objects"]:
        _fail("the same pre-Creator seed must retain its actual editable root and hinge prototype")
    program_pins={name:native["operations"][name] for name in
                  ("motion.evaluate","motion.trace","motion.sample-fields")}
    prepared=stage_authored_initial_seed(item,candidate,materializer,maximum_signed_bytes=maximum_signed_bytes,
        open_options=open_options,budget=budget,phase_grants=phase_grants)
    signed,closure=prepared.candidate,prepared.closure
    source={"namespace":signed["namespace"],"revision":signed["revision"],"signedManifestChunk":signed["manifestChunk"],
            "closureDigest":closure["closureDigest"],"profileObject":profile,"prototype":asset,"loop":loop,"resource":resource,
            "captureSha256":raw_capture,"driver":driver,"operations":program_pins}
    file=prepared.file
    authoring={"schema":"asterion.wp04.d23-direct-authoring/1","candidateSha256":signed["candidateSha256"],
               "candidateDigest":prepared.candidate_digest,"constructionEvidence":list(item.evidence_roots),
               "withheldOriginal":withheld_root,"capturedSourceRoot":observed_root,"candidatePublished":signed["published"],"source":source}
    return PreparedK06Seed(file,source,authoring)
