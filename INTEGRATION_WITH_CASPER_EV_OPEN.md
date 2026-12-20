# Casper EV Open ↔ HUD-Project (`Casper-S9-HUD`) 연동 가이드

이 문서는 **`Casper_EV_Open`** (현대 캐스퍼 일렉트릭 `AX1EV.KOR 260902` / Gen5W Android 4.4.2 / HMG-API) 프로젝트와 본 **`HUD-Project`** (갤럭시 S9 `SM-G960N` AMOLED 전용 초저지연 수신 HUD)를 **USB RNDIS 테더링**으로 연동하기 위한 통합 명세서입니다.

---

## 1. 전체 통신 아키텍처

```text
[Casper EV Open (Gen5W, Android 4.4.2)]
  ├─ wireless-mod : AaTurns.java (무선 Android Auto TBT + 차로 안내)
  ├─ vehicle-mod  : I0.java / J0.java / Entry.java / BinderC0005c0.java (op=11)
  │                 └─ 순정 내비 TBT + 과속 카메라 + 순정 차로 안내(0xF1)
  ├─ C0021k0.java -> NowPlayingReceiver.java (곡명/아티스트/앨범아트)
  └─ HudBridgeService.java + HudSender.java (독립 송신기)
         │
         │  USB RNDIS 테더링 (rndis0 / usb0 -> 자동 감지 예: 192.168.42.129)
         ├─ UDP :50500 (10~20Hz 실시간 주행, 비블로킹, seq 단조 증가)
         └─ HTTP POST /media (또는 TCP NDJSON) :50501 (곡 변경 시 1회, 캐시 히트)
         ▼
[HUD-Project / Casper-S9-HUD (Galaxy S9, Android 10)]
  ├─ TelemetryUdpReceiver.kt (URGENT_DISPLAY 스레드, SeqFilter 역전/중복 드롭)
  ├─ MediaTcpServer.kt + AlbumArtCache.kt (메모리 LRU + 디스크 캐시, <=160x160)
  ├─ ThermalPowerMonitor.kt + PowerConnectionReceiver.kt (40°C/45°C 세이프티, USB 연동)
  └─ HudView.kt (Zero-GC 50:50 듀얼 스플릿, 4종 테마, Mirror 기본 ON, 순수 #000000)
```

---

## 2. 송신 패킷 규격

### 2.1 실시간 주행 데이터 (UDP `:50500`)
```json
{
  "type": "telemetry",
  "seq": 123,
  "speed_kmh": 72,
  "dir": "RIGHT",
  "dist_m": 150,
  "cam_limit": 50,
  "cam_dist_m": 300,
  "cam_section": false,
  "turn_signal": "NONE",
  "bcw_left": false,
  "bcw_right": false,
  "lanes": [
    { "dirs": ["LEFT"], "rec": true },
    { "dirs": ["LEFT", "STRAIGHT"], "rec": true },
    { "dirs": ["STRAIGHT"], "rec": false },
    { "dirs": ["RIGHT"], "rec": false }
  ]
}
```
- **필수**: `type`, `seq`(단조 증가, 이전 값 이하 즉시 드롭), `speed_kmh`
- **`dir` 값**: `NONE`, `STRAIGHT`, `LEFT`, `RIGHT`, `SLIGHT_LEFT`, `SLIGHT_RIGHT`, `SHARP_LEFT`, `SHARP_RIGHT`, `UTURN_LEFT`, `UTURN_RIGHT`, `ROUNDABOUT`, `DEST`
- **`lanes` (Optional)**: 내비 앱(티맵/카카오내비/네이버지도 등)에서 차로 안내가 내려올 때만 포함하며, 없을 때는 필드 자체를 생략합니다.
  - `dirs`: `LEFT`, `STRAIGHT`, `RIGHT`, `UTURN`, `SLIGHT_LEFT`, `SLIGHT_RIGHT`
  - `rec`: 추천 차로 여부 (`true`: 강조색 + 둥근 하단 바, `false`: `#3E424A`)
- **`turn_signal`, `bcw_left`, `bcw_right` (Optional)**: 현재 Gen5W `tm_hscan_service`/HMG-API에 미노출 상태이므로 기본값(`"NONE"`, `false`, `false`) 전송

### 2.2 미디어 / 앨범아트 이벤트 (HTTP POST `http://<S9_IP>:50501/media` 또는 TCP NDJSON `:50501`)
```json
{
  "type": "media",
  "track_id": "sha1_0123456789abcdef",
  "title": "강변북로 Night Run",
  "artist": "Casper EV Audio",
  "art_b64": "/9j/4AAQ..."
}
```
- **캐시 히트**: 이미 S9에서 `"art_cached": true` 응답을 받은 `track_id`는 `art_b64`를 생략해 `track_id` + 메타데이터만 전송합니다.
- **재업로드 핸드셰이크**: S9 응답에 `"need_art": true`가 오면 1회에 한해 `art_b64`를 포함해 재전송합니다.
- 상세 규격 및 Java 예제 코드는 [SEND_PROTOCOL.md](SEND_PROTOCOL.md)를 참조하세요.

