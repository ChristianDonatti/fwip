#!/bin/bash
# E-reader mode on a screen the size of a Bigme B6 Color (1072x1448, 300 dpi): the e-ink look,
# no motion, colour pages made stronger, black and white pages in pure grey, page buttons in the
# library and the volume keys paging it, and the E-reader settings page.
set -x
APP=io.github.christiandonatti.fwip
OUT=repro
mkdir -p $OUT
exec > >(tee $OUT/log.txt) 2>&1
W=1072; H=1448
D=/data/user/0/$APP/files/Baixadas
note() { echo "::notice::$*"; }
shot() { sleep "${2:-2}"; timeout 40 adb shell screencap -p /sdcard/shot.png; timeout 40 adb pull /sdcard/shot.png "$OUT/$1.png" > /dev/null; note "$1"; }
ui() { timeout 60 python3 scripts/ui.py "$1"; }
has() { timeout 60 python3 -c "import sys; sys.path.insert(0, 'scripts'); import ui; sys.exit(0 if ui.find(sys.argv[1]) else 1)" "$1"; }
put() { timeout 20 adb exec-in "run-as $APP sh -c 'cat > $2'" < "$1"; }
openb() { timeout 20 adb shell am start -n $APP/.MainActivity -a $APP.OPEN_COMIC --es comic "file://$D/$1"; sleep "${2:-12}"; }
tap() { timeout 20 adb shell input tap "$1" "$2"; sleep "${3:-1.5}"; }
back() { timeout 20 adb shell input keyevent KEYCODE_BACK; sleep "${1:-2}"; }
key() { timeout 20 adb shell input keyevent "$1"; sleep "${2:-1.5}"; }
restart() { timeout 20 adb shell am force-stop $APP; timeout 20 adb shell am start -n $APP/.MainActivity; sleep "${1:-14}"; }
labels() { timeout 60 python3 scripts/ui.py '^@@nothing@@$' 2>&1 | head -c 1500; echo; }
crashes() {
  timeout 20 adb logcat -d -b crash > "$OUT/crash-$1.txt"
  [ -s "$OUT/crash-$1.txt" ] && note "CRASH after $1: $(head -c 600 $OUT/crash-$1.txt | tr '\n' ' ')"
  timeout 10 adb logcat -c -b crash
}

adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell settings put system screen_off_timeout 1800000
adb shell svc power stayon true
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell wm size ${W}x${H}
adb shell wm density 300
timeout 10 adb logcat -c -b crash

# A black and white comic: the first sample made grey on yellowed paper, as old scans are.
python3 - <<'PY'
import zipfile, io
from PIL import Image, ImageOps
src = zipfile.ZipFile('comics/PepperCarrot_01.cbz')
out = zipfile.ZipFile('/tmp/Old_Scan_01.cbz', 'w')
for n in sorted(src.namelist()):
    if not n.lower().endswith(('.jpg', '.jpeg', '.png', '.webp')): continue
    im = ImageOps.grayscale(Image.open(io.BytesIO(src.read(n))))
    im = ImageOps.colorize(im, (40, 36, 30), (226, 214, 182))
    b = io.BytesIO(); im.save(b, 'JPEG', quality=85)
    out.writestr(n.rsplit('.', 1)[0] + '.jpg', b.getvalue())
out.close()
PY

adb shell pm clear $APP
adb shell "run-as $APP mkdir -p files/Baixadas shared_prefs"
python3 scripts/look_prefs.py welcomed=true comicTips=true bookTips=true seenVersion=i:999999 > /tmp/ui.xml; put /tmp/ui.xml shared_prefs/fwip_ui.xml
python3 scripts/look_prefs.py mode=On > /tmp/er.xml; put /tmp/er.xml shared_prefs/fwip_ereader.xml
for f in comics/PepperCarrot_0*.cbz /tmp/Old_Scan_01.cbz books/Dom_Casmurro.epub; do [ -f "$f" ] && put "$f" "files/Baixadas/$(basename "$f")"; done
restart 30
shot a1-home 2
labels
key KEYCODE_VOLUME_DOWN 2
shot a2-home-volume-down 1
ui '^Library\|' ; sleep 3
shot a3-library 1
key KEYCODE_VOLUME_DOWN 2
shot a4-library-page-2 1
crashes library

# A colour comic: stronger colour; turns are instant.
openb PepperCarrot_01.cbz 14
tap $(( W - 60 )) $(( H / 2 )) 2
shot b1-colour-page 2
tap $(( W - 60 )) $(( H / 2 )) 0.3
shot b2-right-after-turn 0.2
back 3
crashes colour

# The same pages from an old black and white scan: pure grey.
openb Old_Scan_01.cbz 14
tap $(( W - 60 )) $(( H / 2 )) 2
shot c1-grey-page 2
back 3
crashes grey

# A book (white page on e-ink).
openb Dom_Casmurro.epub 18
tap $(( W - 60 )) $(( H / 2 )) 2
shot d1-book 2
back 3
crashes book

# The settings page.
restart 16
ui '^\|Settings$' ; sleep 3
for k in 1 2 3; do has '^E-reader' && break; timeout 20 adb shell input swipe $(( W / 2 )) $(( H * 3 / 4 )) $(( W / 2 )) $(( H / 4 )) 400; sleep 2; done
ui '^E-reader' ; sleep 3
shot e1-settings 1
labels
crashes settings
note done
