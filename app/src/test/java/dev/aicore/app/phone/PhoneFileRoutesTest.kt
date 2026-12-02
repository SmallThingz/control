package dev.aicore.app.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneFileRoutesTest {
    private val uid = 1010123
    private val termuxUid = uid + 1
    private val control = PhoneFileRoute("control", "/data/user/10/app.smallthingz.control/files")
    private val shared = PhoneFileRoute("shared", "/storage/emulated/10")
    private val termux = PhoneFileRoute("termux", "/data/user/10/com.termux/files/home")
    private val facts = PhoneFileRoutes(uid, control.root, shared.root, false, termuxUid, false)

    @Test fun storageStateConsultsOnlyTheApplicableAndroidPermission() {
        fun inapplicable(): Boolean = error("Unexpected platform permission query")
        for (granted in listOf(false, true)) {
            assertTrue(SharedFilesAccess.state(28, ::inapplicable, ::inapplicable) { granted } == granted)
            assertTrue(SharedFilesAccess.state(29, ::inapplicable, { true }) { granted } == granted)
            assertTrue(SharedFilesAccess.state(30, { granted }, ::inapplicable, ::inapplicable) == granted)
        }
        assertTrue(SharedFilesAccess.state(29, ::inapplicable, { false }, ::inapplicable) == null)
    }

    @Test fun appAndTermuxGrantsAreIndependentOfSharedStorage() {
        for (mutation in listOf(false, true)) {
            assertTrue(facts.permits(control, control.root + "/a", mutation, "android", uid))
            assertTrue(facts.permits(termux, termux.root + "/a", mutation, "termux", termuxUid))
            assertFalse(facts.permits(shared, shared.root + "/a", mutation, "android", uid))
            assertFalse(facts.copy(termuxUid = null).permits(termux, termux.root + "/a", mutation, "termux", termuxUid))
        }
    }

    @Test fun sharedAndRootRevocationAffectOnlyAdmittedRoutes() {
        val granted = facts.copy(allFiles = true, verifiedRoot = true)
        val path = shared.root + "/Android/media/photos/image"
        assertTrue(granted.permits(shared, path, false, "android", uid))
        assertTrue(granted.permits(shared, path, true, "root", 0))
        assertTrue(granted.permits(shared, path, true, "android", uid))
        assertFalse(granted.permits(shared, path, false, "root", 0))
        assertFalse(granted.copy(verifiedRoot = false).permits(shared, path, true, "root", 0))
        assertFalse(granted.copy(allFiles = false).permits(shared, path, true, "root", 0))
        assertFalse(granted.copy(mountedPrimary = null).permits(shared, path, true, "root", 0))
        assertTrue(granted.copy(allFiles = false).permits(control, control.root + "/a", true, "root", 0))
        assertFalse(granted.permits(termux, termux.root + "/a", true, "root", 0))
    }

    @Test fun explicitSharedPathsStillRequireCurrentUserStorageAdmission() {
        for (alias in listOf("/sdcard", "/storage/self/primary", "/storage/emulated/10", "/data/media/10")) {
            val resolved = facts.explicitDestination("a", alias + "/Download")!!
            assertTrue(resolved == PhoneFileDestination(shared.root + "/Download/a", shared))
            assertFalse(facts.permits(shared, resolved.path, true, "root", 0))
            assertTrue(facts.copy(verifiedRoot = true, allFiles = true).permits(shared, resolved.path, true, "root", 0))
        }
        assertTrue(facts.explicitDestination("/storage/emulated/0/DCIM/a", "/") == null)
        assertTrue(facts.explicitDestination(control.root + "/a", "/")?.route == control)
        assertTrue(facts.explicitDestination(termux.root + "/a", "/")?.route == termux)
        assertTrue(facts.explicitDestination("/storage/1234-5678/Download/a", "/") == null)
        assertTrue(facts.explicitDestination("/mnt/media_rw/1234-5678/a", "/") == null)
        val staging = "/data/local/tmp/control-update.apk"
        assertTrue(facts.explicitDestination(staging, "/") == PhoneFileDestination(staging, null))
    }

    @Test fun secondaryTermuxReadinessRequiresItsOwnHome() {
        assertTrue(termuxReadinessCwdPhase(0, "/data/user/10/com.termux/files/home", 10) == TermuxReadinessPhase.VERIFIED)
        for (wrong in listOf("/data/user/0/com.termux/files/home", TermuxWorkspace.directory)) {
            assertTrue(termuxReadinessCwdPhase(0, wrong, 10) == TermuxReadinessPhase.CWD_OTHER)
        }
    }

    @Test fun forgedScopesAndIdentitiesFailClosed() {
        val granted = facts.copy(allFiles = true, verifiedRoot = true)
        for (relative in listOf("AnDrOiD", "Android/data/pkg", "Android/obb", "Android/media2/a", "a/../b", "a//b", "./a")) {
            assertFalse(granted.permits(shared, shared.root + "/" + relative, false, "android", uid))
        }
        assertFalse(granted.permits(control, control.root + "2/a", false, "android", uid))
        assertFalse(granted.permits(control, control.root, true, "root", 0))
        assertFalse(granted.permits(shared, shared.root, false, "android", termuxUid))
        for (wrong in listOf(uid, 10124, 0)) {
            assertFalse(granted.copy(termuxUid = wrong).permits(termux, termux.root, false, "termux", wrong))
        }
        val diagnostic = PhoneFileRoute("control", "/data/user/10/app.smallthingz.control.diagnostic/files")
        assertTrue(granted.copy(filesRoot = diagnostic.root).permits(diagnostic, diagnostic.root, false, "android", uid))
        assertFalse(granted.permits(diagnostic, diagnostic.root, false, "android", uid))
    }
}
