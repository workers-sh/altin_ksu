# Altin VPN

Fast, minimal transparent VPN module for **KernelSU / KernelSU Next / Magisk** powered by a pure **Rust Netlink daemon** (`aarch64-unknown-linux-musl`), vanilla **mihomo** core, an OLED **WebUI**, and a zero-root companion Android app (**Quick Settings Tile** + **Key Mapper** trigger).

## Architecture

| Component | Description |
| :--- | :--- |
| **`daemon/`** | Static Rust binary (`altin-daemon`). Listens to Linux Netlink events (`RTM_NEWADDR`/`DELADDR`/`NEWROUTE`/`NEWRULE`) for instant network-change reactions, manages classic TPROXY (`ip rule 2024`, `mangle`/`nat` iptables) without touching `/proc/sys` or Android global settings, supervises `mihomo`, and serves the embedded HTTP/SSE WebUI on `127.0.0.1:9099`. |
| **`app/`** | Lightweight zero-root Android companion (`Altin.apk`, `dev.local.altinvpn`). Provides a live SSE-backed Quick Settings Tile, Key Mapper broadcast receiver, short heads-up status notifications, and a WebView dashboard with native app names and icons. |
| **`module/`** | KernelSU / Magisk module scripts (`customize.sh`, `service.sh`, `action.sh`, `uninstall.sh`, `webroot/`). |
| **`mihomo`** | Vanilla [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo) `android-arm64-v8` core + `Private.mrs` / `Private_IP.mrs` rule sets (fetched automatically at build time). |

## Features

- **Zero-polling network awareness**: Instant switching on Wi-Fi ↔ Cellular transitions via Netlink, with automatic `NetworkMonitor` (`uid 1073`) bypass so Android connectivity checks never deadlock.
- **Live traffic monitor**: Real-time view of active & recent connections (`VPN` / `DIRECT` / `REJECT`) with per-app icon & name resolution via `/proc/net/{tcp,tcp6,udp,udp6}`, domain/IP/rule inspection, and 1-tap domain/app bypass actions.
- **Config, RU Direct & YAML editor**: Toggleable RU Direct bypass, custom routing rules (`DOMAIN-SUFFIX`/`DOMAIN`/`DOMAIN-KEYWORD`/`IP-CIDR`), and live `config.yaml` preview/editor validated with `mihomo -t`.
- **Settings backup (Export / Import)**: Export/import full JSON backups via Android `Downloads/`, Share Sheet, clipboard, or file picker.
- **Wi-Fi MAC (BSSID) & SSID bypass**: Automatically stops VPN on trusted home routers and resumes on cellular or untrusted Wi-Fi; manual override works anytime.
- **Per-app exclusions**: Visual app picker with real app names, icons, and search.
- **Subscription & node management**: Add/remove subscriptions, switch nodes (persisted in `mihomo` `cache.db`), and run group or per-node latency tests directly from the OLED WebUI (RU / EN).
- **Live Quick Settings Tile & Key Mapper**: Real-time tile updates while the notification shade is open, plus short silent heads-up notifications on state changes.

## Installation

1. Download `Altin-VPN-<version>.zip` from [Releases](../../releases) (or Actions artifacts).
2. Flash the ZIP in **KernelSU / KernelSU Next** (or Magisk) and reboot.
3. Open the **Altin** app (or `http://127.0.0.1:9099/`), add your subscription URL in **Subscriptions**, and optionally configure Wi-Fi MAC/SSID bypass and excluded apps.

### Key Mapper Integration

To toggle Altin VPN with a hardware button (e.g. double-press):

- **Action**: Send intent
- **Target**: Broadcast receiver
- **Action**: `dev.local.altinvpn.TOGGLE`
- **Package**: `dev.local.altinvpn`
- **Class**: `dev.local.altinvpn.ToggleReceiver`

## Building Locally

### Prerequisites

- Rust with `aarch64-unknown-linux-musl` target (`rustup target add aarch64-unknown-linux-musl`)
- Android SDK (`ANDROID_HOME` or `ANDROID_SDK_ROOT` with `build-tools` and `platforms/android-*`)
- JDK 11+ (`javac`, `keytool`)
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

### CI Release Signing (Optional)

GitHub Actions builds automatically on every push/PR to `main` and publishes a GitHub Release on `v*` tags. To sign release APKs with a persistent key instead of an ephemeral debug key, configure these repository secrets:

- `ANDROID_KEYSTORE_BASE64` — base64-encoded `.keystore` / `.jks` file
- `ANDROID_KEYSTORE_PASS` — keystore password
- `ANDROID_KEY_PASS` — key password (optional, defaults to `ANDROID_KEYSTORE_PASS`)
- `ANDROID_KEY_ALIAS` — key alias (optional, defaults to `androiddebugkey`)

### Development Hooks (pre-commit)

```bash
pip install pre-commit
pre-commit install --hook-type pre-commit --hook-type commit-msg
```

## License

[MIT](LICENSE)
