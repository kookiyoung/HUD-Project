# 전원·발열 보호 및 향후 루팅(Magisk + ACC) 연동 가이드

`Casper-S9-HUD`는 **현재 비루팅(non-root) 상태**에서 배터리 장착을 유지한 채 안전하게 동작하도록 설계되었으며, 추후 여름철 고온/장기 거치 환경에서 충전 상한 제한(45~60% 바이패스)이나 시동 연동 자동 부팅이 필요해질 때 **Magisk + ACC(Advanced Charging Controller)**로 매끄럽게 확장할 수 있도록 훅(hook) 구조를 내장하고 있습니다.

---

## 1. 현재 비루팅(Non-Root) 단계 보호 로직

### 1.1 온도 기반 세이프티 모드 (`ThermalPowerMonitor.kt`)
`Intent.ACTION_BATTERY_CHANGED`를 동적으로 구독해 배터리 온도(`EXTRA_TEMPERATURE / 10f`), 잔량, USB 전원 연결 상태를 실시간 감시합니다. **히스테리시스(hysteresis)**를 적용해 경계 온도에서 화면이 깜빡이는 현상을 방지합니다.

| 단계 | 진입 조건 | 해제 조건 | 동작 |
|---|---|---|---|
| `NORMAL` | `< 40.0°C` | — | 사용자 설정 밝기 및 앨범아트 모드 유지 |
| `CAUTION` | `≥ 40.0°C` | `< 38.5°C` | **앨범아트 이미지 숨김**, 화면 밝기 상한 `0.45f` 제한, `40°C SAFE` 배지 표시 (**속도/TBT 수신·표시 지연 0 유지**) |
| `CRITICAL` | `≥ 45.0°C` | `< 43.5°C` | **미디어 UI 전체 숨김**, 화면 밝기 상한 `0.25f` 제한, `45°C HOT` 배지 표시 (**속도/TBT 수신·표시 지연 0 유지**) |

> **중요**: 발열 보호 모드에서도 `TelemetryUdpReceiver`(UDP `:50500`)는 단 1프레임도 중단하거나 주기를 낮추지 않습니다.

### 1.2 USB 전원 연결/해제 자동화 (`PowerConnectionReceiver.kt`)
- **USB 전원 연결 (`ACTION_POWER_CONNECTED`)**: `MainActivity`를 즉시 전면으로 띄우고 `FLAG_KEEP_SCREEN_ON` 및 정상 밝기를 복구합니다.
- **USB 전원 해제 (`ACTION_POWER_DISCONNECTED`)**: 15초 카운트다운 배너(`USB 해제 - N초 후 화면 꺼짐`)를 띄우고, 터치 취소나 재연결이 없으면 `FLAG_KEEP_SCREEN_ON` 해제 + 화면 블랙아웃(`0.01f`) 처리하여 `screen_off_timeout`(15초) 후 AMOLED 패널이 완전히 꺼지도록 유도합니다.
- **비루팅 ADB 권장 권한** (`scripts/install_and_launch.ps1`에 자동 포함):
  ```powershell
  adb shell appops set com.casper.s9hud SYSTEM_ALERT_WINDOW allow
  adb shell dumpsys deviceidle whitelist +com.casper.s9hud
  ```
  - Android 10+(One UI 2.5)의 백그라운드 Activity 실행 제한 환경에서 `ACTION_POWER_CONNECTED` 수신 시 `MainActivity`를 즉시 기상시키기 위해 `SYSTEM_ALERT_WINDOW` 권한 부여가 유리합니다.

### 1.3 비루팅 하드웨어/설치 권장 사항
- 대시보드 직사광선 차단을 위해 **저반사 검은색 매트 패드** 또는 얇은 차광 가드를 사용하세요.
- `debloat_s9.ps1`로 비행기 모드(Wi-Fi만 ON) 및 백그라운드 프로세스 제한(`max_cached_processes=2`)을 적용해 대기 발열과 CPU 스케줄링 지터를 줄입니다.
- 비루팅 상태에서는 S9 하드웨어 충전 컷오프를 직접 제어할 수 없으므로, **5V 1A~1.5A 저속 USB 포트** 또는 차량 시거잭 타이머 어댑터를 사용하면 과열을 크게 완화할 수 있습니다.

---

## 2. 루팅(Magisk) + ACC 45~55% 및 자동 부팅 통합 (`root/`)

갤럭시 S9 한국판(`SM-G960N`, `starlteks`, Android 10 `QP1A.190711.020.G960NKSU5FVG2`)에서 배터리를 장기간 차량에 상시 장착할 수 있도록 **`root/` 자동화 스크립트**와 **앱 내 실시간 ACC 상태·기상 로직**이 통합되어 있습니다.

