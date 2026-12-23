"""Governed optimization for owned media, sequence, geometry and perception models.

This module contains future acquisition execution. Import does not run it.
Independent evaluation and accepted revision publication are outside the trainer.
"""
from __future__ import annotations

from dataclasses import dataclass, asdict, field
from pathlib import Path
import math
import torch
from torch.nn import functional as F

from .contracts import OwnedFault, digest
from .flow_objective import flow_training_coordinates
from .bundle import save_candidate, read_record, hashlib_file


@dataclass(frozen=True)
class TrainingPlan:
    objective: str
    steps: int
    seed: int
    learning_rate: float
    weight_decay: float = 0.01
    warmup_steps: int = 1000
    accumulation: int = 1
    gradient_clip: float = 1.0
    checkpoint_every: int = 1000
    dtype: str = "float32"
    device: str = "cpu"
    codec_weight: float = 0.1
    temporal_weight: float = 0.1
    locality_weight: float = 1.0
    max_sample_bytes: int = 1 << 30
    sequence_root: str = ""
    media_root: str = ""
    requires_native_construction: bool = False
    owned_assets: dict = field(default_factory=dict)
    observation_modality: str = ""
    audio_prefix_samples: int = 0

    def __post_init__(self):
        if self.objective not in ("codec", "flow", "sequence", "geometry", "perception", "edit-localization", "voice-performance", "voice-alignment", "speech-transcription", "writing-entailment", "creator"):
            raise OwnedFault("invalid_training_plan", "Unknown objective")
        if min(self.steps, self.accumulation, self.checkpoint_every, self.max_sample_bytes) <= 0:
            raise OwnedFault("invalid_training_plan", "Invalid training bounds")
        if not math.isfinite(self.learning_rate) or self.learning_rate <= 0 or self.gradient_clip <= 0:
            raise OwnedFault("invalid_training_plan", "Invalid optimization policy")
        if self.dtype not in ("float32", "bfloat16"):
            raise OwnedFault("invalid_training_plan", "Unsupported acquisition dtype")
        if self.sequence_root not in ("", "structure", "long_form", "program", "observation", "frontend", "planner", "revision", "semantic_parser", "entailment", "linguistic", "knowledge", "native_structure", "reference_observation", "analytic_drawing", "voice_score", "singing_alignment", "identity_structure", "spatial_plan", "spatial_scene", "artwork_plan", "transcription", "radiance_scene", "radiance_inverse"):
            raise OwnedFault("invalid_training_plan", "Sequence acquisition target is not an owned native component")
        if self.media_root not in ("", "audio", "waveform", "surface_texture"):
            raise OwnedFault("invalid_training_plan", "Media acquisition target is not an owned component")
        if self.observation_modality not in ("", "image", "audio", "video", "geometry", "text") or self.observation_modality and self.sequence_root != "observation":
            raise OwnedFault("invalid_training_plan", "Actual source observation acquisition must select its owned modality/sequence path")
        if type(self.audio_prefix_samples) is not int or self.audio_prefix_samples<0 or self.audio_prefix_samples and (self.objective!="flow" or self.media_root!="audio" or self.audio_prefix_samples<2):
            raise OwnedFault("invalid_training_plan","Acoustic continuation acquisition needs an actual positive prior-audio prefix and the owned audio field")


