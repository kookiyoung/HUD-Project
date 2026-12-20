# Casper-S9-HUD 발신 프로토콜 규격 (`SEND_PROTOCOL.md`)

캐스퍼 일렉트릭(Gen5W / `NEMESIS` / `HMG-API`) 헤드유닛에서 갤럭시 S9 HUD 앱으로 데이터를 전송하기 위한 초저지연 이중 채널 프로토콜 규격입니다.

---

## 1. 이중 채널 아키텍처 (지연 최소화 최우선)

| 채널 | 프로토콜 / 기본 포트 | 전송 주기 | 용도 | 블로킹 여부 |
|---|---|---|---|---|
| **실시간 주행** | **UDP** `:50500` | 초당 10~20회 이상 | 속도, TBT 방향·거리, 과속카메라 | 비블로킹 / 재전송 없음 |
| **미디어·앨범아트** | **TCP NDJSON** 또는 **HTTP POST `/media`** `:50501` | 곡 변경 시 1회 | 곡명, 아티스트, `track_id`, 선택적 `art_b64` | 별도 스레드 격리 (UDP 무영향) |

### 설계 원칙
- 수십~수백 KB의 앨범아트 Base64 페이로드를 UDP 실시간 스트림과 완전히 분리해, 대용량 이미지 전송/디코딩 중에도 속도·TBT 프레임이 **단 1ms도 지연되지 않습니다**.
- S9 수신 측 `TelemetryUdpReceiver`는 `THREAD_PRIORITY_URGENT_DISPLAY` 스레드와 단일 재사용 버퍼(2048B)로 동작하며, `seq`가 현재 값 이하인 지연/역전/중복 패킷은 즉시 드롭합니다.

---

## 2. 실시간 주행 패킷 (UDP `:50500`)

UTF-8 단일 JSON 객체 (200~300 바이트 내외 권장, 단일 MTU 내 전송).

```json
{
  "type": "telemetry",
  "seq": 123,
  "speed_kmh": 72,
  "dir": "RIGHT",
  "dist_m": 150,
  "cam_limit": 50,
  "cam_dist_m": 300,
  "cam_section": false
}
```

### 필드 설명
| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| `type` | string | O | 반드시 `"telemetry"` |
| `seq` | long | O | 단조 증가 시퀀스 번호 (`0, 1, 2, ...`). 이전 값 이하 패킷은 즉시 드롭 |
| `speed_kmh` | int | O | 현재 차속 (km/h, `0..399`) |
| `dir` | string | - | TBT 방향 (`NONE`, `STRAIGHT`, `LEFT`, `RIGHT`, `SLIGHT_LEFT`, `SLIGHT_RIGHT`, `SHARP_LEFT`, `SHARP_RIGHT`, `UTURN_LEFT`, `UTURN_RIGHT`, `ROUNDABOUT`, `DEST`). `TURN_LEFT`, `KEEP_RIGHT`, `U_TURN` 등 별칭 허용 |
| `dist_m` | int | - | 다음 회전까지 남은 거리 (m). 1000m 이상은 HUD에서 자동 `km` 표기 |
| `cam_limit` | int | - | 과속 카메라 제한속도 (km/h). `0`이면 카메라 경고 숨김 |
| `cam_dist_m` | int | - | 카메라까지 남은 거리 (m) |
| `cam_section` | bool | - | `true`면 `구간단속` 배지 표시 |
| `turn_signal` | string | - | Optional (`"NONE"`, `"LEFT"`, `"RIGHT"`, `"HAZARD"`). 현재 Gen5W HMG-API 미노출 |
| `bcw_left` / `bcw_right` | bool | - | Optional 측후방 경고. 현재 Gen5W HMG-API 미노출 |
| `lanes` | array | - | Optional 차로 안내 배열 (최대 8차로). 내비에서 차로 정보가 없을 때는 생략 |

