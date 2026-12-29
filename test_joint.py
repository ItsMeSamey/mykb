"""Run with the training dependencies and PicoAgent's src on PYTHONPATH."""
import random
import sqlite3
import struct
import tempfile
import unittest
import zlib
from pathlib import Path
import numpy as np

from joint_data import history, jitter, reservoir


class JointDataTest(unittest.TestCase):
    def test_jitter(self):
        a = jitter('zorvanel',np.random.default_rng(0))
        b = jitter('zorvanel',np.random.default_rng(1))
        self.assertEqual((65,), a.shape)
        self.assertTrue(np.isfinite(a).all() and a[-1] > 0)
        self.assertFalse(np.array_equal(a,b))
        np.testing.assert_allclose([a[0],a[32]], [1.5,2], atol=.6)
        np.testing.assert_allclose([a[31],a[63]], [8.5,1], atol=.6)

    def test_archive(self):
        from train_joint import replay
        with tempfile.TemporaryDirectory() as temp:
            source = Path(temp)/'training.sqlite'
            db = sqlite3.connect(source)
            db.execute('CREATE TABLE history(id INTEGER PRIMARY KEY,kind TEXT,token TEXT UNIQUE,payload BLOB)')
            def write(kind, value):
                raw = value.encode()
                compressed = struct.pack('>I',len(raw))+zlib.compress(raw)
                db.execute('INSERT INTO history(kind,payload) VALUES (?,?)',(kind,compressed))
            write('phone','word\ton my way\twayy\t2\nword\tMeet Zorvanel\t\t1')
            write('desktop','swipe\thello\thelp\t'+'0 '*64+'380')
            write('phone','feedback\tceiling\tseeing\t.99\tfalse')
            write('desktop','feedback\thelo\thello\t1')
            write('desktop-features','word\tignore this\t\t1')
            db.commit()
            db.close()
            self.assertEqual(5,len(list(history(source))))
            words, errors, strokes, pairs = replay(source,30,random.Random(7),{'way'})
            self.assertIn('zorvanel',words)
            self.assertEqual([('wayy','way'),('ceiling','ceiling'),('helo','hello')],errors)
            self.assertEqual([(('on','my'),'way')],pairs)
            self.assertAlmostEqual(.38,strokes[0][2][64],places=5)

    def test_reservoir(self):
        rows = reservoir(range(200),10,random.Random(0))
        self.assertEqual(len(set(rows)),10)
        self.assertGreater(max(rows),100)

    def test_joint_gradients(self):
        import torch
        from train_joint import assets, Joint, batch
        network = Joint(assets)
        words = ['hello','good','zorvanel','world','today','meet','great']
        rows = batch(16, [(('how','are'),'you')],words,[('helo','hello')],
                     [('zorvanel','hello',jitter('zorvanel',np.random.default_rng(4)))],
                     random.Random(3),np.random.default_rng(4))
        losses = network.losses(*rows)
        self.assertEqual({'correction','swipe','prefix','next'},set(losses))
        sum(losses.values()).backward()
        for head in [network.key,network.typed,network.gesture,network.lm]:
            self.assertTrue(all(p.grad is not None and torch.isfinite(p.grad).all() for p in head.parameters()))
            self.assertGreater(next(head.parameters()).grad.abs().sum(),0)


if __name__=='__main__':
    unittest.main()
