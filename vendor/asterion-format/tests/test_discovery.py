import unittest
from asterion.discovery import discover
class Discovery(unittest.TestCase):
    def test_interaction_and_missing_variable(self):
        def row(a,b):return {"inputs":{"width":a,"depth":b},"target":a*b}
        train=[row(2,3),row(2,4),row(4,5)]
        hold=[row(3,6)]
        gap=discover(train,hold,["width"])
        self.assertEqual(gap["conflicts"][0]["distinguishingUnmodeledFields"],["depth"])
        found=discover(train,hold,["width","depth"])
        self.assertEqual(found["operator"]["body"]["op"],"mul")
        self.assertEqual(found["state"],"hypothetical")
        self.assertEqual(discover(train,[{**hold[0],"target":9}],["width","depth"])["state"],"refuted")
