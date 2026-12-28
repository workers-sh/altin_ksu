mod config;
mod http_api;
mod mihomo;
mod netlink;
mod state;
mod tproxy;

use config::{AltinConfig, DAEMON_HTTP_PORT};
use mihomo::MihomoProcess;
use netlink::{probe_network, spawn_netlink_listener, NetEvent};
use state::{compute_desired, read_rss_kb, LogRing, NetSnapshot, OverrideMode, StatusSnapshot};
use std::process::Command;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::{Duration, Instant};

static RUNNING_DAEMON: AtomicBool = AtomicBool::new(true);

extern "C" fn handle_signal(_sig: libc::c_int) {
    RUNNING_DAEMON.store(false, Ordering::SeqCst);
}

pub enum Cmd {
    Net(NetEvent),
    Toggle(Sender<StatusSnapshot>),
    SetRunning(bool, Sender<StatusSnapshot>),
    ResetAuto(Sender<StatusSnapshot>),
    UpdateConfig(AltinConfig, Sender<Result<StatusSnapshot, String>>),
    RestartCore(Sender<Result<StatusSnapshot, String>>),
    FlushConnections(Sender<()>),
    WatchdogTick,
    Shutdown,
}

pub struct SharedState {
    pub status: Mutex<StatusSnapshot>,
    pub logs: Mutex<LogRing>,
    pub sse_cond: (Mutex<u64>, Condvar),
}

impl SharedState {
    pub fn log(&self, level: &str, msg: impl Into<String>) {
        let s = msg.into();
        if let Ok(mut ring) = self.logs.lock() {
            ring.push(level, s);
        }
    }

    pub fn publish_status(&self, mut snap: StatusSnapshot) -> StatusSnapshot {
        let new_seq = {
            let mut guard = self.sse_cond.0.lock().unwrap();
            *guard += 1;
            let seq = *guard;
            snap.seq = seq;
            if let Ok(mut st) = self.status.lock() {
                *st = snap.clone();
            }
            self.sse_cond.1.notify_all();
            seq
        };
        let _ = new_seq;
        snap
    }

    pub fn snapshot(&self) -> StatusSnapshot {
        self.status.lock().unwrap().clone()
    }
}

struct Engine {
    cfg: AltinConfig,
    net: NetSnapshot,
    mode: OverrideMode,
    mihomo: MihomoProcess,
    tproxy_active: bool,
    last_error: String,
    cached_version: String,
    cached_node: String,
    last_node_check: Instant,
    crash_backoff_until: Instant,
    crash_streak: u32,
    shared: Arc<SharedState>,
}

impl Engine {
    fn new(cfg: AltinConfig, shared: Arc<SharedState>) -> Self {
        let net = probe_network();
        Self {
            cfg,
            net,
            mode: OverrideMode::Auto,
            mihomo: MihomoProcess::new(),
            tproxy_active: false,
            last_error: String::new(),
            cached_version: String::new(),
            cached_node: String::new(),
            last_node_check: Instant::now() - Duration::from_secs(60),
            crash_backoff_until: Instant::now() - Duration::from_secs(60),
            crash_streak: 0,
            shared,
        }
    }

    fn build_snapshot(&mut self) -> StatusSnapshot {
        let pid = self.mihomo.pid();
        let running = pid.is_some();
        let (_, reason) = compute_desired(&self.cfg, &self.net, self.mode);
        let (desired, _) = compute_desired(&self.cfg, &self.net, self.mode);

        if running && self.last_node_check.elapsed() >= Duration::from_secs(2) {
            let (node, ver) = mihomo::get_active_node_and_version();
            if !node.is_empty() {
                self.cached_node = node;
            }
            if !ver.is_empty() {
                self.cached_version = ver;
            }
            self.last_node_check = Instant::now();
        }

        let mihomo_rss_kb = pid.map(read_rss_kb).unwrap_or(0);
        let daemon_rss_kb = read_rss_kb(std::process::id());
        let ip_rule_ok = if running {
            tproxy::check_ip_rule() && tproxy::check_ip_route()
        } else {
            false
        };
        let tproxy_ok = if running {
            tproxy::check_tproxy_rules()
        } else {
            false
        };

        StatusSnapshot {
            running,
            desired,
            mode: self.mode,
            reason,
            uptime_sec: self.mihomo.uptime_sec(),
            network: self.net.clone(),
            mihomo_pid: pid,
            mihomo_rss_kb,
            daemon_rss_kb,
            ip_rule_ok,
            tproxy_ok,
            active_node: if running {
                self.cached_node.clone()
            } else {
                String::new()
            },
            mihomo_version: self.cached_version.clone(),
            last_error: self.last_error.clone(),
            config: self.cfg.clone(),
            seq: 0,
        }
    }