def spectral_loss(actual, expected):
    """Independent multiresolution waveform objective over declared sample state."""
    loss = actual.new_zeros(())
    for size in (256, 1024, 4096):
        if actual.shape[-1] < size:
            continue
        window = torch.hann_window(size, device=actual.device)
        x = torch.stft(actual.flatten(0, -2).float(), size, size // 4, window=window, return_complex=True)
        y = torch.stft(expected.flatten(0, -2).float(), size, size // 4, window=window, return_complex=True)
        loss = loss + F.l1_loss(torch.log1p(x.abs()), torch.log1p(y.abs()))
        loss = loss + (x.abs() - y.abs()).norm() / y.abs().norm().clamp_min(1e-8)
    return loss


def reconstruction_loss(actual, target, dimensions):
    loss = F.l1_loss(actual, target)
    if dimensions == 1:
        return loss + spectral_loss(actual, target)
    for axis in range(2, actual.ndim):
        if actual.shape[axis] > 1:
            loss = loss + F.l1_loss(actual.diff(dim=axis), target.diff(dim=axis))
    return loss


def _visual_flow_protection(sample, media):
    """Admit aligned protected evidence for the learned E01/E02 edit endpoint."""
    original = sample.get("source")
    if original is None:
        original = media
    mask = sample["protected"]
    if (not isinstance(original, torch.Tensor) or not isinstance(mask, torch.Tensor)
            or original.shape != media.shape or original.device != media.device
            or mask.shape not in (media.shape, media[:, :1].shape) or mask.device != media.device
            or not torch.isfinite(mask).all() or ((mask < 0) | (mask > 1)).any()):
        raise OwnedFault("invalid_target", "Visual locality needs an aligned source and finite protected weights in [0,1]")
    protected = mask.expand_as(media) > 0
    coverage = mask.float().expand_as(media)
    if not (coverage > 0).any():
        raise OwnedFault("invalid_target", "Declared visual protection must cover actual aligned samples")
    if original is not media and torch.any(protected & (original != media)):
        raise OwnedFault("invalid_target", "A visual edit target changes protected original samples")
    return original.detach(), coverage


def hungarian(cost):
    """Exact rectangular minimum-cost assignment, without a learned evaluator."""
    n = len(cost)
    m = len(cost[0]) if n else 0
    if n > m:
        raise OwnedFault("invalid_target", "More labeled instances than model queries")
    u, v, p, way = [0.0] * (n + 1), [0.0] * (m + 1), [0] * (m + 1), [0] * (m + 1)
    for i in range(1, n + 1):
        p[0], j0 = i, 0
        minimum, used = [math.inf] * (m + 1), [False] * (m + 1)
        while True:
            used[j0] = True
            i0, delta, j1 = p[j0], math.inf, 0
            for j in range(1, m + 1):
                if not used[j]:
                    current = cost[i0 - 1][j - 1] - u[i0] - v[j]
                    if current < minimum[j]:
                        minimum[j], way[j] = current, j0
                    if minimum[j] < delta:
                        delta, j1 = minimum[j], j
            for j in range(m + 1):
                if used[j]:
                    u[p[j]] += delta
                    v[j] -= delta
                else:
                    minimum[j] -= delta
            j0 = j1
            if p[j0] == 0:
                break
        while True:
            j1 = way[j0]
            p[j0] = p[j1]
            j0 = j1
            if j0 == 0:
                break
    return [(p[j] - 1, j - 1) for j in range(1, m + 1) if p[j]]


def perception_loss(result, sample):
    masks, classes = sample["masks"], sample["classes"].long()
    logits = result["mask_logits"]
    masks = F.interpolate(masks.float(), size=logits.shape[-2:], mode="nearest")
    total = logits.new_zeros(())
    for batch in range(logits.shape[0]):
        visible = classes[batch] >= 0
        target_classes, target_masks = classes[batch][visible], masks[batch][visible]
        predicted = logits[batch].sigmoid().flatten(1)
        target = target_masks.flatten(1)
        dice = 1 - (2 * target @ predicted.T + 1) / (target.sum(-1, keepdim=True) + predicted.sum(-1)[None] + 1)
        class_cost = -result["class_logits"][batch].log_softmax(-1)[:, target_classes].T
        assignments = hungarian((dice + class_cost).detach().cpu().tolist())
        labels = torch.full((logits.shape[1],), result["class_logits"].shape[-1] - 1, device=logits.device, dtype=torch.long)
        for observed, query in assignments:
            labels[query] = target_classes[observed]
            total = total + F.binary_cross_entropy_with_logits(logits[batch, query], target_masks[observed]) + dice[observed, query]
            if "boxes" in sample:
                truth = sample["boxes"][batch][visible][observed]
                variance = result["variance"][batch, query].clamp_min(1e-6)
                total = total + (((result["boxes"][batch, query] - truth).square() / variance) + variance.log()).mean()
            coordinates=sample["landmarks"][batch][visible][observed]
            visibility=sample["landmark_visibility"][batch][visible][observed]
            predicted_landmarks=result["landmarks"][batch,query]
            if coordinates.shape!=predicted_landmarks[:,:2].shape or visibility.shape!=predicted_landmarks[:,2].shape or ((visibility<-1)|(visibility>1)).any():
                raise OwnedFault("invalid_target","Actual landmark/visibility supervision differs from the owned head")
            known_visibility=visibility>=0
            measured=visibility>0
            if known_visibility.any():
                total=total+F.binary_cross_entropy_with_logits(predicted_landmarks[:,2][known_visibility],visibility[known_visibility].to(predicted_landmarks.dtype))
            if measured.any():
                actual=coordinates[measured]
                if not torch.isfinite(actual).all() or ((actual<0)|(actual>1)).any():
                    raise OwnedFault("invalid_target","Observed landmark targets must retain actual normalized source coordinates")
                total=total+F.smooth_l1_loss(predicted_landmarks[:,:2][measured],actual)
            if sample["knownness_valid"][batch][visible][observed]:
                truth=sample["knownness"][batch][visible][observed]
                if not 0<=truth<=1:
                    raise OwnedFault("invalid_target","Known/unknown labels must be independently acquired probabilities")
                total=total+F.binary_cross_entropy_with_logits(result["knownness"][batch,query],truth.to(logits.dtype))
        total = total + F.cross_entropy(result["class_logits"][batch], labels)
        # Relative depth retains its gauge: no metric scale is inferred from a
        # rendered image. Only independently supported depth samples train it.
        depth=F.interpolate(sample["inverse_depth"].float(),size=logits.shape[-2:],mode="nearest")[batch]
        depth_valid=F.interpolate(sample["depth_valid"].float(),size=logits.shape[-2:],mode="nearest")[batch]>0
        predicted_depth=result["relative_inverse_depth"][batch]
        if depth.shape!=predicted_depth.shape or depth_valid.shape!=depth.shape or not torch.isfinite(depth[depth_valid]).all() or (depth[depth_valid]<=0).any():
            raise OwnedFault("invalid_target","Actual supported relative-depth targets differ")
        if depth_valid.any():
            error=predicted_depth[depth_valid].clamp_min(1e-12).log()-depth[depth_valid].log()
            error=error-error.mean()
            variance=result["depth_variance"][batch][depth_valid].clamp_min(1e-6)
            total=total+(error.square()/variance+variance.log()).mean()
    return total / logits.shape[0]


def loss_for(model, sample, plan, generator):
    if plan.objective == "codec":
        flow = getattr(model, plan.media_root) if plan.media_root else getattr(model, "audio", getattr(model, "waveform", model))
        media = sample["media"]
        return reconstruction_loss(flow.codec(media), media, flow.dimensions)
    if plan.objective == "speech-transcription":
        acoustic, acoustic_mask = model.speech_context(sample["media"], sample["sample_lengths"])
        logits = model.transcription(sample["tokens"].long(), acoustic, native_mask=acoustic_mask)
        return F.cross_entropy(logits.flatten(0, 1), sample["targets"].long().flatten(), ignore_index=-100)
    native = sample.get("native")
    native_mask = None
    if "brief_tokens" in sample:
        encoded = model.intent(sample["brief_tokens"].long())
        valid = sample["brief_tokens"] != 0
        if native is not None:
            valid = torch.cat((valid, torch.ones(native.shape[:2], dtype=torch.bool, device=native.device)), 1)
        native_mask = valid[:, None, None, :]
        native = encoded if native is None else torch.cat((encoded, native), 1)
    if native is None:
        raise OwnedFault("invalid_target", "Training requires owned intent or native context")
    perception_native=native
    construction_names = ("construction_labels", "construction_fields", "construction_adjacency", "construction_valid")
    supplied = [name in sample for name in construction_names]
    if any(supplied) or plan.requires_native_construction:
        if not all(supplied) or not hasattr(model, "construction"):
            raise OwnedFault("invalid_target", "Direct native acquisition requires actual typed fields, structural edges and owned adapter")
        construction = model.construction(sample["construction_labels"].long(), sample["construction_fields"],
            sample["construction_adjacency"], sample["construction_valid"])
        live = sample["construction_valid"].bool()
        if "construction_present" in sample:
            present = sample["construction_present"].reshape(-1, 1).bool()
            construction = construction * present[..., None]
            live = live & present
        if native_mask is None:
            native_mask = torch.ones((native.shape[0], 1, 1, native.shape[1]), device=native.device, dtype=torch.bool)
        native_mask = torch.cat((native_mask, live[:, None, None, :]), -1)
        native = torch.cat((native, construction), 1)
    if "plan_tokens" in sample:
        plan_tokens = sample["plan_tokens"].long()
        plan_state = model.planner.state_projection(model.planner.hidden(plan_tokens, native))
        if native_mask is None:
            native_mask = torch.ones((native.shape[0], 1, 1, native.shape[1]), device=native.device, dtype=torch.bool)
        native_mask = torch.cat((native_mask, (plan_tokens != 0)[:, None, None, :]), -1)
        native = torch.cat((native, plan_state), 1)
    if plan.objective=="edit-localization":
        logits=model.edit(sample["source"],native,native_mask)
        truth=sample["editable"].to(logits.dtype)
        validity=sample["editable_valid"].to(logits.dtype)
        if truth.shape!=logits.shape or validity.shape!=logits.shape or validity.sum()<=0:
            raise OwnedFault("invalid_target","Actual acquired source/region correspondence is incomplete")
        if ((truth<0)|(truth>1)|(validity<0)|(validity>1)).any():
            raise OwnedFault("invalid_target","Acquired edit-region labels are outside their real binary domain")
        loss=(F.binary_cross_entropy_with_logits(logits,truth,reduction="none")*validity).sum()/validity.sum()
        probability=logits.sigmoid()*validity
        dice=1-(2*(probability*truth).sum()+1)/(probability.sum()+(truth*validity).sum()+1)
        return loss+dice
    if model.spec.profile == "E08" and plan.objective == "sequence" and "media" in sample:
        observations = model(sample["media"], perception_native)
        native = model.native_evidence_context(observations, native)
        if native_mask is not None:
            native_mask = torch.cat((native_mask, torch.ones((native.shape[0], 1, 1, model.spec.instances), device=native.device, dtype=torch.bool)), -1)
    if model.spec.profile == "E09" and plan.sequence_root == "observation":
        if plan.observation_modality in ("image", "audio", "video"):
            native, native_mask = model.source_context(plan.observation_modality, sample["media"], native, native_mask)
        elif plan.observation_modality == "geometry":
            if not all(name in sample for name in construction_names):
                raise OwnedFault("invalid_target", "Actual geometry observation needs its complete native typed source")
        elif plan.observation_modality != "text":
            raise OwnedFault("invalid_target", "E09 observation does not have an acquired source modality")
    if model.spec.profile == "E02" and plan.sequence_root == "radiance_scene" and "media" in sample:
        native, native_mask = model.physical_context(sample["media"], native, native_mask)
    if model.spec.profile == "E02" and plan.sequence_root == "radiance_inverse":
        if "reference_images" not in sample or "reference_valid" not in sample:
            raise OwnedFault("invalid_target","Inverse physical construction supervision requires original views and their actual fit partition")
        native,native_mask=model.inverse_context(sample["reference_images"],native,native_mask,sample["reference_valid"])
    if model.spec.profile == "E04" and plan.sequence_root == "artwork_plan":
        if "media" not in sample:
            raise OwnedFault("invalid_target", "Artwork correspondence supervision must retain the actual original image")
        native, native_mask = model.artwork_context(sample["media"], native, native_mask)
    if model.spec.profile == "E03" and "reference_images" in sample:
        native,native_mask=model.observation_context(sample["reference_images"],native,native_mask,sample.get("reference_valid"))
    if model.spec.profile == "E03" and plan.owned_assets.get("acquisition_components",[])[-1:]==["solid-depth-construction"] and "depth_images" not in sample:
        raise OwnedFault("invalid_target","The solid-depth curriculum must actually optimize the owned numeric depth perception path")
    if model.spec.profile == "E03" and plan.sequence_root == "native_structure" and "depth_images" in sample:
        if "depth_valid" not in sample or "depth_heldout" not in sample:
            raise OwnedFault("invalid_target","Actual depth acquisition requires frozen fit/held-out source assignments")
        heldout=sample["depth_heldout"].bool()
        if heldout.shape!=sample["depth_valid"].shape or torch.any(heldout & sample["depth_valid"].bool()) or torch.count_nonzero(sample["depth_images"][heldout]).item()!=0:
            raise OwnedFault("evidence_leakage","Held-out depth pixels cannot enter native topology proposal conditioning")
        if not torch.any(sample["depth_valid"].bool()) or sample["depth_images"].ndim!=5 or sample["depth_images"].shape[2]!=6 or not torch.any(sample["depth_images"][:,:,3]>0):
            raise OwnedFault("invalid_target","Depth perception acquisition requires actual fitting-source pixels with visible numeric support")
        native,native_mask=model.depth_observation_context(sample["depth_images"],native,native_mask,sample["depth_valid"])
    if plan.media_root == "surface_texture" and "material" in sample:
        material_context = model.material_context(sample["material"])
        native = torch.cat((native, material_context), 1)
        if native_mask is not None:
            native_mask = torch.cat((native_mask, torch.ones((native.shape[0], 1, 1, material_context.shape[1]), device=native.device, dtype=torch.bool)), -1)
    if plan.objective == "flow":
        flow = getattr(model, plan.media_root) if plan.media_root else getattr(model, "audio", getattr(model, "waveform", model))
        media = sample["media"]
        visual_protection = (_visual_flow_protection(sample, media)
                             if model.spec.profile in ("E01", "E02") and "protected" in sample else None)
        if plan.audio_prefix_samples:
            prefix=plan.audio_prefix_samples;previous=sample.get("source")
            if model.spec.profile!="E05" or previous is None or media.ndim!=3 or previous.shape!=media.shape or prefix+2>media.shape[-1] or not torch.equal(previous[...,:prefix],media[...,:prefix]) or torch.count_nonzero(previous[...,prefix:]).item()!=0:
                raise OwnedFault("invalid_target","Continuation supervision must expose only the actual prior audio and retain its exact aligned target prefix")
        # Detached targets prevent the velocity loss collapsing the codec.
        latent = flow.codec.encode(media)
        target = latent.detach()
        noise = torch.randn(target.shape, device=target.device, dtype=target.dtype, generator=generator)
        time = torch.rand(target.shape[0], device=target.device, generator=generator)
        broadcast = time.reshape(-1, *([1] * (target.ndim - 1)))
        state, target_velocity = flow_training_coordinates(target, noise, broadcast)
        source_media = sample.get("source")
        source = flow.codec.encode(source_media).detach() if source_media is not None else None
        if plan.media_root == "surface_texture":
            predicted = flow(state, time, native, source=source, native_mask=native_mask)
        elif model.spec.profile == "E05":
            predicted = model(state, time, native, sample["score_tokens"].long(), source=source, native_mask=native_mask)
        elif model.spec.profile == "E06":
            predicted = model(state, time, native, sample["phones"].long(), sample["identity"], source=source, native_mask=native_mask)
        else:
            predicted = flow(state, time, native, source=source, native_mask=native_mask)
        loss = F.mse_loss(predicted, target_velocity)
        reconstructed = flow.codec.decode(latent, media.shape[2:])
        loss = loss + plan.codec_weight * reconstruction_loss(reconstructed, media, flow.dimensions)
        if plan.audio_prefix_samples:
            estimate=flow.codec.decode(state+(1-broadcast)*predicted,media.shape[2:])
            prefix=plan.audio_prefix_samples
            loss=loss+plan.locality_weight*F.l1_loss(estimate[...,:prefix],media[...,:prefix])
            loss=loss+plan.temporal_weight*F.l1_loss(estimate[...,prefix-2:prefix+2].diff(dim=-1),media[...,prefix-2:prefix+2].diff(dim=-1))
        if visual_protection is not None:
            # The protected region supervises the learned candidate, not the
            # identity autoencoder. From x_t the flow predicts the remaining
            # segment to the target, matching the rectified-flow objective.
            original, coverage = visual_protection
            estimate = flow.codec.decode(state + (1 - broadcast) * predicted, media.shape[2:])
            # Accumulate in float32 even during bf16 acquisition; a shared
            # one-channel mask is normalized over every represented code.
            error = (estimate.float() - original.float()).abs()
            loss = loss + plan.locality_weight * (error * coverage).sum() / coverage.sum()
        elif "protected" in sample:
            protection = sample["protected"]
            if protection.shape != reconstructed.shape and protection.shape != reconstructed[:, :1].shape:
                raise OwnedFault("invalid_target", "Protected native mask shape")
            loss = loss + plan.locality_weight * ((reconstructed - media).abs() * protection).sum() / protection.sum().clamp_min(1)
        if flow.dimensions == 3 and media.shape[2] > 1:
            loss = loss + plan.temporal_weight * F.l1_loss(reconstructed.diff(dim=2), media.diff(dim=2))
        return loss
    if plan.objective == "sequence":
        sequence = getattr(model, plan.sequence_root) if plan.sequence_root else getattr(model, "structure", getattr(model, "program", model))
        logits = sequence(sample["tokens"].long(), native, native_mask=native_mask)
        return F.cross_entropy(logits.flatten(0, 1), sample["targets"].long().flatten(), ignore_index=-100)
    if plan.objective == "writing-entailment":
        return F.cross_entropy(model.judge(sample["statement_tokens"].long(), native), sample["truth"].long())
    if plan.objective == "geometry":
        result = model(sample["tokens"].long(), native, sample.get("vertices"), sample.get("joints"),native_mask=native_mask)
        loss = F.cross_entropy(result["logits"].flatten(0, 1), sample["targets"].long().flatten(), ignore_index=-100)
        for name in ("coordinates", "normals", "uv", "material", "joint", "skin_weights"):
            if name in sample:
                mask = sample.get(name + "_valid", torch.ones_like(sample[name]))
                loss = loss + ((result[name] - sample[name]).square() * mask).sum() / mask.sum().clamp_min(1)
        if "vertex_target" in sample:
            loss = loss + F.cross_entropy(result["vertex_pointer"].flatten(0, 2), sample["vertex_target"].long().flatten(), ignore_index=-100)
        if "joint_parent_target" in sample:
            loss = loss + F.cross_entropy(result["joint_parent_pointer"].flatten(0, 1), sample["joint_parent_target"].long().flatten(), ignore_index=-100)
        return loss
    if plan.objective == "perception":
        return perception_loss(model(sample["media"], native), sample)
    if plan.objective == "voice-performance":
        performance = model.performance(sample["phones"].long(), native, note_hz=sample.get("note_hz"),
                                        note_frames=sample.get("note_frames"), native_mask=native_mask)
        loss = F.l1_loss(performance["duration"].log(), sample["duration"].clamp_min(1).log())
        loss = loss + F.binary_cross_entropy(performance["voiced"], sample["voiced"])
        voiced = sample["voiced"]
        loss = loss + (((performance["hz"].log() - sample["hz"].clamp_min(1).log()).abs()) * voiced).sum() / voiced.sum().clamp_min(1)
        loss = loss + F.binary_cross_entropy(performance["effort"], sample["effort"])
        loss = loss + F.cross_entropy(performance["register_logits"].flatten(0, 1), sample["register"].long().flatten(), ignore_index=-100)
        return loss + F.mse_loss(performance["acoustic"], sample["acoustic"])
    if plan.objective == "voice-alignment":
        logits = model.alignment(sample["media"]).log_softmax(-1).transpose(0, 1)
        lengths = sample["sample_lengths"].long()
        for _ in model.spec.codec_widths:
            lengths = torch.div(lengths + 3, 4, rounding_mode="floor")
        return F.ctc_loss(logits, sample["phones"].long(), lengths, sample["phone_lengths"].long(),
                          blank=0, reduction="mean", zero_infinity=False)
    result = model(sample["terms"].long(), native)
    loss = F.cross_entropy(result["logits"].flatten(0, 1), sample["targets"].long().flatten(), ignore_index=-100)
    loss = loss + F.cross_entropy(result["family"].flatten(0, 1), sample["family"].long().flatten(), ignore_index=-100)
    for name in ("obligations", "resource_prediction", "parameters"):
        if name in sample:
            loss = loss + F.mse_loss(result[name], sample[name])
    return loss


class Trainer:
    def __init__(self, model, architecture, plan, corpus, budget, *, grants, expected_corpus, prior_lineage=(), prior_evidence=(), prior_parameter_acquisition=None):
        if "train_owned_candidate" not in grants or corpus.revision != expected_corpus:
            raise OwnedFault("permission_denied", "Training requires an explicit candidate grant and pinned corpus")
        self.model, self.architecture, self.plan = model, architecture, plan
        self.corpus, self.budget = corpus, budget
        self.model.to(plan.device).train()
        for p in self.model.parameters():
            p.requires_grad_(True)
        self.optimizer = torch.optim.AdamW(self.model.parameters(), lr=plan.learning_rate, weight_decay=plan.weight_decay)
        self.generator = torch.Generator(device=plan.device).manual_seed(plan.seed)
        self.step, self.cursor, self.epoch = 0, 0, 0
        self.lineage, self.metrics = list(prior_lineage), []
        self.prior_evidence = tuple(prior_evidence)
        self.last_checkpoint = None
        self.parameter_acquisition = {name: {**value, "evidence": list(value["evidence"]), "objectives": list(value["objectives"])}
                                      for name, value in (prior_parameter_acquisition or {}).items()}

    def restore(self, checkpoint, expected_revision):
        """Resume exact optimizer/cursor/random state from an immutable candidate."""
        import numpy as np
        root = Path(checkpoint)
        record = read_record(root / "manifest.json")
        if digest(record) != expected_revision or record["architecture"] != self.architecture.record():
            # JSON tuple/list normalization is canonicalized for the comparison.
            if digest(record) != expected_revision or digest(record["architecture"]) != digest(self.architecture.record()):
                raise OwnedFault("stale_receipt", "Resume architecture/revision changed")
        training = record["training"]
        if training["plan"] != digest(asdict(self.plan)) or training["corpus"] != self.corpus.revision:
            raise OwnedFault("rebase_required", "Training/evidence policy differs from checkpoint")
        state = self.model.state_dict()
        if set(state) != set(record["parameters"]):
            raise OwnedFault("corrupt_closure", "Resume model topology mismatch")
        def tensor(descriptor):
            key = descriptor.get("chunk", descriptor.get("sha256"))
            path = root / "chunks" / key
            with path.open("rb") as stream:
                if hashlib_file(stream) != key or path.stat().st_size != descriptor["bytes"]:
                    raise OwnedFault("corrupt_closure", "Resume tensor digest mismatch")
            return torch.from_numpy(np.fromfile(path, dtype="<f4").reshape(descriptor["shape"])).to(self.plan.device)
        for name in state:
            state[name] = tensor(record["parameters"][name])
        self.model.load_state_dict(state)
        parameters = dict(self.model.named_parameters())
        saved = record["optimizer"]
        if len(saved["groups"]) != len(self.optimizer.param_groups):
            raise OwnedFault("corrupt_closure", "Resume optimizer groups differ")
        for group, original in zip(self.optimizer.param_groups, saved["groups"]):
            if [id(p) for p in group["params"]] != [id(parameters[n]) for n in original["params"]]:
                raise OwnedFault("corrupt_closure", "Resume optimizer member order differs")
            group.update({k: v for k, v in original.items() if k != "params"})
        for name, slots in saved["state"].items():
            self.optimizer.state[parameters[name]] = {k: v["scalar"] if "scalar" in v else tensor(v) for k, v in slots.items()}
        self.generator.set_state(torch.tensor(training["random_state"], dtype=torch.uint8))
        self.step, self.cursor, self.epoch = record["steps"], training["cursor"], training["epoch"]
        self.lineage = list(record["lineage"]) + [{"resumed": expected_revision}]
        self.parameter_acquisition = record.get("parameter_acquisition", {})
        self.last_checkpoint = {"revision": expected_revision, "path": str(root), "state": record["state"]}

    def checkpoint(self, destination):
        self.last_checkpoint = save_candidate(destination, self.model, self.architecture, steps=self.step,
                              evidence_roots=sorted(set((*self.prior_evidence, self.corpus.revision))), lineage=self.lineage,
                              optimizer=self.optimizer, training_state={"plan": digest(asdict(self.plan)),
                              "corpus": self.corpus.revision, "cursor": self.cursor, "epoch": self.epoch,
                              "random_state": self.generator.get_state().cpu().tolist(), "metrics": self.metrics},
                              owned_assets=self.plan.owned_assets, parameter_acquisition=self.parameter_acquisition)
        return self.last_checkpoint

    def run(self, checkpoint_root):
        plan = self.plan
        if self.step >= plan.steps:
            if self.last_checkpoint is None:
                raise OwnedFault("unavailable_checkpoint", "Completed acquisition has no actual immutable checkpoint")
            return {"steps": self.step, "status": "trained_candidate", "independently_validated": False,
                    "checkpoint": self.last_checkpoint}
        torch.use_deterministic_algorithms(True)
        self.optimizer.zero_grad(set_to_none=True)
        accumulated, window_loss = 0, 0.0
        while self.step < plan.steps:
            found = False
            for index, record, arrays in self.corpus.samples("construction", start=self.cursor):
                found = True
                size = sum(a.nbytes for a in arrays.values())
                if size > plan.max_sample_bytes:
                    raise OwnedFault("resource_exhausted", "Training sample exceeds planned memory")
                self.budget.charge(work=size, reserve=size)
                try:
                    sample = {k: torch.from_numpy(v).to(plan.device) for k, v in arrays.items()}
                    enabled = plan.dtype == "bfloat16"
                    with torch.autocast(device_type=torch.device(plan.device).type, dtype=torch.bfloat16, enabled=enabled):
                        loss = loss_for(self.model, sample, plan, self.generator) / plan.accumulation
                    if not torch.isfinite(loss):
                        raise OwnedFault("nonfinite_training", "Candidate loss is nonfinite")
                    loss.backward()
                    accumulated += 1
                    window_loss += float(loss.detach())
                    self.cursor = index + 1
                    if accumulated != plan.accumulation:
                        continue
                    norm = torch.nn.utils.clip_grad_norm_(self.model.parameters(), plan.gradient_clip, error_if_nonfinite=True)
                    warmup = min(1.0, (self.step + 1) / max(1, plan.warmup_steps))
                    progress = max(0.0, (self.step - plan.warmup_steps) / max(1, plan.steps - plan.warmup_steps))
                    rate = plan.learning_rate * warmup * 0.5 * (1 + math.cos(math.pi * min(progress, 1.0)))
                    for group in self.optimizer.param_groups:
                        group["lr"] = rate
                    acquired = [name for name, parameter in self.model.named_parameters() if parameter.grad is not None]
                    self.optimizer.step()
                    for name in acquired:
                        receipt = self.parameter_acquisition.setdefault(name, {"updates": 0, "evidence": [], "objectives": []})
                        receipt["updates"] += 1
                        receipt["evidence"] = sorted(set((*receipt["evidence"], self.corpus.revision)))
                        receipt["objectives"] = sorted(set((*receipt["objectives"], digest(asdict(plan)))))
                    self.optimizer.zero_grad(set_to_none=True)
                    self.step += 1
                    self.metrics.append({"step": self.step, "construction_loss": window_loss, "gradient_norm": float(norm)})
                    self.lineage.append({"step": self.step, "corpus": self.corpus.revision,
                                         "source": record.sha256, "epoch": self.epoch,
                                         "objective": plan.objective, "plan": digest(asdict(plan))})
                    accumulated, window_loss = 0, 0.0
                    if self.step % plan.checkpoint_every == 0 or self.step == plan.steps:
                        self.checkpoint(Path(checkpoint_root) / f"step-{self.step:012d}")
                    if self.step == plan.steps:
                        return {"steps": self.step, "status": "trained_candidate", "independently_validated": False,
                                "checkpoint": self.last_checkpoint}
                finally:
                    self.budget.release(size)
            if not found and self.cursor == 0:
                raise OwnedFault("unavailable_evidence", "No authorized construction evidence")
            self.epoch += 1
            self.cursor = 0


REQUIRED_ACQUISITION_COMPONENTS = {
    "E01": frozenset({"codec", "image-flow", "analytic-drawing", "native-conditioning", "edit-localization"}),
    "E02": frozenset({"codec", "realistic-image-flow", "native-conditioning", "radiometric-construction", "radiometric-inverse", "edit-localization"}),
    "E03": frozenset({"geometry", "native-surface", "solid-depth-construction", "reference-reconstruction", "reference-correspondence", "surface-codec", "surface-flow", "native-conditioning"}),
    "E04": frozenset({"temporal-codec", "temporal-flow", "spatial-motion", "spatial-construction", "artwork-correspondence", "native-conditioning", "edit-localization"}),
    "E05": frozenset({"sound-structure", "long-form-sound", "audio-codec", "audio-flow", "audio-continuation", "native-conditioning"}),
    "E06": frozenset({"phonology", "singing-score", "singing-alignment", "vocal-identity-construction", "speech-transcription", "acoustic-alignment", "performance", "waveform-codec", "waveform-flow"}),
    "E07": frozenset({"discourse-plan", "discourse-revision", "language-realization", "document-revision", "semantic-repair", "duplex-semantic-parser", "semantic-entailment"}),
    "E08": frozenset({"perception", "native-observation", "native-conditioning", "observation-correction"}),
    "E09": frozenset({"native-construction", "operator-induction", "source-image", "source-audio", "source-video", "source-geometry", "source-text", "architecture-synthesis"}),
}


def acquire_curriculum(model, architecture, stages, corpus_resolver, budget, *, directory, grant, evidence_roots, assets):
    """Complete owned acquisition curriculum with exact resumable component pins.

    Training a component records that optimization occurred; it does not assert
    quality or replace the separately frozen independent release evaluation.
    Each stage names actual evidence and optimization policy. No data/model is
    fetched or trained merely by importing this source.
    """
    from dataclasses import replace
    if not stages:
        raise OwnedFault("unavailable_acquisition", "Executable has no actual component acquisition schedule")
    required = REQUIRED_ACQUISITION_COMPONENTS[architecture.profile]
    declared = {stage["component"] for stage in stages}
    if required - declared:
        raise OwnedFault("incomplete_acquisition", "Required owned model component has no acquisition path", missing=sorted(required - declared))
    lineage, prior_evidence, completed, checkpoints = [], [], [], []
    parameter_acquisition = {}
    for index, stage in enumerate(stages):
        component = stage["component"]
        if component not in required:
            raise OwnedFault("invalid_acquisition", "Acquisition component is outside the actual derivative", component=component)
        selected_evidence = tuple(stage.get("evidence_roots", evidence_roots))
        if not selected_evidence:
            raise OwnedFault("unavailable_evidence", "An owned component has no authorized acquisition evidence", component=component)
        if hasattr(corpus_resolver,"for_stage"):
            corpus, pin, grants = corpus_resolver.for_stage(stage,selected_evidence,grant)
        else:
            corpus, pin, grants = corpus_resolver(selected_evidence, grant)
        plan = TrainingPlan(**stage["plan"])
        objectives = {
            "edit-localization": ("edit-localization", "", ""),
            "codec": ("codec", "", ""), "image-flow": ("flow", "", ""), "realistic-image-flow": ("flow", "", ""),
            "geometry": ("geometry", "", ""), "native-surface": ("sequence", "native_structure", ""), "solid-depth-construction": ("sequence", "native_structure", ""), "surface-codec": ("codec", "", "surface_texture"),
            "reference-reconstruction": ("geometry", "", ""),
            "reference-correspondence": ("sequence", "reference_observation", ""),
            "analytic-drawing": ("sequence", "analytic_drawing", ""),
            "surface-flow": ("flow", "", "surface_texture"), "temporal-codec": ("codec", "", ""),
            "temporal-flow": ("flow", "", ""), "sound-structure": ("sequence", "structure", ""),
            "long-form-sound": ("sequence", "long_form", ""), "audio-continuation": ("flow", "", "audio"),
            "spatial-motion": ("sequence", "spatial_plan", ""),
            "spatial-construction": ("sequence", "spatial_scene", ""),
            "artwork-correspondence": ("sequence", "artwork_plan", ""),
            "radiometric-construction": ("sequence", "radiance_scene", ""),
            "radiometric-inverse": ("sequence", "radiance_inverse", ""),
            "audio-codec": ("codec", "", "audio"), "audio-flow": ("flow", "", "audio"),
            "phonology": ("sequence", "frontend", ""), "acoustic-alignment": ("voice-alignment", "", ""),
            "speech-transcription": ("speech-transcription", "transcription", ""),
            "singing-score": ("sequence", "voice_score", ""), "singing-alignment": ("sequence", "singing_alignment", ""),
            "vocal-identity-construction": ("sequence", "identity_structure", ""),
            "performance": ("voice-performance", "", ""), "waveform-codec": ("codec", "", "waveform"),
            "waveform-flow": ("flow", "", "waveform"), "discourse-plan": ("sequence", "planner", ""),
            "language-realization": ("sequence", "", ""), "document-revision": ("sequence", "revision", ""),
            "discourse-revision": ("sequence", "planner", ""), "semantic-repair": ("sequence", "revision", ""),
            "duplex-semantic-parser": ("sequence", "semantic_parser", ""), "semantic-entailment": ("writing-entailment", "", ""),
            "perception": ("perception", "", ""), "native-observation": ("sequence", "knowledge", ""), "observation-correction": ("sequence", "knowledge", ""), "native-construction": ("sequence", "program", ""),
            "operator-induction": ("creator", "", ""),
            "architecture-synthesis": ("sequence", "program", ""),
            "source-image": ("sequence", "observation", ""), "source-audio": ("sequence", "observation", ""),
            "source-video": ("sequence", "observation", ""), "source-geometry": ("sequence", "observation", ""),
            "source-text": ("sequence", "observation", ""),
            "native-conditioning": ("sequence", "native_structure", "") if architecture.profile == "E03" else ("sequence", "knowledge", "") if architecture.profile == "E08" else ("flow", "", "audio" if architecture.profile == "E05" else ""),
        }
        expected = objectives[component]
        if (plan.objective, plan.sequence_root, plan.media_root) != expected:
            raise OwnedFault("invalid_acquisition", "Stage does not optimize the required actual owned component", component=component, expected=expected)
        if component.startswith("source-") and plan.observation_modality != component.removeprefix("source-"):
            raise OwnedFault("invalid_acquisition", "Raw evidence acquisition stage selects a different actual owned perceptual path")
        if component=="audio-continuation" and plan.audio_prefix_samples<2:
            raise OwnedFault("invalid_acquisition","The continuation component must actually optimize known-prefix acoustic conditioning")
        component_assets = {**assets, "acquisition_components": [*completed, component], "quality_state": "unvalidated"}
        plan = replace(plan, owned_assets=component_assets, requires_native_construction=component == "native-conditioning" or architecture.profile=="E08" and component in ("native-observation","observation-correction") or plan.requires_native_construction)
        trainer = Trainer(model, architecture, plan, corpus, budget, grants=grants, expected_corpus=pin,
                          prior_lineage=lineage, prior_evidence=prior_evidence, prior_parameter_acquisition=parameter_acquisition)
        if stage.get("resume"):
            trainer.restore(stage["resume"]["path"], stage["resume"]["revision"])
        outcome = trainer.run(Path(directory) / f"{index:04d}-{component}")
        checkpoint = outcome["checkpoint"]
        record = read_record(Path(checkpoint["path"]) / "manifest.json")
        parameter_acquisition = record["parameter_acquisition"]
        lineage = list(record["lineage"]) + [{"component": component, "checkpoint": checkpoint["revision"], "corpus": pin}]
        prior_evidence = sorted(set((*prior_evidence, pin)))
        completed.append(component)
        checkpoints.append({"component": component, **checkpoint})
    return {"checkpoint": checkpoints[-1], "components": completed, "checkpoints": checkpoints,
            "status": "trained_candidate", "independently_validated": False, "evidence": prior_evidence}
