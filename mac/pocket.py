"""Local Pocket 4 watcher. No phone or remote upload."""
import fcntl, hashlib, ipaddress, json, os, re, shutil, signal, subprocess, sys
import tempfile, time, uuid, threading
import forward
from pathlib import Path

ROOT = Path(__file__).resolve().parent
DEST = Path.home() / 'Movies' / 'Pocket4' / 'Mac'
STATE = Path.home() / 'Library' / 'Application Support' / 'PocketMac'
CONFIG=STATE/'camera.json'
def settings():
    if not CONFIG.exists():return '', '', 0, ''
    data=json.loads(CONFIG.read_text())
    if not re.fullmatch(r'OsmoPocket4-[A-Za-z0-9]+',data['camera']) or not re.fullmatch(r'DJI_[0-9]{14}_[0-9]{4,6}_D[.]MP4',data['baseline']) or not re.fullmatch(r'DJI_[0-9]{3}',data['directory']) or int(data['bytes'])<=0:
        raise ValueError('카메라 설정 확인 필요')
    return data['camera'],data['baseline'],int(data['bytes']),data['directory']
CAM,BASE,SIZE,DIRECTORY=settings()
NETWORK = ipaddress.ip_network('192.168.2.0/24')
STOP = STATE / 'stop'
now = time.monotonic
start = now()
stopping = False
continuous = '--once' not in sys.argv

def log(*parts):
    line = time.strftime('%H:%M:%S') + (' +%.3f ' % (now()-start)) + ' '.join(map(str,parts))
    print(line,flush=True)
    with (STATE/'events.log').open('a') as f:
        f.write(line+'\n')

def command(*args,timeout=4):
    try:
        return subprocess.run(args,timeout=timeout,stdin=subprocess.DEVNULL,
            capture_output=True,text=True,errors='replace').stdout.strip()
    except subprocess.TimeoutExpired:
        return ''

def address():
    return command('ipconfig','getifaddr','en0',timeout=1)

def camera():
    try:return ipaddress.ip_address(address()) in NETWORK
    except ValueError:return False

def internet():
    return command('curl','-q','-s','--max-time','2','-o','/dev/null','-w','%{http_code}',
        'https://www.apple.com/library/test/success.html',timeout=3)=='200'

def original():
    if camera() or not address():raise RuntimeError('기존 Wi-Fi 연결을 확인하세요.')
    visible=command(ROOT/'Return')
    if visible and visible!=CAM:return visible
    saved=[s.strip() for s in command('networksetup','-listpreferredwirelessnetworks','en0').splitlines()[1:]]
    # If macOS hides the current SSID, require a confirmed saved network.
    match=(STATE/'return-id')
    if match.exists():
        confirmed=match.read_text().strip()
        if saved and saved[0]!=CAM and confirmed==network_id(saved[0]):return saved[0]
        route=router_id()
        if route and (STATE/'router-id').exists() and (STATE/'router-id').read_text()==route:
            for saved_name in saved[:8]:
                if saved_name!=CAM and network_id(saved_name)==confirmed:return saved_name
    selected=command('osascript','-e','choose from list (items 1 thru -1 of paragraphs of (do shell script "networksetup -listpreferredwirelessnetworks en0 | tail -n +2 | sed -e \'s/^[[:space:]]*//\'")) with prompt "지금 연결되어 있고 촬영본 수집 후 복귀할 Wi-Fi를 선택하세요."','-e','if result is not false then return item 1 of result',timeout=90)
    if selected not in saved or selected==CAM:raise RuntimeError('복귀할 Wi-Fi 미선택')
    match.write_text(network_id(selected))
    (STATE/'router-id').write_text(router_id())
    return selected

def router_id():
    gw=command('ipconfig','getoption','en0','router')
    if not gw:return ''
    mac=re.search(r' at ([a-fA-F0-9:]{11,17}) on en0',command('arp','-n',gw))
    return hashlib.sha256(mac[1].encode()).hexdigest() if mac else ''

def network_id(name):
    gateway=command('ipconfig','getoption','en0','router')
    return hashlib.sha256((name+'|'+gateway).encode()).hexdigest()

def request(name):
    return subprocess.Popen(['networksetup','-setairportnetwork','en0',name],
        stdin=subprocess.DEVNULL,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)

def finish(p):
    if p and p.poll() is None:
        p.terminate()
        try:p.wait(1)
        except subprocess.TimeoutExpired:p.kill();p.wait()

