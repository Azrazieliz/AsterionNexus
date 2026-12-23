"""Actual owned inference with native cooperation, protected edits and retained state."""
from __future__ import annotations

from dataclasses import dataclass, field
from fractions import Fraction
from hashlib import sha256
import math
from pathlib import Path
import torch
from torch.nn import functional as F

from .contracts import NativeContext, OwnedFault, digest, canonical
from .tokenization import ByteTokenizer
from . import exports


@dataclass
class ProductionResult:
    profile: str
    native_state: dict
    outputs: list[dict] = field(default_factory=list)
    receipts: list[dict] = field(default_factory=list)
    status: str = "unaccepted_candidate"
    quality: str = "requires_independent_evaluation"
    _memory: object = field(default=None,repr=False,compare=False)

    def close(self):
        """Release the retained result after its consumers/exporters finish."""
        self.native_state.clear();self.outputs.clear();self.receipts.clear()
        if self._memory is not None:self._memory.close();self._memory=None

    def __enter__(self):return self
    def __exit__(self,*failure):self.close()


def integrate_field(field, shape, context, *, steps, seed, device, budget, source=None,
                    initial=None, constraint=None, checkpoint=None, retention=None):
    """Heun integration of an acquired flow, with checkpointable native state."""
    if type(steps) is not int or steps <= 0 or any(type(n) is not int or n <= 0 for n in shape):
        raise OwnedFault("invalid_input", "Invalid flow schedule or extent")
    if retention is None:
        raise OwnedFault("invalid_residency","Native flow output requires an explicit retained-result owner")
    generator = torch.Generator(device=device).manual_seed(seed)
    size = math.prod(shape) * 4
    budget.charge(reserve=size * 5)
    transferred=False
    try:
        if initial is None:
            state = torch.randn(shape, device=device, generator=generator)
            start = 0
        else:
            if initial["seed"] != seed or initial["steps"] != steps or tuple(initial["state"].shape) != tuple(shape):
                raise OwnedFault("rebase_required", "Flow resume state differs from pinned invocation")
            state, start = initial["state"].to(device), initial["step"]
        with torch.no_grad():
            for step in range(start, steps):
                budget.charge(work=math.prod(shape) * 2)
                time = torch.full((shape[0],), step / steps, device=device)
                velocity = field(state, time, context, source=source)
                proposal = state + velocity / steps
                next_time = torch.full((shape[0],), (step + 1) / steps, device=device)
                corrected = field(proposal, next_time, context, source=source)
                # Bound explicit integration storage: no chained expression
                # leaves two unadmitted arithmetic temporaries beside all
                # five live field/state arrays. Existing checkpoint states
                # stay immutable because the replacement is a new tensor.
                del proposal
                correction=velocity+corrected
                del velocity,corrected
                correction.mul_(1/(2*steps))
                state=state+correction
                del correction
                if constraint is not None:
                    state = constraint(state, (step + 1) / steps)
                if not torch.isfinite(state).all():
                    raise OwnedFault("nonfinite_inference", "Owned vector field left its numerical domain")
                if checkpoint is not None:
                    checkpoint({"step": step + 1, "steps": steps, "seed": seed, "state": state})
        retention.claim(state,credit=size)
        transferred=True
        return state
    finally:
        budget.release(size * (4 if transferred else 5))


