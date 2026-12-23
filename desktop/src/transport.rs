//! Embedded OpenAI transport. Legacy config is recognized for migration.
use crate::types::AppConfig;
use clap::ValueEnum;
use serde::Deserialize;

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Deserialize, ValueEnum)]
#[serde(rename_all = "lowercase")]
pub enum Transport {
    #[default]
    Codex,
}

pub fn validate(config: &AppConfig) -> anyhow::Result<()> {
    anyhow::ensure!(
        config.transport == Transport::Codex,
        "Only the embedded OpenAI transport is supported"
    );
    anyhow::ensure!(
        config.openai_tunnel.is_some(),
        "Configure openaiTunnel or --openai-tunnel-id"
    );
    Ok(())
}
