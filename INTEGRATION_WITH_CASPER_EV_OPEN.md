# Casper EV Open ↔ HUD-Project (`Casper-S9-HUD`) 연동 구현 명세서

이 문서는 **`Casper_EV_Open`** (현대 캐스퍼 일렉트릭 `AX1EV.KOR 260902` / Gen5W Android 4.4.2 / HMG-API) 저장소에서 **이 문서만 읽고도 독립적으로 S9 HUD 송신 연동을 구현**할 수 있도록 작성한 완전 자기완결형(self-contained) 명세서입니다.

> **참고**: `HUD-Project` (`Casper-S9-HUD`, 갤럭시 S9 수신 앱)는 이미 구현 및 실기기 검증이 완료되어 있습니다. `Casper_EV_Open`은 본 문서의 규격과 체크리스트에 맞춰 송신 모듈만 추가하면 됩니다.

---

## 1. 아키텍처 & 필수 제약사항

```text
[Casper EV Open (Gen5W, Android 4.4.2 / API 19)]
  ├─ 현재 속도 : com.hkmc.micom.system / ISystemService tx=33
  ├─ 무선 AA (메인) : wireless-mod AaTurns.java (TBT + 차로 안내 EV_LANES=34)
  ├─ 순정 내비 (보조) : vehicle-mod I0/J0/Entry/BinderC0005c0 (op=11)
  │                    └─ TBT + 과속 카메라 + 순정 차로 안내(0xF1 81B)
  ├─ 미디어 : C0021k0.java -> NowPlayingReceiver.java (title, artist, JPEG art)
  └─ 독립 송신 모듈 : HudBridgeService.java + HudSender.java
         │
         │  USB RNDIS 테더링 (rndis0 / usb0 / ncm0 -> 자동 탐색, 예: 192.168.42.129)
         ├─ UDP :50500 (10~20Hz 실시간 주행, 비블로킹, seq 단조 증가)
         └─ HTTP POST /media 또는 TCP NDJSON :50501 (곡 변경 시 1회, 캐시 히트)
         ▼
[HUD-Project / Casper-S9-HUD (Galaxy S9, Android 10)]
  ├─ TelemetryUdpReceiver.kt (URGENT_DISPLAY, SeqFilter 역전/중복 드롭)
  ├─ MediaTcpServer.kt + AlbumArtCache.kt (메모리 LRU 24/6MB + 디스크 캐시, <=160x160)
  ├─ ThermalPowerMonitor.kt + PowerConnectionReceiver.kt (40°C/45°C 보호, USB 연동)
  └─ HudView.kt (Zero-GC 50:50 듀얼 스플릿, 4종 테마, Mirror 기본 ON, 순수 #000000)
```

### 필수 제약사항 (반드시 준수)
1. **Android 4.4.2 (API 19) / Java 7–8 호환**:
   - `java.time.*`, `java.nio.charset.StandardCharsets`, Java 9+ API 사용 금지.
   - UTF-8 인코딩은 반드시 `Charset.forName("UTF-8")` 사용.
2. **기존 앱·프로젝션·CAN 무영향**:
   - 모든 네트워크/Binder/JSON/파일 작업은 별도 백그라운드 스레드(`HandlerThread` / 저우선순위 단일 `ExecutorService`)에서 실행.
   - 모든 진입점을 `try { ... } catch (Throwable ignored) {}`로 감싸 송신 실패나 연결 끊김 시 메인 앱·무선 AA·차량 모드가 절대 크래시되지 않도록 격리.
3. **UI 배치 원칙 (중요)**:
   - HUD 테스트/설정 화면(`HudTestActivity`) 진입 버튼은 **`StatusActivity.n()` ("관리자 모드 (개발자 전용)") 내부에만** 추가.
   - 기본 하단 바 `StatusActivity.p()`의 기존 4개 버튼(`세부 정보`, `런처`, `설정`, `닫기`)은 **절대 수정하지 말 것**.
   - `HudTestActivity` UX 권장사항:
     - `android:windowSoftInputMode="stateAlwaysHidden"` (또는 코드에서 `SOFT_INPUT_STATE_ALWAYS_HIDDEN`) 적용해 진입 시 소프트 키보드가 자동으로 뜨지 않게 함.
     - Gen5W 좌측 플로팅 도크와 카드가 겹치지 않도록 루트 컨테이너에 좌측 여백(예: `dp(72)`) 확보.
