"""Optional verified copy over a preconfigured SSH connection."""
from pathlib import Path
import hashlib, json, os, re, shlex, subprocess, sys, time

REMOTE = """
import hashlib,os,pathlib,shutil,sys,tempfile
folder,name,sha,length,action=sys.argv[1:]
os.umask(0o077)
root=pathlib.Path.home()/folder
if not root.is_dir():sys.exit(2)
directory=root/sha
directory.mkdir(exist_ok=True)
if directory.is_symlink():sys.exit(3)
target=directory/name
length=int(length)
def verify(file):
    if file.is_symlink() or file.stat().st_size!=length:sys.exit(4)
    h=hashlib.sha256()
    with file.open('rb') as src:
        for b in iter(lambda:src.read(1048576),b''):h.update(b)
    if h.hexdigest()!=sha:sys.exit(5)
if target.exists():verify(target)
elif shutil.disk_usage(root).free<120000000000+length:sys.exit(6)
elif action=='check':print('send');sys.exit(0)
else:
    with tempfile.NamedTemporaryFile(dir=directory,suffix='.part') as f:
        remaining=length
        while remaining:
            data=sys.stdin.buffer.read(min(1048576,remaining))
            if not data:sys.exit(7)
            f.write(data)
            remaining-=len(data)
        f.flush()
        os.fsync(f.fileno())
        verify(pathlib.Path(f.name))
        os.link(f.name,target)
    verify(target)
print(sha)
"""

def sync(p):
    cfg=p.STATE/'forward.json'
    if not cfg.is_file() or p.camera() or not p.address():return
    options=json.loads(cfg.read_text())
    folder=options['folder']
    if not re.fullmatch(r'Movies/[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*',folder):raise ValueError()
    if 'wrapper' in options:
        cmd=[str(Path(options['wrapper']).expanduser())]
    else:
        host=options['host']
        if not re.fullmatch('[a-zA-Z0-9][a-zA-Z0-9._-]*',host):raise ValueError()
        cmd=['/usr/bin/ssh','-oBatchMode=yes','-oStrictHostKeyChecking=yes','-oConnectTimeout=8',host]
    receipts=p.STATE/'verified'
    receipts.mkdir(exist_ok=True)
    for f in sorted(p.DEST.glob('DJI_*_D.MP4')):
        if f.is_symlink() or not f.is_file() or not re.fullmatch(r'DJI_[0-9]{14}_[0-9]{4,6}_D[.]MP4',f.name):continue
        if f.name<=p.BASE or p.camera():continue
        st=f.stat()
        identity=hashlib.sha256(cfg.read_bytes()+str((st.st_ino,st.st_size,st.st_mtime_ns)).encode()).hexdigest()
        receipt=receipts/(f.name+'.json')
        if receipt.exists() and receipt.read_text().startswith(identity+' '):continue
        sha=p.digest(f)
        def call(action,src=None):
            remote=shlex.join(['python3','-c',REMOTE,folder,f.name,sha,str(st.st_size),action])
            return subprocess.run(cmd+[remote],stdin=src or subprocess.DEVNULL,stdout=subprocess.PIPE,
                stderr=subprocess.DEVNULL,timeout=1800 if src else 120,check=True).stdout.decode().strip()
        result=call('check')
        if result=='send':
            with f.open('rb') as src:result=call('put',src)
        if result!=sha:raise ValueError('원격 파일 검증 실패')
        receipt.write_text(identity+' '+sha)
        p.log('맥미니 SHA-256 일치',f.name,st.st_size)

def worker(p,stop):
    while not stop.exists() and not p.stopping:
        try:sync(p)
        except Exception as exc:p.log('맥미니 전송 보류',type(exc).__name__)
        for _ in range(30):
            if stop.exists() or p.stopping:return
            time.sleep(1)
