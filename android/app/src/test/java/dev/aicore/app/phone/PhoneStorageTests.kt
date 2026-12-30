package dev.aicore.app.phone

import dev.aicore.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    @Test fun scopedFreshFactsMatchFullInventoryAcrossGrantAndIdentityChanges() {
        val targets = setOf("android","root","termux")
        val scopes=listOf(control,shared,termux,PhoneFileRoute("unknown",control.root))
        for (volume in listOf(null,java.io.File(shared.root),java.io.File("/storage/emulated/0")))
            for (granted in listOf(false,true,null))
                for (ready in listOf(false,true))
                    for (observedTermux in listOf(null,termuxUid,uid,10124,0))
                        for (root in listOf(false,true))
                            for (liveTargets in listOf(targets,setOf("android"),setOf("android","root"),setOf("android","termux"))) {
                                fun observe(scope:String?)=PhoneFileRoutes.observeFacts(uid,control.root,liveTargets,root,scope,
                                    { volume },{ granted },{ ready },{ observedTermux })
                                val full=observe(null)
                                for(route in scopes) {
                                    val scoped=observe(route.scope)
                                    for(path in listOf(route.root,route.root+"/a",route.root+"/../bad",shared.root+"/Android/data/pkg"))
                                        for(mutation in listOf(false,true))
                                            for((target,actualUid) in listOf("android" to uid,"root" to 0,"termux" to termuxUid,
                                                "termux" to uid,"android" to termuxUid,"shizuku" to 2000))
                                                assertEquals(full.permits(route,path,mutation,target,actualUid),
                                                    scoped.permits(route,path,mutation,target,actualUid))
                                }
                            }
    }

    @Test fun scopeOnlyProbesRelevantFactsAndNeverCachesRevocation() {
        var mounts=0;var permissions=0;var termuxReadiness=0;var termuxIdentity=0
        var volume:java.io.File?=java.io.File(shared.root)
        var granted=true;var ready=true;var observedTermux:Int?=termuxUid;var root=true
        val targets=setOf("android","root","termux")
        fun observe(scope:String?)=PhoneFileRoutes.observeFacts(uid,control.root,targets,root,scope,
            { mounts++;volume },{ permissions++;granted },
            { termuxReadiness++;ready },{ termuxIdentity++;observedTermux })
        fun counts()=listOf(mounts,permissions,termuxReadiness,termuxIdentity)
        observe(null)
        assertEquals(listOf(1,1,1,1),counts())
        repeat(3200) {
            assertTrue(observe("control").permits(control,control.root+"/a",true,"android",uid))
        }
        assertEquals(listOf(1,1,1,1),counts())
        assertTrue(observe("control").permits(control,control.root+"/a",true,"root",0))
        root=false
        assertFalse(observe("control").permits(control,control.root+"/a",true,"root",0))
        assertEquals(listOf(1,1,1,1),counts())
        assertTrue(observe("shared").permits(shared,shared.root+"/a",false,"android",uid))
        granted=false
        assertFalse(observe("shared").permits(shared,shared.root+"/a",false,"android",uid))
        granted=true;volume=null
        assertFalse(observe("shared").permits(shared,shared.root+"/a",false,"android",uid))
        assertEquals(listOf(4,4,1,1),counts())
        assertTrue(observe("termux").permits(termux,termux.root+"/a",false,"termux",termuxUid))
        observedTermux=termuxUid+1
        assertFalse(observe("termux").permits(termux,termux.root+"/a",false,"termux",termuxUid))
        ready=false
        assertFalse(observe("termux").permits(termux,termux.root+"/a",false,"termux",termuxUid))
        assertEquals(listOf(4,4,4,3),counts())
        val unknown=PhoneFileRoute("unknown",control.root)
        assertFalse(observe(unknown.scope).permits(unknown,unknown.root+"/a",false,"android",uid))
        assertEquals(listOf(4,4,4,3),counts())
    }

    @Test fun unavailableObservationIsNotDefiniteUnmountedDeniedOrAbsent() {
        val failure = IllegalStateException("platform observation unavailable")
        fun observe(scope:String?, mount:()->java.io.File?, grant:(java.io.File?)->Boolean?,
            ready:()->Boolean, identity:()->Int?) = PhoneFileRoutes.observeFacts(uid, control.root,
            setOf("android","termux"), false, scope, mount, grant, ready, identity)
        fun unavailable(block:()->Unit) {
            try { block(); throw AssertionError("Unavailable observation returned definite facts") }
            catch (actual: IllegalStateException) { assertTrue(actual === failure || actual.message == "Termux route observation unavailable") }
        }
        unavailable { observe(null,{ throw failure },{ false },{ false },{ null }) }
        unavailable { observe(null,{ java.io.File(shared.root) },{ throw failure },{ false },{ null }) }
        unavailable { observe(null,{ null },{ null },{ PhoneFileRoutes.termuxReady("unknown") },{ null }) }
        unavailable { observe(null,{ null },{ null },{ true },{ throw failure }) }
        val absent=observe(null,{ null },{ null },{ PhoneFileRoutes.termuxReady("unavailable") },{ null })
        assertNull(absent.mountedPrimary); assertFalse(absent.allFiles); assertNull(absent.termuxUid)
        val denied=observe(null,{ java.io.File(shared.root) },{ false },
            { PhoneFileRoutes.termuxReady("permission_required") },{ null })
        assertFalse(denied.allFiles); assertNull(denied.termuxUid)
        val local=observe("control",{ throw failure },{ throw failure },{ throw failure },{ throw failure })
        assertTrue(local.permits(control,control.root+"/a",true,"android",uid))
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

class PhoneSettingsApplicationStateTest {
    private enum class SettingsExit { ONBOARDING, HOME }

    private val original = mapOf(
        TunnelProvider.LOCAL to listOf("127.0.0.1", "8766", ""),
        TunnelProvider.CHATGPT to listOf("tunnel_saved", "saved-key"),
        TunnelProvider.CLOUDFLARE to listOf("saved_connector_123456", "https://saved.example.com", "s".repeat(64)),
    )
    private val edits = mapOf(
        TunnelProvider.LOCAL to listOf("192.0.2.4", "8100", "https://mcp.example.com"),
        TunnelProvider.CHATGPT to listOf("tunnel_draft", " draft-key "),
        TunnelProvider.CLOUDFLARE to listOf("draft_connector_123456", "https://draft.example.com", "d".repeat(64)),
    )

    @Test fun delayedReadKeepsAllProviderDraftsPendingAndReconcilesLosslessly() {
        val restoration = PhoneTunnelDraftRestoration()
        restoration.restore(TunnelProvider.CLOUDFLARE, edits)
        val read = restoration.beginRead()
        assertTrue(restoration.hasDraft) // Back must warn before a baseline exists.
        assertTrue(restoration.awaitingStorage) // Even a separate theme/request edit cannot enable Apply.
        val restored = requireNotNull(restoration.reconcile(read, succeeded = true))
        assertEquals(TunnelProvider.CLOUDFLARE, restored.provider)
        val displayed = original + restored.credentials
        assertEquals(edits, displayed)
        assertEquals(" draft-key ", displayed.getValue(TunnelProvider.CHATGPT)[1])
        assertTrue(TunnelProvider.entries.all { tunnelInputsChanged(original.getValue(it), displayed.getValue(it)) })
        assertFalse(restoration.awaitingStorage)
        assertFalse(restoration.hasDraft)
    }

    @Test fun failureAndAnotherRecreationKeepTheDraftBlockedUntilSuccessfulRead() {
        val first = PhoneTunnelDraftRestoration()
        first.restore(TunnelProvider.CLOUDFLARE, edits)
        assertNull(first.reconcile(first.beginRead(), succeeded = false))
        assertTrue(first.hasDraft)
        assertTrue(first.awaitingStorage)
        val retained = requireNotNull(first.pending)
        val replacement = PhoneTunnelDraftRestoration()
        replacement.restore(retained.provider, retained.credentials)
        first.discard() // Destruction of the old Activity cannot clear the replacement's draft.
        assertTrue(replacement.hasDraft)
        assertTrue(replacement.awaitingStorage)
        assertEquals(edits, replacement.reconcile(replacement.beginRead(), succeeded = true)?.credentials)
    }

    @Test fun providerOnlyDraftIsDirtyWhileRestoredNonCredentialSettingsStillAwaitStorage() {
        val restoration = PhoneTunnelDraftRestoration()
        restoration.restore(TunnelProvider.CLOUDFLARE, emptyMap())
        assertTrue(restoration.hasDraft)
        assertTrue(restoration.awaitingStorage)
        restoration.restore(null, emptyMap()) // Theme/request/integration drafts live in their own models.
        assertFalse(restoration.hasDraft)
        assertTrue(restoration.awaitingStorage)
        assertNull(restoration.reconcile(restoration.beginRead(), succeeded = false))
        assertTrue(restoration.awaitingStorage)
    }

    @Test fun undoRejectsLateSuccessAndRetryCannotResurrectDiscardedCredentials() {
        val restoration = PhoneTunnelDraftRestoration()
        restoration.restore(TunnelProvider.CLOUDFLARE, edits)
        val oldRead = restoration.beginRead()
        restoration.discard()
        val freshRead = restoration.beginRead()
        assertFalse(restoration.hasDraft)
        assertFalse(restoration.awaitingStorage)
        assertFalse(restoration.accepts(oldRead))
        assertNull(restoration.reconcile(oldRead, succeeded = true))
        assertTrue(restoration.accepts(freshRead))
        assertNull(restoration.reconcile(freshRead, succeeded = true))
        assertNull(restoration.pending)
    }

    @Test fun overlappingReadsCannotConsumeTheNewOwnersPendingDraft() {
        val restoration = PhoneTunnelDraftRestoration()
        restoration.restore(TunnelProvider.CLOUDFLARE, edits)
        val oldRead = restoration.beginRead()
        val resumedRead = restoration.beginRead()
        assertFalse(restoration.accepts(oldRead))
        assertNull(restoration.reconcile(oldRead, succeeded = true))
        assertEquals(edits, restoration.pending?.credentials)
        assertEquals(edits, restoration.reconcile(resumedRead, succeeded = true)?.credentials)
    }

    @Test fun discardWarningCanBeHeardBeforeConfirmationAndEditsOrPauseDisarmIt() {
        val warning = PhoneSettingsDiscardConfirmation<SettingsExit>()
        assertFalse(warning.confirm(SettingsExit.HOME))
        // There is no two-second deadline competing with spoken warning delivery.
        assertTrue(warning.confirm(SettingsExit.HOME))
        assertFalse(warning.confirm(SettingsExit.HOME))
        warning.reset() // An edit, Undo, screen exit or Activity pause invalidates the warning.
        assertFalse(warning.confirm(SettingsExit.HOME))
        warning.reset()
        assertFalse(warning.confirm(SettingsExit.HOME))
        assertTrue(warning.confirm(SettingsExit.HOME))
    }

    @Test fun switchingOnboardingExitRequiresAWarningForTheNewDestination() {
        val warning = PhoneSettingsDiscardConfirmation<SettingsExit>()
        assertFalse(warning.confirm(SettingsExit.ONBOARDING))
        assertFalse(warning.confirm(SettingsExit.HOME))
        assertTrue(warning.confirm(SettingsExit.HOME))

        assertFalse(warning.confirm(SettingsExit.HOME))
        assertFalse(warning.confirm(SettingsExit.ONBOARDING))
        assertTrue(warning.confirm(SettingsExit.ONBOARDING))
    }

    @Test fun hiddenChatGptFailureMarksItsPairWithoutMarkingCloudflareOrClientToken() {
        val selected = TunnelProvider.CLOUDFLARE
        val input = mapOf(
            TunnelProvider.CHATGPT to listOf("tunnel_draft", ""),
            selected to listOf("synthetic_connector_123456"),
        )
        val failure = requireNotNull(phoneTunnelValidationFailure(input))
        assertEquals(TunnelProvider.CHATGPT, failure.provider)
        assertEquals(R.string.rc_tunnel_chatgpt_invalid, failure.errorFor(PhoneTunnelCredentialField.CHATGPT_ID))
        assertEquals(R.string.rc_tunnel_chatgpt_invalid, failure.errorFor(PhoneTunnelCredentialField.CHATGPT_KEY))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CLIENT_TOKEN))
    }

    @Test fun hiddenCloudflareFailureNeverMarksTheIndependentClientToken() {
        val failure = requireNotNull(phoneTunnelValidationFailure(original +
            (TunnelProvider.CLOUDFLARE to listOf("bad"))))
        assertEquals(TunnelProvider.CLOUDFLARE, failure.provider)
        assertEquals(R.string.rc_cloudflare_setup_oauth,
            failure.errorFor(PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CLIENT_TOKEN))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CHATGPT_ID))
    }

    @Test fun validationRequiresEveryEditedProviderToBeCorrectBeforeReturningSuccess() {
        val changes = mutableMapOf(
            TunnelProvider.CHATGPT to listOf("tunnel_draft", ""),
            TunnelProvider.CLOUDFLARE to listOf("bad"),
        )
        assertEquals(TunnelProvider.CHATGPT, phoneTunnelValidationFailure(changes)?.provider)
        changes[TunnelProvider.CHATGPT] = listOf("tunnel_draft", "synthetic-key")
        assertEquals(TunnelProvider.CLOUDFLARE, phoneTunnelValidationFailure(changes)?.provider)
        changes[TunnelProvider.CLOUDFLARE] = listOf("synthetic_connector_123456", "https://control.example.com", "o".repeat(64))
        assertNull(phoneTunnelValidationFailure(changes))
        assertNull(phoneTunnelValidationFailure(emptyMap()))
    }

    @Test fun validationUsesTheExistingCredentialLimitsIncludingOverflowAndControlCharacters() {
        for (invalid in listOf(
            listOf("tunnel_", "synthetic-key"),
            listOf("tunnel_" + "x".repeat(241), "synthetic-key"),
            listOf("tunnel_draft", "x".repeat(4097)),
            listOf("tunnel_draft", "synthetic\nkey"),
        )) assertNotNull(phoneTunnelValidationFailure(mapOf(TunnelProvider.CHATGPT to invalid)))
        for (invalid in listOf("", "a".repeat(15), "a".repeat(8191), "a".repeat(16) + "\n")) {
            assertNotNull(phoneTunnelValidationFailure(mapOf(TunnelProvider.CLOUDFLARE to listOf(invalid))))
        }
    }
    @Test fun cloudflareOriginFailureDoesNotBlameOrRevealTheOwnerKey() {
        val failure = requireNotNull(phoneTunnelValidationFailure(mapOf(TunnelProvider.CLOUDFLARE to
            listOf("synthetic_connector_123456", "https://control.example.com/mcp", "o".repeat(64)))))
        assertEquals(R.string.rc_cloudflare_setup_oauth, failure.errorFor(PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CLIENT_TOKEN))
    }

    @Test fun cloudflareOwnerFailureDoesNotMutateThePublicOriginOrLegacyBearer() {
        val failure = requireNotNull(phoneTunnelValidationFailure(mapOf(TunnelProvider.CLOUDFLARE to
            listOf("synthetic_connector_123456", "https://control.example.com", "short"))))
        assertEquals(R.string.rc_cloudflare_owner_invalid, failure.errorFor(PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CLIENT_TOKEN))
    }

}