4. **방화벽 참고**:
   - `pkg/casper.ev.open/lib/net.sh`에 이미 `wlan0` TCP/UDP `32768:61000` 허용 규칙이 포함되어 있어 `:50500`, `:50501`은 별도 방화벽 수정 없이 동작.

---

## 2. 통신 프로토콜 규격 (`Casper-S9-HUD` 수신 계약)

상세 수신 측 규격과 예제 코드는 [SEND_PROTOCOL.md](SEND_PROTOCOL.md)를 함께 참조하세요.

### 2.1 실시간 주행 데이터 — UDP `:50500`
- 단일 UTF-8 JSON 객체 (단일 MTU 내 전송, 비블로킹, 재전송 없음).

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

| 필드 | 타입 | 필수 | 규격 / 비고 |
|---|---|---|---|
| `type` | string | O | `"telemetry"` 고정 |
| `seq` | long | O | 단조 증가 (`1, 2, 3, ...`). 이전 값 이하는 S9가 즉시 드롭 |
| `speed_kmh` | int | O | `0..399` (km/h) |
| `dir` | string | - | `NONE`, `STRAIGHT`, `LEFT`, `RIGHT`, `SLIGHT_LEFT`, `SLIGHT_RIGHT`, `SHARP_LEFT`, `SHARP_RIGHT`, `UTURN_LEFT`, `UTURN_RIGHT`, `ROUNDABOUT`, `DEST` |
| `dist_m` | int | - | 다음 회전까지 남은 거리 (m, 음수면 `0`) |
| `cam_limit` | int | - | 제한속도 (km/h). `0`이면 카메라 경고 숨김 |
| `cam_dist_m` | int | - | 카메라까지 남은 거리 (m) |
| `cam_section` | bool | - | 구간단속 여부 |
| `turn_signal` | string | - | Optional (`"NONE"`, `"LEFT"`, `"RIGHT"`, `"HAZARD"`). 현재 미노출이므로 `"NONE"` |
| `bcw_left`, `bcw_right` | bool | - | Optional 측후방 경고. 현재 미노출이므로 `false` |
| `lanes` | array | - | Optional 차로 안내 (최대 8차로). **데이터가 없을 때는 필드 자체를 생략** |

- **`lanes` 원소 규격**: `{ "dirs": [...], "rec": true|false }`
  - `dirs` 허용 값: `"LEFT"`, `"STRAIGHT"`, `"RIGHT"`, `"UTURN"`, `"SLIGHT_LEFT"`, `"SLIGHT_RIGHT"` (차로당 중복 제거 후 최대 4개).
  - `rec`: 추천 차로 여부 (`true` → 테마 강조색 + 하단 둥근 바, `false` → `#3E424A`).
- **`seq` 재동기화 규칙 (S9 측)**:
  - `seq > lastSeq`: 즉시 수락
  - `seq <= lastSeq`: 즉시 드롭
  - 단, 5초 이상 무응답 후 수신 또는 (2초 이상 경과 + 1000 이상 급감 + `seq <= 5`) 시 발신 측 재시작으로 간주해 자동 재동기화.

### 2.2 미디어 / 앨범아트 — HTTP POST `/media` 또는 TCP NDJSON `:50501`
- 기본 권장 전송: `POST http://<S9_IP>:50501/media` (`Content-Type: application/json; charset=utf-8`), 옵션으로 TCP NDJSON(개행 `\n` 종료 1줄 JSON) 지원.
- 별도 저우선순위 단일 스레드(`Thread.MIN_PRIORITY + 1`)에서 실행하고, 빠른 곡 넘김 시 최신 곡만 남기는 병합(coalescing) 처리 권장.

