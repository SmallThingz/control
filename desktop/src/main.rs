use std::path::PathBuf;

use clap::Parser;
use serde::Serialize;

use anyhow::Context;
use remote_control::config::{
    Cli, CliCommand, ProjectsCommand, ProjectsListArgs, config_path_for_quickstart, load_config,
    load_project_catalog_for_cli,
};
use remote_control::logging;
use remote_control::project_catalog::{
    MAX_PROJECT_LIMIT, ProjectCatalogDiagnostic, ProjectListOutput, ProjectSource,
    ProjectTrustLevel,
};
use remote_control::quickstart;
use remote_control::server::start_http_server;

#[derive(Serialize)]
struct CliProjectListOutput {
    #[serde(flatten)]
    list: ProjectListOutput,
    diagnostics: Vec<ProjectCatalogDiagnostic>,
}

fn source_name(source: ProjectSource) -> &'static str {
    match source {
        ProjectSource::CodexConfig => "codex_config",
        ProjectSource::ExplicitMetadata => "explicit_metadata",
    }
}

fn trust_name(trust: Option<ProjectTrustLevel>) -> &'static str {
    match trust {
        Some(ProjectTrustLevel::Trusted) => "trusted",
        Some(ProjectTrustLevel::Untrusted) => "untrusted",
        None => "explicit",
    }
}

fn run_projects_list(cli: &Cli, args: &ProjectsListArgs) -> Result<(), String> {
    if !(1..=MAX_PROJECT_LIMIT).contains(&args.limit) {
        return Err(format!("--limit must be between 1 and {MAX_PROJECT_LIMIT}"));
    }

    let catalog = load_project_catalog_for_cli(cli)?;
    let output = catalog.list(args.query.as_deref(), args.limit);
    if args.json {
        let output = CliProjectListOutput {
            list: output,
            diagnostics: if args.show_skipped {
                catalog.diagnostics
            } else {
                Vec::new()
            },
        };
        println!(
            "{}",
            serde_json::to_string_pretty(&output)
                .map_err(|error| format!("failed to serialize project catalogue: {error}"))?
        );
        return Ok(());
    }

    println!("Access root: {}", output.access_root);
    println!(
        "Projects: showing {} of {} matches",
        output.projects.len(),
        output.total
    );
    if output.projects.is_empty() {
        println!("  No selectable projects matched.");
    }
    for project in &output.projects {
        println!("- {}", project.name);
        println!("  selector: {}", project.selector);
        println!("  trust: {}", trust_name(project.trust_level));
        println!(
            "  sources: {}",
            project
                .sources
                .iter()
                .copied()
                .map(source_name)
                .collect::<Vec<_>>()
                .join(", ")
        );
        if !project.aliases.is_empty() {
            println!("  aliases: {}", project.aliases.join(", "));
        }
        if let Some(description) = &project.description {
            println!("  description: {description}");
        }
    }
    if !output.warnings.is_empty() {
        println!("Warnings:");
        for warning in &output.warnings {
            println!("- {warning}");
        }
    }
    if args.show_skipped && !catalog.diagnostics.is_empty() {
        println!("Detailed diagnostics:");
        for diagnostic in &catalog.diagnostics {
            println!("- {}", diagnostic.render_local());
        }
    }
    Ok(())
}

fn main() {
    remote_control::allocator::configure();
    tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()
        .expect("Tokio runtime")
        .block_on(async_main());
}

