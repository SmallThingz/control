# Connect Control through Cloudflare with OAuth

**Version requirement:** Automatic ChatGPT client identification requires a CIMD-enabled Control build. The earlier `3110490e` build supports only the manual fallback below; updated guidance alone does not enable CIMD.

Open **Settings → Provider → Cloudflare**. Control uses a dedicated named Cloudflare tunnel with a stable public HTTPS hostname. A temporary qualification uses a dedicated named tunnel that is removed afterward; it is not an anonymous Quick Tunnel fallback.

1. Create or select the dedicated remotely managed Cloudflared tunnel in your Cloudflare account and obtain its connector token. Paste it into **Cloudflare connector token** in Control. Control runs its own connector; do not run a second copy of the install command on the phone.
2. Publish your chosen hostname to the local service address shown in Control’s provider help. Leave the route path empty so `/mcp`, `/.well-known/*` and `/oauth/*` reach the same MCP listener. Set the origin HTTP Host Header to the loopback host and port shown there. Never expose the separate device-pairing listener.
3. In Control enter **Public HTTPS origin**, for example `https://control.example.com`, without a trailing slash, path, query, fragment or credentials. Select **Generate owner login key**, or enter an independent owner key with 32–256 non-space ASCII characters. Use a randomly generated key, not a password reused elsewhere.
4. Apply the changes and start a session. Editing/generating stays in the Settings draft until Apply. The displayed **MCP server URL (applied settings)** uses the committed public origin followed by `/mcp`.

## Connection details in Settings

- **MCP server URL:** the actual applied public address, with Copy.
- **OAuth client ID (manual fallback):** `remote-control`, with Copy. Use this only for manual setup; leave the advanced client ID unset for automatic ChatGPT setup.
- **OAuth client secret:** not required for automatic ChatGPT setup or the predefined manual public client.
- **Owner login key:** masked by default, with Show/Hide, Copy after reveal and Generate/Replace. Enter this key only on your own hostname’s OAuth consent page. It is not a client secret, connector token, pairing credential or MCP bearer.
- **Cloudflare connector token:** independently masked, with Show/Hide and Copy after reveal.

The separate **Client token** retains its local/static-MCP meaning. It is not used as the owner login key or as authentication to the Cloudflare OAuth endpoint. Credentials are not embedded in displayed URLs. Keep owner and connector keys private; do not put them in chat or logs.

## Add the ChatGPT plugin

Use the applied **MCP server URL** and **OAuth** in ChatGPT. Leave the advanced client ID and client secret unset: ChatGPT identifies its OAuth client automatically using a Client ID Metadata Document (CIMD). Control still requires the owner to sign in and approve; automatic client identification does not grant device or tool access.

Follow the [current ChatGPT custom MCP connection instructions](https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt) for your account/workspace’s plugin creation flow. On the authorization page at your own HTTPS hostname, enter the independent Owner login key and explicitly approve. Review/install the resulting plugin and select it in the chat. Do not send the owner key as an MCP Authorization bearer.

OpenAI recommends [CIMD for supported OAuth connections](https://developers.openai.com/plugins/build/auth#client-registration). ChatGPT uses an HTTPS metadata document URL as its client identity; the issuer-aware identity is `https://chatgpt.com/oauth/client.json`. Control’s automatic path is scoped to that ChatGPT identity, not arbitrary client metadata URLs. This path uses public-client authentication without a client secret and S256 PKCE. It does not use dynamic client registration (DCR).

### Manual compatibility fallback

For an older Control build or an explicitly manual connection, use the predefined public client ID `remote-control` and leave the client secret empty. This preserves the desktop Remote Control contract at source `4f9fcd3a6f76e400103ebbee6d4f72024318748c`; it is not the default for a CIMD-enabled ChatGPT connection. The OAuth scope remains `remote-control` in both paths. Both retain the exact callback `https://chatgpt.com/connector_platform_oauth_redirect`, resource binding, S256 PKCE and owner consent. Do not substitute a callback wildcard or use the owner key, connector token or separate Client token as a client secret.

If Cloudflare Access also protects the hostname, its policy must permit the selected client’s OAuth flow; it is an additional authentication layer, not a replacement for Control consent. See [Cloudflare route instructions](https://developers.cloudflare.com/tunnel/get-started/#publish-an-application).

## Persistence and qualification

Control commits origin, owner key and connector changes through its existing stopped-session Apply transaction. Owner/origin changes select a new private OAuth state generation; old token-state files are preserved and never restored from settings backups. OAuth token state lives in app-private no-backup files and is managed by the native durable store. Corrupt/unsafe state fails startup instead of silently resetting authorization. Merely opening Settings does not create an owner key or change authentication. Owner-key replacement is a deliberate credential change on Apply.

A connected tunnel is not proof of a completed login or plugin connection. Actual acceptance requires the public OAuth consent flow, MCP initialization/discovery and an authorized bounded plugin tool invocation. Source tests do not replace that acceptance. Device execution and integration consent remain independently required.

The temporary qualification test requires no preexisting Cloudflare configuration. It stops the session through normal Stop and preserves preexisting credential records, but intentionally retains the newly applied Cloudflare credentials and configuration with the session STOPPED; it does not restore prior settings or automatically reset private storage. After the test, separately delete the dedicated temporary plugin and tunnel, and disclose any STOPPED Cloudflare configuration retained in Control.
