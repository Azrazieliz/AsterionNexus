"""WP08 contextual interfaces for actual enrolled correction mechanisms.

This module does not implement DSP or enroll a second producer. The owning
E05/E06 plans remain the sole authority for the native effects, sample scope
and preservation verification. The host resolves the selected retained takes.
"""
from __future__ import annotations


def enroll_retained_audio_interfaces(assembly, derivative, plans):
    for plan in plans:
        operation = plan["operation"]
        defaults = plan.get("input_defaults", {})
        inputs = plan["contract"]["inputs"]
        if derivative == "E05" and plan.get("native_stem_correction") == "region":
            roles = ("mixSource", "revisionCandidate", "startSample", "endSample", "fadeSamples")
            flag, title = "selectedRetainedSoundRegion", "Correct selected Sound region"
            controls = [{"id": "fadeSamples", "label": "Boundary transition (samples)", "type": "integer",
                         "minimum": 0, "default": defaults.get("fadeSamples", 0)}]
            description = "Choose two actual aligned retained stems and a sample interval; preserve the other pre-master samples and reapply the owned mix."
        elif derivative == "E06" and plan.get("kind") == "native-voice-correction" and "splice_correct" in plan.get("entries", {}):
            roles = ("voiceSource", "revisionCandidate", "startSample", "endSample", "correctionKind")
            flag, title = "selectedRetainedVocalRevision", "Correct selected vocal interval"
            # The actual splice kernel independently checks the kind, identity,
            # transcript, pronunciation and preserved performance boundaries.
            controls = [{"id": "correctionKind", "label": "Correction", "type": "choice",
                         "options": [{"value": "pronunciation", "label": "Pronunciation"}],
                         "default": "pronunciation"}]
            description = "Choose an actual alternate aligned take; preserve the original vocal identity, transcript and unaffected samples."
        else:
            continue
        if not all(role in inputs for role in roles) or plan["contract"].get("effects"):
            raise ValueError("Retained correction interface requires the actual nonmutating producer contract")
        assembly.object("production/retained-correction/" + operation, "owned:production-interface", {
            "title": title, "description": description,
            "actions": {"correct": {"operation": operation, "mode": "deterministic", flag: True}},
            "actionLabels": {"correct": "Correct selected interval"},
            "contextualOperations": {"retainedAudioRevision": {
                "schema": "asterion.retained-audio-revision/1", "sourceRole": roles[0],
                "candidateRole": roles[1], "selectionRoles": list(roles[2:4]),
                "selection": "exact-retained-sample-window", "requiresDistinctCandidate": True,
                "requiresOriginalSamples": True}},
            "parameterControls": controls, "inputSlots": [], "inputDefaults": {
                **defaults, "instruction": title}, "nativeStateRetained": True
        }, role="executable.production")
