package dev.aicore.app.phone

import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/** Nonsecret provenance. A selected resource is ADOPTED, never owned merely by name. */
internal data class CloudflareSetupResource(
    val operationId: String,
    val accountId: String,
    val tunnelId: String,
    val zoneId: String?,
    val dnsRecordId: String?,
    val kind: Kind,
    val provenance: Provenance,
) {
    enum class Kind { TUNNEL, DNS_RECORD }
    enum class Provenance { CREATED, ADOPTED }
}

/** Integration commits this beside, not inside, the connector/owner credentials. */
internal data class CloudflareNamedBinding(
    val accountId: String,
    val tunnelId: String,
    val zoneId: String,
    val dnsRecordId: String,
    val publicOrigin: String,
    val setupEpoch: String,
    val configurationFingerprint: String,
    val resources: List<CloudflareSetupResource>,
)

/** The two Control-owned secrets in the Settings draft for a named connection. */
internal class CloudflareFallbackCredentials(val ownerKey: String, val clientBearer: String) {
    init {
        require(CloudflareOAuthConfig.validOwnerKey(ownerKey) && McpBearer.supplied(clientBearer) != null)
        require(ownerKey != clientBearer)
    }

    override fun toString() = "CloudflareFallbackCredentials([redacted])"

    companion object {
        private val random = SecureRandom()

        fun generate(): CloudflareFallbackCredentials {
            val bytes = ByteArray(32)
            return try {
                random.nextBytes(bytes)
                val owner = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
                random.nextBytes(bytes)
                CloudflareFallbackCredentials(owner, bytes.toHexString())
            } finally {
                bytes.fill(0)
            }
        }
    }
}

internal class CloudflarePreparedNamedSetup internal constructor(
    val binding: CloudflareNamedBinding,
    val connectorToken: CloudflareSecret,
) {
    private val fresh = CloudflareFallbackCredentials.generate()

    /** Retain the shared local controller and the owner of an existing same-origin grant. */
    fun fallbackForDraft(previous: CloudflareOAuthConfig?, existingClientBearer: String?): CloudflareFallbackCredentials =
        CloudflareFallbackCredentials(oauthForDraft(previous).ownerKey, existingClientBearer ?: fresh.clientBearer)

    fun oauthForDraft(previous: CloudflareOAuthConfig?): CloudflareOAuthConfig =
        previous?.takeIf { it.publicOrigin == binding.publicOrigin }
            ?: checkNotNull(CloudflareOAuthConfig.fromFields(binding.publicOrigin, fresh.ownerKey))
    fun oauthForCommit(previous: StoredCloudflareOAuth?): CloudflareOAuthConfig = oauthForDraft(previous?.config)
    override fun toString() = "CloudflarePreparedNamedSetup([credentials redacted])"
}

/** Required integration hook: persist nonsecret intent/returned IDs before advancing.
 * The normal setup owner supplies private durable storage; this implementation never
 * writes report files, settings backups, refresh credentials, or shared settings.
 */
internal fun interface CloudflareSetupJournal { fun record(event: CloudflareSetupEvent) }
internal sealed class CloudflareSetupEvent {
    data class Started(val operationId: String, val accountId: String, val zoneId: String, val hostname: String) : CloudflareSetupEvent()
    data class BeforeMutation(val operationId: String, val step: Step, val accountId: String,
        val tunnelId: String?, val zoneId: String) : CloudflareSetupEvent()
    data class Resource(val value: CloudflareSetupResource) : CloudflareSetupEvent()
    data class MutationUncertain(val operationId: String, val step: Step) : CloudflareSetupEvent()
    data class Prepared(val binding: CloudflareNamedBinding) : CloudflareSetupEvent()
    enum class Step { CREATE_TUNNEL, CONFIGURE_TUNNEL, CREATE_DNS }
}

internal sealed class CloudflareNamedSetupResult {
    class Ready(val value: CloudflarePreparedNamedSetup) : CloudflareNamedSetupResult()
    class Failed(val failure: CloudflareFailure, val operationId: String,
        val retainedResources: List<CloudflareSetupResource>, val uncertainStep: CloudflareSetupEvent.Step?) : CloudflareNamedSetupResult()
}

/** One worker-owned, concrete named-connection operation. The UI obtains choices
 * through CloudflareManagementClient, then explicitly invokes create or adopt.
 * Only this operation's successful create response permits tunnel configuration.
 * Existing tunnels are inspected and reused unchanged or rejected as incompatible.
 * No automatic cleanup/deletion: partial remote effects remain explicitly recorded.
 */
