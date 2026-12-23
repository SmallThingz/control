//! Immutable, explicit authentication mode selected before native startup acknowledgement.
use crate::oauth::{OAuthConfig, OAuthState};
use serde::Deserialize;
use std::{path::PathBuf, sync::Arc};

#[derive(Clone, Deserialize)]
#[serde(tag = "mode", deny_unknown_fields)]
pub enum BridgeAuthConfig {
    #[serde(rename = "static")]
    Static {},
    #[serde(rename = "cloudflare_oauth")]
    CloudflareOAuth {
        #[serde(rename = "publicOrigin")]
        public_origin: String,
        #[serde(rename = "ownerKeyFile")]
        owner_key_file: PathBuf,
        #[serde(rename = "tokenStateFile")]
        token_state_file: PathBuf,
    },
}

impl BridgeAuthConfig {
    pub fn from_json(value: &str) -> anyhow::Result<Self> {
        if value.len() > 16 * 1024 {
            anyhow::bail!("Native authentication config is too large");
        }
        // Never include malformed config values in diagnostics.
        serde_json::from_str(value)
            .map_err(|_| anyhow::anyhow!("Invalid native authentication config"))
    }

    pub fn prepare(self, mcp_token: &str) -> anyhow::Result<Option<Arc<OAuthState>>> {
        if !crate::valid_token(mcp_token) {
            anyhow::bail!("Invalid internal MCP credential");
        }
        match self {
            Self::Static {} => Ok(None),
            Self::CloudflareOAuth {
                public_origin,
                owner_key_file,
                token_state_file,
            } => {
                if !owner_key_file.is_absolute() || !token_state_file.is_absolute() {
                    anyhow::bail!("OAuth files require absolute private paths");
                }
                OAuthState::new(
                    OAuthConfig {
                        public_origin,
                        owner_key_file,
                        token_state_file: Some(token_state_file),
                    },
                    mcp_token.to_owned(),
                )
                .map(Some)
            }
        }
    }
}
