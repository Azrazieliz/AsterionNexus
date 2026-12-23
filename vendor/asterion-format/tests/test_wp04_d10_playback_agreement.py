"""Future D10 reader regressions with actual APNG, Ugoira and PNG/MOV artifacts."""
from fractions import Fraction
from io import BytesIO
import json
import unittest
from zipfile import ZipFile

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.conventional_observation import _frames
from asterion.owned.ownership import MemoryOwner
from asterion.owned.wp04_d10_playback_agreement import observe_decoded_playback


def make_pixels(values, *, protected_change=False):
    from PIL import Image
    out=[]
    for phase, value in enumerate(values):
        im = Image.new("RGBA", (4,2), (36,36,36,255))
        im.putpixel((0,0), (value,value,value,255))
        im.putpixel((1,0), (value,value,value,255))
        # Unobserved animation keeps even the static-impostor frames distinct.
        im.putpixel((3,1), (phase,phase,phase,255))
        if protected_change and phase == 1:
            im.putpixel((2,0), (35,35,35,255))
        out.append(im)
    return out


def apng(images, *, milliseconds=1000):
    raw = BytesIO()
    images[0].save(raw, format="PNG", save_all=True, append_images=images[1:],
                   duration=milliseconds, loop=0, disposal=0, blend=0)
    return raw.getvalue()


def ugoira(images, *, milliseconds=1000):
    raw = BytesIO()
    with ZipFile(raw, "w") as archive:
        rows = []
        for phase,image in enumerate(images):
            frame = BytesIO()
            image.save(frame,format="PNG")
            name = f"{phase:08}.png"
            archive.writestr(name,frame.getvalue())
            rows.append(dict(file=name,delay=milliseconds))
        archive.writestr("animation.json",json.dumps({"frames":rows}))
    return raw.getvalue()


def moving_png_stream(images, *, fps=1):
    import av
    import numpy as np
    raw = BytesIO()
    with av.open(raw, mode="w", format="mov") as container:
        stream = container.add_stream("png", rate=fps)
        stream.width,stream.height,stream.pix_fmt = 4,2,"rgba"
        for phase,image in enumerate(images):
            frame = av.VideoFrame.from_ndarray(np.asarray(image),format="rgba")
            frame.pts = phase
            frame.time_base = Fraction(1,fps)
            for packet in stream.encode(frame):
                container.mux(packet)
        for packet in stream.encode():
            container.mux(packet)
    return raw.getvalue()


def frozen_truth():
    return dict(extent=[4,2], maximumFrameCount=12, maximumGap=[1,1], comparisonTimes=[[i,1] for i in range(6)],
                regions=[
                    dict(identity="outfit moving ROI",rectangle=[0,0,2,1],scope="moving",
                         maximumVideoMean=2,maximumVideoPixel=8,minimumTemporalMean=20,maximumStepMean=25,maximumWrapMean=5),
                    dict(identity="locked stationary ROI",rectangle=[2,0,4,1],scope="protected",
                         maximumVideoMean=2,maximumVideoPixel=8,minimumTemporalMean=0,maximumStepMean=0,maximumWrapMean=0),
                ])


class D10DecodedPlaybackAgreement(unittest.TestCase):
    def observe(self, case=None):
        expected = [10,30,50,45,25,11]
        normative = {"static":[30]*6, "wrap":[10,30,50,45,25,23]}.get(case,expected)
        stills = make_pixels(normative, protected_change=case=="protected")
        phases = list(stills)
        if case in {"wrong-ugoira","wrong-video"}:
            phases[1],phases[2] = phases[2],phases[1]
        binary = {
            "apng": (apng(stills),"image/apng"),
            "ugoira": (ugoira(phases if case=="wrong-ugoira" else stills),"application/x-ugoira"),
            "video": (moving_png_stream(phases if case=="wrong-video" else stills),"video/quicktime"),
        }
        options = dict(maximumFrames=12, maximumPixels=96)
        budget = Budget(32 << 20, 1_000_000, 32 << 20)
        with MemoryOwner(budget) as owner:
            records = {identity:{"decoded":_frames(raw,mime,options,budget,owner)}
                       for identity,(raw,mime) in binary.items()}
            return observe_decoded_playback(records,frozen_truth(),budget)

    def test_compares_real_decoded_regions_at_frozen_exact_times(self):
        actual = self.observe()
        self.assertEqual(len(actual["actualPairedPresentationTimes"]),6)
        self.assertEqual(actual["actualWrapInterval"],[1,1])
        motion,protected = actual["actualComparedRegions"]
        self.assertEqual(motion["actualMaximumDeviationFromStartRgb"],[40,1])
        self.assertEqual(motion["actualWrapMeanRgb"],[1,1])
        self.assertEqual(protected["actualMaximumDeviationFromStartRgb"],[0,1])
        self.assertFalse(actual["empiricalAcceptance"])

    def test_refuses_conventional_clock_lookalikes_and_seam_errors(self):
        for case, reason in (
            ("wrong-ugoira","pixels differ at the same presentation time"),
            ("wrong-video","video color disagrees"),
            ("static","only a static presentation impostor"),
            ("wrap","contradicts its bounded wrap seam"),
            ("protected","unallowed regional phase-to-phase jump"),
        ):
            with self.subTest(case=case), self.assertRaisesRegex(OwnedFault,reason):
                self.observe(case)


