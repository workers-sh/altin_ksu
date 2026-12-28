use crate::config::{AltinConfig, MIHOMO_DIR, RU_DIRECT_DOMAINS};
use crate::{auth, mihomo, tproxy, Cmd, SharedState};
use serde_json::{json, Value};
use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::Path;
use std::sync::mpsc::{self, Sender};
use std::sync::Arc;
use std::thread;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

pub fn spawn_http_server(port: u16, shared: Arc<SharedState>, cmd_tx: Sender<Cmd>) {
    thread::spawn(move || {
        let addr = format!("127.0.0.1:{}", port);
        let listener = match TcpListener::bind(&addr) {
            Ok(l) => l,
            Err(e) => {
                shared.log("ERROR", format!("HTTP server bind {} failed: {}", addr, e));
                return;
            }
        };
        shared.log("INFO", format!("HTTP/SSE API listening on http://{}", addr));

        for stream in listener.incoming().flatten() {
            let shared = Arc::clone(&shared);
            let cmd_tx = cmd_tx.clone();
            thread::spawn(move || {
                handle_client(stream, port, shared, cmd_tx);
            });
        }
    });
}

fn handle_client(mut stream: TcpStream, port: u16, shared: Arc<SharedState>, cmd_tx: Sender<Cmd>) {
    let _ = stream.set_read_timeout(Some(Duration::from_secs(10)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(15)));

    let trusted = stream
        .peer_addr()
        .is_ok_and(|peer| auth::is_trusted_client(peer, port));
    if !trusted {
        write_json(&mut stream, 403, &json!({ "error": "forbidden" }));
        return;
    }

    let mut reader = BufReader::new(match stream.try_clone() {
        Ok(s) => s,
        Err(_) => return,
    });

    let mut req_line = String::new();
    if reader.read_line(&mut req_line).unwrap_or(0) == 0 {
        return;
    }
    let parts: Vec<&str> = req_line.trim().split_whitespace().collect();
    if parts.len() < 2 {
        return;
    }
    let method = parts[0];
    let full_path = parts[1];

    let mut content_length: usize = 0;
    loop {
        let mut line = String::new();
        if reader.read_line(&mut line).unwrap_or(0) == 0 {
            break;
        }
        let trimmed = line.trim();
        if trimmed.is_empty() {
            break;
        }
        if let Some((k, v)) = trimmed.split_once(':') {
            if k.eq_ignore_ascii_case("content-length") {
                content_length = v.trim().parse().unwrap_or(0).min(2 * 1024 * 1024);
            }
        }
    }

    let mut body = vec![0u8; content_length];
    if content_length > 0 && reader.read_exact(&mut body).is_err() {
        return;
    }

    let (path, _query) = full_path.split_once('?').unwrap_or((full_path, ""));

    match (method, path) {
        ("GET", "/api/status") => {
            let snap = shared.snapshot();
            write_json(&mut stream, 200, &snap);
        }
        ("GET", "/api/events") => {
            handle_sse(&mut stream, &shared);
        }
        ("GET", "/api/traffic") => {
            let running = shared.snapshot().running;
            let (up, down) = if running {
                mihomo::read_traffic_sample().unwrap_or((0, 0))
            } else {
                (0, 0)
            };
            write_json(&mut stream, 200, &json!({ "up": up, "down": down }));
        }
        ("POST", "/api/toggle") => {
            let (tx, rx) = mpsc::channel();
            if cmd_tx.send(Cmd::Toggle(tx)).is_ok() {
                if let Ok(snap) = rx.recv_timeout(Duration::from_secs(10)) {
                    write_json(&mut stream, 200, &snap);
                    return;
                }
            }
            write_json(&mut stream, 500, &json!({ "error": "toggle timeout" }));
        }
        ("POST", "/api/start") => {
            let (tx, rx) = mpsc::channel();
            if cmd_tx.send(Cmd::SetRunning(true, tx)).is_ok() {
                if let Ok(snap) = rx.recv_timeout(Duration::from_secs(10)) {
                    write_json(&mut stream, 200, &snap);
                    return;
                }
            }
            write_json(&mut stream, 500, &json!({ "error": "start timeout" }));
        }
        ("POST", "/api/stop") => {
            let (tx, rx) = mpsc::channel();
            if cmd_tx.send(Cmd::SetRunning(false, tx)).is_ok() {
                if let Ok(snap) = rx.recv_timeout(Duration::from_secs(10)) {
                    write_json(&mut stream, 200, &snap);
                    return;
                }
            }
            write_json(&mut stream, 500, &json!({ "error": "stop timeout" }));
        }
        ("POST", "/api/auto") => {
            let (tx, rx) = mpsc::channel();
            if cmd_tx.send(Cmd::ResetAuto(tx)).is_ok() {
                if let Ok(snap) = rx.recv_timeout(Duration::from_secs(10)) {
                    write_json(&mut stream, 200, &snap);
                    return;
                }
            }
            write_json(&mut stream, 500, &json!({ "error": "reset auto timeout" }));
        }
        ("PUT", "/api/config") | ("POST", "/api/config") => {
            let parsed = serde_json::from_slice::<AltinConfig>(&body);
            match parsed {
                Ok(cfg) => {
                    let (tx, rx) = mpsc::channel();
                    if cmd_tx.send(Cmd::UpdateConfig(cfg, tx)).is_ok() {
                        match rx.recv_timeout(Duration::from_secs(12)) {
                            Ok(Ok(snap)) => write_json(&mut stream, 200, &snap),
                            Ok(Err(e)) => write_json(&mut stream, 400, &json!({ "error": e })),
                            Err(_) => write_json(&mut stream, 500, &json!({ "error": "config update timeout" })),
                        }
                    } else {
                        write_json(&mut stream, 500, &json!({ "error": "engine stopped" }));
                    }
                }
                Err(e) => {
                    write_json(
                        &mut stream,
                        400,
                        &json!({ "error": format!("Invalid JSON: {}", e) }),
                    );
                }
            }
        }
        ("POST", "/api/restart") => {
            let (tx, rx) = mpsc::channel();
            if cmd_tx.send(Cmd::RestartCore(tx)).is_ok() {
                match rx.recv_timeout(Duration::from_secs(12)) {
                    Ok(Ok(snap)) => write_json(&mut stream, 200, &snap),
                    Ok(Err(e)) => write_json(&mut stream, 500, &json!({ "error": e })),
                    Err(_) => write_json(&mut stream, 500, &json!({ "error": "restart timeout" })),
                }
            } else {
                write_json(&mut stream, 500, &json!({ "error": "engine stopped" }));
            }
        }
        ("POST", "/api/flush") => {
            let (tx, rx) = mpsc::channel();
            let _ = cmd_tx.send(Cmd::FlushConnections(tx));
            let _ = rx.recv_timeout(Duration::from_secs(3));
            write_json(&mut stream, 200, &json!({ "ok": true }));
        }
        ("GET", "/api/logs") => {
            let daemon = shared.logs.lock().unwrap().entries();
            let mihomo_tail = mihomo::read_mihomo_log_tail(120);
            write_json(
                &mut stream,
                200,
                &json!({ "daemon": daemon, "mihomo": mihomo_tail }),
            );
        }
        ("GET", "/api/apps") => {
            let apps = tproxy::list_user_packages();
            write_json(&mut stream, 200, &apps);
        }
        ("GET", "/api/config/yaml") => {
            let cfg = shared.snapshot().config;
            let custom_mode = cfg
                .custom_yaml
                .as_ref()
                .map(|s| !s.trim().is_empty())
                .unwrap_or(false);
            write_json(
                &mut stream,
                200,
                &json!({
                    "custom_mode": custom_mode,
                    "effective_yaml": cfg.render_mihomo_yaml(),
                    "generated_yaml": cfg.render_generated_yaml(),
                    "ru_bypass": cfg.ru_bypass,
                    "ru_domains": RU_DIRECT_DOMAINS,
                    "custom_rules": cfg.custom_rules,
                }),
            );
        }
        ("POST", "/api/config/yaml") | ("PUT", "/api/config/yaml") => {
            let parsed = serde_json::from_slice::<Value>(&body);
            match parsed {
                Ok(v) => {
                    let mut cfg = shared.snapshot().config;
                    if v.get("reset").and_then(|x| x.as_bool()).unwrap_or(false) {
                        cfg.custom_yaml = None;
                    } else if let Some(y) = v.get("yaml").and_then(|x| x.as_str()) {
                        cfg.custom_yaml = if y.trim().is_empty() {
                            None
                        } else {
                            Some(y.to_string())
                        };
                    } else {
                        write_json(&mut stream, 400, &json!({ "error": "Missing yaml or reset field" }));
                        return;
                    }
                    let (tx, rx) = mpsc::channel();
                    if cmd_tx.send(Cmd::UpdateConfig(cfg, tx)).is_ok() {
                        match rx.recv_timeout(Duration::from_secs(12)) {
                            Ok(Ok(snap)) => write_json(&mut stream, 200, &snap),
                            Ok(Err(e)) => write_json(&mut stream, 400, &json!({ "error": e })),
                            Err(_) => write_json(&mut stream, 500, &json!({ "error": "yaml update timeout" })),
                        }
                    } else {
                        write_json(&mut stream, 500, &json!({ "error": "engine stopped" }));
                    }
                }
                Err(e) => {
                    write_json(&mut stream, 400, &json!({ "error": format!("Invalid JSON: {}", e) }));
                }
            }
        }
        ("GET", "/api/connections") => {
            let snap = shared.snapshot();
            if !snap.running {
                write_json(
                    &mut stream,
                    200,
                    &json!({
                        "running": false,
                        "downloadTotal": 0,
                        "uploadTotal": 0,
                        "connections": []
                    }),
                );
                return;
            }
            match mihomo::api_request("GET", "/connections", None, 3_000) {
                Ok((200, _, resp_body)) => {
                    let uid_map = tproxy::read_uid_packages();
                    let sock_uids = tproxy::SocketUidTable::load();
                    let mut val: Value = serde_json::from_slice(&resp_body)
                        .unwrap_or_else(|_| json!({ "connections": [], "downloadTotal": 0, "uploadTotal": 0 }));
                    if let Some(conns) = val.get_mut("connections").and_then(|c| c.as_array_mut()) {
                        for c in conns.iter_mut() {
                            let route = classify_route(c);
                            let src_ip = c["metadata"]["sourceIP"].as_str().unwrap_or("").to_string();
                            if tproxy::is_tethered_client(&src_ip, &snap.network.local_ips) {
                                // Ports of another device say nothing about apps on this phone.
                                if let Some(obj) = c.as_object_mut() {
                                    obj.insert("altin_route".to_string(), json!(route));
                                    obj.insert("altin_device".to_string(), json!(src_ip));
                                }
                                continue;
                            }
                            let (uid_opt, pkg) = resolve_conn_app(c, &uid_map, &sock_uids);
                            if let Some(obj) = c.as_object_mut() {
                                obj.insert("altin_route".to_string(), json!(route));
                                obj.insert("altin_package".to_string(), json!(pkg));
                                if let Some(u) = uid_opt {
                                    obj.insert("altin_uid".to_string(), json!(u));
                                }
                            }
                        }
                    }
                    if let Some(obj) = val.as_object_mut() {
                        obj.insert("running".to_string(), json!(true));
                    }
                    write_json(&mut stream, 200, &val);
                }
                Ok((status, _, resp_body)) => {
                    let msg = String::from_utf8_lossy(&resp_body).to_string();
                    write_json(&mut stream, status, &json!({ "error": msg }));
                }
                Err(e) => {
                    write_json(&mut stream, 503, &json!({ "error": e }));
                }
            }
        }
        ("GET", "/api/backup") => {
            let snap = shared.snapshot();
            let now = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map(|d| d.as_secs())
                .unwrap_or(0);
            let selected_node = if snap.running {
                mihomo::api_request("GET", "/proxies/Total%20Mode", None, 2_000)
                    .ok()
                    .and_then(|(code, _, b)| {
                        if code == 200 {
                            serde_json::from_slice::<Value>(&b)
                                .ok()
                                .and_then(|v| v.get("now").and_then(|n| n.as_str()).map(String::from))
                        } else {
                            None
                        }
                    })
            } else {
                Some(snap.active_node.clone()).filter(|n| !n.is_empty())
            };
            write_json(
                &mut stream,
                200,
                &json!({
                    "format": "altin-vpn-backup",
                    "version": 1,
                    "exported_at": now,
                    "selected_node": selected_node,
                    "config": snap.config
                }),
            );
        }
        ("POST", "/api/backup/import") => {
            let parsed = serde_json::from_slice::<Value>(&body);
            match parsed {
                Ok(v) => {
                    let cfg_val = if v.get("config").is_some() {
                        v.get("config").cloned().unwrap_or(Value::Null)
                    } else {
                        v.clone()
                    };
                    let selected_node = v
                        .get("selected_node")
                        .and_then(|x| x.as_str())
                        .map(|s| s.to_string());
                    match serde_json::from_value::<AltinConfig>(cfg_val) {
                        Ok(cfg) => {
                            let (tx, rx) = mpsc::channel();
                            if cmd_tx.send(Cmd::UpdateConfig(cfg, tx)).is_ok() {
                                match rx.recv_timeout(Duration::from_secs(15)) {
                                    Ok(Ok(snap)) => {
                                        if let Some(node) = selected_node {
                                            if !node.is_empty() {
                                                if snap.running || ensure_core(&cmd_tx).is_ok() {
                                                    let payload = json!({ "name": node }).to_string();
                                                    let _ = mihomo::api_request(
                                                        "PUT",
                                                        "/proxies/Total%20Mode",
                                                        Some(payload.as_bytes()),
                                                        2_000,
                                                    );
                                                    let _ = cmd_tx.send(Cmd::NodeSelected);
                                                }
                                            }
                                        }
                                        shared.log("INFO", "Backup imported successfully");
                                        write_json(&mut stream, 200, &snap);
                                    }
                                    Ok(Err(e)) => write_json(&mut stream, 400, &json!({ "error": e })),
                                    Err(_) => write_json(&mut stream, 500, &json!({ "error": "import timeout" })),
                                }
                            } else {
                                write_json(&mut stream, 500, &json!({ "error": "engine stopped" }));
                            }
                        }
                        Err(e) => {
                            write_json(
                                &mut stream,
                                400,
                                &json!({ "error": format!("Invalid backup config: {}", e) }),
                            );
                        }
                    }
                }
                Err(e) => {
                    write_json(&mut stream, 400, &json!({ "error": format!("Invalid JSON: {}", e) }));
                }
            }
        }
        ("GET", "/api/subs/meta") => {
            let cfg = shared.snapshot().config;
            let mut items = Vec::new();
            for sub in &cfg.subscriptions {
                let fname = if sub.id == "Sub" {
                    "sub.yaml".to_string()
                } else {
                    format!("{}.yaml", sub.id)
                };
                let p = Path::new(MIHOMO_DIR).join("proxies").join(&fname);
                let (updated_at, size_bytes, proxy_count) = match fs::metadata(&p) {
                    Ok(meta) => {
                        let ts = meta
                            .modified()
                            .ok()
                            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                            .map(|d| d.as_secs())
                            .unwrap_or(0);
                        let sz = meta.len();
                        let count = fs::read_to_string(&p)
                            .map(|s| count_proxies_in_provider(&s))
                            .unwrap_or(0);
                        (ts, sz, count)
                    }
                    Err(_) => (0, 0, 0),
                };
                items.push(json!({
                    "id": sub.id,
                    "updated_at": updated_at,
                    "size_bytes": size_bytes,
                    "proxy_count": proxy_count
                }));
            }
            write_json(&mut stream, 200, &items);
        }
        _ if path.starts_with("/api/mihomo/") => {
            if !shared.snapshot().running {
                if let Err(e) = ensure_core(&cmd_tx) {
                    write_json(&mut stream, 503, &json!({ "error": e }));
                    return;
                }
            }
            let target = &full_path["/api/mihomo".len()..];
            let timeout = if target.contains("/delay")
                || target.contains("/healthcheck")
                || target.contains("/providers/")
            {
                12_000
            } else {
                3_000
            };
            let b_opt = if body.is_empty() { None } else { Some(body.as_slice()) };
            match mihomo::api_request(method, target, b_opt, timeout) {
                Ok((status, ctype, resp_body)) => {
                    write_response(&mut stream, status, &ctype, &resp_body);
                    if method == "PUT" && target.starts_with("/proxies/") && status < 300 {
                        let _ = cmd_tx.send(Cmd::NodeSelected);
                    }
                }
                Err(e) => {
                    write_json(&mut stream, 503, &json!({ "error": e }));
                }
            }
        }
        _ => {
            write_json(&mut stream, 404, &json!({ "error": "not found" }));
        }
    }
}

