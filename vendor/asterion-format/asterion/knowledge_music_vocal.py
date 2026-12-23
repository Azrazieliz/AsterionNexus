"""Admission of Artist-owned lyric phrasing without transferring voice identity."""
from __future__ import annotations

from copy import deepcopy


def vocal_treatments(era, roles):
    from .knowledge_providers import fail, finite

    profiles = era["arrangement"].get("vocalTreatment", {})
    if not isinstance(profiles, dict) or set(profiles) - set(roles):
        fail("invalid_vocal_treatment", "Artist vocal treatment must belong to actual arrangement roles")
    bounds = ("maximumNotesPerSyllable", "maximumNotes", "maximumTextBytes")
    scalars = ("stressTimingWeight", "melismaPenalty", "effort", "stressEffort", "dynamics", "stressDynamics")
    fields = {"schema", "register", "independentVoiceProvider", "tiePolicy", *bounds, *scalars}
    for role, profile in profiles.items():
        if (not isinstance(profile, dict) or set(profile) != fields
                or profile["schema"] != "asterion.artist-vocal-treatment/1"
                or profile["independentVoiceProvider"] is not True
                or not isinstance(profile["register"], str)
                or not 0 < len(profile["register"].encode("utf-8")) <= 256
                or profile["tiePolicy"] not in ("earliest-admitted", "require-selection")
                or any(type(profile[key]) is not int or profile[key] <= 0 for key in bounds)
                or profile["maximumNotesPerSyllable"] > profile["maximumNotes"]):
            fail("invalid_vocal_treatment", "Artist vocal treatment needs exact source policy and bounds", role=role)
        values = {key: finite(profile[key]) for key in scalars}
        if (min(values["stressTimingWeight"], values["melismaPenalty"]) < 0
                or not all(0 <= values[key] <= 1 for key in ("effort", "dynamics"))
                or not all(-1 <= values[key] <= 1 for key in ("stressEffort", "stressDynamics"))):
            fail("invalid_vocal_treatment", "Artist vocal controls exceed their admitted domains", role=role)
    return deepcopy(profiles)