def test_bounded_projection_observes_actual_three_format_clock_and_rois():
    from asterion.owned.checkpoint19_wp04_scenarios import _d10_observe_highlight
    from asterion.owned.wp04_d10_frame_projection import MODE, d10_frame_projection
    imgs=make_pixels([10,30,50,45,25,11])
    binary={"apng":(apng(imgs),"image/apng"),"ugoira":(ugoira(imgs),"application/x-ugoira"),
            "video":(moving_png_stream(imgs),"video/quicktime")}
    paint={name:[dict(frame=i,time=[i,1],point=[0,0],visible=(i!=1),
                       expectedRgb=[[v,v]]*3,excludedRgb=[[99,99]]*3)
                 for i,v in ((0,10),(1,30),(4,25))] for name in binary}
    truth={"wp04PaintedTrack":{"surfaceRole":"fixture","track":"moving point","exports":paint},
           "wp04DecodedPlaybackAgreement":frozen_truth()}
    options={name:dict(maximumFrames=12,maximumPixels=96,retainFrames=MODE,maximumRetainedProjectionBytes=65536)
             for name in binary}
    budget=Budget(32<<20,2_000_000,32<<20)
    project=d10_frame_projection(options,truth,budget)
    with MemoryOwner(budget) as owner:
        records={}
        for name,(raw,mime) in binary.items():
            with project(name,records) as projector:
                records[name]={"decoded":_frames(raw,mime,options[name],budget,owner,projector)}
            assert all("rgba" not in frame and "rgbaSha256" in frame and "duration" in frame
                       for frame in records[name]["decoded"]["frames"])
            assert "wp04D10PaintPixel" not in records[name]["decoded"]["frames"][2]
        assert _d10_observe_highlight(records,truth["wp04PaintedTrack"],budget)["samples"]["video"]=={
            "visible":2,"occluded":1}
        measured=observe_decoded_playback(records,truth["wp04DecodedPlaybackAgreement"],budget)
        assert measured["actualComparedRegions"][0]["actualMaximumDeviationFromStartRgb"]==[40,1]
    assert budget.reservations==0


def test_actual_extra_presentation_frames_cannot_hide_a_protected_flash():
    from asterion.owned.wp04_d10_frame_projection import MODE, d10_frame_projection
    imgs=make_pixels([value for value in (10,30,50,45,25,11) for _ in range(2)])
    truth={"wp04PaintedTrack":{"exports":{name:[{"frame":i,"point":[0,0]} for i in (0,2,8)]
                                            for name in ("apng","ugoira","video")}},
           "wp04DecodedPlaybackAgreement":frozen_truth()}
    options={name:dict(maximumFrames=12,maximumPixels=96,retainFrames=MODE,maximumRetainedProjectionBytes=65536)
             for name in ("apng","ugoira","video")}
    for bad in (None,"apng","ugoira","video"):
        changed=list(imgs)
        changed[1]=imgs[1].copy()
        changed[1].putpixel((2,0),(90,90,90,255))
        sources={"apng":(apng(changed if bad=="apng" else imgs,milliseconds=500),"image/apng"),
                 "ugoira":(ugoira(changed if bad=="ugoira" else imgs,milliseconds=500),"application/x-ugoira"),
                 "video":(moving_png_stream(changed if bad=="video" else imgs,fps=2),"video/quicktime")}
        for bounded in (False,True):
            budget=Budget(32 << 20,2_000_000,32 << 20)
            project=d10_frame_projection(options,truth,budget) if bounded else None
            records={}
            with MemoryOwner(budget) as owner:
                for name,(raw,media) in sources.items():
                    if bounded:
                        with project(name,records) as projector:
                            records[name]={"decoded":_frames(raw,media,options[name],budget,owner,projector)}
                        between=records[name]["decoded"]["frames"][1]["wp04D10Regions"]
                        assert set(between)=={"locked stationary ROI"}
                    else:
                        records[name]={"decoded":_frames(raw,media,options[name],budget,owner)}
                if bad is None:
                    measured=observe_decoded_playback(records,truth["wp04DecodedPlaybackAgreement"],budget)
                    assert measured["actualComparedRegions"][1]["actualProtectedPresentationFrames"]==dict.fromkeys(sources,12)
                else:
                    with unittest.TestCase().assertRaisesRegex(OwnedFault,"protected pixels changed|protected opening raster"):
                        observe_decoded_playback(records,truth["wp04DecodedPlaybackAgreement"],budget)
