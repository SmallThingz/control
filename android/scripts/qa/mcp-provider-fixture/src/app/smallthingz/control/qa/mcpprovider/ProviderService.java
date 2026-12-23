package app.smallthingz.control.qa.mcpprovider;

import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import java.util.UUID;
import app.smallthingz.mcp.android.v1.IAndroidMcpCallback;
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider;

public abstract class ProviderService extends Service {
    static final String ACTION = "app.smallthingz.mcp.android.BIND_PROVIDER_V1";
    abstract String variant();

    private final IAndroidMcpProvider.Stub binder = new IAndroidMcpProvider.Stub() {
        @Override public void getAccess(IAndroidMcpCallback callback) { dispatch("access", null, callback); }
        @Override public void requestConsent(IAndroidMcpCallback callback) { dispatch("consent", null, callback); }
        @Override public void rpc(String message, IAndroidMcpCallback callback) { dispatch("rpc", message, callback); }
        @Override public void getAccessState(IAndroidMcpCallback callback) { dispatch("access_state", null, callback); }
        @Override public void revokeAccess(String throughRevision, IAndroidMcpCallback callback) {
            dispatch("revoke", throughRevision, callback);
        }
    };

    @Override public IBinder onBind(Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return null;
        FixtureState state = FixtureState.get(this);
        synchronized (state) { state.count(variant(), "bind"); }
        return binder;
    }

    private void dispatch(String operation, String message, IAndroidMcpCallback callback) {
        if (callback == null) return;
        final int callerUid = Binder.getCallingUid();
        final long identityToken = Binder.clearCallingIdentity();
        int status = GrantLedger.UNAVAILABLE;
        String response = null;
        PendingIntent consent = null;
        try {
            String caller = CallerIdentity.resolve(this, callerUid);
            if (caller == null) {
                status = GrantLedger.DENIED;
            } else {
                String variant = variant();
                FixtureState state = FixtureState.get(this);
                synchronized (state) {
                    state.requireAvailable(variant);
                    state.count(variant, operation);
                    GrantLedger ledger = state.ledger(variant);
                    switch (operation) {
                        case "access_state":
                            response = ledger.accessState(caller).message();
                            status = GrantLedger.OK;
                            break;
                        case "revoke":
                            long cutoff;
                            try {
                                cutoff = GrantLedger.parseRevision(message);
                            } catch (IllegalArgumentException invalidRevision) {
                                status = GrantLedger.DENIED;
                                break;
                            }
                            if (!ledger.revoke(caller, cutoff)) {
                                status = GrantLedger.DENIED;
                                break;
                            }
                            state.save(variant);
                            response = ledger.accessState(caller).message();
                            status = GrantLedger.OK;
                            break;
                        case "consent":
                            status = ledger.access(caller);
                            if (status == GrantLedger.CONSENT_REQUIRED) {
                                String token = UUID.randomUUID().toString();
                                long revision = ledger.begin(caller, token);
                                state.save(variant);
                                Intent intent = new Intent(this, ConsentActivity.class)
                                        .setData(new Uri.Builder().scheme("control-qa-consent")
                                                .authority(variant).appendPath(token).build())
                                        .putExtra("variant", variant).putExtra("token", token)
                                        .putExtra("revision", revision);
                                consent = PendingIntent.getActivity(this, 0, intent,
                                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
                                state.rememberConsent(variant, caller, consent);
                                status = GrantLedger.OK;
                            } else if (status == GrantLedger.OK) {
                                status = GrantLedger.DENIED; // The caller already has access.
                            }
                            break;
                        case "rpc":
                            status = ledger.access(caller);
                            if (status == GrantLedger.OK) {
                                response = FixtureProtocol.reply(message, variant, new FixtureProtocol.Counters() {
                                    public long generation() { return ledger.generation; }
                                    public long recordCall() {
                                        state.count(variant, "call");
                                        return state.countValue(variant, "call");
                                    }
                                });
                            }
                            break;
                        case "access":
                            status = ledger.access(caller);
                            break;
                    }
                }
            }
        } catch (Exception failure) {
            status = GrantLedger.UNAVAILABLE;
            response = null;
            consent = null;
        }
        try {
            callback.complete(status, response, consent);
        } catch (RemoteException disconnected) {
            // Never retry a callback or log request text/consent tokens.
        } finally { Binder.restoreCallingIdentity(identityToken); }
    }
}