    fn sync_and_notify(&mut self, notify_tile: bool) -> StatusSnapshot {
        let snap = self.build_snapshot();
        let published = self.shared.publish_status(snap);
        if notify_tile {
            notify_android_tile(published.running, &published.reason, false);
        }
        published
    }

    fn reconcile(&mut self, force_tproxy_rebuild: bool) -> StatusSnapshot {
        let was_running = self.mihomo.is_running();
        let (desired, reason) = compute_desired(&self.cfg, &self.net, self.mode);

        if desired {
            if !was_running {
                if Instant::now() < self.crash_backoff_until {
                    return self.sync_and_notify(false);
                }
                if let Err(e) = self.cfg.write_mihomo_yaml() {
                    self.last_error = format!("config.yaml write error: {}", e);
                    self.shared.log("ERROR", &self.last_error);
                    return self.sync_and_notify(true);
                }
                // On cold cellular attach, give Android NetworkMonitor up to 1.2s to install ip rule 29998
                // before spawning mihomo so its initial health-check & sockets succeed immediately.
                if self.net.kind == state::NetKind::Cellular && !tproxy::has_cellular_default_rule() {
                    let deadline = Instant::now() + Duration::from_millis(1200);
                    while Instant::now() < deadline {
                        thread::sleep(Duration::from_millis(100));
                        if tproxy::has_cellular_default_rule() {
                            break;
                        }
                    }
                }
                match self.mihomo.start() {
                    Ok(pid) => {
                        self.crash_streak = 0;
                        match tproxy::apply_tproxy(&self.cfg, &self.net) {
                            Ok(()) => {
                                self.tproxy_active = true;
                                self.last_error.clear();
                                self.last_node_check = Instant::now() - Duration::from_secs(60);
                                mihomo::flush_connections();
                                self.shared.log(
                                    "INFO",
                                    format!(
                                        "VPN STARTED (pid={}, reason={}, net={:?}, ssid={}, bssid={})",
                                        pid, reason, self.net.kind, self.net.ssid, self.net.bssid
                                    ),
                                );
                            }
                            Err(e) => {
                                self.last_error = e.clone();
                                self.shared.log("ERROR", format!("TPROXY failed: {}", e));
                                self.mihomo.stop();
                                tproxy::teardown_tproxy(true);
                                self.tproxy_active = false;
                            }
                        }
                    }
                    Err(e) => {
                        self.crash_streak += 1;
                        let delay = (self.crash_streak * 2).min(15) as u64;
                        self.crash_backoff_until = Instant::now() + Duration::from_secs(delay);
                        self.last_error = e.clone();
                        self.shared
                            .log("ERROR", format!("mihomo start failed (retry in {}s): {}", delay, e));
                        tproxy::teardown_tproxy(true);
                        self.tproxy_active = false;
                    }
                }
            } else {
                // Already running: rebuild TPROXY if requested (e.g. excluded apps / ipv6 changed)
                if force_tproxy_rebuild || !self.tproxy_active || !tproxy::check_tproxy_rules() {
                    match tproxy::apply_tproxy(&self.cfg, &self.net) {
                        Ok(()) => {
                            self.tproxy_active = true;
                            self.last_error.clear();
                            mihomo::flush_connections();
                            self.shared.log("INFO", "TPROXY rules rebuilt cleanly");
                        }
                        Err(e) => {
                            self.last_error = e.clone();
                            self.shared.log("ERROR", format!("TPROXY rebuild failed: {}", e));
                        }
                    }
                } else if !tproxy::check_ip_rule() || !tproxy::check_ip_route() {
                    if let Err(e) = tproxy::ensure_ip_rule() {
                        self.shared.log("WARN", e);
                    } else {
                        self.shared.log("INFO", "Restored ip rule/route table 2024");
                    }
                }
            }
        } else if was_running || self.tproxy_active {
            self.mihomo.stop();
            tproxy::teardown_tproxy(true);
            self.tproxy_active = false;
            self.last_error.clear();
            self.shared.log(
                "INFO",
                format!(
                    "VPN STOPPED (reason={}, net={:?}, ssid={}, bssid={})",
                    reason, self.net.kind, self.net.ssid, self.net.bssid
                ),
            );
        }

        let now_running = self.mihomo.is_running();
        self.sync_and_notify(now_running != was_running)
    }

