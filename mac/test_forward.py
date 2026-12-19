import hashlib, os, pathlib, subprocess, sys, tempfile, unittest
from forward import REMOTE

class Receiver(unittest.TestCase):
    def test_receipts(self):
        with tempfile.TemporaryDirectory() as d:
            inbox=pathlib.Path(d)/'Movies'/'inbox'
            inbox.mkdir(parents=True)
            data=b'unit-test-payload'
            sha=hashlib.sha256(data).hexdigest()
            name='DJI_20270101000000_0001_D.MP4'
            def call(action,payload=b''):
                script='import shutil\nfrom types import SimpleNamespace\nshutil.disk_usage=lambda _:SimpleNamespace(free=150000000000)\n'+REMOTE
                return subprocess.run([sys.executable,'-c',script,'Movies/inbox',name,sha,str(len(data)),action],
                    input=payload,capture_output=True,env=dict(os.environ,HOME=d))
            self.assertEqual(call('check').stdout.strip(),b'send')
            self.assertNotEqual(call('put',data[:3]).returncode,0)
            self.assertNotEqual(call('put',b'x'*len(data)).returncode,0)
            self.assertFalse(list((inbox/sha).iterdir()))
            self.assertEqual(call('put',data).stdout.strip().decode(),sha)
            self.assertEqual(call('check').stdout.strip().decode(),sha)
            self.assertEqual(len(list((inbox/sha).iterdir())),1)
            self.assertEqual((inbox/sha/name).read_bytes(),data)
