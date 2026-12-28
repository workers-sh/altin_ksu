use crate::config::AltinConfig;
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;
use std::time::{SystemTime, UNIX_EPOCH};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum OverrideMode {
    Auto,
    ForceOn,
    ForceOff,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum NetKind {
    Wifi,
    Cellular,
    None,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct NetSnapshot {
    pub kind: NetKind,
    pub ssid: String,
    pub bssid: String,
    pub ip: String,
    pub local_ips: Vec<String>,
}

impl Default for NetSnapshot {
    fn default() -> Self {
        Self {
            kind: NetKind::None,
            ssid: String::new(),
            bssid: String::new(),
            ip: String::new(),
            local_ips: Vec::new(),
        }
    }
}

impl NetSnapshot {
    /// Network identity used to decide if the user genuinely switched networks
    /// (so manual ForceOn/ForceOff should reset to Auto).
    /// Roaming between 2.4GHz and 5GHz on the same SSID keeps the same identity.
    pub fn network_identity(&self) -> String {
        match self.kind {
            NetKind::Wifi => {
                if !self.ssid.is_empty() {
                    format!("wifi:{}", self.ssid.to_ascii_lowercase())
                } else if !self.bssid.is_empty() {
                    format!("wifi:{}", self.bssid.to_ascii_uppercase())
                } else {
                    "wifi:unknown".to_string()
                }
            }
            NetKind::Cellular => "cellular".to_string(),
            NetKind::None => "none".to_string(),
        }
    }
}

#[derive(Debug, Clone, Serialize)]
pub struct LogEntry {
    pub ts: u64,
    pub level: String,
    pub msg: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct StatusSnapshot {
    pub running: bool,
    pub desired: bool,
    pub mode: OverrideMode,
    pub reason: String,
    pub uptime_sec: u64,
    pub network: NetSnapshot,
    pub mihomo_pid: Option<u32>,
    pub mihomo_rss_kb: u64,
    pub daemon_rss_kb: u64,
    pub ip_rule_ok: bool,
    pub tproxy_ok: bool,
    pub active_node: String,
    pub mihomo_version: String,
    pub last_error: String,
    pub config: AltinConfig,
    pub seq: u64,
}

pub struct LogRing {
    buf: VecDeque<LogEntry>,
    cap: usize,
}

impl LogRing {
    pub fn new(cap: usize) -> Self {
        Self {
            buf: VecDeque::with_capacity(cap),
            cap,
        }
    }

    pub fn push(&mut self, level: &str, msg: impl Into<String>) {
        if self.buf.len() >= self.cap {
            self.buf.pop_front();
        }
        self.buf.push_back(LogEntry {
            ts: unix_now(),
            level: level.to_string(),
            msg: msg.into(),
        });
    }

    pub fn entries(&self) -> Vec<LogEntry> {
        self.buf.iter().cloned().collect()
    }
}

/// Pure, deterministic policy evaluation:
/// Returns (should_run, reason_code).
pub fn evaluate_policy(cfg: &AltinConfig, net: &NetSnapshot) -> (bool, String) {
    match net.kind {
        NetKind::Wifi => {
            if !cfg.auto_wifi {
                return (false, "wifi_auto_off".to_string());
            }
            if cfg.mac_filter_enabled && !net.bssid.is_empty() {
                let cur = net.bssid.to_ascii_uppercase();
                if cfg.bypass_macs.iter().any(|m| m.eq_ignore_ascii_case(&cur)) {
                    return (false, "wifi_bypass_mac".to_string());
                }
            }
            if cfg.ssid_filter_enabled && !net.ssid.is_empty() {
                let cur = net.ssid.trim();
                if cfg.bypass_ssids.iter().any(|s| s.eq_ignore_ascii_case(cur)) {
                    return (false, "wifi_bypass_ssid".to_string());
                }
            }
            (true, "wifi_proxy".to_string())
        }
        NetKind::Cellular => {
            if cfg.auto_cellular {
                (true, "cellular".to_string())
            } else {
                (false, "cellular_auto_off".to_string())
            }
        }
        NetKind::None => (false, "no_network".to_string()),
    }
}

/// Applies manual override on top of automatic policy.
pub fn compute_desired(
    cfg: &AltinConfig,
    net: &NetSnapshot,
    mode: OverrideMode,
) -> (bool, String) {
    match mode {
        OverrideMode::ForceOn => (true, "manual_on".to_string()),
        OverrideMode::ForceOff => (false, "manual_off".to_string()),
        OverrideMode::Auto => evaluate_policy(cfg, net),
    }
}

pub fn unix_now() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

pub fn read_rss_kb(pid: u32) -> u64 {
    let path = format!("/proc/{}/status", pid);
    let Ok(content) = std::fs::read_to_string(path) else {
        return 0;
    };
    for line in content.lines() {
        if let Some(rest) = line.strip_prefix("VmRSS:") {
            if let Some(tok) = rest.split_whitespace().next() {
                return tok.parse().unwrap_or(0);
            }
        }
    }
    0
}
