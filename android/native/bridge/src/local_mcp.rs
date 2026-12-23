//! Direct mode binds a concrete interface and accepts the exact client-facing authorities.
use axum::{
    extract::{Request, State},
    http::{HeaderValue, StatusCode, header},
    middleware::Next,
    response::{IntoResponse, Response},
};
use rmcp::transport::streamable_http_server::StreamableHttpServerConfig;
use std::{
    io,
    net::{Ipv4Addr, SocketAddrV4},
    sync::Arc,
};
use url::{Host, Url};

#[derive(Clone)]
pub struct LocalMcpEndpoint {
    address: SocketAddrV4,
    origins: Arc<[Origin]>,
}

struct Origin {
    scheme: String,
    // rmcp requires an explicit port in its Host and Origin allowlists.
    authority: HeaderValue,
    default_host: Option<String>,
}

impl Origin {
    fn new(scheme: &str, host: &str, port: u16) -> Self {
        Self {
            scheme: scheme.to_owned(),
            authority: format!("{host}:{port}")
                .parse()
                .expect("validated host and port"),
            default_host: matches!((scheme, port), ("http", 80) | ("https", 443))
                .then(|| host.to_owned()),
        }
    }

    fn parse(text: &str) -> Option<Self> {
        // Compare the serialization to avoid accepting credentials, paths, alternate
        // numeric-IP spellings, or syntax a URL parser would silently repair.
        if !text.is_ascii() || text.len() > 300 {
            return None;
        }
        let url = Url::parse(text).ok()?;
        match url.host()? {
            Host::Ipv4(ip) if (1..=223).contains(&ip.octets()[0]) => {}
            Host::Domain(name)
                if name.len() <= 253
                    && name.split('.').all(|label| {
                        !label.is_empty()
                            && label.len() <= 63
                            && !label.starts_with('-')
                            && !label.ends_with('-')
                            && label
                                .bytes()
                                .all(|b| b.is_ascii_alphanumeric() || b == b'-')
                    }) => {}
            _ => return None,
        }
        let host = url.host_str()?;
        let port = url.port_or_known_default()?;
        if !matches!(url.scheme(), "http" | "https") || port == 0 {
            return None;
        }
        let origin = Self::new(url.scheme(), host, port);
        origin.matches_origin(text).then_some(origin)
    }

    fn matches_authority(&self, text: &str) -> bool {
        self.authority
            .as_bytes()
            .eq_ignore_ascii_case(text.as_bytes())
            || self
                .default_host
                .as_ref()
                .is_some_and(|host| host.eq_ignore_ascii_case(text))
    }

    fn matches_origin(&self, text: &str) -> bool {
        text.split_once("://").is_some_and(|(scheme, host)| {
            self.scheme.eq_ignore_ascii_case(scheme) && self.matches_authority(host)
        })
    }

    fn explicit_origin(&self) -> String {
        format!(
            "{}://{}",
            self.scheme,
            self.authority.to_str().expect("ASCII authority")
        )
    }
}

impl LocalMcpEndpoint {
    pub fn new(host: &str, port: u16, public_origin: Option<&str>) -> io::Result<Self> {
        let ip = host
            .parse::<Ipv4Addr>()
            .ok()
            .filter(|ip| (1..=223).contains(&ip.octets()[0]))
            .ok_or_else(|| {
                io::Error::new(
                    io::ErrorKind::InvalidInput,
                    "Local MCP requires a concrete IPv4 address",
                )
            })?;
        if port < 1024 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "Local MCP requires an unprivileged port",
            ));
        }
        let mut origins = vec![Origin::new("http", host, port)];
        if let Some(text) = public_origin {
            let public = Origin::parse(text).ok_or_else(|| {
                io::Error::new(
                    io::ErrorKind::InvalidInput,
                    "Invalid Local MCP public origin",
                )
            })?;
            origins.push(public);
        }
        Ok(Self {
            address: SocketAddrV4::new(ip, port),
            origins: origins.into(),
        })
    }

    pub fn address(&self) -> SocketAddrV4 {
        self.address
    }

    pub(crate) fn configure(
        &self,
        config: StreamableHttpServerConfig,
    ) -> StreamableHttpServerConfig {
        config
            .with_allowed_hosts(
                self.origins
                    .iter()
                    .map(|o| o.authority.to_str().expect("ASCII authority")),
            )
            .with_allowed_origins(self.origins.iter().map(Origin::explicit_origin))
    }
}