class ProductionSession:
    def __init__(self, bundle, native_context: NativeContext, tokenizer=None):
        self.bundle, self.context = bundle, native_context
        self.model, self.spec = bundle.model, bundle.model.spec
        self.device = next(self.model.parameters()).device
        self.assets = bundle.manifest.get("owned_assets", {})
        self.tokenizer = tokenizer or ByteTokenizer(self.assets.get("tokenizer", {}).get("merges", ()))
        if self.tokenizer.vocabulary > self.spec.vocabulary:
            raise OwnedFault("incompatible_tokenizer", "Tokenizer exceeds owned token embedding")
        from .ownership import MemoryOwner
        self._residency=MemoryOwner(self.context.budget)
        self._residency.claim(tuple(self.model.parameters())+tuple(self.model.buffers()))
        self._scratch=None

    def close(self):
        if self._scratch is not None:
            raise OwnedFault("invalid_residency","An active production must finish/cancel before its model residency closes")
        self._residency.close()

    def __enter__(self):return self
    def __exit__(self,*failure):self.close()

    def _context(self, request):
        intent=request.get("brief", "")
        if self.spec.profile=="E05":
            provider=request.get("voiceProvider")
            if provider is None:provider=request.get("producer")
            intent=canonical({"instruction":intent,"voiceRequested":provider is not None}).decode()
        tokens = self.tokenizer.encode(intent, bos=True, eos=True)
        with torch.no_grad():
            context = self.model.intent(torch.tensor([tokens], device=self.device, dtype=torch.long))
        self._context_mask = torch.ones((1, 1, 1, context.shape[1]), device=self.device, dtype=torch.bool)
        self._retained_construction = None
        construction = request.get("nativeConstruction", request.get("native_construction", request.get("nativeScore", request.get("native_scene"))))
        if construction is not None:
            if not hasattr(self.model, "construction"):
                raise OwnedFault("semantic_incompatibility", "This executable has no acquired native construction adapter")
            from .construction import direct_context
            profile = request.get("construction_profile", self.assets.get("construction_profile"))
            if profile is None:
                raise OwnedFault("unavailable_resource", "Direct native construction requires an admitted complete field profile")
            with torch.no_grad():
                fields, field_mask, retained = direct_context(self.model, self.tokenizer, construction, profile,
                    device=self.device, budget=self.context.budget)
            context = torch.cat((context, fields), 1)
            self._context_mask = torch.cat((self._context_mask, field_mask), -1)
            self._retained_construction = retained
        # Native fields have already been bound to typed roles by the resolver.
        # Their full original state remains accessible through the context.
        for binding in request.get("native_calls", ()):
            if binding["phase"] != "planning":
                continue
            if binding.get("specialist") and not request.get("specialist_operation"):
                raise OwnedFault("invalid_route", "Ordinary artwork cannot consume a specialist Methodology")
            result = self.context.invoke(binding["contract"], binding["inputs"])
            for role in binding.get("conditioning_roles", ()):
                values = torch.as_tensor(result[role], dtype=context.dtype, device=self.device)
                if values.ndim == 2:
                    values = values[None]
                if values.ndim != 3 or values.shape[0] != 1 or values.shape[-1] != self.spec.context_width:
                    raise OwnedFault("semantic_incompatibility", "Native context projection contract mismatch", role=role)
                context = torch.cat((context, values), 1)
                self._context_mask = torch.cat((self._context_mask, torch.ones((1, 1, 1, values.shape[1]), device=self.device, dtype=torch.bool)), -1)
        return context

    def produce(self, request):
        from .ownership import MemoryOwner
        if self._residency.closed or self._scratch is not None:
            raise OwnedFault("invalid_residency","Production session is closed or already executing under this memory grant")
        self._scratch=MemoryOwner(self.context.budget)
        try:
            result=self._produce(request)
            result._memory=MemoryOwner(self.context.budget)
            try:result._memory.claim((result.native_state,result.outputs,result.receipts))
            except BaseException:
                result.close()
                raise
            return result
        finally:
            self._scratch.close();self._scratch=None
            self._context_mask=None;self._retained_construction=None

    def _produce(self, request):
        from .training import REQUIRED_ACQUISITION_COMPONENTS
        missing = REQUIRED_ACQUISITION_COMPONENTS[self.spec.profile] - set(self.assets.get("acquisition_components", ()))
        if missing:
            raise OwnedFault("unacquired", "The executable has incomplete actual domain acquisition", components=sorted(missing))
        if request.get("profile") != self.spec.profile:
            raise OwnedFault("semantic_incompatibility", "Requested derivative differs from owned intelligence")
        if request.get("model_revision") != self.bundle.revision:
            raise OwnedFault("stale_receipt", "Inference model revision changed")
        if type(request.get("seed")) is not int:
            raise OwnedFault("invalid_input", "A recorded inference seed is required")
        if request.get("resources"):
            from .resources import selected_inputs
            request = selected_inputs(self.context, request)
        before = self.bundle.parameter_digest(budget=self.context.budget)
        context = self._context(request)
        self._scratch.claim((context,self._context_mask))
        with torch.inference_mode():
            dispatch = {"E01": self._image, "E02": self._image, "E03": self._geometry,
                        "E04": self._animation, "E05": self._sound, "E06": self._voice,
                        "E07": self._writing, "E08": self._identification, "E09": self._creator}
            result = dispatch[self.spec.profile](request, context)
            result.native_state["nativeConstruction"] = self._retained_construction
            result.native_state["retained_inputs"] = request.get("retained_inputs", {})
            for binding in request.get("native_calls", ()):
                if binding["phase"] == "refinement":
                    inputs = dict(binding["inputs"])
                    inputs[binding["state_role"]] = result.native_state
                    returned = self.context.invoke(binding["contract"], inputs)
                    result.native_state = returned[binding["result_role"]]
            witnesses = self.context.accept(request.get("predicates", ()), result.native_state)
        if before != self.bundle.parameter_digest(budget=self.context.budget):
            raise OwnedFault("receiver_adaptation", "Native consumption changed receiving parameters")
        result.receipts.extend(self.context.receipts)
        result.receipts.append({"model": self.bundle.revision, "parameter_digest": before, "seed": request["seed"], "exact_witnesses": witnesses})
        # Exact predicates are not artistic/empirical acceptance. The independent
        # admission owner decides final acceptance and file publication.
        result.status = "exact_constraints_satisfied_candidate"
        return result

    def _flow(self, flow, request, context, extent, *, source=None, field=None):
        factor = flow.codec.factor
        shape = (1, self.spec.latent_channels, *(math.ceil(n / factor) for n in extent))
        encoded_source = flow.codec.encode(source) if source is not None else None
        if field is None and self.spec.profile in ("E01", "E02", "E04"):
            mask = self._context_mask
            if mask.shape[-1] != context.shape[1]:
                raise OwnedFault("semantic_incompatibility", "Native construction context mask lost an appended role")
            field = lambda state, time, native, source=None: flow(state, time, native, source=source, native_mask=mask)
        latent = integrate_field(field or flow, shape, context, steps=request["steps"], seed=request["seed"],
                                 device=self.device, budget=self.context.budget, source=encoded_source,
                                 initial=request.get("resume"), checkpoint=request.get("checkpoint"),retention=self._scratch)
        amount=math.prod(extent)*self.spec.input_channels*4
        self.context.budget.charge(reserve=amount)
        transferred=False
        try:
            decoded=flow.codec.decode(latent,extent)
            self._scratch.claim(decoded,credit=amount);transferred=True
            return decoded,latent
        finally:
            if not transferred:self.context.budget.release(amount)

    def _image(self, request, context):
        import numpy as np
        height, width = request["height"], request["width"]
        source_pixels = request.get("source_pixels")
        source = None
        if source_pixels is not None:
            source_pixels = np.asarray(source_pixels)
            exports.rgba_bytes(source_pixels)
            if source_pixels.shape[:2] != (height, width):
                raise OwnedFault("invalid_input", "Source image dimensions changed")
            source = torch.from_numpy(source_pixels.copy()).permute(2, 0, 1)[None].to(self.device).float() / 127.5 - 1
        decoded, latent = self._flow(self.model, request, context, (height, width), source=source)
        pixels = ((decoded[0].permute(1, 2, 0).clamp(-1, 1) + 1) * 127.5).round().to(torch.uint8).cpu().numpy()
        if source is not None:
            from .editing import editable_region
            mask,locality=editable_region(self.model,source,context,self._context_mask,policy=self.assets["edit_calibration"],
                budget=self.context.budget,retention=self._scratch,protected=request.get("protected_mask"))
            pixels[~mask] = source_pixels[~mask]
        state = {"pixels": pixels, "latent": latent, "regions": request.get("regions", {}),
                 "source_revision": request.get("source_revision"), "native_2d": True,
                 "generated_content": True, "protected_mask": None if source is None else ~mask,
                 "locality":None if source is None else locality}
        return ProductionResult(self.spec.profile, state)

    def _animation(self, request, context):
        import numpy as np
        if request.get("native_scene") is not None:
            from .motion import produce_spatial
            native = produce_spatial(self.model, self.tokenizer, request["native_scene"], context,
                assets=self.assets, request=request, budget=self.context.budget, native_mask=self._context_mask)
            native["gif_export_policy"] = request.get("gif_export_policy", self.assets.get("gif_export_policy"))
            return ProductionResult("E04", native)
        count, height, width = request["frames"], request["height"], request["width"]
        durations = [Fraction(x) for x in request["durations"]]
        if count <= 0 or len(durations) != count or any(x <= 0 for x in durations):
            raise OwnedFault("invalid_input", "Animation schedule is incomplete")
        source_pixels = request.get("source_pixels")
        source = None
        if source_pixels is not None:
            source_pixels = np.asarray(source_pixels)
            exports.rgba_bytes(source_pixels)
            source = torch.from_numpy(source_pixels.copy()).permute(2, 0, 1)[None, :, None].float().to(self.device) / 127.5 - 1
            source = source.expand(-1, -1, count, -1, -1)
        # Exact phase/overlap construction is a native Motion call, not a text prompt.
        if request.get("motion_contract"):
            motion = self.context.invoke(request["motion_contract"], request["motion_inputs"])
            fields = torch.as_tensor(motion[request["motion_context_role"]], device=self.device, dtype=context.dtype)
            context = torch.cat((context, fields[None] if fields.ndim == 2 else fields), 1)
            self._context_mask = torch.cat((self._context_mask, torch.ones((1, 1, 1, fields.shape[-2]), device=self.device, dtype=torch.bool)), -1)
        decoded, latent = self._flow(self.model, request, context, (count, height, width), source=source)
        frames = ((decoded[0].permute(1, 2, 3, 0).clamp(-1, 1) + 1) * 127.5).round().to(torch.uint8).cpu().numpy()
        if source_pixels is not None:
            from .editing import editable_region
            mask,locality=editable_region(self.model,source[:,:,0],context,self._context_mask,policy=self.assets["edit_calibration"],
                budget=self.context.budget,retention=self._scratch,protected=request.get("protected_mask"))
            frames[:, ~mask] = source_pixels[~mask]
        return ProductionResult("E04", {"frames": frames, "durations": durations, "latent": latent,
                                         "regions": request.get("regions", {}), "native_2d": True,
                                         "source_revision": request.get("source_revision"),
                                         "gif_export_policy": request.get("gif_export_policy", self.assets.get("gif_export_policy")),
                                         "locality":None if source_pixels is None else locality,
                                         "completion_status": "generated_not_observed"})

    def _sample_token(self, logits, request, generator, *, allowed=None):
        if allowed is not None:
            mask = torch.full_like(logits, -torch.inf)
            mask[list(allowed)] = logits[list(allowed)]
            logits = mask
        temperature = request.get("temperature", 1.0)
        if temperature == 0:
            return int(torch.argmax(logits))
        if not math.isfinite(temperature) or temperature < 0:
            raise OwnedFault("invalid_input", "Sampling temperature is invalid")
        probabilities = torch.softmax(logits / temperature, -1)
        if not torch.isfinite(probabilities).all() or probabilities.sum() <= 0:
            raise OwnedFault("invalid_distribution", "No admissible generated continuation")
        return int(torch.multinomial(probabilities, 1, generator=generator))

    def _sequence(self, sequence, tokens, context, request, *, grammar=None):
        generator = torch.Generator(device=self.device).manual_seed(request["seed"])
        limit = request["max_tokens"]
        working = list(tokens)
        base_context = context
        for step in range(limit):
            self.context.budget.charge(work=len(working) * sequence.spec.width * sequence.spec.depth)
            # Long native memory is queried at declared boundaries; never silently
            # truncate a canonical binding into a fixed learned summary.
            if request.get("memory_contract") and step % request.get("memory_interval", 256) == 0:
                memory = self.context.invoke(request["memory_contract"], {**request["memory_inputs"], request["memory_cursor_role"]: len(working)})
                selected = torch.as_tensor(memory[request["memory_result_role"]], device=self.device, dtype=context.dtype)
                context = torch.cat((base_context, selected[None] if selected.ndim == 2 else selected), 1)
            tensor = torch.tensor([working], device=self.device, dtype=torch.long)
            logits = sequence(tensor, context)[0, -1]
            allowed = grammar(working) if grammar else range(self.tokenizer.vocabulary)
            token = self._sample_token(logits, request, generator, allowed=allowed)
            working.append(token)
            if token == self.tokenizer.EOS:
                return working
        raise OwnedFault("resumable_pause", "Sequence token budget ended before a complete result", tokens=working)

    def _writing(self, request, context):
        from .discourse import NarrativeMemory, construct_plan, parse_back
        memory_record = request.get("native_memory", {"entities": {}, "assertions": {}, "events": {}})
        if request.get("memory_handle"):
            from .resources import handle_from_record
            handle = handle_from_record(request["memory_handle"], role="narrative-memory")
            selected = self.context.query(handle, {"operation": "get", "kind": "objects", "pointer": request["memory_pointer"]})
            if not selected.get("complete") or len(selected.get("records", ())) != 1:
                raise OwnedFault("unavailable_source", "Pinned narrative memory could not be selected")
            memory_record = selected["records"][0]["value"]
        memory = NarrativeMemory.from_record(memory_record)
        if "original_text" in request:
            from .document_revision import source_context
            context = source_context(self.model, self.tokenizer, request["original_text"], context, memory,
                assets=self.assets, request=request, budget=self.context.budget, retention=self._scratch)
        planning = construct_plan(self.model, self.tokenizer, context, memory,
                                  assets=self.assets, request=request, budget=self.context.budget, retention=self._scratch)
        context = planning["native_context"]
        self._scratch.claim(planning)
        revision = None
        if "original_text" in request:
            from .document_revision import revise_document
            revision = revise_document(self.model, self.tokenizer, request["original_text"], context, NarrativeMemory.from_record(planning["memory"]), planning,
                assets=self.assets, request=request, budget=self.context.budget, retention=self._scratch)
            text, generated = revision["text"], revision["tokens"]
            context = revision.pop("nativeContext")
        else:
            prefix = self.tokenizer.encode(request.get("prefix", ""), bos=True)
            generated = self._sequence(self.model, prefix, context, request)
            text = self.tokenizer.decode(generated)
        from .semantic import correct_document, rebase_spans
        semantic_guards = list(request.get("semantic_protected_spans", ()))
        if revision is not None:
            semantic_guards.extend(rebase_spans(request.get("protected_spans", ()), revision["correspondence"]))
        corrected = correct_document(self.model, self.tokenizer, text, planning["memory"], context,
            assets=self.assets, request={**request,"semantic_protected_spans":semantic_guards}, budget=self.context.budget, retention=self._scratch)
        text = corrected["text"]
        state = {"text": text, "tokens": generated, "document": request.get("document"),
                 "proposed_events": planning["plan"]["events"], "discourse": planning["plan"]["structure"],
                 "narrative_memory": planning["memory"], "causal_trace": planning["causal_trace"],
                 "plan_tokens": planning["plan_tokens"], "source_spans": request.get("source_spans", {}),
                 "revision": revision, "duplex_semantics": corrected}
        state["semantic_witnesses"] = parse_back(self.model, self.tokenizer, text, planning["plan"], context,
            policy=self.assets.get("semantic_calibration"), budget=self.context.budget)
        contradictions = [w for w in state["semantic_witnesses"] if w["status"] == "contradicted"]
        if contradictions:
            raise OwnedFault("unaccepted_candidate", "Realized text contradicts its owned native causal plan",
                             native_state=state, counterexamples=contradictions)
        # Factual/canonical entailment is checked by actual pinned native operators.
        if request.get("semantic_contract"):
            verified = self.context.invoke(request["semantic_contract"], {**request["semantic_inputs"], request["text_role"]: text})
            state.update(verified[request["semantic_result_role"]])
        return ProductionResult("E07", state)

    def _sound(self, request, context):
        from . import dsp, sound
        from .contracts import canonical
        request = dict(request)
        if request.get("nativeScore") is not None and "ticksPerBeat" not in request["nativeScore"]["score"]:
            request["score"] = request["nativeScore"]["score"]
        if "samples" not in request:
            samples = sound.clock(request["duration"]) * self.spec.sample_rate
            if samples.denominator != 1 or samples <= 0:
                raise OwnedFault("invalid_clock", "Sound duration is not on its exact native sample clock")
            request["samples"] = int(samples)
        if request.get("artist_contract"):
            result = self.context.invoke(request["artist_contract"], request["artist_inputs"])
            request["score"] = result[request["score_role"]]
        arrangement = sound.plan(self.model, self.tokenizer, context, assets=self.assets, request=request, budget=self.context.budget, native_mask=self._context_mask)
        request["samples"] = arrangement.get("samples", request["samples"])
        source = None
        if request.get("source_audio"):
            actual = request["source_audio"]
            samples = dsp.resample(actual["samples"], actual["sample_rate"], self.spec.sample_rate, self.context.budget)
            if samples.shape != (request["samples"], self.spec.input_channels):
                raise OwnedFault("semantic_incompatibility", "Source audio needs an explicit native duration/channel transformation")
            source = torch.as_tensor(samples.T[None], device=self.device, dtype=context.dtype)
        state = {"sample_rate": self.spec.sample_rate, "score": arrangement["score"], "nativeScore":request.get("nativeScore"),"score_tokens": arrangement["tokens"],
                 "causal_trace": arrangement["causal_trace"], "components": {}, "latents": {}, "processing": {}}
        processing=sound.processing_chains(request.get("nativeScore"),arrangement["score"],request.get("source_processing",request.get("processing",{})),sample_rate=self.spec.sample_rate)
        native_score=request.get("nativeScore")
        source_bindings={} if native_score is None else native_score["score"].get("arrangement",{}).get("sourceOperators",{})
        from .sound_voice import source_bindings as bind_voice_sources
        voice_provider=request.get("voiceProvider")
        if voice_provider is None:voice_provider=request.get("producer")
        source_bindings=bind_voice_sources(arrangement["score"],source_bindings,voice_provider)
        state["voiceProvider"]=voice_provider
        if not set(source_bindings)<={source["id"] for source in arrangement["score"]["sources"]}:
            raise OwnedFault("invalid_native_scope","Artist source operator does not bind an actual realized source role")
        state["native_sources"]={}
        for component in arrangement["score"]["sources"]:
            identity = component["id"]
            if identity in source_bindings:
                import numpy as np
                binding=source_bindings[identity]
                offers=[offer for offer in self.context.offers if offer.owner==binding["namespace"] and offer.revision==binding["revision"]
                    and offer.mechanism==binding["operation"] and binding["performanceRole"] in offer.input_roles and binding["signalRole"] in offer.output_roles]
                if len(offers)!=1:
                    raise OwnedFault("unavailable_binding","Artist source realization needs its actual pinned scoped native offer")
                performance={"score":native_score,"realization":arrangement["score"],"source":component,"sampleRate":self.spec.sample_rate,
                    "sampleCount":request["samples"],"seed":request["seed"],"receiverRevision":binding["revision"],
                    "voiceIdentity":binding.get("voiceIdentity"),"deterministic":binding.get("deterministic",False)}
                waveform=self.context.invoke_offer(offers[0],{binding["performanceRole"]:performance})[binding["signalRole"]]
                signal=waveform["signal"]
                if isinstance(signal,dict):
                    from .native_backend import tensor_values
                    signal=tensor_values(signal)
                signal=np.asarray(signal)
                if waveform["sampleRate"]!=self.spec.sample_rate or waveform["clock"]["sampleRate"]!=self.spec.sample_rate or waveform["clock"]["sampleCount"]!=request["samples"] or signal.ndim!=3 or signal.shape[0]!=1 or not 1<=signal.shape[1]<=8 or signal.shape[2]!=request["samples"] or not np.isfinite(signal).all():
                    raise OwnedFault("semantic_incompatibility","Actual Artist waveform is not on the bound complete sample clock")
                samples,latent=signal[0].T,None
                state["native_sources"][identity]={"binding":binding,"waveform":waveform}
                self._scratch.claim(state["native_sources"][identity])
            else:
                selected = {"score": arrangement["score"], "source": identity}
                tokens = self.tokenizer.encode(canonical(selected).decode(), bos=True, eos=True)
                score_tensor = torch.tensor([tokens], device=self.device, dtype=torch.long)
                def field(latent, time, native, *, source=None):
                    return self.model(latent, time, native, score_tensor, source=source, native_mask=self._context_mask)
                component_request = {**request, "seed": int(digest({"seed": request["seed"], "source": identity})[:16], 16)}
                decoded, latent = self._flow(self.model.audio, component_request, context, (request["samples"],), source=source, field=field)
                samples = decoded[0].transpose(0, 1).cpu().numpy()
            effects = []
            for effect in processing.get(identity, ()):
                if effect["operation"] == "gain":
                    gain=effect["gain"]
                    envelope=dsp.gain_curve(gain,len(samples),self.spec.sample_rate) if isinstance(gain,list) else float(gain)
                    samples=samples*(envelope[:,None] if hasattr(envelope,"shape") else envelope)
                    effects.append(effect)
                elif effect["operation"] == "biquad":
                    samples,memory=dsp.filter_coefficients(samples,effect["coefficients"],budget=self.context.budget,retention=self._scratch,state=effect.get("state"))
                    effects.append({**effect,"continuation":memory})
                elif effect["operation"] == "filter":
                    samples, memory = dsp.filter_biquad(samples, self.spec.sample_rate, effect["kind"], effect["frequency"],
                        quality=effect["quality"], gain_db=effect.get("gain_db", 0), state=effect.get("state"))
                    effects.append({**effect, "continuation": memory})
                elif effect["operation"] == "convolution":
                    from .resources import handle_from_record, audio_samples
                    handle = handle_from_record(effect["impulse"], role="acoustic-response")
                    admitted = next((h for h in self.context.handles if h.namespace == handle.namespace and h.revision == handle.revision and h.object_id == handle.object_id and h.lease == handle.lease and h.lease_epoch == handle.lease_epoch and h.generation == handle.generation), None)
                    if admitted is None:
                        raise OwnedFault("permission_denied", "Acoustic response is outside the actual pinned native context")
                    loaded = self.context.backend.resource(admitted, self.context.budget, maximum_bytes=request["resource_limits"]["bytes"])
                    actual = audio_samples(loaded["bytes"], maximum_samples=request["resource_limits"]["audio_samples"])
                    impulse = dsp.resample(actual["samples"], actual["sample_rate"], self.spec.sample_rate, self.context.budget)
                    samples = dsp.convolve(samples, impulse, self.context.budget)
                    if len(samples) > request["maximum_output_samples"]:
                        raise OwnedFault("resource_exhausted", "Complete acoustic response exceeds admitted output extent", samples=len(samples), maximum=request["maximum_output_samples"])
                    effects.append({**effect, "impulse_revision": handle.revision, "sha256": loaded["sha256"]})
                else:
                    raise OwnedFault("unsupported_audio_control", "Unknown native DSP operation")
            state["components"][identity], state["latents"][identity], state["processing"][identity] = samples, latent, effects
        mix = [{"stem": source["id"], "start": 0, "gain": source["gain"], "pan": source["pan"]} for source in arrangement["score"]["sources"]]
        output_samples = max(request["samples"], *(len(samples) for samples in state["components"].values()))
        graph=arrangement["score"].get("signalGraph")
        if graph is None:
            state["audio"] = dsp.mix_stems(state["components"], mix, self.spec.sample_rate, output_samples, self.context.budget)
            state["channelLayout"]=["FL","FR"]
        else:
            limits=request.get("structure_limits",self.assets.get("sound_structure_limits"))
            graph_nodes=max(limits.get("maximum_graph_nodes",limits["maximum_events"]),limits["maximum_sources"])
            graph_edges=limits.get("maximum_graph_edges",limits["maximum_events"]+limits["maximum_sources"])
            state["audio"],state["signalGraphReceipt"]=dsp.signal_graph(
                [{"id":source["id"],"signal":state["components"][source["id"]],"gain":source["gain"]} for source in arrangement["score"]["sources"]],
                graph,sample_rate=self.spec.sample_rate,minimum_samples=output_samples,maximum_samples=request["maximum_output_samples"],
                maximum_nodes=graph_nodes,maximum_edges=graph_edges,budget=self.context.budget,retention=self._scratch)
            state["signalGraph"]=graph;state["channelLayout"]=graph["channelLayout"]
        state["arrangement"] = mix
        peak, measurement = dsp.true_peak(state["audio"], self.spec.sample_rate, self.context.budget)
        maximum_peak = peak
        stem_measurements = {}
        for identity, samples in state["components"].items():
            stem_peak, stem_measurement = dsp.true_peak(samples, self.spec.sample_rate, self.context.budget)
            maximum_peak = max(maximum_peak, stem_peak)
            stem_measurements[identity] = {**stem_measurement, "peak": stem_peak}
        ceiling = request.get("ceiling", 1.0)
        if not 0 < ceiling <= 1:
            raise OwnedFault("invalid_audio_control", "Requested audio ceiling lies outside its native domain")
        gain = min(1.0, ceiling / max(maximum_peak, 1e-30))
        state["audio"] *= gain
        state["master_gain"] = gain
        state["true_peak"] = {**measurement, "before": peak, "after": peak * gain, "stemMeasurements": stem_measurements,
                              "maximumRetainedStemOrMixPeak": maximum_peak}
        if request.get("mix_contract"):
            mixed = self.context.invoke(request["mix_contract"], {**request["mix_inputs"], request["stems_role"]: state["components"]})
            state["audio"] = mixed[request["audio_role"]]
        return ProductionResult("E05", state)

    def _voice(self, request, context):
        from .phonology import text_performance, forced_alignment, plan_singing, inventory_record
        from .vocal import performance_record, realize
        request = dict(request)
        source = None
        source_transcription = None
        samples = None
        if request.get("source_audio"):
            from .dsp import resample
            audio = request["source_audio"]
            samples = resample(audio["samples"], audio["sample_rate"], self.spec.sample_rate, self.context.budget)
            if samples.shape[1] == 1 and self.spec.input_channels > 1:
                samples = np.repeat(samples, self.spec.input_channels, axis=1)
            if samples.shape[1] != self.spec.input_channels:
                raise OwnedFault("semantic_incompatibility", "Source Voice channels require an explicit native channel map")
            source = torch.as_tensor(samples.T[None], device=self.device, dtype=context.dtype)
            if request.get("transcript") is None and "phone_tokens" not in request:
                from .speech import transcribe
                source_transcription = transcribe(self.model, self.tokenizer, source,
                    assets=self.assets, request=request, budget=self.context.budget)
                request["text"] = source_transcription["text"]
                if not request["text"]:
                    raise OwnedFault("clarification_required", "The source interpretation contains no transcribed vocal content", evidence=source_transcription)
                context = self._context(request)
            elif request.get("transcript") is not None:
                request["text"] = request["transcript"]
        if "phone_tokens" in request:
            # Typed machine invocation may already supply an independently bound
            # pronunciation. Human text uses the actual owned frontend below.
            phones = torch.tensor([request["phone_tokens"]], device=self.device, dtype=torch.long)
            pronunciation = request.get("pronunciation")
            if not pronunciation or [unit["phone"] for unit in pronunciation["units"]] != request["phone_tokens"]:
                raise OwnedFault("unresolved_pronunciation", "Machine Voice input requires an actual matching phonological interpretation")
            inventory = inventory_record(self.assets["phone_inventory"], self.spec.vocabulary)
            pronunciation = {**pronunciation, "inventory": {str(unit["phone"]): inventory[unit["phone"]] for unit in pronunciation["units"]}}
        else:
            phones, pronunciation, context = text_performance(self.model, self.tokenizer, request["text"], context,
                assets=self.assets, request=request, budget=self.context.budget)
        hop = self.assets.get("acoustic_hop_samples")
        if type(hop) is not int or hop <= 0:
            raise OwnedFault("unacquired", "Owned voice duration unit is not materialized")
        planned = plan_singing(self.model, self.tokenizer, request["text"], pronunciation, context,
            assets=self.assets, request=request, budget=self.context.budget)
        timeline = planned.get("timeline")
        note_hz = note_frames = None
        if timeline is not None:
            segments = timeline["segments"]
            phones = torch.tensor([[segment["phone"] for segment in segments]], device=self.device, dtype=torch.long)
            note_hz = torch.tensor([[segment["frequency_hz"] for segment in segments]], device=self.device, dtype=context.dtype)
            note_frames = torch.tensor([[(segment["end_sample"] - segment["start_sample"]) / hop for segment in segments]], device=self.device, dtype=context.dtype)
            request["samples"] = timeline["samples"]
        performance = self.model.performance(phones, context, note_hz=note_hz, note_frames=note_frames)
        if timeline is not None:
            performance["start"] = torch.tensor([[segment["start_sample"] / hop for segment in segments]], device=self.device, dtype=context.dtype)
            performance["end"] = torch.tensor([[segment["end_sample"] / hop for segment in segments]], device=self.device, dtype=context.dtype)
        if "samples" not in request:
            request["samples"] = max(1, round(float(performance["duration"].sum()) * hop))
        alignment = None
        if source is not None:
            alignment = forced_alignment(self.model.alignment(source)[0], phones[0].tolist(), sample_count=len(samples),
                sample_rate=self.spec.sample_rate, budget=self.context.budget)
            if request.get("preserve_timing", True):
                if timeline is not None and any((a["start_sample"], a["end_sample"]) != (s["start_sample"], s["end_sample"])
                        for a, s in zip(alignment["units"], timeline["segments"])):
                    raise OwnedFault("constraint_conflict", "Frozen source articulation timing and the explicit sung score disagree", alignment=alignment, score=planned["score"])
                request["samples"] = len(samples)
                performance["duration"] = torch.tensor([[(unit["end_sample"] - unit["start_sample"]) / hop
                    for unit in alignment["units"]]], device=self.device, dtype=context.dtype)
                performance["start"] = torch.tensor([[unit["start_sample"] / hop for unit in alignment["units"]]], device=self.device, dtype=context.dtype)
                performance["end"] = torch.tensor([[unit["end_sample"] / hop for unit in alignment["units"]]], device=self.device, dtype=context.dtype)
        typed_performance = performance_record(pronunciation, performance, sample_rate=self.spec.sample_rate,
            sample_count=request["samples"], hop=hop, registers=self.assets["voice_registers"], timeline=timeline, mode=planned["mode"])
        if request.get("identity_contract"):
            result = self.context.invoke(request["identity_contract"], {**request.get("identity_inputs", {}), request.get("performance_role", "performance"): typed_performance})
            vocal = realize(result[request.get("identity_role", "vocalState")], self.context, seed=request["seed"],
                maximum_bytes=request["resource_limits"]["bytes"], maximum_samples=request["maximum_samples"], solve_tolerance=request["waveguide_solve_tolerance"])
            if vocal["sample_rate"] != self.spec.sample_rate or len(vocal["samples"]) != request["samples"]:
                raise OwnedFault("semantic_incompatibility", "Character voice changed the frozen performance clock")
            return ProductionResult("E06", {"audio": vocal["samples"], "sample_rate": vocal["sample_rate"],
                "performance": typed_performance, "vocal_realization": vocal, "pronunciation": pronunciation,
                "source_alignment": alignment, "source_transcription": source_transcription,
                "score": planned["score"], "attributed_identity": vocal["identity"]})
        else:
            contour = None
            if timeline is not None and any(note.get("pitch_control") for note in timeline["notes"]):
                from .phonology import contour_control_rows
                contour = contour_control_rows(timeline, typed_performance["pitch"],
                    maximum_controls=self.assets.get("voice_contour_capacity", request["maximum_units"]), budget=self.context.budget)
                index = torch.tensor([row["phoneRow"] for row in contour],device=phones.device,dtype=torch.long)
                phones = phones.index_select(1,index)
                performance = {key:value.index_select(1,index) for key,value in performance.items()}
                def values(name, scale=1):
                    return torch.tensor([[row[name]/scale for row in contour]],device=self.device,dtype=context.dtype)
                performance.update(start=values("startSample",hop),end=values("endSample",hop),hz=values("valueHz"))
                performance["duration"] = performance["end"]-performance["start"]
            # Unclipped identity is the actual acquired E06 native performance;
            # no external named-speaker assertion is made.
            identity = performance["acoustic"]
        if identity.shape != performance["acoustic"].shape:
            raise OwnedFault("semantic_incompatibility", "Character voice returned incompatible native acoustic controls")
        def field(state, time, native, *, source=None):
            return self.model(state, time, native, phones, identity, source=source, performance=performance)
        decoded, latent = self._flow(self.model.waveform, request, context, (request["samples"],), source=source, field=field)
        samples = decoded[0].transpose(0, 1).cpu().numpy()
        if abs(samples).max(initial=0) > request.get("ceiling", 1):
            raise OwnedFault("unaccepted_candidate", "Voice sample ceiling exceeded")
        return ProductionResult("E06", {"audio": samples, "sample_rate": self.spec.sample_rate,
                                         "performance": typed_performance, "acoustic_performance": performance, "latent": latent,
                                         "contour_conditioning": contour,
                                         "pronunciation": pronunciation, "source_alignment": alignment, "source_transcription": source_transcription,
                                         "score": planned["score"],
                                         "attributed_identity": request.get("identity_revision")})

    def _geometry(self, request, context):
        import numpy as np
        from .geometry import construct_mesh
        from . import spatial
        references=request.get("reference_images")
        if references is None and request.get("source_pixels") is not None:
            references=[request["source_pixels"]]
        reference_state=None
        actual_reference_views=[]
        if request.get("source_mesh") is not None:
            from .native_backend import native_value
            from .construction import direct_context
            source=request["source_mesh"]
            actual={key:source[key] for key in ("document","primitives","materials","nodes","skins","animations")}
            native=native_value(actual,budget=self.context.budget)
            fields,mask,retained=direct_context(self.model,self.tokenizer,native,request.get("construction_profile",self.assets["construction_profile"]),
                device=self.device,budget=self.context.budget)
            context=torch.cat((context,fields),1);self._context_mask=torch.cat((self._context_mask,mask),-1)
            reference_state={"source_geometry":source,"conditioning":retained,"original_source_preserved":True}
        if references is not None:
            extent=request["reference_extent"]
            views=[]
            for index,image in enumerate(references):
                original=np.asarray(image)
                exports.rgba_bytes(original)
                reservation=int(original.size)*8+math.prod(extent)*self.spec.input_channels*128+8192
                self.context.budget.charge(work=int(original.size)*8+math.prod(extent)*self.spec.input_channels*64,reserve=reservation)
                transferred=False
                try:
                    pixels=torch.as_tensor(original.copy(),device=self.device,dtype=context.dtype).permute(2,0,1)[None]/127.5-1
                    if pixels.shape[1]!=self.spec.input_channels:
                        if pixels.shape[1]==4 and self.spec.input_channels==3:
                            pixels=pixels[:,:3]
                        else:
                            raise OwnedFault("incompatible_observation","Reference channels differ from the actual learned image encoder")
                    pixels=F.interpolate(pixels,size=tuple(extent),mode="bilinear",align_corners=False,antialias=True)
                    from hashlib import sha256
                    handles=request.get("reference_handles")
                    if handles is not None and len(handles)!=len(references):
                        raise OwnedFault("invalid_native_scope","Every supplied source handle must identify one actual reference image")
                    handle=handles[index] if handles is not None else None;source_digest=sha256(original.tobytes()).hexdigest()
                    observed={"handle":handle if handle is not None else {"decodedPixelsSha256":source_digest},
                        "sha256":source_digest,"native":{"width":original.shape[1],"height":original.shape[0],
                        "sourceDigestDomain":"actual-decoded-pixels","originalResourcePreserved":handle is not None}}
                    actual={"pixels":{"shape":list(pixels.shape),"values":pixels.detach().float().cpu().reshape(-1).tolist()},"reference":observed}
                    self._scratch.claim((pixels,actual),credit=reservation);transferred=True
                    views.append(pixels[0]);actual_reference_views.append(actual)
                finally:
                    if not transferred:self.context.budget.release(reservation)
            if not views:
                raise OwnedFault("unavailable_observation","Reference reconstruction has no actual images")
            h,w=extent;incoming=self.spec.input_channels;activation=0;work=0
            for width in self.spec.codec_widths:
                h,w=(h+1)//2,(w+1)//2
                activation+=h*w*width*24;work+=h*w*(incoming*width*9+width*width*18+width*32);incoming=width
            activation+=h*w*self.spec.context_width*16;work+=h*w*incoming*self.spec.context_width
            reservation=len(views)*(activation+math.prod(extent)*self.spec.input_channels*8)+context.numel()*8+8192
            self.context.budget.charge(work=work*len(views),reserve=reservation);transferred=False
            try:
                existing=context.shape[1]
                context,self._context_mask=self.model.observation_context(torch.stack(views)[None],context,self._context_mask)
                reference_features=context[:,existing:];reference_mask=self._context_mask[:,:,:,existing:]
                self._scratch.claim((context,self._context_mask,reference_features,reference_mask,actual_reference_views,views),credit=reservation);transferred=True
            finally:
                if not transferred:self.context.budget.release(reservation)
            reference_state={**(reference_state or {}),"images":references,"conditioning_extent":extent,"calibration":request.get("reference_cameras"),
                "interpretation":"image-derived-reconstruction","unobserved_geometry":"requires-owned-inference-and-uncertainty"}
        if request.get("depth_views"):
            volume = spatial.fuse_depth(request["depth_views"], **request["volume"], budget=self.context.budget)
            component = spatial.extract_surface(volume, budget=self.context.budget)
            state = {"components": [component], "materials": [], "joints": [], "reconstruction": volume,
                     "epistemic": "derived-reconstruction", "source_revision": request.get("source_revision")}
        else:
            state = construct_mesh(self.model, context, request, self.context.budget,native_mask=self._context_mask)
        if not actual_reference_views and request.get("surfaceFit",request.get("surface_fit")) is not None:
            raise OwnedFault("unavailable_observation","Explicit image surface fitting requires its actual source observations")
        if actual_reference_views:
            from .construction import direct_context
            from .geometry_reference import infer as acquire_reference,fit_surface
            from .geometry_reference_native import reference_policy
            policy=reference_policy(self.assets["reference_acquisition"])
            tokens=self.tokenizer.encode(request.get("brief",""),bos=True,eos=True)
            intent=self.model.intent(torch.tensor([tokens],device=self.device,dtype=torch.long))
            asset_context,asset_mask,asset_authority=direct_context(self.model,self.tokenizer,{"nativeConstruction":state,"sourcePins":[row["reference"]["handle"] for row in actual_reference_views]},
                request.get("construction_profile",self.assets["construction_profile"]),device=self.device,budget=self.context.budget)
            reference_context=torch.cat((intent,asset_context,reference_features),1)
            acquisition_mask=torch.cat((torch.ones((1,1,1,intent.shape[1]),device=self.device,dtype=torch.bool),asset_mask,reference_mask),-1)
            self._scratch.claim((state,intent,asset_context,asset_mask,reference_context,acquisition_mask))
            acquisition=acquire_reference(self.model,self.tokenizer,state,actual_reference_views,reference_context,acquisition_mask,self.assets,request,self.context.budget)
            self._scratch.claim(acquisition)
            explicit=request.get("surfaceFit",request.get("surface_fit"))
            fit={"state":acquisition["state"]}
            if explicit is not None or acquisition["state"]=="ready-for-independent-surface-fit":
                fit=fit_surface(state,acquisition["cameras"],[row["reference"] for row in actual_reference_views],
                    explicit if explicit is not None else {**policy["surface"],"observations":acquisition["observations"]},self.context.budget)
                if explicit is not None and fit["state"]!="fitted":raise OwnedFault("unaccepted_candidate","Explicit source fitting did not satisfy its independent observations",fit=fit)
                if fit["state"]=="fitted":state=fit["asset"]
            reference_state={**(reference_state or {}),"acquisition":acquisition,"surfaceFit":{key:value for key,value in fit.items() if key!="asset"},
                "constructedAssetContext":asset_authority,"independentGeometryVerification":"pending"}
            state["reconstructionStatus"]=fit["state"]
        state["reference_observations"]=reference_state
        for index, component in enumerate(state["components"]):
            actual = spatial.topology(component, area_tolerance=request.get("area_tolerance", 1e-12), require_manifold=request.get("require_manifold", False))
            component["geometric_normals"] = actual["normals"].tolist()
            if request.get("uv_atlas"):
                state["components"][index] = spatial.atlas(component, **request["uv_atlas"], budget=self.context.budget)
        if request.get("texture"):
            texture = request["texture"]
            for index, material in enumerate(state["materials"]):
                parameters = [*material["base_color"], material["metallic"], material["roughness"], *material["native_controls"]]
                material_context = self.model.material_context(torch.tensor([[parameters]], device=self.device, dtype=context.dtype))
                appearance = torch.cat((context, material_context), 1)
                options = {**request, **texture, "seed": int(digest({"seed": request["seed"], "material": material["id"]})[:16], 16)}
                decoded, latent = self._flow(self.model.surface_texture, options, appearance, (texture["height"], texture["width"]))
                material["texture_rgba"] = ((decoded[0].permute(1,2,0).clamp(-1,1)+1)*127.5).round().to(torch.uint8).cpu().numpy()
                material["texture_construction"] = {"latent": latent, "seed": options["seed"], "material": index}
        return ProductionResult("E03", state)

    def _identification(self, request, context):
        from .identification import identify
        import numpy as np
        from PIL import Image
        if self.device.type!="cpu" or next(self.model.parameters()).dtype!=torch.float32:
            raise OwnedFault("unsupported_numeric_policy","Deterministic owned Identification requires its declared CPU float32 reference profile")
        raw=request["pixels"]
        extent=request.get("perception_extent",self.assets.get("perception_extent"))
        if not isinstance(raw,np.ndarray) or raw.dtype!=np.uint8 or raw.ndim!=3 or raw.shape[2]!=4 or extent is None or len(extent)!=2 or any(type(n) is not int or n<=0 for n in extent):
            raise OwnedFault("invalid_native_value","Identification needs actual RGBA8 source pixels and an explicit acquired conditioning extent")
        if raw.shape[0]*raw.shape[1]>self.assets["measurement_policy"]["maximum_pixels"]:
            raise OwnedFault("resource_exhausted","Full source pixels exceed the actual admitted measurement profile")
        budget=self.context.budget
        h,w=extent;incoming=self.spec.input_channels;activation=0;work=0;levels=[]
        for width in self.spec.codec_widths:
            h,w=(h+1)//2,(w+1)//2
            activation+=h*w*(width*16+self.spec.width*4)
            work+=h*w*(incoming*width*9+width*width*18+width*self.spec.width)
            levels.append(h*w);incoming=width
        q=self.spec.instances;d=self.spec.width
        for index in range(self.spec.depth):
            count=levels[index%len(levels)]+context.shape[1]
            activation+=q*d*16+self.spec.heads*q*(q+count)*4+count*d*8
            work+=q*d*d*24+q*(q+count)*d*4+levels[0]*q*d
        reservation=(raw.size*4+math.prod(extent)*(self.spec.input_channels*32)+activation)*4
        budget.charge(work=work,reserve=reservation)
        transferred=False
        try:
            pixels=torch.from_numpy(raw).permute(2,0,1)[None].float().div(127.5).sub(1)
            selected=Image.fromarray(raw,"RGBA").resize((extent[1],extent[0]),Image.Resampling.LANCZOS)
            conditioned=torch.from_numpy(np.asarray(selected).copy()).permute(2,0,1)[None,:self.spec.input_channels].float().div(127.5).sub(1)
            observed=self.model(conditioned,context)
            self._scratch.claim((pixels,conditioned,observed),credit=reservation)
            transferred=True
        finally:
            if not transferred:budget.release(reservation)
        state = identify(self.model, self.tokenizer, observed, context, context=self.context,
                         request=request, assets=self.assets,source_pixels=pixels,retention=self._scratch,native_mask=self._context_mask)
        state["conditioning"]={"extent":list(extent),"channels":self.spec.input_channels,"filter":"lanczos3",
            "pixelAuthority":"original decoded source retained independently","canonicalRepresentationReplaced":False}
        return ProductionResult("E08", state)

    def _creator(self, request, context):
        from .creator import Creator
        creator = Creator(self.bundle, self.context, request["providers"], request["materializer"], request["independent_verifier"])
        return ProductionResult("E09", creator.construct(request["work_item"]))

    def export(self, result, destination, format):
        state = result.native_state
        if result.profile in ("E01", "E02"):
            receipt = exports.image(destination, state["pixels"], format=format)
        elif result.profile == "E03":
            receipt = exports.glb(destination, state)
        elif result.profile == "E04":
            if format == "glb" and "scene" in state:
                receipt = exports.glb(destination, state["scene"])
            elif format == "gif":
                receipt = exports.gif(destination, state["frames"], state["durations"],
                    policy=state.get("gif_export_policy"), budget=self.context.budget)
            elif format in ("mp4", "webm", "mov"):
                codec, pixels = {"mp4": ("libx264", "yuv420p"), "webm": ("libvpx", "yuv420p"), "mov": ("png", "rgba")}[format]
                receipt = exports.video(destination, state["frames"], state["durations"], codec=codec, pixel_format=pixels, container_format=format)
            else:
                receipt = {"apng": exports.apng, "ugoira": exports.ugoira}[format](destination, state["frames"], state["durations"])
        elif result.profile in ("E05", "E06"):
            receipt = exports.audio(destination, state["audio"], state["sample_rate"], format=format)
        elif result.profile == "E07":
            receipt = exports.text_document(destination, state["text"].split("\n\n"), format=format)
        else:
            raise OwnedFault("semantic_incompatibility", "Identification and Creator use native structured/file publication")
        result.outputs.append(receipt)
        return receipt
