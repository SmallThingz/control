use std::process::Command;
use tokio::net::TcpListener;

#[tokio::test(flavor = "multi_thread")]
async fn independent_mcp_and_phone_sessions() {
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
        Command::new("python3")
            .arg("tests/transport.py")
            .args(addresses)
            .status()
            .unwrap()
    })
    .await
    .unwrap();
    server.abort();
    assert!(status.success());
}

#[test]
fn host_cli_loopback_ports() {
    let status = Command::new("python3")
        .arg("tests/cli_ports.py")
        .arg(env!("CARGO_BIN_EXE_phone-bridge"))
        .status()
        .unwrap();
    assert!(status.success());
}
