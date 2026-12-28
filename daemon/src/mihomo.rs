use crate::config::{MIHOMO_API_PORT, MIHOMO_BIN, MIHOMO_CONFIG_PATH, MIHOMO_DIR, MIHOMO_GID, MIHOMO_LOG_PATH};
use std::fs::{self, OpenOptions};
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpStream};
use std::os::unix::process::CommandExt;
use std::process::{Child, Command, Stdio};
use std::sync::OnceLock;
use std::thread;
use std::time::{Duration, Instant};

/// Per-boot controller secret. It lives only in our memory and mihomo's environment.
fn controller_secret() -> Result<&'static str, String> {
    static SECRET: OnceLock<String> = OnceLock::new();
    if let Some(secret) = SECRET.get() {
        return Ok(secret);
    }
    let mut bytes = [0u8; 32];
    fs::File::open("/dev/urandom")
        .and_then(|mut f| f.read_exact(&mut bytes))
        .map_err(|e| format!("read /dev/urandom: {}", e))?;
    let secret = bytes.iter().map(|b| format!("{:02x}", b)).collect();
    Ok(SECRET.get_or_init(|| secret))
}

pub struct MihomoProcess {
    child: Option<Child>,
    started_at: Option<Instant>,
}

impl MihomoProcess {
    pub fn new() -> Self {
        Self {
            child: None,
            started_at: None,
        }
    }

    pub fn pid(&mut self) -> Option<u32> {
        if let Some(ref mut c) = self.child {
            match c.try_wait() {
                Ok(Some(_)) => {
                    self.child = None;
                    self.started_at = None;
                    None
                }
                Ok(None) => Some(c.id()),
                Err(_) => None,
            }
        } else {
            None
        }
    }

    pub fn is_running(&mut self) -> bool {
        self.pid().is_some()
    }

    pub fn uptime_sec(&mut self) -> u64 {
        if self.is_running() {
            self.started_at.map(|t| t.elapsed().as_secs()).unwrap_or(0)
        } else {
            0
        }
    }

    /// Validates mihomo config.yaml before start/reload.
    pub fn validate_config() -> Result<(), String> {
        let out = Command::new(MIHOMO_BIN)
            .args(["-t", "-d", MIHOMO_DIR, "-f", MIHOMO_CONFIG_PATH])
            .output()
            .map_err(|e| format!("Failed to run mihomo -t: {}", e))?;
        if out.status.success() {
            Ok(())
        } else {
            let err = String::from_utf8_lossy(&out.stdout).to_string()
                + &String::from_utf8_lossy(&out.stderr);
            Err(err.trim().to_string())
        }
    }

    /// Starts mihomo as a direct child process with gid=3005 (net_admin) so TPROXY never loops.
    pub fn start(&mut self) -> Result<u32, String> {
        if let Some(pid) = self.pid() {
            return Ok(pid);
        }

        // Kill any orphaned mihomo from a previous crashed daemon
        kill_orphaned_mihomo();

        Self::validate_config()?;

        // Rotate previous mihomo.log -> mihomo.prev.log so diagnostics survive switches
        let _ = fs::create_dir_all(MIHOMO_DIR);
        let prev_log = format!("{}/mihomo.prev.log", MIHOMO_DIR);
        let _ = fs::rename(MIHOMO_LOG_PATH, &prev_log);
        let log_file = OpenOptions::new()
            .create(true)
            .write(true)
            .truncate(true)
            .open(MIHOMO_LOG_PATH)
            .map_err(|e| format!("open mihomo.log: {}", e))?;
        let log_err = log_file
            .try_clone()
            .map_err(|e| format!("clone mihomo.log: {}", e))?;

        let mut cmd = Command::new(MIHOMO_BIN);
        // These override config.yaml, so a hand-written config cannot reopen the controller.
        cmd.args(["-d", MIHOMO_DIR, "-f", MIHOMO_CONFIG_PATH])
            .env("CLASH_OVERRIDE_SECRET", controller_secret()?)
            .env(
                "CLASH_OVERRIDE_EXTERNAL_CONTROLLER",
                format!("127.0.0.1:{}", MIHOMO_API_PORT),
            )
            .stdin(Stdio::null())
            .stdout(Stdio::from(log_file))
            .stderr(Stdio::from(log_err));

        unsafe {
            cmd.pre_exec(|| {
                // Raise NOFILE limit for high connection count
                let rl = libc::rlimit {
                    rlim_cur: 65535,
                    rlim_max: 65535,
                };
                libc::setrlimit(libc::RLIMIT_NOFILE, &rl);

                // Clear supplementary groups and set gid = 3005 (net_admin)
                libc::setgroups(0, std::ptr::null());
                if libc::setgid(MIHOMO_GID) != 0 {
                    return Err(std::io::Error::last_os_error());
                }
                Ok(())
            });
        }

        let child = cmd
            .spawn()
            .map_err(|e| format!("Failed to spawn mihomo: {}", e))?;
        let pid = child.id();
        self.child = Some(child);
        self.started_at = Some(Instant::now());

        // Wait for controller API socket 127.0.0.1:9090 to be ready (usually ~100ms)
        let deadline = Instant::now() + Duration::from_secs(4);
        let addr: SocketAddr = format!("127.0.0.1:{}", MIHOMO_API_PORT).parse().unwrap();
        while Instant::now() < deadline {
            if !self.is_running() {
                let tail = read_mihomo_log_tail(20);
                return Err(format!("mihomo exited immediately: {}", tail));
            }
            if TcpStream::connect_timeout(&addr, Duration::from_millis(50)).is_ok() {
                return Ok(pid);
            }
            thread::sleep(Duration::from_millis(25));
        }

        self.stop();
        Err("Timed out waiting for mihomo controller on 127.0.0.1:9090".to_string())
    }

