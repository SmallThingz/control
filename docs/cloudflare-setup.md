# Connect Control through Cloudflare with OAuth

In **Settings → Provider → Cloudflare**, choose **Named tunnel** to use a stable hostname on your Cloudflare domain, or **Temporary link** to get a short-lived address without signing in.

## Set up a named connection

1. Select **Named tunnel**, then **Sign in to Cloudflare**. Choose your account and domain on the Cloudflare page that opens. You can open that same sign-in link in a browser on your own computer if you're already signed in there. Leave setup running on the phone, then return to Control after authorizing. Control waits up to ten minutes. If it times out, close the dialog and start a fresh sign-in. This requires a Cloudflare account, a domain on Cloudflare and permission for the setup operations.
2. After sign-in, **Choose a connection** shows the authorized account and zone and automatically loads the first page of existing tunnels. No tunnel or create option is selected by default. Select a tunnel by name and use **Next page**, **Previous page**, or **Reload** as needed. **Continue** checks only the selected tunnel’s configuration and DNS. Review its address before choosing **Use this connection**. You can select **Create a new connection** and review its proposed address while the list is loading, if the account cannot list tunnels, or if the page limit is reached. If Cloudflare rejects the login, sign in again. Creating still requires confirmation. The form does not have a hostname editor.
3. Control creates the named tunnel, route and DNS record for a new connection, or adopts a compatible existing connection. Adoption checks the existing tunnel configuration rather than rewriting it. Incompatible connections are not changed. Control fills in the connector token and public origin and supplies an independent owner login key; an existing key is retained when the origin is unchanged. It runs its own Android connector; no separate desktop service or pasted install command is needed.
4. When **Connection details added. Apply your changes to use them.** appears, select **Apply changes**, then **Start**. Prepared connection details and generated keys remain a Settings draft until applied. Remote resources may already have been created during setup; discarding the draft does not delete them.

If you switch to **Temporary link** or another provider while reviewing a prepared Named connection, you can switch back before Apply to keep editing it. Applying the other route keeps your previously saved Named connection. To finish the prepared connection later, return to Named setup and select the existing tunnel.

The managed setup uses this app's MCP loopback endpoint for the named route. A compatible route must send `/mcp`, `/.well-known/*` and `/oauth/*` to that listener, with the corresponding loopback HTTP Host Header; it must not expose the separate device-pairing listener. The QA app uses different ports from production, so a production connection is not automatically compatible with QA.

## Connection details in Settings

Sign-in and tunnel selection fill in the named connection. Control shows the details together in Settings.

| Field | Where it comes from |
| --- | --- |
| **Cloudflare connector token** | Cloudflare issues this credential for the selected tunnel. Its reveal and copy controls are available in Settings. |
| **Public HTTPS origin** and **MCP server URL** | Control reads the published route and appends `/mcp` to the origin. Apply the connection before using the address. |
| **Owner login key** and **Client token** | Control supplies independent credentials. The client token is the bearer for local/static MCP. Normal Cloudflare OAuth uses approval on the phone. |
| **OAuth client ID** | Control generates a public fallback ID for the applied connection. Use it only if the client asks for an explicit ID. |

While stopped, **Rotate all fallback credentials** stages replacement Control credentials together. **Undo** discards the change. **Apply** switches the credentials and OAuth generation together. After applying, use the new bearer with local clients and the new client ID for manual OAuth connections. Cloudflare continues to own the connector token and tunnel address.

## Add the ChatGPT plugin for a named connection

After applying the named connection, use its **MCP server URL** and **OAuth** in ChatGPT. Leave the advanced client ID and client secret unset: ChatGPT identifies its OAuth client automatically using a Client ID Metadata Document (CIMD). You still add the plugin connection in ChatGPT yourself and complete consent; Control does not create or install it automatically. Control still requires the owner to review and approve the connection request on the phone; automatic client identification does not grant device or tool access.

Follow the [current ChatGPT custom MCP connection instructions](https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt) for your account/workspace’s plugin creation flow. Review and approve the connection request in Control on your phone; no manual Owner login key entry is required. Then return to the authorization page at your own HTTPS hostname and select **Continue**. Review/install the resulting plugin and select it in the chat. Do not send the owner key as an MCP Authorization bearer.

