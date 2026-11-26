# Connect Control through Cloudflare with OAuth

**Version requirement:** Automatic ChatGPT client identification requires a CIMD-enabled Control build. The earlier `3110490e` build supports only the manual fallback below; updated guidance alone does not enable CIMD.

Open **Settings → Provider → Cloudflare**. Control currently runs a remotely managed named Cloudflare tunnel with a configured public HTTPS hostname. For a temporary Android trial, use a dedicated named tunnel and remove it afterward as described below. Control does not currently create a Quick Tunnel URL automatically.

1. Create or select the dedicated remotely managed Cloudflared tunnel in your Cloudflare account and obtain its connector token. Paste it into **Cloudflare connector token** in Control. Control runs its own connector; do not run a second copy of the install command on the phone.
2. Publish your chosen hostname to the local service address shown in Control’s provider help. Leave the route path empty so `/mcp`, `/.well-known/*` and `/oauth/*` reach the same MCP listener. Set the origin HTTP Host Header to the loopback host and port shown there. Never expose the separate device-pairing listener.
3. In Control enter **Public HTTPS origin**, for example `https://control.example.com`, without a trailing slash, path, query, fragment or credentials. Select **Generate owner login key**, or enter an independent owner key with 32–256 non-space ASCII characters. Use a randomly generated key, not a password reused elsewhere.
4. Apply the changes and start a session. Editing/generating stays in the Settings draft until Apply. The displayed **MCP server URL (applied settings)** uses the committed public origin followed by `/mcp`.

## Connection details in Settings

Cloudflare Settings contains five fields in three groups:

| Group | Field | Use |
| --- | --- | --- |
| Enter manually | **Cloudflare connector token** | Editable and masked by default, with an eye control to reveal or hide it and Copy after reveal. |
| Enter manually | **Public HTTPS origin** | Editable public origin, with Copy. Changes remain a draft until Apply. |
| Generate in Control | **Owner login key** | Generate or replace in the draft, or enter an independent key manually; saved on Apply. Masked by default, with an eye control and Copy after reveal. Enter it only on your own hostname’s OAuth consent page. |
| Generate in Control | **Client token** | Generated in Control rather than typed manually, with an eye control, Copy after reveal and Generate/Regenerate. Used for local/static MCP access. |
| Read-only | **MCP server URL (applied settings)** | The committed public origin followed by `/mcp`, with Copy. Editing the origin draft does not change this URL until Apply. |

The manual OAuth client identity is explained in provider help and the compatibility guidance below; it is not a Settings field or Copy control. Automatic ChatGPT setup leaves its advanced client ID and client secret unset.

The separate **Client token** retains its local/static-MCP meaning. It is not used as the owner login key or as authentication to the Cloudflare OAuth endpoint. Credentials are not embedded in displayed URLs. Keep owner and connector keys private; do not put them in chat or logs.

## Add the ChatGPT plugin

Use the applied **MCP server URL** and **OAuth** in ChatGPT. Leave the advanced client ID and client secret unset: ChatGPT identifies its OAuth client automatically using a Client ID Metadata Document (CIMD). Control still requires the owner to sign in and approve; automatic client identification does not grant device or tool access.

Follow the [current ChatGPT custom MCP connection instructions](https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt) for your account/workspace’s plugin creation flow. On the authorization page at your own HTTPS hostname, enter the independent Owner login key and explicitly approve. Review/install the resulting plugin and select it in the chat. Do not send the owner key as an MCP Authorization bearer.

