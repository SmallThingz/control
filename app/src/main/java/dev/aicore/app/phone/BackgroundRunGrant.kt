package dev.aicore.app.phone

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

internal data class BackgroundRunGrant(
    val id: UUID,
    val controller: UUID,
    val provider: TunnelProvider,
    val targets: Set<String>,
    val shizukuUid: Int?,
    val process: Int,
    val recordedAt: Long,
    val packageUpdatedAt: Long,
    val boot: Int,
    val appControlAdmitted: Boolean = false,
    val appControlRevoked: Boolean = false,
    val quick: Boolean = false,
) {
    init {
        require(!quick || provider == TunnelProvider.CLOUDFLARE)
        require(targets.isNotEmpty() && targets.all(targetNames::contains))
        require(if ("shizuku" in targets) shizukuUid == ROOT_UID || shizukuUid == ANDROID_SHELL_UID else shizukuUid == null)
        require(process > 0 && recordedAt > 0 && packageUpdatedAt > 0 && boot >= 0)
        require(!appControlAdmitted || !appControlRevoked)
        require(!(appControlAdmitted || appControlRevoked) || "android" in targets)
    }

    fun withAppControlAdmission(admitted: Boolean): BackgroundRunGrant? {
        if (admitted && appControlRevoked) return null
        return copy(appControlAdmitted = admitted, appControlRevoked = !admitted)
    }

    fun encode(): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeByte(if (quick) quickFormat else format)
            output.writeBoolean(true)
            output.writeLong(id.mostSignificantBits)
            output.writeLong(id.leastSignificantBits)
            output.writeLong(controller.mostSignificantBits)
            output.writeLong(controller.leastSignificantBits)
            output.writeUTF(provider.name)
            output.writeByte(targetNames.foldIndexed(0) { index, mask, target ->
                if (target in targets) mask or (1 shl index) else mask
            })
            output.writeInt(shizukuUid ?: -1)
            output.writeInt(process)
            output.writeLong(recordedAt)
            output.writeLong(packageUpdatedAt)
            output.writeInt(boot)
            output.writeByte(when {
                appControlRevoked -> 2
                appControlAdmitted -> 1
                else -> 0
            })
        }
        return bytes.toByteArray()
    }

    companion object {
        const val maxLength = 128
        private const val format = 4
        // Format 5 is the same payload explicitly bound to a Quick Start.
        private const val quickFormat = 5
        private val targetNames = listOf("android", "termux", "shizuku", "root")
        fun stopped(): ByteArray = byteArrayOf(format.toByte(), 0)

        fun decode(bytes: ByteArray): BackgroundRunGrant? {
            require(bytes.size <= maxLength)
            val input = DataInputStream(ByteArrayInputStream(bytes))
            val version = input.readUnsignedByte()
            require(version in 2..quickFormat)
            val state = input.readUnsignedByte()
            if (state == 0) {
                require(input.read() == -1)
                return null
            }
            require(state == 1)
            val id = UUID(input.readLong(), input.readLong())
            val controller = UUID(input.readLong(), input.readLong())
            val provider = TunnelProvider.valueOf(input.readUTF())
            val mask = input.readUnsignedByte()
            require(mask in 1 until (1 shl targetNames.size))
            val targets = targetNames.filterIndexed { index, _ -> (mask and (1 shl index)) != 0 }.toSet()
            val shizukuUid = input.readInt().takeUnless { it == -1 }
            val process = input.readInt()
            val recordedAt = input.readLong()
            val packageUpdatedAt = input.readLong()
            val boot = input.readInt()
            val appControl = when (version) {
                2 -> 0
                3 -> input.readUnsignedByte().also { require(it in 0..1) }
                else -> input.readUnsignedByte().also { require(it in 0..2) }
            }
            val result = BackgroundRunGrant(id, controller, provider, targets, shizukuUid, process,
                recordedAt, packageUpdatedAt, boot, appControlAdmitted = appControl == 1, appControlRevoked = appControl == 2, quick = version == quickFormat)
            require(input.read() == -1)
            return result
        }
    }
}

internal enum class BackgroundRecoveryOrigin { STICKY, BOOT, PACKAGE_REPLACED, FOREGROUND_VERIFIED_UPDATE }
internal enum class BackgroundPreviousExit {
    UNKNOWN, SYSTEM_INTERRUPTION, PACKAGE_UPDATED, LEGACY_PACKAGE_UPDATED, USER_STOP, PERMISSION_CHANGE
}

internal fun backgroundUserRequestedExit(sdk: Int, packageName: String, description: String?): BackgroundPreviousExit {
    // Android 11–13 reused USER_REQUESTED for a package install. Accept only AOSP's exact install
    // description for our package. Descriptions from other implementations are not stable.
    return if (sdk in 30..33 && description == "stop $packageName due to installPackageLI") {
        BackgroundPreviousExit.LEGACY_PACKAGE_UPDATED
    } else BackgroundPreviousExit.USER_STOP
}

internal fun BackgroundRunGrant.admitsRecovery(origin: BackgroundRecoveryOrigin, bootNow: Int, packageUpdatedNow: Long,
    packageStopped: Boolean, lastExit: BackgroundPreviousExit, revoke: (UUID) -> Unit): Boolean {
    if (packageStopped || lastExit == BackgroundPreviousExit.USER_STOP || lastExit == BackgroundPreviousExit.PERMISSION_CHANGE) {
        revoke(id)
        return false
    }
    val installedUpdate = lastExit == BackgroundPreviousExit.PACKAGE_UPDATED ||
        lastExit == BackgroundPreviousExit.LEGACY_PACKAGE_UPDATED
    if (lastExit == BackgroundPreviousExit.LEGACY_PACKAGE_UPDATED &&
        origin != BackgroundRecoveryOrigin.PACKAGE_REPLACED && origin != BackgroundRecoveryOrigin.FOREGROUND_VERIFIED_UPDATE) return false
    if (quick && origin == BackgroundRecoveryOrigin.STICKY && lastExit != BackgroundPreviousExit.SYSTEM_INTERRUPTION) return false
    return when (origin) {
        BackgroundRecoveryOrigin.STICKY -> bootNow == boot && packageUpdatedNow == packageUpdatedAt
        BackgroundRecoveryOrigin.BOOT -> bootNow > boot && packageUpdatedNow >= packageUpdatedAt
        BackgroundRecoveryOrigin.PACKAGE_REPLACED -> bootNow == boot && packageUpdatedNow > packageUpdatedAt
        BackgroundRecoveryOrigin.FOREGROUND_VERIFIED_UPDATE ->
            installedUpdate && bootNow == boot && packageUpdatedNow > packageUpdatedAt
    }
}

internal fun BackgroundRunGrant.matchesStop(expected: UUID): Boolean = id == expected

internal fun matchesBackgroundStop(expected: UUID, staged: UUID?, active: BackgroundRunGrant?,
    stored: (UUID) -> Boolean): Boolean = when {
    staged != null -> staged == expected
    active != null -> active.matchesStop(expected)
    else -> stored(expected)
}

internal fun backgroundGrantIsUnrevoked(id: UUID, persisted: String?) = id.toString() != persisted

internal fun persistBackgroundRevocation(writeTombstone: () -> Unit, removeGrant: () -> Unit,
    persistVeto: () -> Boolean): Boolean = runCatching(writeTombstone).isSuccess || runCatching(removeGrant).isSuccess ||
    runCatching(persistVeto).getOrDefault(false)
