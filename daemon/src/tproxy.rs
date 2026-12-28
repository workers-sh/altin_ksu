use crate::config::{AltinConfig, DNS_PORT, MIHOMO_GID, ROUTE_TABLE, TPROXY_MARK, TPROXY_PORT};
use crate::state::NetSnapshot;
use serde::Serialize;
use std::collections::HashMap;
use std::fs;
use std::io::Write;
use std::process::{Command, Stdio};

const INTRANET_V4: &[&str] = &[
    "0.0.0.0/8",
    "10.0.0.0/8",
    "100.64.0.0/10",
    "127.0.0.0/8",
    "169.254.0.0/16",
    "172.16.0.0/12",
    "192.168.0.0/16",
    "224.0.0.0/4",
    "240.0.0.0/4",
    "255.255.255.255/32",
];

/// Tethered clients always get addresses from these ranges, whatever the interface is called
/// (ap0, wlan1, swlan0, rndis0, bt-pan...). Replies from the internet never have such a source.
const TETHER_SOURCES: &[&str] = &["10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"];

#[derive(Debug, Clone, Serialize)]
pub struct InstalledPackage {
    pub package: String,
    pub uid: u32,
}

/// Fast package->UID map parsed directly from /data/system/packages.list (< 1ms).
pub fn read_package_uids() -> HashMap<String, u32> {
    let mut map = HashMap::new();
    let Ok(content) = fs::read_to_string("/data/system/packages.list") else {
        return map;
    };
    for line in content.lines() {
        let mut parts = line.split_whitespace();
        let Some(pkg) = parts.next() else { continue };
        let Some(uid_str) = parts.next() else { continue };
        if let Ok(uid) = uid_str.parse::<u32>() {
            map.insert(pkg.to_string(), uid);
        }
    }
    map
}

/// Fast UID->package map parsed from /data/system/packages.list for live connection monitoring.
pub fn read_uid_packages() -> HashMap<u32, String> {
    let mut map = HashMap::new();
    map.insert(0, "root".to_string());
    map.insert(1000, "android.system".to_string());
    map.insert(1051, "netd".to_string());
    map.insert(1068, "clatd".to_string());
    map.insert(1073, "networkstack".to_string());

    let Ok(content) = fs::read_to_string("/data/system/packages.list") else {
        return map;
    };
    for line in content.lines() {
        let mut parts = line.split_whitespace();
        let Some(pkg) = parts.next() else { continue };
        let Some(uid_str) = parts.next() else { continue };
        if let Ok(uid) = uid_str.parse::<u32>() {
            map.entry(uid).or_insert_with(|| pkg.to_string());
        }
    }
    map
}

/// Tells a tethered device from an app on the phone: it shares a /24 with one of the phone's addresses.
pub fn is_tethered_client(src_ip: &str, local_ips: &[String]) -> bool {
    let Ok(src) = src_ip.parse::<std::net::Ipv4Addr>() else {
        return false;
    };
    src.is_private()
        && !local_ips.iter().any(|ip| ip == src_ip)
        && local_ips
            .iter()
            .filter_map(|ip| ip.parse::<std::net::Ipv4Addr>().ok())
            .any(|ip| ip.octets()[..3] == src.octets()[..3])
}

/// Socket -> UID lookup table parsed from /proc/net/{tcp,tcp6,udp,udp6}.
/// Resolves real app UIDs even when mihomo reports uid=0 or empty process on Android TPROXY.
pub struct SocketUidTable {
    exact: HashMap<(bool, String, u16), u32>,
    by_port: HashMap<(bool, u16), u32>,
}

impl SocketUidTable {
    pub fn load() -> Self {
        let mut table = Self {
            exact: HashMap::new(),
            by_port: HashMap::new(),
        };
        for (path, is_udp, is_v6) in [
            ("/proc/net/tcp", false, false),
            ("/proc/net/tcp6", false, true),
            ("/proc/net/udp", true, false),
            ("/proc/net/udp6", true, true),
        ] {
            if let Ok(content) = fs::read_to_string(path) {
                table.parse_proc_net(&content, is_udp, is_v6);
            }
        }
        table
    }

