# Connect Control through Cloudflare

Use **Settings → Provider → Cloudflare** in Control. The provider help button opens these instructions; they also appear during first connection setup. Cloudflare requires an account and a domain on Cloudflare to publish a hostname. [Cloudflare setup](https://developers.cloudflare.com/tunnel/get-started/)

## Set up the connection

1. In the Cloudflare dashboard, open **Networking → Tunnels**. Create or select a remotely managed Cloudflared tunnel. Open **Overview → Add a replica** and copy just the token from the installation command into Control’s **Cloudflare connector token** field. Control runs the connector; you do not need to run that installation command on the phone. [Tunnel tokens](https://developers.cloudflare.com/tunnel/reference/tunnel-tokens/)
2. In that tunnel, open **Routes → Add route → Published application**. Choose a hostname under your domain. Set **Service URL** to the local address displayed in Control’s provider help, leave **Path** empty, and save. The standard app displays `http://127.0.0.1:8766`; use the displayed value if your app differs. [Published application routes](https://developers.cloudflare.com/tunnel/get-started/#publish-an-application)
3. Apply the changes in Control and start a session. Reveal the **Client token** in Control’s Cloudflare settings.
4. In an MCP client that supports bearer authentication, use `https://your-hostname/mcp`, replacing `your-hostname` with the hostname you published. Use the **Client token** as the bearer token. If the client asks for an HTTP header instead, its name is `Authorization` and its value is `Bearer <Client token>`; replace the placeholder privately in the client’s credential settings.

The connector token lets Control connect to Cloudflare. The Client token lets your MCP client connect to Control. They are different credentials. Keep both private and out of URLs and chat messages. Keep Control’s connection running while using the client.

If your hostname also has a Cloudflare Access policy, the client must satisfy that policy as well as Control’s bearer authentication. An Access service token is a separate credential; it does not replace either Control token. Check that your client supports the policy’s authentication method. [Cloudflare Access service tokens](https://developers.cloudflare.com/cloudflare-one/access-controls/service-credentials/service-tokens/)

## Add a ChatGPT plugin

**The current Control Cloudflare endpoint cannot be added directly using its Client token.** Control requires that static bearer token on MCP requests and does not provide an OAuth sign-in flow. OpenAI’s documented custom MCP connection supports OAuth, no authentication, or their combination, and cannot present custom API keys. Selecting **No authentication** does not satisfy Control’s authentication requirement. This compatibility conclusion follows from Control’s current authentication and the [OpenAI authentication requirements](https://developers.openai.com/plugins/build/auth) and [custom MCP connection options](https://developers.openai.com/api/docs/guides/custom-mcp-server).

For a server with compatible authentication, the current ChatGPT web flow is:

1. Open **Plugins**, select **+**, then **Add custom MCP server**.
2. Enter a name. Under **Connection**, use **Server URL** for the public HTTPS MCP endpoint, including `/mcp`. Cloudflare hostnames use this URL option.
3. Configure the authentication that the server actually supports, review the warning, and select **Create as a plugin**.
4. Review the discovered tools, install the plugin, then start a new chat and use **@** to select it.

Availability depends on your account and workspace permissions. Follow the [current OpenAI connection instructions](https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt) if the options differ.

For Control’s built-in ChatGPT connection, select **ChatGPT** as the provider and follow its private tunnel help. In the plugin connection dialog, use **Tunnel** with the associated OpenAI Secure MCP Tunnel. A Cloudflare connector token is not an OpenAI tunnel ID. [OpenAI Secure MCP Tunnel](https://developers.openai.com/api/docs/guides/secure-mcp-tunnels)

Official instructions checked on 2026-11-25.