def restore(home,prior,online,prior_id):
    t=now()
    log('인터넷 복귀 시작')
    if camera():command(ROOT/'Return','leave-camera',timeout=2)
    p=None
    try:
        for attempt in range(2):
            if address()!=prior:p=request(home)
            until=now()+18
            while now()<until:
                local=address()
                if local and not camera() and (local==prior or network_id(home)==prior_id):
                    if not online or internet():
                        log('인터넷 응답 확인' if online else '기존 망 복귀',round(now()-t,3))
                        return
                time.sleep(.3)
            finish(p)
        raise RuntimeError('원래 Wi-Fi 복귀 확인 실패 · 연결을 확인하세요.')
    finally:finish(p)

def url(store,path):
    if store not in (0,1) or not re.fullmatch(r'DCIM/DJI_[0-9]{3}/DJI_[0-9]{14}_[0-9]{4,6}_D[.]MP4',path):
        raise ValueError('목록 경로 확인 필요')
    return 'http://192.168.2.1/v2?storage=%d&path=%s'%(store,path)

HTTP=['curl','-q','--noproxy','*','--interface','en0','--connect-timeout','1','-fsS']
def size(link):
    headers=command(*HTTP,'--max-time','2','-I',link,timeout=3)
    m=re.search(r'(?im)^Content-Length:\s*([0-9]+)\s*$',headers)
    return int(m[1]) if m and re.match(r'HTTP/\S+ 200\b',headers) else -1

def digest(file):
    h=hashlib.sha256()
    with file.open('rb') as f:
        for data in iter(lambda:f.read(1048576),b''):h.update(data)
    return h.hexdigest()

def candidates(lines):
    result={}
    for row in lines.splitlines():
        storage,path,n=row.split('\t')
        link=url(int(storage),path)
        key=path.split('/')[-1]
        if key<=BASE:continue
        if key in result and result[key]!=(link,int(n)):raise ValueError('동명 원본이 여러 개입니다.')
        result[key]=(link,int(n))
    return sorted(result.items())

def save(name,link,amount,deadline):
    target=DEST/name
    if not 0<=amount<4294967296:raise RuntimeError('목록 용량 범위를 벗어나 보류합니다.')
    if target.exists() and amount and target.stat().st_size==amount:return False
    measured=size(link)
    if measured<0 and 'storage=' in link:
        link=link.replace('storage=0','storage=1') if 'storage=0' in link else link.replace('storage=1','storage=0')
        measured=size(link)
    # The manifest size is a UInt32. Check the full HTTP length before and after transfer.
    if measured<=0 or measured % (1<<32)!=amount:raise RuntimeError('목록과 원본 크기가 달라 보류합니다.')
    amount=measured
    if target.exists():
        if target.stat().st_size!=amount:raise RuntimeError('동명 파일 크기 불일치 · 덮어쓰기 중단')
        return False
    if shutil.disk_usage(DEST).free < 100_000_000_000 + amount:raise RuntimeError('저장 공간 부족')
    time.sleep(1.5)
    if size(link)!=amount:raise RuntimeError('파일 크기가 바뀌어 보류합니다.')
    remaining=int(deadline-now())
    if remaining<3:raise RuntimeError('복귀 시간 확보를 위해 다음 회차로 보류합니다.')
    temp=DEST/('.'+uuid.uuid4().hex+'.part')
    t=now()
    try:
        subprocess.run([*HTTP,'--max-time',str(remaining),'--max-filesize',str(amount),'-o',temp,link],
                       check=True,timeout=remaining+1,stderr=subprocess.DEVNULL)
        elapsed=now()-t
        if temp.stat().st_size!=amount or size(link)!=amount:raise RuntimeError('수신 전후 크기 불일치')
        with temp.open('rb') as f:os.fsync(f.fileno())
        os.link(temp,target)
        log('저장',name,amount,round(elapsed,3),'초',round(amount/elapsed/1e6,2),'MB/s')
    finally:
        if temp.exists():temp.unlink()
    return True

