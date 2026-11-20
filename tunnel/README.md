# Private `rc` tunnel

The launcher uses Python 3.8+ and OpenAI's runtime-only client. It forwards discovery and tool calls to Remote Control at `http://127.0.0.1:8766/mcp`. It prompts for the session's MCP bearer and the dedicated OpenAI runtime API key without echo. Automation may supply `RC_MCP_TOKEN` and `RC_RUNTIME_KEY` through a private process environment.

## On the phone with Termux

This path uses the phone's loopback interface and requires no ADB or USB. The runtime's Android compatibility still needs physical verification.

1. In Termux, install Python and CA certificates (`pkg install python ca-certificates`). Put `rc-tunnel.py` in your private Termux home. Run `python3 rc-tunnel.py install` once. Verify that `~/.local/share/rc-tunnel/0.0.12/tunnel-client-runtime --version` and its `run --help` command work on this device. If Termux has a CA bundle at `$PREFIX/etc/tls/cert.pem`, use `export SSL_CERT_FILE="$PREFIX/etc/tls/cert.pem"` for the Linux runtime.
2. In Remote Control choose **On this phone**, **Prepare MCP token**, then **Copy MCP token**. Switch to Termux while RC is still on its setup screen.
3. In Termux run `python3 rc-tunnel.py run --wait-for-rc "$RC_TUNNEL_ID"`. Paste the prepared bearer at the hidden MCP token prompt and enter the separate OpenAI runtime key at its own prompt. When prompted to return to RC, leave the Termux process running and switch back. Select **Start session** within three minutes. To keep the same bearer for later starts, first check **Remember this new controller on this phone**. If Android recreated the setup activity during the handoff, prepare a new bearer and restart the launcher.
4. Keep RC in the foreground for the session. Test a read-only tool from ChatGPT on another device while RC remains visible. **Stop and revoke session** ends the session. If you enable RC's background mode for the remembered local controller, it keeps the listener available between sessions. When changing bearers, restart the runtime with the matching credential. Use Ctrl-C in Termux when done with the runtime. On devices where the Android runtime cannot run, use the existing bridge flow below.

