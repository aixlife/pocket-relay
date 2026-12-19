"""First-run camera selection. Device-specific data stays outside the checkout."""
from pathlib import Path
import json, os, re, subprocess, tempfile
import pocket as p

def dialog(script):
    return subprocess.check_output(['osascript','-e',script],text=True).strip()

def baseline(file, camera):
    if not re.fullmatch(r'OsmoPocket4-[A-Za-z0-9]+',camera):
        raise ValueError('포켓4 Wi-Fi 이름을 확인하세요.')
    if not re.fullmatch(r'DJI_[0-9]{14}_[0-9]{4,6}_D[.]MP4',file.name) or not re.fullmatch(r'DJI_[0-9]{3}',file.parent.name) or file.parent.parent.name!='DCIM' or file.stat().st_size<=0:
        raise ValueError('카드의 DCIM 폴더에서 기준 영상을 선택하세요.')
    return dict(camera=camera,directory=file.parent.name,baseline=file.name,bytes=file.stat().st_size)

def main():
    os.umask(0o077)
    p.STATE.mkdir(parents=True,exist_ok=True)
    if not p.CONFIG.exists():
        camera=dialog('text returned of (display dialog "포켓4의 Wi-Fi 이름을 입력하세요. 비밀번호는 입력하지 마세요." default answer "OsmoPocket4-")')
        file=Path(dialog('POSIX path of (choose file with prompt "메모리카드에서 수집 기준이 될 마지막 촬영본을 선택하세요.")'))
        config=baseline(file,camera)
        with p.CONFIG.open('x') as f:json.dump(config,f)
    else:camera=p.CAM
    with tempfile.TemporaryDirectory(dir=p.STATE) as folder:
        path=Path(folder)
        (path/'permission').touch()
        result=path/'result'
        subprocess.run(['open','-nW','--stdout',result,p.ROOT/'PocketLink.app','--args',camera,path],check=True,timeout=130)
        if not result.exists() or 'GRANTED' not in result.read_text():
            raise SystemExit('설정에서 PocketLink 위치 권한을 확인한 뒤 다시 실행하세요.')
    print('설정 완료. 카드를 카메라에 다시 넣고 한 번 가져오기로 확인하세요.')

if __name__=='__main__':main()
