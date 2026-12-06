#!/bin/sh
# Chạy ỨNG DỤNG THẬT trên PostgreSQL nhúng (zonky) hoặc chụp ảnh màn hình. Biên dịch (nếu cần) vào desktop/out-demo.
#
#   tools/demo.sh                                       # mở Login thật: admin/Admin@123 (manager|reception|security|finance|facility / Demo@123)
#   tools/demo.sh --persist-dir .demo-data              # giữ dữ liệu PG giữa các lần chạy (thư mục tương đối so với nơi gọi lệnh)
#   tools/demo.sh --shots docs/ui-preview --user admin --screens Resident,Card
#   tools/demo.sh --shots docs/ui-preview/x --user manager --screens all [--width 1366 --height 768] [--password pw] [--dark] [--delay 500]
#   tools/demo.sh --list                                # tên các màn hình
#
# --shots: không hiện cửa sổ; đăng nhập thật, dựng MainFrame, chụp từng màn ra <dir>/<Tên>.png (đường dẫn tương đối tính từ nơi gọi lệnh).
# Biến thể màn hình: --screens "User#matrix,Audit#detail" -> <Tên>-<biến-thể>.png (xem DemoMain.java).
# DEMO_OUT=<thư mục> đổi nơi biên dịch (mặc định out-demo). Nhiều tiến trình cùng biên dịch được tuần tự hóa bằng khóa.
ORIG=$(pwd)
cd "$(dirname "$0")/../desktop" || exit 1
OUT=${DEMO_OUT:-out-demo}
LOCK="$OUT.lock"
mkdir -p "$OUT"

# --- khóa biên dịch (nhiều agent chạy song song) ---
n=0
while ! mkdir "$LOCK" 2>/dev/null; do
  n=$((n+1))
  if [ $n -gt 240 ]; then echo "[demo.sh] khóa biên dịch quá lâu, bỏ khóa cũ"; rmdir "$LOCK" 2>/dev/null; fi
  sleep 1
done
trap 'rmdir "$LOCK" 2>/dev/null' EXIT INT TERM

CP="$(cat cp.txt)"
STAMP="$OUT/.stamp"
STALE=1
if [ -f "$STAMP" ] && [ -z "$(find src/main/java src/test/java/com/smartresident/DemoMain.java src/test/java/com/smartresident/DemoDb.java -name '*.java' -newer "$STAMP" 2>/dev/null | head -1)" ]; then
  STALE=0
fi

if [ $STALE -eq 1 ]; then
  touch "$STAMP.new"
  JOPTS="-encoding UTF-8 --release 17 -nowarn -Xlint:-serial,-this-escape -proc:none -d $OUT -cp $CP"
  DEMO_SRC="src/test/java/com/smartresident/DemoMain.java src/test/java/com/smartresident/DemoDb.java"
  ALL=$(find src/main/java -name '*.java')
  if javac $JOPTS -sourcepath "src/main/java;src/test/java" $ALL $DEMO_SRC 2> "$OUT/javac.log"; then
    mv "$STAMP.new" "$STAMP"
  else
    echo "[demo.sh] Biên dịch toàn bộ lỗi (xem desktop/$OUT/javac.log). Thử biên dịch phần nền + từng màn hình riêng lẻ..."
    head -20 "$OUT/javac.log"
    BASE=$(find src/main/java -name '*.java' ! -path '*/ui/screens/*' \( -path '*/ui/*' -o -path '*/card/*' -o -path '*/cardauth/*' -o -path '*/crypto/*' -o -path '*/admin/*' -o -path '*/auth/*' -o -path '*/db/*' -o -path '*/audit/*' -o -path '*/security/*' -o -path '*/error/*' -o -name App.java \))
    if javac $JOPTS -sourcepath "src/main/java;src/test/java" $BASE $DEMO_SRC 2> "$OUT/javac-base.log"; then
      for f in $(find src/main/java/com/smartresident/ui/screens -name '*.java' 2>/dev/null); do
        if ! javac $JOPTS -sourcepath "src/main/java;src/test/java" "$f" 2> "$OUT/javac-screen.log"; then
          echo "[demo.sh] BỎ QUA (không biên dịch được): $f"; head -5 "$OUT/javac-screen.log"
        fi
      done
      # không ghi STAMP để lần sau thử lại
      rm -f "$STAMP.new"
    else
      cat "$OUT/javac-base.log"; echo "[demo.sh] Biên dịch phần nền thất bại"; exit 1
    fi
  fi
fi
rmdir "$LOCK" 2>/dev/null
trap - EXIT INT TERM

export DEMO_CWD="$ORIG"
exec java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -cp "$OUT;src/main/resources;$CP" com.smartresident.DemoMain "$@"
