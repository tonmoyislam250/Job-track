package com.example.jobwidget

import com.example.jobwidget.data.DeadlineUtils
import com.example.jobwidget.data.GovtOrg
import com.example.jobwidget.data.JobPost
import com.example.jobwidget.data.JobSector
import com.example.jobwidget.notifications.DeadlineNotificationScheduler
import com.example.jobwidget.notifications.ReminderTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime

class DeadlineNotificationSchedulerTest {

    @Test
    fun parseDeadlineInstant_handlesExactIsoAndDateOnly() {
        val exact = DeadlineNotificationScheduler.parseDeadlineInstant("2026-12-31T11:00:00.000Z")
        assertNotNull(exact)
        assertEquals(Instant.parse("2026-12-31T11:00:00Z"), exact)

        val dateOnly = DeadlineNotificationScheduler.parseDeadlineInstant("2026-12-31")
        assertNotNull(dateOnly)
        val expectedEndOfDay = LocalDateTime.of(2027, 1, 1, 0, 0)
            .atZone(DeadlineUtils.DHAKA_ZONE)
            .toInstant()
        assertEquals(expectedEndOfDay, dateOnly)
    }

    @Test
    fun computeReminderSpecs_generatesAllSixTiersInOrder() {
        val deadlineIso = "2026-12-31T11:00:00.000Z"
        val deadlineInstant = Instant.parse("2026-12-31T11:00:00Z")
        val now = Instant.parse("2026-12-29T11:00:00Z") // 48 hours before deadline

        val org = GovtOrg(
            id = 951,
            name = "Bangladesh Bureau of Statistics(BBS)",
            shortName = "BBS",
            deadlineDateIso = deadlineIso,
            sector = JobSector.GOVT,
            posts = listOf(
                JobPost(
                    id = 15781,
                    jobTitle = "Statistical Assistant",
                    organizationId = 951,
                    deadlineDateIso = deadlineIso
                )
            )
        )

        val specs = DeadlineNotificationScheduler.computeReminderSpecs(
            orgs = listOf(org),
            favoritePostIdsByOrgKey = mapOf("GOVT_951" to setOf(15781)),
            nowInstant = now
        )

        assertEquals(6, specs.size)
        assertEquals(
            listOf(
                ReminderTier.H24,
                ReminderTier.H12,
                ReminderTier.H6,
                ReminderTier.H2,
                ReminderTier.H1,
                ReminderTier.M30
            ),
            specs.map { it.tier }
        )

        assertEquals(deadlineInstant.minusSeconds(24 * 3600), specs[0].triggerAt)
        assertEquals(deadlineInstant.minusSeconds(12 * 3600), specs[1].triggerAt)
        assertEquals(deadlineInstant.minusSeconds(6 * 3600), specs[2].triggerAt)
        assertEquals(deadlineInstant.minusSeconds(2 * 3600), specs[3].triggerAt)
        assertEquals(deadlineInstant.minusSeconds(1 * 3600), specs[4].triggerAt)
        assertEquals(deadlineInstant.minusSeconds(30 * 60), specs[5].triggerAt)
    }

    @Test
    fun computeReminderSpecs_skipsAlreadyPassedTiers() {
        val deadlineIso = "2026-12-31T11:00:00.000Z"
        val now = Instant.parse("2026-12-31T07:00:00Z") // 4 hours before deadline

        val org = GovtOrg(
            id = 100,
            name = "Test Org",
            shortName = "TEST",
            deadlineDateIso = deadlineIso,
            posts = listOf(
                JobPost(id = 1, jobTitle = "Analyst", organizationId = 100, deadlineDateIso = deadlineIso)
            )
        )

        val specs = DeadlineNotificationScheduler.computeReminderSpecs(
            orgs = listOf(org),
            favoritePostIdsByOrgKey = null,
            nowInstant = now
        )

        assertEquals(listOf(ReminderTier.H2, ReminderTier.H1, ReminderTier.M30), specs.map { it.tier })
    }

    @Test
    fun computeReminderSpecs_groupsMultipleFavoritePostsWithSameDeadline() {
        val deadlineIso = "2026-12-31T11:00:00.000Z"
        val now = Instant.parse("2026-12-29T11:00:00Z")

        val org = GovtOrg(
            id = 951,
            name = "BBS",
            shortName = "BBS",
            deadlineDateIso = deadlineIso,
            posts = listOf(
                JobPost(id = 1, jobTitle = "Post A", organizationId = 951, deadlineDateIso = deadlineIso),
                JobPost(id = 2, jobTitle = "Post B", organizationId = 951, deadlineDateIso = deadlineIso),
                JobPost(id = 3, jobTitle = "Post C", organizationId = 951, deadlineDateIso = "2027-01-05T11:00:00.000Z")
            )
        )

        val specs = DeadlineNotificationScheduler.computeReminderSpecs(
            orgs = listOf(org),
            favoritePostIdsByOrgKey = mapOf("GOVT_951" to setOf(1, 2)),
            nowInstant = now
        )

        assertEquals(6, specs.size)
        assertTrue(specs.all { it.postSummary == "Post A (+1 more)" })
    }

    @Test
    fun computeReminderSpecs_returnsEmptyForExpiredDeadlines() {
        val deadlineIso = "2026-12-31T11:00:00.000Z"
        val now = Instant.parse("2026-12-31T11:00:01Z")

        val org = GovtOrg(
            id = 100,
            name = "Expired Org",
            shortName = "EXP",
            deadlineDateIso = deadlineIso,
            posts = emptyList()
        )

        val specs = DeadlineNotificationScheduler.computeReminderSpecs(
            orgs = listOf(org),
            favoritePostIdsByOrgKey = null,
            nowInstant = now
        )

        assertTrue(specs.isEmpty())
    }
}
