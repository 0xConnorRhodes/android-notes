#!/usr/bin/env bash
# notes grayscale-high-contrast — while the phone's accessibility grayscale
# (color-correction daltonizer) is on, the app must switch to the Modus
# high-contrast theme (modus vivendi in dark mode, modus operandi in light)
# and switch back when grayscale is turned off — live, without a restart.
#
# Deterministic pixel assertions (no vision model needed):
#   dark mode: app background default #1c1b1f (lum ~27) vs modus vivendi
#   #000000 (lum 0) — median of a text-free patch flips < 8.
#   light mode: the Add FAB is primaryContainer — default #00352F (very dark)
#   vs modus operandi #ccdfff (very light) — corner patch percentiles flip.
. "$(dirname "${BASH_SOURCE[0]}")/../lib.sh"

PKG="${E2E_PKG:-com.connor.notes}"
# The app must never sync while under test: disable sync before the first launch.
e2e_disable_app_sync "$PKG"

set_gray() { # on|off
    if [ "$1" = on ]; then
        adb_e shell settings put secure accessibility_display_daltonizer_enabled 1
        adb_e shell settings put secure accessibility_display_daltonizer 0
    else
        adb_e shell settings put secure accessibility_display_daltonizer_enabled 0
        adb_e shell settings put secure accessibility_display_daltonizer -1
    fi
}

restore() {
    set_gray off
    adb_e shell cmd uimode night no >/dev/null
}
trap restore EXIT

check() { # NAME FILE MODE x0 y0 x1 y1 lo hi
    local name="$1" file="$2" mode="$3" x0="$4" y0="$5" x1="$6" y1="$7" lo="$8" hi="$9"
    local out rc
    out=$(python3 /dev/stdin "$file" "$mode" "$x0" "$y0" "$x1" "$y1" "$lo" "$hi" <<'PYEOF'
import struct, sys, zlib

def read_png(path):
    data = open(path, 'rb').read()
    assert data[:8] == b'\x89PNG\r\n\x1a\n', 'not a png'
    pos, idat, w, h, stride = 8, b'', None, None, None
    while pos < len(data):
        (ln,) = struct.unpack('>I', data[pos:pos+4])
        typ, chunk = data[pos+4:pos+8], data[pos+8:pos+8+ln]
        pos += 12 + ln
        if typ == b'IHDR':
            w, h, depth, ctype = struct.unpack('>IIBB', chunk[:10])
            assert depth == 8 and ctype == 6, 'expect 8-bit rgba'
            stride = w * 4
        elif typ == b'IDAT':
            idat += chunk
        elif typ == b'IEND':
            break
    raw = zlib.decompress(idat)
    out = bytearray(h * stride)
    prev = bytearray(stride)
    p = 0
    for y in range(h):
        f = raw[p]; p += 1
        line = bytearray(raw[p:p + stride]); p += stride
        if f == 1:
            for i in range(4, stride): line[i] = (line[i] + line[i - 4]) & 0xFF
        elif f == 2:
            for i in range(stride): line[i] = (line[i] + prev[i]) & 0xFF
        elif f == 3:
            for i in range(stride):
                a = line[i - 4] if i >= 4 else 0
                line[i] = (line[i] + ((a + prev[i]) >> 1)) & 0xFF
        elif f == 4:
            for i in range(stride):
                a = line[i - 4] if i >= 4 else 0
                b = prev[i]; c = prev[i - 4] if i >= 4 else 0
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pr) & 0xFF
        out[y * stride:(y + 1) * stride] = line
        prev = line
    return w, h, out

def lum(px, i):
    return 0.299 * px[i] + 0.587 * px[i + 1] + 0.114 * px[i + 2]

w, h, px = read_png(sys.argv[1])
mode, x0, y0, x1, y1, lo, hi = (
    sys.argv[2], *[float(v) for v in sys.argv[3:7]], *[float(v) for v in sys.argv[7:9]])
X0, X1 = int(w * x0), int(w * x1); Y0, Y1 = int(h * y0), int(h * y1)
vals = sorted(lum(px, (y * w + x) * 4) for y in range(Y0, Y1, 4) for x in range(X0, X1, 4))
if mode == 'median':
    v = vals[len(vals) // 2]
else:
    v = vals[int(len(vals) * int(mode[1:]) / 100)]
print(f"{mode}={v:.1f} (want [{lo},{hi}])")
sys.exit(0 if lo <= v <= hi else 1)
PYEOF
    ) && rc=0 || rc=$?
    if [ "$rc" -ne 0 ]; then
        echo "e2e: FAIL $name — $out"
        exit 1
    fi
    echo "e2e: ok $name — $out"
}

# --- dark mode: background flips #141218 → #000000 ---
# Pre-grant the notification permission the first run would prompt for —
# the system dialog covers the whole UI and fails every pixel check.
adb_e shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb_e shell cmd uimode night yes >/dev/null
e2e_launch "$PKG"
e2e_wait_text "Notes" 30
sleep 2
e2e_screenshot 01-dark-normal
check "dark/normal background (default #141218)" "$E2E_OUT/01-dark-normal.png" median 0.002 0.30 0.010 0.70 12 28
check "dark/normal FAB (default primaryContainer #00352f)" "$E2E_OUT/01-dark-normal.png" median 0.855 0.808 0.925 0.842 25 50

set_gray on
sleep 2
e2e_screenshot 02-dark-modus-vivendi
check "dark/grayscale background (modus vivendi #000000)" "$E2E_OUT/02-dark-modus-vivendi.png" median 0.002 0.30 0.010 0.70 0 4
check "dark/grayscale FAB (modus vivendi primaryContainer #1640b0)" "$E2E_OUT/02-dark-modus-vivendi.png" median 0.855 0.808 0.925 0.842 55 75

set_gray off
sleep 2
e2e_screenshot 03-dark-restored
check "dark/restored background (back to #141218)" "$E2E_OUT/03-dark-restored.png" median 0.002 0.30 0.010 0.70 12 28
check "dark/restored FAB (back to #00352f)" "$E2E_OUT/03-dark-restored.png" median 0.855 0.808 0.925 0.842 25 50

# --- light mode: FAB primaryContainer flips #00352f → #ccdfff (the light
# --- backgrounds #fffbfe vs #ffffff are too close to tell apart) ---
adb_e shell cmd uimode night no >/dev/null
sleep 2
e2e_screenshot 04-light-normal
check "light/normal FAB (default primaryContainer #00352f)" "$E2E_OUT/04-light-normal.png" median 0.855 0.808 0.925 0.842 25 50

set_gray on
sleep 2
e2e_screenshot 05-light-modus-operandi
check "light/grayscale FAB (modus operandi primaryContainer #ccdfff)" "$E2E_OUT/05-light-modus-operandi.png" median 0.855 0.808 0.925 0.842 200 240

echo "e2e: grayscale-high-contrast scenario passed"
