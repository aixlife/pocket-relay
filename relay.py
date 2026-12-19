"""Build a private camera/phone pair or run the single-phone receiver."""
import argparse
import hashlib
import json
import ipaddress
import os
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parent
NETWORK = ipaddress.ip_network("100.64.0.0/10")


def address(value):
    if ipaddress.IPv4Address(value) not in NETWORK:
        raise ValueError("Tailscale IPv4 주소를 확인하세요.")
    return value


def reference(dcim):
    files = [p for p in dcim.glob("*/*") if p.is_file() and not p.is_symlink()
             and not p.parent.is_symlink() and re.fullmatch(r"DJI_[0-9]{3}", p.parent.name)
             and re.fullmatch(r"DJI_[0-9]{14}_[0-9]{4,6}_D[.]MP4", p.name)]
    if not files:
        raise ValueError("DCIM에 촬영을 끝낸 기준 영상이 한 개 이상 필요합니다.")
    latest = max(files, key=lambda p: p.name)
    if latest.stat().st_size <= 0 or sum(p.name == latest.name for p in files) != 1:
        raise ValueError("기준 파일이 비어 있거나 중복됩니다.")
    return latest


def profile(args, private):
    if not re.fullmatch(r"OsmoPocket4-[A-Za-z0-9_-]{1,20}", args.camera):
        raise ValueError("블루투스 이름을 확인하세요.")
    address(args.mac)
    private.mkdir(mode=0o700, parents=True, exist_ok=True)
    config = private / "profile.json"
    if config.exists():
        saved = json.loads(config.read_text(encoding="utf-8"))
        if saved["camera"] != args.camera or saved["mac"] != args.mac:
            raise ValueError("다른 카메라나 수신 주소입니다. 별도 작업 폴더를 사용하세요.")
        folder, name = saved["folder"], saved["name"]
        if not re.fullmatch(r"DJI_[0-9]{3}", folder) or not re.fullmatch(r"DJI_[0-9]{14}_[0-9]{4,6}_D[.]MP4", name):
            raise ValueError("기준 파일 정보가 올바르지 않습니다.")
        ref = args.dcim / folder / name
        if not ref.is_file() or ref.is_symlink() or ref.parent.is_symlink() or ref.stat().st_size != saved["size"]:
            raise ValueError("기존 카드의 기준 원본을 확인하세요.")
    else:
        ref = reference(args.dcim)
        with config.open("x", encoding="utf-8") as stream:
            json.dump(dict(camera=args.camera, mac=args.mac, folder=ref.parent.name,
                           name=ref.name, size=ref.stat().st_size), stream)
    return ref


def build(args):
    ref = profile(args, ROOT / ".private")
    env = dict(os.environ, RELAY_CAMERA=args.camera, RELAY_MAC=args.mac,
               RELAY_FOLDER=ref.parent.name, RELAY_SIZE=str(ref.stat().st_size))
    build_dir = ROOT / ".private" / "build"
    assets = build_dir / "private-assets"
    assets.mkdir(parents=True, exist_ok=True)
    (assets / "baseline.txt").write_text(ref.name + "\n", encoding="ascii")
    subprocess.run([os.environ.get("GRADLE", "gradle"), "--max-workers=2",
                    "-PoutDir=" + str(build_dir), ":assembleDebug", ":upload:assembleDebug"],
                   cwd=ROOT / "android", env=env, check=True)
    for folder in (build_dir / "upload", build_dir):
        apk, = (folder / "outputs/apk/debug").glob("*.apk")
        print(apk.relative_to(ROOT))


def verify(path):
    if path.is_symlink() or not path.is_file() or path.stat().st_size == 0:
        raise ValueError("비어 있지 않은 일반 파일을 선택하세요.")
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1048576), b""):
            digest.update(block)
    if digest.hexdigest() != path.parent.name:
        raise ValueError("수신 폴더의 SHA-256과 파일이 일치하지 않습니다.")
    print("SHA-256 일치", path.stat().st_size, "바이트")


def main():
    os.umask(0o077)
    cli = argparse.ArgumentParser(description=__doc__)
    commands = cli.add_subparsers(dest="command", required=True)
    commands.add_parser("verify").add_argument("--file", type=Path, required=True)
    b = commands.add_parser("build")
    b.add_argument("--camera", required=True)
    b.add_argument("--mac", required=True)
    b.add_argument("--dcim", type=Path, required=True)
    r = commands.add_parser("receive")
    r.add_argument("--phone", required=True)
    r.add_argument("--serve", action="store_true")
    args = cli.parse_args()
    if args.command == "verify":
        verify(args.file)
    elif args.command == "build":
        build(args)
    else:
        phone = address(args.phone)
        inbox = Path.home() / "Movies/PocketRelay/inbox"
        if inbox.resolve() != inbox:
            raise ValueError("심볼릭 링크가 없는 저장 위치가 필요합니다.")
        inbox.mkdir(mode=0o700, parents=True, exist_ok=True)
        subprocess.run([sys.executable, "-I", "-B", str(ROOT / "receiver/receive.py"), phone]
                       + (["--serve"] if args.serve else []), check=True)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