internal class CloudflareNamedSetup(
    private val api: CloudflareManagementClient,
    private val loopbackOrigin: String,
) {
    init { CloudflareManagementClient.requireLoopbackService(loopbackOrigin) }

    /** Resume one exact durable Prepared receipt without allocating an operation or
     * rewriting provenance. The UI owns fresh login, explicit selection, and rechecking
     * that the same receipt is still pending before offering/acknowledging normal Apply.
     * Every remote operation here is GET; missing DNS/configuration is never repaired.
     */
    fun resumePrepared(binding: CloudflareNamedBinding, calls: CloudflareRequestScope): CloudflareNamedSetupResult {
        return try {
            calls.check()
            val hostname = cloudflareResponse {
                require(binding.publicOrigin.startsWith("https://"))
                binding.publicOrigin.removePrefix("https://").also { require(cloudflareHostname(it)) }
            }
            val account = api.accounts(calls).singleOrNull { it.id == binding.accountId }
                ?: throw CloudflareFailure(CloudflareFailure.Kind.PERMISSION)
            val zone = api.zones(account, calls).singleOrNull { it.id == binding.zoneId && it.accountId == binding.accountId }
                ?: throw CloudflareFailure(CloudflareFailure.Kind.PERMISSION)
            cloudflareResponse { CloudflareManagementClient.requireHostnameInZone(zone, hostname) }
            val tunnel = api.tunnels(account, calls).singleOrNull { it.id == binding.tunnelId && it.remote }
                ?: throw CloudflareFailure(CloudflareFailure.Kind.INCOMPATIBLE)
            val config = api.configuration(tunnel, calls)
            if (!config.compatible(hostname, loopbackOrigin) || config.fingerprint() != binding.configurationFingerprint)
                throw CloudflareFailure(CloudflareFailure.Kind.INCOMPATIBLE)
            val dns = api.dns(zone, hostname, calls).singleOrNull()
            if (dns == null || dns.id != binding.dnsRecordId || dns.zoneId != binding.zoneId ||
                dns.hostname != hostname || dns.type != "CNAME" || !dns.proxied || dns.target != "${binding.tunnelId}.cfargotunnel.com")
                throw CloudflareFailure(CloudflareFailure.Kind.INCOMPATIBLE)
            val token = api.connectorToken(tunnel, calls)
            val prepared = CloudflarePreparedNamedSetup(binding, token)
            calls.check()
            CloudflareNamedSetupResult.Ready(prepared)
        } catch (failure: CloudflareFailure) {
            // This read-only attempt neither revises nor resolves the original receipt.
            CloudflareNamedSetupResult.Failed(failure, binding.setupEpoch, binding.resources, null)
        }
    }

    fun create(account: CloudflareAccount, zone: CloudflareZone, hostname: String, tunnelName: String,
        journal: CloudflareSetupJournal, calls: CloudflareRequestScope): CloudflareNamedSetupResult =
        operation(account, zone, hostname, journal, calls) { op ->
            // Avoid creating a tunnel when the requested publication is already occupied.
            if (api.dns(zone, hostname, calls).isNotEmpty()) throw CloudflareFailure(CloudflareFailure.Kind.CONFLICT)
            val created = op.mutate(CloudflareSetupEvent.Step.CREATE_TUNNEL, null) {
                api.createTunnel(account, tunnelName, calls)
            }
            op.retain(created.tunnel, null, CloudflareSetupResource.Provenance.CREATED)
            op.mutate(CloudflareSetupEvent.Step.CONFIGURE_TUNNEL, created.tunnel.id) {
                api.configureCreated(created, hostname, loopbackOrigin, calls)
            }
            val dns = op.mutate(CloudflareSetupEvent.Step.CREATE_DNS, created.tunnel.id) {
                api.createDns(zone, created.tunnel, hostname, calls)
            }
            op.retain(created.tunnel, dns, CloudflareSetupResource.Provenance.CREATED)
            op.finish(created.tunnel, dns)
        }

    fun adopt(reviewed: CloudflareInspectedChoice, journal: CloudflareSetupJournal,
        calls: CloudflareRequestScope): CloudflareNamedSetupResult {
        val (account, zone) = reviewed.selection
        val (selectedTunnel, hostname) = reviewed.choice
        return operation(account, zone, hostname, journal, calls) { op ->
            val tunnel = api.tunnels(account, calls).singleOrNull { it.id == selectedTunnel.id && it.remote }
                ?: throw CloudflareFailure(CloudflareFailure.Kind.INCOMPATIBLE)
            val dns = api.dns(zone, hostname, calls).singleOrNull()
            if (dns == null || dns.id != reviewed.dnsRecordId || dns.type != "CNAME" ||
                dns.target != "${tunnel.id}.cfargotunnel.com" || !dns.proxied)
                throw CloudflareFailure(CloudflareFailure.Kind.INCOMPATIBLE)
            op.retain(tunnel, null, CloudflareSetupResource.Provenance.ADOPTED)
            op.retain(tunnel, dns, CloudflareSetupResource.Provenance.ADOPTED)
            op.finish(tunnel, dns, reviewed.configurationFingerprint)
        }
    }

    private fun operation(account: CloudflareAccount, zone: CloudflareZone, hostname: String,
        journal: CloudflareSetupJournal, calls: CloudflareRequestScope,
        body: (Operation) -> CloudflarePreparedNamedSetup): CloudflareNamedSetupResult {
        require(zone.accountId == account.id)
        CloudflareManagementClient.requireHostnameInZone(zone, hostname)
        val op = Operation(UUID.randomUUID().toString(), account, zone, hostname, journal, calls)
        return try {
            calls.check()
            // OAuth enumerates its grant; CLI certificates verify only their bound zone.
            api.verifySelection(account, zone, calls)
            op.record(CloudflareSetupEvent.Started(op.id, account.id, zone.id, hostname))
            CloudflareNamedSetupResult.Ready(body(op))
        } catch (failure: CloudflareFailure) {
            CloudflareNamedSetupResult.Failed(failure, op.id, op.resources.toList(), op.uncertain)
        }
    }

    private inner class Operation(val id: String, val account: CloudflareAccount, val zone: CloudflareZone,
        val hostname: String, val journal: CloudflareSetupJournal, val calls: CloudflareRequestScope) {
        val resources = ArrayList<CloudflareSetupResource>()
        var uncertain: CloudflareSetupEvent.Step? = null
        fun record(event: CloudflareSetupEvent) {
            try { journal.record(event) }
            catch (_: Exception) { throw CloudflareFailure(CloudflareFailure.Kind.LOCAL_PERSISTENCE) }
        }
        fun <T> mutate(step: CloudflareSetupEvent.Step, tunnel: String?, body: () -> T): T {
            calls.check()
            record(CloudflareSetupEvent.BeforeMutation(id, step, account.id, tunnel, zone.id))
            return try { body() } catch (failure: CloudflareFailure) {
                if (failure.outcomeUnknown) {
                    uncertain = step
                    record(CloudflareSetupEvent.MutationUncertain(id, step))
                }
                throw failure
            }
        }
        fun retain(tunnel: CloudflareTunnel, dns: CloudflareDnsRecord?, provenance: CloudflareSetupResource.Provenance) {
            val resource = CloudflareSetupResource(id, account.id, tunnel.id,
                dns?.zoneId, dns?.id, if (dns == null) CloudflareSetupResource.Kind.TUNNEL else CloudflareSetupResource.Kind.DNS_RECORD, provenance)
            resources += resource // Preserve returned IDs even if the journal write itself fails.
            record(CloudflareSetupEvent.Resource(resource))
        }
        fun finish(tunnel: CloudflareTunnel, dns: CloudflareDnsRecord, reviewedFingerprint: String? = null): CloudflarePreparedNamedSetup {
            calls.check()
            val config = api.configuration(tunnel, calls)
            val fingerprint = config.fingerprint()
            if (!config.compatible(hostname, loopbackOrigin) || (reviewedFingerprint != null && fingerprint != reviewedFingerprint))
                throw CloudflareFailure(CloudflareFailure.Kind.INCOMPATIBLE)
            val token = api.connectorToken(tunnel, calls)
            val binding = CloudflareNamedBinding(account.id, tunnel.id, zone.id, dns.id,
                "https://$hostname", id, fingerprint, resources.toList())
            calls.check()
            record(CloudflareSetupEvent.Prepared(binding))
            // The journal can synchronously retire this setup owner. Its durable
            // receipt is not authority to publish a now-cancelled Ready result.
            calls.check()
            return CloudflarePreparedNamedSetup(binding, token)
        }
    }
}