### 2.1 제공 스크립트 (`root/`)
| 스크립트 | 용도 |
|---|---|
| `root/check_root_status.ps1` | `su`/Magisk, ACC 모듈·데몬·설정, `/system/bin/lpm`, 배터리/`vbus_value` 상태 점검 |
| `root/setup_acc_50.ps1` / `setup_acc_50.sh` | `pc=55`, `rc=45`, `mt=42`, `ct=38`, `prioritize_batt_idle_mode=true` 적용 및 `accd` 재시작·검증 |
| `root/setup_autoboot_lpm.sh` | `/system/bin/lpm` 원본 `.bak` 백업 후 자동 부팅 스크립트 교체 (파티션 rw 안전 가드 포함) |
| `root/restore_lpm.sh` | `/system/bin/lpm.bak`을 원본으로 복구 |

### 2.2 실행 순서
```powershell
# 1) 루팅 / Magisk / ACC / lpm 상태 점검
.\root\check_root_status.ps1

# 2) ACC 45~55% / 42°C 충전 차단 적용 및 검증
.\root\setup_acc_50.ps1
```
> **참고**: vr25 ACC(`v2023.10.16` 검증)는 Magisk `service.sh`를 통해 부팅 시 `config.txt`와 `accd`를 자동 적용하므로 별도의 `apply_on_boot=true` 옵션 없이 `/data/adb/modules/acc/disable` 플래그만 제거하면 됩니다.

### 2.3 앱 연동 로직 (`ThermalPowerMonitor.kt`, `PowerConnectionReceiver.kt`, `MainActivity.kt`)
- **ACC 실시간 상태 표시**: ACC 감지 시 백그라운드 저우선순위 워커(`hud-acc-poll`, 15초 주기, `2.5s` 타임아웃)가 `config.txt`와 `acc -i`를 읽어 상태바에 **`ACC 45-55% (IDLE)`** 형태로 표시합니다.
- **비루팅 고잔량 경고**: 비루팅 상태에서 USB 전원 연결 + 배터리 **80% 이상**이면 상태바에 **`⚠ 충전 제한 미적용 (루팅 필요)`** 경고를 주황색으로 표시합니다.
- **Magisk 권한 안내**: 앱이 `su`를 1회 호출했을 때 거부되면(`exit != 0`) 팝업 반복을 막기 위해 자동 폴링을 즉시 중지하고 `ACC 감지됨 (권한 필요)`로 표시합니다. Magisk 앱 → 수퍼유저 탭에서 `Casper S9 HUD`(`com.casper.s9hud`)에 권한을 허용하면 실시간 ACC 상태가 표시됩니다.
- **ACC 안전 전원 분리 가드 (`vbus_value`)**: 삼성 S9 커널은 ACC가 `batt_slate_mode=1`(충전 차단/아이들)로 전환할 때 `usb/online`을 `0`으로 내려 `ACTION_POWER_DISCONNECTED`가 발생할 수 있습니다. 앱은 `/sys/class/sec/switch/vbus_value >= 4`(외부 5V 유지 여부)를 먼저 확인해 실제 시동 OFF일 때만 15초 절전 카운트다운을 시작합니다.
- **빠른 기상 & 저전력 대기**:
  - 시동 ON(`ACTION_POWER_CONNECTED` / `BOOT_COMPLETED`): `SCREEN_BRIGHT_WAKE_LOCK | ACQUIRE_CAUSES_WAKEUP` 단기 WakeLock(5초)으로 즉시 화면을 깨우고 `MainActivity`를 최상단으로 복귀시킵니다.
  - 시동 OFF(15초 만료): 화면 소등(`0.01f`) + `FLAG_KEEP_SCREEN_ON` 해제 + 조도센서/UDP/TCP/상태 갱신/ACC 폴링을 중지해 대기 전력을 최소화하며, 터치 또는 전원 재연결 시 즉시 복구됩니다.

### 2.4 시동 ON 자동 부팅 (Samsung `lpm` 교체 / 복구)
배터리가 완전 방전되었거나 전원이 완전히 꺼진 상태에서 USB 전원이 들어오면 충전 애니메이션 대신 즉시 부팅되도록 합니다. (실행은 필요 시 수동으로 진행하세요.)
```powershell
# 교체 (원본은 /system/bin/lpm.bak 에 자동 백업, rw 마운트 실패 시 안전 중단)
adb push root\setup_autoboot_lpm.sh /data/local/tmp/
adb shell "su -c 'sh /data/local/tmp/setup_autoboot_lpm.sh'"

# 복구
adb push root\restore_lpm.sh /data/local/tmp/
adb shell "su -c 'sh /data/local/tmp/restore_lpm.sh'"
```
> Android 10 system-as-root(SAR) 구조에서 `/system`이 읽기 전용으로 유지되면 스크립트가 원본을 건드리지 않고 안전하게 중단합니다. 그 경우 Magisk 모듈 오버레이로 동일 스크립트를 배치하세요.
