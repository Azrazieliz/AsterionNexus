"""Contract checks for the actual wider and masked acquisition templates."""
import unittest
from export_nexus_e08_acquisition import templates,STAGE,spec_profile
class E08Acquisition(unittest.TestCase):
    def test_exact_pyramid_transfer(self):
        full,raw=templates()
        a,z=raw['architecture'],full['architecture']
        shared={n for n in z['parameters'] if n.startswith(('parameter/stages.','parameter/projections.'))}
        self.assertEqual(set(a['parameters'])-shared,{'parameter/masked_prediction.weight','parameter/masked_prediction.bias'})
        self.assertTrue(shared)
        for name in shared:self.assertEqual(a['parameters'][name],z['parameters'][name])
        raw_graph=a['programs'][STAGE];perception=z['programs']['perception']
        self.assertEqual(raw_graph['inputs']['image'],perception['inputs']['image'])
        self.assertTrue(shared <= set(perception['parameters']))
        self.assertEqual(raw['stages'][0]['objectives'],[dict(output='prediction',kind='mse',target='target',validity='valid',weight=1)])
    def test_wide_uses_only_observed_2d(self):
        full,_=templates();graph=full['architecture']['programs']['perception']
        self.assertEqual(graph['inputs']['image']['shape'],[1,3,64,64])
        self.assertNotIn('depth_variance',graph['outputs'])
        self.assertNotIn('variance',graph['outputs'])
        self.assertNotIn('relative_inverse_depth',graph['outputs'])
        mask=next(n for n in graph['nodes'] if n['id']==graph['outputs']['mask_logits'])
        self.assertEqual(mask['shape'],[1,8,32,32])
        self.assertEqual(len(full['stages'][0]['objectives']),6)
if __name__=='__main__':unittest.main()
