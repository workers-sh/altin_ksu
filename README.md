<div align="center">

<img src="docs/assets/icon.png" alt="Altin VPN" width="112" height="112" />

# Altin VPN

**Blazing-fast, minimal transparent VPN module for KernelSU / KernelSU Next / Magisk**

Powered by a pure **Rust Netlink daemon**, vanilla **mihomo** core, and a zero-root **Material You** Android app (**Live QS Tile** + **Key Mapper**).

[![Release](https://img.shields.io/github/v/release/workers-sh/altin_ksu?color=d4af37&label=release&style=flat-square)](https://github.com/workers-sh/altin_ksu/releases)
[![Build](https://img.shields.io/github/actions/workflow/status/workers-sh/altin_ksu/build.yml?branch=main&label=build&style=flat-square)](https://github.com/workers-sh/altin_ksu/actions/workflows/build.yml)
[![Rust](https://img.shields.io/badge/daemon-Rust%20musl-f2be38?style=flat-square&logo=rust&logoColor=white)](daemon/)
[![License](https://img.shields.io/github/license/workers-sh/altin_ksu?style=flat-square)](LICENSE)

[Installation](#installation) • [Screenshots](#screenshots) • [Features](#features) • [Architecture](#architecture) • [Building](#building-locally) • [Changelog](CHANGELOG.md)

</div>

---

## Screenshots

<div align="center">
<table>
  <tr>
    <td align="center">
      <img src="docs/assets/status.png" alt="Status" width="220" /><br/>
      <sub><b>Status & Active Profile</b></sub>
    </td>
    <td align="center">
      <img src="docs/assets/subscriptions.png" alt="Subscriptions" width="220" /><br/>
      <sub><b>Subscriptions, Profiles & Ping</b></sub>
    </td>
    <td align="center">
      <img src="docs/assets/monitor.png" alt="Traffic Monitor" width="220" /><br/>
      <sub><b>Live Traffic Monitor (Apps & Hotspot)</b></sub>
    </td>
  </tr>
  <tr>
    <td align="center">
      <img src="docs/assets/routes.png" alt="Networks" width="220" /><br/>
      <sub><b>Networks, Hotspot & Bypass</b></sub>
    </td>
    <td align="center">
      <img src="docs/assets/rules.png" alt="Rules" width="220" /><br/>
      <sub><b>RU Direct & Custom Rules</b></sub>
    </td>
    <td align="center">
      <img src="docs/assets/settings.png" alt="Settings" width="220" /><br/>
      <sub><b>Backup & YAML Editor</b></sub>
    </td>
  </tr>
</table>
</div>

---

## Features

- **Zero-polling Netlink engine**: Instant switching on Wi-Fi ↔ Cellular transitions via Linux Netlink (`RTM_NEWADDR`/`DELADDR`/`NEWROUTE`/`NEWRULE`) with automatic `NetworkMonitor` (`uid 1073`) bypass so Android connectivity checks never deadlock.
- **Clean TPROXY, zero OS hacks**: Classic `ip rule 2024` + `mangle`/`nat` iptables with zero `/proc/sys` mutations and zero Android global setting edits.
- **Wi-Fi MAC (BSSID) & SSID bypass**: Automatically pauses VPN on trusted home routers and resumes on cellular or public Wi-Fi; manual override works anytime.
- **VPN for the hotspot**: Devices tethered over Wi-Fi, USB or Bluetooth use the VPN too, with DNS and IPv6 leak protection.
- **Works with the VPN off**: Refresh subscriptions, ping and pick a profile without turning the VPN on; the core starts on demand and stops by itself.
- **Live Traffic Monitor**: Inspects active & recent connections (`VPN` vs `DIRECT` vs `REJECT`), labels tethered devices by address, resolves real Android app names and icons via `/proc/net/{tcp,tcp6,udp,udp6}` + `packages.list`, and supports one-tap `+ DIRECT`, `+ VPN`, and `Bypass app` actions.
- **RU Direct, Rules & YAML Editor**: Toggle built-in RU direct bypass (`.ru/.su/.рф`, `vk`, `yandex`, `2gis`, `ozon`, `avito` + RU DNS), manage custom routing rules (`DOMAIN-SUFFIX`, `DOMAIN`, `DOMAIN-KEYWORD`, `IP-CIDR`), and preview or manually edit `mihomo` `config.yaml` with `mihomo -t` validation before applying.
- **Backup Export & Import**: Export all settings (subscriptions, MAC/SSID filters, excluded apps, custom rules, YAML override, active node) to a `.json` file, share via Android Share sheet, or restore with a pre-import summary preview.
- **Live Quick Settings Tile & Key Mapper**: Real-time SSE-backed QS Tile, silent 2.2s heads-up status notifications, and Key Mapper broadcast support (`dev.local.altinvpn.TOGGLE`), localized in **RU / EN**.

---

## Architecture

| Component | Description |
| :--- | :--- |
| **`daemon/`** | Static Rust binary (`altin-daemon`, `aarch64-unknown-linux-musl`). Handles Netlink events, TPROXY iptables, `mihomo` lifecycle, `/proc/net` app UID resolution, and serves the HTTP/SSE API on `127.0.0.1:9099` to root and the Altin app only. |
| **`app/`** | Zero-root Android app (`Altin.apk`, `dev.local.altinvpn`) in Kotlin, Jetpack Compose and Material 3 Expressive. Provides the whole UI, the Quick Settings Tile, the Key Mapper receiver and silent heads-up notifications. |
| **`module/`** | KernelSU / Magisk module scripts (`customize.sh`, `service.sh`, `action.sh`, `uninstall.sh`). |
| **`mihomo`** | Vanilla [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo) `android-arm64-v8` core + `Private.mrs` / `Private_IP.mrs` rule sets (auto-fetched at build time). |

---

## Installation

1. Download `Altin-VPN-<version>.zip` from [**Releases**](https://github.com/workers-sh/altin_ksu/releases) (or GitHub Actions artifacts).
2. Flash the ZIP in **KernelSU / KernelSU Next** (or Magisk) and reboot.
3. Open the **Altin** app, add your subscription in **Subscriptions** and pick a profile there (this works with the VPN off too; with no profile selected traffic goes direct), and optionally configure Wi-Fi MAC/SSID bypass, RU Direct, and excluded apps.

### Key Mapper Integration

To toggle Altin VPN with a hardware button (e.g. double-press):

- **Action**: Send intent
- **Target**: Broadcast receiver
- **Action**: `dev.local.altinvpn.TOGGLE`
- **Package**: `dev.local.altinvpn`
- **Class**: `dev.local.altinvpn.ToggleReceiver`

---

## Building Locally

### Prerequisites

- Rust with `aarch64-unknown-linux-musl` target (`rustup target add aarch64-unknown-linux-musl`)
- Android SDK (`ANDROID_HOME` or `ANDROID_SDK_ROOT` with `build-tools` and `platforms/android-*`)
- JDK 21 (Gradle itself comes from the wrapper in `app/`)
- `curl`, `gzip`, `zip`

### Build

```bash
./build.sh
```

Artifacts are written to `dist/`:
- `dist/Altin-VPN-<version>.zip`
- `dist/Altin.apk`

### Optional Environment Variables

| Variable | Default | Description |
| :--- | :--- | :--- |
| `VERSION` | from `module/module.prop` | Module version string in the packaged ZIP |
| `MIHOMO_VERSION` | `v1.19.36` | Official `MetaCubeX/mihomo` tag to bundle |
| `MIHOMO_BIN` | auto-downloaded | Path to a pre-downloaded `mihomo` binary |
| `RULES_DIR` | auto-downloaded | Directory containing `Private.mrs` and `Private_IP.mrs` |
| `KEYSTORE_PATH` | `.cache/debug.keystore` | Custom Android keystore for APK signing |
| `KEYSTORE_PASS` / `KEY_PASS` / `KEY_ALIAS` | `android` / `androiddebugkey` | Keystore credentials |

### Development & Pre-commit Hooks

This repository includes [`.pre-commit-config.yaml`](.pre-commit-config.yaml) for YAML/JSON/private-key checks, shell syntax validation (`bash -n`), `cargo clippy`, and Conventional Commits enforcement:

```bash
pre-commit install --hook-type pre-commit --hook-type commit-msg
```

### CI Release Signing (Optional)

GitHub Actions builds automatically on every push/PR to `main` and publishes a GitHub Release on `v*` tags. To sign release APKs with a persistent key instead of an ephemeral debug key, configure these repository secrets:

- `ANDROID_KEYSTORE_BASE64` — base64-encoded `.keystore` / `.jks` file
- `ANDROID_KEYSTORE_PASS` — keystore password
- `ANDROID_KEY_PASS` — key password (optional, defaults to `ANDROID_KEYSTORE_PASS`)
- `ANDROID_KEY_ALIAS` — key alias (optional, defaults to `androiddebugkey`)

---

## Changelog & License

See [CHANGELOG.md](CHANGELOG.md) for release history. Licensed under the [MIT License](LICENSE).