def collect(deadline,files):
    anchor='DCIM/'+DIRECTORY+'/'+BASE
    for attempt in range(3):
        if any(size(url(s,anchor))==SIZE for s in [1,0]):break
        time.sleep(.3)
    else:raise RuntimeError('카메라 기준 원본 확인 실패')
    log('카메라 원본 응답 확인 · 촬영 상태 확인 시작')
    transition=None
    for attempt in range(1 if continuous else 2):
        args=[ROOT/'PocketRead']
        if '--wait-recording' in sys.argv:args.append('--wait-recording')
        elif continuous:args.append('--continuous')
        with tempfile.TemporaryDirectory(dir=STATE) as folder:
            status=Path(folder)/'status'
            with status.open('w') as stream, subprocess.Popen(args,stdout=subprocess.PIPE,stderr=stream,text=True) as r:
                index=0
                until=now()+(7215 if continuous else 63)
                try:
                    while True:
                        try:
                            output,_=r.communicate(timeout=.2)
                            done=True
                        except subprocess.TimeoutExpired:
                            done=False
                        events=status.read_text().split('\n')[:-1]
                        for event in events[index:]:
                            fields=event.split()
                            if fields[0]=='BUSY':
                                log('촬영 중 감지 · 목록 조회와 저장 대기')
                                transition=None
                            elif fields[0]=='TRANSITION':
                                transition=tuple(map(float,fields[1:]))
                                log('촬영 대기 상태 전환 감지',*transition)
                            elif fields[0]=='IDLE':log('연속 대기 상태 확인',fields[2],'구간')
                        index=len(events)
                        if done:break
                        if (stopping or STOP.exists()) and not any(e.startswith('IDLE ') for e in events):
                            return 'stop'
                        if now()>until:raise RuntimeError('상태 확인 시간 초과')
                finally:
                    finish(r)
        if continuous:deadline=now()+600
        elif transition:deadline=max(deadline,now()+20)
        if continuous or r.returncode not in (2,3,4) or attempt or deadline-now()<15:break
        log('목록 재확인',r.returncode)
        time.sleep(.35)
    if r.returncode in (10,11):
        log('촬영 중 · 보류' if r.returncode==10 else '촬영 상태 미확인 · 보류')
        return 'busy'
    if r.returncode:
        log('목록 실패',r.returncode)
        return 'retry'
    items=candidates(output)
    log('목록 확인',len(output.splitlines()),'기준 이후',len(items))
    for name,(link,n) in items:
        if stopping or STOP.exists():break
        if save(name,link,n,deadline):
            files.append(DEST/name)
            if transition:
                stamp=time.time()
                log('첫 대기 신호 및 마지막 촬영 신호부터 저장까지(초)',*[round(stamp-v,3) for v in reversed(transition)])
        elif not continuous:log('이미 저장된 파일 건너뜀',name,n)
    return 'stored' if files else 'empty'

def passive(seconds):
    # The helper exits on detection without connecting, waking or pairing.
    with tempfile.TemporaryDirectory(dir=STATE) as folder:
        ctrl=Path(folder)
        (ctrl/'scan-only').touch()
        events=ctrl/'ble'
        subprocess.run(['open','-gn','--stdout',events,'--stderr','/dev/null',ROOT/'PocketLink.app','--args',CAM,ctrl],check=True)
        try:
            start_scan=None
            end=now()+seconds+5
            while not stopping and not STOP.exists() and now()<end:
                signals=events.read_text().splitlines() if events.exists() else []
                if 'TARGET' in signals:return True
                if any(x.startswith('BLE unavailable') or x=='TIMEOUT' for x in signals):break
                if 'SCAN' in signals:
                    if start_scan is None:start_scan=now()
                    if now()-start_scan>=seconds:return False
                time.sleep(.25)
            return None
        finally:(ctrl/'stop').touch()

def armed_cycle():
    latch=STATE/'used-presence'
    if latch.exists():
        log('재접속 차단 · 신호 소실 대기')
        missing=0
        while not stopping and not STOP.exists():
            found=passive(10)
            missing=missing+1 if found is False else 0
            if missing>=2:
                latch.unlink()
                log('신호 소실 확인 · 다음 감지 대기')
                break
            if found is not False:
                for _ in range(6):
                    if stopping or STOP.exists():return 'stop'
                    time.sleep(1)
    if stopping or STOP.exists():return 'stop'
    if passive(600) is not True:return 'absent'
    if stopping or STOP.exists():return 'stop'
    latch.touch(exist_ok=False)
    log('새 신호 확인 · 이번 연결 한 번만 허용')
    return cycle(original(),12)

