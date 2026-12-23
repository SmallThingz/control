package app.smallthingz.mcp.android.v1;

import app.smallthingz.mcp.android.v1.IAndroidMcpCallback;

oneway interface IAndroidMcpProvider {
    void getAccess(IAndroidMcpCallback callback);
    void requestConsent(IAndroidMcpCallback callback);
    void rpc(String message, IAndroidMcpCallback callback);
    // Optional access-control v2. Existing transaction numbers above remain unchanged.
    void getAccessState(IAndroidMcpCallback callback);
    void revokeAccess(String throughRevision, IAndroidMcpCallback callback);
}
