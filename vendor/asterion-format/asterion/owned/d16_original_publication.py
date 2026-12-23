"""D16 fresh native original publication, not later read-only study use."""
import re

from .contracts import OwnedFault

OUTPUT="d16-independent-original-publication"
OBLIGATIONS=frozenset({"original_complete_theme","canonical_publication"})
TRACK="all_sixteen_original"


def fail(message):
    raise OwnedFault("invalid_d16_original_publication",message)


def _pin(value):
    return isinstance(value,str) and re.fullmatch(r"[a-f0-9]{64}",value) is not None


def validate_original_allocation(frozen):
    mapping=frozen.get("workedObservations",{}).get("D16",{})
    claims=set(mapping)&OBLIGATIONS
    if not claims:
        return False
    if (frozen.get("gate")!="G11" or frozen.get("profile")!="K03"
            or frozen.get("constructionMode")!="original" or TRACK not in frozen.get("observables",())
            or any(mapping[claim]!=TRACK for claim in claims)):
        fail("D16 original authorship and canonical publication require the actual native G11 original K03 track")
    return True


def observe_original_publication(outcome,route,created,clean,budget):
    """Prove a fresh admitted physical Theme current-head and ordinary two-version use.

    The produced proof cannot by itself establish that an independently
    frozen later study opened this same original. Study evidence separately
    records its actual signed original pin for a future ordered handoff.
    """
    if (route.get("mode")!="original" or route.get("profile")!="K03" or created.get("mode")!="original"
            or created.get("profile")!="K03" or created.get("resumedOwnPublication") is not False
            or not _pin(created.get("revision")) or not _pin(created.get("sha256"))
            or not _pin(created.get("requiredClosureDigest"))):
        fail("D16 needs actual fresh native original authoring, not a reconstruction, catalogue read or resumed publication")
    steps=outcome.native_state.get("steps",{})
    completed=steps.get(route["finish"],{}).get("result",{})
    captured=steps.get(route["capture"],{}).get("result",{})
    report=captured.get("report",{})
    identity=(created.get("namespace"),created["revision"])
    if (completed.get("published") is not True or completed.get("inspection")!="registered"
            or completed.get("phase")!="complete" or (completed.get("namespace"),completed.get("revision"))!=identity
            or (report.get("namespace"),report.get("revision"))!=identity or report.get("profile")!="K03"
            or report.get("authority")!="authorized-for-observation" or report.get("ignoredTailBytes")!=0
            or report.get("retainedLogicalRevision") is not False or not _pin(report.get("signedManifestChunk"))
            or captured.get("sha256")!=created["sha256"] or captured.get("size")!=created.get("bytes")
            or report.get("physicalBytes")!=created.get("bytes") or report.get("committedBytes")!=created.get("bytes")):
        fail("D16 actual fresh registered target is not the independently reopened signed current-head original")
    ordinary=clean.get("themeObservation",{})
    versions=ordinary.get("versions")
    if ((clean.get("namespace"),clean.get("revision"))!=identity or clean.get("profile")!="K03"
            or clean.get("sourceSha256")!=created["sha256"] or clean.get("creatorActive") is not False
            or clean.get("ordinaryReadOnlyOpening") is not True or ordinary.get("mutationPerformed") is not False
            or not isinstance(versions,dict) or len(versions)!=2 or set(versions)!=set(route["theme"]["versions"])):
        fail("D16 actual published K03 must reopen both independently checked complete versions as ordinary native use")
    catalogues=[]
    for version in route["theme"]["versions"]:
        row=versions[version]
        selectors=row.get("selectors") if isinstance(row,dict) else None
        catalogue=selectors.get("theme.versions") if isinstance(selectors,dict) else None
        if not isinstance(catalogue,list) or len(catalogue)!=2:
            fail("D16 exact fresh original must reopen its full two-version catalogue, not part of a larger Theme")
        catalogues.append(catalogue)
    if catalogues[0]!=catalogues[1]:
        fail("D16 ordinary version use did not reopen the same original complete catalogue")
    budget.charge(work=64)
    return {"schema":"asterion.d16-independent-original-publication/1",
            "actualFreshCompleteThemeOriginal":True,"actualCanonicalNativePublication":True,
            "actualOriginalSource":{"namespace":identity[0],"revision":identity[1],
                "signedManifestChunk":report["signedManifestChunk"],"requiredClosureDigest":created["requiredClosureDigest"]},
            "physicalSha256":created["sha256"],"completeVersions":list(route["theme"]["versions"]),
            "sameOriginalLaterStudyEstablished":False,"ownerArtisticAcceptanceEstablished":False}