fn ensure_core(cmd_tx: &Sender<Cmd>) -> Result<(), String> {
    let (tx, rx) = mpsc::channel();
    cmd_tx
        .send(Cmd::EnsureCore(tx))
        .map_err(|_| "engine stopped".to_string())?;
    rx.recv_timeout(Duration::from_secs(12))
        .map_err(|_| "core start timeout".to_string())?
}

fn handle_sse(stream: &mut TcpStream, shared: &Arc<SharedState>) {
    let _ = stream.set_write_timeout(Some(Duration::from_secs(5)));
    let hdr = "HTTP/1.1 200 OK\r\n\
Content-Type: text/event-stream\r\n\
Cache-Control: no-cache\r\n\
Connection: keep-alive\r\n\r\n";
    if stream.write_all(hdr.as_bytes()).is_err() {
        return;
    }

    let mut last_seq = 0u64;
    loop {
        let snap = shared.snapshot();
        if snap.seq != last_seq {
            last_seq = snap.seq;
            if let Ok(json_str) = serde_json::to_string(&snap) {
                let frame = format!("event: status\ndata: {}\n\n", json_str);
                if stream.write_all(frame.as_bytes()).is_err() || stream.flush().is_err() {
                    break;
                }
            }
        }

        let (lock, cvar) = &shared.sse_cond;
        let guard = lock.lock().unwrap();
        if *guard != last_seq {
            continue;
        }
        let (_guard, timeout_res) = cvar
            .wait_timeout(guard, Duration::from_secs(12))
            .unwrap();
        if timeout_res.timed_out() {
            if stream.write_all(b": ping\n\n").is_err() || stream.flush().is_err() {
                break;
            }
        }
    }
}

