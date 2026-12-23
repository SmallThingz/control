//! Network-free fixtures. Never call HttpsFetch::fetch or system DNS.
use super::*;
use reqwest::header::HeaderValue;
use serde_json::{Value, json};
use std::{
    collections::VecDeque,
    sync::{Mutex as StdMutex, atomic::AtomicUsize},
};

fn document() -> Value {
    json!({"client_id":CHATGPT_CLIENT_ID,"client_name":"ChatGPT","redirect_uris":[CALLBACK],
        "grant_types":["authorization_code","refresh_token","urn:ietf:params:oauth:grant-type:jwt-bearer"],
        "response_types":["code"],"token_endpoint_auth_method":"private_key_jwt",
        "token_endpoint_auth_methods_supported":["none","private_key_jwt"],
        "client_uri":"https://chatgpt.com/","logo_uri":"https://example.invalid/logo.png",
        "jwks_uri":"https://chatgpt.com/oauth/jwks.json"})
}
fn bytes(value: &Value) -> Vec<u8> {
    serde_json::to_vec(value).unwrap()
}
fn headers(cache: &str) -> HeaderMap {
    let mut h = HeaderMap::new();
    h.insert(
        CONTENT_TYPE,
        HeaderValue::from_static("application/json; charset=utf-8"),
    );
    h.insert(
        DATE,
        HeaderValue::from_str(&httpdate::fmt_http_date(SystemTime::now())).unwrap(),
    );
    h.insert(CACHE_CONTROL, HeaderValue::from_str(cache).unwrap());
    h
}
fn response(cache: &str) -> Response {
    Response {
        status: 200,
        headers: headers(cache),
        body: bytes(&document()),
        elapsed: Duration::ZERO,
    }
}
struct Queue {
    replies: StdMutex<VecDeque<Result<Response>>>,
    calls: AtomicUsize,
}
impl Fetch for Queue {
    fn fetch(&self) -> FetchFuture<'_> {
        self.calls.fetch_add(1, Ordering::SeqCst);
        let reply = self
            .replies
            .lock()
            .unwrap()
            .pop_front()
            .expect("unexpected fixture request");
        Box::pin(async move { reply })
    }
}
fn resolver(replies: Vec<Result<Response>>) -> (ClientResolver, Arc<Queue>) {
    let queue = Arc::new(Queue {
        replies: StdMutex::new(replies.into()),
        calls: AtomicUsize::new(0),
    });
    (
        ClientResolver {
            fetcher: queue.clone(),
            cache: Mutex::new(Cache::default()),
        },
        queue,
    )
}

#[test]
fn current_public_document_accepts_none_intersection_and_extra_advertised_grants() {
    let value = parse_document(&bytes(&document())).unwrap();
    assert_eq!(value.client_id, CHATGPT_CLIENT_ID);
    assert_eq!(value.redirect_uris, [CALLBACK]);
}

#[test]
fn plural_is_authoritative_and_singular_fallback_requires_plural_absent() {
    let mut d = document();
    d["token_endpoint_auth_methods_supported"] = json!(["private_key_jwt", "none"]);
    assert!(parse_document(&bytes(&d)).is_ok());
    for bad in [
        Value::Null,
        json!([]),
        json!(["private_key_jwt"]),
        json!("none"),
        json!(["none", 1]),
    ] {
        d["token_endpoint_auth_methods_supported"] = bad;
        d["token_endpoint_auth_method"] = json!("none");
        assert!(parse_document(&bytes(&d)).is_err());
    }
    d.as_object_mut()
        .unwrap()
        .remove("token_endpoint_auth_methods_supported");
    assert!(parse_document(&bytes(&d)).is_ok());
    d["token_endpoint_auth_method"] = json!("private_key_jwt");
    assert!(parse_document(&bytes(&d)).is_err());
    d.as_object_mut()
        .unwrap()
        .remove("token_endpoint_auth_method");
    assert!(parse_document(&bytes(&d)).is_err());
}

#[test]
fn identity_name_exact_callback_and_required_flow_metadata_are_not_inferred() {
    for (field, bad) in [
        (
            "client_id",
            json!("https://chatgpt.com/oauth/client.json?auth=none"),
        ),
        ("client_name", json!("")),
        ("client_name", json!("   ")),
        ("client_name", json!("n".repeat(129))),
        ("redirect_uris", json!([])),
        ("redirect_uris", json!([format!("{CALLBACK}/extra")])),
        ("redirect_uris", json!(["https://chatgpt.com/*"])),
        ("redirect_uris", json!([CALLBACK, "https://chatgpt.com/*"])),
        ("redirect_uris", json!([CALLBACK, "not-an-absolute-uri"])),
        ("grant_types", json!(["refresh_token"])),
        ("grant_types", json!("authorization_code")),
        ("response_types", json!(["token"])),
        ("response_types", json!([])),
    ] {
        let mut d = document();
        d[field] = bad;
        assert!(parse_document(&bytes(&d)).is_err(), "{field}");
    }
    let duplicate = format!(
        "{{\"client_id\":\"wrong\",{}",
        String::from_utf8(bytes(&document()))
            .unwrap()
            .trim_start_matches('{')
    );
    assert!(parse_document(duplicate.as_bytes()).is_err());
    assert!(parse_document(b"{").is_err());
    assert!(parse_document(&vec![b' '; MAX_BODY + 1]).is_err());
}

