"""Future independent raster checks for ordinary D24 temporal evidence."""
import unittest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.wp04_d24_temporal_witness import (
    compare_reappearing_paint, compare_visibility_cycles, paint_projector, projector, validate_visibility_cycle_mask,
)


class D24MotionMarkerTest(unittest.TestCase):
    def setUp(self):
        self.reference={"features":[{"role":"hair","nativeRole":"ink-tip",
            "fromFrame":2,"toFrame":3,"originalRegions":[[1,1,14,14],[1,1,14,14]],
            "outputRegions":[[1,1,14,14],[1,1,14,14]],"marker":[25,100,200],
            "maximumChannelError":0,"minimumAlpha":255,"minimumPixels":2,"maximumPixels":4,
            "maximumDisplacementError":1}]}
        self.budget=Budget(1<<24,1<<24,1<<24)
        self.raw=bytearray(1600*2400*4)
        self.actual={"width":1600,"height":2400,"rgba":self.raw}
        self.measure=projector(self.reference,True,self.budget)

    def stamp(self,x,y):
        index=(1600*y+x)*4
        self.raw[index:index+4]=bytes([25,100,200,255])

    def test_off_nominal_actual_marker_pixels_determine_centroid_not_signed_coordinates(self):
        self.stamp(8,5);self.stamp(9,5)
        assert self.measure(2,self.actual)=={"0/0":[17,10,2]}
        assert self.measure(0,self.actual)=={}

    def test_duplicate_visible_blob_cannot_create_a_false_temporal_marker(self):
        self.stamp(3,4);self.stamp(4,4);self.stamp(10,10)
        with self.assertRaisesRegex(OwnedFault,"multiple distinct pigment marks"):
            self.measure(2,self.actual)

    def test_a_clipped_marker_is_not_an_observed_endpoint(self):
        self.stamp(1,5);self.stamp(2,5)
        with self.assertRaisesRegex(OwnedFault,"cropped"):
            self.measure(3,self.actual)

    def test_actual_original_and_both_exports_must_agree_on_visible_ink_not_occluder(self):
        paint={"reappearingPaint":[{"id":"uncovered-ink","hiddenFrame":0,"frame":1,"originalPixel":[0,0],
            "pixelIndex":2,"minimumOriginalColorChange":25,"maximumVisibleRgbaError":1}]}
        source_projection=paint_projector(paint,True,self.budget)
        output_projection=paint_projector(paint,False,self.budget)
        hidden=[255,0,0,255]
        visible=[0,255,0,255]
        self.raw[:4]=bytes(hidden)
        original=[{"wp04ReappearingPaintRgba":source_projection(0,self.actual)}]
        self.raw[:4]=bytes(visible)
        original.append({"wp04ReappearingPaintRgba":source_projection(1,self.actual)})
        self.raw[8:12]=bytes(visible)
        apng=[{},{"wp04ReappearingPaintRgba":output_projection(1,self.actual)}]
        ugoira=[{},{"wp04ReappearingPaintRgba":output_projection(1,self.actual)}]
        evidence=compare_reappearing_paint(paint,original,apng,ugoira,self.budget)
        assert evidence[0]["independentOriginalVisibleRgba"]==visible
        assert evidence[0]["independentActualPlaybackRgba"]==visible
        assert evidence[0]["unseenMaterialRecovered"] is False
        self.raw[8:12]=bytes(hidden)
        wrong=[{},{"wp04ReappearingPaintRgba":output_projection(1,self.actual)}]
        with self.assertRaisesRegex(OwnedFault,"not the occluder"):
            compare_reappearing_paint(paint,original,apng,wrong,self.budget)
        with self.assertRaisesRegex(OwnedFault,"not the occluder"):
            compare_reappearing_paint(paint,original,wrong,wrong,self.budget)


    def _controlled_cycle(self):
        # Synthetic independent reader boundary fixture only. Production
        # qualification instead uses authorized raw original capture bytes.
        ref={"reappearingPaint":[],"paintVisibilityCycles":[]}
        local_bases=(0,30)
        for i,k in enumerate(local_bases):
            identity=f"region-{i}"
            ref["reappearingPaint"].append({"id":identity,"region":identity,"originalOccluder":"moving-sheet",
                "hiddenFrame":1,"frame":2,"originalPixel":[k+2,0],"pixelIndex":k+12,
                "minimumOriginalColorChange":50,"maximumVisibleRgbaError":2})
            ref["paintVisibilityCycles"].append({"reappearanceId":identity,"openingFrame":0,"openingOriginalPixel":[k+1,0],
                "openingOutputPixelIndex":k+11,"knownPlatePixelIndex":k+10,"hiddenOutputPixelIndex":k+13,
                "occluderOriginalPixel":[k+3,0],"occluderOutputPixelIndex":k+14,"controlOriginalPixel":[k+4,0],
                "controlOutputPixelIndex":k+15,"maximumReturnRgbaDrift":2,"maximumOccluderRgbaError":2,
                "maximumControlRgbaError":2})
        ink=bytes([15,110,220,255]);sheet=bytes([240,15,20,255]);stable=bytes([40,70,100,255])
        reader=paint_projector(ref,True,self.budget)
        export=paint_projector(ref,False,self.budget)
        def put(index,value):
            self.raw[4*index:4*index+4]=value
        original=[]
        for phase in range(3):
            for k in local_bases:
                put(k+1,ink)
                put(k+2,sheet if phase==1 else ink)
                put(k+3,sheet)
                put(k+4,stable)
            original.append({"wp04ReappearingPaintRgba":reader(phase,self.actual)})
        encoded=[]
        for phase in range(3):
            for k in local_bases:
                put(k+10,ink)
                put(k+11,ink)
                put(k+12,ink)
                put(k+13,sheet)
                put(k+14,sheet)
                put(k+15,stable)
            encoded.append({"wp04ReappearingPaintRgba":export(phase,self.actual)})
        protected={**self.actual,"rgba":bytes(self.raw)}
        return ref,original,encoded,protected

    def test_controlled_paint_must_disappear_behind_original_occluder_then_return_without_touching_other_paint(self):
        from copy import deepcopy

        ref,original,actual,plate=self._controlled_cycle()
        observed=compare_visibility_cycles(ref,original,actual,actual,plate,self.budget)
        assert [row["region"] for row in observed]==["region-0","region-1"]
        assert observed[0]["actualOpeningRgba"]==observed[0]["actualReturnedRgba"]
        assert observed[0]["actualOccluderRgba"]!=observed[0]["actualReturnedRgba"]

        still_visible=deepcopy(actual)
        still_visible[1]["wp04ReappearingPaintRgba"]["cycle/0/hidden"]=observed[0]["actualOpeningRgba"]
        with self.assertRaisesRegex(OwnedFault,"both visibility loss and return"):
            compare_visibility_cycles(ref,original,still_visible,still_visible,plate,self.budget)

        corrupted_control=deepcopy(actual)
        corrupted_control[1]["wp04ReappearingPaintRgba"]["cycle/0/control/1"]=observed[0]["actualOpeningRgba"]
        with self.assertRaisesRegex(OwnedFault,"protected paint must remain byte-stable"):
            compare_visibility_cycles(ref,original,corrupted_control,corrupted_control,plate,self.budget)

        false_original=deepcopy(original)
        false_original[1]["wp04ReappearingPaintRgba"]["cycle/0/hidden"]=observed[0]["actualOpeningRgba"]
        with self.assertRaisesRegex(OwnedFault,"original must really lose"):
            compare_visibility_cycles(ref,false_original,actual,actual,plate,self.budget)
        with self.assertRaisesRegex(OwnedFault,"APNG and Ugoira disagree"):
            compare_visibility_cycles(ref,original,actual,still_visible,plate,self.budget)

    def test_cycle_visibility_stays_in_real_editable_mask_and_untouched_controls_are_outside_it(self):
        ref,_,_,_=self._controlled_cycle()
        mask=bytearray(1600*2400)
        for k in (0,30):
            for i in (11,12,13,14):
                mask[k+i]=255
        validate_visibility_cycle_mask(ref,mask)
        mask[15]=255
        with self.assertRaisesRegex(OwnedFault,"untouched control must be protected"):
            validate_visibility_cycle_mask(ref,mask)
