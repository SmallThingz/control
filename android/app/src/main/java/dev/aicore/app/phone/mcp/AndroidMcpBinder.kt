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
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal class AndroidMcpBinder private constructor(
    private val provider: IAndroidMcpProvider,
    private val providerUid: Int,
    private val lifecycle: BindingLifecycle,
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

    fun access(admit: (() -> Unit) -> Unit): Boolean = checkedAccessState(admit).granted

    fun checkedAccessState(admit: (() -> Unit) -> Unit): AndroidMcpProtocol.AccessState {
        val state = accessState(admit)
        val granted = request(admit, provider::getAccess).requireAccess()
        if (state.granted != granted) throw AndroidMcpException("provider_denied")
        return state
    }

    /** Independent getAccess check after the provider has supplied a fully revoked v2 state. */
    fun accessAfterRevoke(admit: (() -> Unit) -> Unit): Boolean {
        val reply = request(admit, provider::getAccess)
        return try {
            reply.requireAccess()
        } catch (failure: AndroidMcpException) {
            if (failure.code != "provider_denied") throw failure
            false
        }
    }

    fun consent(admit: (() -> Unit) -> Unit): PendingIntent =
        request(admit, provider::requestConsent).consentIntent()

    fun accessState(admit: (() -> Unit) -> Unit): AndroidMcpProtocol.AccessState =
        AndroidMcpProtocol.accessState(request(admit, provider::getAccessState).rpcMessage())

    fun revokeAccess(throughRevision: Long, admit: (() -> Unit) -> Unit): AndroidMcpProtocol.AccessState =
        AndroidMcpProtocol.accessState(request(admit,
            { provider.revokeAccess(throughRevision.toString(), it) }, unknownAfterDispatch = true).rpcMessage())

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
                if (Binder.getCallingUid() == providerUid) {
                    lifecycle.complete(result, Reply(status, message, consent))
                }
            }
        }
        return dispatchAndAwait(result, admit, unknownAfterDispatch, lifecycle) { send(callback) }
    }

    /** One binding is terminal after disconnect/death; Android reconnects cannot revive its requests. */
    internal class BindingLifecycle {
        private val lock = Any()
        private val connected = CompletableFuture<IBinder>()
        private val pending = mutableSetOf<CompletableFuture<*>>()
        private var closed = false
        private var mutationDispatched = false
        private var deathLink: Pair<IBinder, IBinder.DeathRecipient>? = null

        fun connected(service: IBinder) = synchronized(lock) {
            if (!closed) connected.complete(service)
        }

        fun awaitService(): IBinder {
            val service = await(connected)
            checkOpen()
            val recipient = IBinder.DeathRecipient { close() }
            try {
                service.linkToDeath(recipient, 0)
            } catch (_: RemoteException) {
                close()
                throw AndroidMcpException("provider_unavailable")
            } catch (_: SecurityException) {
                close()
                throw AndroidMcpException("provider_unavailable")
            }
            val retained = synchronized(lock) {
                if (closed) false else {
                    deathLink = service to recipient
                    true
                }
            }
            if (!retained) {
                // A disconnect/death can arrive while linkToDeath is registering the recipient.
                unlink(service, recipient)
                throw AndroidMcpException("provider_unavailable")
            }
            return service
        }

        fun register(result: CompletableFuture<*>) = synchronized(lock) {
            checkOpen()
            pending.add(result)
        }

        fun checkOpen(unknownAfterDispatch: Boolean = false) = synchronized(lock) {
            if (closed) throw AndroidMcpException(
                if (unknownAfterDispatch) "provider_outcome_unknown" else "provider_unavailable",
            )
        }

        fun beginDispatch(unknownAfterDispatch: Boolean) = synchronized(lock) {
            checkOpen()
            mutationDispatched = mutationDispatched || unknownAfterDispatch
        }

        fun <T> complete(result: CompletableFuture<T>, reply: T): Boolean = synchronized(lock) {
            !closed && result in pending && result.complete(reply)
        }

        fun release(result: CompletableFuture<*>) = synchronized(lock) {
            pending.remove(result)
            result.cancel(false)
        }

        // Final success and closure share a boundary, so death cannot slip between them.
        fun finish() = close(requireSuccess = true)

        fun close() = close(requireSuccess = false)

        private fun close(requireSuccess: Boolean) {
            val link = synchronized(lock) {
                if (requireSuccess) checkOpen(mutationDispatched)
                if (closed) return
                closed = true
                connected.cancel(false)
                pending.forEach { it.cancel(false) }
                pending.clear()
                deathLink.also { deathLink = null }
            }
            if (link != null) unlink(link.first, link.second)
        }

        private fun unlink(service: IBinder, recipient: IBinder.DeathRecipient) {
            try {
                service.unlinkToDeath(recipient, 0)
            } catch (_: NoSuchElementException) {
                // Binder may have already removed the recipient after reporting death.
            }
        }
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
            val lifecycle = BindingLifecycle()
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    if (name == component) lifecycle.connected(service) else lifecycle.close()
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    lifecycle.close()
                }

                override fun onBindingDied(name: ComponentName) {
                    lifecycle.close()
                }

                override fun onNullBinding(name: ComponentName) {
                    lifecycle.close()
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
            try {
                if (!bound) throw AndroidMcpException("provider_unavailable")
                val service = lifecycle.awaitService()
                val provider = IAndroidMcpProvider.Stub.asInterface(service)
                val result = operation(AndroidMcpBinder(provider, providerUid, lifecycle))
                lifecycle.finish()
                return result
            } finally {
                lifecycle.close()
                if (bound) context.unbindService(connection)
            }
        }

        internal fun <T> dispatchAndAwait(
            result: CompletableFuture<T>,
            admit: (() -> Unit) -> Unit,
            unknownAfterDispatch: Boolean,
            lifecycle: BindingLifecycle = BindingLifecycle(),
            send: () -> Unit,
        ): T {
            var dispatched = false
            fun failureCode() = if (dispatched && unknownAfterDispatch) {
                "provider_outcome_unknown"
            } else {
                "provider_unavailable"
            }
            try {
                lifecycle.register(result)
                admit {
                    lifecycle.beginDispatch(unknownAfterDispatch)
                    // A Binder exception can occur after the provider accepts the call.
                    dispatched = true
                    send()
                }
                val reply = await(result, failureCode())
                lifecycle.checkOpen(dispatched && unknownAfterDispatch)
                return reply
            } catch (_: RemoteException) {
                throw AndroidMcpException(failureCode())
            } catch (_: SecurityException) {
                throw AndroidMcpException(failureCode())
            } finally {
                lifecycle.release(result)
            }
        }

        private fun <T> await(result: CompletableFuture<T>, failureCode: String = "provider_unavailable"): T {
            try {
                return result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                throw AndroidMcpException(failureCode)
            } catch (_: ExecutionException) {
                throw AndroidMcpException(failureCode)
            } catch (_: CancellationException) {
                throw AndroidMcpException(failureCode)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw AndroidMcpException(failureCode)
            }
        }
    }
}
