#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
OUT_DIR="${OUT_DIR:-$ROOT/dist}"
CACHE_DIR="${CACHE_DIR:-$ROOT/.cache}"
MIHOMO_VERSION="${MIHOMO_VERSION:-v1.19.36}"

PROP_VERSION="$(grep -E '^version=' "$ROOT/module/module.prop" | head -n1 | cut -d= -f2-)"
VERSION="${VERSION:-${PROP_VERSION:-v1.0.0}}"

WORK_DIR="$(mktemp -d)"
cleanup() {
  rm -rf "$WORK_DIR"
}
trap cleanup EXIT

mkdir -p "$OUT_DIR" "$CACHE_DIR/rules"

# Resolve Android SDK build-tools & android.jar
resolve_android_sdk() {
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [ -z "${ANDROID_BUILD_TOOLS:-}" ]; then
    if [ -n "$sdk" ] && [ -d "$sdk/build-tools" ]; then
      ANDROID_BUILD_TOOLS="$(ls -1d "$sdk/build-tools"/* 2>/dev/null | sort -V | tail -n1)"
    elif [ -n "$sdk" ] && [ -d "$sdk/bt" ]; then
      ANDROID_BUILD_TOOLS="$(ls -1d "$sdk/bt"/* 2>/dev/null | sort -V | tail -n1)"
    fi
  fi

  if [ -z "${ANDROID_BUILD_TOOLS:-}" ] || [ ! -x "$ANDROID_BUILD_TOOLS/aapt2" ]; then
    echo "ERROR: Android build-tools not found. Set ANDROID_HOME or ANDROID_BUILD_TOOLS." >&2
    exit 1
  fi
}

resolve_keystore() {
  KEYSTORE_PATH="${KEYSTORE_PATH:-$CACHE_DIR/debug.keystore}"
  KEYSTORE_PASS="${KEYSTORE_PASS:-android}"
  KEY_PASS="${KEY_PASS:-$KEYSTORE_PASS}"
  KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"

  if [ ! -f "$KEYSTORE_PATH" ]; then
    echo "==> Generating ephemeral debug keystore at $KEYSTORE_PATH..."
    keytool -genkeypair -v \
      -keystore "$KEYSTORE_PATH" \
      -storepass "$KEYSTORE_PASS" \
      -alias "$KEY_ALIAS" \
      -keypass "$KEY_PASS" \
      -keyalg RSA -keysize 2048 -validity 10000 \
      -dname "CN=Altin VPN, OU=Android, O=Altin, L=Unknown, S=Unknown, C=US" >/dev/null 2>&1
  fi
}

fetch_mihomo_and_rules() {
  if [ -z "${MIHOMO_BIN:-}" ]; then
    MIHOMO_BIN="$CACHE_DIR/mihomo-$MIHOMO_VERSION"
    if [ ! -s "$MIHOMO_BIN" ]; then
      local url="https://github.com/MetaCubeX/mihomo/releases/download/${MIHOMO_VERSION}/mihomo-android-arm64-v8-${MIHOMO_VERSION}.gz"
      echo "==> Downloading mihomo ${MIHOMO_VERSION}..."
      curl -fsSL "$url" | gzip -dc > "$MIHOMO_BIN.tmp"
      chmod 0755 "$MIHOMO_BIN.tmp"
      mv "$MIHOMO_BIN.tmp" "$MIHOMO_BIN"
    fi
  fi

  if [ -z "${RULES_DIR:-}" ]; then
    RULES_DIR="$CACHE_DIR/rules"
    if [ ! -s "$RULES_DIR/Private.mrs" ]; then
      echo "==> Downloading Private.mrs..."
      curl -fsSL "https://github.com/MetaCubeX/meta-rules-dat/raw/meta/geo/geosite/private.mrs" \
        -o "$RULES_DIR/Private.mrs.tmp"
      mv "$RULES_DIR/Private.mrs.tmp" "$RULES_DIR/Private.mrs"
    fi
    if [ ! -s "$RULES_DIR/Private_IP.mrs" ]; then
      echo "==> Downloading Private_IP.mrs..."
      curl -fsSL "https://github.com/MetaCubeX/meta-rules-dat/raw/meta/geo/geoip/private.mrs" \
        -o "$RULES_DIR/Private_IP.mrs.tmp"
      mv "$RULES_DIR/Private_IP.mrs.tmp" "$RULES_DIR/Private_IP.mrs"
    fi
  fi
}

resolve_android_sdk
resolve_keystore
fetch_mihomo_and_rules