    fn parse_proc_net(&mut self, content: &str, is_udp: bool, is_v6: bool) {
        for line in content.lines().skip(1) {
            let mut parts = line.split_whitespace();
            let _sl = parts.next();
            let Some(local) = parts.next() else { continue };
            let _rem = parts.next();
            let _st = parts.next();
            let _q = parts.next();
            let _tr = parts.next();
            let _retr = parts.next();
            let Some(uid_str) = parts.next() else { continue };
            let Ok(uid) = uid_str.parse::<u32>() else { continue };

            let Some((ip_hex, port_hex)) = local.split_once(':') else { continue };
            let Ok(port) = u16::from_str_radix(port_hex, 16) else { continue };
            if port == 0 {
                continue;
            }
            if let Some(ip_str) = parse_proc_ip(ip_hex, is_v6) {
                // Prefer non-root app UIDs over uid 0 if multiple entries share a port
                self.exact
                    .entry((is_udp, ip_str, port))
                    .and_modify(|e| {
                        if *e == 0 && uid > 0 {
                            *e = uid;
                        }
                    })
                    .or_insert(uid);
                self.by_port
                    .entry((is_udp, port))
                    .and_modify(|e| {
                        if *e == 0 && uid > 0 {
                            *e = uid;
                        }
                    })
                    .or_insert(uid);
            }
        }
    }

    pub fn lookup(&self, is_udp: bool, src_ip: &str, src_port: u16) -> Option<u32> {
        if src_port == 0 {
            return None;
        }
        if !src_ip.is_empty() {
            if let Some(&uid) = self.exact.get(&(is_udp, src_ip.to_string(), src_port)) {
                return Some(uid);
            }
        }
        self.by_port.get(&(is_udp, src_port)).copied()
    }
}

fn parse_proc_ip(hex: &str, is_v6: bool) -> Option<String> {
    if !is_v6 {
        if hex.len() != 8 {
            return None;
        }
        let v = u32::from_str_radix(hex, 16).ok()?;
        let b = v.to_le_bytes();
        return Some(std::net::Ipv4Addr::new(b[0], b[1], b[2], b[3]).to_string());
    }
    if hex.len() != 32 {
        return None;
    }
    let mut bytes = [0u8; 16];
    for i in 0..4 {
        let w = u32::from_str_radix(&hex[i * 8..(i + 1) * 8], 16).ok()?;
        let wb = w.to_le_bytes();
        bytes[i * 4..i * 4 + 4].copy_from_slice(&wb);
    }
    if bytes[0..10] == [0; 10] && bytes[10] == 0xff && bytes[11] == 0xff {
        return Some(std::net::Ipv4Addr::new(bytes[12], bytes[13], bytes[14], bytes[15]).to_string());
    }
    Some(std::net::Ipv6Addr::from(bytes).to_string())
}

pub fn list_user_packages() -> Vec<InstalledPackage> {
    let mut out = Vec::new();
    let Ok(content) = fs::read_to_string("/data/system/packages.list") else {
        return out;
    };
    for line in content.lines() {
        let mut parts = line.split_whitespace();
        let Some(pkg) = parts.next() else { continue };
        let Some(uid_str) = parts.next() else { continue };
        if let Ok(uid) = uid_str.parse::<u32>() {
            // Include user apps (uid >= 10000) and key system networking helpers
            if uid >= 10000 || pkg == "com.android.captiveportallogin" {
                out.push(InstalledPackage {
                    package: pkg.to_string(),
                    uid,
                });
            }
        }
    }
    out.sort_by(|a, b| a.package.cmp(&b.package));
    out
}

