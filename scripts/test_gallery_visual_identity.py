"""Definitive Gallery palette and shared native/Compose resources."""
import re
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET
ROOT=Path(__file__).resolve().parents[1]
FUSION=ROOT/'fusion/src/main'
APP=ROOT/'app/src/main'

class GalleryVisualIdentity(unittest.TestCase):
    def test_exact_published_palette_shared_by_both_rendering_stacks(self):
        palette=ET.parse(APP/'res/values/nexus_palette.xml').getroot()
        xml={x.attrib['name']:x.text for x in palette}
        kt=(FUSION/'java/com/ailm/android/ui/theme/AsterionTheme.kt').read_text()
        roles={'Canvas':'0E1013','Text':'F3F5F6','TextMuted':'BDC8D0','Accent':'C2DFEF'}
        for role,rgb in roles.items():
            self.assertIn(f'val {role} = Color(0xFF{rgb})',kt)
            self.assertEqual(xml['nexus_'+role.lower()],'#'+rgb)
    def test_fonts_are_real_local_resources_with_licenses(self):
        font=FUSION/'res/font'
        for family in ('manrope','inter'):
            for weight in ('regular','bold'):
                data=(font/f'nexus_{family}_{weight}.ttf').read_bytes()
                self.assertIn(data[:4], [b'\x00\x01\x00\x00',b'OTTO'])
                self.assertGreater(len(data),10000)
            tree=ET.parse(font/f'nexus_{family}_family.xml').getroot()
            self.assertEqual(len(tree.findall('font')),2)
            self.assertIn('SIL OPEN FONT LICENSE',(FUSION/f'assets/nexus-font-licenses/{family}-OFL.txt').read_text().upper())
    def test_text_has_wcag_contrast_on_charcoal(self):
        def luminance(rgb):
            v=[int(rgb[i:i+2],16)/255 for i in (0,2,4)]
            v=[x/12.92 if x<=0.04045 else ((x+0.055)/1.055)**2.4 for x in v]
            return sum(x*k for x,k in zip(v,(0.2126,0.7152,0.0722)))
        bg=luminance('0E1013')
        for rgb in ('F3F5F6','BDC8D0','C2DFEF','DDA5AE'):
            self.assertGreaterEqual((luminance(rgb)+.05)/(bg+.05),4.5)

if __name__=='__main__':unittest.main()