fn classify_route(conn: &Value) -> &'static str {
    if let Some(chains) = conn.get("chains").and_then(|c| c.as_array()) {
        for ch in chains {
            if let Some(s) = ch.as_str() {
                if s.eq_ignore_ascii_case("REJECT") || s.eq_ignore_ascii_case("REJECT-DROP") {
                    return "reject";
                }
                if s.eq_ignore_ascii_case("DIRECT") {
                    return "direct";
                }
            }
        }
    }
    "vpn"
}

fn resolve_conn_app(
    conn: &Value,
    uid_map: &std::collections::HashMap<u32, String>,
    sock_uids: &tproxy::SocketUidTable,
) -> (Option<u32>, String) {
    let meta = match conn.get("metadata") {
        Some(m) => m,
        None => return (None, String::new()),
    };

    // 1. Prefer non-zero UID reported by mihomo
    let mut uid = meta
        .get("uid")
        .and_then(|v| v.as_u64())
        .map(|u| u as u32)
        .filter(|&u| u > 0);

    // 2. Fallback: look up real socket owner UID directly in /proc/net/{tcp,tcp6,udp,udp6}
    if uid.is_none() {
        let is_udp = meta
            .get("network")
            .and_then(|v| v.as_str())
            .map(|n| n.eq_ignore_ascii_case("udp"))
            .unwrap_or(false);
        let src_ip = meta.get("sourceIP").and_then(|v| v.as_str()).unwrap_or("");
        let src_port = meta
            .get("sourcePort")
            .and_then(|v| {
                v.as_u64()
                    .map(|p| p as u16)
                    .or_else(|| v.as_str().and_then(|s| s.parse::<u16>().ok()))
            })
            .unwrap_or(0);
        uid = sock_uids.lookup(is_udp, src_ip, src_port);
    }

    if let Some(u) = uid {
        if let Some(pkg) = uid_map.get(&u).or_else(|| uid_map.get(&(u % 100_000))) {
            return (Some(u), pkg.clone());
        }
    }

    let proc_path = meta
        .get("processPath")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim();
    if !proc_path.is_empty() {
        return (uid, proc_path.to_string());
    }
    let proc_name = meta
        .get("process")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim();
    if !proc_name.is_empty() {
        return (uid, proc_name.to_string());
    }
    (uid, String::new())
}

