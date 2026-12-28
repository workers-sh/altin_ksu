#!/system/bin/sh
ALTIN_DIR="/data/adb/altin"
DAEMON="$ALTIN_DIR/bin/altin-daemon"

# Wait for boot completion and package list so UID exclusions resolve accurately
i=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$i" -lt 60 ]; do
  sleep 1
  i=$((i + 1))
done

i=0
while [ ! -f /data/system/packages.list ] && [ "$i" -lt 30 ]; do
  sleep 1
  i=$((i + 1))
done

# Ensure single instance
for p in $(pidof altin-daemon 2>/dev/null); do
  kill "$p" 2>/dev/null
done
sleep 0.2

[ -x "$DAEMON" ] || exit 0
nohup "$DAEMON" >/data/adb/altin/daemon.out 2>&1 &
echo "$!" > "$ALTIN_DIR/daemon.pid"
