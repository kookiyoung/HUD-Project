#!/system/bin/sh
# Casper-S9-HUD: Replace Samsung offline charging animation (/system/bin/lpm) with auto-boot.
# SAFETY:
#  - Backs up original binary to .bak once (never overwrites existing backup).
#  - Handles Magisk read-only /system/bin tmpfs magic mounts via non-recursive bind mount of `/`.
#  - Overwrites in-place to preserve the underlying inode on sda18 (offline sec-charger boot).
#  - Preserves permissions (0755), owner (0:2000), and SELinux label (u:object_r:lpm_exec:s0).
#  - Remounts `/` back to read-only on exit. Restore anytime with restore_lpm.sh.

set -u

MARKER="CASPER_S9_HUD_AUTOBOOT"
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

LPM_PATH=""
for candidate in /system/bin/lpm /vendor/bin/lpm; do
    if [ -f "$candidate" ]; then
        LPM_PATH="$candidate"
        break
    fi
done

if [ -z "$LPM_PATH" ]; then
    echo "[ERROR] lpm binary not found (/system/bin/lpm or /vendor/bin/lpm)." >&2
    exit 2
fi

LPM_DIR="$(dirname "$LPM_PATH")"

echo "[1/4] Target lpm binary: $LPM_PATH"
echo "[2/4] Remounting underlying root/system read-write..."
if mount -o remount,rw / 2>/dev/null || mount -o remount,rw /system 2>/dev/null || mount -o remount,rw "$LPM_DIR" 2>/dev/null; then
    DID_REMOUNT=1
fi

REAL_LPM="$LPM_PATH"
REAL_DIR="$LPM_DIR"
TEST_FILE="${REAL_DIR}/.casper_rw_test.$$"

if ! (touch "$TEST_FILE" 2>/dev/null && rm -f "$TEST_FILE" 2>/dev/null); then
    echo "[INFO] $LPM_DIR is masked read-only (e.g. Magisk tmpfs); binding real '/' to $BIND_DIR..."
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
    REAL_LPM="${BIND_DIR}${LPM_PATH}"
    REAL_DIR="$(dirname "$REAL_LPM")"
    TEST_FILE="${REAL_DIR}/.casper_rw_test.$$"
    if ! (touch "$TEST_FILE" 2>/dev/null && rm -f "$TEST_FILE" 2>/dev/null); then
        echo "[ERROR] Underlying $REAL_DIR is still read-only; aborting safely." >&2
        exit 3
    fi
fi

REAL_BAK="${REAL_LPM}.bak"

if [ ! -f "$REAL_LPM" ]; then
    echo "[ERROR] Real lpm binary not found at $REAL_LPM." >&2
    exit 2
fi

if grep -q "$MARKER" "$REAL_LPM" 2>/dev/null; then
    echo "[OK] $REAL_LPM is already patched with $MARKER."
    ls -laZ "$REAL_LPM" "$REAL_BAK" 2>/dev/null || true
    exit 0
fi

if [ ! -f "$REAL_BAK" ]; then
    echo "[3/4] Backing up original binary to $REAL_BAK..."
    cp -p "$REAL_LPM" "$REAL_BAK" || {
        echo "[ERROR] Failed to create backup at $REAL_BAK; aborting." >&2
        exit 4
    }
    chmod 755 "$REAL_BAK" 2>/dev/null || true
else
    echo "[3/4] Existing backup preserved: $REAL_BAK"
fi

echo "[4/4] Writing auto-boot script in-place to $REAL_LPM..."
cat > "$REAL_LPM" <<'EOF'
#!/system/bin/sh
# CASPER_S9_HUD_AUTOBOOT
sleep 2
/system/bin/reboot
EOF

if [ $? -ne 0 ]; then
    echo "[ERROR] Failed to write $REAL_LPM. Attempting immediate restore from $REAL_BAK..." >&2
    cp -pf "$REAL_BAK" "$REAL_LPM" 2>/dev/null || true
    exit 5
fi

chmod 755 "$REAL_LPM"
chown 0:2000 "$REAL_LPM" 2>/dev/null || true
chcon u:object_r:lpm_exec:s0 "$REAL_LPM" 2>/dev/null || restorecon "$REAL_LPM" 2>/dev/null || true
sync

echo "--- Verified on underlying filesystem ---"
ls -laZ "$REAL_LPM" "$REAL_BAK" 2>&1 || true
echo "--- Content ---"
cat "$REAL_LPM" 2>&1 || true

echo "[OK] $LPM_PATH replaced with auto-boot script. Restore anytime with restore_lpm.sh."
exit 0
