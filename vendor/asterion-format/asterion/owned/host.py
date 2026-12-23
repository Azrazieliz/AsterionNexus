"""Existing-host execution of explicitly granted owned File Creator tasks.

This is a runtime component, not an application/service. Filesystem, evidence,
training and publication authorities are passed by the actual authorized host;
native file inputs cannot manufacture them. Native inference/control code and
the complete provider source are pinned in the E09 owned source closure.
"""
from __future__ import annotations

from dataclasses import asdict
from copy import deepcopy
from pathlib import Path
from hashlib import sha256

from .contracts import OwnedFault, digest
from .creator import Creator, OwnedModelProvider, WorkItem, CollectionJobs
from .package import OwnedNeutralMaterializer
from .executable_providers import ExecutableNativeConstructor
from .structured import DecodePolicy
from .tokenization import ByteTokenizer


class NativeIndependentVerifier:
    def __init__(self, context, contract, *, candidate_namespace, candidate_revision, native_library,
                 candidate_open_options, plan_handle, request_role="candidate", result_role="verification"):
        self.context, self.contract = context, contract
        matches=[offer for offer in context.offers if offer.contract==contract]
        if len(matches)!=1 or matches[0].owner==candidate_namespace or matches[0].revision==candidate_revision:
            raise OwnedFault("circular_evaluation", "Construction verifier must be an actual independent pinned native authority")
        self.offer=matches[0]
        self.revision=self.offer.revision
        self.request_role,self.result_role=request_role,result_role
        self.library,self.options,self.plan_handle=native_library,dict(candidate_open_options),plan_handle
        if self.options.get("compute") is not True or self.options.get("edit") is not False or any(key in self.options for key in ("signingKeyFile","publicationGrant","acquisitionGrant")):
            raise OwnedFault("permission_denied", "Independent candidate execution needs a read-only compute grant without signing or acquisition authority")
        if plan_handle.namespace!=self.offer.owner or plan_handle.revision!=self.offer.revision:
            raise OwnedFault("circular_evaluation", "Construction task plan is not owned by the independent pinned verifier")

    def _frozen_plan(self,item):
        page=self.context.query(self.plan_handle,{"operation":"get","kind":"objects","pointer":"/payload"})
        if not page.get("complete") or len(page.get("records",()))!=1:
            raise OwnedFault("unavailable_verifier", "Independent frozen construction task plan is unavailable")
        row=page["records"][0]
        plan=row["value"] if "value" in row else row["payload"]
        if plan.get("verifier") not in {"self",self.revision} or not plan.get("tasks") or not set(item.obligations)<=set(plan["obligations"]):
            raise OwnedFault("incomplete_verifier", "Frozen independent plan does not cover every required construction obligation")
        return plan

    def _execute(self,item,prepared,budget,*,plan=None,retained=None):
        from .native_backend import metered_host_call
        plan=self._frozen_plan(item) if plan is None else plan
        actual=prepared["candidate"]
        identity=(actual["namespace"],actual["revision"])
        observed=[]
        with self.library.open(actual["candidateFile"],**{**self.options,"revision":actual["revision"],"edit":False}) as session:
            pin=session.request({"method":"capabilities"})
            if (pin.get("namespace"),pin.get("revision"))!=identity:
                raise OwnedFault("stale_receipt", "Independent evaluator opened a different actual candidate")
            closure=metered_host_call(session.request,{"method":"verifyClosure","history":True,"expected":actual["revision"],
                **({"budget":self.options["budget"]} if "budget" in self.options else {})},budget)
            if closure.get("complete") is not True:
                raise OwnedFault("corrupt_closure", "Actual private candidate closure is incomplete")
            profile=None
            if retained is not None:
                # The actual exported native profile is observed in the same
                # read-only session as the frozen tests. It is not reconstructed
                # from a host checkpoint which may have discarded its bodies.
                page=metered_host_call(session.request,{"method":"nativeQuery","operation":"get","kind":"objects",
                    "id":actual["object"],"namespace":identity[0],"revision":identity[1],"expected":identity[1],
                    "pointer":"","limit":1,**({"budget":self.options["budget"]} if "budget" in self.options else {})},budget)
                if page.get("complete") is not True or page.get("revision")!=identity[1] or len(page.get("records",()))!=1:
                    raise OwnedFault("invalid_verifier","Retained Character profile was not observed through its actual signed native record")
                profile=page["records"][0]
                if profile.get("id")!=actual["object"] or profile.get("type")!="asterion:profile":
                    raise OwnedFault("invalid_verifier","Retained candidate observation selected another actual native Object")
            seen=set()
            for task in plan["tasks"]:
                if task["id"] in seen or task["derivative"]!=item.derivative:
                    raise OwnedFault("invalid_verifier", "Independent construction tasks repeat or target another derivative")
                seen.add(task["id"])
                budget.charge(work=1)
                work=min(task["maximumWork"],budget.max_work-budget.work)
                memory=min(task["memoryBytes"],budget.max_bytes-budget.reservations)
                depth=task["maximumDepth"]
                branches=min(task["maximumBranches"],work)
                if type(depth) is not int or type(branches) is not int or min(depth,branches)<=0:
                    raise OwnedFault("invalid_verifier", "Frozen verifier tasks require explicit positive native depth and branch bounds")
                host_limits=self.options.get("budget")
                if host_limits is not None:
                    depth=min(depth,host_limits["depth"])
                    branches=min(branches,host_limits["branches"])
                    work=min(work,host_limits["work"])
                    memory=min(memory,host_limits["memory_bytes"])
                output=min(budget.max_outputs-budget.output_bytes,host_limits["output_bytes"]) if host_limits else budget.max_outputs-budget.output_bytes
                read=min(memory,host_limits["read_bytes"]) if host_limits else memory
                inputs=deepcopy(task["inputs"])
                captured={"objective":item.objective,"identity":item.identity,"obligations":list(item.obligations),"retained":retained}
                for role,pointer in task.get("inputBindings",{}).items():
                    if not isinstance(role,str) or not role or role=="revision" or not isinstance(pointer,str) or not pointer.startswith("/"):
                        raise OwnedFault("invalid_verifier","Frozen construction task has an invalid captured-input binding")
                    value=captured
                    try:
                        for component in pointer[1:].split("/"):
                            component=component.replace("~1","/").replace("~0","~")
                            value=value[int(component)] if isinstance(value,list) else value[component]
                    except (KeyError,IndexError,ValueError,TypeError) as error:
                        raise OwnedFault("unavailable_verifier","Actual current construction input required by the frozen task is unavailable") from error
                    inputs[role]=deepcopy(value)
                request={"method":"nativeInvoke","namespace":identity[0],"revision":identity[1],"expected":identity[1],"hostView":False,
                    "operation":task["operation"],"inputs":{**inputs,"revision":identity[1]},"seed":task["seed"],
                    "maximumWork":work,"budget":{"work":work,"memory_bytes":memory,"read_bytes":read,"output_bytes":output,
                        "depth":depth,"branches":branches}}
                try:
                    result=metered_host_call(session.request,request,budget)
                    observed.append({"task":task["id"],"result":result,"completed":True})
                except Exception as failure:
                    if budget.cancelled():
                        raise OwnedFault("cancelled", "Independent construction evaluation was cancelled") from failure
                    if getattr(failure,"code","") in ("cancelled","resource_exhausted","resumable_pause","E_CANCELLED","E_LIMIT","E_RESOURCE_EXHAUSTED"):
                        raise
                    observed.append({"task":task["id"],"completed":False,"error":{"code":getattr(failure,"code","native_failure"),"message":str(failure)}})
            final=session.request({"method":"capabilities"})
            if (final.get("namespace"),final.get("revision"))!=identity:
                raise OwnedFault("receiver_adaptation", "Independent verification changed its immutable candidate")
        return {"plan":{"namespace":self.plan_handle.namespace,"revision":self.plan_handle.revision,"object":self.plan_handle.object_id},
                "observations":observed,"closure":closure,"candidateRevision":identity[1],"candidateSha256":actual["candidateSha256"],
                **({"nativeProfile":profile,"currentWorkDigest":digest(asdict(item))} if retained is not None else {})}

    def verify_existing(self,item,actual,observation,budget):
        """Re-admit real retained knowledge under the current frozen obligations.

        An unchanged-target optimization never reuses a prior quality verdict.
        The independent verifier must explicitly support this actual byte and
        task observation protocol, and bind its fresh result to current work.
        Older verification plans simply leave reconstruction necessary.
        """
        plan=self._frozen_plan(item)
        policy=plan.get("retainedCandidatePolicy")
        if not isinstance(policy,dict) or policy.get("schema")!="asterion.retained-candidate-verification/1" or any(
                policy.get(name) is not True for name in ("currentCanonicalContext","currentEvidence","actualNativeTasks")):
            raise OwnedFault("unavailable_retained_verifier","The actual frozen verifier has no independently admitted retained-candidate route")
        work_digest=digest(asdict(item))
        public={key:actual[key] for key in ("namespace","revision","object","manifestChunk","candidateSha256")}
        identity=digest({"schema":"asterion.retained-candidate/1","candidate":public,"workDigest":work_digest,"observation":observation})
        execution=self._execute(item,{"candidate":actual},budget,plan=plan,retained=observation)
        request={"derivative":item.derivative,"identity":item.identity,"mode":item.mode,"expectedRevision":item.expected_revision,
            "authority":item.authority,"obligations":list(item.obligations),"evidence":list(item.evidence_roots),"objective":deepcopy(item.objective),
            "candidateKind":"retained-independent-native","retainedNative":public,"currentSourceObservation":observation,
            "execution":execution,"candidateDigest":identity,"candidateRevision":actual["revision"],
            "candidateSha256":actual["candidateSha256"],"currentWorkDigest":work_digest}
        result=self.context.invoke(self.contract,{self.request_role:request})[self.result_role]
        if result.get("verifier")!=self.revision or result.get("independent") is not True or result.get("candidateDigest")!=identity or \
                result.get("candidateRevision")!=actual["revision"] or result.get("candidateSha256")!=actual["candidateSha256"] or \
                result.get("currentWorkDigest")!=work_digest or result.get("retainedCandidateProtocol")!=policy["schema"]:
            raise OwnedFault("invalid_verifier","Fresh retained-candidate admission does not bind the actual bytes and current canonical/evidence request")
        return result

    def verify(self, item, candidate, budget):
        # Host paths and signing controls are not passed into another file.
        prepared=candidate["materialized"]
        native=prepared["request"]
        execution=self._execute(item,prepared,budget)
        chunks=[]
        reserved=0
        try:
            for descriptor in native["chunks"]:
                if "bytes" in descriptor:
                    raw=bytes(descriptor["bytes"])
                else:
                    size=descriptor.get("length",Path(descriptor["path"]).stat().st_size-descriptor.get("offset",0))
                    if size<0:
                        raise OwnedFault("corrupt_closure", "Materialized closure has a negative resource extent")
                    budget.charge(work=size,reserve=size*32)
                    reserved+=size*32
                    with Path(descriptor["path"]).open("rb") as stream:
                        stream.seek(descriptor.get("offset",0))
                        raw=stream.read(size)
                    if len(raw)!=size:
                        raise OwnedFault("corrupt_closure", "Materialized closure resource ended before its bound extent")
                if sha256(raw).hexdigest()!=descriptor["expectedSha256"]:
                    raise OwnedFault("corrupt_closure", "Materialized closure bytes changed before independent verification")
                chunks.append({"kind":descriptor["kind"],"bytes":list(raw),"sha256":descriptor["expectedSha256"]})
            request={"derivative":item.derivative,"identity":item.identity,"mode":item.mode,"expectedRevision":item.expected_revision,
                "authority":item.authority,"obligations":list(item.obligations),"evidence":list(item.evidence_roots),
                "objective":deepcopy(item.objective),
                "native":{key:native[key] for key in ("namespace","profile","records","exports","ownedRoots","evidenceRoots","dependencies")},
                "chunks":chunks,"execution":execution,"modelRevision":candidate.get("owned_model_revision"),"candidateDigest":prepared["candidateDigest"],
                "candidateRevision":prepared["candidate"]["revision"],"candidateSha256":prepared["candidate"]["candidateSha256"]}
            result=self.context.invoke(self.contract,{self.request_role:request})[self.result_role]
        finally:
            budget.release(reserved)
        if result.get("verifier")!=self.revision or result.get("independent") is not True or result.get("candidateDigest")!=prepared["candidateDigest"]:
            raise OwnedFault("invalid_verifier", "Independent construction mechanism did not return its actual pinned witness")
        return result


