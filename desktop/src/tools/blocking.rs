//! Run filesystem jobs on Tokio's blocking pool, keeping network workers free.

use tokio_util::sync::CancellationToken;

use crate::types::ToolResult;

pub(super) async fn run(
    operation: impl FnOnce(CancellationToken) -> ToolResult + Send + 'static,
) -> ToolResult {
    let cancellation = CancellationToken::new();
    let _cancel_on_drop = cancellation.clone().drop_guard();
    match tokio::task::spawn_blocking(move || {
        // A cancelled job may still be queued in Tokio's blocking pool.
        if cancellation.is_cancelled() {
            return ToolResult::error("Filesystem operation cancelled");
        }
        operation(cancellation)
    })
    .await
    {
        Ok(result) => result,
        Err(error) => ToolResult::error(format!("Filesystem worker failed: {error}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    #[tokio::test(flavor = "current_thread")]
    async fn filesystem_worker_does_not_block_runtime() {
        let (release, wait) = std::sync::mpsc::channel();
        let (started, start) = tokio::sync::oneshot::channel();
        let task = tokio::spawn(run(move |_| {
            let _ = started.send(());
            // A bounded stand-in for slow storage, released by the async task.
            let released = wait.recv_timeout(Duration::from_secs(2)).is_ok();
            if released {
                ToolResult::text("released")
            } else {
                ToolResult::error("runtime blocked")
            }
        }));
        start.await.unwrap();
        tokio::time::sleep(Duration::from_millis(1)).await;
        release.send(()).unwrap();
        assert!(!task.await.unwrap().is_error);
    }

    #[test]
    fn blocking_pool_queue_cancellation_keeps_runtime_responsive() {
        use std::sync::{
            Arc,
            atomic::{AtomicBool, Ordering},
        };
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .max_blocking_threads(2)
            .build()
            .unwrap();
        let ran = Arc::new(AtomicBool::new(false));
        let worker_ran = ran.clone();
        runtime.block_on(async {
            let mut tasks = Vec::new();
            let mut releases = Vec::new();
            for _ in 0..2 {
                let (release, wait) = std::sync::mpsc::channel();
                let (started, start) = tokio::sync::oneshot::channel();
                tasks.push(tokio::spawn(run(move |_| {
                    let _ = started.send(());
                    if wait.recv_timeout(Duration::from_secs(2)).is_ok() {
                        ToolResult::text("released")
                    } else {
                        ToolResult::error("runtime blocked")
                    }
                })));
                start.await.unwrap();
                releases.push(release);
            }
            let queued = tokio::spawn(run(move |_| {
                worker_ran.store(true, Ordering::SeqCst);
                ToolResult::text("unexpected")
            }));
            // The queue waits asynchronously: unrelated runtime work still runs.
            tokio::time::sleep(Duration::from_millis(1)).await;
            assert!(!ran.load(Ordering::SeqCst));
            queued.abort();
            assert!(queued.await.unwrap_err().is_cancelled());
            for release in releases {
                release.send(()).unwrap();
            }
            for task in tasks {
                assert!(!task.await.unwrap().is_error);
            }
        });
        // Runtime shutdown drains blocking jobs, including the cancelled one.
        drop(runtime);
        assert!(!ran.load(Ordering::SeqCst));
    }

    #[tokio::test(flavor = "current_thread")]
    async fn dropping_caller_cancels_running_worker() {
        let (started, start) = tokio::sync::oneshot::channel();
        let (release, wait) = std::sync::mpsc::channel();
        let (finished, finish) = tokio::sync::oneshot::channel();
        let task = tokio::spawn(run(move |cancel| {
            let _ = started.send(());
            let _ = wait.recv_timeout(Duration::from_secs(2));
            let _ = finished.send(cancel.is_cancelled());
            ToolResult::text("finished")
        }));
        start.await.unwrap();
        task.abort();
        assert!(task.await.unwrap_err().is_cancelled());
        release.send(()).unwrap();
        assert!(finish.await.unwrap());
    }
}