pub(crate) async fn validate_headers(
    State(endpoint): State<LocalMcpEndpoint>,
    mut req: Request,
    next: Next,
) -> Response {
    let headers = req.headers();
    let mut hosts = headers.get_all(header::HOST).iter();
    let mut origins = headers.get_all(header::ORIGIN).iter();
    let Some(host) = hosts.next().and_then(|v| v.to_str().ok()) else {
        return StatusCode::BAD_REQUEST.into_response();
    };
    if hosts.next().is_some() {
        return StatusCode::BAD_REQUEST.into_response();
    }
    let Some(matched) = endpoint.origins.iter().find(|o| o.matches_authority(host)) else {
        return StatusCode::FORBIDDEN.into_response();
    };
    if let Some(origin) = origins.next() {
        if origins.next().is_some()
            || !origin
                .to_str()
                .is_ok_and(|s| endpoint.origins.iter().any(|o| o.matches_origin(s)))
        {
            return StatusCode::FORBIDDEN.into_response();
        }
    }
    // Browsers omit the scheme default. Give rmcp its exact host:port, never a
    // portless allowlist entry (which rmcp interprets as allowing every port).
    req.headers_mut()
        .insert(header::HOST, matched.authority.clone());
    next.run(req).await
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::body::Body;
    use serde_json::json;
    use std::sync::Mutex;
    use tower::ServiceExt;

    #[test]
    fn validates_the_bind_and_advertised_origin_before_startup() {
        let local = |host, origin| LocalMcpEndpoint::new(host, 18766, origin);
        for host in [
            "localhost",
            "0.0.0.0",
            "0.1.2.3",
            "224.0.0.1",
            "127.00.0.1",
            "127.0.0.1:18766",
        ] {
            assert!(local(host, None).is_err(), "{host}");
        }
        assert!(LocalMcpEndpoint::new("127.0.0.1", 1023, None).is_err());
        for invalid in [
            "",
            "host:4321",
            "ftp://host",
            "http://host:0",
            "http://host:65536",
            "http://host/path",
            "https://host?x=1",
            "http://me@host",
            "https://host#fragment",
            "http://*.example.com",
            "http://0.0.0.0",
            "http://0x7f000001",
            "http://host:*",
        ] {
            assert!(local("127.0.0.1", Some(invalid)).is_err(), "{invalid}");
        }
        assert!(local("192.168.1.9", None).is_ok());
        assert!(local("127.0.0.1", Some("https://mcp.example.com")).is_ok());
    }

    async fn discover(
        public_origin: Option<&str>,
        host: &str,
        origins: &[&str],
        authorized: bool,
    ) -> StatusCode {
        let endpoint = LocalMcpEndpoint::new("192.168.1.9", 18766, public_origin).unwrap();
        let hub = Arc::new(Mutex::new(crate::Hub::default()));
        let router = crate::mcp_router_at(
            move || Ok(crate::Phone::new(hub.clone(), None)),
            Some(endpoint),
        );
        let key = "a".repeat(64);
        let mut req = Request::post("/mcp")
            .header(header::HOST, host)
            .header(header::CONTENT_TYPE, "application/json")
            .header(header::ACCEPT, "application/json, text/event-stream")
            .header("Mcp-Method", "server/discover")
            .header("MCP-Protocol-Version", "2026-07-28");
        if authorized {
            req = req.header(header::AUTHORIZATION, format!("Bearer {key}"));
        }
        for origin in origins {
            req = req.header(header::ORIGIN, *origin);
        }
        let body = json!({"jsonrpc":"2.0", "id":1, "method":"server/discover", "params":{"_meta":{
            "io.modelcontextprotocol/protocolVersion":"2026-07-28",
            "io.modelcontextprotocol/clientInfo":{"name":"local-test","version":"1"},
            "io.modelcontextprotocol/clientCapabilities":{}
        }}});
        crate::authenticated_mcp(router, key, None)
            .oneshot(req.body(Body::from(body.to_string())).unwrap())
            .await
            .unwrap()
            .status()
    }

    #[tokio::test]
    async fn direct_and_forwarded_hosts_require_the_configured_port_and_origin() {
        const LAN: &str = "192.168.1.9:18766";
        let public = Some("https://mcp.example");
        for (host, origins) in [
            (LAN, vec![]),
            (LAN, vec!["http://192.168.1.9:18766"]),
            ("mcp.example", vec![]),
            ("mcp.example:443", vec!["https://mcp.example"]),
            ("MCP.EXAMPLE", vec!["https://mcp.example:443"]),
        ] {
            assert_eq!(discover(public, host, &origins, true).await, StatusCode::OK);
        }
        for host in [
            "localhost:18766",
            "192.168.1.9:18765",
            "mcp.example:80",
            "mcp.example:444",
            "wrong.example:443",
            "u@mcp.example:443",
        ] {
            assert_eq!(
                discover(public, host, &[], true).await,
                StatusCode::FORBIDDEN,
                "{host}"
            );
        }
        for origin in [
            "null",
            "https://other.example",
            "http://mcp.example",
            "https://mcp.example:444",
            "https://mcp.example/path",
            "https://user@mcp.example",
        ] {
            assert_eq!(
                discover(public, LAN, &[origin], true).await,
                StatusCode::FORBIDDEN,
                "{origin}"
            );
        }
        assert_eq!(
            discover(
                public,
                LAN,
                &["https://mcp.example", "https://mcp.example"],
                true
            )
            .await,
            StatusCode::FORBIDDEN
        );
        assert_eq!(
            discover(None, "mcp.example:443", &[], true).await,
            StatusCode::FORBIDDEN
        );
        assert_eq!(
            discover(None, LAN, &[], false).await,
            StatusCode::UNAUTHORIZED
        );
        let forwarded = Some("http://203.0.113.8:23456");
        assert_eq!(
            discover(
                forwarded,
                "203.0.113.8:23456",
                &["http://203.0.113.8:23456"],
                true
            )
            .await,
            StatusCode::OK
        );
        assert_eq!(
            discover(forwarded, "203.0.113.8", &[], true).await,
            StatusCode::FORBIDDEN
        );
    }
}
