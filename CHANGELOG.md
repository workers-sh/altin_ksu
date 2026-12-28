# Changelog

All notable changes to **Altin VPN** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [2.0.0] - 2026-12-29

### Added
- **VPN for the hotspot**: devices tethered over Wi-Fi, USB or Bluetooth go through the VPN while it is on, DNS included. They get no IPv6 meanwhile, because it would bypass the VPN. On by default, the switch is in **Routes → Networks**. The monitor shows such devices by their address.
- **Subscriptions work with the VPN off**: refresh them, ping and pick a profile without turning the VPN on. The daemon runs mihomo without intercepting traffic and stops it a minute after the app is done.
- The status screen warns when traffic interception is broken and apps may bypass the VPN.

### Changed
- **The app is now native**: the WebView dashboard is replaced by a Kotlin + Jetpack Compose UI on Material 3 Expressive, with wallpaper colors (Android 12+), light and dark themes, and per-app language on Android 13+.
- Subscriptions and their profiles (formerly nodes) live on one screen; **Filters** became **Routes** (networks, apps, sites), and backup, IPv6 and `config.yaml` moved to **Settings**.
- The status screen shows the active profile with its country flag at the top, and only the connection time instead of RAM, PID and TPROXY.
- **The `Auto` group is gone**: with no profile selected traffic goes direct. If you used `Auto`, pick a profile after updating.
- Custom rules are added and edited in a sheet with dropdowns, and a long list folds. Bypassed routers and Wi-Fi names moved into their own lists.
- The APK is built with Gradle; its version follows `module.prop`.

### Removed
- The web dashboard, both in the daemon and behind the WebUI button in KernelSU. Open the Altin app instead.

### Security
- The daemon API on `127.0.0.1:9099` answers only root and the Altin app (checked by the UID that owns the client socket); CORS headers are gone.
- The mihomo controller is protected with a random per-boot secret, also when a custom `config.yaml` is used.

### Fixed
- Turning **Block IPv6** off while the VPN is running now takes effect immediately.
- Wi-Fi names containing an apostrophe can be removed from the bypass list.
- Uptime no longer lags and jumps.
- The active profile in the status updates right after switching instead of up to 30 seconds later, and is no longer reported as missing right after the VPN starts.
- The watchdog runs about 12 times fewer `ip`/`iptables` processes while the VPN is on.

## [1.1.2] - 2026-12-28

### Fixed
- Rendered transparent 512×512 PNG app icon without white border for GitHub README.

## [1.1.1] - 2026-12-28

### Added
- **KernelSU / Magisk `updateJson` auto-updates**: `module.prop` now points to `releases/latest/download/update.json`, automatically generated on every `v*` release with semver-based `versionCode` and per-release `changelog.md`.

## [1.1.0] - 2026-12-28

### Added
- **Config & Rules Editor (`Config → Rules & YAML`)**:
  - Dedicated **RU Direct Bypass** toggle with visible list of built-in RU direct domains (`.ru`, `.su`, `.xn--p1ai`, `vk`, `yandex`, `2gis`, `ozon`, `avito`) and RU DNS (`77.88.8.8`).
  - **Custom Routing Rules** editor (`DOMAIN-SUFFIX`, `DOMAIN`, `DOMAIN-KEYWORD`, `IP-CIDR` → `DIRECT` / `VPN` / `REJECT`), evaluated before built-in RU rules.
  - Read-only preview and manual editor for `mihomo` `config.yaml` with `mihomo -t` validation before applying and one-click reset to auto-generation.
- **Live Traffic Monitor (`Monitor → Traffic`)**:
  - Enriched `/api/connections` endpoint resolving real Android app UIDs and package names directly from `/proc/net/{tcp,tcp6,udp,udp6}` (including IPv4-mapped `AF_INET6` sockets and cloned/work-profile UIDs via `uid % 100000`).
  - Route breakdown (`VPN` vs `DIRECT` vs `REJECT`), app icons & names, domain + IP + protocol + matched rule + traffic volume, pause/history toggle, search, and one-tap `+ DIRECT` / `+ VPN` / `Bypass app` actions.
- **Settings Backup (`Config → Backup`)**:
  - Full JSON export/import (`/api/backup`, `/api/backup/import`) covering subscriptions, MAC/SSID bypass lists, excluded apps, RU bypass, custom rules, custom YAML override, and active node.
  - Native Android WebView hooks (`MediaStore.Downloads` export, Android Share sheet, clipboard, and system file chooser for `.json` import) with pre-import summary preview.
- **Developer Experience**:
  - Added `.pre-commit-config.yaml` (YAML/JSON/private-key/shell checks, `cargo clippy`, Conventional Commits hook) and `CHANGELOG.md`.

### Fixed
- **Stale Quick Settings Tile after reboot**: removed `ACTIVE_TILE=true` so SystemUI always binds and reads live status + SSE when opening the shade, prevented `STATE_UNAVAILABLE` lockout on cold boot, added silent boot sync broadcast with `FLAG_INCLUDE_STOPPED_PACKAGES`, and refreshed tile on app resume.
- **APK signature upgrades**: `customize.sh` now cleanly reinstalls `Altin.apk` if `pm install -r` fails due to a signing key change (e.g. switching between local and CI builds).

## [1.0.0] - 2026-12-28

### Added
- Initial public release of **Altin VPN**:
  - Static Rust Netlink TPROXY daemon (`altin-daemon`, `aarch64-unknown-linux-musl`) with `ip rule 2024`, `NetworkMonitor` (`uid 1073`) bypass, and zero `/proc/sys` mutations.
  - Zero-root Android companion app (`Altin.apk`) with obsidian & gold adaptive icon, live SSE Quick Settings Tile, Key Mapper broadcast trigger (`dev.local.altinvpn.TOGGLE`), silent heads-up status notifications, and OLED WebView dashboard (RU / EN).
  - Portable `build.sh` and GitHub Actions CI/CD workflow with automatic `mihomo` & rule-set bundling and release publishing.