/// Ensures IPv4 TPROXY policy routing rule and local table 2024 route exist.
pub fn ensure_ip_rule() -> Result<(), String> {
    if !check_ip_rule() {
        let mark_mask = format!("0x{:x}/0x{:x}", TPROXY_MARK, TPROXY_MARK);
        let tbl = ROUTE_TABLE.to_string();
        let _ = Command::new("/system/bin/ip")
            .args(["rule", "add", "fwmark", &mark_mask, "table", &tbl, "pref", &tbl])
            .output();
    }
    if !check_ip_route() {
        let tbl = ROUTE_TABLE.to_string();
        let _ = Command::new("/system/bin/ip")
            .args(["route", "replace", "local", "default", "dev", "lo", "table", &tbl])
            .output();
        // Replies to tethered clients may inherit the mark: send them on to Android's own tables.
        for cidr in TETHER_SOURCES {
            let _ = Command::new("/system/bin/ip")
                .args(["route", "replace", "throw", cidr, "table", &tbl])
                .output();
        }
    }
    if check_ip_rule() && check_ip_route() {
        Ok(())
    } else {
        Err("Failed to install ip rule/route for table 2024".to_string())
    }
}

pub fn check_ip_rule() -> bool {
    let Ok(out) = Command::new("/system/bin/ip")
        .args(["rule", "show"])
        .output()
    else {
        return false;
    };
    let s = String::from_utf8_lossy(&out.stdout);
    let needle = format!("lookup {}", ROUTE_TABLE);
    s.lines().any(|l| l.contains(&needle))
}

pub fn check_ip_route() -> bool {
    let tbl = ROUTE_TABLE.to_string();
    let Ok(out) = Command::new("/system/bin/ip")
        .args(["route", "show", "table", &tbl])
        .output()
    else {
        return false;
    };
    let s = String::from_utf8_lossy(&out.stdout);
    s.contains("local default")
}

pub fn check_tproxy_rules() -> bool {
    let Ok(out) = Command::new("/system/bin/iptables")
        .args(["-w", "2", "-t", "mangle", "-C", "OUTPUT", "-j", "ALTIN_LOC"])
        .output()
    else {
        return false;
    };
    out.status.success()
}

/// Checks whether Android netd's user-app routing rule (pref 29998) is currently bound to a cellular interface.
pub fn has_cellular_default_rule() -> bool {
    let Ok(out) = Command::new("/system/bin/ip")
        .args(["rule", "show"])
        .output()
    else {
        return false;
    };
    let s = String::from_utf8_lossy(&out.stdout);
    for line in s.lines() {
        if line.starts_with("29998:") {
            if let Some(idx) = line.find("lookup ") {
                let tbl = line[idx + "lookup ".len()..].split_whitespace().next().unwrap_or("");
                if !tbl.is_empty()
                    && !tbl.starts_with("wlan")
                    && tbl != "dummy0"
                    && tbl != "local"
                    && tbl != "2024"
                {
                    return true;
                }
            }
        }
    }
    false
}

/// Atomically installs clean IPv4 TPROXY + DNS redirect rules via iptables-restore --noflush (~15ms).
/// Touches ZERO system sysctls and installs ONLY the single standard TPROXY ip rule (table 2024).
pub fn apply_tproxy(cfg: &AltinConfig, net: &NetSnapshot) -> Result<(), String> {
    // Clean any old rules first so we are 100% idempotent (zero duplicate jumps)
    teardown_tproxy(false);

    // Always sync: turning the option off while the VPN runs must lift the block right away.
    set_ipv6_disabled(cfg.disable_ipv6);
    set_tether_ipv6_blocked(cfg.share_hotspot);

    ensure_ip_rule()?;

    let pkg_map = read_package_uids();
    let mut excluded_uids: Vec<u32> = cfg
        .excluded_apps
        .iter()
        .filter_map(|pkg| pkg_map.get(pkg).copied())
        .collect();
    excluded_uids.sort_unstable();
    excluded_uids.dedup();

    run_iptables_restore(&build_rules(&net.local_ips, &excluded_uids, cfg.share_hotspot))
}

