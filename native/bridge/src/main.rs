use std::{env, io};
use tokio::net::TcpListener;
#[tokio::main]
async fn main() -> io::Result<()> {
    let token = |name| {
        env::var(name)
            .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, format!("Missing {name}")))
    };
    phone_bridge::serve(
        TcpListener::bind("127.0.0.1:8766").await?,
        TcpListener::bind("127.0.0.1:8765").await?,
        token("RC_MCP_TOKEN")?,
        token("RC_PAIR_TOKEN")?,
    )
    .await
}
