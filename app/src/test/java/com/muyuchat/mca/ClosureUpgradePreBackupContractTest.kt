package com.muyuchat.mca

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The pre-upgrade backup is the only thing standing between a closure upgrade and lost user data.
 *
 * `DshMaintenanceUpgradeActions.run` backs up the real home into `<backups>/pre-upgrade-*.zip`
 * **before** it calls `owner.upgrade.run(...)`, and returns early when the backup fails. That ordering
 * is the whole guarantee: an upgrade that starts without a completed backup can switch the closure
 * selector while the user's sessions, credentials and settings are unprotected.
 *
 * Nothing asserted it. Measured 2026-11-11: `core/dsh-maintenance` has three closure tests
 * (ClosureCandidateTest, ClosureTrialHostTest, ClosureUpgradeAbandonTest) and not one of them mentions
 * `pre-upgrade` or the backup step. So this test pins the ordering by reading the composition source,
 * which is the contract the app actually ships.
 *
 * Why a source assertion instead of a behavioural one: `backupRealHome` is private and takes a real
 * `DshMaintenanceOwner`, so a unit test would need most of the maintenance graph assembled to observe
 * a sequence that is visible in three lines of source. The risk this guards against is someone
 * reordering or dropping those three lines, and that is exactly what a source assertion can see. The
 * behavioural half (does a failed backup really refuse the upgrade) lives in
 * `DshMaintenanceConsoleResult` handling and is left to the console integration, not faked here.
 */
class ClosureUpgradePreBackupContractTest {

    private val actions = repoFile(
        "app/src/main/java/com/muyuchat/mca/composition/DshMaintenanceUpgradeActions.kt"
    )

    @Test
    fun theBackupRunsBeforeTheUpgradeIsStarted() {
        val source = actions ?: return
        val backupIndex = source.indexOf("val backupFailure = backupRealHome(")
        val upgradeIndex = source.indexOf("owner.upgrade.run(candidate")
        assertTrue(
            "the pre-upgrade backup call must exist",
            backupIndex >= 0
        )
        assertTrue(
                "the upgrade start must exist",
            upgradeIndex >= 0
        )
        assertTrue(
            "the backup must be issued BEFORE the upgrade starts; " +
                "got backup@$backupIndex upgrade@$upgradeIndex",
            backupIndex < upgradeIndex
        )
    }

    @Test
    fun aFailedBackupRefusesTheUpgrade() {
        val source = actions ?: return
        // The early return is what makes the backup a gate rather than a side effect.
        assertTrue(
            "a failed backup must return before the upgrade call, not fall through",
            source.contains("if (backupFailure != null) return map(intent, backupFailure)")
        )
        val gate = source.indexOf("if (backupFailure != null) return map(intent, backupFailure)")
        val upgrade = source.indexOf("owner.upgrade.run(candidate")
        assertTrue("backup gate must precede the upgrade call", gate >= 0 && gate < upgrade)
    }

    @Test
    fun theBackupIsWrittenIntoTheBackupsDirectoryWithAStableName() {
        val source = actions ?: return
        assertTrue(
            "the backup must land in the injected backups directory, not an ad-hoc path",
            source.contains("File(backupsDir,")
        )
        assertTrue(
            "the backup name must be recognisable as a pre-upgrade artefact",
            source.contains("\"pre-upgrade-\"")
        )
        // A directory that cannot be created must abort, not proceed without a backup.
        assertTrue(
            "an unusable backup directory must fail the upgrade",
            source.contains("if (!backupsDir.isDirectory && !backupsDir.mkdirs() && !backupsDir.isDirectory)")
        )
        assertTrue(
            "the unusable-directory branch must return a failure",
            source.contains("return DshMaintenanceFailure(DshMaintenanceError.IO_FAILURE")
        )
    }

    @Test
    fun theBackupUsesTheRealBackupServiceNotAHandRolledCopy() {
        val source = actions ?: return
        assertTrue(
            "the backup must go through the maintenance backup service so quiescence is honoured",
            source.contains("owner.backups.createBackup(")
        )
        assertTrue(
            "the default source set must be used, so a new scope is not silently skipped",
            source.contains("owner.defaultBackupSources()")
        )
        assertTrue(
            "the backup must pass the requester and quiescence evidence",
            source.contains("requester = requester,") && source.contains("quiescence = quiescence")
        )
    }

    @Test
    fun theUpgradeManagerStillAcceptsAnOwnerSuppliedBackupCallback() {
        // The manager keeps a `realHomeBackup` parameter for a composition that wants to own the
        // callback. It is not the shipping path (the composition calls backupRealHome first), but it
        // must not be deleted: doing so would narrow the API for no reason and could tempt a caller
        // into starting an upgrade with no backup at all.
        val manager = repoFile(
            "core/dsh-maintenance/src/main/java/com/muyuchat/core/dsh/maintenance/ClosureUpgrade.kt"
        ) ?: return
        assertTrue(
            "the manager must still accept an owner-supplied backup callback",
            manager.contains("realHomeBackup: (() -> DshMaintenanceFailure?)? = null")
        )
        assertTrue(
            "the manager must invoke the callback when one is supplied",
            manager.contains("realHomeBackup != null") || manager.contains("realHomeBackup()")
        )
        assertFalse(
            "the manager must not hard-code a null callback and skip the hook",
            manager.contains("realHomeBackup = null") && !manager.contains("realHomeBackup()")
        )
    }

    /** Reads a repository file, skipping the test (never passing) when the layout moves. */
    private fun repoFile(relativePath: String): String? {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            val candidate = File(directory, relativePath)
            if (candidate.isFile) return candidate.readText(Charsets.UTF_8)
            directory = directory.parentFile
        }
        assumeTrue("source not found: $relativePath", false)
        return null
    }
}