```json
{
  "type": "media",
  "track_id": "sha1_0123456789abcdef",
  "title": "강변북로 Night Run",
  "artist": "Casper EV Audio",
  "art_b64": "/9j/4AAQ..."
}
```

- **`track_id` 규칙**: `"sha1_" + SHA-1(title + "|" + artist)`의 **앞 16자리 소문자 hex** (또는 동등한 고유 ID).
- **`art_b64` 리사이즈**: 긴 변 `<= 160px`로 축소 후 JPEG(품질 `82` 내외) Base64 인코딩.
- **LRU 캐시 (최근 64곡)**:
  - 이미 S9에서 `"art_cached": true` 응답을 받은 `track_id`는 재재생 시 `art_b64` 필드를 **생략**해 메타데이터만 전송.
  - S9 응답 JSON에 `"need_art": true`가 포함되면(예: S9 캐시 정리/앱 재설치) **1회에 한해** `art_b64`를 포함해 재전송.

---

## 3. 검증된 `Casper_EV_Open` 신호 소스 & 디코더 명세

| HUD 항목 | 실제 소스 | 세부 구현 / 주의사항 |
|---|---|---|
| **현재 속도 (`speed_kmh`)** | `AbstractC0024g.c("com.hkmc.micom.system", "com.hkmc.micom.ISystemService", 33, null, true, 0)` | `DrivingLogService.java`와 동일한 초경량 직접 Binder 호출 |
| **무선 AA TBT (메인)** | `wireless-mod/src/hmgapi/mods/wireless/AaTurns.java` | `nextTurn(road, turnSide, event, turnAngle, turnNumber)`, `nextTurnDistance(meters, seconds, displayDistance, displayUnit)`, `status`, `stop`, `end`에서 브로드캐스트 발신 |
| **무선 AA 차로 (메인)** | `wireless-mod/src/hmgapi/mods/wireless/AaTurns.java` | `sendLanes(String str)` (`EV_LANES = 34`). 아래 3.1 디코더 규격 참조 |
| **순정 내비 TBT (보조)** | `vehicle-mod` `I0.java`, `J0.java` | `com.hkmc.micom.cluster`의 `updateNavigation*`, `updateTP*`, `requestBTClearTP*` 훅 |
| **과속 카메라** | `vehicle-mod` `J0.java`, `Entry.java` | `updateNaviWarnDist*` + `Entry.I` 캐시의 `spdLimit`, `warnZone`, `overspeed`. **AA 사용 중에도 병합 전송** |
| **순정 내비 차로 (보조)** | `vehicle-mod` `J0.java` | `J0.d` 배열에 `"updateLaneInfo"` 추가. 아래 3.2 `0xF1` 81B 프레임 디코더 규격 참조 |
| **미디어 / 앨범아트** | `C0021k0.java` → `NowPlayingReceiver.java` | `casper.ev.open.app.NOW_PLAYING` 수신 시 `title`, `artist`, JPEG `byte[]`(`art`) 전달 |
| **방향지시등 / BCW** | **미노출 (Optional 기본값)** | `tm_hscan_service`(`Entry.java:921-926` 부근)에는 로우/하이/브레이크 램프만 존재. `vehicle-mod`/`sdk/hmgapi`/브로드캐스트에도 깜빡이·BCW 미노출 → `"NONE"`, `false`, `false` 유지 |

### 3.1 무선 AA `AaTurns.java` 브로드캐스트 & 차로 디코더
- **브로드캐스트 전송**:
  - 공통: `intent.setPackage("casper.ev.open.app")`, `intent.addFlags(0x10000000 | 32)`.
  - TBT (`"casper.ev.open.app.HUD_AA_TBT"`):
    - `live` (boolean), `dir` (string, 아래 매핑), `dist_m` (int), `road` (string).
    - 동일 시그니처(`live|dir|dist_m`)는 1초 내 중복 송신 스킵.
    - `stop` / `end` / `clear` 시 `live=false`, `dir="NONE"`, `dist_m=0` 발신.
  - 차로 (`"casper.ev.open.app.HUD_AA_LANES"`):
    - `lanes_json` (string, 없으면 `""`), `raw` (string, 원본 hex).
    - 직전 `lanes_json`과 동일하면 중복 송신 스킵.
    - `lanes_json`이 비어 있지 않으면 `Log.i("CasperHUD-AA", "AA lane guidance raw=" + raw + " json=" + lanesJson)` + `this.log.line(...)` 기록.
