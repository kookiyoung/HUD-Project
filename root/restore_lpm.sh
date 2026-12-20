#!/system/bin/sh
# Casper-S9-HUD: Restore original Samsung offline charging binary (/system/bin/lpm.bak -> /system/bin/lpm).
# Handles Magisk read-only /system/bin tmpfs magic mounts via non-recursive bind mount of `/`.

set -u

BIND_DIR="/data/local/tmp/casper_sys_rw"
DID_BIND=0
DID_REMOUNT=0

cleanup() {
    if [ "$DID_BIND" -eq 1 ]; then
        umount "$BIND_DIR" 2>/dev/null || true
        rmdir "$BIND_DIR" 2>/dev/null || true
        DID_BIND=0
    fi
    if [ "$DID_REMOUNT" -eq 1 ]; then
        sync
        mount -o remount,ro / 2>/dev/null || mount -o remount,ro /system 2>/dev/null || true
        DID_REMOUNT=0
    fi
}
trap cleanup EXIT

if [ "$(id -u)" -ne 0 ]; then
    echo "[ERROR] Root (uid=0) is required." >&2
    exit 1
fi

echo "[1/3] Remounting underlying root/system read-write..."
if mount -o remount,rw / 2>/dev/null || mount -o remount,rw /system 2>/dev/null; then
    DID_REMOUNT=1
fi

BASE=""
TEST_FILE="/system/bin/.casper_rw_test.$$"
if ! (touch "$TEST_FILE" 2>/dev/null && rm -f "$TEST_FILE" 2>/dev/null); then
    echo "[INFO] /system/bin is masked read-only (e.g. Magisk tmpfs); binding real '/' to $BIND_DIR..."
    mkdir -p "$BIND_DIR" || {
        echo "[ERROR] Failed to create $BIND_DIR." >&2
        exit 3
    }
    mount --bind / "$BIND_DIR" || {
        rmdir "$BIND_DIR" 2>/dev/null || true
        echo "[ERROR] Failed to bind-mount '/' to $BIND_DIR." >&2
        exit 3
    }
    DID_BIND=1
    BASE="$BIND_DIR"
fi

LPM_PATH=""
for candidate in /system/bin/lpm /vendor/bin/lpm; do
    if [ -f "${BASE}${candidate}.bak" ]; then
        LPM_PATH="$candidate"
        break
    fi
done

if [ -z "$LPM_PATH" ]; then
    echo "[ERROR] No backup found (${BASE}/system/bin/lpm.bak or ${BASE}/vendor/bin/lpm.bak)." >&2
    exit 2
fi

REAL_LPM="${BASE}${LPM_PATH}"
REAL_BAK="${REAL_LPM}.bak"
REAL_DIR="$(dirname "$REAL_LPM")"
TEST_FILE="${REAL_DIR}/.casper_rw_test.$$"

if ! (touch "$TEST_FILE" 2>/dev/null && rm -f "$TEST_FILE" 2>/dev/null); then
    echo "[ERROR] Underlying $REAL_DIR is read-only; cannot restore $LPM_PATH." >&2
    exit 3
fi

echo "[2/3] Restoring $REAL_BAK -> $REAL_LPM (in-place)..."
cp -pf "$REAL_BAK" "$REAL_LPM" || {
    echo "[ERROR] Failed to restore backup into $REAL_LPM." >&2
    exit 4
}
rm -f "$REAL_BAK"

chmod 755 "$REAL_LPM"
chown 0:2000 "$REAL_LPM" 2>/dev/null || true
chcon u:object_r:lpm_exec:s0 "$REAL_LPM" 2>/dev/null || restorecon "$REAL_LPM" 2>/dev/null || true
sync

echo "[3/3] Restored:"
ls -laZ "$REAL_LPM" 2>&1 || true
echo "[OK] Restored original $LPM_PATH."
exit 0
