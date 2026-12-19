#!/bin/zsh
set -eu
cd "${0:A:h}"
umask 077
state="$HOME/Library/Application Support/PocketMac"
label=local.pocketmac.collect
plist="$HOME/Library/LaunchAgents/$label.plist"
if [[ -e "$plist" ]]; then echo '이미 시작 항목이 있습니다.'; exit 1; fi
mkdir -p "$HOME/Library/LaunchAgents" "$state/runner"
for item in PocketRead PocketLink.app Return; do codesign --verify "$item"; done
cp -R PocketRead PocketLink.app Return pocket.py forward.py "$state/runner/"
/usr/bin/python3 -B - "$plist" "$label" "$state" <<'PY'
import sys,plistlib,pathlib
file,label,folder=sys.argv[1:]
root=pathlib.Path(folder)
with open(file,'xb') as f:
    plistlib.dump(dict(Label=label,ProgramArguments=['/usr/bin/python3','-B',str(root/'runner/pocket.py')],
        RunAtLoad=True,StandardErrorPath=str(root/'runner-errors.log'),
        EnvironmentVariables=dict(PATH='/usr/bin:/bin:/usr/sbin:/sbin')),f)
PY
plutil -lint "$plist"
launchctl bootstrap "gui/$UID" "$plist"
echo '로그인 자동 감지를 등록했습니다.'
