#!/bin/zsh
cd "${0:A:h}" || exit 1
echo '맥북이 깨어 있는 동안 포켓4를 감지합니다. 수집 중 인터넷이 잠시 끊깁니다.'
echo '종료하려면 중지.command를 열어 주세요.'
if launchctl print "gui/$UID/local.pocketmac.collect" >/dev/null 2>&1; then
  launchctl kickstart "gui/$UID/local.pocketmac.collect"
  exit $?
fi
exec /usr/bin/python3 -B pocket.py