    fn handle_network_event(&mut self, ev: NetEvent) {
        match ev {
            NetEvent::RuleAdded => {
                // If cellular validation finished slightly after mihomo started, flush stale sockets
                if self.mihomo.is_running()
                    && self.net.kind == state::NetKind::Cellular
                    && tproxy::has_cellular_default_rule()
                {
                    mihomo::flush_connections();
                }
            }
            NetEvent::RuleDeleted => {
                if self.mihomo.is_running() && self.tproxy_active {
                    if !tproxy::check_ip_rule() || !tproxy::check_ip_route() {
                        if tproxy::ensure_ip_rule().is_ok() {
                            self.shared
                                .log("INFO", "Netlink: Android netd cleared rule 2024 -> restored");
                            self.sync_and_notify(false);
                        }
                    }
                }
            }
            NetEvent::NetworkChanged => {
                let prev = self.net.clone();
                let prev_id = prev.network_identity();
                let mut next = probe_network();

                // Grace re-probe on brief cellular handoff/Wi-Fi transition before declaring None
                if next.kind == state::NetKind::None && prev.kind != state::NetKind::None {
                    thread::sleep(Duration::from_millis(900));
                    next = probe_network();
                }

                let next_id = next.network_identity();

                if prev == next {
                    if self.mihomo.is_running()
                        && (!tproxy::check_ip_rule() || !tproxy::check_ip_route())
                    {
                        let _ = tproxy::ensure_ip_rule();
                    }
                    return;
                }

                self.net = next;
                self.shared.log(
                    "INFO",
                    format!(
                        "Network changed: {:?} ssid='{}' bssid='{}' ip='{}'",
                        self.net.kind, self.net.ssid, self.net.bssid, self.net.ip
                    ),
                );

                // Reset manual override automatically when genuinely switching networks
                if prev_id != next_id && self.mode != OverrideMode::Auto {
                    self.shared.log(
                        "INFO",
                        format!("Network switched ({} -> {}): reset override to Auto", prev_id, next_id),
                    );
                    self.mode = OverrideMode::Auto;
                }

                // Update dynamic local IPs and flush stale sockets if running
                if self.mihomo.is_running() {
                    if prev.local_ips != self.net.local_ips {
                        tproxy::update_local_ips(&self.net.local_ips);
                    }
                    mihomo::flush_connections();
                }

                self.reconcile(false);
            }
        }
    }

    fn handle_set_running(&mut self, want_on: bool) -> StatusSnapshot {
        // Refresh network before applying override so policy check is accurate
        self.net = probe_network();
        let (policy_on, _) = state::evaluate_policy(&self.cfg, &self.net);
        self.mode = if want_on == policy_on {
            OverrideMode::Auto
        } else if want_on {
            OverrideMode::ForceOn
        } else {
            OverrideMode::ForceOff
        };
        self.crash_backoff_until = Instant::now() - Duration::from_secs(1);
        self.shared.log(
            "INFO",
            format!("Manual control: want_on={} -> mode={:?}", want_on, self.mode),
        );
        self.reconcile(false)
    }

    fn handle_toggle(&mut self) -> StatusSnapshot {
        let currently_on = self.mihomo.is_running();
        self.handle_set_running(!currently_on)
    }

    fn handle_reset_auto(&mut self) -> StatusSnapshot {
        self.mode = OverrideMode::Auto;
        self.net = probe_network();
        self.shared.log("INFO", "Override cleared -> Auto mode");
        self.reconcile(false)
    }

