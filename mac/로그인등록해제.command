#!/bin/zsh
set -eu
cd "${0:A:h}"
label=local.pocketmac.collect
plist="$HOME/Library/LaunchAgents/$label.plist"
state="$HOME/Library/Application Support/PocketMac"
[[ -f "$plist" && "$(plutil -extract ProgramArguments.2 raw "$plist")" == "$state/runner/pocket.py" ]] || { echo '등록된 PocketMac 항목이 없습니다.'; exit 1; }
/usr/bin/python3 -B pocket.py --stop
for i in {1..660}; do
  if ! launchctl print "gui/$UID/$label" 2>/dev/null | grep -q 'state = running'; then break; fi
  sleep 1
done
if launchctl print "gui/$UID/$label" 2>/dev/null | grep -q 'state = running'; then echo '복귀가 끝난 뒤 다시 실행하세요.'; exit 1; fi
if launchctl print "gui/$UID/$label" >/dev/null 2>&1; then launchctl bootout "gui/$UID/$label"; fi
mv "$plist" "$state/$label.$(date +%s).disabled"
echo '자동 감지 등록을 해제했습니다. 저장한 영상은 유지됩니다.'