### Optional 차로 안내 (`lanes`) 규격
```json
"lanes": [
  { "dirs": ["LEFT"], "rec": true },
  { "dirs": ["LEFT", "STRAIGHT"], "rec": true },
  { "dirs": ["STRAIGHT"], "rec": false },
  { "dirs": ["RIGHT"], "rec": false }
]
```
- `dirs` 허용 값: `"LEFT"`, `"STRAIGHT"`, `"RIGHT"`, `"UTURN"`, `"SLIGHT_LEFT"`, `"SLIGHT_RIGHT"`
- `rec`: 추천(강조) 차로 여부 (`true`: 시안색 강조 + 하단 바, `false`: 어두운 회색)
- **실차 확보 소스**:
  - **무선 Android Auto (메인)**: `wireless-mod` → `AaTurns.sendLanes(str)` (`EV_LANES = 34`, `aa-tbt-dbfe7bd2.recipe`의 `00 01 08 02 07 03 06 04 05 00` 매핑 테이블 기반 디코딩)
  - **순정 내비 (보조)**: `vehicle-mod` → `J0.java` (`com.hkmc.micom.cluster`의 `updateLaneInfo` `0xF1` 81바이트 프레임)
  - 교차로 진입 시 로그 확인: `logcat -s CasperHUD-AA:* CasperHUD-Stock:* CasperHUD-TX:*` 또는 `/data/data/casper.ev.open.app/files/hud-lanes.log`

### `seq` 리셋/역전 처리 규칙
- `seq > lastSeq`: 즉시 수락 및 렌더링
- `seq <= lastSeq`: 즉시 드롭 (역전/중복 방지)
- 단, **5초 이상 무응답 후 수신** 또는 **2초 이상 경과 + 1000 이상 급감 + `seq <= 5`**인 경우 발신 측 재시작으로 판단해 자동 재동기화합니다.

---

## 3. 미디어/앨범아트 이벤트 (TCP/HTTP `:50501`)

### 3.1 요청 JSON
```json
{
  "type": "media",
  "track_id": "sha1_or_unique_id",
  "title": "밤의 드라이브",
  "artist": "Casper EV",
  "art_b64": "iVBORw0KGgoAAAANSUhEUgAA..."
}
```
- `art_b64`: PNG 또는 JPEG Base64 문자열(`data:image/png;base64,...` 접두사 허용). **최대 2MB**, 수신 측에서 자동으로 `160×160` 이하로 다운스케일 후 메모리 LRU(24개) + 디스크(`art_cache/`, 최대 100개)에 영구 캐시됩니다.
- **캐시 히트 전송 (동일 곡/앨범 재재생 시)**: `art_b64` 필드를 생략하고 `track_id`, `title`, `artist`만 보냅니다.
  ```json
  { "type": "media", "track_id": "sha1_or_unique_id", "title": "밤의 드라이브", "artist": "Casper EV" }
  ```

### 3.2 지원 전송 방식 (동일 포트 `:50501` 자동 판별)
1. **Raw NDJSON over TCP**: JSON 1줄 + `\n` 전송 -> JSON 1줄 + `\n` 응답
2. **HTTP POST `/media`**: `Content-Type: application/json`, `Content-Length` 지정 -> `HTTP/1.1 200 OK` + JSON 응답

### 3.3 응답 JSON
```json
{
  "ok": true,
  "track_id": "sha1_or_unique_id",
  "art_cached": true,
  "from_cache": true,
  "need_art": false
}
```
- `need_art == true`면 S9 캐시에 해당 `track_id` 이미지가 없다는 뜻이므로, 발신 측은 다음 1회에 한해 `art_b64`를 포함해 재전송하면 됩니다.

---

## 4. Gen5W (NEMESIS / Casper EV Open, Android 4.4.2 Java) 연동 예제

`Casper EV Open`(`vehicle-mod` 또는 `app`)은 Android 4.4.2(API 19)에서 실행되므로 Java 7 호환 표준 라이브러리(`java.net.*`)만으로 송신 모듈을 구성할 수 있습니다.

