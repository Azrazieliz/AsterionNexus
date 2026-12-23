"""Future independent fixtures for E04 original planar ownership recovery."""
import unittest

from asterion.owned.animation_visibility_raster import raster_visible_ownership
from asterion.owned.contracts import Budget, OwnedFault


def layer(name,depth,lo,hi,opacity=1.):
    x0,y0=lo;x1,y1=hi
    return {"id":name,"layer":depth,"opacity":opacity,"points":[{"position":p}
            for p in ([x0,y0],[x1,y0],[x1,y1],[x0,y1])],"faces":[[0,1,2],[0,2,3]]}


class GeometryVisibility(unittest.TestCase):
    def test_exact_owner_depth_alpha_and_shared_edges(self):
        import numpy as np
        rgba=np.full((7,11,4),255,dtype=np.uint8)
        rgba[0,0,3]=0
        layers=[layer("cloth",1,[0,0],[10,6]),layer("veil",2,[2,2],[4,4],0.5),
                layer("other-equal-depth",1,[5,2],[6,4]),layer("cover",4,[8.25,2],[9.75,4]),
                layer("transparent",99,[7,0],[7.75,6],0.)]
        artwork={"schema":"asterion.artwork-motion/1","regions":layers}
        budget=Budget(1<<20,1<<20,1<<20)
        result,held=raster_visible_ownership(artwork,"cloth",[0,0,11,7],rgba,budget)
        def observed(x,y):
            return bool(result[y*11+x])
        assert observed(1,1) and observed(6,0)
        assert observed(7,3) and observed(8,3) and observed(10,3)  # transparent or fractional-edge out-of-face
        assert not observed(9,3)  # higher opaque face
        assert not observed(2,2) and not observed(4,4)  # translucent cover is not direct cloth
        assert not observed(5,2) and not observed(6,4)  # conflicting independent depth roles
        assert not observed(0,0)  # alpha disagrees with geometric candidate
        assert observed(3,5) and observed(0,6)
        assert held==77 and budget.reservations==77

    def test_degenerate_or_missing_owner_cannot_manufacture_a_mask(self):
        import numpy as np
        original=np.full((5,5,4),255,dtype=np.uint8)
        budget=Budget(1<<20,1<<20,1<<20)
        invalid=layer("cloth",1,[0,0],[3,0])
        with self.assertRaises(OwnedFault):
            raster_visible_ownership({"schema":"asterion.artwork-motion/1","regions":[invalid]},
                "cloth",[0,0,5,5],original,budget)
        different=layer("other",1,[0,0],[4,4])
        with self.assertRaises(OwnedFault):
            raster_visible_ownership({"schema":"asterion.artwork-motion/1","regions":[different]},
                "cloth",[0,0,5,5],original,budget)
        assert budget.reservations==0
