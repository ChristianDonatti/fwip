#!/bin/bash
# A walk through the whole of 2.0 on four screens: tablet lying down, tablet upright, phone and
# an e-reader the size of a Bigme B6 Color. Home, Library, Settings, the reader and its panel,
# per-series setup, filling the screen, webtoon and the 3D places. Screenshots go to repro/.
set -x
APP=io.github.christiandonatti.fwip
OUT=repro
mkdir -p $OUT
exec > >(tee $OUT/log.txt) 2>&1
D=/data/user/0/$APP/files/Baixadas
note() { echo "::notice::$*"; }
shot() { sleep "${2:-2}"; timeout 40 adb shell screencap -p /sdcard/shot.png; timeout 40 adb pull /sdcard/shot.png "$OUT/$1.png" > /dev/null; }
ui() { timeout 60 python3 scripts/ui.py "$1"; }
has() { timeout 60 python3 -c "import sys; sys.path.insert(0, 'scripts'); import ui; sys.exit(0 if ui.find(sys.argv[1]) else 1)" "$1"; }
put() { timeout 20 adb exec-in "run-as $APP sh -c 'cat > $2'" < "$1"; }
prefs() { f=$1; shift; python3 scripts/look_prefs.py "$@" > /tmp/p.xml; put /tmp/p.xml "shared_prefs/$f.xml"; }
stopapp() { timeout 20 adb shell am force-stop $APP; sleep 1; }
restart() { stopapp; timeout 20 adb shell am start -n $APP/.MainActivity; sleep "${1:-12}"; }
openb() { timeout 20 adb shell am start -n $APP/.MainActivity -a $APP.OPEN_COMIC --es comic "file://$D/$1"; sleep "${2:-9}"; }
tap() { timeout 20 adb shell input tap "$1" "$2"; sleep "${3:-1.5}"; }
back() { timeout 20 adb shell input keyevent KEYCODE_BACK; sleep "${1:-2}"; }
key() { timeout 20 adb shell input keyevent "$1"; sleep "${2:-1.5}"; }
up() { timeout 20 adb shell input swipe $(( W / 2 )) $(( H * 3 / 4 )) $(( W / 2 )) $(( H / 4 )) 500; sleep 1; }
screen() { W=$1; H=$2; adb shell wm size ${W}x${H}; adb shell wm density "$3"; sleep 3; }
crashes() {
  timeout 20 adb logcat -d -b crash > /tmp/crash.txt
  [ -s /tmp/crash.txt ] && cp /tmp/crash.txt "$OUT/crash-$1.txt" && note "CRASH after $1: $(head -c 600 /tmp/crash.txt | tr '\n' ' ')"
  timeout 10 adb logcat -c -b crash
}
LOOK="welcomed=true comicTips=true bookTips=true seenVersion=i:999999"

# Nothing moves here: the emulator's software graphics give up after many paper turns.
still() { timeout 20 adb shell settings put global animator_duration_scale "$1"; }
adb install -r app/build/outputs/apk/debug/app-debug.apk
still 0
adb shell settings put system screen_off_timeout 1800000
adb shell svc power stayon true
adb shell settings put secure immersive_mode_confirmations confirmed
timeout 10 adb logcat -c -b crash

# A webtoon: one long strip cut in pieces.
python3 - <<'PY'
import io, zipfile
from PIL import Image, ImageDraw
z = zipfile.ZipFile('/tmp/Long_Strip_01.cbz', 'w')
for n in range(6):
    im = Image.new('RGB', (800, 2400), (250, 248, 244)); d = ImageDraw.Draw(im)
    for k in range(4):
        y = 60 + k * 600
        d.rectangle((60, y, 740, y + 460), fill=((n * 40 + k * 30) % 200 + 30, 110, 160 - n * 15), outline=(20, 20, 20), width=6)
        d.ellipse((120, y + 40, 420, y + 160), fill='white', outline=(20, 20, 20), width=4)
        d.text((200, y + 90), f'Strip {n + 1}, panel {k + 1}', fill=(0, 0, 0))
    b = io.BytesIO(); im.save(b, 'JPEG', quality=88); z.writestr(f'{n + 1:02d}.jpg', b.getvalue())
z.close()
PY

