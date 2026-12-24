//! The tool registry. Ports `src/registry.ts`.
//!
//! `load_tools` returns the single-project registry; `load_tools_for_mode` adds
//! the session selector only when multi-project mode is enabled. Both enforce
//! unique names, panicking on a duplicate (a programming error, as in the TS
//! which throws at startup). The common order mirrors the TypeScript registry.

use crate::tool::Tool;
use crate::tools;
use crate::types::{AppConfig, DEFAULT_ARTIFACT_MAX_CONCURRENT_DOWNLOADS};

pub fn load_tools() -> Vec<Box<dyn Tool>> {
    load_tools_with_options(
        false,
        false,
        true,
        true,
        DEFAULT_ARTIFACT_MAX_CONCURRENT_DOWNLOADS,
    )
}

pub fn load_tools_for_mode(multi_project: bool) -> Vec<Box<dyn Tool>> {
    load_tools_with_options(
        multi_project,
        false,
        true,
        true,
        DEFAULT_ARTIFACT_MAX_CONCURRENT_DOWNLOADS,
    )
}

pub fn load_tools_for_config(config: &AppConfig) -> Vec<Box<dyn Tool>> {
    let mut tools = load_tools_with_options(
        config.multi_project,
        config.conversation_auth_token.is_some(),
        config.artifact_ingress.enabled,
        config.artifact_egress.enabled,
        config.artifact_ingress.max_concurrent_downloads,
    );
    if config.pcs.enabled {
        tools.push(Box::new(crate::pc::Pc::Status));
    }
    tools
}

fn load_tools_with_options(
    _multi_project: bool,
    conversation_auth: bool,
    _artifact_ingress_enabled: bool,
    _artifact_egress_enabled: bool,
    _max_concurrent_downloads: usize,
) -> Vec<Box<dyn Tool>> {
    let mut all: Vec<Box<dyn Tool>> = Vec::new();
    if conversation_auth {
        all.push(Box::new(tools::setup::ConversationAuthorization));
    }
    all.push(Box::new(tools::set_project_root::SetProjectRoot));
    all.push(Box::new(tools::read_file::ReadFile));
    all.push(Box::new(tools::write_file::WriteFile));
    all.extend([
        // Ported from Codex (codex-rs/core/src/tools). Names use underscores
        // because MCP tool names must match ^[a-zA-Z0-9_-]{1,64}$.
        Box::new(tools::apply_patch::ApplyPatch),
        Box::new(tools::exec_command::ExecCommand),
        Box::new(tools::write_stdin::WriteStdin),
        Box::new(tools::view_image::ViewImage),
        Box::new(tools::context::Context),
        // Persistent working memory: what a chat window loses between conversations.
        Box::new(tools::combined::Memory),
        // Codex's skills.list / skills.read.
        Box::new(tools::combined::Skills),
    ] as [Box<dyn Tool>; 7]);
    all.push(Box::new(tools::js::Mode));
    all.push(Box::new(tools::js::Js));
    all.push(Box::new(tools::recall::Recall));
    all.push(Box::new(tools::run_browser::RunBrowser));
    all.push(Box::new(tools::cua::RunCua));
    // Preserve the existing desktop connector's message endpoint.
    for name in ["messaging", "message"] {
        all.push(Box::new(tools::topics::Message(name)));
    }

    let mut seen = std::collections::HashSet::new();
    for tool in &all {
        if !seen.insert(tool.name()) {
            panic!("Duplicate tool name: {}", tool.name());
        }
    }
    all
}