- **`mapHudDir(int ev, int side)` 매핑**:
  - `DEPART(1)`, `NAME_CHANGE(2)`, `STRAIGHT(14)` → `"STRAIGHT"`
  - `SLIGHT_TURN(3)`, `ON_RAMP(7)`, `OFF_RAMP(8)`, `FORK(9)`, `MERGE(10)` → `LEFT:"SLIGHT_LEFT"`, `RIGHT:"SLIGHT_RIGHT"`, else `"STRAIGHT"`
  - `TURN(4)` → `LEFT:"LEFT"`, `RIGHT:"RIGHT"`, else `"STRAIGHT"`
  - `SHARP_TURN(5)` → `LEFT:"SHARP_LEFT"`, `RIGHT:"SHARP_RIGHT"`, else `"STRAIGHT"`
  - `U_TURN(6)` → `RIGHT:"UTURN_RIGHT"`, else `"UTURN_LEFT"`
  - `ROUNDABOUT_ENTER(11)`, `ROUNDABOUT_EXIT(12)`, `ROUNDABOUT_ENTER_AND_EXIT(13)` → `"ROUNDABOUT"`
  - `DESTINATION(19)` → `"DEST"`
  - 기타 → `"NONE"`
- **`sendLanes(String str)` Hex 포맷 & 검증된 변환 테이블**:
  - `wireless-mod/recipes/aa-tbt-dbfe7bd2.recipe`에 검증된 AA `LaneDirection.Shape(0..9)` → 현대 클러스터 나침반 코드 변환 테이블:
    ```text
    00 01 08 02 07 03 06 04 05 00
    ```
  - `sendLanes` 입력 `str` 포맷:
    - 오프셋 `0` (2 hex): `count` (`1..8`)
    - 각 차로 `i = 0..count-1` (`base = i * 8 + 2`):
      - `recCode = hexByte(str, base)` (`!= 0` 이면 `rec = true`)
      - `d0 = hexByte(str, base + 2)`, `d1 = hexByte(str, base + 4)`, `d2 = hexByte(str, base + 6)`
    - `[recCode, d0, d1, d2]`에서 `0`을 제외한 뒤 아래 매핑으로 중복 제거(`dirs`, 최대 4개):
      - `1` → `"STRAIGHT"`
      - `2` → `"SLIGHT_RIGHT"`
      - `3`, `4` → `"RIGHT"`
      - `5` → `"UTURN"`
      - `6`, `7` → `"LEFT"`
      - `8` → `"SLIGHT_LEFT"`
    - 유효 차로가 1개 이상일 때만 JSON 배열 문자열(예: `[{"dirs":["LEFT"],"rec":true},...]`)을 생성, 없으면 `""`.

### 3.2 순정 내비 `J0.java` / `I0.java` / `Entry.java` / `BinderC0005c0.java`
- **`I0.java`**: `beforeHookedMethod` 최상단에서 `J0.captureHud(param.method.getName(), param.args)`를 `try/catch (Throwable)`로 호출.
- **`J0.java`**:
  - `d` 배열에 `"updateLaneInfo"` 추가:
    `{"updateNavigation", "updateTP", "updateNaviWarnDist", "requestBTClearTP", "updateLaneInfo"}`
  - **중요**: `updateNavigation*`, `updateTP*`, `updateLaneInfo*`, `requestBTClearTP*`에서 호출자 패키지가 `"com.google.android.projection.sink"`이면 **무시**하여 무선 AA 신호가 항상 메인이 되게 유지. 단, `updateNaviWarnDist*`는 호출자 무관하게 캡처해 AA 사용 중에도 과속 카메라 경고를 병합.
  - **순정 차로 안내 `0xF1` 81바이트 프레임 디코딩**:
    - `frame != null && frame.length >= 43 && frame[0] == (byte) 0xF1` (`-15`)
    - `count = frame[1] & 0xFF` (`1..8`)
    - 각 차로 `i = 0..count-1`:
      - `recCode = frame[3 + i] & 0xFF` (`rec = recCode != 0`)
      - 추가 방향: `frame[19 + i*3 + 0]`, `frame[19 + i*3 + 1]`, `frame[19 + i*3 + 2]`
      - 3.1과 동일한 코드→방향 매핑 + 중복 제거 적용
    - 변경 시 `Log.i("CasperHUD-Stock", "Stock lane guidance: " + json)` 기록.
