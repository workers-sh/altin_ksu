use serde::{Deserialize, Serialize};
use std::fs;
use std::path::Path;

pub const BASE_DIR: &str = "/data/adb/altin";
pub const CONFIG_JSON_PATH: &str = "/data/adb/altin/config.json";
pub const MIHOMO_DIR: &str = "/data/adb/altin/mihomo";
pub const MIHOMO_BIN: &str = "/data/adb/altin/bin/mihomo";
pub const MIHOMO_CONFIG_PATH: &str = "/data/adb/altin/mihomo/config.yaml";
pub const MIHOMO_LOG_PATH: &str = "/data/adb/altin/mihomo/mihomo.log";

pub const TPROXY_PORT: u16 = 1536;
pub const MIXED_PORT: u16 = 7890;
pub const DNS_PORT: u16 = 1053;
pub const MIHOMO_API_PORT: u16 = 9090;
pub const DAEMON_HTTP_PORT: u16 = 9099;
pub const MIHOMO_GID: u32 = 3005;
pub const TPROXY_MARK: u32 = 0x0100_0000;
pub const ROUTE_TABLE: u32 = 2024;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Subscription {
    pub id: String,
    pub name: String,
    pub url: String,
    #[serde(default = "default_true")]
    pub enabled: bool,
    #[serde(default = "default_sub_interval")]
    pub interval: u64,
    #[serde(default = "default_user_agent")]
    pub user_agent: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AltinConfig {
    #[serde(default = "default_true")]
    pub auto_cellular: bool,
    #[serde(default = "default_true")]
    pub auto_wifi: bool,
    #[serde(default = "default_true")]
    pub mac_filter_enabled: bool,
    #[serde(default)]
    pub ssid_filter_enabled: bool,
    #[serde(default = "default_bypass_macs")]
    pub bypass_macs: Vec<String>,
    #[serde(default = "default_bypass_ssids")]
    pub bypass_ssids: Vec<String>,
    #[serde(default = "default_true")]
    pub disable_ipv6: bool,
    #[serde(default = "default_excluded_apps")]
    pub excluded_apps: Vec<String>,
    #[serde(default = "default_subscriptions")]
    pub subscriptions: Vec<Subscription>,
}

fn default_true() -> bool {
    true
}

fn default_sub_interval() -> u64 {
    43200
}

fn default_user_agent() -> String {
    "ClashMetaForAndroid/2.11.2.Meta".to_string()
}

fn default_bypass_macs() -> Vec<String> {
    Vec::new()
}

fn default_bypass_ssids() -> Vec<String> {
    Vec::new()
}

fn default_excluded_apps() -> Vec<String> {
    vec![
        "com.android.captiveportallogin",
        "com.avito.android",
        "com.idamob.tinkoff.android",
        "com.vkontakte.android",
        "com.wildberries.ru",
        "ru.alfabank.mobile.android",
        "ru.dublgis.dgismobile",
        "ru.hh.android",
        "ru.nspk.mirpay",
        "ru.ozon.app.android",
        "ru.rostel",
        "ru.tinkoff.investing",
        "ru.vk.store",
        "ru.vtb24.mobilebanking.android",
        "ru.yandex.androidkeyboard",
        "ru.yandex.music",
        "ru.yandex.translate",
        "ru.yandex.yandexmaps",
    ]
    .into_iter()
    .map(String::from)
    .collect()
}

fn default_subscriptions() -> Vec<Subscription> {
    Vec::new()
}

impl Default for AltinConfig {
    fn default() -> Self {
        Self {
            auto_cellular: true,
            auto_wifi: true,
            mac_filter_enabled: true,
            ssid_filter_enabled: false,
            bypass_macs: default_bypass_macs(),
            bypass_ssids: default_bypass_ssids(),
            disable_ipv6: true,
            excluded_apps: default_excluded_apps(),
            subscriptions: default_subscriptions(),
        }
    }
}

impl AltinConfig {
    pub fn normalize(&mut self) {
        self.bypass_macs = self
            .bypass_macs
            .iter()
            .map(|m| m.trim().to_ascii_uppercase())
            .filter(|m| !m.is_empty())
            .collect();
        self.bypass_macs.sort();
        self.bypass_macs.dedup();

        self.bypass_ssids = self
            .bypass_ssids
            .iter()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .collect();
        self.bypass_ssids.sort();
        self.bypass_ssids.dedup();

        self.excluded_apps = self
            .excluded_apps
            .iter()
            .map(|a| a.trim().to_string())
            .filter(|a| !a.is_empty())
            .collect();
        self.excluded_apps.sort();
        self.excluded_apps.dedup();

        for (idx, sub) in self.subscriptions.iter_mut().enumerate() {
            sub.name = sub.name.trim().to_string();
            sub.url = sub.url.trim().to_string();
            if sub.id.trim().is_empty() {
                sub.id = format!("sub_{}", idx + 1);
            } else {
                // Keep provider ID YAML-safe
                let clean: String = sub
                    .id
                    .chars()
                    .map(|c| if c.is_ascii_alphanumeric() || c == '_' || c == '-' { c } else { '_' })
                    .collect();
                sub.id = if clean.is_empty() { format!("sub_{}", idx + 1) } else { clean };
            }
            if sub.interval < 300 {
                sub.interval = 300;
            }
            if sub.user_agent.trim().is_empty() {
                sub.user_agent = default_user_agent();
            }
        }
    }

    pub fn load_or_default() -> Self {
        if let Ok(raw) = fs::read_to_string(CONFIG_JSON_PATH) {
            if let Ok(mut cfg) = serde_json::from_str::<AltinConfig>(&raw) {
                cfg.normalize();
                return cfg;
            }
        }
        let mut cfg = AltinConfig::default();
        cfg.normalize();
        let _ = cfg.save();
        cfg
    }

    pub fn save(&self) -> Result<(), String> {
        let _ = fs::create_dir_all(BASE_DIR);
        let json = serde_json::to_string_pretty(self).map_err(|e| e.to_string())?;
        let tmp = format!("{}.tmp", CONFIG_JSON_PATH);
        fs::write(&tmp, json).map_err(|e| e.to_string())?;
        fs::rename(&tmp, CONFIG_JSON_PATH).map_err(|e| e.to_string())?;
        Ok(())
    }

    /// Generates clean mihomo config.yaml from AltinConfig.
    pub fn render_mihomo_yaml(&self) -> String {
        let enabled_subs: Vec<&Subscription> = self
            .subscriptions
            .iter()
            .filter(|s| s.enabled && !s.url.is_empty())
            .collect();

        let mut yaml = String::with_capacity(4096);
        yaml.push_str(&format!(
r#"mixed-port: {}
tproxy-port: {}
ipv6: false
mode: rule
allow-lan: false
unified-delay: true
tcp-concurrent: true
log-level: warning
find-process-mode: strict
external-controller: 127.0.0.1:{}
secret: ""

"#,
            MIXED_PORT, TPROXY_PORT, MIHOMO_API_PORT
        ));

        if !enabled_subs.is_empty() {
            yaml.push_str("proxy-providers:\n");
            for sub in &enabled_subs {
                let safe_url = yaml_escape(&sub.url);
                let safe_ua = yaml_escape(&sub.user_agent);
                let path = if sub.id == "Sub" {
                    "./proxies/sub.yaml".to_string()
                } else {
                    format!("./proxies/{}.yaml", sub.id)
                };
                yaml.push_str(&format!(
r#"  {}:
    type: http
    url: "{}"
    path: "{}"
    interval: {}
    health-check:
      enable: true
      url: https://www.gstatic.com/generate_204
      interval: 300
    header:
      User-Agent:
        - "{}"
"#,
                    sub.id, safe_url, path, sub.interval, safe_ua
                ));
            }
            yaml.push('\n');
        }

        yaml.push_str(
r#"profile:
  store-selected: true

sniffer:
  enable: true
  force-dns-mapping: true
  parse-pure-ip: true
  override-destination: true
  sniff:
    HTTP:
      ports: [80, 8080-8880]
    TLS:
      ports: [443, 5228, 8443]
    QUIC:
      ports: [443, 8443]

tun:
  enable: false

dns:
  enable: true
  ipv6: false
  listen: 0.0.0.0:1053
  enhanced-mode: redir-host
  default-nameserver:
    - 77.88.8.8
    - 77.88.8.1
  proxy-server-nameserver:
    - 77.88.8.8
    - 77.88.8.1
  direct-nameserver:
    - 77.88.8.8
    - 77.88.8.1
  nameserver-policy:
    "+.ru,+.su,+.xn--p1ai,+.vk.com,+.yandex.com,+.yandex.net,+.2gis.com":
      - 77.88.8.8
      - 77.88.8.1
  nameserver:
    - 1.1.1.1#Total Mode
    - 8.8.8.8#Total Mode

proxy-groups:
  - name: Total Mode
    type: select
"#,
        );

        if !enabled_subs.is_empty() {
            yaml.push_str("    use:\n");
            for sub in &enabled_subs {
                yaml.push_str(&format!("      - {}\n", sub.id));
            }
            yaml.push_str("    proxies:\n      - Auto\n      - DIRECT\n\n");

            yaml.push_str(
r#"  - name: Auto
    type: url-test
    use:
"#,
            );
            for sub in &enabled_subs {
                yaml.push_str(&format!("      - {}\n", sub.id));
            }
            yaml.push_str(
r#"    url: https://www.gstatic.com/generate_204
    interval: 300
    tolerance: 50

"#,
            );
        } else {
            yaml.push_str("    proxies:\n      - DIRECT\n\n");
        }

        yaml.push_str(
r#"rule-providers:
  Private:
    type: file
    behavior: domain
    format: mrs
    path: ./rules/Private.mrs
  Private_IP:
    type: file
    behavior: ipcidr
    format: mrs
    path: ./rules/Private_IP.mrs

rules:
  - RULE-SET,Private,DIRECT
  - RULE-SET,Private_IP,DIRECT,no-resolve
  - DOMAIN-SUFFIX,2ip.io,Total Mode
  - DOMAIN-SUFFIX,ru,DIRECT
  - DOMAIN-SUFFIX,su,DIRECT
  - DOMAIN-SUFFIX,xn--p1ai,DIRECT
  - DOMAIN-SUFFIX,vk.com,DIRECT
  - DOMAIN-SUFFIX,vk.me,DIRECT
  - DOMAIN-SUFFIX,userapi.com,DIRECT
  - DOMAIN-SUFFIX,yandex.com,DIRECT
  - DOMAIN-SUFFIX,yandex.net,DIRECT
  - DOMAIN-SUFFIX,2gis.com,DIRECT
  - DOMAIN-SUFFIX,ozonusercontent.com,DIRECT
  - DOMAIN-SUFFIX,avito.st,DIRECT
  - MATCH,Total Mode
"#,
        );

        yaml
    }

    pub fn write_mihomo_yaml(&self) -> Result<(), String> {
        let _ = fs::create_dir_all(Path::new(MIHOMO_DIR).join("proxies"));
        let yaml = self.render_mihomo_yaml();
        let tmp = format!("{}.tmp", MIHOMO_CONFIG_PATH);
        fs::write(&tmp, yaml).map_err(|e| e.to_string())?;
        fs::rename(&tmp, MIHOMO_CONFIG_PATH).map_err(|e| e.to_string())?;
        Ok(())
    }
}

fn yaml_escape(s: &str) -> String {
    s.replace('\\', "\\\\").replace('"', "\\\"")
}