fn build_rules(local_ips: &[String], excluded_uids: &[u32], share_hotspot: bool) -> String {
    let mark_mask = format!("0x{:x}/0x{:x}", TPROXY_MARK, TPROXY_MARK);
    let mut rules = String::with_capacity(8192);

    // ===== MANGLE TABLE =====
    rules.push_str("*mangle\n");
    rules.push_str(":ALTIN_DIVERT - [0:0]\n");
    rules.push_str(":ALTIN_LOCAL_IPS - [0:0]\n");
    rules.push_str(":ALTIN_EXT - [0:0]\n");
    rules.push_str(":ALTIN_LOC - [0:0]\n");
    rules.push_str("-F ALTIN_DIVERT\n");
    rules.push_str("-F ALTIN_LOCAL_IPS\n");
    rules.push_str("-F ALTIN_EXT\n");
    rules.push_str("-F ALTIN_LOC\n");

    // ALTIN_DIVERT: accept already-established transparent sockets without clobbering Android netd fwmark bits
    rules.push_str(&format!("-A ALTIN_DIVERT -j MARK --set-xmark {}\n", mark_mask));
    rules.push_str("-A ALTIN_DIVERT -j ACCEPT\n");

    // ALTIN_LOCAL_IPS: dynamic interface IPv4s (prevents hairpinning/loops)
    for ip in local_ips {
        if is_valid_ipv4(ip) {
            rules.push_str(&format!("-A ALTIN_LOCAL_IPS -d {}/32 -j RETURN\n", ip));
        }
    }

    // ALTIN_EXT (PREROUTING): handles marked local traffic routed back via lo
    rules.push_str("-A ALTIN_EXT -p udp --dport 53 -j RETURN\n");
    rules.push_str("-A ALTIN_EXT -p tcp --dport 53 -j RETURN\n");
    for cidr in INTRANET_V4 {
        rules.push_str(&format!("-A ALTIN_EXT -d {} -j RETURN\n", cidr));
    }
    rules.push_str("-A ALTIN_EXT -j ALTIN_LOCAL_IPS\n");
    rules.push_str(&format!(
        "-A ALTIN_EXT -p tcp -i lo -j TPROXY --on-port {} --tproxy-mark {}\n",
        TPROXY_PORT, mark_mask
    ));
    rules.push_str(&format!(
        "-A ALTIN_EXT -p udp -i lo -j TPROXY --on-port {} --tproxy-mark {}\n",
        TPROXY_PORT, mark_mask
    ));

    if share_hotspot {
        // mihomo listens on 127.0.0.1 only; without --on-ip the kernel would look for a listener
        // on the address of the tethering interface and drop the packet.
        for src in TETHER_SOURCES {
            for proto in ["tcp", "udp"] {
                rules.push_str(&format!(
                    "-A ALTIN_EXT ! -i lo -s {} -p {} -j TPROXY --on-ip 127.0.0.1 --on-port {} --tproxy-mark {}\n",
                    src, proto, TPROXY_PORT, mark_mask
                ));
            }
        }
    }

    // ALTIN_LOC (OUTPUT): marks outbound phone traffic for TPROXY loopback
    // 1. NEVER touch mihomo's own traffic (gid 3005) -> ZERO LOOP GUARANTEE
    rules.push_str(&format!(
        "-A ALTIN_LOC -m owner --gid-owner {} -j RETURN\n",
        MIHOMO_GID
    ));
    // 2. Skip loopback, Android dnsmasq (1051), clatd (1068), and NetworkMonitor (1073)
    //    so Android's own connectivity validation can create ip rule 29998 without deadlocking.
    rules.push_str("-A ALTIN_LOC -o lo -j RETURN\n");
    rules.push_str("-A ALTIN_LOC -m owner --uid-owner 1051 -j RETURN\n");
    rules.push_str("-A ALTIN_LOC -m owner --uid-owner 1068 -j RETURN\n");
    rules.push_str("-A ALTIN_LOC -m owner --uid-owner 1073 -j RETURN\n");
    // 3. Skip DNS port 53 (handled by nat ALTIN_DNS_LOC)
    rules.push_str("-A ALTIN_LOC -p udp --dport 53 -j RETURN\n");
    rules.push_str("-A ALTIN_LOC -p tcp --dport 53 -j RETURN\n");
    // 4. Skip intranet & local IPs
    for cidr in INTRANET_V4 {
        rules.push_str(&format!("-A ALTIN_LOC -d {} -j RETURN\n", cidr));
    }
    rules.push_str("-A ALTIN_LOC -j ALTIN_LOCAL_IPS\n");
    // 5. Skip excluded apps by UID
    for uid in excluded_uids {
        rules.push_str(&format!(
            "-A ALTIN_LOC -m owner --uid-owner {} -j RETURN\n",
            uid
        ));
    }
    // 6. Mark remaining TCP + UDP for table 2024 -> lo -> PREROUTING TPROXY
    rules.push_str(&format!("-A ALTIN_LOC -p tcp -j MARK --set-xmark {}\n", mark_mask));
    rules.push_str(&format!("-A ALTIN_LOC -p udp -j MARK --set-xmark {}\n", mark_mask));

    rules.push_str("-I PREROUTING 1 -p tcp -m socket -j ALTIN_DIVERT\n");
    rules.push_str("-A PREROUTING -j ALTIN_EXT\n");
    rules.push_str("-I OUTPUT 1 -j ALTIN_LOC\n");
    rules.push_str("COMMIT\n");

    // ===== NAT TABLE (DNS HIJACK TO MIHOMO:1053) =====
    rules.push_str("*nat\n");
    rules.push_str(":ALTIN_DNS_LOC - [0:0]\n");
    rules.push_str("-F ALTIN_DNS_LOC\n");
    if share_hotspot {
        rules.push_str(":ALTIN_DNS_EXT - [0:0]\n");
        rules.push_str("-F ALTIN_DNS_EXT\n");
    }

    // Never redirect mihomo's own DNS lookups, dnsmasq, clatd, or NetworkMonitor
    rules.push_str(&format!(
        "-A ALTIN_DNS_LOC -m owner --gid-owner {} -j RETURN\n",
        MIHOMO_GID
    ));
    rules.push_str("-A ALTIN_DNS_LOC -m owner --uid-owner 1051 -j RETURN\n");
    rules.push_str("-A ALTIN_DNS_LOC -m owner --uid-owner 1068 -j RETURN\n");
    rules.push_str("-A ALTIN_DNS_LOC -m owner --uid-owner 1073 -j RETURN\n");
    for uid in excluded_uids {
        rules.push_str(&format!(
            "-A ALTIN_DNS_LOC -m owner --uid-owner {} -j RETURN\n",
            uid
        ));
    }
    rules.push_str(&format!(
        "-A ALTIN_DNS_LOC -p udp --dport 53 -j REDIRECT --to-ports {}\n",
        DNS_PORT
    ));
    rules.push_str(&format!(
        "-A ALTIN_DNS_LOC -p tcp --dport 53 -j REDIRECT --to-ports {}\n",
        DNS_PORT
    ));

    rules.push_str("-I OUTPUT 1 -j ALTIN_DNS_LOC\n");

    if share_hotspot {
        // Tethered clients ask the phone itself, and its dnsmasq would forward to the carrier's DNS.
        rules.push_str("-A ALTIN_DNS_EXT -i lo -j RETURN\n");
        for src in TETHER_SOURCES {
            for proto in ["udp", "tcp"] {
                rules.push_str(&format!(
                    "-A ALTIN_DNS_EXT -s {} -p {} --dport 53 -j REDIRECT --to-ports {}\n",
                    src, proto, DNS_PORT
                ));
            }
        }
        rules.push_str("-I PREROUTING 1 -j ALTIN_DNS_EXT\n");
    }
    rules.push_str("COMMIT\n");
    rules
}

