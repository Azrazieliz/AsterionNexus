"""Private Genesis controller parity. No device or acquired artistic claim."""
import json
from dataclasses import replace
from pathlib import Path
from unittest import TestCase

from asterion.owned.bootstrap_image import image_proposal, radiometric_proposal, verify_image_proposal
from asterion.owned.contracts import OwnedFault
from asterion.owned.illustration_native import drawing_schema
from native.qa.bootstrap_image_emitter import command, compiled, drawing
from test_bootstrap_image import selected


class VisualGenesis(TestCase):
    def test_exact_native_source(self):
        for name, raw in compiled().items():
            self.assertEqual(raw, (Path(__file__).parents[1] / 'native' / 'src' / name).read_bytes())
            self.assertNotIn(b'PROFILE', raw)

    def test_projected_windows_must_fit_complete_brief_and_answer(self):
        spec, profile, assets, args = selected()
        projected = dict(assets, initialImages={'a' * 64: 'png'})
        for role, build in (('E01', image_proposal), ('E02', radiometric_proposal)):
            resource = dict(profile, context_capacity=3, token_capacity=2)
            if role == 'E02':
                resource['physical'] = dict(spectralCount=3, inverse=dict(maximumViews=2, tokenCapacity=2))
            model = replace(spec, profile=role)
            build(model, resource, projected, **args)
            for name, n in [('context_capacity', 1), ('context_capacity', 2), ('token_capacity', 1)]:
                short = dict(resource, **{name: n})
                with self.subTest(role=role, field=name, n=n), self.assertRaises(OwnedFault):
                    build(model, short, projected, **args)
                # A non-production numeric component study remains readable.
                build(model, short, assets, **args)
        resource['physical']['inverse']['tokenCapacity'] = 1
        with self.assertRaises(OwnedFault):
            radiometric_proposal(model, resource, projected, **args)

    def test_analytic_scope_is_explicit(self):
        spec, profile, assets, args = selected()
        command_only = image_proposal(spec, profile, assets, **args)
        self.assertNotIn('drawingFrame', command_only['architecture']['source']['imageProfile'])
        for frame in ('', ' ', 'a' * 257, None, False):
            with self.subTest(frame=frame), self.assertRaises(OwnedFault):
                image_proposal(spec, dict(profile, drawingFrame=frame), assets, **args)
        with self.assertRaises(OwnedFault):
            image_proposal(spec, dict(profile, drawingFrame='frame-a', drawing={'frame': 'frame-b'}), assets, **args)
        proposal = image_proposal(spec, dict(profile, drawing={'frame': 'model-space'}), assets, **args)
        self.assertEqual(proposal['architecture']['source']['imageProfile']['drawingFrame'], 'model-space')
        self.assertEqual(len(verify_image_proposal(proposal, approval_binding=args['approval_binding'])), 8)

    def test_proposal_grammar_matches_native_drawing_without_inventing_a_rig(self):
        from test_native_analytic_drawing import PROFILE
        bounds = ('maximumLabelBytes', 'maximumJoints', 'maximumVariables', 'maximumStations',
                  'maximumMaterials', 'maximumControls', 'maximumCurves', 'maximumPatches', 'maximumLights',
                  'maximumConstraints')
        self.assertEqual(drawing(PROFILE['frame']), drawing_schema({**PROFILE, **dict.fromkeys(bounds, 1 << 20)}))
        self.assertNotIn('variable', json.dumps(command()))
        self.assertIn('variable', json.dumps(drawing(PROFILE['frame'])))
        self.assertEqual({name for item in command()['oneOf'] for name in item['properties']['op']['enum']},
                         {'line', 'move', 'cubic', 'close'})
