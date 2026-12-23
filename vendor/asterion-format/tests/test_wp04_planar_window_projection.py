"""Deferred equivalence of actual synchronous and recovered E04 window projection."""
from fractions import Fraction
from hashlib import file_digest, sha256
import io
import json
import os
from pathlib import Path
import tempfile

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
from test_artwork_motion_native import read_apng_clock
from test_wp04_phase_learned_high_rate import intact_still_pngs


def _read(library, host, task, name, digest, stage, maximum):
    base = {**host, "task":task, "stage":stage}
    selected = library.task({**base,"operation":"resolveArtifact","name":name,"sha256":digest})
    base["artifact"] = selected["artifact"]
    info = library.task({**base,"operation":"artifactInfo"})
    assert 0 < info["bytes"] <= maximum
    data = bytearray()
    for start in range(0,info["bytes"],65536):
        stop = min(start+65536,info["bytes"])
        part = library.task({**base,"operation":"readArtifact","start":start,"end":stop})
        assert part["actual"] and len(part["bytes"]) == stop-start
        data.extend(part["bytes"])
    assert sha256(data).hexdigest() == info["sha256"]
    return bytes(data)


def _independent_pixels(window, local):
    _,channels,frames,height,width = window["shape"]
    count = height*width
    assert 0 <= local < frames
    rgba = bytearray([255]*(count*4))
    for channel in range(channels):
        start = (channel*frames+local)*count
        for pixel,value in enumerate(window["values"][start:start+count]):
            byte = round((max(-1.,min(1.,value))+1.)*127.5)
            at = pixel*4
            if channels == 1:
                rgba[at:at+3] = bytes([byte]*3)
            else:
                rgba[at+channel] = byte
    return bytes(rgba)


def _run(library, host, case, spec, staged):
    task = spec["id"]
    library.task({**host,"operation":"submit","spec":spec})
    before = None
    paused = False
    accounted = {}
    for _ in range(case["maximumStages"]):
        with library.open(case["executable"],**case["openOptions"]) as session:
            for clip in case.get("clipRequests",[]):
                assert session.request(clip)["receiverUnchanged"] is True
            session.request({**host,"method":"nativeTask","operation":"run","task":task})
        raw = library.task({**host,"operation":"state","task":task})
        stage = raw["task"]["stage"]
        snapshot = raw["checkpoint"]
        if raw["task"]["status"] == "completed":
            result = snapshot["native_state"]
            break
        assert raw["task"]["status"] == "queued"
        assert not snapshot["native_state"]["outputs"]
        frontier = snapshot["continuation"]["planar"]
        assert frontier["offset"] == len(frontier["journal"])
        if staged and before is not None:
            pending = frontier["pendingProjection"]
            if len(frontier["nativeWindows"]) > len(before["nativeWindows"]):
                window = pending["window"]
                assert frontier["offset"] == before["offset"] == window["firstFrame"]
                assert frontier["journal"] == before["journal"]
                assert len(pending["locators"]) == window["frameCount"]
                # The exact native artifact already exists; no corresponding
                # PNG has been emitted, and a fresh reader must recover it.
                source_bytes = _read(library,host,task,window["taskArtifactName"],window["sha256"],stage,case["maximumWindowBytes"])
                assert sha256(source_bytes).hexdigest() == window["sha256"]
                encoded = json.loads(source_bytes)
                for local,spans in enumerate(pending["locators"]):
                    for channel,(start,end) in enumerate(spans[:encoded["shape"][1]]):
                        rows = json.loads(b"["+source_bytes[start:end]+b"]")
                        assert all(row["frame"]==window["firstFrame"]+local and row["channel"]==channel for row in rows)
                accounted[window["sha256"]] = 0
                if not paused:
                    library.task({**host,"operation":"pause","task":task,"reason":{"fixture":"accepted-native-window-before-png"}})
                    assert library.task({**host,"operation":"state","task":task})["checkpoint"] == snapshot
                    library.task({**host,"operation":"resume","task":task})
                    paused = True
            elif frontier["offset"] > before["offset"]:
                assert frontier["offset"] == before["offset"]+1
                row = frontier["journal"][-1]
                assert row["index"] == before["offset"]
                projection = row["projection"]
                parent = before["pendingProjection"]["window"]
                assert projection["windowSha256"] == parent["sha256"]
                assert projection["verifiedBlocks"]*parent["frameCount"] == parent["sampleClock"]["blockCount"]
                accounted[parent["sha256"]] += 1
        before = frontier
    else:
        raise AssertionError("deferred signed E04 window case did not produce its full output")
    assert paused == staged
    metadata = next(row["payload"] for row in result["objects"] if row["id"] == result["construction"])
    assert metadata["checkpointedFrameProjection"] == staged
    rendered = next(row for row in result["artifacts"] if row["filename"].endswith(".apng"))
    media = _read(library,host,task,rendered["taskArtifactName"],rendered["sha256"],stage,case["maximumPlayableBytes"])
    (declared,_),frame_hashes = intact_still_pngs(media)
    assert declared == len(frame_hashes) == len(metadata["frameJournal"])
    assert frame_hashes == [row["sha256"] for row in metadata["frameJournal"]]
    delays = read_apng_clock(media)
    assert all(fraction==Fraction(metadata["delay"]["numerator"],metadata["delay"]["denominator"]) for fraction in delays)
    from PIL import Image
    with Image.open(io.BytesIO(media)) as decoded:
        for content in metadata["nativeWindows"]:
            raw = _read(library,host,task,content["taskArtifactName"],content["sha256"],stage,case["maximumWindowBytes"])
            assert sha256(raw).hexdigest() == content["sha256"]
            window = json.loads(raw)
            if staged:
                assert accounted[content["sha256"]] == content["frameCount"]
            for local in range(content["frameCount"]):
                decoded.seek(content["firstFrame"]+local)
                assert decoded.convert("RGBA").tobytes() == _independent_pixels(window,local)
    return metadata,media