    pub fn stop(&mut self) {
        if let Some(mut child) = self.child.take() {
            let pid = child.id() as libc::pid_t;
            unsafe {
                libc::kill(pid, libc::SIGTERM);
            }
            let deadline = Instant::now() + Duration::from_millis(1500);
            loop {
                match child.try_wait() {
                    Ok(Some(_)) => break,
                    Ok(None) => {
                        if Instant::now() >= deadline {
                            unsafe {
                                libc::kill(pid, libc::SIGKILL);
                            }
                            let _ = child.wait();
                            break;
                        }
                        thread::sleep(Duration::from_millis(25));
                    }
                    Err(_) => break,
                }
            }
        }
        self.started_at = None;
    }
}

fn kill_orphaned_mihomo() {
    let Ok(entries) = fs::read_dir("/proc") else {
        return;
    };
    let my_pid = std::process::id();
    for entry in entries.flatten() {
        let name = entry.file_name();
        let Some(pid_str) = name.to_str() else { continue };
        let Ok(pid) = pid_str.parse::<u32>() else { continue };
        if pid == my_pid {
            continue;
        }
        let cmdline_path = format!("/proc/{}/cmdline", pid);
        if let Ok(bytes) = fs::read(&cmdline_path) {
            let cmd = String::from_utf8_lossy(&bytes);
            if cmd.contains(MIHOMO_BIN) {
                unsafe {
                    libc::kill(pid as libc::pid_t, libc::SIGTERM);
                }
            }
        }
    }
}

pub fn read_mihomo_log_tail(max_lines: usize) -> String {
    let Ok(text) = fs::read_to_string(MIHOMO_LOG_PATH) else {
        return String::new();
    };
    let lines: Vec<&str> = text.lines().collect();
    let start = lines.len().saturating_sub(max_lines);
    lines[start..].join("\n")
}

/// Pure-Rust HTTP/1.1 request helper to mihomo controller (127.0.0.1:9090).
pub fn api_request(
    method: &str,
    path_and_query: &str,
    body: Option<&[u8]>,
    timeout_ms: u64,
) -> Result<(u16, String, Vec<u8>), String> {
    let addr: SocketAddr = format!("127.0.0.1:{}", MIHOMO_API_PORT).parse().unwrap();
    let mut stream = TcpStream::connect_timeout(&addr, Duration::from_millis(timeout_ms.min(1000)))
        .map_err(|e| format!("mihomo API unreachable: {}", e))?;
    let _ = stream.set_read_timeout(Some(Duration::from_millis(timeout_ms)));
    let _ = stream.set_write_timeout(Some(Duration::from_millis(2000)));

    let body_bytes = body.unwrap_or(&[]);
    let mut req = format!(
        "{} {} HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nAuthorization: Bearer {}\r\nConnection: close\r\n",
        method,
        path_and_query,
        MIHOMO_API_PORT,
        controller_secret()?
    );
    if !body_bytes.is_empty() {
        req.push_str(&format!(
            "Content-Type: application/json\r\nContent-Length: {}\r\n",
            body_bytes.len()
        ));
    }
    req.push_str("\r\n");

    stream
        .write_all(req.as_bytes())
        .map_err(|e| format!("write req: {}", e))?;
    if !body_bytes.is_empty() {
        stream
            .write_all(body_bytes)
            .map_err(|e| format!("write body: {}", e))?;
    }

    let mut resp = Vec::with_capacity(4096);
    let _ = stream.read_to_end(&mut resp);

    let Some(hdr_end) = find_subslice(&resp, b"\r\n\r\n") else {
        return Err("Invalid HTTP response from mihomo".to_string());
    };
    let header_str = String::from_utf8_lossy(&resp[..hdr_end]);
    let mut lines = header_str.lines();
    let status_line = lines.next().unwrap_or("");
    let status: u16 = status_line
        .split_whitespace()
        .nth(1)
        .and_then(|s| s.parse().ok())
        .unwrap_or(502);

    let mut content_type = "application/json".to_string();
    let mut is_chunked = false;
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            let kl = k.trim().to_ascii_lowercase();
            let vl = v.trim();
            if kl == "content-type" {
                content_type = vl.to_string();
            } else if kl == "transfer-encoding" && vl.to_ascii_lowercase().contains("chunked") {
                is_chunked = true;
            }
        }
    }

    let raw_body = &resp[hdr_end + 4..];
    let decoded = if is_chunked {
        decode_chunked(raw_body)
    } else {
        raw_body.to_vec()
    };

    Ok((status, content_type, decoded))
}

