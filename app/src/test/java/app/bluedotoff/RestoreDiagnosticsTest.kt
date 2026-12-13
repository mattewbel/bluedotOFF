package app.bluedotoff

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import app.bluedotoff.core.*
import app.bluedotoff.adb.LocalAdbBackend
import app.bluedotoff.adb.LocalAdbSession
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=Application::class)
class RestoreDiagnosticsTest {
    private val ids = listOf("private.alpha", "private.beta").map {
        Identity(it, 0, 10456, listOf("secret-signer"), 10, 2, 30)
    }
    private val names = ids.map { it.packageName }
    private val reads = ids.map { id ->
        Snapshot(id, "Private label", names, true, true, true, false, 512, 512, 0, 4, 4, false,
            sharedUserId="private.group", applicationScope=ApplicationScope.ALL)
    }
    private val records = ids.mapIndexed { index, id ->
        Entry(id, "Private label", 256, true, TargetState.APPLIED, 1, "fw", "boot", true,
            settlingVerified=true, sharedUserId="private.group", groupIdentities=ids,
            invariantDigest=reads[index].invariantDigest())
    }
    private fun lines(model: UiModel, currentFirmwareKey: String? = null) = restoreDiagnosticLines(model,currentFirmwareKey) {
        UiText.diagnosticReason(RuntimeEnvironment.getApplication(), it)
    }

    private fun singleRecord(state: TargetState = TargetState.FAILED_ROLLBACK, firmware: String = "${android.os.Build.FINGERPRINT}|build|oneui|37|model|abi") =
        records.first().copy(state=state, groupIdentities=emptyList(), restoreRequested=true,
            lastVerifiedTime=1_700_000_000_000, firmware=firmware, sharedUserId=null,
            error="private.alpha secret-signer 10456 private.group")

    private fun singleRead(record: Entry = singleRecord()) = Snapshot(
        record.identity, "Private label", listOf(record.identity.packageName), true, true, true, false,
        768, 512, 0, 4, 4, false, sharedUserId=null, singletonVerified=false,
        applicationScope=ApplicationScope.ALL
    )

    private fun verifiedProfile(abiVerified: Boolean = true, fingerprint: String = Build.FINGERPRINT, profileId: String = "fixture-abi") =
        JSONObject().put("uid",2000).put("selinux","u:r:shell:s0").put("abiVerified",abiVerified)
            .put("fingerprint",fingerprint).put("oneUi","90000").put("profileId",profileId)

    @Test fun clipboardAndMailDistinguishEmptyExcludedAndUnreadableWithoutFreshReads(){
        val controller=Robolectric.buildActivity(MainActivity::class.java).create()
        try{
            val activity=controller.get()
            val entry=singleRecord().copy(managementExcluded=true,managementRevision=1)
            fun copy(m:UiModel):String{
                MainActivity::class.java.getDeclaredMethod("setModel",UiModel::class.java).apply{isAccessible=true}.invoke(activity,m)
                MainActivity::class.java.getDeclaredMethod("copyDiagnostics").apply{isAccessible=true}.invoke(activity)
                val cb=activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val text=cb.primaryClip!!.getItemAt(0).text.toString()
                assertEquals(text,shadowOf(activity).nextStartedActivity.getStringExtra(Intent.EXTRA_TEXT))
                assertFalse(text.contains(entry.identity.packageName))
                return text
            }
            assertTrue(copy(UiModel()).contains("Management-excluded apps: 0 (unresolved before uninstall 0)"))
            val excluded=copy(UiModel(entries=listOf(entry),lastUninstallLeft=1))
            assertTrue(excluded.contains("Management-excluded apps: 1 (unresolved before uninstall 1)"))
            assertTrue(excluded.contains("Last restore-before-uninstall result: 1 unresolved"))
            val unknown=copy(UiModel(entries=emptyList(),journalProblem=true))
            assertTrue(unknown.contains("Registered apps: unknown"))
            assertFalse(unknown.contains("Registered apps: 0"))
            assertTrue(unknown.contains("Restore journal: problem"))
        }finally{controller.destroy()}
    }