class FileCreatorRuntime:
    """All-sixteen provider registry and concrete neutral publication pathway."""
    def __init__(self, bundle, context, *, native_library, native_session, authority, evidence_resolver,
                 corpus_resolver, candidate_root, resolver_factory, representation_producers,
                 representation_resolver, publication_resolver, association_committer, verifier_factory,
                 worker_context_factory=None, model_resolver=None):
        from ..knowledge_providers import AcquiredModelResolver, E09KnowledgeAcquirer, KnowledgeProvider
        from .observations import observe_records
        if bundle.model.spec.profile!="E09":
            raise OwnedFault("incompatible_provider", "Ordinary File Creator needs its acquired E09 owned intelligence")
        if authority.get("executionAuthorized") is not True or authority.get("constructionGrant") is not True:
            raise OwnedFault("permission_denied", "File Creator execution requires the separately authorized host phase")
        if bundle.manifest["state"]!="accepted" and authority.get("candidateEvaluationGrant") is not True:
            raise OwnedFault("unvalidated", "Unaccepted E09 construction requires explicit candidate-evaluation scope")
        self.bundle,self.context=bundle,context
        self.library,self.session,self.authority=native_library,native_session,dict(authority)
        self.publication_resolver,self.association_committer=publication_resolver,association_committer
        self.verifier_factory=verifier_factory
        self.worker_context_factory=worker_context_factory
        self.evidence_resolver=evidence_resolver
        self.corpus_resolver=corpus_resolver
        self.candidate_root=Path(candidate_root).resolve()
        if model_resolver is None:
            registry=self.authority.get("knowledgeModelRegistry",{})
            if not isinstance(registry,dict):
                raise OwnedFault("invalid_model_registry","Knowledge model authority must supply an immutable registry of actual acquired models")
            authorize=getattr(evidence_resolver,"authorize",None)
            if not callable(authorize):
                if registry:
                    raise OwnedFault("permission_denied","Knowledge model selection requires an actual host grant validator")
                def authorize(*_):
                    raise OwnedFault("permission_denied","No host model registry authority was admitted")
            model_resolver=AcquiredModelResolver(registry,authorize,
                maximum_manifest_bytes=self.authority.get("maximumModelManifestBytes",8<<20))
        if not callable(model_resolver) or not callable(getattr(model_resolver,"catalog",None)) or not callable(getattr(model_resolver,"context_descriptor",None)):
            raise OwnedFault("incompatible_provider","Knowledge models require authorized selection, an exact public catalog and an immutable registry context")
        self.model_resolver=model_resolver
        self.knowledge_model_context=deepcopy(model_resolver.context_descriptor())
        def registry_unchanged():
            if model_resolver.context_descriptor()!=self.knowledge_model_context:
                raise OwnedFault("stale_receipt","Knowledge construction model registry changed within its captured producer context")
        def model_catalog(item,budget):
            registry_unchanged()
            return model_resolver.catalog(item,budget)
        def resolve_model(specification,item,context,budget):
            registry_unchanged()
            return model_resolver(specification,item,context,budget)
        self.observation_operations=deepcopy(self.authority.get("observationOperations"))
        def observe_evidence(item,records,context,budget):
            if self.authority.get("observationOperations")!=self.observation_operations:
                raise OwnedFault("stale_receipt","Knowledge source perception operations changed within the captured producer context")
            return observe_records(item,context,records,budget,operations=self.observation_operations,
                execution_authorized=self.authority.get("executionAuthorized"))
        self.vocal_acquisition_operation=deepcopy(self.authority.get("vocalAcquisitionOperation"))
        if self.vocal_acquisition_operation is not None and not isinstance(self.vocal_acquisition_operation,str):
            raise OwnedFault("invalid_scope","Vocal acquisition selection must name one actual owned native operation")
        def acquire_vocal(item,context,request,budget):
            from .vocal_acquisition import acquire_vocal_identity
            if self.authority.get("vocalAcquisitionOperation")!=self.vocal_acquisition_operation:
                raise OwnedFault("stale_receipt","Vocal acquisition operation changed within its captured constructor context")
            return acquire_vocal_identity(item,context,request,budget,operation=self.vocal_acquisition_operation,
                execution_authorized=self.authority.get("executionAuthorized"))
        assets=bundle.manifest["owned_assets"]
        tokenizer=ByteTokenizer(assets["tokenizer"]["merges"])
        acquirer=E09KnowledgeAcquirer(bundle,tokenizer,DecodePolicy(**assets["knowledge_decode_policy"]),
            decode_limits=assets["knowledge_decode_limits"],model_catalog=model_catalog)
        self.providers={}
        for derivative in (f"K{i:02}" for i in range(1,8)):
            self.providers[derivative]=KnowledgeProvider(derivative,evidence_resolver,acquirer=acquirer,
                resolver=resolver_factory,representation_producers=representation_producers.get(derivative,{}),
                representation_resolver=representation_resolver,model_resolver=resolve_model,evidence_observer=observe_evidence,
                vocal_acquirer=acquire_vocal)
        constructor=ExecutableNativeConstructor(resolver=resolver_factory,evidence_resolver=evidence_resolver)
        for derivative in (f"E{i:02}" for i in range(1,10)):
            self.providers[derivative]=OwnedModelProvider(derivative,corpus_resolver,Path(candidate_root)/derivative,constructor)

    def creator(self, item, *, context=None, session=None, publication=None, checkpoint=None):
        context=self.context if context is None else context
        session=self.session if session is None else session
        publication=self.publication_resolver(item,self.authority) if publication is None else publication
        envelope=publication["construction"]
        if envelope["namespace"]!=item.objective["namespace"] or item.authority!=envelope["namespace"]:
            raise OwnedFault("permission_denied", "Host construction authority differs from the independent target file")
        portable_operation=item.objective.get("portable_operation")
        architecture_operation=item.objective.get("architecture_operation")
        if item.derivative.startswith("E") and portable_operation is None and self.authority.get("trainingAuthorized") is not True:
            raise OwnedFault("permission_denied", "Owned model acquisition/training requires its separate explicit phase grant")
        materializer=OwnedNeutralMaterializer(self.library,envelope,self.association_committer,
            session=session,registration=publication.get("registration"),checkpoint=checkpoint,budget=context.budget)
        verifier=self.verifier_factory(item,context)
        providers=self.providers
        if architecture_operation is not None:
            if portable_operation is None:
                raise OwnedFault("unavailable_provider", "New owned architecture acquisition requires its actual final native construction operation")
            from .synthesis import NativeSynthesisProvider
            providers={**providers,item.derivative:NativeSynthesisProvider(item.derivative,architecture_operation,portable_operation,
                self.evidence_resolver,self.corpus_resolver,self.candidate_root/"synthesis",authority=self.authority)}
        elif portable_operation is not None:
            from .portable_creator import NativeConstructionProvider
            providers={**providers,item.derivative:NativeConstructionProvider(item.derivative,portable_operation,self.evidence_resolver,
                self.candidate_root/"portable",maximum_chunk_bytes=self.authority["maximumTransferChunkBytes"],authority=self.authority)}
        return Creator(self.bundle,context,providers,materializer,verifier)

    def construct(self, item, *, context=None, session=None, publication=None, checkpoint=None):
        item=WorkItem(**item) if isinstance(item,dict) else item
        actual_context=self.context if context is None else context
        before=self.bundle.parameter_digest(budget=actual_context.budget)
        result=self.creator(item,context=context,session=session,publication=publication,checkpoint=checkpoint).construct(item)
        if self.bundle.parameter_digest(budget=actual_context.budget)!=before:
            raise OwnedFault("receiver_adaptation", "Constructing another independent file changed the E09 producer")
        return result

    def maintain_collection(self, journal, taxonomy, *, query_page, make_item, now, associate, cancelled, parallelism, lease_seconds):
        """Ordinary unattended scale path; no special corpus is selected here."""
        if not self.context.is_pinned(taxonomy["namespace"],taxonomy["revision"]):
            raise OwnedFault("stale_receipt", "Collection maintenance requires the actual pinned taxonomy")
        jobs=CollectionJobs(journal)
        jobs.enumerate(taxonomy["namespace"],taxonomy["revision"],query_page,make_item)
        if parallelism>1 and self.worker_context_factory is None:
            raise OwnedFault("unavailable_resource", "Concurrent collection work requires separately scoped native sessions and budgets")
        # Each worker receives the same immutable acquired E09 model but an
        # independent work item, authority envelope, publisher and verifier.
        runtime=self
        class Worker:
            def __init__(self):
                self.context,self.session=(runtime.context,runtime.session) if runtime.worker_context_factory is None else runtime.worker_context_factory()
                if parallelism>1 and (self.context is runtime.context or self.context.budget is runtime.context.budget or self.session is runtime.session):
                    raise OwnedFault("invalid_scope", "Concurrent workers cannot share a mutable native session or resource budget")
                if self.context.pins!=runtime.context.pins or self.context.grants!=runtime.context.grants:
                    raise OwnedFault("stale_receipt", "Worker context does not preserve the exact collection authority and source pins")
            def construct(self,item):
                return runtime.construct(item,context=self.context,session=self.session)
            def cancel(self):
                self.session.cancel()
            def close(self):
                if self.session is not runtime.session:
                    self.session.close()
        return jobs.run(Worker,now,parallelism=parallelism,lease_seconds=lease_seconds,associate=associate,cancelled=cancelled)

    def maintain_native_collection(self,journal,taxonomy,*,authority,policy,now,cancelled,parallelism,lease_seconds):
        """Use the real indexed K07 operations and owner publication boundary.

        The explicit host authority supplies destinations, owner key grants,
        native read/compute limits and the independently frozen verification
        policy. Canonical entries never supply host paths or signing rights.
        """
        from .collection import NativeCharacterCollection
        with NativeCharacterCollection(self,journal,taxonomy,authority=authority,policy=policy,now=now,cancelled=cancelled) as collection:
            return collection.run(parallelism=parallelism,lease_seconds=lease_seconds)