OpenAI recommends [CIMD for supported OAuth connections](https://developers.openai.com/plugins/build/auth#client-registration). ChatGPT uses an HTTPS metadata document URL as its client identity; the issuer-aware identity is `https://chatgpt.com/oauth/client.json`. Control’s automatic path is scoped to that ChatGPT identity, not arbitrary client metadata URLs. This path uses public-client authentication without a client secret and S256 PKCE. It does not use dynamic client registration (DCR).

### Manual compatibility fallback

For an older Control build or an explicitly manual connection, use the predefined public client ID `remote-control` and leave the client secret empty. This preserves the desktop Remote Control contract at source `4f9fcd3a6f76e400103ebbee6d4f72024318748c`; it is not the default for a CIMD-enabled ChatGPT connection. The OAuth scope remains `remote-control` in both paths. Both retain the exact callback `https://chatgpt.com/connector_platform_oauth_redirect`, resource binding, S256 PKCE and owner consent. Do not substitute a callback wildcard or use the owner key, connector token or separate Client token as a client secret.

If Cloudflare Access also protects the hostname, its policy must permit the selected client’s OAuth flow; it is an additional authentication layer, not a replacement for Control consent. See [Cloudflare route instructions](https://developers.cloudflare.com/tunnel/get-started/#publish-an-application).

## Temporary Android trial with a named tunnel

This route uses the existing Cloudflare fields and Android connector. It still needs a Cloudflare account and a domain on Cloudflare; “temporary” describes its intended lifetime, not automatic expiry. Create a separate tunnel and unused hostname for the trial using [Cloudflare’s named-tunnel setup](https://developers.cloudflare.com/tunnel/get-started/).

1. Obtain that tunnel’s connector token using [Cloudflare’s token instructions](https://developers.cloudflare.com/tunnel/reference/tunnel-tokens/). Paste only the token into Control. Control starts its bundled Android connector; do not install a desktop service on the phone.
2. Add a published application route for the trial hostname. Use the MCP Service URL and HTTP Host Header shown by **that app’s** provider help, and leave Path empty. The QA app uses different ports from production; do not copy production port values into its route. The hostname must reach the same listener for `/mcp`, `/.well-known/*` and `/oauth/*`.
3. In the trial app, enter the trial HTTPS origin and generate an independent Owner login key. Apply, Start, then use the applied MCP server URL and OAuth for a separate ChatGPT plugin connection. Complete owner consent, confirm tool discovery and perform a bounded read-only action. A healthy tunnel alone does not complete this trial.
4. Finish with Control’s normal **Stop**. Remove the trial plugin connection and the dedicated Cloudflare route, DNS record and tunnel. Check which trial resources remain; Stop does not delete remote resources or saved settings. If desired, use **Remove saved Cloudflare connection** in the stopped trial app to remove its local connection settings; that action does not delete the tunnel at Cloudflare.

For QA alongside an existing production connection, use the separate QA app and its own tunnel/hostname. Leave the production provider, credentials and live session unchanged. The current physical test retains the trial’s stopped configuration, as detailed below.

[Cloudflare Quick Tunnels](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/) instead generate a changing `trycloudflare.com` hostname without an account or domain. They do not support Server-Sent Events. Control’s current form and startup path do not implement that mode; entering a Quick Tunnel URL is not a substitute for a named-tunnel connector token. The named-tunnel trial above remains subject to actual Android/plugin qualification.

## Persistence and qualification

Control commits origin, owner key and connector changes through its existing stopped-session Apply transaction. Owner/origin changes select a new private OAuth state generation; old token-state files are preserved and never restored from settings backups. OAuth token state lives in app-private no-backup files and is managed by the native durable store. Corrupt/unsafe state fails startup instead of silently resetting authorization. Merely opening Settings does not create an owner key or change authentication. Owner-key replacement is a deliberate credential change on Apply.

A connected tunnel is not proof of a completed login or plugin connection. Actual acceptance requires the public OAuth consent flow, MCP initialization/discovery and an authorized bounded plugin tool invocation. Source tests do not replace that acceptance. Device execution and integration consent remain independently required.

The temporary qualification test requires no preexisting Cloudflare configuration. It stops the session through normal Stop and preserves preexisting credential records, but intentionally retains the newly applied Cloudflare credentials and configuration with the session STOPPED; it does not restore prior settings or automatically reset private storage. After the test, separately delete the dedicated temporary plugin and tunnel, and disclose any STOPPED Cloudflare configuration retained in Control.