RUST_LLD="$(find "$(rustc --print sysroot)" \( -name rust-lld -o -name rust-lld.exe \) 2>/dev/null | head -n1)"
if [ -z "$RUST_LLD" ]; then
  echo "ERROR: rust-lld not found in rustc sysroot." >&2
  exit 1
fi

echo "==> [1/3] Building altin-daemon (Rust aarch64-unknown-linux-musl, static)..."
(
  cd "$ROOT/daemon"
  CARGO_TARGET_AARCH64_UNKNOWN_LINUX_MUSL_LINKER="$RUST_LLD" \
    cargo build --release --target aarch64-unknown-linux-musl
)
DAEMON_BIN="$ROOT/daemon/target/aarch64-unknown-linux-musl/release/altin-daemon"
ls -lh "$DAEMON_BIN"

echo "==> [2/3] Building Altin.apk (Compose UI + Tile + Key Mapper)..."
(
  # The module version may carry a commit suffix; versionCode always comes from the x.y.z part.
  if [ -z "${VERSION_CODE:-}" ] && [[ "$VERSION" =~ ^v?([0-9]+)\.([0-9]+)\.([0-9]+) ]]; then
    VERSION_CODE=$((10#${BASH_REMATCH[1]} * 10000 + 10#${BASH_REMATCH[2]} * 100 + 10#${BASH_REMATCH[3]}))
  fi
  export VERSION
  if [ -n "${VERSION_CODE:-}" ]; then export VERSION_CODE; fi
  bash "$ROOT/app/gradlew" -p "$ROOT/app" --console=plain assembleRelease
)
UNSIGNED_APK="$ROOT/app/build/outputs/apk/release/Altin-release-unsigned.apk"
"$ANDROID_BUILD_TOOLS/zipalign" -f -P 16 4 "$UNSIGNED_APK" "$OUT_DIR/Altin.apk"
APKSIGNER="$ANDROID_BUILD_TOOLS/apksigner"
if [ ! -f "$APKSIGNER" ]; then APKSIGNER="$APKSIGNER.bat"; fi
"$APKSIGNER" sign \
  --ks "$KEYSTORE_PATH" \
  --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "pass:$KEYSTORE_PASS" \
  --key-pass "pass:$KEY_PASS" \
  "$OUT_DIR/Altin.apk"
rm -f "$OUT_DIR/Altin.apk.idsig"
ls -lh "$OUT_DIR/Altin.apk"

echo "==> [3/3] Packaging Altin-VPN-${VERSION}.zip (KernelSU module)..."
STAGE="$WORK_DIR/stage"
mkdir -p "$STAGE/payload/rules"
cp -a "$ROOT/module/." "$STAGE/"
if [ -n "${VERSION:-}" ]; then
  sed "s/^version=.*/version=${VERSION}/" "$STAGE/module.prop" > "$STAGE/module.prop.tmp"
  mv "$STAGE/module.prop.tmp" "$STAGE/module.prop"
  if [ -z "${VERSION_CODE:-}" ] && [[ "$VERSION" =~ ^v?([0-9]+)\.([0-9]+)\.([0-9]+) ]]; then
    VERSION_CODE=$((10#${BASH_REMATCH[1]} * 10000 + 10#${BASH_REMATCH[2]} * 100 + 10#${BASH_REMATCH[3]}))
  fi
  if [ -n "${VERSION_CODE:-}" ]; then
    sed "s/^versionCode=.*/versionCode=${VERSION_CODE}/" "$STAGE/module.prop" > "$STAGE/module.prop.tmp"
    mv "$STAGE/module.prop.tmp" "$STAGE/module.prop"
  fi
fi
cp -f "$DAEMON_BIN" "$STAGE/payload/altin-daemon"
cp -f "$OUT_DIR/Altin.apk" "$STAGE/payload/Altin.apk"
cp -f "$MIHOMO_BIN" "$STAGE/payload/mihomo"
cp -f "$RULES_DIR/Private.mrs" "$STAGE/payload/rules/Private.mrs"
cp -f "$RULES_DIR/Private_IP.mrs" "$STAGE/payload/rules/Private_IP.mrs"

OUT_ZIP="$OUT_DIR/Altin-VPN-${VERSION}.zip"
rm -f "$OUT_ZIP"
(cd "$STAGE" && zip -r9 -o -X "$OUT_ZIP" . >/dev/null)
ls -lh "$OUT_ZIP"
echo "==> Done: $OUT_ZIP"
