"""Future actual native Motion observation and acquisition regression cases.

Source authored only. Execution needs a separately authorized native build.
These mathematical fixtures do not establish Motion naturalness, empirical
physical accuracy, original corpus acquisition, or product acceptance.
"""
from copy import deepcopy
import unittest

from asterion.knowledge_providers import C,I,G,R,Call,Program,ordinary_contract
from asterion.knowledge_motion_closure import closure_functions,CATEGORIES
from asterion.knowledge_motion_observation import observation_collection_functions
from asterion.knowledge_motion_native_closure_fit import closure_fit_functions
from asterion.owned.knowledge_reconstruction_native import common_functions
from test_knowledge_portable import PortableKnowledgeTests
from test_native_knowledge_reconstruction import policy


def clock(number):
    return {"numerator":number,"denominator":1}


def ledger(start=0,end=1,amount=1,error=0):
    return {"units":"u","frame":"source","storedStart":[start],"storedEnd":[end],
        "storedStartAbsoluteError":[0.0],"storedEndAbsoluteError":[0.0],
        "channels":[{"id":"in","kind":"inflow","intervals":[{"start":clock(0),"end":clock(1),
            "units":"u","frame":"source","quantity":"integrated","status":"known","amount":[amount],"absoluteError":[error]}]}]}


