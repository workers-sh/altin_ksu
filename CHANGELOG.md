# Changelog

All notable changes to **Altin VPN** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Conventional Commits](https://www.conventionalcommits.org/en/v1.0.0/).

## [v1.1.0] - 2026-12-28

### Added
- **Live Traffic Monitor** (`Monitor → Traffic`):
  - Per-connection app resolution directly from `/proc/net/{tcp,tcp6,udp,udp6}` (including Android `AF_INET6` IPv4-mapped sockets and work-profile/cloned UIDs via `uid % 100000`) mapped to real app names & icons.
  - Route classification (`VPN`, `DIRECT`, `REJECT`), live counters, search by app/domain/IP/rule, pause/resume toggle, closed-connection history ring buffer, and 1-tap quick actions (`+ DIRECT`, `+ VPN`, `Bypass app`, close connection).
- **Config, Routing Rules & YAML Editor** (`Config → Rules & YAML`):
  - Toggleable **RU Direct Bypass** with a visible list of built-in RU domains and RU DNS (`77.88.8.8`).
  - Structured custom routing rules (`DOMAIN-SUFFIX`, `DOMAIN`, `DOMAIN-KEYWORD`, `IP-CIDR` → `DIRECT` / `Total Mode` / `REJECT`) evaluated above built-in RU rules.
  - Read-only preview and interactive editor for `mihomo config.yaml` with `mihomo -t` validation before applying and 1-tap reset back to auto-generation.
- **Settings Backup (Export / Import)** (`Config → Backup`):
  - Full JSON export/import of subscriptions, MAC/SSID bypass filters, excluded apps, RU bypass, custom rules, custom YAML override, and active node selection.
  - Native Android WebView support for saving backups to `Downloads/` (`MediaStore`), Android Share Sheet, native clipboard copy, and system file picker (`onShowFileChooser`).
- **Repository Hygiene**: Added `.pre-commit-config.yaml` (Conventional Commits, YAML/JSON/shell checks, `cargo clippy`) and `.editorconfig`.

### Fixed
- **Quick Settings Tile after reboot**: Removed `ACTIVE_TILE=true`, switched offline fallback to clickable `STATE_INACTIVE`, added silent boot-time `STATE_CHANGED` broadcast with `FLAG_INCLUDE_STOPPED_PACKAGES` (`0x01000000`), and refreshed tile state in `MainActivity.onResume()`.
- **APK signature upgrades**: `customize.sh` now cleanly reinstalls `dev.local.altinvpn` if `pm install -r` fails due to a keystore signature mismatch (preserving all settings in `/data/adb/altin/`).

## [v1.0.0] - 2026-12-28

### Added
- Initial public release of **Altin VPN** (pure Rust Netlink TPROXY daemon + vanilla `mihomo` core + OLED WebUI + zero-root Android companion app with QS Tile and Key Mapper trigger).
- Portable `build.sh` and GitHub Actions CI/CD workflow with automatic `mihomo` and `.mrs` rule-set fetching and tag-based GitHub Releases.
