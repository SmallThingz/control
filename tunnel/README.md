# control tunnel clients

ChatGPT and Cloudflare use a connector that forwards to the phone's authenticated loopback MCP listener. The Android launcher binds the connector's lifetime to the app process. The **Local** provider serves MCP directly on the configured phone address and port using the Client token. All three providers keep the device pairing listener on loopback.

### Investigating an Android disconnect

The `diagnostic` build uses its own application ID (`app.smallthingz.control.diagnostic`), Android UID, settings and listeners (28765/28766). It can be installed alongside Control. Each package records events for its own connectors. Production also emits these events after updating to a build containing them.

After a disconnect, use the affected package's numeric UID from `adb shell pm list packages -U` to read its recent events:

```sh
adb logcat -d -b main --uid="$control_uid" -v threadtime -s PhoneTunnel:I
```

Follow one app PID and `child_generation` at a time. `child-retrying` followed by `child-recovered` on the same generation records in-place recovery. `child-close` gives Control's reason for terminating a child. An `unrequested_exit` records the exit status observed by Control. Identifying an external killer requires separate Android evidence. The native launcher records its own PID before attempting exec and records errno if exec fails. For a changed app PID, correlate Android's process-exit record with the service lifecycle events. Logcat is a rolling buffer, so capture the interval promptly.

When logcat has rolled over, the affected app also keeps a short trace in its private device-protected no-backup directory under `control-diagnostics/`. Read `tunnel-previous.log` then `tunnel-current.log` for service and supervisor events. Read `launcher.previous.log` then `launcher.log` for native launches. Each file holds at most 16 KiB. Match wall-clock times and parent and child PIDs across the two sets. The trace contains fixed event names, process identifiers, and numeric outcomes. A missing record can mean the directory was unavailable, the writer was busy, or older records rotated out.

An `app-control-close` record gives the cross-app service phase, status, and reason it passed to the transport. For example, `screen_off` suspends UI access. Check the bridge and connector records at the same time to determine whether the background MCP connection also stopped.

## Standalone launcher

`rc-tunnel.mjs` is the native Node.js replacement for the former Python launcher.
Use Node.js 24 or newer on Linux (or Android with Node's `process.execve`
available), plus the system `flock` command with `--no-fork` support (util-linux).
The JavaScript uses only Node built-ins; no npm package, Python, or archive
command is required. Existing state remains under
`~/.local/share/rc-tunnel`, which must be owned by you with mode `0700`.

The standalone Linux installer retains its existing **v0.0.12** amd64/arm64
archive hashes. This pin is separate from the Android application client's pin
described below. Install from an already downloaded official release ZIP:

```sh
node tunnel/rc-tunnel.mjs install --archive /private/path/to/release.zip
```

Omit `--archive` to download the pinned official GitHub release. Both paths check
SHA-256 before extracting the runtime, LICENSE, NOTICE, dependency licenses, and
SPDX metadata. An existing installation is never overwritten.

Start the foreground runtime using your existing tunnel:

```sh
node tunnel/rc-tunnel.mjs run tunnel_YOUR_ID --wait-for-rc
node tunnel/rc-tunnel.mjs status
```

Run `status` in a second terminal. `run` prompts without echo for the separate
64-character lowercase hexadecimal MCP token and dedicated runtime key. For
noninteractive use, supply `RC_MCP_TOKEN` and `RC_RUNTIME_KEY` through a private
environment; credentials are passed to the runtime through environment references,
never command-line values. The runtime receives only `HOME`, `PATH`,
`SSL_CERT_FILE`, `SSL_CERT_DIR`, `TMPDIR`, and the two required credential variables.
The MCP bearer is applied to both ordinary and discovery requests.

`--wait-for-rc` prompts first, then waits up to three minutes for the local MCP
listener. `--upstream-port PORT` selects a dedicated IPv4 loopback forward instead
of the default `8766`. `--android-runtime /private/path/to/bundle` uses a bundle
produced by `build-android-runtime.sh`, checks ownership, write permissions,
executable mode, and `SHA256SUMS.txt`, and sets `GODEBUG=netdns=cgo`.

