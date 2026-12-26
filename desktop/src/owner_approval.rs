//! Linux same-user approval channel. No HTTP endpoint, no bearer/source token,
//! no browser transaction identifier, and no access from another uid.
use crate::oauth::OAuthState;
use anyhow::{Context, ensure};
use serde::Deserialize;
use serde_json::json;
use std::os::unix::fs::{FileTypeExt, MetadataExt, PermissionsExt};
use std::{
    fs, io,
    path::{Path, PathBuf},
    sync::Arc,
    time::Duration,
};
use tokio::{
    io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader},
    net::{UnixListener, UnixStream},
    task::JoinHandle,
    time::timeout,
};

#[derive(Deserialize)]
#[serde(tag = "action", rename_all = "snake_case", deny_unknown_fields)]
enum Request {
    List {
        origin: String,
    },
    Decide {
        origin: String,
        id: String,
        code: String,
        approve: bool,
    },
    RevokeClient {
        origin: String,
        client: String,
        receipt: String,
    },
}

fn uid() -> u32 {
    unsafe { libc::geteuid() }
}
fn identity(path: &Path) -> io::Result<(u64, u64)> {
    let meta = fs::symlink_metadata(path)?;
    if !meta.file_type().is_socket() || meta.uid() != uid() {
        return Err(io::Error::new(
            io::ErrorKind::PermissionDenied,
            "invalid approval socket",
        ));
    }
    Ok((meta.dev(), meta.ino()))
}
fn socket_path(port: u16) -> anyhow::Result<PathBuf> {
    let root = PathBuf::from(format!("/run/user/{}", uid()));
    let meta = fs::symlink_metadata(&root)?;
    ensure!(
        meta.is_dir() && meta.uid() == uid() && meta.mode() & 0o077 == 0,
        "missing private runtime directory"
    );
    Ok(root.join(format!("control-owner-{port}.sock")))
}
fn remove_exact(path: &Path, expected: (u64, u64)) {
    if identity(path).ok() == Some(expected) {
        let _ = fs::remove_file(path);
    }
}
pub(crate) struct ApprovalService {
    task: JoinHandle<()>,
    path: PathBuf,
    identity: (u64, u64),
}
impl Drop for ApprovalService {
    fn drop(&mut self) {
        self.task.abort();
        remove_exact(&self.path, self.identity);
    }
}
pub(crate) async fn start(state: Arc<OAuthState>, port: u16) -> anyhow::Result<ApprovalService> {
    let path = socket_path(port)?;
    match identity(&path) {
        Ok(old) => match timeout(Duration::from_millis(250), UnixStream::connect(&path)).await {
            Ok(Err(error))
                if matches!(
                    error.kind(),
                    io::ErrorKind::ConnectionRefused | io::ErrorKind::NotFound
                ) =>
            {
                remove_exact(&path, old);
            }
            _ => anyhow::bail!("owner approval socket already in use"),
        },
        Err(error) if error.kind() == io::ErrorKind::NotFound => {}
        Err(error) => return Err(error.into()),
    }
    let listener = UnixListener::bind(&path)?;
    let owned = identity(&path)?;
    if let Err(error) = fs::set_permissions(&path, fs::Permissions::from_mode(0o600)) {
        remove_exact(&path, owned);
        return Err(error.into());
    }
    ensure!(identity(&path)? == owned, "approval socket changed");
    // Serial, bounded requests. A local application has no authority beyond
    // the same Unix user who already owns the private manual OAuth key.
    let task = tokio::spawn(async move {
        while let Ok((stream, _)) = listener.accept().await {
            let _ = timeout(Duration::from_secs(2), request(&state, stream)).await;
        }
    });
    Ok(ApprovalService {
        task,
        path,
        identity: owned,
    })
}
async fn request(state: &OAuthState, mut stream: UnixStream) -> anyhow::Result<()> {
    ensure!(stream.peer_cred()?.uid() == uid(), "different local user");
    let mut bytes = Vec::new();
    {
        let mut read = BufReader::new((&mut stream).take(4097));
        read.read_until(b'\n', &mut bytes).await?;
    }
    ensure!(
        !bytes.is_empty() && bytes.len() <= 4096 && bytes.ends_with(b"\n"),
        "invalid local request"
    );
    let request: Request = serde_json::from_slice(&bytes).context("invalid local request")?;
    let response = match request {
        Request::List { origin } if state.owner_origin() == origin => {
            json!({"ok":true,"origin":origin,"reviews":state.owner_reviews(),"clients":state.owner_clients()})
        }
        Request::Decide {
            origin,
            id,
            code,
            approve,
        } if state.owner_origin() == origin
            && id.len() == 43
            && code.len() == 8
            && id
                .bytes()
                .chain(code.bytes())
                .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-') =>
        {
            let accepted = state.owner_decide(&id, &code, approve);
            json!({"ok":accepted,"origin":origin,"reviews":state.owner_reviews(),"clients":state.owner_clients()})
        }
        Request::RevokeClient {
            origin,
            client,
            receipt,
        } if state.owner_origin() == origin
            && receipt.len() == 43
            && receipt
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-') =>
        {
            let accepted = state.owner_revoke(&client, &receipt);
            json!({"ok":accepted,"origin":origin,"reviews":state.owner_reviews(),"clients":state.owner_clients()})
        }
        _ => json!({"ok":false}),
    };
    let mut response = serde_json::to_vec(&response)?;
    ensure!(
        response.len() <= 1024 * 1024,
        "owner review response too large"
    );
    response.push(b'\n');
    stream.write_all(&response).await?;
    stream.shutdown().await?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::PermissionsExt;
    #[tokio::test]
    async fn same_uid_socket_lists_only_reviews_and_rejects_wrong_origin() {
        let tmp = tempfile::tempdir().unwrap();
        let key = tmp.path().join("owner.key");
        fs::write(&key, "1".repeat(64)).unwrap();
        fs::set_permissions(&key, fs::Permissions::from_mode(0o600)).unwrap();
        let state = OAuthState::new(
            crate::oauth::OAuthConfig {
                public_origin: "https://control.example.com".into(),
                owner_key_file: key,
                token_state_file: Some(tmp.path().join("tokens.json")),
                gemini_client: None,
            },
            "synthetic-key".into(),
        )
        .unwrap();
        for (origin, expected) in [
            ("https://control.example.com", true),
            ("https://wrong.example", false),
        ] {
            let (server, mut client) = UnixStream::pair().unwrap();
            let request_bytes =
                serde_json::to_vec(&json!({"action":"list","origin":origin})).unwrap();
            let actor = async {
                client.write_all(&request_bytes).await.unwrap();
                client.write_all(b"\n").await.unwrap();
                let mut response = Vec::new();
                client.read_to_end(&mut response).await.unwrap();
                let result: serde_json::Value = serde_json::from_slice(&response).unwrap();
                assert_eq!(result["ok"].as_bool(), Some(expected));
                assert!(
                    !String::from_utf8(response)
                        .unwrap()
                        .contains("synthetic-key")
                );
            };
            let (result, ()) = tokio::join!(request(&state, server), actor);
            result.unwrap();
        }
    }
}
