#!/bin/sh
# Biên dịch ui/** + App vào desktop/out-ui rồi chạy lệnh java với đối số truyền vào.
# Dùng: tools/ui-shot.sh com.smartresident.App --screenshot-dir docs/ui-preview
#       tools/ui-shot.sh com.smartresident.ui.UiGallery --png docs/ui-preview
cd "$(dirname "$0")/../desktop" || exit 1
mkdir -p out-ui
SRC=$(find src/main/java/com/smartresident/ui src/main/java/com/smartresident/App.java src/test/java/com/smartresident/ui -name '*.java' 2>/dev/null)
javac -encoding UTF-8 --release 17 -Xlint:-serial,-this-escape -d out-ui -cp "$(cat cp.txt)" -sourcepath src/main/java $SRC || exit 1
CLS=$1; shift
exec java -Dfile.encoding=UTF-8 -cp "out-ui;src/main/resources;$(cat cp.txt)" "$CLS" "$@"
