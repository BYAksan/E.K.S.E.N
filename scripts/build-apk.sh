#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
PROJECT_DIR="$REPO_ROOT/android-kiosk"

export JAVA_HOME="${JAVA_HOME:-$HOME/Android/jdk-17}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"

BUILD_TYPE="debug"
INSTALL_AFTER_BUILD=false

for arg in "$@"; do
  case "$arg" in
    debug|release)
      BUILD_TYPE="$arg"
      ;;
    --install)
      INSTALL_AFTER_BUILD=true
      ;;
    -h|--help)
      echo "Kullanım: $0 [debug|release] [--install]"
      exit 0
      ;;
    *)
      echo "Bilinmeyen argüman: $arg" >&2
      echo "Kullanım: $0 [debug|release] [--install]" >&2
      exit 1
      ;;
  esac
done

if [ ! -x "$JAVA_HOME/bin/java" ]; then
  echo "Hata: Java bulunamadı: $JAVA_HOME/bin/java" >&2
  exit 1
fi

if [ ! -d "$ANDROID_HOME/platforms/android-34" ]; then
  echo "Hata: Android SDK platform-34 bulunamadı: $ANDROID_HOME" >&2
  exit 1
fi

if [ ! -f "$PROJECT_DIR/gradlew" ]; then
  echo "Hata: Android projesi henüz oluşturulmamış ($PROJECT_DIR/gradlew bulunamadı)." >&2
  echo "Adım B tamamlandıktan sonra bu betiği tekrar çalıştırabilirsiniz." >&2
  exit 1
fi

chmod +x "$PROJECT_DIR/gradlew"

if [ "$BUILD_TYPE" = "release" ]; then
  GRADLE_TASK="assembleRelease"
  APK_DIR="$PROJECT_DIR/app/build/outputs/apk/release"
else
  GRADLE_TASK="assembleDebug"
  APK_DIR="$PROJECT_DIR/app/build/outputs/apk/debug"
fi

echo "Derleniyor ($GRADLE_TASK)..."
(cd "$PROJECT_DIR" && ./gradlew "$GRADLE_TASK" --no-daemon)

APK_PATH="$(find "$APK_DIR" -maxdepth 1 -type f -name '*.apk' | head -n 1 || true)"
if [ -z "$APK_PATH" ] || [ ! -f "$APK_PATH" ]; then
  echo "Hata: Derlenen APK bulunamadı ($APK_DIR)." >&2
  exit 1
fi

APK_SIZE="$(du -h "$APK_PATH" | cut -f1)"
echo "APK hazır: $APK_PATH ($APK_SIZE)"

if [ "$INSTALL_AFTER_BUILD" = true ]; then
  if ! adb get-state >/dev/null 2>&1; then
    echo "Hata: ADB ile bağlı bir cihaz bulunamadı." >&2
    exit 1
  fi
  echo "Tablete kuruluyor (adb install -r)..."
  adb install -r "$APK_PATH"
fi
