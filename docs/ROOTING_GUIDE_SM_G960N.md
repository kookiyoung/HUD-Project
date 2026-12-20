# 갤럭시 S9 (`SM-G960N`) 루팅 준비 및 실행 가이드 (Magisk + ACC)

이 문서는 현재 연결된 **한국판 갤럭시 S9 (`SM-G960N`, `starlteks`, Exynos 9810)**을 `Casper-S9-HUD` 차량용 상시 거치 환경(Magisk 루트 + ACC 충전 상한/온도 차단)으로 전환하기 위한 맞춤형 가이드입니다.

> [!CAUTION]
> **되돌릴 수 없는 변경 사항 — 진행 전 반드시 확인하세요!**
> 1. **Knox 워런티 비트 영구 상승 (`0x0` → `0x1`)**: 부트로더 언락 및 커스텀 패치 `AP` 플래싱 시 Knox 퓨즈가 영구적으로 손상됩니다. **삼성페이, 보안 폴더, 삼성패스 등 Knox 기반 기능을 영구적으로 사용할 수 없게 되며**, 순정 펌웨어로 복구해도 `0x0`으로 돌아오지 않습니다. HUD 전용 공기계인지 다시 한 번 확인하세요.
> 2. **내부 저장소 전체 초기화**: 부트로더 언락 및 `CSC` 클린 플래싱 과정에서 앱·사진·다운로드 등 내부 데이터가 모두 삭제됩니다. 현재 폰에 사용자 파일이 **약 660MB** 있으므로 보존이 필요하면 먼저 백업하세요(`.\scripts\backup_s9_media.ps1`).

---

## 1. 현재 기기 및 PC 준비 상태 (실측 확인)

### 1.1 연결된 갤럭시 S9 상태 (`2311e334f60c7ece`)
| 항목 | 값 | 비고 |
|---|---|---|
| 모델 / 코드네임 | `SM-G960N` (`starlteks`) | Exynos 9810 (한국판, 부트로더 언락 지원) |
| 현재 펌웨어 (AP / BL) | `G960NKSU5FVG2` | Android 10 (API 29), 보안 패치 `2022-02-01` |
| 모뎀 (CP) | `G960NKOU5FVA1` | — |
| CSC | `G960NOKR5FVG2` (`KOO`) | 한국 자급제(오픈) |
| `first_api_level` | `26` | Oreo 출고 기기 |
| 부트로더 잠금 (`ro.boot.flash.locked`) | `1` (잠김) | 언락 필요 |
| OEM 잠금 해제 지원 (`ro.oem_unlock_supported`) | `1` (지원) | — |
| OEM 잠금 해제 스위치 (`sys.oem_unlock_allowed`) | `0` (OFF) | 개발자 옵션에서 ON 필요 |
| Knox 워런티 비트 (`ro.boot.warranty_bit`) | `0` (`0x0`) | 미손상 |
| 로그인 계정 (FRP 위험) | 없음 | 초기화 후 구글/삼성 계정 잠금 위험 낮음 |
| 내부 저장소 사용자 데이터 | 약 660MB | `DCIM` 551MB, `Download` 57MB, `Music` 53MB, `Pictures` 588KB, `Movies` 64KB, `KakaoTalk` 28KB |
| 배터리 | 100% (USB 연결) | 플래싱 권장 기준 ≥ 60% 충족 |

### 1.2 PC 환경 및 다운로드 완료 파일 (`rooting/` — Git 무시됨)
- **설치 확인 도구**: `Samsung USB Driver for Mobile Phones 1.9.0.0`, `7-Zip 26.02 (x64)`, `adb`
- **다운로드 완료 (공식 GitHub 릴리스)**:

