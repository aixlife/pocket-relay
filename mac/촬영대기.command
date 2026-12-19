#!/bin/zsh
cd "${0:A:h}" || exit 1
echo '포켓4를 켜고 바로 촬영하세요. 연결 중에는 맥북 인터넷이 잠시 끊깁니다.'
echo '촬영 상태를 확인한 뒤 녹화가 끝나면 한 번 수집하고 종료합니다.'
exec /usr/bin/python3 -B pocket.py --once --wait-recording
