"""Single-peer Tailscale receiver. Default to one bounded test window."""
import hashlib, ipaddress, json, os, pathlib, re, shutil, socketserver, subprocess, sys, time

P=pathlib.Path
TS='/Applications/Tailscale.app/Contents/MacOS/Tailscale'
net=ipaddress.ip_network('100.64.0.0/10')
BLOCK=4*1024*1024
os.umask(0o077)

def digest(path):
    h=hashlib.sha256()
    with path.open('rb') as f:
        for part in iter(lambda:f.read(1048576),b''): h.update(part)
    return h.hexdigest()

def space(root,remaining):
    return shutil.disk_usage(root).free>=120_000_000_000+remaining

class Receiver(socketserver.StreamRequestHandler):
    timeout=12
    def answer(self,msg):
        self.wfile.write((str(msg)+'\n').encode())
    def handle(self):
        try:
            header=self.rfile.readline(240).decode('ascii').strip()
            match=re.fullmatch(r'(DJI_\d{14}_\d{4,6}_D\.MP4|PREVIEW_\d{14}_\d{4,6}\.jpg) (\d{1,15}) ([a-f0-9]{64})',header)
            if not match: return self.answer('INVALID')
            name,size,sha=match.groups()
            size=int(size)
            if size<=0: return self.answer('INVALID')
            root=self.server.root
            if name.startswith('PREVIEW_'):
                if size>256*1024: return self.answer('LIMIT')
                root=root/'previews'
                if root.is_symlink(): return self.answer('INVALID')
                root.mkdir(exist_ok=True,mode=0o700)
            folder=root/sha
            if folder.is_symlink(): return self.answer('INVALID')
            folder.mkdir(exist_ok=True,mode=0o700)
            dest=folder/name
            tmp=folder/'incoming.part'
            if dest.exists():
                if dest.stat().st_size==size and digest(dest)==sha:
                    print('duplicate',name,flush=True)
                    return self.answer('OK')
                return self.answer('CONFLICT')
            offset=tmp.stat().st_size if tmp.exists() else 0
            if offset!=size and offset%BLOCK:
                tmp.rename(folder/('interrupted-'+str(time.time_ns())))
                offset=0
            if offset>size or not space(self.server.root,size-offset): return self.answer('LIMIT')
            print('offset',offset,name,flush=True)
            self.answer(offset)
            with tmp.open('ab') as f:
                while offset<size:
                    count=min(BLOCK,size-offset)
                    expected=self.rfile.readline(66).strip()
                    data=self.rfile.read(count)
                    if len(data)!=count or hashlib.sha256(data).hexdigest().encode()!=expected: return self.answer('RETRY')
                    if shutil.disk_usage(folder).free<120_000_000_000+count: return self.answer('LIMIT')
                    f.write(data)
                    f.flush()
                    os.fsync(f.fileno())
                    offset+=count
                    self.answer(offset)
            if digest(tmp)!=sha:
                tmp.rename(folder/('invalid-'+str(time.time_ns())))
                return self.answer('HASH')
            os.link(tmp,dest)
            tmp.unlink()
            print('verified',name,size,sha,flush=True)
            self.answer('OK')
        except (ConnectionError,TimeoutError,UnicodeError): return

class Server(socketserver.TCPServer):
    allow_reuse_address=True
    def verify_request(self,request,address):
        return address[0]==self.peer

if __name__=='__main__':
    phone=str(ipaddress.IPv4Address(sys.argv[1]))
    state=json.loads(subprocess.check_output([TS,'status','--json'],timeout=8))
    local=next(i for i in state['Self']['TailscaleIPs'] if ipaddress.ip_address(i) in net)
    if not any(phone in p['TailscaleIPs'] and p['Online'] and p['OS'].lower()=='android' for p in state['Peer'].values()):
        sys.exit('Phone offline')
    root=P.home()/'Movies/PocketRelay/inbox'
    if root.resolve()!=root or not root.is_dir(): sys.exit('Missing inbox')
    with Server((local,38471),Receiver) as server:
        server.peer=phone
        server.root=root
        server.timeout=3
        deadline=time.monotonic()+900
        continuous=sys.argv[2:]==['--serve']
        print('ready service' if continuous else 'ready 900s',flush=True)
        while continuous or time.monotonic()<deadline: server.handle_request()
