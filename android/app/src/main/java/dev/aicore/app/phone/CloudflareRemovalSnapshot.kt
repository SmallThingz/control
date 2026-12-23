package dev.aicore.app.phone

/** Private one-use confirmation identity, including the OAuth generation. Never serialized. */
internal class CloudflareRemovalSnapshot(records: Map<String, ByteArray?>) : AutoCloseable {
    private val records = records.mapValues { it.value?.copyOf() }
    private var closed = false

    fun consume(current: Map<String, ByteArray?>): Boolean {
        if (closed) return false
        val matches = records.keys == current.keys && records.all { (name, expected) ->
            val actual = current[name]
            if (expected == null) actual == null else actual != null && expected.contentEquals(actual)
        }
        close()
        return matches
    }

    override fun close() {
        if (closed) return
        closed = true
        records.values.forEach { it?.fill(0) }
    }
}
