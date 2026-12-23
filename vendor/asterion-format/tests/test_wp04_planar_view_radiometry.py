"""Future measured-view photometric support and evidence-separation fixtures."""
import unittest

from asterion.owned.animation_material_registration_native import _calibrate_registered_color, _filtered_paint
from asterion.owned.animation_view_radiometry import correct_premultiplied, fit_view_radiometry, to_linear, to_srgb, validate_radiometry
from asterion.owned.contracts import Budget, OwnedFault


class PlanarViewRadiometry(unittest.TestCase):
    def setUp(self):
        self.policy=validate_radiometry({"schema":"asterion.native-linear-material-appearance-transfer-policy/1",
            "maximumSamples":256,"minimumFitSamples":32,"minimumCheckSamples":8,"maximumGainRatio":3.,
            "maximumLinearOffset":0.15,"maximumFitResidual":0.04,"maximumCheckResidual":0.04,
            "minimumChannelSpan":0.10,"maximumExtrapolation":0.02})
        self.budget=Budget(1<<20,1<<22,1<<20)

    def test_reserved_color_observations_and_unobserved_channel_ranges(self):
        def pair(i,partition):
            source=(0.12+i*0.006,0.13+i*0.006,0.16+i*0.006)
            return partition,source,tuple(g*v+b for g,b,v in zip((1.3,1.2,0.8),(0.04,0.03,0.02),source,strict=True))
        learning=[pair(i,"fit") for i in range(64)]
        checks=[pair(i,"check") for i in range(8,56,2)]
        model=fit_view_radiometry(learning+checks,self.policy,self.budget)
        assert model["fitSamples"]==64 and model["reservedCheckSamples"]==24
        assert model["maximumCheckedLinearError"]<1.e-12
        a=0.5
        source=(0.25,0.28,0.32)
        corrected=correct_premultiplied(tuple(v*a for v in source)+(a,),model)
        expected=tuple((2.*to_srgb(g*v+b)-1.)*a for g,b,v in zip((1.3,1.2,0.8),(0.04,0.03,0.02),source,strict=True))
        assert all(abs(p-q)<1.e-12 for p,q in zip(corrected,expected+(a,),strict=True))
        assert correct_premultiplied((0.05,0.5,0.5,1.),model) is None
        wrong=[(kind,x,tuple(min(0.99,v+0.12) for v in y)) for kind,x,y in checks]
        with self.assertRaises(OwnedFault):
            fit_view_radiometry(learning+wrong,self.policy,self.budget)
        assert self.budget.reservations==0

    def test_actual_registered_capture_pixels_calibrate_before_inference(self):
        import numpy as np
        extent=24
        source=np.zeros((extent,extent,4),dtype=np.uint8)
        reference=np.zeros((extent,extent,4),dtype=np.uint8)
        source[:,:,3]=reference[:,:,3]=255
        model_gain=(1.34,1.12,0.81)
        bias=(0.03,0.02,0.01)
        for y in range(extent):
            for x in range(extent):
                for i,(g,b) in enumerate(zip(model_gain,bias,strict=True)):
                    raw=52+(19*x+17*y+7*i)%113
                    source[y,x,i]=raw
                    reference[y,x,i]=round(255.*to_srgb(g*to_linear(raw/255.)+b))
        material={"sourceRect":[0,0,extent,extent],"registrationRect":[0,0,extent,extent],
            "captureRect":[0,0,extent,extent],"channels":4,"maximumTapContrast":0.5,
            "registrationPolicy":{"radiometry":self.policy}}
        transform=lambda point:point
        fitted=_calibrate_registered_color(reference,source,None,material,transform,self.budget)
        old=_filtered_paint(source,(12,10),material["captureRect"],4,0.5)
        barycentric=_filtered_paint(source,(12,10),material["captureRect"],4,0.5,linear=True)
        improved=correct_premultiplied(barycentric,fitted)
        target=tuple(int(c)/127.5-1. for c in reference[10,12,:3])
        assert max(abs(p-q) for p,q in zip(improved[:3],target,strict=True))<0.015
        assert max(abs(p-q) for p,q in zip(old[:3],target,strict=True))>0.04
        assert fitted["reservedCheckSamples"]>=8 and self.budget.reservations==0