- **`BinderC0005c0.java`**: 허용 transaction op 목록에 **`11`** 추가 → `Entry.xHud()` 호출.
- **`Entry.xHud()` (논블로킹 메모리 스냅샷)**:
  - `J0.appendHudKv(sb)`로 아래 key=value 라인 출력:
    ```text
    tbtDir=<dir>
    tbtDistM=<int>
    tbtAgeMs=<long or -1>
    camDistM=<int>
    camLimit=<int>
    camSection=<0|1>
    camAgeMs=<long or -1>
    lanesJson=<json or empty>
    lanesAgeMs=<long or -1>
    ```
  - `Entry.I` 캐시가 있으면 `spdLimit=`, `warnZone=`, `overspeed=` 라인만 그대로 append.
  - `Entry.I`가 없거나 4초 이상 지났고 `!dumpRunning`일 때만 `triggerAsyncDump()` 비동기 호출(블로킹 금지).

### 3.3 병합 우선순위 & 송신 주기 (`HudBridgeService`)
- **TBT / 차로 우선순위**: `무선 AA (15초 이내 갱신)` > `순정 내비 (15초 이내 갱신)` > `NONE` (차로 없음 → `lanes` 필드 생략)
- **과속 카메라**: AA 사용 중에도 순정 클러스터 `camLimit`/`camDistM`/`camSection`(15초 이내) 병합 전송.
- **송신 주기**:
  - 주행 중(`speed > 0` 또는 TBT/카메라 활성) 또는 값 변경 시: **`hz` (기본 `15Hz`, `10..20Hz` 클램프)**.
  - 정차·유휴 상태: **`2Hz` (`500ms`) 하트비트**.
- **실차 차로 로그**:
  - `adb logcat -s CasperHUD-AA:* CasperHUD-Stock:* CasperHUD-TX:*`
  - 파일 로그(최대 512KB 로테이션): `/data/data/casper.ev.open.app/files/hud-lanes.log`

---

## 4. USB RNDIS 자동 탐색 & `hud.conf` 오버라이드

`host=auto`(기본값)일 때 아래 순서로 S9 IP를 자동 탐색합니다.
1. **`/proc/net/route`**: `rndis0` > `usb0` > `ncm0` 순서로 게이트웨이 hex(little-endian, 예: `812AA8C0` → `192.168.42.129`) 파싱.
2. **`/proc/net/arp`**: 동일 인터페이스의 활성 피어 IP 탐색.
3. **`NetworkInterface` 휴리스틱**: `192.168.42.*` 대역이면 `192.168.42.129`, 그 외 사설 서브넷이면 `.1` 추정.

UDP 송신 예외 발생 시 소켓을 닫고 `lastResolveMs = 0`으로 초기화해 USB 재연결 시 자동 재탐색되도록 구현합니다.

### 재빌드 없는 개발/Wi-Fi 오버라이드 (`hud.conf`)
- 경로: `/data/data/casper.ev.open.app/files/hud.conf` (`context.getFilesDir()` 기준, **5초마다 변경 감지 재로드**)
```ini
enabled=1
host=auto              # 개발/Wi-Fi 테스트 예: 192.168.219.120
udp_port=50500
tcp_port=50501
hz=15
transport=http         # http 또는 tcp
```

---