/// Fast update of dynamic local interface IPv4s without restarting mihomo or touching hooks.
pub fn update_local_ips(local_ips: &[String]) {
    if !check_tproxy_rules() {
        return;
    }
    let mut rules = String::from("*mangle\n-F ALTIN_LOCAL_IPS\n");
    for ip in local_ips {
        if is_valid_ipv4(ip) {
            rules.push_str(&format!("-A ALTIN_LOCAL_IPS -d {}/32 -j RETURN\n", ip));
        }
    }
    rules.push_str("COMMIT\n");
    let _ = run_iptables_restore(&rules);
}

/// Completely removes all Altin iptables hooks, chains, and table 2024 rules/routes.
pub fn teardown_tproxy(restore_ipv6: bool) {
    // Delete DIVERT jump first
    for _ in 0..4 {
        let ok = Command::new("/system/bin/iptables")
            .args([
                "-w", "3", "-t", "mangle", "-D", "PREROUTING", "-p", "tcp", "-m", "socket", "-j",
                "ALTIN_DIVERT",
            ])
            .output()
            .map(|o| o.status.success())
            .unwrap_or(false);
        if !ok {
            break;
        }
    }

    // Delete chain jumps (loop in case duplicates ever existed)
    for (table, chain, target) in [
        ("mangle", "PREROUTING", "ALTIN_EXT"),
        ("mangle", "OUTPUT", "ALTIN_LOC"),
        ("nat", "OUTPUT", "ALTIN_DNS_LOC"),
        ("nat", "PREROUTING", "ALTIN_DNS_EXT"),
    ] {
        for _ in 0..4 {
            let ok = Command::new("/system/bin/iptables")
                .args(["-w", "3", "-t", table, "-D", chain, "-j", target])
                .output()
                .map(|o| o.status.success())
                .unwrap_or(false);
            if !ok {
                break;
            }
        }
    }

    for (table, chain) in [
        ("mangle", "ALTIN_EXT"),
        ("mangle", "ALTIN_LOC"),
        ("mangle", "ALTIN_DIVERT"),
        ("mangle", "ALTIN_LOCAL_IPS"),
        ("nat", "ALTIN_DNS_LOC"),
        ("nat", "ALTIN_DNS_EXT"),
    ] {
        let _ = Command::new("/system/bin/iptables")
            .args(["-w", "3", "-t", table, "-F", chain])
            .output();
        let _ = Command::new("/system/bin/iptables")
            .args(["-w", "3", "-t", table, "-X", chain])
            .output();
    }

    let tbl = ROUTE_TABLE.to_string();
    let mark_mask = format!("0x{:x}/0x{:x}", TPROXY_MARK, TPROXY_MARK);
    for _ in 0..4 {
        let ok = Command::new("/system/bin/ip")
            .args(["rule", "del", "fwmark", &mark_mask, "table", &tbl])
            .output()
            .map(|o| o.status.success())
            .unwrap_or(false);
        if !ok {
            break;
        }
    }
    let _ = Command::new("/system/bin/ip")
        .args(["route", "flush", "table", &tbl])
        .output();

    if restore_ipv6 {
        set_ipv6_disabled(false);
        set_tether_ipv6_blocked(false);
    }
}

