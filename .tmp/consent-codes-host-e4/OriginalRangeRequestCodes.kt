package dev.aicore.app.phone

/**
 * Disjoint ownership for the two provider-consent result handlers. PhoneActivity
 * dispatches approval before Settings; either handler consumes stale results in
 * its own range, so allocation and ownership must use the same partition.
 *
 * Other PhoneActivity consumers: browser files 0x2000..0x3fff, download directory
 * 5826, export/import 42/43; permission callbacks use 11/12/13 separately.
 * Keep both ranges within Android's low 16 bits and preserve their cycle sizes.
 */
internal object PhoneProviderConsentRequestCodes {
    private const val SETTINGS_PREFIX = 0x4000
    private const val SETTINGS_MASK = 0x3fff
    private const val APPROVAL_PREFIX = 0x6400
    private const val APPROVAL_MASK = 0x03ff

    fun settings(sequence: Int): Int = SETTINGS_PREFIX or (sequence and SETTINGS_MASK)
    fun approval(sequence: Int): Int = APPROVAL_PREFIX or (sequence and APPROVAL_MASK)

    fun isSettings(requestCode: Int): Boolean =
        (requestCode and SETTINGS_MASK.inv()) == SETTINGS_PREFIX

    fun isApproval(requestCode: Int): Boolean =
        (requestCode and APPROVAL_MASK.inv()) == APPROVAL_PREFIX
}
