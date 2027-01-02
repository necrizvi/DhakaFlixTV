#!/usr/bin/env bash
#
# DhakaFlixTV — restore binary files from their .b64 mirrors.
#
# GitHub text-only upload (MCP tools) cannot carry real binary blobs, so the
# three binaries that are not rebuildable are committed as base64 mirrors
# under binaries/ ("*.b64" — kept OUTSIDE app/src/main/res/, where stray
# non-resource files break the Android resource merger) and this script
# decodes them back into place. The Gradle wrapper jar is NOT mirrored: it is
# the canonical Gradle 8.9 artifact and is fetched from gradle/gradle v8.9.0
# (byte-identical to what the wrapper shipped).
#
# Run from the repository root:   bash restore-binaries.sh
#
set -euo pipefail

# ---------------------------------------------------------------- .b64 mirrors

mkdir -p signing
base64 -d binaries/dhakaflix.keystore.b64 > signing/dhakaflix.keystore
mkdir -p app/src/main/res/drawable
base64 -d binaries/banner.png.b64 > app/src/main/res/drawable/banner.png
mkdir -p app/src/main/res/mipmap-xxxhdpi
base64 -d binaries/ic_launcher.png.b64 > app/src/main/res/mipmap-xxxhdpi/ic_launcher.png

# ----------------------------------------------------- gradle wrapper jar (8.9)

JAR=gradle/wrapper/gradle-wrapper.jar
mkdir -p gradle/wrapper
if [ ! -s "$JAR" ]; then
  echo "Fetching canonical Gradle 8.9 wrapper jar..."
  curl -fsSL -o "$JAR" \
    https://raw.githubusercontent.com/gradle/gradle/v8.9.0/gradle/wrapper/gradle-wrapper.jar \
    || curl -fsSL -o "$JAR" \
    https://github.com/gradle/gradle/raw/v8.9.0/gradle/wrapper/gradle-wrapper.jar
fi

# ------------------------------------------------------------------ verification

# Expected git blob SHAs of the ORIGINAL binaries (from the source zip):
#   signing/dhakaflix.keystore                  fe353a6726e5ffa5ad71188be0960f2f5bd7c3e9
#   gradle/wrapper/gradle-wrapper.jar           2c3521197d7c4586c843d1d3e9090525f1898cde
#   app/src/main/res/drawable/banner.png        f2140935e6acd006bfb789cbfae1dd46f5c894dd
#   app/src/main/res/mipmap-xxxhdpi/ic_launcher 49eae435fb81ed2f01d7ca75b4fcf0dbd9b00013

echo "Restored:"
echo "  signing/dhakaflix.keystore ($(wc -c < signing/dhakaflix.keystore) bytes)"
echo "  app/src/main/res/drawable/banner.png ($(wc -c < app/src/main/res/drawable/banner.png) bytes)"
echo "  app/src/main/res/mipmap-xxxhdpi/ic_launcher.png ($(wc -c < app/src/main/res/mipmap-xxxhdpi/ic_launcher.png) bytes)"
echo "  gradle/wrapper/gradle-wrapper.jar ($(wc -c < gradle/wrapper/gradle-wrapper.jar) bytes)"
echo
if command -v git >/dev/null 2>&1; then
  git hash-object signing/dhakaflix.keystore app/src/main/res/drawable/banner.png app/src/main/res/mipmap-xxxhdpi/ic_launcher.png gradle/wrapper/gradle-wrapper.jar || true
  echo "Compare with the expected SHAs above; keystore/banner/launcher must match exactly."
fi
chmod +x gradlew 2>/dev/null || true

echo "Done. Build with:  ./gradlew :app:assembleRelease  (signing secrets via gradle.properties or env)"
