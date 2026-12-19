import hashlib
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
import relay


class Setup(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.dcim = self.root / "DCIM"
        self.folder = self.dcim / "DJI_002"
        self.folder.mkdir(parents=True)
        self.args = SimpleNamespace(camera="OsmoPocket4-DEMO", mac="100.64.0.2", dcim=self.dcim)
        self.private = self.root / "private"

    def test_baseline(self):
        with self.assertRaises(ValueError):
            relay.reference(self.dcim)
        first = self.folder / "DJI_20000101000000_0001_D.MP4"
        first.write_bytes(b"test")
        self.assertEqual(relay.profile(self.args, self.private), first)
        (self.folder / "DJI_20000101010000_0002_D.MP4").write_bytes(b"more")
        self.assertEqual(relay.profile(self.args, self.private), first)
        first.write_bytes(b"changed")
        with self.assertRaises(ValueError):
            relay.profile(self.args, self.private)
        self.args.mac = "100.64.0.3"
        with self.assertRaises(ValueError):
            relay.profile(self.args, self.private)

    def test_addresses(self):
        for address in ("127.0.0.1", "0.0.0.0", "example.org", "192.168.0.1"):
            with self.assertRaises(ValueError):
                relay.address(address)

    def test_verify(self):
        path = self.root / hashlib.sha256(b"test").hexdigest() / "sample"
        path.parent.mkdir()
        path.write_bytes(b"test")
        relay.verify(path)
        path.write_bytes(b"bad")
        with self.assertRaises(ValueError):
            relay.verify(path)