/// mihomo proxies IPv4 only, so tethered clients must not get IPv6 or they would bypass the VPN.
/// Blocking FORWARD is not enough: Android forwards tethered IPv6 in BPF, before ip6tables.
/// So clients are also kept from getting an address: only a tethering phone sends router advertisements.
fn set_tether_ipv6_blocked(blocked: bool) {
    let ip6tables = |args: &[&str]| {
        Command::new("/system/bin/ip6tables")
            .args(["-w", "2", "-t", "filter"])
            .args(args)
            .output()
            .map(|o| o.status.success())
            .unwrap_or(false)
    };
    for (hook, chain, rule) in [
        ("OUTPUT", "ALTIN_V6_RA", &["-p", "icmpv6", "--icmpv6-type", "134", "-j", "DROP"][..]),
        ("FORWARD", "ALTIN_V6_FWD", &["-j", "REJECT"][..]),
    ] {
        for _ in 0..4 {
            if !ip6tables(&["-D", hook, "-j", chain]) {
                break;
            }
        }
        ip6tables(&["-F", chain]);
        ip6tables(&["-X", chain]);
        if blocked && ip6tables(&["-N", chain]) {
            ip6tables(&[&["-A", chain], rule].concat());
            ip6tables(&["-I", hook, "1", "-j", chain]);
        }
    }
}