## 5. `Casper_EV_Open` 파일 수정 체크리스트

### 신규 생성 파일 (3개)
- `app/src/casper/ev/open/app/HudSender.java`: 독립 송신기 (UDP `:50500` + 저우선순위 HTTP/TCP `:50501`, `<=160x160` JPEG Base64, 64곡 LRU, `"need_art":true` 1회 재전송, USB RNDIS 자동 탐색, `hud.conf` 5초 리로드).
- `app/src/casper/ev/open/app/HudBridgeService.java`: 백그라운드 브리지 서비스 (속도 tx=33, `HUD_AA_TBT`/`HUD_AA_LANES` 리시버, Binder `op=11` 200ms 폴링, 우선순위 병합, 15Hz/2Hz 루프, `hud-lanes.log` 512KB 로깅).
- `app/src/casper/ev/open/app/HudTestActivity.java`: 관리자 모드 전용 테스트/모니터 UI (기본 실차 실시간 모니터 + 시뮬레이션 프리셋: 속도/TBT/카메라/4차로/미디어 캐시 + `hud.conf` 저장). `SOFT_INPUT_STATE_ALWAYS_HIDDEN` 및 좌측 도크 여백(`dp(72)`) 적용.

### 기존 파일 수정 (10개)
1. `wireless-mod/src/hmgapi/mods/wireless/AaTurns.java`: `mapHudDir`, `broadcastHudTbt`, `decodeClusterLaneDir`, `parseAaLanesHexToJson`, `broadcastHudLanes` 추가.
2. `vehicle-mod/src/casper/ev/open/vehicle/I0.java`: `beforeHookedMethod`에서 `J0.captureHud(...)` 호출.
3. `vehicle-mod/src/casper/ev/open/vehicle/J0.java`: `d`에 `"updateLaneInfo"` 추가, `captureHud`, `captureWarnDist`, `captureNavTbt`, `captureLaneInfo`, `decodeClusterLaneFrame`, `appendHudKv` 추가.
4. `vehicle-mod/src/casper/ev/open/vehicle/Entry.java`: `xHud()` 추가.
5. `vehicle-mod/src/casper/ev/open/vehicle/BinderC0005c0.java`: `op=11` 허용 및 `Entry.xHud()` 디스패치.
6. `app/AndroidManifest.xml`: `HudTestActivity`, `HudBridgeService` 등록.
7. `app/src/casper/ev/open/app/MoodBoot.java`: `HudBridgeService.isEnabled(context)` 시 자동 시작.
8. `app/src/casper/ev/open/app/NowPlayingReceiver.java`: 곡 변경 처리 후 `try/catch`로 `HudBridgeService.onNowPlaying(context, title, artist, artBytes)` 호출.
9. `app/src/casper/ev/open/app/StatusActivity.java`:
   - `onCreate`: `HudBridgeService.isEnabled(this)` 시 자동 시작.
   - **`n()` (관리자 모드 내부에만)** `"S9 HUD 테스트 · 설정"` 행과 `"열기"` 버튼 추가 → `HudTestActivity` 실행. (`p()` 하단 4개 버튼 유지!)
10. `scripts/build-all.py` (**중요 주의사항**):
    - 기본 설정에서는 `vendor/wireless-carplay-aa-1.4.zip` 검증본을 번들하므로, **`--rebuild-wireless` 없이 빌드하면 `AaTurns.java` 수정이 누락됩니다!**
    - `wireless-mod` 소스 빌드를 기본값으로 전환하고(필요 시 `--use-vendor-wireless` 옵션 제공), 또는 빌드 명령에 항상 `--rebuild-wireless`를 포함하도록 문서화하세요.

---

## 6. 빌드 & 검증 기준

1. **전체 빌드**:
   ```powershell
   python scripts/build-all.py
   ```
   (기본값 변경 전이라면 `python scripts/build-all.py --rebuild-wireless`)
