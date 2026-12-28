#!/system/bin/sh
ui_print "*********************************"
ui_print "  Altin VPN (Rust + mihomo)"
ui_print "*********************************"

ALTIN_DIR="/data/adb/altin"
BIN_DIR="$ALTIN_DIR/bin"
MIHOMO_DIR="$ALTIN_DIR/mihomo"

# Stop running altin-daemon cleanly before replacing binary
for p in $(pidof altin-daemon 2>/dev/null); do
  kill "$p" 2>/dev/null
done
sleep 0.5

ui_print "- Deploying binaries and rule sets..."
mkdir -p "$BIN_DIR" "$MIHOMO_DIR/rules" "$MIHOMO_DIR/proxies"

cp -f "$MODPATH/payload/altin-daemon" "$BIN_DIR/altin-daemon"
cp -f "$MODPATH/payload/mihomo" "$BIN_DIR/mihomo"
cp -f "$MODPATH/payload/rules/"*.mrs "$MIHOMO_DIR/rules/"

chmod 0755 "$BIN_DIR/altin-daemon" "$BIN_DIR/mihomo"
chown 0:0 "$BIN_DIR/altin-daemon"
chown 0:3005 "$BIN_DIR/mihomo"
chown -R 0:3005 "$MIHOMO_DIR"

# Install Altin zero-root app (QS Tile + Key Mapper + OLED WebView)
if [ -f "$MODPATH/payload/Altin.apk" ]; then
  ui_print "- Installing Altin app & Quick Tile..."
  cp -f "$MODPATH/payload/Altin.apk" /data/local/tmp/Altin.apk
  if ! pm install -r /data/local/tmp/Altin.apk >/dev/null 2>&1; then
    ui_print "- Signature changed, reinstalling Altin app..."
    pm uninstall dev.local.altinvpn >/dev/null 2>&1 || true
    pm install /data/local/tmp/Altin.apk >/dev/null 2>&1
  fi
  pm grant dev.local.altinvpn android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
  rm -f /data/local/tmp/Altin.apk
fi

# Clean up payload from module dir (already deployed to /data/adb/altin)
rm -rf "$MODPATH/payload"

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/action.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755

ui_print "- Altin VPN installed! Reboot to activate (or start immediately)."