pub fn set_ipv6_disabled(disabled: bool) {
    // Never touch /proc/sys/net/ipv6/conf/*/disable_ipv6 (breaks Qualcomm rmnet bearers).
    // Block only user-app IPv6 via ip6tables (bypassing uid 0-9999 system/radio/IMS and gid 3005).
    for _ in 0..4 {
        let ok = Command::new("/system/bin/ip6tables")
            .args(["-w", "2", "-t", "filter", "-D", "OUTPUT", "-j", "ALTIN_V6_BLOCK"])
            .output()
            .map(|o| o.status.success())
            .unwrap_or(false);
        if !ok {
            break;
        }
    }
    let _ = Command::new("/system/bin/ip6tables")
        .args(["-w", "2", "-t", "filter", "-F", "ALTIN_V6_BLOCK"])
        .output();
    let _ = Command::new("/system/bin/ip6tables")
        .args(["-w", "2", "-t", "filter", "-X", "ALTIN_V6_BLOCK"])
        .output();

    if disabled {
        let v6_rules = format!(
r#"*filter
:ALTIN_V6_BLOCK - [0:0]
-F ALTIN_V6_BLOCK
-A ALTIN_V6_BLOCK -o lo -j RETURN
-A ALTIN_V6_BLOCK -m owner --uid-owner 0-9999 -j RETURN
-A ALTIN_V6_BLOCK -m owner --gid-owner {} -j RETURN
-A ALTIN_V6_BLOCK -d ::1/128 -j RETURN
-A ALTIN_V6_BLOCK -d fe80::/10 -j RETURN
-A ALTIN_V6_BLOCK -d ff00::/8 -j RETURN
-A ALTIN_V6_BLOCK -p tcp -j REJECT --reject-with tcp-reset
-A ALTIN_V6_BLOCK -j REJECT --reject-with icmp6-port-unreachable
-I OUTPUT 1 -j ALTIN_V6_BLOCK
COMMIT
"#,
            MIHOMO_GID
        );
        if let Ok(mut child) = Command::new("/system/bin/ip6tables-restore")
            .args(["-w", "3", "--noflush"])
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
        {
            if let Some(mut stdin) = child.stdin.take() {
                let _ = stdin.write_all(v6_rules.as_bytes());
            }
            let _ = child.wait();
        }
    }
}

fn run_iptables_restore(rules: &str) -> Result<(), String> {
    let mut child = Command::new("/system/bin/iptables-restore")
        .args(["-w", "5", "--noflush"])
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|e| format!("spawn iptables-restore: {}", e))?;

    if let Some(mut stdin) = child.stdin.take() {
        stdin
            .write_all(rules.as_bytes())
            .map_err(|e| format!("write iptables-restore: {}", e))?;
    }

    let out = child
        .wait_with_output()
        .map_err(|e| format!("wait iptables-restore: {}", e))?;

    if out.status.success() {
        Ok(())
    } else {
        let stderr = String::from_utf8_lossy(&out.stderr);
        Err(format!("iptables-restore failed: {}", stderr.trim()))
    }
}

fn is_valid_ipv4(ip: &str) -> bool {
    ip.parse::<std::net::Ipv4Addr>().is_ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tethered_clients_are_told_from_the_phone() {
        let ips = ["10.20.30.40".to_string(), "192.168.43.1".to_string()];
        assert!(is_tethered_client("192.168.43.57", &ips));
        for own in ["192.168.43.1", "10.20.30.40", "127.0.0.1", "10.99.0.1", ""] {
            assert!(!is_tethered_client(own, &ips), "{own}");
        }
    }

    #[test]
    fn hotspot_rules_exist_only_when_enabled() {
        let ips = ["10.20.30.40".to_string(), "192.168.43.1".to_string()];
        let on = build_rules(&ips, &[10300], true);
        let off = build_rules(&ips, &[10300], false);

        let client = "-A ALTIN_EXT ! -i lo -s 192.168.0.0/16 -p tcp -j TPROXY --on-ip 127.0.0.1 --on-port 1536 --tproxy-mark 0x1000000/0x1000000\n";
        assert!(on.contains(client));
        // Traffic to the phone itself must be let through before clients are intercepted.
        assert!(on.find("-A ALTIN_EXT -d 192.168.0.0/16 -j RETURN").unwrap() < on.find(client).unwrap());
        assert!(on.contains("-A ALTIN_DNS_EXT -s 192.168.0.0/16 -p udp --dport 53 -j REDIRECT --to-ports 1053\n"));

        assert!(!off.contains("! -i lo") && !off.contains("ALTIN_DNS_EXT"));
        // The phone's own rules do not depend on the option.
        assert!(off.lines().all(|line| on.lines().any(|l| l == line)));
        assert_eq!(on.matches("COMMIT\n").count(), 2);
    }
}