    fn handle_update_config(&mut self, mut new_cfg: AltinConfig) -> Result<StatusSnapshot, String> {
        new_cfg.normalize();

        let filter_changed = new_cfg.auto_cellular != self.cfg.auto_cellular
            || new_cfg.auto_wifi != self.cfg.auto_wifi
            || new_cfg.mac_filter_enabled != self.cfg.mac_filter_enabled
            || new_cfg.ssid_filter_enabled != self.cfg.ssid_filter_enabled
            || new_cfg.bypass_macs != self.cfg.bypass_macs
            || new_cfg.bypass_ssids != self.cfg.bypass_ssids;

        let tproxy_changed = new_cfg.excluded_apps != self.cfg.excluded_apps
            || new_cfg.disable_ipv6 != self.cfg.disable_ipv6;

        let mihomo_changed = new_cfg.subscriptions != self.cfg.subscriptions
            || new_cfg.ru_bypass != self.cfg.ru_bypass
            || new_cfg.custom_rules != self.cfg.custom_rules
            || new_cfg.custom_yaml != self.cfg.custom_yaml;

        // Validate generated mihomo yaml BEFORE committing if mihomo config changed
        if mihomo_changed {
            let old_cfg = self.cfg.clone();
            new_cfg.write_mihomo_yaml()?;
            if let Err(e) = MihomoProcess::validate_config() {
                let _ = old_cfg.write_mihomo_yaml();
                return Err(format!("Invalid mihomo config: {}", e));
            }
        }

        new_cfg.save()?;
        self.cfg = new_cfg;

        if filter_changed {
            // User explicitly changed network/MAC/SSID filter -> drop manual override & apply seamlessly!
            self.mode = OverrideMode::Auto;
            self.net = probe_network();
            self.shared
                .log("INFO", "Network filter updated -> mode=Auto, reconciling immediately");
        }

        if mihomo_changed && self.mihomo.is_running() {
            if let Err(e) = mihomo::reload_config() {
                self.shared.log("WARN", format!("Hot reload failed, restarting core: {}", e));
                self.mihomo.stop();
            } else {
                self.shared.log("INFO", "Mihomo hot-reloaded with updated subscriptions/rules");
                self.last_node_check = Instant::now() - Duration::from_secs(60);
            }
        }

        let snap = self.reconcile(tproxy_changed);
        Ok(snap)
    }

    fn handle_restart_core(&mut self) -> Result<StatusSnapshot, String> {
        self.shared.log("INFO", "Restarting mihomo core by user request");
        self.cfg.write_mihomo_yaml()?;
        self.mihomo.stop();
        self.crash_backoff_until = Instant::now() - Duration::from_secs(1);
        let snap = self.reconcile(true);
        Ok(snap)
    }

    fn handle_watchdog(&mut self) {
        let (desired, _) = compute_desired(&self.cfg, &self.net, self.mode);
        let running = self.mihomo.is_running();
        if desired && !running {
            self.shared.log("WARN", "Watchdog: mihomo not running while desired=ON -> recovering");
            self.reconcile(false);
        } else if running {
            if !tproxy::check_ip_rule() || !tproxy::check_ip_route() {
                if tproxy::ensure_ip_rule().is_ok() {
                    self.shared.log("INFO", "Watchdog: restored ip rule 2024");
                }
            }
            if !tproxy::check_tproxy_rules() {
                self.shared.log("WARN", "Watchdog: TPROXY chains missing -> rebuilding");
                let _ = tproxy::apply_tproxy(&self.cfg, &self.net);
            }
            // Refresh uptime / node / rss in shared snapshot periodically
            self.sync_and_notify(false);
        }
    }

    fn shutdown(&mut self) {
        self.shared.log("INFO", "Daemon shutting down cleanly");
        self.mihomo.stop();
        tproxy::teardown_tproxy(true);
        self.tproxy_active = false;
        self.sync_and_notify(true);
    }
}

fn notify_android_tile(running: bool, reason: &str, silent: bool) {
    let reason = reason.to_string();
    thread::spawn(move || {
        let _ = Command::new("/system/bin/am")
            .args([
                "broadcast",
                "--user",
                "0",
                "-f",
                "0x01000000",
                "-a",
                "dev.local.altinvpn.STATE_CHANGED",
                "-p",
                "dev.local.altinvpn",
                "--ez",
                "running",
                if running { "true" } else { "false" },
                "--es",
                "reason",
                &reason,
                "--ez",
                "silent",
                if silent { "true" } else { "false" },
            ])
            .output();
    });
}

