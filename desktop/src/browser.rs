use serde::Deserialize;
use std::fmt;
#[derive(Clone, Deserialize)]
#[serde(default, rename_all = "camelCase", deny_unknown_fields)]
pub struct BrowserConfig {
    pub enabled: bool,
    pub port: u16,
    pub token: Option<String>,
}
impl Default for BrowserConfig {
    fn default() -> Self {
        Self {
            enabled: false,
            port: 3001,
            token: None,
        }
    }
}
impl fmt::Debug for BrowserConfig {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("BrowserConfig")
            .field("enabled", &self.enabled)
            .field("port", &self.port)
            .field("token", &self.token.as_ref().map(|_| "[redacted]"))
            .finish()
    }
}
impl BrowserConfig {
    pub fn validate(&self) -> Result<(), String> {
        if let Some(token) = &self.token {
            if token.len() < 32 || token.len() > 256 || token.chars().any(char::is_whitespace) {
                return Err("browser token must contain 32–256 non-whitespace bytes".into());
            }
        }
        Ok(())
    }
}
