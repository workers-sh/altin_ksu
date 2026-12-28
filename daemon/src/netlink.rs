use crate::state::{NetKind, NetSnapshot};
use std::process::Command;
use std::sync::mpsc::Sender;
use std::thread;
use std::time::{Duration, Instant};

const NETLINK_ROUTE: i32 = 0;
const RTMGRP_LINK: u32 = 1;
const RTMGRP_IPV4_IFADDR: u32 = 0x10;
const RTMGRP_IPV4_ROUTE: u32 = 0x40;
const RTMGRP_IPV4_RULE: u32 = 0x80;

const RTM_NEWLINK: u16 = 16;
const RTM_DELLINK: u16 = 17;
const RTM_NEWADDR: u16 = 20;
const RTM_DELADDR: u16 = 21;
const RTM_NEWROUTE: u16 = 24;
const RTM_DELROUTE: u16 = 25;
const RTM_NEWRULE: u16 = 32;
const RTM_DELRULE: u16 = 33;

#[derive(Debug, Clone, Copy)]
pub enum NetEvent {
    NetworkChanged,
    RuleAdded,
    RuleDeleted,
}

#[repr(C)]
#[derive(Copy, Clone)]
struct NlMsgHdr {
    nlmsg_len: u32,
    nlmsg_type: u16,
    nlmsg_flags: u16,
    nlmsg_seq: u32,
    nlmsg_pid: u32,
}

#[repr(C)]
#[derive(Copy, Clone)]
struct SockAddrNl {
    nl_family: u16,
    nl_pad: u16,
    nl_pid: u32,
    nl_groups: u32,
}

pub fn spawn_netlink_listener(tx: Sender<NetEvent>) {
    thread::spawn(move || loop {
        if let Err(_) = run_netlink_loop(&tx) {
            thread::sleep(Duration::from_secs(2));
        }
    });
}

fn run_netlink_loop(tx: &Sender<NetEvent>) -> Result<(), i32> {
    unsafe {
        let fd = libc::socket(
            libc::AF_NETLINK,
            libc::SOCK_RAW | libc::SOCK_CLOEXEC,
            NETLINK_ROUTE,
        );
        if fd < 0 {
            return Err(-1);
        }

        let mut addr = SockAddrNl {
            nl_family: libc::AF_NETLINK as u16,
            nl_pad: 0,
            nl_pid: 0,
            nl_groups: RTMGRP_LINK | RTMGRP_IPV4_IFADDR | RTMGRP_IPV4_ROUTE | RTMGRP_IPV4_RULE,
        };

        let rc = libc::bind(
            fd,
            &mut addr as *mut SockAddrNl as *const libc::sockaddr,
            std::mem::size_of::<SockAddrNl>() as libc::socklen_t,
        );
        if rc < 0 {
            libc::close(fd);
            return Err(-2);
        }

        let mut buf = [0u8; 16384];
        let mut last_net_emit = Instant::now() - Duration::from_secs(10);
        let mut last_rule_add_emit = Instant::now() - Duration::from_secs(10);
        let mut last_rule_emit = Instant::now() - Duration::from_secs(10);

        loop {
            let n = libc::recv(fd, buf.as_mut_ptr() as *mut libc::c_void, buf.len(), 0);
            if n <= 0 {
                if n < 0 {
                    let err = *libc::__errno_location();
                    if err == libc::EINTR || err == libc::ENOBUFS {
                        continue;
                    }
                }
                break;
            }

            let total = n as usize;
            let mut offset = 0usize;
            let mut saw_net = false;
            let mut saw_rule_add = false;
            let mut saw_rule_del = false;

            while offset + std::mem::size_of::<NlMsgHdr>() <= total {
                let hdr = *(buf.as_ptr().add(offset) as *const NlMsgHdr);
                let len = hdr.nlmsg_len as usize;
                if len < std::mem::size_of::<NlMsgHdr>() || offset + len > total {
                    break;
                }

                match hdr.nlmsg_type {
                    RTM_NEWLINK | RTM_DELLINK | RTM_NEWADDR | RTM_DELADDR => {
                        saw_net = true;
                    }
                    RTM_NEWROUTE | RTM_DELROUTE => {
                        // Ignore our own route table 2024 notifications; accept all Android tables
                        // (including table > 255 where rtm_table=0 and RTA_TABLE holds 1016/1023).
                        let payload_off = offset + std::mem::size_of::<NlMsgHdr>();
                        if payload_off + 12 <= offset + len {
                            let rtm_table = buf[payload_off + 4];
                            let mut tbl_id = rtm_table as u32;
                            // Parse rtattr starting at payload_off + 12 to check RTA_TABLE (15)
                            let mut attr_off = payload_off + 12;
                            while attr_off + 4 <= offset + len {
                                let rta_len = u16::from_ne_bytes([buf[attr_off], buf[attr_off + 1]]) as usize;
                                let rta_type = u16::from_ne_bytes([buf[attr_off + 2], buf[attr_off + 3]]);
                                if rta_len < 4 || attr_off + rta_len > offset + len {
                                    break;
                                }
                                if rta_type == 15 && rta_len >= 8 {
                                    tbl_id = u32::from_ne_bytes([
                                        buf[attr_off + 4],
                                        buf[attr_off + 5],
                                        buf[attr_off + 6],
                                        buf[attr_off + 7],
                                    ]);
                                    break;
                                }
                                attr_off += (rta_len + 3) & !3;
                            }
                            if tbl_id != crate::config::ROUTE_TABLE && tbl_id != 255 {
                                saw_net = true;
                            }
                        }
                    }
                    RTM_NEWRULE => {
                        saw_rule_add = true;
                    }
                    RTM_DELRULE => {
                        saw_rule_del = true;
                    }
                    _ => {}
                }

                // NLMSG_ALIGN = 4
                let aligned = (len + 3) & !3;
                if aligned == 0 {
                    break;
                }
                offset += aligned;
            }

            let now = Instant::now();
            if saw_rule_del && now.duration_since(last_rule_emit) >= Duration::from_millis(300) {
                last_rule_emit = now;
                let _ = tx.send(NetEvent::RuleDeleted);
            }
            if saw_rule_add && now.duration_since(last_rule_add_emit) >= Duration::from_millis(500) {
                last_rule_add_emit = now;
                let _ = tx.send(NetEvent::RuleAdded);
            }
            if saw_net && now.duration_since(last_net_emit) >= Duration::from_millis(200) {
                last_net_emit = now;
                let _ = tx.send(NetEvent::NetworkChanged);
            }
        }

        libc::close(fd);
    }
    Err(-3)
}