| 파일 | 버전 | 경로 | SHA-256 |
|---|---|---|---|
| `Magisk-v31.1.apk` | `v31.1` (Stable) | `rooting\packages\Magisk-v31.1.apk` | `89CEFAC0A318AFA39FB3880C45C87B036C05BC1EBF02A7A715B7F8D7C26AC6E7` |
| `acc_v2023.10.16_202310160.zip` | `v2023.10.16` (Stable) | `rooting\packages\acc_v2023.10.16_202310160.zip` | `FE071F77A6300F1C14AEE1FFC8E22452E448635A7A40E6D97480F3B44FB8C795` |
| `bifrost-2.1.4-windows-amd64.zip` | `2.1.4` | `rooting\tools\bifrost-2.1.4-windows-amd64.zip` | `472E4FCC290D4A403F5469814624BC895FFF8883B342E4FAD259D402C019F59D` |
| Bifrost 실행 파일 | `2.1.4` | `rooting\tools\Bifrost\bin\Bifrost.exe` | 압축 해제 완료 |

> [!NOTE]
> PC에 Android 에뮬레이터(`emulator-5554`)가 함께 실행 중일 수 있습니다. 새로 추가된 보조 스크립트(`backup_s9_media.ps1`, `check_root_prep.ps1`, `setup_s9_root_hud.ps1`)는 모두 `SM-G960N`을 자동으로 식별하여 에뮬레이터를 건드리지 않습니다. 직접 `adb` 명령을 실행할 때도 `-s 2311e334f60c7ece`를 명시하세요.

---

## 2. 준비 단계 체크리스트

