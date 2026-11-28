# Connect Control through Cloudflare with OAuth

**Version requirement:** Automatic ChatGPT client identification requires a CIMD-enabled Control build. The earlier `3110490e` build supports only the manual OAuth client identity described below; updated guidance alone does not enable CIMD. That compatibility option is separate from configuring a Cloudflare connection.

Open **Settings → Provider → Cloudflare**. **Tunnel type** offers **Named tunnel** for a managed connection with a stable hostname on your Cloudflare domain, the option for ongoing production use, and **Temporary link** for an accountless Quick Tunnel used only for temporary testing. The current production source implements both paths. This document does not claim live Cloudflare-account or ChatGPT automation acceptance for either path.

## Set up a named connection

1. Select **Named tunnel**, then **Sign in to Cloudflare**. Complete the attended sign-in in your browser and choose your account and domain in Cloudflare. This requires a Cloudflare account, a domain on Cloudflare and permission for the setup operations.
2. In **Choose a connection**, select **Create a new connection**, then **Continue** to review the proposed address. To reuse a tunnel, choose **Browse existing connections**, use **Next page** or **Previous page** as needed, select a tunnel and choose **Continue**. Control checks that selected tunnel's configuration and DNS before showing its address for confirmation with **Use this connection**. A listed name is not a compatibility check. Creating a new connection does not require browsing the existing tunnels. The current form does not provide a hostname editor.
3. Control creates the named tunnel, route and DNS record for a new connection, or adopts a compatible existing connection. Adoption checks the existing tunnel configuration rather than rewriting it. Incompatible connections are not changed. Control fills in the connector token and public origin and supplies an independent owner login key; an existing key is retained when the origin is unchanged. It runs its own Android connector; no separate desktop service or pasted install command is needed.
4. When **Connection details added. Apply your changes to use them.** appears, select **Apply changes**, then **Start**. Prepared connection details and generated keys remain a Settings draft until applied. Remote resources may already have been created during setup; discarding the draft does not delete them.

The managed setup uses this app's MCP loopback endpoint for the named route. A compatible route must send `/mcp`, `/.well-known/*` and `/oauth/*` to that listener, with the corresponding loopback HTTP Host Header; it must not expose the separate device-pairing listener. The QA app uses different ports from production, so a production connection is not automatically compatible with QA.

## Connection details in Settings

Once named connection details are available, the managed form presents five fields in two groups. All five are non-editable text fields; generation, reveal and copy actions remain available as described below. There is no **Enter manually** group in this form.

| Group | Field | Use |
| --- | --- | --- |
| Generate in Control | **Owner login key** | Supplied by managed setup. **Generate owner login key** when empty or **Replace owner login key on Apply** stages a generated key. Masked by default, with reveal/hide and **Copy connection detail** after reveal. The current named connection flow uses approval in Control on your phone; no manual Owner login key entry is required. |
| Generate in Control | **Client token** | **Generate client token** or **Regenerate client token** stages a local/static MCP credential. Masked by default, with reveal/hide and **Copy client token** after reveal. |
| Read-only | **Cloudflare connector token** | Filled by setup; masked by default, with **Show connector token** / **Hide connector token** and **Copy connection detail** after reveal. |
| Read-only | **Public HTTPS origin** | Filled by setup, with **Copy connection detail**. |
| Read-only | **MCP server URL** | The currently displayed named origin followed by `/mcp`, with **Copy connection detail**. It can reflect prepared draft details before Apply; copying it does not commit or start the connection. |

The manual OAuth client identity is explained in the compatibility guidance below; it is not a Settings field or copy control. Automatic ChatGPT client identification leaves its advanced client ID and client secret unset. Historical instructions to paste the connector token, type the public origin or type an owner key do not apply to this managed form; there is no manual-entry fallback here.

The separate **Client token** retains its local/static-MCP meaning. It is not used as the owner login key or as authentication to the Cloudflare OAuth endpoint. Credentials are not embedded in displayed URLs. Keep owner and connector keys private; do not put them in chat or logs.

## Add the ChatGPT plugin for a named connection

After applying the named connection, use its **MCP server URL** and **OAuth** in ChatGPT. Leave the advanced client ID and client secret unset: ChatGPT identifies its OAuth client automatically using a Client ID Metadata Document (CIMD). You still add the plugin connection in ChatGPT yourself and complete consent; Control does not create or install it automatically. Control still requires the owner to review and approve the connection request on the phone; automatic client identification does not grant device or tool access.

Follow the [current ChatGPT custom MCP connection instructions](https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt) for your account/workspace’s plugin creation flow. Review and approve the connection request in Control on your phone; no manual Owner login key entry is required. Then return to the authorization page at your own HTTPS hostname and select **Continue**. Review/install the resulting plugin and select it in the chat. Do not send the owner key as an MCP Authorization bearer.