/// Probes current network state (Wi-Fi SSID/BSSID/IP or Cellular or None) + all local IPv4s.
pub fn probe_network() -> NetSnapshot {
    let (mut local_ips, mut wlan_ip, mut has_cellular_ip) = read_ipv4_addrs();
    let (mut ssid, mut bssid, mut wifi_connected) = read_wifi_info();

    // If wlan0 has an IP or wifi is connecting but BSSID isn't populated yet, retry briefly (max 2x 250ms)
    for _ in 0..2 {
        if wifi_connected && (!bssid.is_empty() || !ssid.is_empty()) && !wlan_ip.is_empty() {
            break;
        }
        if !wifi_connected && wlan_ip.is_empty() {
            break;
        }
        thread::sleep(Duration::from_millis(250));
        let (ips2, wip2, cell2) = read_ipv4_addrs();
        local_ips = ips2;
        wlan_ip = wip2;
        has_cellular_ip = cell2;
        let (s2, b2, wc2) = read_wifi_info();
        ssid = s2;
        bssid = b2;
        wifi_connected = wc2;
    }

    let kind = if wifi_connected || (!wlan_ip.is_empty() && (!bssid.is_empty() || !ssid.is_empty())) {
        NetKind::Wifi
    } else if has_cellular_ip {
        NetKind::Cellular
    } else if !local_ips.is_empty() {
        // Fallback: non-loopback IPv4 present (e.g. USB/eth/other cellular iface)
        NetKind::Cellular
    } else {
        NetKind::None
    };

    let ip = if kind == NetKind::Wifi {
        wlan_ip
    } else {
        local_ips.first().cloned().unwrap_or_default()
    };

    if kind != NetKind::Wifi {
        ssid.clear();
        bssid.clear();
    }

    NetSnapshot {
        kind,
        ssid,
        bssid,
        ip,
        local_ips,
    }
}

fn read_ipv4_addrs() -> (Vec<String>, String, bool) {
    let out = Command::new("/system/bin/ip")
        .args(["-4", "-o", "addr", "show"])
        .output();
    let Ok(out) = out else {
        return (Vec::new(), String::new(), false);
    };
    let text = String::from_utf8_lossy(&out.stdout);
    let mut local_ips = Vec::new();
    let mut wlan_ip = String::new();
    let mut has_cellular = false;

    for line in text.lines() {
        let parts: Vec<&str> = line.split_whitespace().collect();
        if parts.len() < 4 {
            continue;
        }
        let iface = parts[1];
        if iface == "lo" || iface.starts_with("dummy") {
            continue;
        }
        if let Some(inet_idx) = parts.iter().position(|&p| p == "inet") {
            if let Some(cidr) = parts.get(inet_idx + 1) {
                let ip = cidr.split('/').next().unwrap_or("").trim();
                if ip.is_empty() {
                    continue;
                }
                if !local_ips.iter().any(|x| x == ip) {
                    local_ips.push(ip.to_string());
                }
                if iface == "wlan0" || iface == "wlan1" {
                    if wlan_ip.is_empty() {
                        wlan_ip = ip.to_string();
                    }
                } else if iface.starts_with("rmnet")
                    || iface.starts_with("ccmni")
                    || iface.starts_with("v4-rmnet")
                    || iface.starts_with("clat")
                    || iface.starts_with("pdp")
                {
                    has_cellular = true;
                }
            }
        }
    }

    local_ips.sort();
    (local_ips, wlan_ip, has_cellular)
}