### 1단계: (선택) 사용자 미디어 백업
부트로더 언락 전 사진·음악·다운로드 파일(약 660MB)을 PC에 보관하려면 실행하세요.
```powershell
.\scripts\backup_s9_media.ps1
```
백업 경로: `rooting\backup\<yyyyMMdd_HHmmss>\`

### 2단계: 순정 펌웨어 다운로드 (Bifrost)
1. `rooting\tools\Bifrost\bin\Bifrost.exe`를 실행합니다.
2. 모델과 지역 코드를 입력합니다:
   - **Model**: `SM-G960N`
   - **Region (CSC)**: `KOO`
3. 최신 순정 펌웨어(**`G960NKSU5FVG2`**)를 확인하고 다운로드합니다.
4. 다운로드된 zip 파일을 `rooting\firmware\` 폴더에 압축 해제하여 아래 4개(및 `HOME_CSC`) 파일이 있는지 확인합니다:
   - `BL_G960NKSU5FVG2*.tar.md5`
   - `AP_G960NKSU5FVG2*.tar.md5`
   - `CP_G960NKOU5FVA1*.tar.md5`
   - `CSC_OKR_G960NOKR5FVG2*.tar.md5` (`HOME_CSC`가 아님)

### 3단계: Odin3 v3.14.4 준비 및 무결성 검증
- **Odin3 v3.14.4**는 삼성 비공개 유틸리티이므로 신뢰할 수 있는 커뮤니티 아카이브(예: XDA Developers Odin3 스레드 또는 SamFw)에서 **`Odin3_v3.14.4.zip`**을 직접 내려받아 `rooting\tools\Odin3\` 폴더에 저장하고 압축을 풉니다.
- 아래 스크립트를 실행하여 `Odin3_v3.14.4.zip`의 SHA-256 해시 및 전체 준비 상태를 한 번에 확인하세요:
  ```powershell
  .\scripts\check_root_prep.ps1
  ```
- 기대 해시 (`Odin3_v3.14.4.zip`):
  ```text
  5445D26F2E089E635A1EEBD826BFF916A0264FB581937DB4DE6D6DBD332B4264
  ```

### 4단계: Magisk 앱으로 `AP` 파일 패치
> `Magisk-v31.1.apk`는 이미 S9에 설치되어 있습니다(만약 초기화 후 재설치가 필요하면 `adb -s 2311e334f60c7ece install -r rooting\packages\Magisk-v31.1.apk` 실행).

1. 추출한 순정 `AP` 파일을 폰으로 전송합니다(파일이 크므로 경로를 정확히 지정):
   ```powershell
   adb -s 2311e334f60c7ece push "rooting\firmware\AP_G960NKSU5FVG2*.tar.md5" /sdcard/Download/
   ```
   *(PowerShell에서 와일드카드가 풀리지 않으면 실제 파일명을 지정하세요.)*
2. 폰에서 **Magisk** 앱을 열고 메인 화면의 **`Ramdisk`** 항목을 확인합니다.
   - `SM-G960N`은 `first_api_level=26`(Oreo 출고) 기기이므로 일반적으로 **`Ramdisk: Yes`**로 표시됩니다.
   - `Ramdisk: Yes`라면 설치 화면에서 **Recovery Mode(리커버리 모드)를 체크하지 않고** 진행하세요.
   - 만약 **`Ramdisk: No`**로 표시되는 경우에만 **Recovery Mode**에 체크해야 하며, 이후 부팅 시 리커버리 키 조합으로 루트 모드로 부팅해야 합니다.
3. Magisk 앱에서 **설치(Install)** → **파일 선택 및 패치(Select and Patch a File)** → `/sdcard/Download/AP_G960NKSU5FVG2*.tar.md5` 선택 → **시작(LET'S GO)**.
4. 패치가 끝나면 `Download` 폴더에 생성된 `magisk_patched_*.tar` 파일을 PC로 가져옵니다:
   ```powershell
   adb -s 2311e334f60c7ece shell ls /sdcard/Download/magisk_patched_*.tar
   adb -s 2311e334f60c7ece pull /sdcard/Download/magisk_patched_<생성된이름>.tar rooting\firmware\
   ```

---

## 3. 부트로더 언락 및 플래싱 절차

### 5단계: 부트로더 언락 (데이터 전체 초기화됨)
1. 폰 **설정 → 휴대전화 정보 → 소프트웨어 정보 → 빌드번호** 7회 탭하여 개발자 옵션 활성화 (이미 활성화됨).
2. **설정 → 개발자 옵션 → OEM 잠금 해제** 토글을 **ON**으로 변경합니다.
3. 폰 전원을 완전히 끕니다.
4. **빅스비 + 볼륨 하** 버튼을 동시에 누른 상태에서 PC와 USB 케이블로 연결합니다.
5. 경고 화면(Download Mode 진입 전)이 나타나면 **볼륨 상 버튼을 길게(Long Press)** 눌러 `Device unlock mode`로 진입한 뒤 안내에 따라 언락을 확정합니다.
6. 기기가 공장초기화되며 자동으로 재부팅됩니다.

### 6단계: KG/RMM 잠금 방지 및 최소 초기 설정
1. 부팅 후 최소한의 초기 설정을 마치고 **Wi-Fi를 연결**합니다(구글/삼성 계정 로그인 불필요).
2. **설정 → 휴대전화 정보 → 소프트웨어 정보 → 빌드번호** 7회 탭 → **개발자 옵션** 진입.
3. **`OEM 잠금 해제`** 항목이 **회색(비활성)이지만 ON 상태**로 유지되는지 확인합니다(KG/RMM 상태 정상 확인).
4. **USB 디버깅**을 다시 ON으로 켭니다.

### 7단계: Odin3로 패치된 펌웨어 플래싱
1. 폰 전원을 완전히 끕니다.
2. **빅스비 + 볼륨 하** 버튼을 동시에 누른 상태에서 PC와 USB 케이블로 연결합니다.
3. 경고 화면에서 **볼륨 상 버튼을 짧게** 눌러 **Download Mode**로 진입합니다.
4. PC에서 `rooting\tools\Odin3\Odin3 v3.14.4.exe`를 실행하고 `ID:COM` 포트에 파란색 `Added!!`가 표시되는지 확인합니다.
5. 각 슬롯에 아래 파일을 로드합니다(`AP`는 로드 시 수십 초~1분 소요):
   - **BL**: `rooting\firmware\BL_G960NKSU5FVG2*.tar.md5`
   - **AP**: `rooting\firmware\magisk_patched_*.tar` *(패치된 파일!)*
   - **CP**: `rooting\firmware\CP_G960NKOU5FVA1*.tar.md5`
   - **CSC**: `rooting\firmware\CSC_OKR_G960NOKR5FVG2*.tar.md5` *(반드시 `CSC`, `HOME_CSC` 아님!)*
6. **Options** 탭에서 **`Re-Partition`이 체크 해제**되어 있는지 확인합니다(`Auto Reboot`, `F. Reset Time` 기본 유지).
7. **Start** 버튼을 클릭하고 좌상단에 초록색 **`PASS!`**가 표시될 때까지 케이블을 절대 뽑지 마세요.

---

## 4. 루팅 후 설정 (Magisk + ACC + `Casper-S9-HUD`)

### 8단계: Magisk 마무리 및 ACC 설치/설정
1. 부팅 완료 후 초기 설정을 마치고 **USB 디버깅**을 켭니다.
2. `Magisk-v31.1.apk`를 재설치하고(스텁 앱만 있는 경우 포함) 앱을 실행합니다:
   ```powershell
   adb -s <새로인식된시리얼> install -r rooting\packages\Magisk-v31.1.apk
   ```
   - 앱에서 **추가 설정 필요** 팝업이 뜨면 **확인**을 눌러 자동 재부팅을 완료합니다.
   - 재부팅 후 Magisk 앱 **설정 → 슈퍼유저**에서 `com.android.shell` 권한 요청을 허용할 준비를 합니다.
3. ACC 모듈 설치 (폰 화면에서 ADB Shell 슈퍼유저 요청 **허용** 클릭):
   ```powershell
   .\scripts\setup_s9_root_hud.ps1 -InstallAcc
   ```
   *(필요 시 `debloat_s9.ps1`과 HUD APK 설치까지 함께 실행하려면 옵션 없이 `.\scripts\setup_s9_root_hud.ps1` 실행. 단, 에뮬레이터가 켜져 있다면 먼저 종료하는 것을 권장합니다.)*
4. **S9를 재부팅**한 뒤 권장 충전 제한(45~60% 유지, 42°C 차단, 37°C 재개, `idleMode` 우선) 적용 및 스위치 테스트 실행:
   ```powershell
   .\scripts\setup_s9_root_hud.ps1 -ConfigureAcc
   ```
   - 출력되는 `acc -t` 결과에서 `idleMode: true` 항목이 있는지 확인하세요.
   - 이후 최신 개발 버전 업데이트가 필요하면 루트 셸에서 `acc -u dev`를 실행할 수 있습니다.

### 9단계: (선택) 시동 ON 시 자동 부팅 (`lpm` 오버레이)
배터리 방전 또는 전원 종료 후 USB 전원 인가만으로 자동 부팅하게 하려면 [POWER_AND_ROOT_GUIDE.md](../POWER_AND_ROOT_GUIDE.md) 2.3절(`lpm` 오버레이)을 참고하세요.

---

## 문제 해결 빠른 참조
- **사전 점검 스크립트**: `.\scripts\check_root_prep.ps1`
- **Odin3에서 기기가 인식되지 않을 때**: 정품/데이터 지원 USB 케이블 사용, PC 후면 USB 2.0 포트 연결, `Samsung USB Driver 1.9.0.0` 재확인.
- **부팅 루프 또는 순정 복구 필요 시**: Download Mode 진입 후 Odin3에서 패치된 `AP` 대신 순정 `AP_G960NKSU5FVG2*.tar.md5`를 넣어 `BL` / `AP` / `CP` / `CSC`를 플래싱하면 순정 상태로 복구됩니다(단, Knox `0x1`은 복구 불가).
