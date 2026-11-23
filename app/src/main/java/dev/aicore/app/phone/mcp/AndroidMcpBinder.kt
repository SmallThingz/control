package dev.aicore.app.phone.mcp

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import app.smallthingz.mcp.android.v1.IAndroidMcpCallback
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal class AndroidMcpBinder private constructor(
    private val provider: IAndroidMcpProvider,
    private val providerUid: Int,
) {
    class Reply(val status: Int, val message: String?, val consent: PendingIntent?) {
        fun requireSuccess() {
            if (status == AndroidMcpProtocol.OK) return
            if (message != null || consent != null) invalidReply()
            throw AndroidMcpException(
                when (status) {
                    AndroidMcpProtocol.CONSENT_REQUIRED, AndroidMcpProtocol.DENIED -> "provider_denied"
                    AndroidMcpProtocol.UNAVAILABLE -> "provider_unavailable"
                    else -> "provider_protocol_error"
                },
            )
        }

        fun requireAccess(): Boolean {
            if (message != null || consent != null) invalidReply()
            if (status == AndroidMcpProtocol.CONSENT_REQUIRED) return false
            requireSuccess()
            return true
        }

        fun consentIntent(): PendingIntent {
            requireSuccess()
            if (message != null) invalidReply()
            return consent ?: invalidReply()
        }

        fun rpcMessage(): String {
            requireSuccess()
            if (consent != null) invalidReply()
            return message ?: invalidReply()
        }

        private fun invalidReply(): Nothing = throw AndroidMcpException("provider_protocol_error")
    }

    fun access(admit: (() -> Unit) -> Unit): Boolean = request(admit, provider::getAccess).requireAccess()

    fun consent(admit: (() -> Unit) -> Unit): PendingIntent =
        request(admit, provider::requestConsent).consentIntent()

    fun rpc(message: String, admit: (() -> Unit) -> Unit, unknownAfterDispatch: Boolean = false): String =
        request(admit, { provider.rpc(message, it) }, unknownAfterDispatch).rpcMessage()

    private fun request(
        admit: (() -> Unit) -> Unit,
        send: (IAndroidMcpCallback) -> Unit,
        unknownAfterDispatch: Boolean = false,
    ): Reply {
        val result = CompletableFuture<Reply>()
        val callback = object : IAndroidMcpCallback.Stub() {
            override fun complete(status: Int, message: String?, consent: PendingIntent?) {
                if (Binder.getCallingUid() == providerUid) result.complete(Reply(status, message, consent))
            }
        }
        return dispatchAndAwait(result, admit, unknownAfterDispatch) { send(callback) }
    }

    companion object {
        private const val TIMEOUT_SECONDS = 5L

        fun <T> withProvider(
            context: Context,
            component: ComponentName,
            providerUid: Int,
            operation: (AndroidMcpBinder) -> T,
        ): T {
            check(Looper.myLooper() != Looper.getMainLooper()) {
                "Android MCP provider operations require a worker thread."
            }
            val binder = CompletableFuture<IBinder?>()
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    binder.complete(service.takeIf { name == component })
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    binder.complete(null)
                }

                override fun onBindingDied(name: ComponentName) {
                    binder.complete(null)
                }

                override fun onNullBinding(name: ComponentName) {
                    binder.complete(null)
                }
            }
            val bound = try {
                context.bindService(
                    Intent(AndroidMcpProtocol.DISCOVERY_ACTION).setComponent(component),
                    connection,
                    Context.BIND_AUTO_CREATE,
                )
            } catch (_: SecurityException) {
                false
            }
            if (!bound) throw AndroidMcpException("provider_unavailable")
            try {
                val service = await(binder) ?: throw AndroidMcpException("provider_unavailable")
                val provider = IAndroidMcpProvider.Stub.asInterface(service)
                return operation(AndroidMcpBinder(provider, providerUid))
            } finally {
                context.unbindService(connection)
            }
        }

        internal fun <T> dispatchAndAwait(
            result: CompletableFuture<T>,
            admit: (() -> Unit) -> Unit,
            unknownAfterDispatch: Boolean,
            send: () -> Unit,
        ): T {
            var dispatched = false
            fun failureCode() = if (dispatched && unknownAfterDispatch) {
                "provider_outcome_unknown"
            } else {
                "provider_unavailable"
            }
            try {
                admit {
                    // A Binder exception can occur after the provider accepts the call.
                    dispatched = true
                    send()
                }
                return await(result, failureCode())
            } catch (_: RemoteException) {
                throw AndroidMcpException(failureCode())
            } catch (_: SecurityException) {
                throw AndroidMcpException(failureCode())
            } finally {
                result.cancel(false)
            }
        }

        private fun <T> await(result: CompletableFuture<T>, failureCode: String = "provider_unavailable"): T {
            try {
                return result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                throw AndroidMcpException(failureCode)
            } catch (_: ExecutionException) {
                throw AndroidMcpException(failureCode)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw AndroidMcpException(failureCode)
            }
        }
    }
}
