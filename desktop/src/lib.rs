//! Remote Control MCP bridge, ported to Rust.
//!
//! A local Streamable-HTTP MCP server exposing Codex-style agent tools over a
//! chosen work directory. See the module docs for the piece-by-piece port of the
//! original TypeScript.

pub mod agent_topics;
pub mod allocator;
pub mod apply_patch;
pub mod artifact_egress;
pub mod artifact_ingress;
#[cfg(target_os = "linux")]
mod linked_transfer;
mod audit;
pub mod auth;
pub mod bridge;
mod live;
pub mod browser;
pub mod browser_mcp;
pub mod browser_native;
#[cfg(unix)]
mod browser_portable_sync;
mod portable_direct;
#[cfg(unix)]
mod mysync_abi;
pub mod codex_config;
pub mod codex_mcp;
pub mod config;
#[cfg(unix)]
mod config_mutation;
pub mod conversation_auth;
#[cfg(target_os = "linux")]
pub mod cua;
#[cfg(not(target_os = "linux"))]
#[path = "cua_unsupported.rs"]
pub mod cua;
#[cfg(unix)]
pub mod dashboard_connection;
#[cfg(target_os = "linux")]
pub mod dashboard_cloudflare;
pub mod environment;
pub mod exec_sessions;
pub mod ignore_rules;
pub mod instructions;
pub mod logging;
mod mcp_catalog;
pub mod memory;
pub mod openai_tunnel;
pub mod output_budget;
pub mod pc;
pub mod process_env;
pub mod project_bindings;
pub mod project_catalog;
pub mod project_clone;
pub mod project_doc;
pub mod quickstart;
mod redaction;
pub mod registry;
pub mod review;
pub mod review_ui;
pub mod safe_path;
pub mod server;
pub mod skills;
pub mod storage_paths;
pub mod tls;
pub mod tool;
mod tool_logging;
pub mod tools;
pub mod types;
pub mod util;
pub mod worktrees;

pub mod oauth;
#[cfg(target_os = "linux")]
mod owner_approval;
pub mod transport;
#[allow(dead_code, unused_parens)]
mod registration_capnp {
    include!(concat!(env!("OUT_DIR"), "/registration_capnp.rs"));
}
