import unittest
from asterion.engine import Environment
from asterion.store import Package
from asterion.simulation import simulate
class Simulation(unittest.TestCase):
    def test_state_replay_and_causal_spread(self):
        with Package("samples/packages/Cells.asterion") as p:
            env=Environment(p)
            a=simulate(env,"Cells/system",5,history=True)
            b=simulate(env,"Cells/system",5)
            self.assertEqual(a["trajectory"],b["trajectory"])
            self.assertEqual([i for i,v in enumerate(a["history"][1]) if v],[14,16])
            self.assertEqual([i for i,v in enumerate(a["history"][2]) if v],[13,17])
    def test_rig_rest_and_deformation(self):
        from asterion.rig import pose
        with Package("samples/packages/Array.astk") as p:
            env=Environment(p)
            rest=pose(env,"Array/joints",0)
            bent=pose(env,"Array/joints",8)
            self.assertEqual(rest["vertices"],p.object("carrier")["value"]["vertices"])
            self.assertEqual(rest["faces"],bent["faces"])
            self.assertNotEqual(rest["vertices"][-1],bent["vertices"][-1])
