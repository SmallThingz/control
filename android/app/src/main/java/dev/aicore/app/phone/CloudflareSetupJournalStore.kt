package dev.aicore.app.phone

import android.content.Context
import android.system.Os
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.UUID

/** Prepared is a remote receipt. committed records a historical verified local credential join. */
internal data class CloudflareSetupJournalSnapshot(
    val owner: UUID,
    val recoveringOperationId: UUID?,
    val events: List<CloudflareSetupEvent>,
    val committed: Boolean,
    val abandoned: Boolean = false,
    val resolvedBy: UUID? = null,
) {
    val pending get() = !committed && !abandoned && resolvedBy == null
    val started get() = events.first() as CloudflareSetupEvent.Started
    val prepared get() = (events.lastOrNull() as? CloudflareSetupEvent.Prepared)?.binding
    // An intent alone does not prove whether a request was sent or accepted.
    val mutationIntents get() = events.filterIsInstance<CloudflareSetupEvent.BeforeMutation>()
    val uncertainSteps get() = events.filterIsInstance<CloudflareSetupEvent.MutationUncertain>().map { it.step }
    val resources get() = events.filterIsInstance<CloudflareSetupEvent.Resource>().map { it.value }
}

internal class CloudflareSetupJournalCapacityException : IOException("Setup journal requires explicit history reconciliation")

/**
 * One fixed, credential-protected no-backup ledger. No URL, credential, callback capability,
 * or error body is serialized: Prepared stores its fingerprint; its IDs and public hostname
 * come from the preceding receipts. No export hook or remote cleanup exists here.
 *
 * open does not reserve a slot until Started, so a cancelled login cannot strand an empty
 * operation. Every record rechecks ownership under the same process/file locks. Failed
 * writes throw to NamedSetup before it advances; the prior durable ledger is never reset.
 */
