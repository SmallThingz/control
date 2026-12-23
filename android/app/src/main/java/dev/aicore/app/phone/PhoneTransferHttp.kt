package dev.aicore.app.phone

import java.io.IOException
import java.io.InputStream
import javax.net.ssl.HttpsURLConnection

/** Own the HTTPS response while the binary transfer is active. */
internal class PhoneTransferHttp(private val abort: (() -> Unit) -> Unit) {
    private val lock = Any()
    private var cancelled = false
    private var connection: HttpsURLConnection? = null
    private var input: InputStream? = null

    fun <T> withConnection(connection: HttpsURLConnection, exchange: () -> T): T {
        if (!publish { this.connection = connection }) {
            abort(connection::disconnect)
            throw IOException("File transfer ended")
        }
        return try {
            exchange()
        } finally {
            val owned = synchronized(lock) {
                val stillOwned = this.connection === connection
                this.connection = null
                stillOwned
            }
            if (owned) connection.disconnect()
        }
    }

    fun <T> withInput(input: InputStream, read: (InputStream) -> T): T {
        if (!publish { this.input = input }) {
            abort(input::close)
            throw IOException("File transfer ended")
        }
        return try {
            read(input)
        } finally {
            val owned = synchronized(lock) {
                val stillOwned = this.input === input
                this.input = null
                stillOwned
            }
            if (owned) input.close()
        }
    }

    fun cancel() {
        val (connection, input) = synchronized(lock) {
            if (cancelled) return
            cancelled = true
            val resources = connection to input
            connection = null
            input = null
            resources
        }
        // Either operation may block on the provider. Start both independently.
        connection?.let { abort(it::disconnect) }
        input?.let { abort(it::close) }
    }

    private fun publish(resource: () -> Unit): Boolean = synchronized(lock) {
        if (cancelled) return false
        resource()
        true
    }
}