#[test]
fn friendly_name_and_other_valid_redirect_metadata_do_not_change_callback_policy() {
    let mut d = document();
    d["client_name"] = json!("ChatGPT by OpenAI");
    d["redirect_uris"] = json!([CALLBACK, "https://chatgpt.com/other-valid-callback"]);
    let resolved = parse_document(&bytes(&d)).unwrap();
    assert_eq!(resolved.client_id, CHATGPT_CLIENT_ID);
    assert_eq!(resolved.redirect_uris, [CALLBACK]);
    for invalid in [
        "http://localhost/callback",
        "https://chatgpt.com/callback#fragment",
        "https://user@chatgpt.com/callback",
        "https://chatgpt.com/*",
    ] {
        d["redirect_uris"] = json!([CALLBACK, invalid]);
        assert!(parse_document(&bytes(&d)).is_err());
    }
    d["redirect_uris"] = json!(["https://chatgpt.com/other-valid-callback"]);
    assert!(parse_document(&bytes(&d)).is_err());
}

#[tokio::test]
async fn unsupported_clients_do_not_trigger_fetch_or_downgrade() {
    let (r, q) = resolver(vec![]);
    for id in [
        "remote-control",
        "http://chatgpt.com/oauth/client.json",
        "https://127.0.0.1/client.json",
        "https://chatgpt.com/oauth/callback-id/client.json",
        "https://CHATGPT.com/oauth/client.json",
        "https://chatgpt.com/oauth/client.json#x",
        "https://chatgpt.com/oauth/client.json?x=y",
    ] {
        assert!(r.resolve(id).await.is_err());
    }
    assert_eq!(q.calls.load(Ordering::SeqCst), 0);
}

#[test]
fn rejects_private_reserved_mapped_and_mixed_dns_answers_before_connect() {
    for ip in [
        "0.0.0.0",
        "10.1.2.3",
        "100.64.0.1",
        "127.0.0.1",
        "169.254.169.254",
        "172.16.0.1",
        "192.168.1.1",
        "192.0.0.8",
        "192.0.2.1",
        "192.88.99.1",
        "198.18.0.1",
        "198.51.100.2",
        "203.0.113.1",
        "224.0.0.1",
        "240.1.2.3",
        "255.255.255.255",
        "::",
        "::1",
        "::ffff:127.0.0.1",
        "64:ff9b::7f00:1",
        "fc00::1",
        "fe80::1",
        "ff02::1",
        "2001::1",
        "2001:2::1",
        "2001:db8::1",
        "2002:7f00:1::1",
        "3fff::1",
    ] {
        assert!(!public_address(ip.parse().unwrap()), "{ip}");
    }
    let good: SocketAddr = "1.1.1.1:443".parse().unwrap();
    let v6: SocketAddr = "[2606:4700:4700::1111]:443".parse().unwrap();
    assert_eq!(pinned_addresses(vec![good, v6]).unwrap(), [good, v6]);
    assert!(pinned_addresses(vec![]).is_err());
    assert!(pinned_addresses(vec![good; MAX_ADDRESSES + 1]).is_err());
    assert!(pinned_addresses(vec![good, "127.0.0.1:443".parse().unwrap()]).is_err());
    assert!(pinned_addresses(vec!["1.1.1.1:80".parse().unwrap()]).is_err());
    let scoped = SocketAddr::V6(std::net::SocketAddrV6::new(
        "2606:4700::1".parse().unwrap(),
        443,
        0,
        2,
    ));
    assert!(pinned_addresses(vec![scoped]).is_err());
}

#[tokio::test]
async fn pinned_tls_request_keeps_fixed_hostname_and_contains_no_auth_or_cookies() {
    let pinned = pinned_addresses(vec!["1.1.1.1:443".parse().unwrap()]).unwrap();
    let client = pinned_client(&pinned).unwrap(); // Constructs only; no request sent.
    let request = client
        .get(CHATGPT_CLIENT_ID)
        .header(ACCEPT, "application/json")
        .header(ACCEPT_ENCODING, "identity")
        .build()
        .unwrap();
    assert_eq!(request.url().as_str(), CHATGPT_CLIENT_ID);
    assert_eq!(request.url().host_str(), Some(HOST));
    assert!(!request.headers().contains_key("authorization"));
    assert!(!request.headers().contains_key("cookie"));
    assert!(!request.headers().contains_key("proxy-authorization"));
}

