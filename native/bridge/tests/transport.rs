use std::process::Command;
use tokio::net::TcpListener;

#[tokio::test]
async fn independent_mcp_and_phone_sessions() {
    transport_test("tests/transport.mjs").await;
}

#[tokio::test]
async fn mini_sites_over_authenticated_http() {
    transport_test("tests/sites.mjs").await;
}

async fn transport_test(script: &'static str) {
    let mcp = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let phone = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addresses = [
        mcp.local_addr().unwrap().to_string(),
        phone.local_addr().unwrap().to_string(),
    ];
    let server = tokio::spawn(phone_bridge::serve(
        mcp,
        phone,
        "a".repeat(64),
        "b".repeat(64),
    ));
    let status = tokio::task::spawn_blocking(move || {
        Command::new("node")
            .arg(script)
            .args(addresses)
            .status()
            .unwrap()
    })
    .await
    .unwrap();
    server.abort();
    assert!(status.success());
}

#[cfg(feature = "cli")]
#[test]
fn host_cli_loopback_ports() {
    let status = Command::new("node")
        .arg("tests/cli_ports.mjs")
        .arg(env!("CARGO_BIN_EXE_phone-bridge"))
        .status()
        .unwrap();
    assert!(status.success());
}