fn main() {
    unsafe {
        libc::signal(libc::SIGTERM, handle_signal as *const () as libc::sighandler_t);
        libc::signal(libc::SIGINT, handle_signal as *const () as libc::sighandler_t);
        libc::signal(libc::SIGPIPE, libc::SIG_IGN);
    }

    let cfg = AltinConfig::load_or_default();
    let _ = cfg.write_mihomo_yaml();

    let init_snap = StatusSnapshot {
        running: false,
        desired: false,
        mode: OverrideMode::Auto,
        reason: "starting".to_string(),
        uptime_sec: 0,
        network: NetSnapshot::default(),
        mihomo_pid: None,
        mihomo_rss_kb: 0,
        daemon_rss_kb: read_rss_kb(std::process::id()),
        ip_rule_ok: false,
        tproxy_ok: false,
        active_node: String::new(),
        mihomo_version: String::new(),
        last_error: String::new(),
        config: cfg.clone(),
        seq: 1,
    };

    let shared = Arc::new(SharedState {
        status: Mutex::new(init_snap),
        logs: Mutex::new(LogRing::new(300)),
        sse_cond: (Mutex::new(1), Condvar::new()),
    });

    shared.log("INFO", "Altin VPN daemon v1.0.0 starting...");

    let (cmd_tx, cmd_rx): (Sender<Cmd>, Receiver<Cmd>) = mpsc::channel();

    // 1. Netlink listener thread -> forwards instant kernel network events into command queue
    let (nl_tx, nl_rx) = mpsc::channel::<NetEvent>();
    spawn_netlink_listener(nl_tx);
    {
        let tx = cmd_tx.clone();
        thread::spawn(move || {
            for ev in nl_rx {
                if tx.send(Cmd::Net(ev)).is_err() {
                    break;
                }
            }
        });
    }

    // 2. Low-overhead watchdog + signal watcher (ticks every 5s, 0% CPU)
    {
        let tx = cmd_tx.clone();
        thread::spawn(move || {
            let mut ticks = 0u32;
            loop {
                thread::sleep(Duration::from_millis(500));
                if !RUNNING_DAEMON.load(Ordering::SeqCst) {
                    let _ = tx.send(Cmd::Shutdown);
                    break;
                }
                ticks += 1;
                if ticks >= 10 {
                    ticks = 0;
                    if tx.send(Cmd::WatchdogTick).is_err() {
                        break;
                    }
                }
            }
        });
    }

    // 3. HTTP + SSE API & WebUI server on 127.0.0.1:9099
    http_api::spawn_http_server(DAEMON_HTTP_PORT, Arc::clone(&shared), cmd_tx.clone());

    // 4. Main single-threaded serialized state machine engine (ZERO race conditions)
    let mut engine = Engine::new(cfg, Arc::clone(&shared));
    engine.shared.log(
        "INFO",
        format!(
            "Initial network: {:?} ssid='{}' bssid='{}' ip='{}'",
            engine.net.kind, engine.net.ssid, engine.net.bssid, engine.net.ip
        ),
    );
    let boot_snap = engine.reconcile(false);
    if !boot_snap.running {
        notify_android_tile(false, &boot_snap.reason, true);
    }

    while let Ok(cmd) = cmd_rx.recv() {
        match cmd {
            Cmd::Net(ev) => engine.handle_network_event(ev),
            Cmd::Toggle(reply) => {
                let snap = engine.handle_toggle();
                let _ = reply.send(snap);
            }
            Cmd::SetRunning(want, reply) => {
                let snap = engine.handle_set_running(want);
                let _ = reply.send(snap);
            }
            Cmd::ResetAuto(reply) => {
                let snap = engine.handle_reset_auto();
                let _ = reply.send(snap);
            }
            Cmd::UpdateConfig(new_cfg, reply) => {
                let res = engine.handle_update_config(new_cfg);
                let _ = reply.send(res);
            }
            Cmd::RestartCore(reply) => {
                let res = engine.handle_restart_core();
                let _ = reply.send(res);
            }
            Cmd::FlushConnections(reply) => {
                mihomo::flush_connections();
                engine.shared.log("INFO", "Flushed all active mihomo connections");
                let _ = reply.send(());
            }
            Cmd::WatchdogTick => engine.handle_watchdog(),
            Cmd::Shutdown => {
                engine.shutdown();
                break;
            }
        }
    }
}
