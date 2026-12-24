//! Reverse HTTP/2. The authenticated edge opens streams on our outbound TLS
//! connection. Route only the configured hostname to the same OAuth router.
use super::*;
use crate::registration_capnp::{connection_response::result::Which, registration_server};
use axum::{
    Router,
    body::Body,
    response::{IntoResponse, Response},
};
use base64::engine::general_purpose::{STANDARD, STANDARD_NO_PAD as B64};
use capnp_rpc::{RpcSystem, rpc_twoparty_capnp::Side, twoparty};
use http::{HeaderValue, Request, StatusCode};
use hyper_util::rt::{TokioIo, TokioTimer};
use rustls::pki_types::{CertificateDer, pem::PemObject};
use std::{sync::Arc, time::Duration};
use tokio_util::{
    compat::TokioAsyncReadCompatExt,
    io::{ReaderStream, StreamReader},
};
use tower::ServiceExt;
use uuid::Uuid;

struct Identity {
    host: String,
    id: Uuid,
    account: String,
    secret: Zeroizing<Vec<u8>>,
    client: Uuid,
}
impl Identity {
    fn load(cf: &CloudflareConfig) -> anyhow::Result<Self> {
        let bytes = if let Some(path) = &cf.token_file {
            validate_token_file(path, &cf.tunnel_id)?
        } else {
            let config: serde_yaml::Value =
                serde_yaml::from_slice(&std::fs::read(&cf.config_file)?)?;
            let path = config["credentials-file"]
                .as_str()
                .context("missing credentials-file")?;
            let mut options = std::fs::File::options();
            options.read(true);
            #[cfg(unix)]
            {
                use std::os::unix::fs::OpenOptionsExt;
                options.custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK);
            }
            let file = options.open(path)?;
            #[cfg(unix)]
            validate_token_metadata(&file.metadata()?, unsafe { libc::geteuid() })?;
            let mut data = Zeroizing::new(Vec::new());
            file.take(MAX_TOKEN_FILE_BYTES + 1).read_to_end(&mut data)?;
            if data.len() as u64 > MAX_TOKEN_FILE_BYTES {
                bail!("oversized tunnel credentials")
            }
            data
        };
        #[derive(Deserialize)]
        struct Cred<'a> {
            #[serde(alias = "t", rename = "TunnelID")]
            id: &'a str,
            #[serde(alias = "a", rename = "AccountTag")]
            account: &'a str,
            #[serde(alias = "s", rename = "TunnelSecret")]
            secret: &'a str,
        }
        let c: Cred =
            serde_json::from_slice(&bytes).map_err(|_| anyhow!("malformed tunnel credentials"))?;
        let secret = Zeroizing::new(
            STANDARD
                .decode(c.secret)
                .map_err(|_| anyhow!("invalid tunnel secret"))?,
        );
        if !c.id.eq_ignore_ascii_case(&cf.tunnel_id) || c.account.is_empty() || secret.is_empty() {
            bail!("invalid named tunnel identity")
        }
        Ok(Self {
            host: url::Url::parse(&cf.oauth.public_origin)?
                .host_str()
                .context("missing hostname")?
                .into(),
            id: cf.tunnel_id.parse()?,
            account: c.account.into(),
            secret,
            client: Uuid::new_v4(),
        })
    }
}

