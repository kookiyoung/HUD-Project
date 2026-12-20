#!/system/bin/sh
# Casper-S9-HUD: Configure ACC (Advanced Charging Controller) to 45-55% / 42C thermal cutoff.
# Compatible with vr25 ACC (verified on v2023.10.16 / Galaxy S9 SM-G960N).

set -u

if [ "$(id -u)" -ne 0 ]; then
    echo "[ERROR] Root (uid=0) is required. Run via: su -c 'sh setup_acc_50.sh'" >&2
    exit 1
fi

ACC_BIN=""
for candidate in /sbin/acc /dev/.vr25/acc/acc /data/adb/vr25/acc/acc.sh; do
    if [ -x "$candidate" ]; then
        ACC_BIN="$candidate"
        break
    fi
done

if [ -z "$ACC_BIN" ]; then
    echo "[ERROR] ACC CLI not found. Install the Magisk ACC module first (/data/adb/modules/acc)." >&2
    exit 2
fi

if [ ! -d /data/adb/modules/acc ]; then
    echo "[ERROR] /data/adb/modules/acc directory not found." >&2
    exit 2
fi

# Ensure ACC starts automatically on boot (vr25 ACC applies config.txt via Magisk service.sh).
if [ -f /data/adb/modules/acc/disable ]; then
    echo "[INFO] Re-enabling /data/adb/modules/acc (removing disable flag)..."
    rm -f /data/adb/modules/acc/disable
fi

echo "[1/4] Applying ACC thresholds: pause=55%, resume=45%, max_temp=42C, cooldown_temp=38C..."
"$ACC_BIN" -s pc=55 rc=45 mt=42 ct=38 || {
    echo "[ERROR] Failed to apply pc/rc/mt/ct settings." >&2
    exit 3
}

echo "[2/4] Prioritizing battery idle (bypass) mode..."
"$ACC_BIN" -s prioritize_batt_idle_mode=true || {
    echo "[WARN] Failed to set prioritize_batt_idle_mode=true; continuing." >&2
}

echo "[3/4] Restarting ACC daemon..."
# Detach stdio so adb shell never hangs waiting on daemon-inherited file descriptors.
"$ACC_BIN" -D restart </dev/null >/dev/null 2>&1 || {
    echo "[WARN] 'acc -D restart' returned non-zero; trying start..." >&2
    "$ACC_BIN" -D start </dev/null >/dev/null 2>&1 || true
}
sleep 2

echo "[4/4] Verifying ACC config, daemon, and live status..."
CONF="/data/adb/vr25/acc-data/config.txt"
if [ -f "$CONF" ]; then
    echo "--- config.txt ---"
    grep -E '^(capacity|temperature|prioritizeBattIdleMode|chargingSwitch)=' "$CONF" || true
fi

echo "--- acc -D ---"
"$ACC_BIN" -D || true

echo "--- acc -i (summary) ---"
"$ACC_BIN" -i 2>&1 | grep -E '^[[:space:]]*(CAPACITY|STATUS|CURRENT_NOW|VOLTAGE_NOW|POWER_NOW|TEMP|CHARGE_TYPE)=' | head -n 12 || true

echo "[OK] ACC 45-55% / 42C configuration complete."
exit 0