### 4.1 UDP 실시간 송신기 (`HudUdpTelemetrySender.java`)
```java
package casper.ev.open.hud;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.Charset;
import java.util.concurrent.atomic.AtomicLong;

public final class HudUdpTelemetrySender {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private final InetAddress targetAddr;
    private final int targetPort;
    private final DatagramSocket socket;
    private final AtomicLong seq = new AtomicLong(0);

    public HudUdpTelemetrySender(String s9Ip, int udpPort) throws Exception {
        this.targetAddr = InetAddress.getByName(s9Ip);
        this.targetPort = udpPort;
        this.socket = new DatagramSocket();
    }

    /** Call from vehicle telemetry loop (10-20 Hz). Keep off UI thread. */
    public void sendTelemetry(int speedKmh, String dir, int distM,
                              int camLimit, int camDistM, boolean camSection) {
        long s = seq.incrementAndGet();
        String json = "{\"type\":\"telemetry\",\"seq\":" + s
            + ",\"speed_kmh\":" + speedKmh
            + ",\"dir\":\"" + (dir == null ? "NONE" : dir) + "\""
            + ",\"dist_m\":" + distM
            + ",\"cam_limit\":" + camLimit
            + ",\"cam_dist_m\":" + camDistM
            + ",\"cam_section\":" + camSection + "}";
        try {
            byte[] buf = json.getBytes(UTF8);
            DatagramPacket pkt = new DatagramPacket(buf, buf.length, targetAddr, targetPort);
            socket.send(pkt);
        } catch (Exception ignored) {
            // UDP is best-effort; never stall vehicle loop.
        }
    }

    public void close() {
        socket.close();
    }
}
```

### 4.2 TCP 미디어/앨범아트 송신기 (`HudTcpMediaSender.java`)
```java
package casper.ev.open.hud;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.Charset;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class HudTcpMediaSender {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private final String s9Ip;
    private final int tcpPort;
    private final Set<String> knownCachedIds = Collections.synchronizedSet(new HashSet<String>());

    public HudTcpMediaSender(String s9Ip, int tcpPort) {
        this.s9Ip = s9Ip;
        this.tcpPort = tcpPort;
    }

    /** Call on a background executor only when track changes. */
    public void sendTrack(String trackId, String title, String artist, String artBase64) {
        boolean includeArt = artBase64 != null && !knownCachedIds.contains(trackId);
        String resp = sendOnce(trackId, title, artist, includeArt ? artBase64 : null);
        if (resp != null && resp.contains("\"art_cached\":true")) {
            knownCachedIds.add(trackId);
        } else if (!includeArt && artBase64 != null && resp != null && resp.contains("\"need_art\":true")) {
            String retry = sendOnce(trackId, title, artist, artBase64);
            if (retry != null && retry.contains("\"art_cached\":true")) {
                knownCachedIds.add(trackId);
            }
        }
    }

    private String sendOnce(String trackId, String title, String artist, String artB64) {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(s9Ip, tcpPort), 1500);
            socket.setSoTimeout(3000);
            StringBuilder sb = new StringBuilder();
            sb.append("{\"type\":\"media\",\"track_id\":\"").append(esc(trackId)).append("\"")
              .append(",\"title\":\"").append(esc(title)).append("\"")
              .append(",\"artist\":\"").append(esc(artist)).append("\"");
            if (artB64 != null) {
                sb.append(",\"art_b64\":\"").append(artB64).append("\"");
            }
            sb.append("}\n");

            OutputStream out = socket.getOutputStream();
            out.write(sb.toString().getBytes(UTF8));
            out.flush();

            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), UTF8));
            return in.readLine();
        } catch (Exception ignored) {
            return null;
        } finally {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
```

---

## 5. 차량 내 Wi-Fi 네트워크 연결 팁
1. **Gen5W 무선 핫스팟/테더링** 또는 차량 내 소형 공유기 SSID에 S9을 고정 연결합니다.
2. S9을 **비행기 모드 + Wi-Fi ON**(`debloat_s9.ps1` 자동 적용)으로 유지하면 셀룰러 전환/백그라운드 스캔으로 인한 지연을 제거할 수 있습니다.
3. S9 HUD 화면을 한 번 탭하면 하단 상태 바에 현재 Wi-Fi IP 및 수신 포트(`50500` / `50501`), 실시간 `Hz`, `seq`, `drop` 카운터가 표시됩니다.
4. 테스트는 PC에서 동일 네트워크에 연결한 뒤 아래 명령으로 실행합니다:
   ```powershell
   python tools\test_sender.py --host <S9_WIFI_IP> --hz 20 --inject-ooo
   ```