async fn register(
    identity: Arc<Identity>,
    index: u8,
    body: Body,
    out: tokio::io::DuplexStream,
    stop: CancellationToken,
) -> anyhow::Result<()> {
    use futures::{AsyncReadExt, TryStreamExt};
    let reader = StreamReader::new(body.into_data_stream().map_err(std::io::Error::other));
    let (r, w) = tokio::io::join(reader, out).compat().split();
    let net = twoparty::VatNetwork::new(r, w, Side::Client, Default::default());
    let mut rpc = RpcSystem::new(Box::new(net), None);
    let server: registration_server::Client = rpc.bootstrap(Side::Server);
    let mut call = server.register_connection_request();
    {
        let mut p = call.get();
        p.set_tunnel_id(identity.id.as_bytes());
        p.set_conn_index(index);
        let mut auth = p.reborrow().init_auth();
        auth.set_account_tag(identity.account.as_str());
        auth.set_tunnel_secret(&identity.secret);
        let mut client = p.init_options().init_client();
        client.set_client_id(identity.client.as_bytes());
        client.set_arch(std::env::consts::ARCH);
        client.set_version(concat!("control-", env!("CARGO_PKG_VERSION")));
        client.init_features(1).set(0, "serialized_headers");
    }
    let session = async {
        let reply = tokio::time::timeout(Duration::from_secs(15), call.send().promise).await??;
        match reply.get()?.get_result()?.get_result().which()? {
            Which::ConnectionDetails(d) => {
                d?;
                tracing::info!(index, "Cloudflare edge registered");
            }
            Which::Error(_) => bail!("named tunnel registration refused"),
        }
        stop.cancelled().await;
        let _ = tokio::time::timeout(
            Duration::from_secs(2),
            server.unregister_connection_request().send().promise,
        )
        .await;
        Ok(())
    };
    tokio::select! {_ = rpc=>bail!("Cloudflare control stream closed"), result=session=>result}
}

