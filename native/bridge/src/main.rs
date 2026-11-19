use std::{env, io, net::Ipv4Addr};
use tokio::net::TcpListener;

fn port(name: &str, default: u16) -> io::Result<u16> {
    let Some(value) = env::var_os(name) else {
        return Ok(default);
    };
    value
        .to_str()
        .filter(|text| text.bytes().all(|b| b.is_ascii_digit()))
        .and_then(|text| text.parse::<u16>().ok())
        .filter(|port| *port != 0)
        .ok_or_else(|| {
            io::Error::new(
                io::ErrorKind::InvalidInput,
                format!("{name} must be a decimal port from 1 to 65535"),
            )
        })
}

#[tokio::main]
async fn main() -> io::Result<()> {
    let mcp_port = port("RC_MCP_PORT", 8766)?;
    let pair_port = port("RC_PAIR_PORT", 8765)?;
    if mcp_port == pair_port {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "RC_MCP_PORT and RC_PAIR_PORT must be distinct",
        ));
    }
    let token = |name| {
        env::var(name)
            .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, format!("Missing {name}")))
    };
    phone_bridge::serve(
        TcpListener::bind((Ipv4Addr::LOCALHOST, mcp_port)).await?,
        TcpListener::bind((Ipv4Addr::LOCALHOST, pair_port)).await?,
        token("RC_MCP_TOKEN")?,
        token("RC_PAIR_TOKEN")?,
    )
    .await
}