    @Test fun readableRegistrationSummaryKeepsExistingRegisteredAppsFormat() {
        val model = UiModel(entries=listOf(records.first(), records.last().copy(state=TargetState.NEEDS_REAPPLY_BOOT)))
        val report = registrationDiagnosticLines(model)
        assertTrue(report.contains("Restore journal: readable saved screen snapshot; not a fresh journal or device check"))
        assertTrue(report.contains("Registered apps: 2 (applied 1, reapply needed 1)"))
        assertTrue(report.contains("Management-excluded apps: 0 (unresolved before uninstall 0)"))
        assertTrue(report.contains("Unresolved before uninstall: 2 (current saved snapshot; enabled, not missing; includes excluded)"))
    }

    @Test fun excludedOnlySummaryCannotBeMistakenForNoSavedApps() {
        val excluded = singleRecord().copy(managementExcluded=true)
        val model = UiModel(entries=listOf(excluded), uninstallCheck=1)
        val report = registrationDiagnosticLines(model)
        assertTrue(report.contains("Registered apps: 0 (applied 0, reapply needed 0)"))
        assertTrue(report.contains("Management-excluded apps: 1 (unresolved before uninstall 1)"))
        assertTrue(report.contains("Unresolved before uninstall: 1 (current saved snapshot; enabled, not missing; includes excluded)"))
        assertTrue(report.contains("Last restore-before-uninstall result: 1 unresolved (retained result; separate from current saved counts)"))
        val text = report.joinToString("\n")
        for (secret in names + listOf("Private label", "secret-signer", "private.group", "10456", excluded.error, excluded.firmware))
            assertFalse("registration diagnostic leaked $secret", text.contains(secret))
    }

    @Test fun unresolvedCountsExcludeMissingAndDisabledButKeepLockedAndExcludedRecords() {
        val entries = listOf(
            singleRecord(),
            singleRecord().copy(managementExcluded=true),
            singleRecord().copy(managementExcluded=true, enabled=false),
            singleRecord(TargetState.MISSING_TARGET),
            singleRecord(TargetState.MISSING_TARGET).copy(managementExcluded=true),
            singleRecord(TargetState.NOT_APPLIED).copy(enabled=false)
        ).mapIndexed { index, entry -> entry.copy(identity=entry.identity.copy(packageName="private.fixture$index")) }
        val report = registrationDiagnosticLines(UiModel(entries=entries))
        assertTrue(report.contains("Management-excluded apps: 3 (unresolved before uninstall 1)"))
        assertTrue(report.contains("Unresolved before uninstall: 2 (current saved snapshot; enabled, not missing; includes excluded)"))
        assertTrue(report.contains("Missing targets: 2 (saved records)"))
    }

    @Test fun readableEmptySnapshotIsZeroButAbsentUninstallResultIsUnavailable() {
        val report = registrationDiagnosticLines(UiModel())
        assertTrue(report.contains("Registered apps: 0 (applied 0, reapply needed 0)"))
        assertTrue(report.contains("Unresolved before uninstall: 0 (current saved snapshot; enabled, not missing; includes excluded)"))
        assertTrue(report.contains("Missing targets: 0 (saved records)"))
        assertTrue(report.contains("Last restore-before-uninstall result: unavailable (no retained result)"))
    }

    @Test fun retainedUninstallResultNeverReplacesTheCurrentSavedCount() {
        for (lastResult in listOf(0, 4)) {
            val report = registrationDiagnosticLines(UiModel(entries=listOf(singleRecord()), uninstallCheck=lastResult))
            assertTrue(report.contains("Unresolved before uninstall: 1 (current saved snapshot; enabled, not missing; includes excluded)"))
            assertTrue(report.contains("Last restore-before-uninstall result: $lastResult unresolved (retained result; separate from current saved counts)"))
        }
    }

    @Test fun journalProblemMakesAllCurrentCountsUnknownAndSuppressesStalePerAppDetails() {
        for (entries in listOf(emptyList(), listOf(singleRecord().copy(managementExcluded=true), singleRecord()))) {
            val model = UiModel(entries=entries, journalProblem=true, uninstallCheck=3)
            assertEquals(listOf(
                "Restore journal: problem; current saved counts unknown",
                "Registered apps: unknown (applied unknown, reapply needed unknown)",
                "Management-excluded apps: unknown (unresolved before uninstall unknown)",
                "Unresolved before uninstall: unknown (current saved snapshot unavailable)",
                "Missing targets: unknown (current saved snapshot unavailable)",
                "Last restore-before-uninstall result: 3 unresolved (retained result; separate from current saved counts)"
            ), registrationDiagnosticLines(model))
            assertTrue(restoreDiagnosticLines(model) { error("Stale saved reasons must not be formatted") }.isEmpty())
        }
    }