fn origin_response(mut res: Response) -> Response {
    let headers = res.headers_mut();
    let mut encoded = String::new();
    for (name, value) in headers.iter() {
        if !encoded.is_empty() {
            encoded.push(';')
        }
        B64.encode_string(name.as_str(), &mut encoded);
        encoded.push(':');
        B64.encode_string(value.as_bytes(), &mut encoded);
    }
    let length = headers.get("content-length").cloned();
    headers.clear();
    if let Some(len) = length {
        headers.insert("content-length", len);
    }
    headers.insert(
        "cf-cloudflared-response-headers",
        HeaderValue::from_str(&encoded).expect("base64 header"),
    );
    headers.insert(
        "cf-cloudflared-response-meta",
        HeaderValue::from_static(r#"{"src":"origin"}"#),
    );
    res
}

async fn origin(app: Router, host: &str, mut req: Request<Body>) -> Response {
    if !req
        .uri()
        .host()
        .is_some_and(|h| h.eq_ignore_ascii_case(host))
    {
        return StatusCode::NOT_FOUND.into_response();
    }
    let headers = req.headers_mut();
    headers.insert("host", host.parse().unwrap());
    if let Some(serialized) = headers.remove("cf-cloudflared-request-headers") {
        for field in serialized
            .as_bytes()
            .split(|b| *b == b';')
            .filter(|s| !s.is_empty())
        {
            let Some(pos) = field.iter().position(|b| *b == b':') else {
                return StatusCode::BAD_REQUEST.into_response();
            };
            let Some(name) = B64
                .decode(&field[..pos])
                .ok()
                .and_then(|b| http::HeaderName::from_bytes(&b).ok())
            else {
                return StatusCode::BAD_REQUEST.into_response();
            };
            let Some(value) = B64
                .decode(&field[pos + 1..])
                .ok()
                .and_then(|b| HeaderValue::from_bytes(&b).ok())
            else {
                return StatusCode::BAD_REQUEST.into_response();
            };
            if !matches!(
                name.as_str(),
                "host" | "connection" | "transfer-encoding" | "content-length"
            ) && !name.as_str().starts_with("cf-cloudflared-")
            {
                headers.append(name, value);
            }
        }
    }
    app.oneshot(req).await.unwrap()
}

async fn connect(
    identity: Arc<Identity>,
    app: Router,
    index: u8,
    tls: tokio_rustls::TlsConnector,
    stop: CancellationToken,
) -> anyhow::Result<()> {
    let region = if index % 2 == 0 {
        "region1.v2.argotunnel.com"
    } else {
        "region2.v2.argotunnel.com"
    };
    let io = tokio::time::timeout(Duration::from_secs(12), async {
        let tcp = tokio::net::TcpStream::connect((region, 7844)).await?;
        tcp.set_nodelay(true)?;
        tls.connect("h2.cftunnel.com".try_into().unwrap(), tcp)
            .await
    })
    .await??;
    let ended = CancellationToken::new();
    let signal = ended.clone();
    let scope = stop.child_token();
    let _guard = scope.clone().drop_guard();
    let started = std::rc::Rc::new(std::cell::Cell::new(false));
    let seen = started.clone();
    let service = hyper::service::service_fn(move |req: Request<hyper::body::Incoming>| {
        let req = req.map(Body::new);
        let id = identity.clone();
        let app = app.clone();
        let signal = signal.clone();
        let scope = scope.clone();
        let seen = seen.clone();
        async move {
            let response = match req
                .headers()
                .get("cf-cloudflared-proxy-connection-upgrade")
                .and_then(|v| v.to_str().ok())
            {
                Some("control-stream") if !seen.replace(true) => {
                    let (tx, rx) = tokio::io::duplex(65536);
                    tokio::task::spawn_local(async move {
                        let _notify = signal.drop_guard();
                        if let Err(e) = register(id, index, req.into_body(), tx, scope).await {
                            tracing::warn!(index, "edge registration ended: {e}");
                        }
                    });
                    origin_response(Response::new(Body::from_stream(ReaderStream::new(rx))))
                }
                Some("update-configuration") => {
                    // Remote updates cannot expand the fixed ingress allowlist.
                    let bytes = axum::body::to_bytes(req.into_body(), 1024 * 1024)
                        .await
                        .unwrap_or_default();
                    let v = serde_json::from_slice::<serde_json::Value>(&bytes)
                        .ok()
                        .and_then(|v| v["version"].as_i64())
                        .unwrap_or(-1);
                    origin_response(
                        axum::Json(serde_json::json!({"lastAppliedVersion":v})).into_response(),
                    )
                }
                Some(_) => StatusCode::NOT_FOUND.into_response(),
                None => origin_response(origin(app, &id.host, req).await),
            };
            Ok::<_, std::convert::Infallible>(response)
        }
    });
    let mut builder = hyper::server::conn::http2::Builder::new(LocalExecutor);
    builder
        .timer(TokioTimer::new())
        .keep_alive_interval(Duration::from_secs(15))
        .keep_alive_timeout(Duration::from_secs(10));
    let conn = builder.serve_connection(TokioIo::new(io), service);
    tokio::pin!(conn);
    let handshake_timeout = async {
        tokio::time::sleep(Duration::from_secs(20)).await;
        if started.get() {
            std::future::pending::<()>().await;
        }
    };
    tokio::select! {
        res=&mut conn=>res?,
        _=ended.cancelled()=>{},
        _=handshake_timeout=>bail!("missing Cloudflare control stream"),
    }
    Ok(())
}

pub(super) fn serve(
    cf: &CloudflareConfig,
    app: Router,
    stop: CancellationToken,
) -> anyhow::Result<impl Future<Output = anyhow::Result<()>> + use<>> {
    let identity = Arc::new(Identity::load(cf)?);
    crate::tls::ensure_crypto_provider();
    // Only the Cloudflare Origin CA roots from cloudflare/cloudflared tlsconfig/cloudflare_ca.go.
    let mut roots = rustls::RootCertStore::empty();
    for cert in CertificateDer::pem_slice_iter(include_bytes!("edge-roots.pem")) {
        roots.add(cert?)?;
    }
    let tls = tokio_rustls::TlsConnector::from(Arc::new(
        rustls::ClientConfig::builder()
            .with_root_certificates(roots)
            .with_no_client_auth(),
    ));
    let (tx, rx) = tokio::sync::oneshot::channel();
    let guard = stop.clone().drop_guard();
    // Cap'n Proto capability clients are thread-local.
    std::thread::Builder::new()
        .name("control-edge".into())
        .spawn(move || {
            let rt = tokio::runtime::Builder::new_current_thread()
                .enable_all()
                .build();
            let result = rt.map(|rt| {
                tokio::task::LocalSet::new().block_on(&rt, async move {
                    for index in 0..2 {
                        let (identity, app, tls, stop) =
                            (identity.clone(), app.clone(), tls.clone(), stop.clone());
                        tokio::task::spawn_local(async move {
                            let mut delay = 1;
                            while !stop.is_cancelled() {
                                let start = std::time::Instant::now();
                                if let Err(e) = connect(
                                    identity.clone(),
                                    app.clone(),
                                    index,
                                    tls.clone(),
                                    stop.clone(),
                                )
                                .await
                                {
                                    tracing::warn!(index, "edge connection lost: {e}");
                                }
                                if start.elapsed().as_secs() > 60 {
                                    delay = 1;
                                }
                                tokio::time::sleep(Duration::from_secs(delay)).await;
                                delay = (delay * 2).min(30);
                            }
                        });
                    }
                    stop.cancelled().await;
                    tokio::time::sleep(Duration::from_millis(500)).await;
                })
            });
            let _ = tx.send(result);
        })?;
    Ok(async move {
        let _guard = guard;
        rx.await??;
        Ok(())
    })
}

// Keep hyper's per-stream tasks inside the LocalSet used by the RPC system.
#[derive(Clone)]
struct LocalExecutor;
impl<F: Future<Output = ()> + 'static> hyper::rt::Executor<F> for LocalExecutor {
    fn execute(&self, future: F) {
        tokio::task::spawn_local(future);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn only_the_named_host_reaches_the_authenticated_router() {
        let app = Router::new().route(
            "/mcp",
            axum::routing::get(|headers: http::HeaderMap| async move {
                assert_eq!(headers["host"], "control.example");
                assert_eq!(headers["authorization"], "Bearer example");
                StatusCode::NO_CONTENT
            }),
        );
        for (host, expected) in [("control.example", 204), ("other.example", 404)] {
            let req = Request::builder()
                .uri(format!("https://{host}/mcp"))
                .header(
                    "cf-cloudflared-request-headers",
                    format!(
                        "{}:{};{}:{}",
                        B64.encode("Host"),
                        B64.encode("other.example"),
                        B64.encode("Authorization"),
                        B64.encode("Bearer example")
                    ),
                )
                .body(Body::empty())
                .unwrap();
            assert_eq!(
                origin(app.clone(), "control.example", req).await.status(),
                expected
            );
        }
        let bad = Request::builder()
            .uri("https://control.example/mcp")
            .header("cf-cloudflared-request-headers", "invalid")
            .body(Body::empty())
            .unwrap();
        assert_eq!(origin(app, "control.example", bad).await.status(), 400);
    }

    #[test]
    fn repeated_response_headers_survive_the_edge_envelope() {
        let mut response = StatusCode::UNAUTHORIZED.into_response();
        for v in ["a=1", "b=2"] {
            response
                .headers_mut()
                .append("set-cookie", HeaderValue::from_str(v).unwrap());
        }
        let response = origin_response(response);
        assert_eq!(response.status(), 401);
        assert_eq!(
            response.headers()["cf-cloudflared-response-headers"],
            "c2V0LWNvb2tpZQ:YT0x;c2V0LWNvb2tpZQ:Yj0y"
        );
    }
    #[tokio::test]
    async fn rpc_tasks_run_on_the_local_executor() {
        use hyper::rt::Executor;
        tokio::task::LocalSet::new()
            .run_until(async {
                let (tx, rx) = tokio::sync::oneshot::channel();
                LocalExecutor.execute(async move {
                    tokio::task::spawn_local(async move {
                        let _ = tx.send(());
                    });
                });
                rx.await.unwrap();
            })
            .await;
    }
}