def cycle(home,scan_seconds):
    global start
    start=now()
    files=[]
    prior=address()
    prior_id=network_id(home)
    if not prior or camera():raise RuntimeError('Wi-Fi 확인 필요')
    online=internet()
    with tempfile.TemporaryDirectory(prefix='camera-',dir=STATE) as path:
        ctrl=Path(path)
        events=ctrl/'ble'
        switched=False
        try:
            subprocess.run(['open','-gn','--stdout',events,'--stderr','/dev/null',ROOT/'PocketLink.app',
                            '--args',CAM,ctrl],check=True)
            log('블루투스 감지 대기')
            end=now()+scan_seconds
            seen=set()
            while now()<end:
                if stopping or STOP.exists():return 'stop'
                lines=events.read_text().splitlines() if events.exists() else []
                for signal_name in lines:
                    if signal_name in seen:continue
                    seen.add(signal_name)
                    if signal_name=='TARGET':
                        start=now()
                        end=start+60
                        log('포켓4 감지')
                    elif signal_name=='APPROVE_ON_CAMERA':log('포켓4에서 연결을 승인해 주세요')
                    elif signal_name in ('APPROVED','PAIRED'):log('블루투스 승인 확인')
                    elif continuous and signal_name=='PAIR_NOT_CONFIRMED' and 'PAIR_STATE [0, 3]' in seen and 'APPROVE_ON_CAMERA' not in seen:
                        log('카메라 연결 미확정(0,3) · Wi-Fi 유지')
                        return 'unconfirmed'
                    elif signal_name in ('NOT_APPROVED','PAIR_NOT_CONFIRMED') or signal_name.startswith('BLE unavailable'):
                        raise RuntimeError('카메라 승인 또는 블루투스 권한을 확인하세요.')
                    elif signal_name.startswith('DISCONNECTED'):return 'absent'
                if 'AP_READY' in seen:break
                time.sleep(.1)
            else:return 'absent'
            if network_id(home)!=prior_id or address()!=prior:raise RuntimeError('기존 네트워크가 변경됐습니다.')
            log('카메라 Wi-Fi 요청')
            switched=True
            t=now()
            reported=set()
            (ctrl/'connect').touch()
            while not camera():
                if stopping or STOP.exists():return 'stop'
                for event in events.read_text().splitlines():
                    if event=='REDACTED':
                        raise RuntimeError('PocketLink에서 Wi-Fi 이름을 읽을 수 없습니다. 위치 권한을 확인하세요.')
                    if event in ('NO_TARGET','SCAN_ERROR'):
                        log('포켓4 무선 검색 실패')
                        return 'retry'
                    if event.startswith('ASSOC_ERROR '):
                        log('연결 오류',event.split()[-1])
                        return 'retry'
                    if event in ('CACHE_HIT','FOUND','ASSOCIATING','ASSOCIATED') and event not in reported:
                        reported.add(event)
                        log({'CACHE_HIT':'최근 검색 결과 사용','FOUND':'카메라 검색 완료','ASSOCIATING':'직접 연결 시작','ASSOCIATED':'무선 연결 승인'}[event])
                if now()-t>32:
                    log('카메라 Wi-Fi 연결 시간 초과')
                    return 'retry'
                time.sleep(.15)
            log('카메라 Wi-Fi 연결',round(now()-t,3))
            result=collect(t+53,files)
        finally:
            (ctrl/'stop').touch()
            if switched:
                time.sleep(.25)
                restore(home,prior,online,prior_id)
            for file in files:
                log('저장 확인',file.name,file.stat().st_size,digest(file))
        return result

def halt(*args):
    global stopping
    stopping=True

def main():
    os.umask(0o077)
    STATE.mkdir(parents=True,exist_ok=True)
    DEST.mkdir(parents=True,exist_ok=True)
    if '--stop' in sys.argv:
        STOP.touch()
        print('중지 요청 · 진행 중인 파일과 Wi-Fi 복귀를 마치면 종료합니다.')
        return
    if not CAM:raise RuntimeError('먼저 카메라 기준 파일을 설정하세요.')
    lock=(STATE/'active.lock').open('a')
    try:fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
    except BlockingIOError:raise RuntimeError('이미 수집하고 있습니다.')
    STOP.unlink(missing_ok=True)
    for sig in (signal.SIGINT,signal.SIGTERM,signal.SIGHUP):signal.signal(sig,halt)
    if continuous and (STATE/'forward.json').exists():
        threading.Thread(target=forward.worker,args=(sys.modules[__name__],STOP),daemon=True).start()
    failures=0
    for attempt in range(1 if '--once' in sys.argv else 1000000):
        if stopping or STOP.exists():break
        try:
            result=armed_cycle() if continuous else cycle(original(),120)
        except (RuntimeError,subprocess.SubprocessError,OSError,ValueError) as err:
            if not continuous:raise
            log('안전 보류',str(err) if isinstance(err,RuntimeError) else type(err).__name__)
            result='retry'
        log('회차 종료',result)
        if result=='retry':
            failures+=1
            if not continuous:raise RuntimeError('연결 또는 목록 확인 실패')
            if failures>=2:log('연속 오류 · 5분 후 다시 확인')
        elif result!='absent':
            failures=0
        if '--once' in sys.argv or result=='stop':break
        delay={'unconfirmed':0,'busy':4,'absent':2,'empty':0,'retry':300 if failures>=2 else 12,'stored':8}[result]
        for _ in range(delay):
            if stopping or STOP.exists():return
            time.sleep(1)

if __name__=='__main__':
    try:main()
    except Exception as e:
        log('중단',str(e) if isinstance(e,RuntimeError) else type(e).__name__)
        sys.exit(1)