#[tokio::test]
async fn redirect_status_and_untrusted_document_urls_never_trigger_followup_fetches() {
    let mut redirect = response("max-age=60");
    redirect.status = 302;
    redirect.headers.insert(
        "location",
        HeaderValue::from_static("http://127.0.0.1/private"),
    );
    let (r, q) = resolver(vec![Ok(redirect)]);
    assert!(r.resolve(CHATGPT_CLIENT_ID).await.is_err());
    assert_eq!(q.calls.load(Ordering::SeqCst), 1);
    let mut good = response("max-age=60");
    let mut d = document();
    d["jwks_uri"] = json!("http://127.0.0.1/private");
    d["logo_uri"] = json!("file:///private");
    d["client_uri"] = json!("http://169.254.169.254/");
    good.body = bytes(&d);
    let (r, q) = resolver(vec![Ok(good)]);
    assert!(r.resolve(CHATGPT_CLIENT_ID).await.is_ok());
    assert_eq!(q.calls.load(Ordering::SeqCst), 1);
}

#[tokio::test]
async fn invalid_status_media_encoding_body_and_length_fail_closed() {
    let mut cases = Vec::new();
    for code in [204, 301, 304, 404, 503] {
        let mut r = response("max-age=60");
        r.status = code;
        cases.push(r);
    }
    let mut r = response("max-age=60");
    r.headers
        .insert(CONTENT_TYPE, HeaderValue::from_static("text/html"));
    cases.push(r);
    let mut r = response("max-age=60");
    r.headers
        .insert(CONTENT_ENCODING, HeaderValue::from_static("gzip"));
    cases.push(r);
    let mut r = response("max-age=60");
    r.headers
        .insert(CONTENT_LENGTH, HeaderValue::from_static("65537"));
    cases.push(r);
    let mut r = response("max-age=60");
    r.headers
        .insert(CONTENT_LENGTH, HeaderValue::from_static("1"));
    cases.push(r);
    let mut r = response("max-age=60");
    r.body = vec![b' '; MAX_BODY + 1];
    cases.push(r);
    let mut r = response("max-age=60");
    r.headers
        .append(CONTENT_TYPE, HeaderValue::from_static("application/json"));
    cases.push(r);
    for reply in cases {
        let (r, _) = resolver(vec![Ok(reply)]);
        assert!(r.resolve(CHATGPT_CLIENT_ID).await.is_err());
    }
}

#[test]
fn cache_honors_age_date_elapsed_expiry_and_local_ceiling() {
    let now = SystemTime::UNIX_EPOCH + Duration::from_secs(1_700_000_000);
    let mut h = headers("max-age=100");
    h.insert(
        DATE,
        HeaderValue::from_str(&httpdate::fmt_http_date(now - Duration::from_secs(20))).unwrap(),
    );
    h.insert(AGE, HeaderValue::from_static("30"));
    assert_eq!(
        freshness(&h, Duration::from_secs(3), now),
        Duration::from_secs(67)
    );
    h.insert(CACHE_CONTROL, HeaderValue::from_static("max-age=999999"));
    assert_eq!(freshness(&h, Duration::ZERO, now), MAX_CACHE);
    h.remove(CACHE_CONTROL);
    h.remove(AGE);
    h.insert(
        EXPIRES,
        HeaderValue::from_str(&httpdate::fmt_http_date(now + Duration::from_secs(10))).unwrap(),
    );
    assert_eq!(
        freshness(&h, Duration::from_secs(2), now),
        Duration::from_secs(8)
    );
    h.insert(
        EXPIRES,
        HeaderValue::from_str(&httpdate::fmt_http_date(now - Duration::from_secs(5))).unwrap(),
    );
    assert_eq!(freshness(&h, Duration::ZERO, now), Duration::ZERO);
}

#[test]
fn no_store_no_cache_vary_private_and_malformed_cache_are_not_retained() {
    for control in [
        "no-store, max-age=60",
        "no-cache=\"date\", max-age=60",
        "private, max-age=60",
        "max-age=invalid",
        "max-age=60, max-age=60",
        "max-age=+60",
        "max-age=60, ?bad",
        "",
    ] {
        assert_eq!(
            freshness(&headers(control), Duration::ZERO, SystemTime::now()),
            Duration::ZERO
        );
    }
    for name in [VARY.as_str(), "set-cookie", "pragma"] {
        let mut h = headers("max-age=60");
        h.insert(
            reqwest::header::HeaderName::from_bytes(name.as_bytes()).unwrap(),
            HeaderValue::from_static("no-cache"),
        );
        assert_eq!(
            freshness(&h, Duration::ZERO, SystemTime::now()),
            Duration::ZERO
        );
    }
    let mut h = headers("max-age=60");
    h.insert(AGE, HeaderValue::from_static("not-seconds"));
    assert_eq!(
        freshness(&h, Duration::ZERO, SystemTime::now()),
        Duration::ZERO
    );
    h.remove(AGE);
    h.remove(DATE);
    assert_eq!(
        freshness(&h, Duration::ZERO, SystemTime::now()),
        Duration::ZERO
    );
}