async fn async_main() {
    remote_control::allocator::start_reclaimer();
    // We build reqwest with `rustls-no-provider`, so a rustls crypto provider
    // must be installed process-wide before any HTTP client is built. Every
    // client factory installs it too, but do it once up front so any client
    // constructed by a dependency also finds a provider.
    remote_control::tls::ensure_crypto_provider();

    let mut cli = match Cli::try_parse() {
        Ok(cli) => cli,
        Err(error) => {
            if error.use_stderr() {
                let guard = logging::init_worker();
                tracing::error!(category = "cli_args_invalid", "invalid CLI arguments");
                if let Some(guard) = guard {
                    guard.shutdown().await;
                }
            }
            error.exit();
        }
    };
    #[cfg(unix)]
    if matches!(cli.command, Some(CliCommand::DashboardConnection)) {
        if remote_control::dashboard_connection::run().is_err() {
            // Never send request contents or nested parser/credential errors to a log.
            eprintln!("Connection configuration unavailable or changed; reload before saving.");
            std::process::exit(1);
        }
        return;
    }
    #[cfg(target_os = "linux")]
    if matches!(cli.command, Some(CliCommand::DashboardCloudflare)) {
        if remote_control::dashboard_cloudflare::run().await.is_err() {
            // Never print provider responses, login URLs, or credentials.
            eprintln!("Managed Cloudflare session failed.");
            std::process::exit(1);
        }
        return;
    }
    if matches!(cli.command, Some(CliCommand::PcWorker)) {
        let log_guard = logging::init_worker();
        cli.command = None;
        let result = async {
            let mut config = load_config(cli).map_err(anyhow::Error::msg)?;
            config.pcs.enabled = false;
            config.openai_tunnel = None;
            config.api_key = None;
            config.conversation_auth_token = None;
            config.browser.enabled = false;
            remote_control::server::start_stdio_worker(config).await
        }
        .await;
        if result.is_err() {
            tracing::error!(category = "pc_worker_failed", "PC worker failed");
        }
        if let Some(guard) = log_guard {
            guard.shutdown().await;
        }
        if let Err(error) = result {
            eprintln!("PC worker failed: {error:#}");
            std::process::exit(1);
        }
        return;
    }
    if let Some(CliCommand::Projects {
        command: ProjectsCommand::List(args),
    }) = &cli.command
    {
        if let Err(error) = run_projects_list(&cli, args) {
            let guard = logging::init_worker();
            tracing::error!(category = "projects_list_failed", "project listing failed");
            if let Some(guard) = guard {
                guard.shutdown().await;
            }
            logging::print_error(error);
            std::process::exit(1);
        }
        return;
    }

    let log_guard = logging::init(cli.verbose);

    let result = run(cli).await;
    if result.is_err() {
        tracing::error!(category = "daemon_failed", "daemon failed");
    }
    log_guard.shutdown().await;
    if let Err(error) = result {
        logging::print_error(format_args!("{error:#}"));
        std::process::exit(1);
    }
}

/// Resolve relative to the installed executable, never the working directory.
fn launch_dashboard() -> anyhow::Result<()> {
    let exe = std::env::current_exe()?;
    let bin = exe.parent().ok_or_else(|| anyhow::anyhow!("missing executable directory"))?;
    let name = libloading::library_filename("control-dashboard");
    #[cfg(unix)]
    let path = bin.join("../lib/smallthingz.control").join(name);
    #[cfg(not(unix))]
    let path = bin.join(name);

    // SAFETY: the package ships this versioned entry point with the executable.
    // Qt requires the application event loop on the main thread. Keep the
    // module loaded through exit for Qt's process-wide plugin destructors.
    let status = unsafe {
        let library = libloading::Library::new(&path)
            .map_err(|e| anyhow::anyhow!("load dashboard {}: {e}", path.display()))?;
        let run = *library.get::<unsafe extern "C" fn() -> i32>(b"control_dashboard_v1")?;
        std::mem::forget(library);
        run()
    };
    anyhow::ensure!(status == 0, "Dashboard exited with {status}");
    Ok(())
}

async fn run(mut cli: Cli) -> anyhow::Result<()> {
    if let Some(command) = cli.command.take() {
        match command {
            CliCommand::Env { args } => {
                let config = config_path_for_quickstart(&cli).map_err(anyhow::Error::msg)?;
                let status = std::process::Command::new("python3")
                    .args(["-I", "-c", include_str!("env.py"), "--config"])
                    .arg(config.path)
                    .args(if args.is_empty() { vec![String::from("--help")] } else { args })
                    .status().context("control env requires Python 3 on Linux")?;
                std::process::exit(status.code().unwrap_or(1));
            }
            CliCommand::Ui => return launch_dashboard(),
            #[cfg(unix)]
            CliCommand::DashboardConnection => return remote_control::dashboard_connection::run(),
            #[cfg(target_os = "linux")]
            CliCommand::DashboardCloudflare => return remote_control::dashboard_cloudflare::run().await,
            CliCommand::PcWorker => {
                let mut config = load_config(cli).map_err(anyhow::Error::msg)?;
                config.pcs.enabled = false;
                config.openai_tunnel = None;
                config.api_key = None;
                config.conversation_auth_token = None;
                config.browser.enabled = false;
                return remote_control::server::start_stdio_worker(config).await;
            }
            CliCommand::Quickstart => {
                let config = config_path_for_quickstart(&cli).map_err(anyhow::Error::msg)?;
                let args = quickstart::QuickstartArgs {
                    config: config.path,
                    config_explicit: config.explicit,
                    work_dir: cli.work_dir.clone().map(PathBuf::from),
                };
                let outcome = quickstart::run(args)?;
                if !outcome.start_server {
                    return Ok(());
                }
                cli.work_dir = Some(outcome.work_dir.to_string_lossy().into_owned());
            }
            CliCommand::Projects { .. } => {
                // Project catalogue subcommands are dispatched in `main` before
                // the server path is reached; there is nothing to start here.
                return Ok(());
            }
        }
    }

    let config = load_config(cli).map_err(anyhow::Error::msg)?;
    start_http_server(config)
        .await
        .context("start Remote Control server")
}