fn read_wifi_info() -> (String, String, bool) {
    let out = Command::new("/system/bin/dumpsys")
        .arg("wifi")
        .output();
    let Ok(out) = out else {
        return (String::new(), String::new(), false);
    };
    let text = String::from_utf8_lossy(&out.stdout);

    let mut ssid = String::new();
    let mut bssid_raw = String::new();
    let mut completed = false;
    let mut freq = String::new();

    for line in text.lines() {
        if line.contains("mWifiInfo") && line.contains("BSSID:") {
            if line.contains("Supplicant state: COMPLETED") {
                completed = true;
            }
            if let Some(s) = extract_field(line, "SSID: ") {
                let cleaned = s.trim().trim_matches('"').trim();
                if !cleaned.is_empty()
                    && cleaned != "<unknown ssid>"
                    && cleaned != "<none>"
                    && cleaned != "null"
                {
                    ssid = cleaned.to_string();
                }
            }
            if let Some(b) = extract_field(line, "BSSID: ") {
                let cleaned = b.trim();
                if is_valid_bssid_or_mask(cleaned)
                    && cleaned != "00:00:00:00:00:00"
                    && cleaned != "02:00:00:00:00:00"
                {
                    bssid_raw = cleaned.to_ascii_uppercase();
                }
            }
            if let Some(f) = extract_field(line, "Frequency: ") {
                freq = f.chars().take_while(|c| c.is_ascii_digit()).collect();
            }
            break;
        }
    }

    // If Android masked the BSSID with '*', try to resolve from Candidate / score lines in dumpsys wifi
    let bssid = if bssid_raw.contains('*') {
        resolve_masked_bssid(&text, &bssid_raw, &freq).unwrap_or_default()
    } else {
        bssid_raw
    };

    // Fallback SSID via `cmd wifi status` if dumpsys masked SSID
    if completed && ssid.is_empty() {
        if let Ok(cmd_out) = Command::new("/system/bin/cmd")
            .args(["wifi", "status"])
            .output()
        {
            let s = String::from_utf8_lossy(&cmd_out.stdout);
            for line in s.lines() {
                if let Some(idx) = line.find("Wifi is connected to") {
                    let rest = line[idx + "Wifi is connected to".len()..].trim();
                    let cleaned = rest.trim_matches('"').trim();
                    if !cleaned.is_empty()
                        && cleaned != "<unknown ssid>"
                        && cleaned != "<none>"
                    {
                        ssid = cleaned.to_string();
                        break;
                    }
                }
            }
        }
    }

    let connected = completed && (!bssid.is_empty() || !ssid.is_empty());
    (ssid, bssid, connected)
}

fn extract_field<'a>(line: &'a str, key: &str) -> Option<&'a str> {
    let idx = line.find(key)?;
    let rest = &line[idx + key.len()..];
    let end = rest.find(',').unwrap_or(rest.len());
    Some(&rest[..end])
}

fn is_valid_bssid_or_mask(s: &str) -> bool {
    let parts: Vec<&str> = s.split(':').collect();
    if parts.len() != 6 {
        return false;
    }
    parts.iter().all(|p| {
        if p.contains('*') {
            !p.is_empty() && p.len() <= 2
        } else {
            p.len() == 2 && p.chars().all(|c| c.is_ascii_hexdigit())
        }
    })
}

fn mac_matches_mask(mac: &str, mask: &str) -> bool {
    let m: Vec<&str> = mask.split(':').collect();
    let b: Vec<&str> = mac.split(':').collect();
    if m.len() != 6 || b.len() != 6 {
        return false;
    }
    for i in 0..6 {
        if m[i].contains('*') {
            continue;
        }
        if !m[i].eq_ignore_ascii_case(b[i]) {
            return false;
        }
    }
    true
}

fn resolve_masked_bssid(text: &str, mask: &str, freq: &str) -> Option<String> {
    let mut best_freq = None;
    let mut best_any = None;

    for line in text.lines() {
        if line.contains("mWifiInfo") {
            continue;
        }
        let bytes = line.as_bytes();
        if bytes.len() < 17 {
            continue;
        }
        let mut i = 0;
        while i + 17 <= bytes.len() {
            if bytes[i + 2] == b':'
                && bytes[i + 5] == b':'
                && bytes[i + 8] == b':'
                && bytes[i + 11] == b':'
                && bytes[i + 14] == b':'
            {
                if let Ok(cand) = std::str::from_utf8(&bytes[i..i + 17]) {
                    if !cand.contains('*')
                        && is_valid_bssid_or_mask(cand)
                        && mac_matches_mask(cand, mask)
                    {
                        let upper = cand.to_ascii_uppercase();
                        if !freq.is_empty() && line.contains(freq) {
                            best_freq = Some(upper.clone());
                            if line.contains("current") || line.contains("connected") {
                                return Some(upper);
                            }
                        }
                        if best_any.is_none() {
                            best_any = Some(upper);
                        }
                    }
                }
                i += 17;
            } else {
                i += 1;
            }
        }
    }
    best_freq.or(best_any)
}
