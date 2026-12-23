"""Future native action-equation qualification; strictly not executed code-only."""
import math
import unittest

from asterion.knowledge_providers import Call, I, Program, R
from asterion.owned.mechanical_contact_binding import binding_functions
from asterion.owned.spatial_action_constraints_native import constraint_functions
import test_knowledge_portable as portable_fixtures


class SpatialActionConstraintSource(unittest.TestCase):
    _seed = portable_fixtures.PortableKnowledgeTests._seed
    _public = portable_fixtures.PortableKnowledgeTests._public
    setUp = portable_fixtures.PortableKnowledgeTests.setUp
    invoke = portable_fixtures.PortableKnowledgeTests.invoke
    write_fixture = portable_fixtures.PortableKnowledgeTests.write_fixture

    def test_shared_dyadic_anchor_weights_are_exact(self):
        program = Program(R(anchor=Call("spatial.action.anchor", I("/anchor"))), constraint_functions())
        for weights, denominator, expected in (([2,1,1],4,[0.5,0.25,0.25]),
                ([0,4,0],4,[0.0,1.0,0.0]), ([1, (1<<31)-1,0],1<<31,[2**-31,1-2**-31,0.0])):
            with self.subTest(weights=weights, denominator=denominator):
                value = self.invoke(program, {"anchor":{"component":"arm","triangle":0,
                    "weights":weights,"denominator":denominator}}, ["anchor"])["anchor"]
                self.assertEqual(value["barycentric"], expected)

    def test_exact_owned_window_drives_real_metric_constraint_with_signed_margin(self):
        time = lambda n: {"numerator": n, "denominator": 1}
        geometry = {"triangles": [{"source": {"component": name, "triangle": 0},
                                    "vertices": [3*i+j for j in range(3)], "thickness":0}
                                   for i,name in enumerate(("arm", "target"))], "vertices": [
            {"position": [({"op":"coordinate","index":0} if i == 0 else {"op":"constant","value":0.}),
                          {"op":"constant","value":float(j == 1)},{"op":"constant","value":float(j == 2)}]}
            for i in range(2) for j in range(3)]}
        anchor = lambda name: {"component":name,"triangle":0,"weights":[2,1,1],"denominator":4}
        action={"id":"hold-within","kind":"hold","actor":anchor("arm"),"target":anchor("target"),
                "distance":{"nearMetres":0.75,"farMetres":2.},
                "window":{"start":time(1),"end":time(2)},
                "solverConstraint":{"schema":"asterion.spatial-distance-solver-authority/1","marginMetres":0.25,"residualScale":1.}}
        programs=[{"id":"pose-action-graph","schema":"asterion.spatial-anchor-action-program/1","actions":[action],"precedence":[]}]
        program=Program(R(result=Call("spatial.action.step-constraints",I("/geometry"),I("/programs"),I("/left"),I("/right"))),
                        {**binding_functions(),**constraint_functions()})
        args={"geometry":geometry,"programs":programs,"left":time(1),"right":time(2)}
        [constraint]=self.invoke(program,args,["result"])["result"]
        assert constraint["kind"]=="nonnegative" and constraint["friction"] is None
        def direct(node,position,clock=0.):
            op=node["op"]
            if op=="coordinate":
                assert node["index"]==0
                return position
            if op=="time":
                return clock
            if op=="constant":
                return node["value"]
            values=[direct(value,position,clock) for value in node["args"]]
            if op=="add":
                return sum(values)
            if op=="sub":
                return values[0]-values[1]
            if op=="div":
                return values[0]/values[1]
            if op=="sqrt":
                return math.sqrt(values[0])
            if op=="neg":
                return -values[0]
            assert op=="mul"
            return values[0]*values[1]
        assert direct(constraint["expression"],0.5)==0.
        assert direct(constraint["expression"],0.25)>0.
        assert direct(constraint["expression"],0.75)<0.
        assert self.invoke(program,{**args,"left":time(0),"right":time(1)},["result"])["result"]==[]

        # Actual expression at physical timestamps; neither action
        # requires the final distance throughout its approach window.
        for kind,loose,checks in (
            ("approach",3.,[(1.,2.5,True),(1.5,1.75,True),(2.,0.6,False),(2.,0.45,True)]),
            ("separate",0.25,[(1.,0.5,True),(1.5,1.,False),(2.,2.1,False),(2.,2.5,True)]),
        ):
            action["kind"]=kind
            action["solverConstraint"]["looseMetres"]=loose
            [constraint]=self.invoke(program,args,["result"])["result"]
            for clock,distance,inside in checks:
                assert (direct(constraint["expression"],distance,clock)>=0.) is inside
        action["solverConstraint"]=None
        action["facing"]={"schema":"asterion.native-spatial-facing/1","mode":"aligned",
                          "minimumCosine":0.9,
                          "solverAuthority":{"schema":"asterion.native-spatial-facing-solver-authority/1",
                                             "marginCosine":0.01,"residualScale":1.}}
        [constraint]=self.invoke(program,args,["result"])["result"]
        assert constraint["id"].startswith("spatial-facing/") and constraint["unit"]=="1"
        assert direct(constraint["expression"],0.2)>0.
        action["facing"]["mode"]="opposed"
        [constraint]=self.invoke(program,args,["result"])["result"]
        assert direct(constraint["expression"],0.2)<0.
