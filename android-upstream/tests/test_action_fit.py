"""Check the ActionForge track against the pinned upstream fitter, using synthetic SMPL arrays."""
import json, os, sys, tempfile, unittest
from pathlib import Path
import numpy as np
from fixture import build
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from studio import upstream_fit, write_bvh

class ActionTest(unittest.TestCase):
    def test_walk(self):
        source=Path(os.environ['EASYMOCAP_SOURCE']).resolve()
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            _,model=build(source,root)
            data=[np.array(f['joints']) for f in json.loads(Path(__file__).with_name('walk.json').read_text())['frames']]
            layer,params,fit,rest=upstream_fit(model,data,source)
            self.assertEqual(fit.shape,(24,25,3))
            self.assertTrue(np.isfinite(fit).all())
            self.assertEqual(write_bvh(root/'walk.bvh',layer,params,rest,12),24)