pub fn flush_connections() {
    let _ = api_request("DELETE", "/connections", None, 1000);
}

pub fn reload_config() -> Result<(), String> {
    let payload = format!(r#"{{"path":"{}"}}"#, MIHOMO_CONFIG_PATH);
    let (status, _, body) = api_request(
        "PUT",
        "/configs?force=true",
        Some(payload.as_bytes()),
        5000,
    )?;
    if status >= 200 && status < 300 {
        Ok(())
    } else {
        Err(format!(
            "mihomo reload HTTP {}: {}",
            status,
            String::from_utf8_lossy(&body)
        ))
    }
}

pub fn get_active_node_and_version() -> (String, String) {
    let version = api_request("GET", "/version", None, 400)
        .ok()
        .and_then(|(_, _, b)| serde_json::from_slice::<serde_json::Value>(&b).ok())
        .and_then(|v| v.get("version").and_then(|s| s.as_str()).map(String::from))
        .unwrap_or_default();

    let node = api_request("GET", "/proxies/Total%20Mode", None, 400)
        .ok()
        .and_then(|(_, _, b)| serde_json::from_slice::<serde_json::Value>(&b).ok())
        .and_then(|v| v.get("now").and_then(|s| s.as_str()).map(String::from))
        .map(|now| {
            if now == "Auto" {
                if let Some(sub) = api_request("GET", "/proxies/Auto", None, 400)
                    .ok()
                    .and_then(|(_, _, b)| serde_json::from_slice::<serde_json::Value>(&b).ok())
                    .and_then(|v| v.get("now").and_then(|s| s.as_str()).map(String::from))
                {
                    return format!("Auto · {}", sub);
                }
            }
            now
        })
        .unwrap_or_default();

    (node, version)
}

/// Reads ONE live traffic tick (`{"up":..,"down":..}`) from mihomo `/traffic` stream.
pub fn read_traffic_sample() -> Option<(u64, u64)> {
    let addr: SocketAddr = format!("127.0.0.1:{}", MIHOMO_API_PORT).parse().unwrap();
    let mut stream = TcpStream::connect_timeout(&addr, Duration::from_millis(250)).ok()?;
    let _ = stream.set_read_timeout(Some(Duration::from_millis(1400)));
    let req = format!(
        "GET /traffic HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nAuthorization: Bearer {}\r\nConnection: close\r\n\r\n",
        MIHOMO_API_PORT,
        controller_secret().ok()?
    );
    stream.write_all(req.as_bytes()).ok()?;

    let mut buf = [0u8; 2048];
    let mut acc = Vec::new();
    for _ in 0..4 {
        let n = stream.read(&mut buf).ok()?;
        if n == 0 {
            break;
        }
        acc.extend_from_slice(&buf[..n]);
        if let Some(hdr_end) = find_subslice(&acc, b"\r\n\r\n") {
            let body = String::from_utf8_lossy(&acc[hdr_end + 4..]);
            for line in body.lines() {
                let t = line.trim();
                if t.starts_with('{') && t.ends_with('}') {
                    if let Ok(v) = serde_json::from_str::<serde_json::Value>(t) {
                        let up = v.get("up").and_then(|x| x.as_u64()).unwrap_or(0);
                        let down = v.get("down").and_then(|x| x.as_u64()).unwrap_or(0);
                        return Some((up, down));
                    }
                }
            }
        }
    }
    None
}

fn find_subslice(haystack: &[u8], needle: &[u8]) -> Option<usize> {
    haystack.windows(needle.len()).position(|w| w == needle)
}

fn decode_chunked(data: &[u8]) -> Vec<u8> {
    let mut out = Vec::new();
    let mut i = 0;
    while i < data.len() {
        let Some(crlf) = find_subslice(&data[i..], b"\r\n") else {
            break;
        };
        let size_str = String::from_utf8_lossy(&data[i..i + crlf]);
        let size_hex = size_str.split(';').next().unwrap_or("").trim();
        let Ok(chunk_size) = usize::from_str_radix(size_hex, 16) else {
            break;
        };
        i += crlf + 2;
        if chunk_size == 0 {
            break;
        }
        let end = (i + chunk_size).min(data.len());
        out.extend_from_slice(&data[i..end]);
        i = end;
        if i + 2 <= data.len() && &data[i..i + 2] == b"\r\n" {
            i += 2;
        }
    }
    out
}