fn count_proxies_in_provider(raw: &str) -> usize {
    let yaml_cnt = raw
        .lines()
        .filter(|l| {
            let t = l.trim_start();
            t.starts_with("- {") || t.starts_with("- name:")
        })
        .count();
    if yaml_cnt > 0 {
        return yaml_cnt;
    }
    let uri_cnt = count_proxy_uris(raw);
    if uri_cnt > 0 {
        return uri_cnt;
    }
    if let Some(decoded) = decode_base64_str(raw) {
        return count_proxy_uris(&decoded);
    }
    0
}

fn count_proxy_uris(text: &str) -> usize {
    text.lines()
        .filter(|l| {
            let t = l.trim();
            t.contains("://")
                && (t.starts_with("hysteria")
                    || t.starts_with("vless://")
                    || t.starts_with("vmess://")
                    || t.starts_with("trojan://")
                    || t.starts_with("ss://")
                    || t.starts_with("ssr://")
                    || t.starts_with("tuic://")
                    || t.starts_with("wireguard://")
                    || t.starts_with("anytls://"))
        })
        .count()
}

fn decode_base64_str(input: &str) -> Option<String> {
    let clean: Vec<u8> = input
        .bytes()
        .filter(|b| !b.is_ascii_whitespace())
        .collect();
    if clean.len() < 8 {
        return None;
    }
    let mut out = Vec::with_capacity(clean.len() * 3 / 4);
    let mut buf = 0u32;
    let mut bits = 0u32;
    for b in clean {
        let val = match b {
            b'A'..=b'Z' => (b - b'A') as u32,
            b'a'..=b'z' => (b - b'a' + 26) as u32,
            b'0'..=b'9' => (b - b'0' + 52) as u32,
            b'+' | b'-' => 62,
            b'/' | b'_' => 63,
            b'=' => break,
            _ => return None,
        };
        buf = (buf << 6) | val;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push(((buf >> bits) & 0xFF) as u8);
        }
    }
    String::from_utf8(out).ok()
}

fn write_json<T: serde::Serialize>(stream: &mut TcpStream, status: u16, val: &T) {
    let body = serde_json::to_vec(val).unwrap_or_else(|_| b"{}".to_vec());
    write_response(stream, status, "application/json; charset=utf-8", &body);
}

fn write_response(stream: &mut TcpStream, status: u16, content_type: &str, body: &[u8]) {
    let reason = match status {
        200 => "OK",
        400 => "Bad Request",
        403 => "Forbidden",
        404 => "Not Found",
        500 => "Internal Server Error",
        503 => "Service Unavailable",
        _ => "OK",
    };
    let hdr = format!(
        "HTTP/1.1 {} {}\r\n\
Content-Type: {}\r\n\
Content-Length: {}\r\n\
Cache-Control: no-store\r\n\
Connection: close\r\n\r\n",
        status,
        reason,
        content_type,
        body.len()
    );
    let _ = stream.write_all(hdr.as_bytes());
    if !body.is_empty() {
        let _ = stream.write_all(body);
    }
    let _ = stream.flush();
}