    @Test fun rememberRegionBuildsCurrentFirmwareKeyOnlyFromAValidFullProfile() {
        val app=RuntimeEnvironment.getApplication()
        val profile=verifiedProfile()
        LocalAdbSession.rememberRegion(app,profile)
        val backendKey=LocalAdbSession.exclusive {
            LocalAdbBackend(app,profile) { error("No transport expected from verify()") }.verify().key
        }
        assertEquals(backendKey,LocalAdbSession.diagnosticFirmwareKey)
        assertTrue(LocalAdbSession.compatibilityConfirmed)

        val invalidProfiles=listOf(
            verifiedProfile(fingerprint="wrong-fingerprint"),
            verifiedProfile(abiVerified=false),
            verifiedProfile().apply { remove("fingerprint") }
        )
        for(profile in invalidProfiles) {
            LocalAdbSession.rememberRegion(app,profile)
            assertNull(LocalAdbSession.diagnosticFirmwareKey)
            assertTrue("compatibilityConfirmed remains sticky for the existing UI indicator",LocalAdbSession.compatibilityConfirmed)
        }
    }

    @Test fun singleAppFreshReadReportsOnlyAnonymousMatchingRelations() {
        val provisional=singleRecord()
        val read=singleRead(provisional)
        val entry=provisional.copy(invariantDigest=read.invariantDigest())
        val line=lines(UiModel(entries=listOf(entry),candidates=listOf(read),freshPackages=setOf(entry.identity.packageName)),entry.firmware).single()
        assertTrue(line.contains("restore intent recorded; execution not confirmed"))
        assertTrue(line.contains("saved error category: unknown"))
        assertTrue(line.contains("saved operation timestamp: "))
        assertTrue(line.contains("not an exact failure time; original operation kind unknown"))
        assertTrue(line.contains("last read: fresh, install identity: matches, saved version/update revision: matches, current vs saved original display state: matches"))
        assertTrue(line.contains("invariant conditions: matches, sole owner: matches"))
        assertTrue(line.contains("saved firmware fingerprint: matches (partial); full firmware profile: matches"))
    }

    @Test fun singleAppFreshReadReportsDifferencesWithoutRawIdentityOrStateValues() {
        val oldFingerprint="not-${android.os.Build.FINGERPRINT}"
        val entry=singleRecord(firmware="$oldFingerprint|build|oneui|37|model|abi")
        val read=singleRead(entry).copy(
            identity=entry.identity.copy(uid=20000,firstInstallTime=44,signers=listOf("different-signer")),
            peers=listOf(entry.identity.packageName,"private.beta"), singletonVerified=false,
            fineGranted=false, fineFlags=512
        )
        val line=lines(UiModel(entries=listOf(entry),candidates=listOf(read),freshPackages=setOf(entry.identity.packageName)),"${android.os.Build.FINGERPRINT}|build|oneui|37|model|abi").single()
        assertTrue(line.contains("install identity: differs, saved version/update revision: matches, current vs saved original display state: differs"))
        assertTrue(line.contains("saved version/update revision: matches"))
        assertTrue(line.contains("invariant conditions: differs, sole owner: differs"))
        assertTrue(line.contains("saved firmware fingerprint: differs; full firmware profile: differs"))
        for (secret in names + listOf("Private label", "secret-signer", "different-signer", "private.group", "10456", "20000", "1700000000000", "768", "512", oldFingerprint))
            assertFalse("diagnostic leaked $secret",line.contains(secret))
    }

    @Test fun singleAppStaleOrMissingSnapshotKeepsEveryComparisonUnknown() {
        val entry=singleRecord()
        val candidate=singleRead(entry).copy(peersAuthoritative=false)
        for (model in listOf(
            UiModel(entries=listOf(entry),candidates=listOf(candidate),freshPackages=emptySet()),
            UiModel(entries=listOf(entry),candidates=emptyList(),freshPackages=setOf(entry.identity.packageName))
        )) {
            val line=lines(model).single()
            assertTrue(line.contains("last read: not fresh; comparisons unknown"))
            assertFalse(line.contains("install identity: matches"))
            assertFalse(line.contains("sole owner: matches"))
            assertTrue(line.contains("full firmware profile: unknown"))
            assertTrue(lines(model,entry.firmware).single().contains("full firmware profile: matches"))
        }
    }