# [parts:reading,eink] in the commit message walks only those screens.
PARTS=$(git log -1 --format=%B | grep -o '\[parts:[a-z,]*\]' | sed 's/.*://;s/]//'); PARTS=${PARTS:-tablet,upright,phone,reading,eink,scroll}
part() { case ",$PARTS," in *,$1,*) return 0;; esac; return 1; }
# A phone from the start when no tablet is asked for: the tablet's taskbar can linger otherwise.
if part tablet || part upright; then screen 1920 1200 240; else screen 1080 2400 420; fi
adb shell pm clear $APP
adb shell "run-as $APP mkdir -p files/Baixadas shared_prefs"
for k in 1 2 3; do prefs fwip_ui $LOOK; adb shell "run-as $APP cat shared_prefs/fwip_ui.xml" | grep -q welcomed && break; done
prefs fwip_books ambientSound=false
for f in comics/*.cbz /tmp/Long_Strip_01.cbz books/Quiet_Street_1.epub books/Quiet_Street_2.epub books/Dom_Casmurro.epub; do [ -f "$f" ] && put "$f" "files/Baixadas/$(basename "$f")"; done
restart 35
# Reading, for something to show: one read through, one halfway.
openb PepperCarrot_01.cbz
for k in $(seq 1 10); do tap $(( W - 80 )) $(( H / 2 )) 1; done
shot t00-end-card 2
back; back
openb PepperCarrot_02.cbz; tap $(( W - 80 )) $(( H / 2 )); tap $(( W - 80 )) $(( H / 2 )); back

if part tablet; then
restart 14
shot t01-home 2; up; shot t02-home-more 1
crashes home
ui '^Library\|'; shot t03-library
for v in Series Publishers Folders; do ui "^$v\\|"; shot t04-library-$v; done
ui '^Issues\|'; ui '^Order'; shot t05-sort
back 1; has '^Library\|' || restart 12
crashes library
ui '\|Settings$'; shot t10-settings
for p in Comic Light Appearance Library Sync About; do
  ui "^$p[^|]*\\|"; shot t11-settings-$p
done
crashes settings
restart 12

# The reader and its panel.
openb PepperCarrot_03.cbz
shot t20-reader 1
tap 960 600; shot t21-chrome 1
ui '\|Reading settings$'; shot t22-panel
up; shot t23-panel-more 1
back 1; back
# Webtoon.
prefs fwip_reader turn2=Scroll
stopapp; openb Long_Strip_01.cbz 10; shot t24-webtoon 1; tap 1840 600; shot t25-webtoon-next 1
stopapp; prefs fwip_reader fit=Width; openb PepperCarrot_03.cbz; shot t26-fill 1; tap 1840 600; shot t27-fill-down 1; tap 1840 600; shot t28-fill-next 1
crashes reader
# Places.
prefs fwip_reader comic3d=true
for sc in Fireplace Beach Mountain Night; do stopapp; prefs fwip_books scene=$sc ambientSound=false; openb PepperCarrot_01.cbz 10; tap 1840 600 3; shot t30-place-$sc 1; done
crashes places

fi

if part upright; then
screen 1200 1920 240
for sc in Desk Library Fireplace Mountain Park Rain Beach Night; do stopapp; prefs fwip_books scene=$sc ambientSound=false book3d=true; openb PepperCarrot_01.cbz 10; tap 1140 960 3; shot u01-place-$sc 1; done
prefs fwip_reader comic3d=false
restart 14; shot u02-home 2; ui '^Library\|'; shot u03-library
crashes upright

fi

if part phone; then
prefs fwip_reader comic3d=false; stopapp
screen 1080 2400 420
restart 14
shot p01-home 2; up; up; shot p02-home-more 1
ui '^Library\|'; shot p03-library
timeout 20 adb shell input swipe 540 900 540 1700 700 & sleep 0.6; timeout 20 adb exec-out screencap -p > $OUT/p04-pull.png; wait $!; sleep 3
ui '^Series\|'; shot p05-library-series
ui '^Books\|'; shot p06-books
ui '^Comics\|'; sleep 1
ui '\|Settings$'; shot p10-settings
for p in Comic Light Appearance Library Sync; do ui "^$p[^|]*\\|"; shot p11-settings-$p; back 1.5; done
crashes phone-library
restart 10
openb PepperCarrot_03.cbz; shot p20-reader 1
tap 540 1200; shot p21-chrome 1
ui '\|Reading settings$'; shot p22-panel; up; shot p23-panel-more 1
back 1; back
fi

if part reading; then
screen 1080 2400 420
restart 16
prefs fwip_reader turn2=Scroll; stopapp; openb Long_Strip_01.cbz 10; shot p24-webtoon 1
timeout 20 adb shell "input tap 540 1200; input tap 540 1200"; sleep 1; shot p25-webtoon-zoom 1
prefs fwip_reader comic3d=true
for sc in Library Fireplace Rain Beach; do stopapp; prefs fwip_books scene=$sc ambientSound=false book3d=true; openb PepperCarrot_01.cbz 10; tap 1000 1200 3; shot p30-place-$sc 1; done
stopapp; openb Dom_Casmurro.epub 18; tap 1000 1200 3; shot p31-book3d 1
prefs fwip_books ambientSound=false; stopapp; openb Dom_Casmurro.epub 16; tap 540 1200; shot p32-book-chrome 1
ui '^Aa\||\|Reading settings$|\|Text and page'; shot p33-book-panel; up; shot p34-book-panel-more 1
prefs fwip_reader comic3d=false
crashes phone-reader

fi

if part eink; then
stopapp; screen 1072 1448 300
prefs fwip_ereader mode=On
restart 16
shot e01-home 1
ui '^Library\|'; shot e02-library 3
key KEYCODE_VOLUME_DOWN 2; shot e03-library-next 1
ui '\|Settings$'; shot e04-settings
ui '^E-reader\|'; shot e05-ereader
crashes eink
openb PepperCarrot_03.cbz 12; tap 1010 724 2; shot e10-reader 1
tap 536 724; shot e11-chrome 1
ui '\|Reading settings$'; shot e12-panel
back 1; ui '\|Pages$'; shot e14-pages; back 1; back
openb Dom_Casmurro.epub 16; tap 1010 724 2; shot e13-book 1
tap 536 724; shot e15-book-chrome 1; ui '^Aa\||\|Text and page'; shot e16-book-panel
crashes eink-reader
fi

if part scroll; then
screen 1080 2400 420
prefs fwip_ereader mode=Off
restart 16
# The pulls to the top in between also refresh, which once left the list stuck for the next drags.
# With gesture navigation the launcher of the emulator takes touches from the lower third as "swipe
# up to go home" (its area is measured for the real screen, not for this one). Buttons instead.
timeout 20 adb shell cmd overlay enable com.android.internal.systemui.navbar.threebutton; sleep 6
restart 16
# Home and the Library scroll from wherever the finger starts.
sw() { timeout 20 adb shell input swipe "$1" "$2" "$3" "$4" 700; sleep "${5:-0.5}"; }
for y in 1750 1800 2050; do restart 12; sw 540 $y 540 $(( y - 1000 )); shot v1-fresh-$y 1; done
restart 12; sw 540 1650 540 650; sw 900 700 900 1690 8; shot v2-top 1; sw 540 1750 540 750; shot v2-one-reset 1
sw 900 700 900 1690; sw 900 700 900 1690 10; shot v3-top 1; sw 540 1750 540 750; shot v3-two-resets-wait 1
restart 12
timeout 60 adb shell screenrecord --time-limit 32 --size 540x1200 /sdcard/v.mp4 &
rec=$!
sleep 2
for y in 1650 1750 1800 1900 2050; do
  sw 540 $y 540 $(( y - 1000 )) 1.5
  sw 900 700 900 1690; sw 900 700 900 1690 1.5
done
wait $rec
timeout 60 adb pull /sdcard/v.mp4 $OUT/v.mp4
fi

# The preview build that installs beside the real app: it has to open and read on its own.
if [ -f side.apk ]; then
  P=$APP.preview
  adb install -r side.apk
  adb shell "run-as $P mkdir -p files/Baixadas shared_prefs"
  adb exec-in "run-as $P sh -c 'cat > files/Baixadas/PepperCarrot_03.cbz'" < comics/PepperCarrot_03.cbz
  timeout 20 adb shell am start -n $P/$APP.MainActivity; sleep 15; shot s1-side 1
  timeout 20 adb shell am start -n $P/$APP.MainActivity -a $APP.OPEN_COMIC --es comic "file:///data/user/0/$P/files/Baixadas/PepperCarrot_03.cbz"; sleep 10; shot s2-side-reader 1
  crashes side
fi

note done