Enter credentials at the launcher's hidden prompts or through a private environment in Termux. Termux's verbose background command log can include the contents of the `RUN_COMMAND_STDIN` intent extra. [Termux command service](https://github.com/termux/termux-app/blob/v0.118.3/app/src/main/java/com/termux/app/RunCommandService.java) · [Command log formatting](https://github.com/termux/termux-app/blob/v0.118.3/termux-shared/src/main/java/com/termux/shared/models/ExecutionCommand.java)

## Existing bridge on a private network

On an authorized Linux host, start `phone-bridge` with fresh independent `RC_MCP_TOKEN` and `RC_PAIR_TOKEN` values as specified in the [bridge protocol](../native/bridge/PROTOCOL.md). Start the runtime on that same host with `python3 tunnel/rc-tunnel.py run "$RC_TUNNEL_ID"` and the matching MCP bearer. For a remote device, configure your existing private HTTPS reverse proxy to route `/phone/` to `127.0.0.1:8765`, preserving the authorization header. The Android device must be able to reach and trust that HTTPS origin. Keep the MCP listener on host loopback. In RC choose **Existing bridge**, enter that private HTTPS origin and the separate pairing token, then start the session. No app switch or ADB forward is needed. Use `python3 tunnel/rc-tunnel.py status` on the host to check readiness and a successful control-plane poll.

When the phone has a reachable listener between sessions, `status` reports `connected: false`. In **On this phone** mode with background mode off, stopping the session also closes the phone's MCP listener. A tunnel or USB forward that stays active can then report an unavailable upstream. An upstream error leaves the phone's state unknown to the remote caller.

## Linux host with a USB-connected Android phone

For a bearer generated on the host, keep it in a private channel. In Remote Control choose **On this phone**, **Use supplied MCP token**, and **Use token** after entering the fresh 64-character lowercase hexadecimal value. RC keeps the accepted bearer in memory for the next local session, with its value hidden in the setup and session screens. **Discard MCP token** clears it before starting.

For a trusted, already-authorized ADB host, choose **Allow ADB setup** in RC instead. Enter the visible setup code as `RC_SETUP_CODE` and stream the bearer from a private file containing exactly 64 lowercase hexadecimal characters with no newline:

```sh
adb -s "$RC_SERIAL" shell -T content write --user 0 \
    --uri "content://app.smallthingz.rc.adb-setup/prepare/$RC_SETUP_CODE" < "$RC_MCP_TOKEN_FILE"
```

Keep RC in the foreground. The offer accepts one write and expires after 30 seconds or when RC loses focus. Wait for **Token ready for the next local session** in RC, then select **Start session**.

Start the Remote Control app's local bridge and use **Test connection** on the phone. On the authorized ADB host, select that same device serial. Request a fresh host port from ADB with `tcp:0`. This also works when host ports 8765 and 8766 are occupied. The device-side MCP port stays 8766.

```sh
python3 tunnel/rc-tunnel.py install
RC_FORWARD_PORT=$(adb -s "$RC_SERIAL" forward --no-rebind tcp:0 tcp:8766) &&
adb forward --list | awk -v serial="$RC_SERIAL" -v port="tcp:$RC_FORWARD_PORT" \
    '$1 == serial && $2 == port && $3 == "tcp:8766" { found=1 } END { exit !found }' &&
python3 tunnel/rc-tunnel.py run --upstream-port "$RC_FORWARD_PORT" "$RC_TUNNEL_ID"
```

In a second terminal, run `python3 tunnel/rc-tunnel.py status`. This checks `/readyz` and the runtime's successful control-plane poll metric. Keep the first terminal running for plugin creation, discovery and use. To stop a foreground runtime, press Ctrl-C in its terminal. Remove the specific forward you created using `adb -s "$RC_SERIAL" forward --remove "tcp:$RC_FORWARD_PORT"` in the original terminal.

For a standalone RC bridge, set `RC_MCP_PORT` and `RC_PAIR_PORT` to two distinct available ports when starting `phone-bridge`. A successful bind by the new process establishes ownership of those sockets. Route the private device connection to its pairing port and pass its MCP port to `--upstream-port`. Both the optional readiness probe and MCP traffic use the selected port on `127.0.0.1`.

## OpenAI setup

1. In [Platform tunnel settings](https://platform.openai.com/settings/organization/tunnels), create a fresh `rc` tunnel under the intended Platform organization and associate the target ChatGPT workspace. The creator needs Tunnels Read + Manage.
2. Create a separate restricted runtime API key with Tunnels Read + Use in that organization. Supply the new tunnel ID above. Use Remote Control's **MCP token** for the other prompt. Its separate pairing token authenticates mobile clients on a different port.
3. In [ChatGPT Plugins](https://chatgpt.com/plugins), add a custom MCP server named `rc`, choose Tunnel, and select the new ID. The creator needs Tunnels Read + Use and permission to add custom MCP servers in the workspace. Select no per-user authentication when using Remote Control's service bearer supplied by the runtime. Review the displayed permissions and create the private plugin. Run a read-only phone tool from a new chat to verify the entire route. [OpenAI Secure MCP Tunnel guide](https://developers.openai.com/api/docs/guides/secure-mcp-tunnels)

## Runtime and Termux qualification

`install` selects OpenAI's pinned Linux amd64 or arm64 v0.0.12 ZIP, verifies its SHA-256, and installs the binary, license, notices and SBOM under `~/.local/share/rc-tunnel/0.0.12/`. An offline install accepts `install --archive /path/to/release.zip`. The runtime stays outside the APK. The launcher passes only selected environment settings to its child and uses its own state directory, runtime lock and ephemeral loopback health port. [Official runtime release](https://github.com/openai/tunnel-client/releases/tag/v0.0.12)

The upstream arm64 artifact is a static Linux AArch64 ELF. Android/Termux is not a release target in v0.0.12. `--version` and `run --help` exercise startup. End-to-end qualification additionally requires DNS, TLS, an authenticated control-plane poll, local discovery, and a ChatGPT call on the device.

### Android-native runtime candidate

On Linux x86-64 with Go 1.27.4 and Android NDK 29, set `ANDROID_NDK_HOME` to the NDK and build the pinned runtime source using `sh tunnel/build-android-runtime.sh build/rc-tunnel-android`. Copy the output directory into private Termux storage and keep the binary executable. Check `tunnel-client-runtime --version` and `tunnel-client-runtime run --help`, then use `rc-tunnel.py run --android-runtime PATH_TO_BUNDLE --wait-for-rc "$RC_TUNNEL_ID"`. The launcher verifies the bundle before asking for credentials. The binary links Android's resolver. Device and tunnel compatibility still require a physical test. [Upstream DNS guidance](https://github.com/openai/tunnel-client/blob/v0.0.21/docs/troubleshooting.md#dns-failures-and-android--termux)
