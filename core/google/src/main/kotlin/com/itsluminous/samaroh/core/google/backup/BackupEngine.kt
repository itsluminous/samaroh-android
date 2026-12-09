package com.itsluminous.samaroh.core.google.backup

import android.content.Context
import com.itsluminous.samaroh.core.auth.PermissionGuard
import com.itsluminous.samaroh.core.data.repository.BusinessRepository
import com.itsluminous.samaroh.core.google.drive.DriveFileRef
import com.itsluminous.samaroh.core.google.drive.DriveTarget
import com.itsluminous.samaroh.core.google.drive.DriveUploader
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import java.io.File
import java.time.Clock
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Backup engine (§4.4): per-table JSON exports + attachments manifest (+ the business
 * logo, the sole embedded binary) zipped and uploaded to Drive
 * `Samaroh/{Business}/backups/backup-YYYY-MM-DD-HHmm.zip`. On success the
 * business settings' `last_backup_at` is updated through the repository (Room + outbox).
 *
 * Owner-only (§4.4, ADR-120): a backup job outlives sign-out, so after another account
 * signs in on the same device a scheduled job could export a business that account only
 * belongs to into ITS Drive and queue a `last_backup_at` write RLS rejects. The pass fails
 * (the worker's bounded retries cover an owner whose session is still restoring).
 */
@Singleton
class BackupEngine
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val exporter: BackupExporter,
        private val driveUploader: DriveUploader,
        private val businessRepository: BusinessRepository,
        private val permissionGuard: PermissionGuard,
        private val clock: Clock,
    ) {
        suspend fun backUpNow(businessId: String): Result<DriveFileRef> =
            runCatching {
                check(permissionGuard.isOwner(businessId).first()) { "backups are owner-only" }
                val business =
                    businessRepository.business(businessId)
                        ?: error("unknown business $businessId")
                val now = clock.instant()
                val content = exporter.export(businessId)
                // The one binary in the archive: the logo is NOT Drive-mirrored (unlike
                // bills/item photos), so it rides along for disaster recovery (≤320px WebP).
                val logo = BackupArchive.loadLogo(business.logoPath)
                val manifest =
                    BackupArchive.buildManifest(
                        businessId = businessId,
                        businessName = business.name,
                        createdAt = now.toString(),
                        tables = content.tables,
                        attachments = content.attachments,
                        logo = logo,
                    )
                val fileName = BackupArchive.fileName(LocalDateTime.ofInstant(now, ZoneId.systemDefault()))
                val archive = File.createTempFile("samaroh-backup-", ".zip", context.cacheDir)
                try {
                    archive.outputStream().use { BackupArchive.write(it, manifest, content.tables, logo) }
                    val uploaded =
                        driveUploader
                            .upload(
                                businessName = business.name,
                                target = DriveTarget.Backups,
                                fileName = fileName,
                                mimeType = BackupArchive.MIME_TYPE,
                                sourceFile = archive,
                            ).getOrThrow()
                    markBackupDone(businessId)
                    uploaded
                } finally {
                    archive.delete()
                }
            }

        private suspend fun markBackupDone(businessId: String) {
            val settings = businessRepository.settings(businessId).first() ?: return
            businessRepository.saveSettings(settings.copy(lastBackupAt = clock.instant(), updatedAt = clock.instant()))
        }
    }
