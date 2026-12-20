# HUD-Project (`Casper-S9-HUD`)

현대 캐스퍼 일렉트릭(Gen5W / `Casper_EV_Open` / HMG-API) 전용 **초저지연 갤럭시 S9 AMOLED HUD 수신 디스플레이** 프로젝트입니다.  
AndroidX/Material 의존성을 완전히 배제한 순수 Kotlin + Canvas 앱(초경량 APK)과 ADB 경량화·복구 스크립트, 발신 프로토콜 규격, `Casper_EV_Open` 연동 문서, PC용 Python 시뮬레이터를 포함합니다.

## 주요 기능

- **50:50 듀얼 스플릿 순수 AMOLED UI (`#000000`)**: 반투명 유리 박스·외곽 프레임 없이 전면 유리 반사 잔상을 최소화
- **4종 컬러 테마 프리셋** (`SharedPreferences` 저장, 화면 탭 제어 바에서 원터치 순환):
  1. `1.럭셔리` (`LUXURY ELEGANCE`) — 웜 골드 `#E6C88A` & 크리스탈 화이트 `#F5F5F7`
  2. `2.다이나믹` (`HIGH-TECH DYNAMIC`) — 일렉트릭 시안 `#00E5FF`, 이탤릭 속도 `#70F3FF`, **듀얼 곡선 아크 속도 게이지**, 추천 차로 바 `#FF7043`
  3. `3.컨티넨탈` (`CONTINENTAL PREMIUM`) — 아이스 블루 `#AEE2FF`, 샴페인 골드 `#E5C890`, 미디어 영역 1dp/15% 테두리
  4. `4.미니멀` (`NEO-MINIMALIST`) — 앰버 `#FFB74D` & 순백 `#FFFFFF`
- **초저지연 이중 채널 수신**:
  - **UDP `:50500`**: `THREAD_PRIORITY_URGENT_DISPLAY` 전용 스레드, 단일 버퍼 재사용, `SeqFilter` 역전/중복 패킷 즉시 드롭
  - **HTTP POST `/media` & TCP NDJSON `:50501`**: 별도 저우선순위 스레드, `track_id` 기반 메모리 LRU + 디스크 캐시(`<=160x160`)
- **차로 안내 (Lane Guidance)**: 복합 차로(`좌회전+직진` 등) 분기 분리 + 추천 차로 둥근 하단 강조 바 / 비추천 차로 `#3E424A`
- **Zero-GC 렌더링**: `Paint`, `Path`, `RectF`, `LinearGradient`, `ColorMatrixColorFilter` 사전 캐싱으로 10~20Hz에서도 GC 스파이크 억제
- **발열·전원 보호 & 미러링**: 좌우 반전(Mirror) 기본 ON, `40°C` 세이프티 / `45°C` 크리티컬 자동 보호(속도·TBT·차로·카메라 지연 0 유지), USB 전원 연결/해제 감지, 비루팅 안전 ACC 훅 프로브

## 문서 안내

- **[`INTEGRATION_WITH_CASPER_EV_OPEN.md`](INTEGRATION_WITH_CASPER_EV_OPEN.md)**: `Casper_EV_Open` 프로젝트 연동 아키텍처·모듈 매핑·USB RNDIS 자동 탐색·실차 검증 방법
- **[`SEND_PROTOCOL.md`](SEND_PROTOCOL.md)**: UDP `:50500` / TCP·HTTP `:50501` JSON 규격, Optional `lanes`, Gen5W Java 예제 코드
- **[`POWER_AND_ROOT_GUIDE.md`](POWER_AND_ROOT_GUIDE.md)**: 비루팅 발열·전원 보호 및 향후 Magisk + ACC(`pc=60 rc=45 mt=42`)·`lpm` 자동 부팅 가이드

## 디렉터리 구조

```text
HUD-Project/ (Casper-S9-HUD)
├── app/                         # 순수 Kotlin 초경량 HUD 앱 (AndroidX 미사용)
├── scripts/
│   ├── inspect_s9.ps1           # ADB 기기 정보·배터리·패키지 조회
│   ├── debloat_s9.ps1 / .bat    # 비파괴 비활성화(pm disable-user) 및 HUD 최적화
│   ├── restore_s9.ps1 / .bat    # 원상 복구 스크립트
│   └── install_and_launch.ps1   # APK 설치, 권한 부여, 즉시 실행
├── tools/
│   └── test_sender.py           # 10~20Hz UDP + 차로 안내 + 앨범아트 캐시 시뮬레이터
├── INTEGRATION_WITH_CASPER_EV_OPEN.md
├── SEND_PROTOCOL.md
└── POWER_AND_ROOT_GUIDE.md
```

## 빠른 시작

```powershell
# 1단계: S9 점검 및 경량화 (비루팅 ADB)
.\scripts\inspect_s9.ps1
.\scripts\debloat_s9.ps1 -DryRun
.\scripts\debloat_s9.ps1

# 2단계: 단위 테스트 & 빌드
.\gradlew.bat testDebugUnitTest assembleDebug

# 3단계: S9 설치 및 실행
.\scripts\install_and_launch.ps1

# 4단계: PC 테스트 송신
python tools\test_sender.py --self-test
python tools\test_sender.py --host <S9_IP> --hz 20 --duration 25 --inject-ooo
```
