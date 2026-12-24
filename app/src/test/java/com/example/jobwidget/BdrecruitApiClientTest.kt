package com.example.jobwidget

import com.example.jobwidget.data.BdrecruitApiClient
import com.example.jobwidget.data.JobSector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BdrecruitApiClientTest {

    @Test
    fun parseCategoriesJson_filtersEmptyAndSortsByCount() {
        val sampleJson = """
            [
              {"id": 176, "name": "Accounting &amp; Finance", "slug": "accounting-finance-2", "count": 14},
              {"id": 999, "name": "Empty Category", "slug": "empty", "count": 0},
              {"id": 360, "name": "Supply Chain &amp; Procurement", "slug": "supply-chain-procurement", "count": 18}
            ]
        """.trimIndent()

        val categories = BdrecruitApiClient.parseCategoriesJson(sampleJson)
        assertEquals(3, categories.size)
        assertEquals("All Categories", categories[0].name)
        assertEquals(0, categories[0].id)
        assertEquals("Supply Chain & Procurement", categories[1].name)
        assertEquals(18, categories[1].count)
        assertEquals("Accounting & Finance", categories[2].name)
        assertEquals(14, categories[2].count)
    }

    @Test
    fun parseJobsJson_extractsFullJobDetailsAndGroupsByCompany() {
        val sampleJson = """
            [
              {
                "id": 49845,
                "link": "https://bdrecruit.net/job/audit-fellow-internal-audit-brac/",
                "title": { "rendered": "Audit Fellow, Internal Audit | BRAC" },
                "content": {
                  "rendered": "<p><strong>Position:</strong> Audit Fellow<br><strong>Stipend:</strong> BDT 15,000 per month</p><h2>About the Role</h2><p>BRAC is hiring Audit Fellows.</p><h2>Job Responsibilities</h2><ul><li>Assist in internal audits</li><li>Support MIS reporting</li></ul><h2>Who Can Apply</h2><ul><li>Fresh graduates with BBA or MBA</li></ul><h2>Knowledge &amp; Skills</h2><ul><li>Basic auditing skills</li></ul><h2>What BRAC Offers</h2><ul><li>Monthly stipend of BDT 15,000</li></ul><h2>How to Apply</h2><p>Apply via Google Form before 6 January 2027.</p>"
                },
                "metas": {
                  "_job_logo": "https://bdrecruit.net/wp-content/uploads/brac-logo.jpg",
                  "custom-text-26265766": "BRAC",
                  "_job_type": { "217": "Contractual" },
                  "_job_category": { "302": "Internal Audit / Audit &amp; Compliance" },
                  "_job_expiry_date": "2027-01-06",
                  "_job_gender": "Both",
                  "_job_apply_url": "https://forms.gle/F19yuPWYJLJTNHaT6",
                  "_job_salary": "",
                  "_job_experience": "Fresher",
                  "_job_qualification": ["Bachelor Degree"],
                  "_job_address": "Anywhere in Bangladesh",
                  "_job_industry": ["NGO"]
                }
              }
            ]
        """.trimIndent()

        val orgs = BdrecruitApiClient.parseJobsJson(sampleJson)
        assertEquals(1, orgs.size)

        val brac = orgs.first()
        assertEquals("BRAC", brac.name)
        assertEquals(JobSector.PRIVATE, brac.sector)
        assertTrue(brac.id < 0)
        assertEquals("2027-01-06", brac.deadlineDateIso)
        assertEquals("https://bdrecruit.net/wp-content/uploads/brac-logo.jpg", brac.logoPath)
        assertEquals("https://forms.gle/F19yuPWYJLJTNHaT6", brac.applicationSite)
        assertEquals(1, brac.posts.size)

        val post = brac.posts.first()
        assertEquals("Audit Fellow, Internal Audit", post.jobTitle)
        assertTrue(post.detailsLoaded)
        assertEquals("Fresher", post.experienceText)
        assertEquals("Anywhere in Bangladesh", post.locationText)
        assertTrue(post.metaSubtitle?.contains("Contractual") == true)
        assertTrue(post.metaSubtitle?.contains("BDT 15,000 per month") == true)
        assertNotNull(post.responsibilitiesText)
        assertTrue(post.responsibilitiesText!!.contains("Assist in internal audits"))
        assertTrue(post.responsibilitiesText!!.contains("Monthly stipend of BDT 15,000"))
        assertNotNull(post.requirementsText)
        assertTrue(post.requirementsText!!.contains("Bachelor Degree"))
        assertTrue(post.requirementsText!!.contains("Fresh graduates with BBA or MBA"))
        assertTrue(post.requirementsText!!.contains("Basic auditing skills"))
    }
}
