#!/system/bin/sh
ALTIN_DIR="/data/adb/altin"

for p in $(pidof altin-daemon 2>/dev/null); do
  kill "$p" 2>/dev/null
done
sleep 1
for p in $(pidof mihomo 2>/dev/null); do
  kill -9 "$p" 2>/dev/null
done

pm uninstall dev.local.altinvpn >/dev/null 2>&1 || true
rm -rf "$ALTIN_DIR"
