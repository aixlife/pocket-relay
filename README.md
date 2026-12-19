# Pocket Relay

![MIT](https://img.shields.io/badge/license-MIT-blue) ![Android](https://img.shields.io/badge/Android-13%2B-green) ![macOS](https://img.shields.io/badge/receiver-macOS-black) ![Status](https://img.shields.io/badge/status-experimental-orange)

DJI Osmo Pocket 4에서 촬영을 마치면 갤럭시가 새 MP4를 가져옵니다. 일반 Wi-Fi로 돌아오면 Tailscale을 통해 지정한 Mac 한 대로 원본을 보내고 SHA-256을 대조합니다. 카메라와 휴대폰의 원본은 자동 삭제하지 않습니다.

## 팀원이 처음 사용할 때

1. 이 저장소 전체를 받아 Mac에서 Codex로 폴더를 엽니다. [설치 스킬](skills/pocket-relay/SKILL.md)을 열어 그 절차대로 설정을 요청하세요. 반복 사용하려면 사용자 승인 후 해당 스킬 폴더만 Codex의 개인 스킬 폴더에 설치하고 프로젝트는 별도로 보관하세요.
2. 갤럭시와 Mac을 같은 Tailscale 네트워크에 연결합니다. Mac은 켜진 상태로 여유 공간이 **120GB + 받을 파일 크기** 이상이어야 합니다. 각자 카메라 한 대, 휴대폰 한 대, 별도 수신 Mac 한 대를 사용합니다. 한 Mac에 여러 폰을 동시에 연결하는 구성은 지원하지 않습니다.
3. 카메라에서 짧은 기준 영상을 하나 찍고 촬영을 끝냅니다. 카메라를 끈 뒤 메모리카드를 Mac에 연결하세요. 최초 설정 시 카드에서 파일명이 가장 뒤인 DJI MP4까지 제외하고 그 이후 파일만 수집합니다. **기준 영상은 카드에 남겨 두세요.** 기존 영상은 별도로 백업하세요.
4. 아래 절차로 생성한 앱 두 개를 같은 폰에 설치합니다. Tailscale 앱별 예외에는 **포켓 전송 시험**만 넣습니다. **포켓 업로드**는 VPN을 사용해야 합니다. 카드를 안전하게 분리해 카메라에 다시 넣습니다.
5. Mac 수신기를 시작합니다. 새 테스트 영상을 찍고 촬영을 끝낸 뒤 갤럭시에서 **포켓 전송 시험 → 새 영상 수집 시작**을 누릅니다. 주변 기기와 카메라 연결을 승인하세요. Mac의 홈 폴더 아래 `Movies/PocketRelay/inbox`에서 원본을 확인한 뒤 **자동 수집 · 재부팅 후 복원**을 켭니다.

수집 앱을 끄려면 자동 수집 스위치를 끕니다. 진행 중이거나 이미 대기 중인 전송은 계속될 수 있습니다. Mac 수신기는 실행한 터미널에서 Control+C로 종료합니다.

## 전송 전에 알아둘 점

- 휴대폰이 잠겨 있어도 동작하도록 설계했습니다. 촬영 중이거나 상태를 확인하지 못하면 보류합니다. 촬영 대기 상태를 네 차례 확인하고 파일 크기가 1.5초 간격으로 같은지 검사합니다. 촬영 중 다시 녹화를 시작하는 경우까지 무조건 보호한다고 보장하지 않습니다.
- 모바일 데이터에서는 촬영본별 첫 화면 사진이 최대 256KiB까지 자동 전송됩니다. 원본은 비과금 Wi-Fi를 기다립니다. **5G·LTE로 원본 한 개 보내기**는 데이터 요금이 발생할 수 있습니다. 사진 전송을 원하지 않으면 모바일 데이터 연결 상태에서 사용하지 마세요.
- 앱은 카메라 Wi-Fi로 잠시 전환합니다. DJI Mimo와 동시에 연결하지 마세요. 최신 목록 한 페이지를 넘는 촬영, 카메라 시계 변경, 카드 교체, 절전 정책에 따라 누락·지연될 수 있습니다. 원본 백업을 따로 유지하세요.
- 기존 시험 환경에서 갤럭시 S24 Ultra가 같은 26MB 영상을 다시 받은 세 회차는 감지부터 저장까지 10.40~10.61초였습니다. 새 촬영본의 앞선 측정은 16.10초였습니다. Mac 전송 시간은 별도입니다. 팀용 빌드의 다른 기기와 Windows 환경은 미검증입니다.

## 설치 담당자용

Mac에 Python 3.10 이상, JDK 17, Gradle 8.14.3, Android SDK 36 및 플랫폼 도구, Tailscale 앱이 필요합니다. JAVA_HOME과 ANDROID_HOME을 지정하세요. GRADLE 환경 변수로 실행 파일 경로를 지정할 수 있습니다. 아래 값은 예시이며 각 장치의 실제 값으로 바꾸세요.

```sh
python3 relay.py build --camera OsmoPocket4-DEMO --mac 100.64.0.2 --dcim "/Volumes/CARD/DCIM"
```

블루투스 이름과 카메라 Wi-Fi 이름이 같은 모델을 대상으로 합니다. 두 APK는 개인 설정이 포함된 개발용입니다. 외부에 올리지 마세요. 승인된 휴대폰 한 대만 연결된 상태에서 처음 설치합니다.

```sh
adb install .private/build/upload/outputs/apk/debug/upload-debug.apk
adb install .private/build/outputs/apk/debug/PocketRelay-debug.apk
python3 relay.py receive --phone 100.64.0.3
```

기본 수신기는 15분 동안 새 연결을 받습니다. 계속 받으려면 마지막 명령에 `--serve`를 추가합니다. 자동 시작은 등록하지 않습니다. 시작 시 휴대폰이 온라인이어야 합니다. Tailscale 앱 경로는 `/Applications/Tailscale.app`이며 TCP 38471을 씁니다. 공용 포트 개방은 필요 없습니다.

재빌드에는 같은 Mac의 서명키와 `.private/profile.json`, 처음 사용한 카드가 필요합니다. 같은 설정과 서명을 확인한 경우에만 두 앱 모두 `adb install -r`로 업데이트하세요. 기존 앱을 삭제하면 대기 중인 파일이 사라질 수 있습니다. 카메라나 Mac을 교체할 때는 대기 영상 백업 후 별도 폴더에서 시작하세요. 기존 설정을 저장소에 복사하지 마세요.

수신 파일은 해시 이름의 폴더에 보관됩니다. 아래 명령에 수신한 파일의 실제 경로를 넣으세요.

```sh
python3 relay.py verify --file "/path/to/inbox/<sha256>/<filename>.MP4"
python3 -B -m unittest test_relay
python3 -B -m unittest discover -s receiver
```

## 권리와 기여

비공식 실험용 프로젝트입니다. DJI와 제휴하거나 승인을 받은 제품이 아닙니다. 모델명과 상표는 각 권리자에게 귀속됩니다. 본인 소유 또는 허가받은 장비와 콘텐츠에만 사용하세요. 데이터 손실·전송 비용에 유의하세요. 무보증 조건은 [MIT 라이선스](LICENSE), 외부 코드 고지는 [출처 안내](NOTICE.md)에 있습니다. [기여 방법](CONTRIBUTING.md)과 [보안 및 권리 신고](SECURITY.md)를 먼저 확인해 주세요.
