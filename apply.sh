#!/data/data/com.termux/files/usr/bin/bash
set -e
ROOT="$(cd "$(dirname "$0")" && pwd)"
TARGET="$HOME/TW-Project/Source/Jarvis-android-main"
if [ ! -f "$TARGET/app/src/main/java/m8/tw/noorkamal/tw/service/FloatingBubbleService.kt" ]; then
  echo "ERROR: TW project not found at: $TARGET"
  exit 1
fi
unzip -o "$ROOT/TW-HOME-LIVE-MIC-FIX.zip" -d "$TARGET"
echo "PATCH APPLIED"
echo "Changed: FloatingBubbleService.kt"
