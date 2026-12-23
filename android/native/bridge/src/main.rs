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
    let optional = |name| match env::var(name) {
        Ok(value) => Ok(Some(value)),
        Err(env::VarError::NotPresent) => Ok(None),
        Err(_) => Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            format!("Invalid {name}"),
        )),
    };
    let host = optional("RC_MCP_HOST")?;
    let origin = optional("RC_MCP_PUBLIC_ORIGIN")?;
    if host.is_none() && origin.is_some() {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "RC_MCP_PUBLIC_ORIGIN requires RC_MCP_HOST",
        ));
    }
    let local = host
        .map(|host| phone_bridge::LocalMcpEndpoint::new(&host, mcp_port, origin.as_deref()))
        .transpose()?;
    let mcp_address = local
        .as_ref()
        .map(|endpoint| endpoint.address())
        .unwrap_or(std::net::SocketAddrV4::new(Ipv4Addr::LOCALHOST, mcp_port));
    let mcp_token = token("RC_MCP_TOKEN")?;
    let pair_token = token("RC_PAIR_TOKEN")?;
    let mcp = TcpListener::bind(mcp_address).await?;
    let pair = TcpListener::bind((Ipv4Addr::LOCALHOST, pair_port)).await?;
    match local {
        Some(endpoint) => {
            phone_bridge::serve_local(endpoint, mcp, pair, mcp_token, pair_token).await
        }
        None => phone_bridge::serve(mcp, pair, mcp_token, pair_token).await,
    }
}
