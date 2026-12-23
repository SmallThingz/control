use crate::{
    bridge::{Bridge, connect_upstreams},
    types::{AppConfig, McpServerSpec, McpToolExposure},
};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{
    collections::{BTreeMap, BTreeSet},
    fs, io,
    path::{Path, PathBuf},
    sync::Arc,
    time::{Duration, SystemTime},
};
use tokio::sync::watch;

pub type Catalog = watch::Receiver<Arc<Bridge>>;
fn root() -> Option<PathBuf> {
    crate::util::home_dir().map(|p| crate::storage_paths::config_root(&p))
}
fn now() -> u64 {
    SystemTime::now()
        .duration_since(SystemTime::UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}
fn save(path: &Path, data: &Value) -> io::Result<()> {
    let dir = path.parent().unwrap();
    fs::create_dir_all(dir)?;
    let mut f = tempfile::NamedTempFile::new_in(dir)?;
    serde_json::to_writer(&mut f, data)?;
    f.persist(path)?;
    Ok(())
}
pub async fn record(cmd: String, failed: bool) {
    if cfg!(test) {
        return;
    }
    let Some(dir) = root() else { return };
    append(&dir, cmd, failed).await;
}
async fn append(dir: &Path, cmd: String, failed: bool) {
    static LOCK: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());

    let _guard = LOCK.lock().await;
    let path = dir.join("commands.json");
    let mut rows: Vec<Value> = tokio::fs::read(&path)
        .await
        .ok()
        .and_then(|b| serde_json::from_slice(&b).ok())
        .unwrap_or_default();
    rows.insert(0, json!({"command":cmd,"failed":failed,"time":now()}));
    rows.truncate(200);
    if save(&path, &Value::Array(rows)).is_err() {
        tracing::warn!("Could not update command history")
    }
}
#[derive(Default, Deserialize)]
#[serde(default)]
struct Settings {
    installed: BTreeMap<String, String>,
    disabled: BTreeSet<String>,
}
fn read(dir: &Path) -> io::Result<Vec<u8>> {
    match fs::read(dir.join("integrations.json")) {
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(b"{}".to_vec()),
        r => r,
    }
}
async fn connect(base: &AppConfig, raw: &[u8]) -> Option<(Arc<Bridge>, Value)> {
    let prefs: Settings = serde_json::from_slice(raw).ok()?;
    let mut config = base.clone();
    for (name, address) in prefs.installed {
        let url = url::Url::parse(&address).ok()?;
        let local = matches!(url.host_str(), Some("localhost" | "127.0.0.1" | "[::1]"));
        if name.is_empty()
            || name == "rd"
            || !name
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
            || url.host().is_none()
            || !(url.scheme() == "https" || local && url.scheme() == "http")
            || !url.username().is_empty()
            || url.password().is_some()
            || url.fragment().is_some()
        {
            return None;
        }
        config
            .mcp_servers
            .entry(name)
            .or_insert_with(|| McpServerSpec {
                url: Some(address),
                ..Default::default()
            });
    }
    for (name, spec) in &mut config.mcp_servers {
        spec.disabled |= prefs.disabled.contains(name);
        spec.mode = Some(McpToolExposure::Catalog);
    }
    let bridge = connect_upstreams(&config).await;
    let mut states = BTreeMap::new();
    for (name, spec) in config.mcp_servers {
        let state = if spec.disabled {
            "Disabled"
        } else if bridge
            .report
            .iter()
            .any(|s| s.starts_with(&format!("{name} -> catalog (")))
        {
            "Connected"
        } else {
            "Unavailable"
        };
        states.insert(name.clone(),json!({"state":state,"configured":base.mcp_servers.contains_key(&name),"locked":base.mcp_servers.get(&name).is_some_and(|s|s.disabled)}));
    }
    Some((Arc::new(bridge), json!(states)))
}
pub async fn start(config: Arc<AppConfig>, dir: Option<PathBuf>) -> (Catalog, Vec<String>) {
    let mut current = dir
        .as_deref()
        .and_then(|p| read(p).ok())
        .unwrap_or_default();
    let (bridge, mut states) = match connect(&config, &current).await {
        Some(v) => v,
        None => {
            current = b"{}".to_vec();
            connect(&config, &current).await.unwrap()
        }
    };
    let report = bridge.report.clone();
    let (tx, rx) = watch::channel(bridge);
    if let Some(dir) = dir {
        tokio::spawn(async move {
            loop {
                let invalid = match read(&dir) {
                    Ok(raw) if raw == current => false,
                    Ok(raw) => {
                        if let Some((next, status)) = connect(&config, &raw).await {
                            if read(&dir).ok().as_ref() != Some(&raw) {
                                continue;
                            }
                            if tx.send(next).is_err() {
                                break;
                            }
                            states = status;
                            current = raw;
                            false
                        } else {
                            true
                        }
                    }
                    Err(_) => true,
                };
                let _ = save(
                    &dir.join("service.json"),
                    &json!({"pid":std::process::id(),"time":now(),"servers":states,"invalid":invalid}),
                );
                tokio::select! {_=tx.closed()=>break,_=tokio::time::sleep(Duration::from_secs(1))=>{}}
            }
        });
    }
    (rx, report)
}
pub async fn desktop(config: Arc<AppConfig>) -> (Catalog, Vec<String>) {
    start(config, root()).await
}

#[cfg(test)]
mod tests {
    use super::*;
    #[tokio::test]
    async fn bounded_private_history() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("commands.json");
        save(&path, &Value::Array(vec![Value::Null; 200])).unwrap();
        append(dir.path(), "pwd".into(), false).await;
        let rows: Vec<Value> = serde_json::from_slice(&fs::read(&path).unwrap()).unwrap();
        assert_eq!(rows.len(), 200);
        assert_eq!(rows[0]["command"], "pwd");
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            assert_eq!(fs::metadata(path).unwrap().permissions().mode() & 0o077, 0);
        }
    }
}
