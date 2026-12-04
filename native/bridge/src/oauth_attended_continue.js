"use strict";

const form = document.getElementById("approval");
const button = form.querySelector("button");
const statusMessage = document.getElementById("approval-status");
const approvalType = "application/vnd.control.oauth-approval+json";
const callbackBase = "https://chatgpt.com/connector_platform_oauth_redirect";

form.addEventListener("submit", async (event) => {
    event.preventDefault();
    if (button.disabled) return;
    button.disabled = true;
    statusMessage.textContent = "";

    try {
        const response = await fetch("/oauth/approve", {
            method: "POST",
            mode: "cors",
            credentials: "same-origin",
            redirect: "error",
            headers: { Accept: approvalType },
            body: new URLSearchParams(new FormData(form)),
        });
        if (!response.ok || response.headers.get("Content-Type") !== approvalType) {
            throw new Error();
        }
        const result = await response.json();
        if (result.status === "pending" && Object.keys(result).length === 1) {
            statusMessage.textContent = "Still waiting for your phone. After you respond there, choose Continue.";
            button.disabled = false;
            return;
        }

        // The literal prefix pins the HTTPS origin and path and excludes userinfo.
        if (Object.keys(result).length !== 2 || typeof result.callback !== "string" ||
            !result.callback.startsWith(callbackBase + "?") || result.callback.includes("#")) {
            throw new Error();
        }
        // Reject malformed percent escapes and UTF-8 before the forgiving query parser.
        decodeURIComponent(result.callback.slice(callbackBase.length + 1));
        const callback = new URL(result.callback);
        const query = callback.searchParams;
        const expectedResult = result.status === "allow"
            ? /^[A-Za-z0-9_-]{43}$/.test(query.get("code") ?? "")
            : result.status === "deny" && query.get("error") === "access_denied";
        // All three expected names must occur and these must be the only entries.
        if (!expectedResult || !query.get("state") || query.get("iss") !== location.origin ||
            Array.from(query).length !== 3) {
            throw new Error();
        }
        window.location.assign(callback.href);
    } catch {
        statusMessage.textContent = "Could not complete the connection. If you opened a newer approval tab, continue there. " +
            "Otherwise, return to ChatGPT and start the connection again.";
    }
});
