use crate::config::{AltinConfig, MIHOMO_DIR};
use crate::{mihomo, tproxy, Cmd, SharedState};
use serde_json::json;
use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::Path;
use std::sync::mpsc::{self, Sender};
use std::sync::Arc;
use std::thread;
use std::time::{Duration, UNIX_EPOCH};

const WEBUI_HTML: &str = include_str!("webui.html");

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
                handle_client(stream, shared, cmd_tx);
            });
        }
    });
}

fn handle_client(mut stream: TcpStream, shared: Arc<SharedState>, cmd_tx: Sender<Cmd>) {
    let _ = stream.set_read_timeout(Some(Duration::from_secs(10)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(15)));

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

    if method == "OPTIONS" {
        write_response(&mut stream, 204, "text/plain", b"");
        return;
    }

    let (path, _query) = full_path.split_once('?').unwrap_or((full_path, ""));

    match (method, path) {
        ("GET", "/") | ("GET", "/index.html") => {
            write_response(
                &mut stream,
                200,
                "text/html; charset=utf-8",
                WEBUI_HTML.as_bytes(),
            );
        }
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

fn handle_sse(stream: &mut TcpStream, shared: &Arc<SharedState>) {
    let _ = stream.set_write_timeout(Some(Duration::from_secs(5)));
    let hdr = "HTTP/1.1 200 OK\r\n\
Content-Type: text/event-stream\r\n\
Cache-Control: no-cache\r\n\
Connection: keep-alive\r\n\
Access-Control-Allow-Origin: *\r\n\r\n";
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
        204 => "No Content",
        400 => "Bad Request",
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
Access-Control-Allow-Origin: *\r\n\
Access-Control-Allow-Methods: GET, POST, PUT, DELETE, OPTIONS\r\n\
Access-Control-Allow-Headers: Content-Type\r\n\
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