internal class CloudflareSetupJournalStore private constructor(
    private val directory: File,
    private val owner: UUID,
    private val recovery: UUID?,
    private var registered: Boolean,
) : CloudflareSetupJournal, AutoCloseable {
    private var closed = false

    /** Retire this callback owner without claiming anything about remote effects. */
    override fun close() { synchronized(processLock) { closed = true } }

    override fun record(event: CloudflareSetupEvent) = locked(directory) {
        check(!closed) { "Setup journal owner closed" }
        val history = read(directory)
        val index = history.indexOfFirst { it.owner == owner }
        val previous = history.getOrNull(index)
        check(previous != null || !registered) { "Setup journal owner retired" }
        check(previous == null || previous.pending) { "Setup journal owner retired" }
        if (previous?.events?.lastOrNull() == event) return@locked
        val next = if (previous == null) {
            admitNew(history, recovery)
            check(event is CloudflareSetupEvent.Started) { "Setup journal requires Started" }
            CloudflareSetupJournalSnapshot(owner, recovery, listOf(event), false)
        } else previous.copy(events = previous.events + event)
        validate(next, history.filterIndexed { i, _ -> i != index })
        val updated = history.toMutableList()
        if (index < 0) updated.add(next) else updated[index] = next
        registered = true
        write(directory, updated)
    }

    fun snapshot(): CloudflareSetupJournalSnapshot? = locked(directory) {
        read(directory).singleOrNull { it.owner == owner }
    }

    /** Explicitly finish a failed/cancelled preflight. Any mutation intent or returned ID forbids this. */
    fun abandonUnmutated() = locked(directory) {
        val history = read(directory)
        val index = history.indexOfFirst { it.owner == owner }
        check(index >= 0) { "No started setup to abandon" }
        val current = history[index]
        if (current.abandoned) return@locked
        check(current.pending && current.events.size == 1) { "Setup has remote-effect evidence" }
        write(directory, history.toMutableList().apply { this[index] = current.copy(abandoned = true) })
    }

    /**
     * The owner must verify the captured Apply generation and read actual committed provider,
     * mode, connector token, public origin and owner key against its captured prepared draft.
     * That check runs outside the journal lock, avoiding settings/journal lock inversion.
     * No credentials enter this API. The Boolean is a credential-commit attestation, not a
     * claim that settings persist a setup epoch, remote IDs, fingerprint or provenance.
     * preparedBinding must separately match the durable remote Prepared receipt exactly.
     * A complete matching Prepared ancestor is resolved by this historical credential join;
     * partial/uncertain ancestors remain pending. Later settings edits do not rewrite history.
     */
    fun acknowledgeCommitted(preparedBinding: CloudflareNamedBinding, verifyCommittedCredentials: () -> Boolean) {
        if (!verifyCommittedCredentials()) throw IOException("Setup credentials are not confirmed committed")
        locked(directory) {
            val history = read(directory)
            val index = history.indexOfFirst { it.owner == owner }
            check(index >= 0) { "Missing setup journal" }
            val current = history[index]
            check(current.prepared == preparedBinding) { "Prepared setup binding does not match receipt" }
            check(!current.abandoned && current.resolvedBy == null) { "Setup journal owner retired" }
            if (!current.committed) {
                val updated = history.toMutableList()
                updated[index] = current.copy(committed = true)
                val ancestorIndex = history.indexOfFirst { uuid(it.started.operationId) == current.recoveringOperationId }
                val ancestor = history.getOrNull(ancestorIndex)
                if (ancestor?.pending == true && ancestor.prepared?.let { sameRemoteBinding(it, preparedBinding) } == true)
                    updated[ancestorIndex] = ancestor.copy(resolvedBy = uuid(current.started.operationId))
                write(directory, updated)
            }
        }
    }

    companion object {
        private const val DIRECTORY = "cloudflare-setup"
        private const val RECORD = "journal"
        private const val MAGIC = 0x43464A31
        private const val VERSION = 1
        private const val MAX_BYTES = 64 * 1024
        private const val MAX_OPERATIONS = 8
        private const val MAX_EVENTS = 16
        private val processLock = Any()

        fun open(context: Context, owner: UUID, recoveringOperationId: UUID? = null): CloudflareSetupJournalStore {
            val directory = File(context.applicationContext.noBackupFilesDir, DIRECTORY)
            return locked(directory) {
                val history = read(directory)
                val existing = history.singleOrNull { it.owner == owner }
                if (existing == null) admitNew(history, recoveringOperationId)
                else check(recoveringOperationId == null || recoveringOperationId == existing.recoveringOperationId) {
                    "Setup recovery owner mismatch"
                }
                CloudflareSetupJournalStore(directory, owner, existing?.recoveringOperationId ?: recoveringOperationId, existing != null)
            }
        }

        /** Fresh login can inspect all receipts without creating or acknowledging an operation. */
        fun history(context: Context): List<CloudflareSetupJournalSnapshot> =
            locked(File(context.applicationContext.noBackupFilesDir, DIRECTORY)) { directory -> read(directory) }

        fun pending(context: Context) = history(context).filter { it.pending }

        /** Worker-side pre-open housekeeping. Keep every pending receipt and all of its
         * dependencies; prune the maximal safe resolved subset in the same locked write.
         * No automatic retry, acknowledgment, remote effect or pending eviction occurs.
         */
        fun pruneResolvedHistory(context: Context): Int =
            locked(File(context.applicationContext.noBackupFilesDir, DIRECTORY)) { directory ->
                val history = read(directory)
                val retained = history.filter { it.pending }.mapTo(HashSet()) { uuid(it.started.operationId) }
                do {
                    var changed = false
                    for (item in history) if (uuid(item.started.operationId) in retained) {
                        item.recoveringOperationId?.let { if (retained.add(it)) changed = true }
                        item.resolvedBy?.let { if (retained.add(it)) changed = true }
                    }
                } while (changed)
                val remaining = history.filter { uuid(it.started.operationId) in retained }
                val removed = history.size - remaining.size
                if (removed != 0) write(directory, remaining)
                removed
            }

        /** Explicit local housekeeping for resolved receipts; never evict pending evidence. */
        fun pruneResolved(context: Context, owners: Set<UUID>) {
            if (owners.isEmpty()) return
            locked(File(context.applicationContext.noBackupFilesDir, DIRECTORY)) { directory ->
                val history = read(directory)
                val removed = history.filter { it.owner in owners }
                check(removed.size == owners.size && removed.none { it.pending }) { "Only resolved setup receipts can be pruned" }
                val remaining = history.filterNot { it.owner in owners }
                val operations = removed.map { uuid(it.started.operationId) }.toSet()
                check(remaining.none { it.recoveringOperationId in operations || it.resolvedBy in operations }) { "Setup recovery still references this receipt" }
                write(directory, remaining)
            }
        }

        private fun admitNew(history: List<CloudflareSetupJournalSnapshot>, recovery: UUID?) {
            if (history.size >= MAX_OPERATIONS) throw CloudflareSetupJournalCapacityException()
            if (recovery != null) {
                val prior = history.singleOrNull { uuid(it.started.operationId) == recovery }
                check(prior != null && prior.pending && prior.resources.any { it.kind == CloudflareSetupResource.Kind.TUNNEL }) {
                    "Recovery requires an unresolved returned tunnel ID"
                }
            }
        }

        private fun validate(value: CloudflareSetupJournalSnapshot, history: List<CloudflareSetupJournalSnapshot>) {
            check(value.events.size in 1..MAX_EVENTS) { "Setup journal event limit" }
            val first = value.events.first() as? CloudflareSetupEvent.Started ?: error("Missing setup intent")
            uuid(first.operationId)
            check(cloudflareId(first.accountId) && cloudflareId(first.zoneId) && cloudflareHostname(first.hostname)) {
                "Invalid setup identity"
            }
            check(history.none { it.owner == value.owner || it.started.operationId == first.operationId }) { "Duplicate setup identity" }
            val prior = value.recoveringOperationId?.let { id ->
                history.singleOrNull { uuid(it.started.operationId) == id } ?: error("Missing setup recovery receipt")
            }
            if (prior != null) check(first.accountId == prior.started.accountId && first.zoneId == prior.started.zoneId &&
                first.hostname == prior.started.hostname) { "Setup recovery selection changed" }
            val retained = ArrayList<CloudflareSetupResource>()
            var intent: CloudflareSetupEvent.BeforeMutation? = null
            var terminal = false
            for (event in value.events.drop(1)) {
                check(!terminal) { "Setup journal has a terminal receipt" }
                when (event) {
                    is CloudflareSetupEvent.Started -> error("Setup already started")
                    is CloudflareSetupEvent.BeforeMutation -> {
                        check(prior == null) { "Recovery is read-only adoption" }
                        check(event.operationId == first.operationId && event.accountId == first.accountId &&
                            event.zoneId == first.zoneId) { "Mutation identity mismatch" }
                        when (event.step) {
                            CloudflareSetupEvent.Step.CREATE_TUNNEL -> check(event.tunnelId == null && retained.isEmpty())
                            CloudflareSetupEvent.Step.CONFIGURE_TUNNEL -> check(retained.any {
                                it.kind == CloudflareSetupResource.Kind.TUNNEL && it.tunnelId == event.tunnelId &&
                                    it.provenance == CloudflareSetupResource.Provenance.CREATED
                            })
                            CloudflareSetupEvent.Step.CREATE_DNS -> check(retained.any {
                                it.kind == CloudflareSetupResource.Kind.TUNNEL && it.tunnelId == event.tunnelId
                            })
                        }
                        intent = event
                    }
                    is CloudflareSetupEvent.Resource -> {
                        val resource = event.value
                        check(resource.operationId == first.operationId && resource.accountId == first.accountId &&
                            cloudflareTunnelId(resource.tunnelId)) { "Returned resource identity mismatch" }
                        check(retained.none { it.kind == resource.kind }) { "Duplicate returned resource" }
                        if (resource.kind == CloudflareSetupResource.Kind.TUNNEL) {
                            check(resource.zoneId == null && resource.dnsRecordId == null)
                            if (resource.provenance == CloudflareSetupResource.Provenance.CREATED)
                                check(intent?.step == CloudflareSetupEvent.Step.CREATE_TUNNEL)
                        } else {
                            check(resource.zoneId == first.zoneId && resource.dnsRecordId?.let(::cloudflareId) == true &&
                                retained.any { it.kind == CloudflareSetupResource.Kind.TUNNEL && it.tunnelId == resource.tunnelId })
                            if (resource.provenance == CloudflareSetupResource.Provenance.CREATED)
                                check(intent?.step == CloudflareSetupEvent.Step.CREATE_DNS && intent?.tunnelId == resource.tunnelId)
                        }
                        if (prior != null) check(resource.provenance == CloudflareSetupResource.Provenance.ADOPTED &&
                            prior.resources.any { it.kind == CloudflareSetupResource.Kind.TUNNEL && it.tunnelId == resource.tunnelId } &&
                            (resource.kind != CloudflareSetupResource.Kind.DNS_RECORD || prior.resources.filter {
                                it.kind == CloudflareSetupResource.Kind.DNS_RECORD
                            }.all { it.dnsRecordId == resource.dnsRecordId && it.zoneId == resource.zoneId })) {
                            "Recovery must retain the exact prior resource"
                        }
                        retained += resource
                    }
                    is CloudflareSetupEvent.MutationUncertain -> {
                        check(event.operationId == first.operationId && intent?.step == event.step)
                        terminal = true
                    }
                    is CloudflareSetupEvent.Prepared -> {
                        val binding = event.binding
                        check(binding.setupEpoch == first.operationId && binding.accountId == first.accountId &&
                            binding.zoneId == first.zoneId && binding.publicOrigin == "https://${first.hostname}" &&
                            binding.configurationFingerprint.matches(Regex("[0-9a-f]{64}")) && binding.resources == retained &&
                            retained.size == 2 && retained.any { it.kind == CloudflareSetupResource.Kind.TUNNEL && it.tunnelId == binding.tunnelId } &&
                            retained.any { it.kind == CloudflareSetupResource.Kind.DNS_RECORD && it.tunnelId == binding.tunnelId &&
                                it.dnsRecordId == binding.dnsRecordId }) { "Prepared binding does not match receipts" }
                        prior?.prepared?.let {
                            check(it.configurationFingerprint == binding.configurationFingerprint) { "Recovery configuration changed" }
                        }
                        terminal = true
                    }
                }
            }
            check(!value.committed || value.prepared != null) { "Unprepared setup cannot be committed" }
            check(!value.abandoned || value.events.size == 1) { "Remote effects cannot be abandoned" }
            check(listOf(value.committed, value.abandoned, value.resolvedBy != null).count { it } <= 1) { "Conflicting setup resolution" }
            check(value.resolvedBy == null || value.prepared != null) { "Uncertain setup cannot be resolved by a commit" }
        }

        private fun sameRemoteBinding(first: CloudflareNamedBinding, second: CloudflareNamedBinding): Boolean =
            first.accountId == second.accountId && first.tunnelId == second.tunnelId && first.zoneId == second.zoneId &&
                first.dnsRecordId == second.dnsRecordId && first.publicOrigin == second.publicOrigin &&
                first.configurationFingerprint == second.configurationFingerprint && first.resources.map {
                    it.copy(operationId = second.setupEpoch, provenance = CloudflareSetupResource.Provenance.ADOPTED)
                } == second.resources.map { it.copy(provenance = CloudflareSetupResource.Provenance.ADOPTED) }

        private fun uuid(value: String): UUID {
            check(cloudflareTunnelId(value)) { "Invalid setup operation ID" }
            return UUID.fromString(value)
        }

        private fun <T> locked(directory: File, block: (File) -> T): T = synchronized(processLock) {
            check(directory.isDirectory || directory.mkdirs()) { "Setup storage unavailable" }
            Os.chmod(directory.path, 448) // 0700; no backup/export uses this directory.
            RandomAccessFile(File(directory, "lock"), "rw").use { file ->
                Os.chmod(File(directory, "lock").path, 384)
                file.channel.lock().use { block(directory) }
            }
        }

        private fun read(directory: File): List<CloudflareSetupJournalSnapshot> {
            val file = File(directory, RECORD)
            if (!file.exists() && !File(file.path + ".bak").exists()) {
                check(!File(file.path + ".new").exists()) { "Interrupted setup journal requires reconciliation" }
                return emptyList()
            }
            val bytes = AtomicFile(file).openRead().use { readControlBytes(it, MAX_BYTES) }
            check(bytes.size >= 32) { "Incomplete setup journal" }
            val payload = bytes.copyOfRange(0, bytes.size - 32)
            check(MessageDigest.getInstance("SHA-256").digest(payload).contentEquals(bytes.copyOfRange(payload.size, bytes.size))) {
                "Invalid setup journal checksum"
            }
            return DataInputStream(ByteArrayInputStream(payload)).use { input ->
                check(input.readInt() == MAGIC && input.readInt() == VERSION) { "Unsupported setup journal" }
                val count = input.readInt().also { check(it in 0..MAX_OPERATIONS) }
                val history = ArrayList<CloudflareSetupJournalSnapshot>()
                repeat(count) {
                    val owner = UUID(input.readLong(), input.readLong())
                    val recovery = if (input.readBoolean()) UUID(input.readLong(), input.readLong()) else null
                    val committed = input.readBoolean()
                    val abandoned = input.readBoolean()
                    val resolvedBy = if (input.readBoolean()) UUID(input.readLong(), input.readLong()) else null
                    val eventCount = input.readInt().also { check(it in 1..MAX_EVENTS) }
                    val events = ArrayList<CloudflareSetupEvent>()
                    repeat(eventCount) { events += readEvent(input, events) }
                    val item = CloudflareSetupJournalSnapshot(owner, recovery, events.toList(), committed, abandoned, resolvedBy)
                    validate(item, history)
                    history += item
                }
                check(input.read() == -1) { "Trailing setup journal data" }
                for (item in history) item.resolvedBy?.let { resolved ->
                    val successor = history.singleOrNull { uuid(it.started.operationId) == resolved }
                    check(successor != null && successor.committed && successor.recoveringOperationId == uuid(item.started.operationId) &&
                        sameRemoteBinding(checkNotNull(item.prepared), checkNotNull(successor.prepared))) { "Invalid setup resolution link" }
                }
                history.toList()
            }
        }

        private fun write(directory: File, history: List<CloudflareSetupJournalSnapshot>) {
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use { output ->
                output.writeInt(MAGIC); output.writeInt(VERSION); output.writeInt(history.size)
                for (item in history) {
                    output.writeLong(item.owner.mostSignificantBits); output.writeLong(item.owner.leastSignificantBits)
                    output.writeBoolean(item.recoveringOperationId != null)
                    item.recoveringOperationId?.let { output.writeLong(it.mostSignificantBits); output.writeLong(it.leastSignificantBits) }
                    output.writeBoolean(item.committed); output.writeBoolean(item.abandoned)
                    output.writeBoolean(item.resolvedBy != null)
                    item.resolvedBy?.let { output.writeLong(it.mostSignificantBits); output.writeLong(it.leastSignificantBits) }
                    output.writeInt(item.events.size)
                    item.events.forEach { writeEvent(output, it) }
                }
            }
            val payload = buffer.toByteArray()
            val bytes = payload + MessageDigest.getInstance("SHA-256").digest(payload)
            check(bytes.size <= MAX_BYTES) { "Setup journal size limit" }
            val atomic = AtomicFile(File(directory, RECORD))
            val output = atomic.startWrite()
            try {
                output.write(bytes)
                output.fd.sync()
                atomic.finishWrite(output)
            } catch (failure: Exception) {
                atomic.failWrite(output)
                throw failure
            }
            Os.chmod(atomic.baseFile.path, 384)
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
            check(atomic.openRead().use { readControlBytes(it, MAX_BYTES) }.contentEquals(bytes)) { "Setup journal write was not retained" }
        }

        private fun writeEvent(out: DataOutputStream, event: CloudflareSetupEvent) {
            when (event) {
                is CloudflareSetupEvent.Started -> {
                    out.writeByte(0); out.writeUTF(event.operationId); out.writeUTF(event.accountId)
                    out.writeUTF(event.zoneId); out.writeUTF(event.hostname)
                }
                is CloudflareSetupEvent.BeforeMutation -> {
                    out.writeByte(1); out.writeByte(event.step.ordinal); out.writeUTF(event.tunnelId.orEmpty())
                }
                is CloudflareSetupEvent.Resource -> {
                    out.writeByte(2); out.writeByte(event.value.kind.ordinal); out.writeByte(event.value.provenance.ordinal)
                    out.writeUTF(event.value.tunnelId); out.writeUTF(event.value.zoneId.orEmpty()); out.writeUTF(event.value.dnsRecordId.orEmpty())
                }
                is CloudflareSetupEvent.MutationUncertain -> { out.writeByte(3); out.writeByte(event.step.ordinal) }
                is CloudflareSetupEvent.Prepared -> { out.writeByte(4); out.writeUTF(event.binding.configurationFingerprint) }
            }
        }

        private fun readEvent(input: DataInputStream, previous: List<CloudflareSetupEvent>): CloudflareSetupEvent {
            val type = input.readUnsignedByte()
            if (type == 0) return CloudflareSetupEvent.Started(input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF())
            val start = previous.firstOrNull() as? CloudflareSetupEvent.Started ?: error("Missing setup intent")
            return when (type) {
                1 -> CloudflareSetupEvent.BeforeMutation(start.operationId, enumValue(input, CloudflareSetupEvent.Step.entries),
                    start.accountId, input.readUTF().ifEmpty { null }, start.zoneId)
                2 -> {
                    val kind = enumValue(input, CloudflareSetupResource.Kind.entries)
                    val provenance = enumValue(input, CloudflareSetupResource.Provenance.entries)
                    CloudflareSetupEvent.Resource(CloudflareSetupResource(start.operationId, start.accountId, input.readUTF(),
                        input.readUTF().ifEmpty { null }, input.readUTF().ifEmpty { null }, kind, provenance))
                }
                3 -> CloudflareSetupEvent.MutationUncertain(start.operationId, enumValue(input, CloudflareSetupEvent.Step.entries))
                4 -> {
                    val resources = previous.filterIsInstance<CloudflareSetupEvent.Resource>().map { it.value }
                    val tunnel = resources.single { it.kind == CloudflareSetupResource.Kind.TUNNEL }
                    val dns = resources.single { it.kind == CloudflareSetupResource.Kind.DNS_RECORD }
                    CloudflareSetupEvent.Prepared(CloudflareNamedBinding(start.accountId, tunnel.tunnelId, start.zoneId,
                        checkNotNull(dns.dnsRecordId), "https://${start.hostname}", start.operationId, input.readUTF(), resources))
                }
                else -> error("Unknown setup journal event")
            }
        }

        private fun <T> enumValue(input: DataInputStream, entries: List<T>): T =
            entries.getOrNull(input.readUnsignedByte()) ?: error("Unknown setup journal enum")
    }
}