2. **차로 디코더 단위 검증**:
   - `AaTurns.parseAaLanesHexToJson` — 예: 4차로(추천 좌회전, 추천 좌+직, 비추천 직진, 비추천 우회전) hex 입력 → 기대 JSON 출력 확인.
   - `J0.decodeClusterLaneFrame` — 81바이트 `0xF1` 프레임 입력 → 기대 JSON 출력 확인.
3. **에뮬레이터 / 실차 검증**:
   - `StatusActivity` → **관리자 모드** → **`S9 HUD 테스트 · 설정`** 열기 시 키보드 자동 팝업 없음 & 좌측 도크 비침범 확인.
   - `hud.conf`에 S9 IP 지정 후 시뮬레이터 버튼으로 S9에 속도/TBT/과속카메라/4차로/미디어 캐시 히트 반영 확인.
   - 실차 교차로 진입 시 아래 로그로 AA/순정 차로 안내 수신 확인:
     ```powershell
     adb logcat -s CasperHUD-AA:* CasperHUD-Stock:* CasperHUD-TX:*
     ```
     또는 `/data/data/casper.ev.open.app/files/hud-lanes.log` 확인.
4. **S9 수신 단독 검증 (PC 시뮬레이터)**:
   ```powershell
   python tools/test_sender.py --host <S9_IP> --hz 20 --inject-ooo
   ```

---

## 7. `Casper_EV_Open`에 그대로 붙여넣을 작업 요청 프롬프트

아래 블록을 `Casper_EV_Open` 프로젝트 세션에 그대로 붙여넣어 작업을 지시하세요.

```text
[작업 요청: Casper-S9-HUD 송신 모듈 연동 구현]
HUD-Project(Casper-S9-HUD) 저장소의 `INTEGRATION_WITH_CASPER_EV_OPEN.md` 명세를 읽고,
현재 Casper_EV_Open 프로젝트에 갤럭시 S9 HUD 초저지연 송신 연동을 구현해 주세요.

핵심 준수 사항:
1. Android 4.4.2 (API 19 / Java 7-8) 호환 유지 (`Charset.forName("UTF-8")`, `java.time`·`StandardCharsets` 금지).
2. 기존 UI/무선 AA/CAN 동작에 영향이 없도록 백그라운드 스레드 + `try/catch (Throwable)` 격리.
3. 무선 AA(`AaTurns.java`: TBT + `sendLanes` `EV_LANES=34`)가 메인, 순정 내비(`I0`/`J0`/`Entry.xHud()` Binder `op=11`: TBT + 과속 카메라 + `updateLaneInfo` `0xF1` 81B)가 보조이며, AA 사용 중에도 순정 과속 카메라 경고는 병합 전송.
4. 방향지시등/BCW는 미노출이므로 Optional 기본값(`"NONE"`, `false`, `false`) 유지. 차로 정보(`lanes`)는 있을 때만 포함(없으면 필드 생략).
5. `HudSender.java`(UDP :50500 + 저우선순위 HTTP/TCP :50501, 160x160 JPEG Base64 + 64곡 LRU 캐시 + `need_art` 1회 재전송 + USB RNDIS 자동 탐색 + `hud.conf` 5초 리로드)와 `HudBridgeService.java`를 독립 클래스로 구현.
6. 테스트 화면(`HudTestActivity`) 진입 버튼은 `StatusActivity.n()`(관리자 모드)에만 추가하고, 기본 하단 바 `StatusActivity.p()` 4개 버튼은 건드리지 말 것. (`SOFT_INPUT_STATE_ALWAYS_HIDDEN`, 좌측 플로팅 도크 여백 확보)
7. `scripts/build-all.py`에서 `wireless-mod` 소스 빌드(`AaTurns.java` 포함)가 누락되지 않도록 기본값을 소스 빌드로 전환(또는 `--rebuild-wireless` 적용) 후 빌드 및 차로 디코더 검증까지 완료해 주세요.

참고 명세 파일:
- `Casper-S9-HUD/INTEGRATION_WITH_CASPER_EV_OPEN.md` (또는 GitHub `kookiyoung/HUD-Project`의 동일 문서)
- `Casper-S9-HUD/SEND_PROTOCOL.md`
```
