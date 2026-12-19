import hashlib, pathlib, socket, tempfile, threading, unittest
from unittest.mock import patch
import receive

class Transfer(unittest.TestCase):
    def test_resume(self):
        with tempfile.TemporaryDirectory() as tmp, receive.Server(('127.0.0.1',0),receive.Receiver) as server:
            server.root=pathlib.Path(tmp)
            server.peer='127.0.0.1'
            self.assertFalse(server.verify_request(None,('127.0.0.2',1)))
            thread=threading.Thread(target=server.serve_forever,daemon=True)
            thread.start()
            self.addCleanup(thread.join,2)
            self.addCleanup(server.shutdown)
            a,b=b'a'*receive.BLOCK,b'end'
            sha=lambda data: hashlib.sha256(data).hexdigest().encode()
            name=b'DJI_20000101000000_0001_D.MP4'
            disk=patch.object(receive.shutil,'disk_usage',return_value=type('Space',(),{'free':200_000_000_000})())
            disk.start()
            self.addCleanup(disk.stop)
            header=name+b' '+str(len(a+b)).encode()+b' '+sha(a+b)+b'\n'
            def connect(line=header):
                sock=socket.create_connection(server.server_address,3)
                f=sock.makefile('rwb')
                sock.close()
                f.write(line)
                f.flush()
                return f
            with patch.object(receive,'space',return_value=False),connect() as f:
                self.assertEqual(f.readline(),b'LIMIT\n')
            with connect() as f:
                self.assertEqual(f.readline(),b'0\n')
                f.write(sha(a)+b'\n'+a)
                f.flush()
                self.assertEqual(int(f.readline()),len(a))
            with connect() as f:
                self.assertEqual(int(f.readline()),len(a))
                f.write(sha(a)+b'\n'+b)
                f.flush()
                self.assertEqual(f.readline(),b'RETRY\n')
            with connect() as f:
                self.assertEqual(int(f.readline()),len(a))
                f.write(sha(b)+b'\n'+b)
                f.flush()
                self.assertEqual(int(f.readline()),len(a+b))
                self.assertEqual(f.readline(),b'OK\n')
            with connect() as f:
                self.assertEqual(f.readline(),b'OK\n')
            self.assertEqual(len(list(server.root.rglob('*.MP4'))),1)
            with connect(name+b' 4294967297 '+sha(b)+b'\n') as f:
                self.assertEqual(f.readline(),b'0\n')
            preview=b'PREVIEW_20000101000000_0001.jpg'
            with connect(preview+b' 262145 '+sha(b)+b'\n') as f:
                self.assertEqual(f.readline(),b'LIMIT\n')
            with connect(preview+b' 3 '+sha(b)+b'\n') as f:
                self.assertEqual(f.readline(),b'0\n')
                f.write(sha(b)+b'\n'+b)
                f.flush()
                self.assertEqual(f.readline(),b'3\n')
                self.assertEqual(f.readline(),b'OK\n')
            self.assertEqual((server.root/'previews'/sha(b).decode()/preview.decode()).read_bytes(),b)
            server.shutdown()
            thread.join(2)

if __name__=='__main__':unittest.main()