OpenAI recommends [CIMD for supported OAuth connections](https://developers.openai.com/plugins/build/auth#client-registration). ChatGPT uses an HTTPS metadata document URL as its client identity; the issuer-aware identity is `https://chatgpt.com/oauth/client.json`. Control’s automatic path is scoped to that ChatGPT identity, not arbitrary client metadata URLs. This path uses public-client authentication without a client secret and S256 PKCE. It does not use dynamic client registration (DCR).

### Manual OAuth client compatibility fallback

The current OAuth server still accepts the predefined public client ID `remote-control` with an empty client secret. Use it only for an explicitly manual OAuth connection or compatibility with an older build. This preserves the desktop Remote Control contract at source `4f9fcd3a6f76e400103ebbee6d4f72024318748c`; it is not the default for a CIMD-enabled ChatGPT connection and does not restore editable Cloudflare fields. The OAuth scope remains `remote-control` in both paths. Both retain the exact callback `https://chatgpt.com/connector_platform_oauth_redirect`, resource binding, S256 PKCE and owner consent. Do not substitute a callback wildcard or use the owner key, connector token or separate Client token as a client secret.

If Cloudflare Access also protects the hostname, its policy must permit the selected client’s OAuth flow; it is an additional authentication layer, not a replacement for Control consent. See [Cloudflare route instructions](https://developers.cloudflare.com/tunnel/get-started/#publish-an-application).

## Quick mode: Temporary link

1. Under **Tunnel type**, select **Temporary link**, select **Apply changes**, then **Start** a session. No Cloudflare account, domain or named-tunnel connector token is required.
2. When the temporary endpoint is ready, Settings displays the session's read-only **MCP server URL** with **Copy connection detail**. The address is a generated HTTPS `trycloudflare.com` origin followed by `/mcp`, not a saved named-connection field. Add the session address in ChatGPT Plugins and review the connection request in Control.
3. Use **Stop** to end the session. The link stops working when the session ends; the address changes each session. Copy the current session's address rather than reusing an earlier one.

[Cloudflare Quick Tunnels](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/) are for testing only, have a limit of 200 in-flight requests and do not support Server-Sent Events (SSE). Use a named tunnel with a stable hostname for an ongoing production connection. The implemented Quick mode does not establish compatibility with SSE-dependent transports or clients, or successful ChatGPT automation. Endpoint readiness still requires separate end-to-end qualification.

## Temporary Android trial with a named tunnel

A named trial still needs a Cloudflare account and domain; “temporary” describes its intended lifetime, not automatic expiry. Use the managed named setup above to create a dedicated trial connection, review its proposed address, Apply and Start, then use its MCP server URL and OAuth for a separate ChatGPT plugin connection. Complete owner consent, confirm tool discovery and perform a bounded read-only action. A healthy tunnel alone does not complete this trial.

Finish with Control's normal **Stop**. Separately remove the trial plugin connection and the dedicated Cloudflare route, DNS record and tunnel, checking which trial resources remain. **Remove saved Cloudflare connection**, confirmed with **Remove connection**, clears the stopped app's saved connection settings; it does not delete tunnels or DNS records or revoke the token at Cloudflare. Do not delete shared resources merely because the trial adopted them.

For QA alongside an existing production connection, use the separate QA app and its own compatible tunnel/hostname. Leave the production provider, credentials and live session unchanged. Interrupted or failed setup can leave remote resources; review them before creating another connection.

## Persistence and qualification

Control commits named origin, owner key and connector changes, and the selected tunnel mode, through its existing stopped-session Apply transaction. The Quick public address belongs to the live session rather than the saved named credentials. Named owner/origin changes select a new private OAuth state generation; old token-state files are preserved and never restored from settings backups. OAuth token state lives in app-private no-backup files and is managed by the native durable store. Corrupt/unsafe state fails startup instead of silently resetting authorization. Merely opening Settings does not create an owner key or change authentication. Owner-key replacement is a deliberate credential change on Apply.

A connected tunnel is not proof of a completed login or plugin connection. Actual acceptance requires the public OAuth consent flow, MCP initialization/discovery and an authorized bounded plugin tool invocation. Source tests do not replace that acceptance. No live Cloudflare-account setup or ChatGPT automation acceptance is established by this source-based documentation update. Device execution and integration consent remain independently required.

The historical manual-field temporary qualification test assumes no preexisting Cloudflare configuration. Its retained-state contract is to stop the session through normal Stop and preserve preexisting credential records while retaining the newly applied Cloudflare credentials and configuration with the session STOPPED; it does not restore prior settings or automatically reset private storage. Its manual-entry steps do not qualify the current managed form or Quick mode. After any separately authorized trial, remove its dedicated temporary plugin and remote resources and disclose any STOPPED Cloudflare configuration retained in Control.