    @Test fun singleAppWithoutSavedInvariantOrFirmwareKeySaysUnknown() {
        val entry=singleRecord(firmware="legacy").copy(invariantDigest="")
        val line=lines(UiModel(entries=listOf(entry),candidates=listOf(singleRead(entry)),freshPackages=setOf(entry.identity.packageName)),"${android.os.Build.FINGERPRINT}|build|oneui|37|model|abi").single()
        assertTrue(line.contains("invariant conditions: unknown (no saved comparison)"))
        assertTrue(line.contains("saved firmware fingerprint: unknown"))
        assertTrue(line.contains("full firmware profile: unknown"))
    }

    @Test fun sameFingerprintDoesNotHideDifferentFullFirmwareProfile() {
        val fingerprint=android.os.Build.FINGERPRINT
        val entry=singleRecord(firmware="$fingerprint|saved-build|oneui|37|model|saved-abi")
        val current="$fingerprint|current-build|oneui|37|model|current-abi"
        val line=lines(UiModel(entries=listOf(entry),candidates=listOf(singleRead(entry)),freshPackages=setOf(entry.identity.packageName)),current).single()
        assertTrue(line.contains("saved firmware fingerprint: matches (partial); full firmware profile: differs"))
        assertFalse(line.contains(fingerprint)||line.contains("saved-build")||line.contains("current-build")||line.contains("saved-abi")||line.contains("current-abi"))
    }

    @Test fun updateRevisionIsReportedSeparatelyFromInstallIdentity() {
        val entry=singleRecord()
        val read=singleRead(entry).copy(identity=entry.identity.copy(versionCode=3,lastUpdateTime=40))
        val line=lines(UiModel(entries=listOf(entry),candidates=listOf(read),freshPackages=setOf(entry.identity.packageName)),entry.firmware).single()
        assertTrue(line.contains("install identity: matches, saved version/update revision: differs"))
    }

    @Test fun savedErrorCategoriesUseOnlyFixedAllowlistedTextAndNeverInferFromState() {
        val cases=listOf(
            "원래대로 되돌렸는지 확인하지 못했어요. 안전을 위해 이 앱은 더 바꾸지 않아요." to "rollback verification unconfirmed",
            "작업이 중간에 끊긴 뒤 상태를 확인하지 못해서, 안전을 위해 이 앱은 더 바꾸지 않아요." to "interrupted operation state unconfirmed",
            "원래 상태를 확인할 수 없어서, 안전을 위해 이 앱은 바꾸지 않았어요." to "safety gate refusal",
            "이 앱과 묶인 앱이 바뀌어서 안전을 위해 멈췄어요." to "safety gate refusal",
            "바꾸기 직전에 앱 상태가 바뀌어서 그대로 두었어요. 상태를 확인한 뒤 다시 시도해 주세요." to "safety gate refusal"
        )
        for ((error,category) in cases) {
            val line=lines(UiModel(entries=listOf(singleRecord(state=TargetState.APPLIED).copy(error=error)))).single()
            assertTrue(line.contains("saved error category: $category"))
        }
        val unsafe="private.alpha secret-signer private.group 10456 internal exception details"
        val unknown=lines(UiModel(entries=listOf(singleRecord(state=TargetState.FAILED_ROLLBACK).copy(error=unsafe)))).single()
        assertTrue(unknown.contains("saved error category: unknown"))
        for (secret in names + listOf("secret-signer", "private.group", "10456", "internal exception details"))
            assertFalse("diagnostic leaked $secret",unknown.contains(secret))
    }

    @Test fun singleAppFreshAuthoritativeReadCanReportChangedOwnership() {
        val entry=singleRecord()
        val changed=singleRead(entry).copy(peers=listOf(entry.identity.packageName,"private.beta"),singletonVerified=true)
        val line=lines(UiModel(entries=listOf(entry),candidates=listOf(changed),freshPackages=setOf(entry.identity.packageName))).single()
        assertTrue(line.contains("sole owner: differs"))
        assertFalse(line.contains("private.beta"))
    }