def test_frozen_planar_window_projection_recovers_exact_native_and_playable_outputs():
    filename = os.environ.get("ASTERION_WP04_PLANAR_WINDOW_PROJECTION_CASE")
    if not filename:
        raise OwnedFault("unacquired_acceptance_case","Freeze two actual signed E04 tasks differing only in frame-projection checkpoint policy")
    case = json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema")!="asterion.e04-window-projection-qualification/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied","Native window projection verification requires the separately authorized execution phase")
    for pin in case["sourceFiles"]:
        with Path(pin["path"]).open("rb") as source:
            assert file_digest(source,"sha256").hexdigest() == pin["sha256"]
    assert any(Path(entry["path"]).resolve()==Path(case["executable"]).resolve() for entry in case["sourceFiles"])
    library = NativeLibrary(case["nativeLibrary"])
    sync,staged = case["synchronousTask"],case["projectionTask"]
    assert sync["entry"] == staged["entry"] and sync["id"] != staged["id"]
    assert sync["request"]["outputFormat"] == staged["request"]["outputFormat"] == "apng"
    assert staged["request"]["checkpointFrameProjection"] is True and not sync["request"].get("checkpointFrameProjection",False)
    assert {k:v for k,v in sync["request"].items() if k!="checkpointFrameProjection"} == {
        k:v for k,v in staged["request"].items() if k!="checkpointFrameProjection"}
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="wp04-window-projection-") as directory:
        host={**case["hostOptions"],"journal":str(Path(directory)/"journal")}
        ordinary,original = _run(library,host,case,sync,False)
        recovered,replayed = _run(library,host,case,staged,True)
    assert len(ordinary["nativeWindows"]) >= 2
    assert [row["sha256"] for row in ordinary["nativeWindows"]] == [row["sha256"] for row in recovered["nativeWindows"]]
    assert original == replayed