The launcher uses the same kernel `flock` on `run.lock` as the legacy launcher,
including while prompting and waiting. A short-lived `flock` helper acquires
the preparation descriptor's lock. For the final handoff, Node replaces itself
with `flock --no-fork`, which locks the same file before replacing itself with
the runtime. The PID, foreground signals, stdio, and runtime exit status are
preserved; there is no supervisor left behind.

Node closes its preparation descriptor during exec, so the final native helper
must reacquire the lock. If another launcher wins that handoff, this invocation
exits with status 75 without starting a second runtime. A conflict during initial
preparation reports that a runtime is already running and exits with status 1.
Native `flock` handles runtime exec failures, such as a non-executable file or
missing interpreter, without Node's fatal exec-error path. The kernel releases
the lock on any exit, including forced kill; no PID marker or stale-lock recovery
is needed. Keep the `run.lock` file in place so every launcher uses the same inode.
The health file is cleared before waiting/launching. `status` checks
only its literal loopback address, requires HTTP 200 from `/readyz` and `/metrics`,
and reports ready only after a positive control-plane poll timestamp.

Run the focused offline checks with no dependency install or live credentials:

```sh
node --test tunnel/rc-tunnel.test.mjs
```

Tests use temporary bundles, generated ZIP fixtures, injected connection/HTTP
responses, the system `flock`, and local inert executables. Lock checks cover
legacy/new acquisition in both orders and simultaneous contenders. Real process
checks exercise PID/stdio/signals, non-executable and missing-interpreter exec
failures, immediate unlock, and restart. They make no network or device calls.

## ChatGPT

The release client is OpenAI's runtime-only `tunnel-client-runtime` v0.0.21. Both pinned Android clients use Go 1.27.4 with explicit `GOEXPERIMENT=nodwarf5`, NDK 29.0.14206865, ARM64, cgo, and the native resolver. The experiment is part of binary identity even for stripped executables; relying on the build host's ambient setting changes the pinned hashes. `build-android-runtime.sh` downloads and verifies the pinned upstream source archive. Pass a bundle matching the packaging pin through `rcOpenAiRuntimeBundle`.

Matching those toolchain versions alone does not guarantee the same complete ELF
hash. Go build-ID inputs also depend on the compiler command/path. The cloud
rebuild on 2026-11-24 matched the installed pinned OpenAI client's executable
content but differed in its Go and GNU build-ID notes. Qualification reconstructed
the existing public artifact by transferring those two notes from the installed
APK, after verifying the original full binary hash and equality of every other
byte, then checked the reconstructed full binary against the unchanged packaging
pin. This is recovery of an existing pinned artifact, not a claim that the fresh
source build is byte-for-byte reproducible on arbitrary hosts. Preserve the build
environment or distribute the verified bundle; do not weaken the hash gate.

Use an existing private OpenAI tunnel attached to the intended ChatGPT workspace and a dedicated runtime key authorized to use it. Under **Settings → Tunnel**, select ChatGPT and save the tunnel ID, runtime key and optional organization ID. Use the separate MCP bearer from **Settings → Controller** to authenticate calls through the tunnel. control reports connected after the client records a successful control-plane poll. [OpenAI tunnel guide](https://developers.openai.com/api/docs/guides/secure-mcp-tunnels)

## Cloudflare

`build-android-cloudflared.sh` uses the pinned Cloudflare source and produces an ARM64 Android executable with its license and third-party notices. Package it with `rcCloudflareRuntimeBundle`. In the Cloudflare dashboard, route the desired private hostname to `http://127.0.0.1:8766`. Select Cloudflare in control and save the tunnel connector token. Use `Authorization: Bearer <MCP bearer>` when calling `/mcp` through that hostname. Keep the hostname access-controlled. [Cloudflare run parameters](https://developers.cloudflare.com/tunnel/reference/run-parameters/)