    @Test fun sharedUidNeedsSingletonVerificationAndInvalidTimesAreUnknown() {
        val entry=singleRecord().copy(sharedUserId="private.group")
        val unverified=singleRead(entry).copy(sharedUserId="private.group",singletonVerified=false)
        val line=lines(UiModel(entries=listOf(entry),candidates=listOf(unverified),freshPackages=setOf(entry.identity.packageName))).single()
        assertTrue(line.contains("sole owner: unknown (shared owner not verified)"))
        for (time in listOf(0L,-1L)) {
            val invalid=lines(UiModel(entries=listOf(entry.copy(lastVerifiedTime=time)),candidates=listOf(unverified),freshPackages=setOf(entry.identity.packageName))).single()
            assertTrue(invalid.contains("saved operation timestamp: unknown"))
        }
    }

    @Test fun oneBlockedMemberExplainsWhyBothAreSkippedEvenIfTheHealthyOneIsNotInCheckEntries() {
        for (i in records.indices) {
            val members = records.toMutableList()
            members[i] = members[i].copy(state=TargetState.UNSUPPORTED_STATE, restoreRequested=true,
                error="개인 식별 정보 private.beta secret-signer")
            val model = UiModel(entries=members.reversed())
            assertEquals(listOf(members[i]), model.checkEntries)
            assertTrue(model.restorePlan(names).first.isEmpty())
            val line = lines(model).single()
            assertTrue(line.contains("skipped by saved state of #${i+1} (recorded conditions do not support restore)"))
            assertTrue(line.contains("#${i+1} UNSUPPORTED_STATE, restore requested"))
            assertTrue(line.contains("#${2-i} APPLIED"))
            for (privateText in names + listOf("Private label", "secret-signer", "private.group", "10456", "개인 식별"))
                assertFalse(line.contains(privateText))
        }
    }

    @Test fun aRealReconcileAfterOneMembersPermissionChangesExplainsTheSkippedRestore() {
        val observed = listOf(reads.first(), reads.last().copy(backgroundGranted=true))
        val byName = observed.associateBy { it.identity.packageName }
        val saved = records.map { SharedGroupReconcile.read(it.copy(restoreRequested=true), byName, "fw", "boot") }
        val model = UiModel(entries=saved, candidates=observed, freshPackages=names.toSet())
        assertEquals(listOf(TargetState.APPLIED, TargetState.UNSUPPORTED_STATE), saved.map { it.state })
        val planBefore = model.restorePlan(names)
        assertTrue(planBefore.first.isEmpty())
        val line = lines(model).single()
        assertTrue(line.contains("#1 APPLIED, restore requested | #2 UNSUPPORTED_STATE, restore requested, last read: recorded permission or group conditions differ"))
        assertTrue(line.contains("group restore skipped by saved state of #2"))
        assertEquals(planBefore, model.restorePlan(names))
    }

    @Test fun historicLockIsSeparateFromPartialLastReadAndInactiveOrMissingPeersAreIncluded() {
        val locked = records.first().copy(state=TargetState.NEEDS_REVIEW, restoreRequested=true,
            error=SharedGroupReconcile.NEW_INSTALL.last())
        val model = UiModel(entries=listOf(locked, records.last().copy(state=TargetState.MISSING_TARGET)),
            candidates=reads.map { it.copy(identity=it.identity.copy(firstInstallTime=44)) },
            freshPackages=setOf(names.last()))
        val line = lines(model).single()
        assertTrue(line.contains("#1 (safety review required), #2 (app recorded missing)"))
        assertTrue(line.contains("saved reason: An app in the group was removed or replaced."))
        assertTrue(line.contains("#2 MISSING_TARGET, last read: install identity differs (first-install time)"))
        assertTrue(line.contains("last reads: 1/2"))
        assertFalse(line.substringBefore("| #2 MISSING_TARGET").contains("last read:"))
        assertTrue(lines(model.copy(entries=listOf(locked))).single().contains("#2 no saved record"))
    }

    @Test fun unlockedRestoreRequestIsNotEvidenceOfALiveRestorePassing() {
        val saved = records.map { it.copy(state=TargetState.NEEDS_REAPPLY_UPDATE, restoreRequested=true) }
        val model = UiModel(entries=saved, candidates=reads.map { it.copy(fineGranted=false) },
            freshPackages=names.toSet())
        val line = lines(model).single()
        assertEquals(names, model.restorePlan(names).first)
        assertTrue(line.contains("no saved-state skip"))
        assertTrue(line.contains("last reads: 2/2, group check:"))
        assertTrue(line.contains("group check: No app in this group has precise location allowed."))
        val stale = lines(model.copy(freshPackages=emptySet())).single()
        assertTrue(stale.contains("last reads: 0/2"))
        assertFalse(stale.contains("group check:"))
        assertTrue(lines(UiModel(entries=records)).isEmpty())
    }

