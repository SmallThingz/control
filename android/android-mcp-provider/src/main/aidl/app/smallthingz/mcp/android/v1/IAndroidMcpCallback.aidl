package app.smallthingz.mcp.android.v1;

import android.app.PendingIntent;

oneway interface IAndroidMcpCallback {
    void complete(int status, @nullable String message, in @nullable PendingIntent consent);
}
