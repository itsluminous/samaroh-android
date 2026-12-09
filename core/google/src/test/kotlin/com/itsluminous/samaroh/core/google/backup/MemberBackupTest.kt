package com.itsluminous.samaroh.core.google.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsluminous.samaroh.core.auth.DefaultPermissionGuard
import com.itsluminous.samaroh.core.auth.Session
import com.itsluminous.samaroh.core.auth.SessionHolder
import com.itsluminous.samaroh.core.data.repository.RoomBusinessRepository
import com.itsluminous.samaroh.core.data.repository.RoomMemberRepository
import com.itsluminous.samaroh.core.data.sync.OutboxOperation
import com.itsluminous.samaroh.core.data.sync.OutboxWriter
import com.itsluminous.samaroh.core.database.SamarohDatabase
import com.itsluminous.samaroh.core.database.entity.BusinessEntity
import com.itsluminous.samaroh.core.database.entity.BusinessMemberEntity
import com.itsluminous.samaroh.core.database.entity.BusinessSettingsEntity
import com.itsluminous.samaroh.core.google.drive.DriveFileRef
import com.itsluminous.samaroh.core.google.drive.DriveTarget
import com.itsluminous.samaroh.core.google.drive.DriveUploader
import com.itsluminous.samaroh.core.model.MemberPermissions
import com.itsluminous.samaroh.core.model.MemberStatus
import com.itsluminous.samaroh.core.testing.inMemoryDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

private const val OWN_BIZ = "biz-own"
private const val JOINED_BIZ = "biz-joined"
private const val ACCOUNT = "account-signed-in"

/**
 * ADR-120: a backup job scheduled by a business's owner outlives sign-out. With another
 * account signed in on the same device (here a viewer of that business), the job must not
 * upload the business's data to that account's Drive nor queue a `last_backup_at` write.
 */
@RunWith(RobolectricTestRunner::class)
class MemberBackupTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db: SamarohDatabase = inMemoryDatabase(context)
    private val clock = Clock.fixed(Instant.parse("2026-12-08T02:00:00Z"), ZoneOffset.UTC)

    @After
    fun tearDown() = db.close()

    private class RecordingUploader : DriveUploader {
        val uploads = mutableListOf<String>()

        override suspend fun upload(
            businessName: String,
            target: DriveTarget,
            fileName: String,
            mimeType: String,
            sourceFile: File,
        ): Result<DriveFileRef> {
            uploads += businessName
            return Result.success(DriveFileRef(fileId = "drive-${uploads.size}", fileName = fileName))
        }
    }

    private class CapturingOutbox : OutboxWriter {
        val entries = mutableListOf<Pair<String, String>>()

        override suspend fun enqueue(
            entityType: String,
            entityId: String,
            operation: OutboxOperation,
            payloadJson: String,
        ) {
            entries += entityType to entityId
        }
    }

    private class SignedIn : SessionHolder {
        override val session: Flow<Session?> = flowOf(Session(userId = ACCOUNT, email = "account@example.com"))

        override suspend fun signOut() = Unit
    }

    private val outbox = CapturingOutbox()
    private val uploader = RecordingUploader()
    private val businessRepository = RoomBusinessRepository(db.businessDao(), db.businessSettingsDao(), outbox)
    private val engine =
        BackupEngine(
            context = context,
            exporter = BackupExporter(db),
            driveUploader = uploader,
            businessRepository = businessRepository,
            permissionGuard =
                DefaultPermissionGuard(SignedIn(), RoomMemberRepository(db.businessMemberDao(), outbox), businessRepository),
            clock = clock,
        )

    private suspend fun seed() {
        val t = Instant.parse("2026-09-06T15:00:00Z")
        db.businessDao().upsert(BusinessEntity(OWN_BIZ, "Own hall", ownerName = "a", ownerUserId = ACCOUNT, createdAt = t, updatedAt = t))
        db.businessDao().upsert(
            BusinessEntity(JOINED_BIZ, "Joined hall", ownerName = "o", ownerUserId = "someone-else", createdAt = t, updatedAt = t),
        )
        db.businessMemberDao().upsert(
            BusinessMemberEntity(
                id = "member-row",
                businessId = JOINED_BIZ,
                invitedEmail = "account@example.com",
                userId = ACCOUNT,
                displayName = "a",
                status = MemberStatus.ACTIVE,
                permissions = MemberPermissions.viewer(),
                createdAt = t,
                updatedAt = t,
            ),
        )
        db.businessSettingsDao().upsert(BusinessSettingsEntity(OWN_BIZ, updatedAt = t))
        db.businessSettingsDao().upsert(BusinessSettingsEntity(JOINED_BIZ, updatedAt = t))
    }

    @Test
    fun `backup of a business the account does not own uploads nothing and queues nothing`() =
        runTest {
            seed()

            val result = engine.backUpNow(JOINED_BIZ)

            assertThat(result.isFailure).isTrue()
            assertThat(uploader.uploads).isEmpty()
            assertThat(outbox.entries).isEmpty()
        }

    @Test
    fun `owner backup still uploads and records last_backup_at`() =
        runTest {
            seed()

            val result = engine.backUpNow(OWN_BIZ)

            assertThat(result.isSuccess).isTrue()
            assertThat(uploader.uploads).containsExactly("Own hall")
            assertThat(outbox.entries).containsExactly("business_settings" to OWN_BIZ)
        }
}