---

## 3. `Casper_EV_Open` 측 신호 소스 및 구현 매핑

| 역할 | `Casper_EV_Open` 파일 | 세부 내용 |
|---|---|---|
| 현재 속도 (`speed_kmh`) | `app/.../HudBridgeService.java` | `AbstractC0024g.c("com.hkmc.micom.system", "com.hkmc.micom.ISystemService", 33, null, true, 0)` |
| 무선 AA TBT · 차로 (메인) | `wireless-mod/.../AaTurns.java` | `nextTurn`, `nextTurnDistance`, `sendLanes` (`EV_LANES = 34`, `00 01 08 02 07 03 06 04 05 00` 테이블 디코딩) → `HUD_AA_TBT` / `HUD_AA_LANES` 브로드캐스트 |
| 순정 내비 TBT · 차로 · 카메라 (보조) | `vehicle-mod/.../I0.java`, `J0.java`, `Entry.java`, `BinderC0005c0.java` | `updateNavigation*`, `updateTP*`, `updateNaviWarnDist*`, `updateLaneInfo`(`0xF1` 81B) 메모리 캐시 → Binder **`op=11` (`Entry.xHud()`)** |
| 미디어 / 앨범아트 | `app/.../NowPlayingReceiver.java` | 곡 변경 시 `HudBridgeService.onNowPlaying(...)` 호출 (`<=160x160` JPEG Base64 + 64곡 LRU 캐시) |
| 송신 모듈 | `app/.../HudSender.java` | USB RNDIS 자동 탐색 + 논블로킹 UDP `:50500` + 저우선순위 비동기 HTTP/TCP `:50501` |
| 자동 실행 | `app/AndroidManifest.xml`, `MoodBoot.java`, `StatusActivity.java` | 부팅/실행 시 `HudBridgeService` 자동 시작 |
| 관리자 테스트 UI | `StatusActivity.java` → **관리자 모드** → `HudTestActivity.java` | 실차 실시간 모니터 / 차로 로그 확인 / 시뮬레이터(15Hz, 4차로, 카메라, 미디어 캐시) |

> **우선순위 병합 규칙**: `무선 Android Auto (15초 이내)` > `순정 내비 (15초 이내)` > `NONE` (단, 과속 카메라는 AA 사용 중에도 순정 클러스터 경고를 병합 전송)

---

## 4. USB RNDIS 자동 탐색 & `hud.conf` 오버라이드

`HudSender.java`는 기본값 `host=auto`에서 다음 순서로 S9 IP를 자동 감지합니다.
1. `/proc/net/route` (`rndis0` > `usb0` > `ncm0` 게이트웨이, 예: `812AA8C0` → `192.168.42.129`)
2. `/proc/net/arp` (동일 인터페이스의 활성 피어 IP)
3. `NetworkInterface` 조회 (`192.168.42.*` 대역이면 `192.168.42.129`, 그 외 서브넷은 `.1`)

개발/Wi-Fi 테스트 시에는 재빌드 없이 `/data/data/casper.ev.open.app/files/hud.conf`를 수정하면 5초 내 반영됩니다.
```ini
enabled=1
host=192.168.219.120   # 실차 USB 테더링은 auto
udp_port=50500
tcp_port=50501
hz=15
transport=http         # http 또는 tcp
```

---

## 5. 빌드 및 실차 검증

### `Casper_EV_Open` 전체 빌드 (`wireless-mod` AA TBT/차로 훅 기본 포함)
```powershell
python scripts/build-all.py
```

### `HUD-Project` (`Casper-S9-HUD`) 빌드 & S9 설치
```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
.\scripts\install_and_launch.ps1
```

### 실차 차로 안내·연동 확인 로그
- Gen5W 관리자 화면: `StatusActivity` → **관리자 모드** → **`S9 HUD 테스트 · 설정`**
- ADB 실시간 로그:
  ```powershell
  adb logcat -s CasperHUD-AA:* CasperHUD-Stock:* CasperHUD-TX:*
  ```
- 파일 로그(최대 512KB): `/data/data/casper.ev.open.app/files/hud-lanes.log`
- PC 테스트 송신기:
  ```powershell
  python tools/test_sender.py --host <S9_IP> --hz 20 --inject-ooo
  ```