OpenAI recommends [CIMD for supported OAuth connections](https://developers.openai.com/plugins/build/auth#client-registration). ChatGPT uses an HTTPS metadata document URL as its client identity; the issuer-aware identity is `https://chatgpt.com/oauth/client.json`. Control’s automatic path is scoped to that ChatGPT identity, not arbitrary client metadata URLs. This path uses public-client authentication without a client secret and S256 PKCE. It does not use dynamic client registration (DCR).

### Manual OAuth client compatibility fallback

If your OAuth client requires an explicit client ID, copy **OAuth client ID** from Control and leave the client secret empty. This public client uses S256 PKCE, the exact ChatGPT callback, the selected resource and normal owner consent. A named connection retains its ID across restarts. Each new temporary connection has its own ID. Automatic ChatGPT setup leaves both advanced fields empty.

If Cloudflare Access also protects the hostname, its policy must permit the selected client’s OAuth flow; it is an additional authentication layer, not a replacement for Control consent. See [Cloudflare route instructions](https://developers.cloudflare.com/tunnel/get-started/#publish-an-application).

## Quick mode: Temporary link

1. Under **Tunnel type**, select **Temporary link**, select **Apply changes**, then **Start** a session. No Cloudflare account, domain or named-tunnel connector token is required.
2. When the temporary endpoint is ready, Settings shows the session’s **MCP server URL** and its **OAuth client ID** with copy actions. The address is a generated HTTPS `trycloudflare.com` origin followed by `/mcp`, not a saved named-connection field. Add the session address in ChatGPT Plugins and review the connection request in Control.
3. Use **Stop** to end the session. The link stops working when the session ends; the address changes each session. Copy the current session's address rather than reusing an earlier one.

If Cloudflare rate-limits creation (HTTP 429), wait before trying **Start** again. At that point Cloudflare has not issued a session URL, so there is no link to add to ChatGPT or tunnel to remove. If a QA run did receive a temporary URL, stop its connector when testing ends.

After an eligible app update or system restart, a recorded explicit background Start in Temporary link mode can open one new tunnel. Copy the new MCP server URL and current client ID from Settings and authorize the connection again. The previous address and OAuth authorization belong to the previous session. An older Start record without an explicit Quick mode binding requires a fresh Start.

[Cloudflare Quick Tunnels](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/) are for testing only, have a limit of 200 in-flight requests and do not support Server-Sent Events (SSE). Use a named tunnel with a stable hostname for an ongoing production connection. The implemented Quick mode does not establish compatibility with SSE-dependent transports or clients, or successful ChatGPT automation. Endpoint readiness still requires separate end-to-end qualification.

## Temporary Android trial with a named tunnel

A named trial still needs a Cloudflare account and domain; “temporary” describes its intended lifetime, not automatic expiry. Use the managed named setup above to create a dedicated trial connection, review its proposed address, Apply and Start, then use its MCP server URL and OAuth for a separate ChatGPT plugin connection. Complete owner consent, confirm tool discovery and perform a bounded read-only action. A healthy tunnel alone does not complete this trial.

Finish with Control's normal **Stop**. Separately remove the trial plugin connection and the dedicated Cloudflare route, DNS record and tunnel, checking which trial resources remain. **Remove saved Cloudflare connection**, confirmed with **Remove connection**, clears the stopped app's saved connection settings; it does not delete tunnels or DNS records or revoke the token at Cloudflare. Do not delete shared resources merely because the trial adopted them.

For QA alongside an existing production connection, use the separate QA app and its own compatible tunnel/hostname. Leave the production provider, credentials and live session unchanged. Interrupted or failed setup can leave remote resources; review them before creating another connection.

## Persistence and qualification

Control commits named origin, owner key and connector changes, and the selected tunnel mode, through its existing stopped-session Apply transaction. The Quick public address belongs to the live session rather than the saved named credentials. Named owner/origin changes select a new private OAuth state generation; old token-state files are preserved and never restored from settings backups. OAuth token state lives in app-private no-backup files and is managed by the native durable store. Corrupt/unsafe state fails startup instead of silently resetting authorization. Merely opening Settings does not create an owner key or change authentication. Owner-key replacement is a deliberate credential change on Apply.

A connected tunnel is not proof of a completed login or plugin connection. Actual acceptance requires the public OAuth consent flow, MCP initialization/discovery and an authorized bounded plugin tool invocation. Source tests do not replace that acceptance. No live Cloudflare-account setup or ChatGPT automation acceptance is established by this source-based documentation update. Device execution and integration consent remain independently required.

The historical manual-field temporary qualification test assumes no preexisting Cloudflare configuration. Its retained-state contract is to stop the session through normal Stop and preserve preexisting credential records while retaining the newly applied Cloudflare credentials and configuration with the session STOPPED; it does not restore prior settings or automatically reset private storage. Its manual-entry steps do not qualify the current managed form or Quick mode. After any separately authorized trial, remove its dedicated temporary plugin and remote resources and disclose any STOPPED Cloudflare configuration retained in Control.