#[tokio::test(start_paused = true)]
async fn fresh_entry_reused_then_expired_entry_refetched() {
    let (r, q) = resolver(vec![Ok(response("max-age=30")), Ok(response("max-age=30"))]);
    assert!(r.resolve(CHATGPT_CLIENT_ID).await.is_ok());
    assert!(r.resolve(CHATGPT_CLIENT_ID).await.is_ok());
    assert_eq!(q.calls.load(Ordering::SeqCst), 1);
    tokio::time::advance(Duration::from_secs(31)).await;
    assert!(r.resolve(CHATGPT_CLIENT_ID).await.is_ok());
    assert_eq!(q.calls.load(Ordering::SeqCst), 2);
}

#[tokio::test(start_paused = true)]
async fn no_store_is_not_cached_and_immediate_network_repeats_are_bounded() {
    let (r, q) = resolver(vec![Ok(response("no-store")), Ok(response("no-store"))]);
    assert!(r.resolve(CHATGPT_CLIENT_ID).await.is_ok());
    assert!(r.resolve(CHATGPT_CLIENT_ID).await.is_err());
    assert_eq!(q.calls.load(Ordering::SeqCst), 1);
    tokio::time::advance(FETCH_INTERVAL).await;
    assert!(r.resolve(CHATGPT_CLIENT_ID).await.is_ok());
    assert_eq!(q.calls.load(Ordering::SeqCst), 2);
}

#[tokio::test(start_paused = true)]
async fn refresh_failure_does_not_use_stale_metadata_or_cache_failure_as_success() {
    let (r, q) = resolver(vec![
        Ok(response("max-age=1")),
        Err(anyhow!("synthetic transport failure")),
    ]);
    assert!(r.resolve(CHATGPT_CLIENT_ID).await.is_ok());
    tokio::time::advance(FETCH_INTERVAL).await;
    assert!(r.resolve(CHATGPT_CLIENT_ID).await.is_err());
    assert!(r.cache.lock().await.entry.is_none());
    assert_eq!(q.calls.load(Ordering::SeqCst), 2);
}

struct Blocked {
    started: tokio::sync::Notify,
    release: tokio::sync::Notify,
}
impl Fetch for Blocked {
    fn fetch(&self) -> FetchFuture<'_> {
        Box::pin(async move {
            self.started.notify_one();
            self.release.notified().await;
            Ok(response("max-age=60"))
        })
    }
}
#[tokio::test]
async fn concurrent_resolve_fails_busy_without_queue_or_duplicate_network() {
    let fetch = Arc::new(Blocked {
        started: tokio::sync::Notify::new(),
        release: tokio::sync::Notify::new(),
    });
    let r = Arc::new(ClientResolver {
        fetcher: fetch.clone(),
        cache: Mutex::new(Cache::default()),
    });
    let first = {
        let r = r.clone();
        tokio::spawn(async move { r.resolve(CHATGPT_CLIENT_ID).await })
    };
    fetch.started.notified().await;
    assert!(r.resolve(CHATGPT_CLIENT_ID).await.is_err());
    fetch.release.notify_one();
    assert!(first.await.unwrap().is_ok());
}

#[tokio::test(start_paused = true)]
async fn total_fetch_deadline_returns_failure_and_releases_resolver_lock() {
    let fetch = Arc::new(Blocked {
        started: tokio::sync::Notify::new(),
        release: tokio::sync::Notify::new(),
    });
    let r = ClientResolver {
        fetcher: fetch,
        cache: Mutex::new(Cache::default()),
    };
    let started = Instant::now();
    assert!(r.resolve(CHATGPT_CLIENT_ID).await.is_err());
    assert_eq!(started.elapsed(), DEADLINE);
    assert!(r.cache.try_lock().is_ok());
}

#[tokio::test(start_paused = true)]
async fn integration_fixture_validates_real_schema_but_can_never_fall_back_to_network() {
    let r = ClientResolver::fixture();
    assert_eq!(
        r.resolve(CHATGPT_CLIENT_ID).await.unwrap().redirect_uris,
        [CALLBACK]
    );
    tokio::time::advance(MAX_CACHE).await;
    assert!(r.resolve(CHATGPT_CLIENT_ID).await.is_err());
}
