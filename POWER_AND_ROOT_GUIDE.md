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

## 2. 선택 확장: 루팅(Magisk) + ACC 연동 가이드

갤럭시 S9 한국판(`SM-G960N`, Exynos 9810)에서 배터리를 장기간 차량에 상시 장착해야 할 경우, Magisk 루팅 후 **ACC(Advanced Charging Controller)** 모듈을 적용해 45~60% 충전 유지 및 고온 충전 차단을 구성할 수 있습니다.

### 2.1 ACC 설치 및 권장 설정
1. Magisk로 루팅 후 ACC 최신 릴리스 zip 플래시 및 재부팅
2. Termux 또는 `adb shell su`에서 권장 파라미터 적용:
   ```sh
   # 60% 도달 시 충전 중지(pause_capacity), 45% 이하 재충전(resume_capacity)
   # 42°C 이상 시 강제 충전 차단(max_temp), 재개 37°C, 쿨다운 간격 조정
   acc -s pc=60 rc=45 sc=10 mt=42 rt=37 mcc=500
   acc -s prioritize_batt_idle_mode=true
   ```
3. 동작 상태 확인:
   ```sh
   acc -i
   acc -t   # 현재 S9 커널에서 지원하는 충전 차단/바이패스 컨트롤 스위치 테스트
   ```
   > Exynos 9810 S9 커널은 `/sys/class/power_supply/battery/batt_slate_mode` 또는 `store_mode` 스위치를 통해 충전 중지 및 배터리 유지 모드를 지원하는 경우가 많습니다. `acc -t` 출력에서 `idleMode: true` 항목을 우선 선택하세요.

### 2.2 `ThermalPowerMonitor.kt` 내 ACC 체크 훅 구조
현재 앱은 루트 권한(`su`)을 호출하지 않는 **안전한 비루팅 파일 존재 프로브**만 수행합니다:

```kotlin
private fun probeAccHook(): Pair<Boolean, String> {
    val candidates = listOf(
        "/dev/.vr25/acc/acc.sh",
        "/data/adb/vr25/acc/acc.sh",
        "/sbin/acc"
    )
    val found = candidates.firstOrNull { File(it).exists() }
    return if (found != null) {
        true to "ACC hook detected ($found)"
    } else {
        false to "Non-root (ACC hook ready)"
    }
}
```

루팅 완료 후 앱 내부에서 실시간 ACC 상태(충전 정지 여부, 현재 전류, 제한 퍼센트)를 HUD 설정 오버레이에 표시하려면 `ThermalPowerMonitor.kt`의 `probeAccHook()`를 아래처럼 확장하면 됩니다(반드시 **별도 저우선순위 워커 스레드**에서만 10~30초 주기로 호출해 UDP 수신 스레드를 절대 건드리지 마세요):

```kotlin
// 루팅 기기 전용 확장 예시 (비루팅 기본 빌드에서는 미호출)
// Runtime.getRuntime().exec(arrayOf("su", "-c", "acc -i"))
// 출력에서 STATUS, CAPACITY, TEMP, CURRENT_NOW, PAUSE_CAPACITY 파싱
```

### 2.3 시동 ON 시 자동 부팅 (Samsung `lpm` 오버레이)
배터리가 완전히 방전되었거나 전원을 껐다 켠 뒤 USB 전원이 인가되었을 때 **충전 애니메이션 화면(`lpm`) 대신 즉시 부팅**하게 하려면(Magisk 필수):
- Magisk 모듈로 `/system/bin/lpm`(또는 `/vendor/bin/lpm` — 모델/펌웨어에 따라 확인)을 아래 셸 스크립트로 오버레이합니다:
  ```sh
  #!/system/bin/sh
  /system/bin/reboot
  ```
- 실행 권한 `chmod 755` 부여 후 재부팅하면, 차량 시동 ON -> USB 전원 인가 -> 자동 부팅 -> `PowerConnectionReceiver` (`BOOT_COMPLETED`) -> `Casper-S9-HUD` 자동 실행까지 무인 동작이 가능합니다.
- 주의: 배터리 완전 방전 직후 무한 리부트를 막기 위해 실제 적용 시 최소 전압/잔량 체크 또는 3초 지연 로직을 추가하는 것을 권장합니다.