class NativeMotionObservation(unittest.TestCase):
    _seed=PortableKnowledgeTests._seed
    _public=PortableKnowledgeTests._public
    setUp=PortableKnowledgeTests.setUp
    invoke=PortableKnowledgeTests.invoke
    write_fixture=PortableKnowledgeTests.write_fixture

    def test_flux_error_bound_cannot_pass_only_on_a_matching_point_estimate(self):
        functions={};closure_functions(functions)
        rule={"units":"u","frame":"source","absoluteTolerance":.01,"channels":[{"id":"in","kind":"inflow"}]}
        program=Program(R(comparison=Call("motion.closure.conservation",I("/ledger"),C(rule),C(clock(0)),C(clock(1)))),functions)
        self.assertTrue(self.invoke(program,{"ledger":ledger(error=.001)},["comparison"])["comparison"]["passed"])
        self.assertFalse(self.invoke(program,{"ledger":ledger(error=.1)},["comparison"])["comparison"]["passed"])
        with self.assertRaises(Exception):
            self.invoke(program,{"ledger":ledger(error=-.1)},["comparison"])

    def test_actual_native_path_retains_nonconservation_and_unknown_event_crossings(self):
        numerics=policy()["observationNumerics"]
        mechanism={"schema":"asterion.mechanics/1","operation":"observe-path","numericPolicy":"strict-reference-v1",**numerics}
        source={"namespace":"source-fixture","revision":"original-revision","object":"driver-fixture"}
        declaration={"id":"quantity","units":"u","frame":"source","absoluteIntegralTolerance":1e-8,
            "storageExpressions":[{"op":"coordinate","index":0}],
            "channels":[{"id":"in","kind":"inflow","rateExpressions":[{"op":"constant","value":2.0}]}]}
        observer={"schema":"asterion.motion-observation-plan/1","coordinateScope":"receiver-native","source":source,"driver":"d",
            "evidence":["authored-equation"],"ledgers":[declaration],"eventUnits":"event","eventFrame":"source",
            "events":[{"id":"contact","kind":"crossing","expression":{"op":"sub","args":[{"op":"coordinate","index":0},{"op":"constant","value":1.0}]},"activeAtOrBelow":0.0}]}
        state={"previous":{"coordinates":[0.0],"velocity":[3.0]},"current":{"coordinates":[3.0],"velocity":[3.0]},
            "time":0.0,"dt":1.0,"clock":{"start":clock(0),"end":clock(1),"units":"s"},"trajectory":{"interpolation":"linear"},
            "controlReceipts":[{"fields":[{"id":"d","source":source,"nativeDriver":{"period":[1,1]},"observationPlan":observer}]}]}
        def setup(assembly):
            assembly.program("observe",mechanism,ordinary_contract("fixture","actual-observe",state.keys(),["observations"]))
        request={"op":"native.invoke","request":R(operation=C("observe"),revision=C("self"),inputs=I("/state"))}
        result=self.invoke(Program(R(observed=G(request,"/result/observations"))),{"state":state},["observed"],setup=setup)["observed"]
        field=result["fields"][0]
        self.assertEqual(field["ledgers"]["quantity"]["value"]["storedEnd"],[3.0])
        self.assertAlmostEqual(field["ledgers"]["quantity"]["value"]["channels"][0]["intervals"][0]["amount"][0],2.0)
        self.assertTrue(field["events"]["timeline"]["coverageComplete"])
        self.assertFalse(field["events"]["timeline"]["allTransitionsResolved"])
        self.assertNotEqual(field["startStateDigest"],field["endStateDigest"])

    def test_cycle_collection_rejects_missing_intervals_and_added_flow_channels(self):
        source={"namespace":"A","revision":"one","object":"d"}
        value=ledger();wrapped={"units":"u","frame":"source","status":"known","value":value,"sourceLaw":{"actual":"same"}}
        part={"source":source,"driver":"d","clock":{"start":clock(0),"end":clock(1),"units":"s"},
            "startStateDigest":"a","endStateDigest":"b","ledgers":{"quantity":wrapped},"events":None}
        frames=[{"integration":{"observations":{"fields":[part]}}}]
        program=Program(R(measured=Call("motion.observation.collect",I("/frames"),I("/source"))),observation_collection_functions())
        self.assertEqual(self.invoke(program,{"frames":frames,"source":source},["measured"])["measured"]["ledgers"]["byDriver"]["d"]["quantity"]["value"],value)
        with self.assertRaises(Exception):
            self.invoke(program,{"frames":frames+[{}],"source":source},["measured"])
        following=deepcopy(part);following.update(startStateDigest="b",endStateDigest="c",clock={"start":clock(1),"end":clock(2),"units":"s"})
        following["ledgers"]["quantity"]["value"]["channels"].append({"id":"unaccounted","kind":"sink","intervals":[]})
        with self.assertRaises(Exception):
            self.invoke(program,{"frames":frames+[{"integration":{"observations":{"fields":[following]}}}],"source":source},["measured"])

    def test_all_nine_categories_need_actual_independent_work_observations(self):
        p=policy();functions={**common_functions(p,"K06"),**closure_fit_functions(p)}
        rows=[]
        for partition,work in [("fit","work-A"),("selection","work-B")]:
            for category in sorted(CATEGORIES):
                operator="phase" if category=="phase" else "conservation" if category=="conservation" else "events" if category=="events" else "numeric" if category in ("pose","velocity","opacity") else "exact"
                rule={"id":category,"category":category,"operator":operator,"units":"u","frame":"source","selector":"/observed","applicability":C(True)}
                value=0.0 if operator=="phase" else [] if operator=="events" else [1.0]
                if operator in ("phase","events"):rule["modulus"]=1.0
                if operator=="events":rule.update(keyPaths=["/id"],phasePath="/phase")
                observed={"value":value,"units":"u","frame":"source","status":"known"}
                observation={"clock":{"start":clock(0),"end":clock(1),"units":"s"},"start":{"observed":observed},"end":{"observed":deepcopy(observed)}}
                binding={"requirement":category,"startPath":"/start/"+category,"endPath":"/end/"+category}
                source_binding={"startPath":"/start/observed","endPath":"/end/observed"}
                if operator=="conservation":
                    rule.update(ledgerSelector="/quantity",channels=[{"id":"in","kind":"inflow"}])
                    observation["quantity"]={"value":ledger(),"units":"u","frame":"source","status":"known"}
                    binding={"requirement":category,"ledgerPath":"/ledgers/byDriver/d/quantity"};source_binding={"ledgerPath":"/quantity"}
                rows.append({"requirement":rule,"observation":observation,"observationBinding":binding,"sourceBinding":source_binding,
                    "sourceWork":work,"partition":partition,"sourceRoots":[work],"extraction":{"kind":"actual-original-or-signed-native-measurement"}})
        program=Program(R(closure=Call("motion.acquire.closure",I("/rows"))),functions)
        fitted=self.invoke(program,{"rows":rows},["closure"])["closure"]
        self.assertEqual({row["category"] for row in fitted["requirements"]},CATEGORIES)
        self.assertFalse(fitted["acquisition"]["independentProductionAcceptance"])
        with self.assertRaises(Exception):
            self.invoke(program,{"rows":[row for row in rows if row["requirement"]["category"]!="material"]},["closure"])
        forged=deepcopy(rows);forged[0]["requirement"]["applicability"]=C(False)
        with self.assertRaises(Exception):
            self.invoke(program,{"rows":forged},["closure"])