    @Test fun aPendingOperationOrConflictingOriginalValuesAreExplainedWithoutAReread() {
        val requested = records.map { it.copy(restoreRequested=true) }
        fun withOther(other: Entry) = lines(UiModel(entries=listOf(requested.first(), other))).single()
        assertTrue(withOther(requested.last().copy(state=TargetState.PENDING_RESTORE))
            .contains("previous group operation needs checking before restore"))
        assertTrue(withOther(requested.last().copy(originalBit=0)).contains("saved original display states disagree"))
    }

    @Test fun diagnosticsActionCopiesTheSameAnonymousGroupReportItPassesToMail() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val activity = controller.get()
            val attempt=java.util.UUID.randomUUID().toString()
            val helper=java.util.UUID.randomUUID().toString()
            WatchEvidence.died(activity,helper)
            WatchEvidence.hostFailure(activity,attempt,"HANDSHAKE_TIMEOUT")
            WatchEvidence.helperFailure(activity,attempt,"PACKAGE_CALLBACK","SECURITY")
            val model = UiModel(entries=listOf(records.first(), records.last().copy(state=TargetState.UNSUPPORTED_STATE)))
            MainActivity::class.java.getDeclaredMethod("setModel", UiModel::class.java)
                .apply { isAccessible=true }.invoke(activity, model)
            MainActivity::class.java.getDeclaredMethod("copyDiagnostics")
                .apply { isAccessible=true }.invoke(activity)
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val copied = clipboard.primaryClip!!.getItemAt(0).text.toString()
            val mail = shadowOf(activity).nextStartedActivity
            assertEquals(Intent.ACTION_SENDTO, mail.action)
            assertEquals(copied, mail.getStringExtra(Intent.EXTRA_TEXT))
            val reason=copied.lineSequence().single { it.startsWith("Start attempt:") }
            assertTrue(reason.contains("HANDSHAKE_TIMEOUT")&&reason.contains("PACKAGE_CALLBACK"))
            assertTrue(copied.contains("no helper exit reason received"))
            assertFalse(copied.contains(attempt)||copied.contains(helper))
            assertTrue(copied.lineSequence().filter { it.startsWith("Needs check:") }.single().contains("#1 APPLIED | #2 UNSUPPORTED_STATE"))
            assertFalse(names.any { copied.contains(it) })
        } finally {
            controller.destroy()
        }
    }

    @Test fun copyDiagnosticsPassesVerifiedFullFirmwareKeyWithoutExportingItsComponents() {
        val activityController=Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val activity=activityController.get()
            val profileId="CURRENT_ABI_PROFILE_SECRET"
            LocalAdbSession.rememberRegion(activity,verifiedProfile(profileId=profileId))
            val savedBuildId="SAVED_BUILD_ID_SECRET"
            val savedAbi="SAVED_ABI_PROFILE_SECRET"
            val savedKey=Firmware(Build.MANUFACTURER,Build.VERSION.SDK_INT,"90000",Build.FINGERPRINT,savedBuildId,Build.MODEL,savedAbi).key
            val entry=singleRecord().copy(firmware=savedKey)
            val model=UiModel(gate=Gate.READY,entries=listOf(entry))
            MainActivity::class.java.getDeclaredMethod("setModel",UiModel::class.java)
                .apply{isAccessible=true}.invoke(activity,model)
            MainActivity::class.java.getDeclaredMethod("copyDiagnostics").apply{isAccessible=true}.invoke(activity)

            val clipboard=activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val copied=clipboard.primaryClip!!.getItemAt(0).text.toString()
            val line=copied.lineSequence().single{it.startsWith("Needs check: single app")}
            assertTrue(line.contains("saved firmware fingerprint: matches (partial); full firmware profile: differs"))
            for(raw in listOf(Build.FINGERPRINT,Build.ID,Build.MODEL,savedBuildId,savedAbi,profileId))
                if(raw.isNotBlank())assertFalse("diagnostic leaked a firmware-key component",line.contains(raw))
            assertEquals(copied,shadowOf(activity).nextStartedActivity.getStringExtra(Intent.EXTRA_TEXT))
        } finally {
            activityController.destroy()
        }
    }
}
