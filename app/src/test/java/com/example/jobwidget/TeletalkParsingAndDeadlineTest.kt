package com.example.jobwidget

import com.example.jobwidget.data.BdjobsIndustries
import com.example.jobwidget.data.BdjobsPrivateApiClient
import com.example.jobwidget.data.BpscApiClient
import com.example.jobwidget.data.DeadlineUtils
import com.example.jobwidget.data.DefenseForcesApiClient
import com.example.jobwidget.data.GovBdSslHelper
import com.example.jobwidget.data.GovtOrg
import com.example.jobwidget.data.GovtSource
import com.example.jobwidget.data.JobPost
import com.example.jobwidget.data.JobRepository
import com.example.jobwidget.data.JobSector
import com.example.jobwidget.data.JwtUtils
import com.example.jobwidget.data.NtrcaApiClient
import com.example.jobwidget.data.TeletalkApiClient
import com.example.jobwidget.ui.BscsPortalActivity
import com.example.jobwidget.updater.AppUpdateManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class TeletalkParsingAndDeadlineTest {

    @Test
    fun parseOrgListPage_extractsOrgAndPosts() {
        val sampleJson = """
            {
              "status": "success",
              "count": 53,
              "govtOrgJobs": [
                {
                  "id": 951,
                  "name": "Bangladesh Bureau of Statistics(BBS)",
                  "name_bn": "বাংলাদেশ পরিসংখ্যান ব্যুরো",
                  "short_name": "BBS",
                  "logo": "public/recruiter/organization/logo/gov-job-organization-logo-1711949719552.png",
                  "website": "https://bbs.gov.bd/",
                  "job_created_at": "2026-12-15T10:03:56.684Z",
                  "govt_jobs": [
                    {
                      "id": 15781,
                      "job_title": "Statistical Assistant",
                      "job_title_bn": "পরিসংখ্যান সহকারী",
                      "organization_id": 951
                    },
                    {
                      "id": 15783,
                      "job_title": "Editing and Coding Assistant",
                      "job_title_bn": null,
                      "organization_id": 951
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val (count, orgs) = TeletalkApiClient.parseOrgListPage(sampleJson)
        assertEquals(53, count)
        assertEquals(1, orgs.size)

        val bbs = orgs.first()
        assertEquals(951, bbs.id)
        assertEquals("BBS", bbs.shortName)
        assertEquals(15781, bbs.firstJobId)
        assertEquals(2, bbs.posts.size)
        assertEquals("Statistical Assistant", bbs.posts[0].jobTitle)
        assertEquals(null, bbs.posts[1].jobTitleBn)
    }

    @Test
    fun parseJobDetails_extractsVacancyDeadlineAndPdf() {
        val sampleDetails = """
            {
              "status": "success",
              "details": {
                "id": 15781,
                "job_title": "Statistical Assistant",
                "job_title_bn": "পরিসংখ্যান সহকারী",
                "vacancy": "24",
                "min_age": 18,
                "max_age": 32,
                "application_site": "https://bbs.teletalk.com.bd/",
                "advertisement_file": "public/uploads/governments/jobs/advertisement-1797327917697.pdf",
                "deadline_date": "2026-12-31T11:00:00.000Z",
                "vacancy_not_specific": false
              }
            }
        """.trimIndent()

        val details = TeletalkApiClient.parseJobDetails(sampleDetails)
        assertNotNull(details)
        assertEquals("24", details!!.vacancy)
        assertEquals("2026-12-31T11:00:00.000Z", details.deadlineDateIso)
        assertEquals(
            "https://alljobs.teletalk.com.bd/media/public/uploads/governments/jobs/advertisement-1797327917697.pdf",
            DeadlineUtils.formatMediaUrl(details.advertisementFile)
        )
    }

    @Test
    fun currentMonthFilterAndSorting_worksInDhakaTimezone() {
        val now = LocalDate.of(2026, 12, 16)
        assertTrue(DeadlineUtils.isInCurrentMonth("2026-12-31T11:00:00.000Z", now))
        assertTrue(DeadlineUtils.isInCurrentMonth("2026-12-17T11:00:00.000Z", now))
        assertFalse(DeadlineUtils.isInCurrentMonth("2027-01-08T11:00:00.000Z", now))

        assertEquals(15L, DeadlineUtils.daysRemaining("2026-12-31T11:00:00.000Z", now))
        assertEquals("Dec 31", DeadlineUtils.formatShortDate("2026-12-31T11:00:00.000Z"))
        assertEquals(
            "Dec 31, 5:00 PM",
            DeadlineUtils.formatShortDate("2026-12-31T11:00:00.000Z", includeTime = true)
        )
        assertEquals(
            "31 Dec 2026, 5:00 PM",
            DeadlineUtils.formatFullDate("2026-12-31T11:00:00.000Z", includeTime = true)
        )
        assertEquals("Dec 31", DeadlineUtils.formatShortDate("2026-12-31", includeTime = true))
        assertEquals("15d left", DeadlineUtils.formatDaysLeftBadge("2026-12-31T11:00:00.000Z", now))

        val teletalkOrg = GovtOrg(
            id = 99,
            name = "Teletalk Org",
            shortName = "TO",
            deadlineDateIso = "2026-12-31T11:00:00.000Z",
            govtSource = GovtSource.TELETALK
        )
        // Before 5:00 PM Dhaka (11:00Z): still visible
        assertFalse(DeadlineUtils.isDeadlinePassed(teletalkOrg, Instant.parse("2026-12-31T10:59:59Z")))
        // At exact 5:00 PM Dhaka: still visible
        assertFalse(DeadlineUtils.isDeadlinePassed(teletalkOrg, Instant.parse("2026-12-31T11:00:00Z")))
        // After 5:00 PM Dhaka (same date, 5:01 PM): disappears
        assertTrue(DeadlineUtils.isDeadlinePassed(teletalkOrg, Instant.parse("2026-12-31T11:01:00Z")))
    }

    @Test
    fun repositoryCurrentMonthOrgs_filtersAndSortsSoonestFirst() {
        val decLate = GovtOrg(
            id = 1,
            name = "Late Dec Org",
            shortName = "LDO",
            posts = listOf(JobPost(10, "Post A", organizationId = 1)),
            deadlineDateIso = "2026-12-31T11:00:00.000Z"
        )
        val decSoon = GovtOrg(
            id = 2,
            name = "Soon Dec Org",
            shortName = "SDO",
            posts = listOf(JobPost(20, "Post B", organizationId = 2)),
            deadlineDateIso = "2026-12-17T11:00:00.000Z"
        )
        val janOrg = GovtOrg(
            id = 3,
            name = "Next Month Org",
            shortName = "NMO",
            posts = listOf(JobPost(30, "Post C", organizationId = 3)),
            deadlineDateIso = "2027-01-14T11:00:00.000Z"
        )

        val referenceDate = LocalDate.of(2026, 12, 16)
        assertEquals(
            listOf(2, 1),
            JobRepository.getCurrentMonthOrgs(listOf(decLate, decSoon, janOrg), referenceDate).map { it.id }
        )

        val closedOrg = GovtOrg(
            id = 4,
            name = "Closed Org",
            shortName = "CLO",
            posts = listOf(JobPost(40, "Post D", organizationId = 4)),
            deadlineDateIso = "2026-12-10T11:00:00.000Z"
        )
        val noDateOrg = GovtOrg(
            id = 5,
            name = "No Date Org",
            shortName = "NDO",
            posts = listOf(JobPost(50, "Post E", organizationId = 5)),
            deadlineDateIso = null
        )
        assertEquals(
            listOf(2, 1, 3, 4, 5),
            JobRepository.sortByDaysLeftAscending(
                listOf(noDateOrg, decLate, closedOrg, janOrg, decSoon),
                referenceDate
            ).map { it.id }
        )
    }

    @Test
    fun appUpdateManager_parsesReleaseAndComparesSemver() {
        val releaseJson = """
            {
              "tag_name": "v1.2.0",
              "name": "Release 1.2.0",
              "body": "Bug fixes and widget improvements",
              "draft": false,
              "assets": [
                {
                  "name": "app-release.apk",
                  "size": 6258284,
                  "browser_download_url": "https://github.com/tonmoyislam250/Job-track/releases/download/v1.2.0/app-release.apk"
                }
              ]
            }
        """.trimIndent()

        val release = AppUpdateManager.parseLatestRelease(releaseJson)
        assertNotNull(release)
        assertEquals("v1.2.0", release!!.tagName)
        assertEquals(
            "https://github.com/tonmoyislam250/Job-track/releases/download/v1.2.0/app-release.apk",
            release.apkDownloadUrl
        )
        assertTrue(AppUpdateManager.isNewerVersion("v1.2.0", "1.0"))
        assertTrue(AppUpdateManager.isNewerVersion("1.0.1", "1.0"))
        assertFalse(AppUpdateManager.isNewerVersion("v1.0", "1.0"))
        assertFalse(AppUpdateManager.isNewerVersion("v0.9.9", "1.0"))
        assertEquals(
            "v1.0.5",
            AppUpdateManager.extractTagFromReleaseUrl(
                "https://github.com/tonmoyislam250/Job-track/releases/tag/v1.0.5"
            )
        )

        val atomXml = """
            <feed>
              <entry>
                <id>tag:github.com,2008:Repository/1/v1.0.9</id>
                <link rel="alternate" href="https://github.com/tonmoyislam250/Job-track/releases/tag/v1.0.9"/>
                <content type="html">&lt;h3&gt;What&#39;s Changed&lt;/h3&gt;&lt;ul&gt;&lt;li&gt;Added changelog in update dialog&lt;/li&gt;&lt;li&gt;Fixed Settings scroll lag&lt;/li&gt;&lt;/ul&gt;</content>
              </entry>
            </feed>
        """.trimIndent()
        val parsedNotes = AppUpdateManager.parseNotesFromAtom(atomXml, "v1.0.9")
        assertTrue(parsedNotes.contains("What's Changed"))
        assertTrue(parsedNotes.contains("• Added changelog in update dialog"))
        assertTrue(parsedNotes.contains("• Fixed Settings scroll lag"))
    }

    @Test
    fun bdjobsPrivateApi_parsesAndGroupsCompanyPosts() {
        val samplePrivateJson = """
            {
              "message": "Success",
              "statuscode": "1",
              "data": [
                {
                  "Jobid": "1568307",
                  "jobTitle": "Chemist",
                  "companyName": "Wasi Beauty Care",
                  "deadlineDB": "2026-12-26T00:00:00Z",
                  "experience": "0 to 4 years",
                  "location": "Savar city",
                  "Vacancies": 2,
                  "Salary": {
                    "MinSalary": 20000,
                    "MaxSalary": 40000,
                    "IsNegotiable": false,
                    "HideSalary": false
                  }
                },
                {
                  "Jobid": "1568308",
                  "jobTitle": "Quality Officer",
                  "companyName": "Wasi Beauty Care",
                  "deadlineDB": "2026-12-22T00:00:00Z",
                  "experience": "1 to 3 years",
                  "location": "Savar city",
                  "Vacancies": 1,
                  "Salary": {
                    "MinSalary": 0,
                    "MaxSalary": 0,
                    "IsNegotiable": true,
                    "HideSalary": false
                  }
                }
              ],
              "common": {
                "totalpages": 100
              }
            }
        """.trimIndent()

        val (totalPages, orgs) = BdjobsPrivateApiClient.parsePrivateJobsPage(samplePrivateJson)
        assertEquals(100, totalPages)
        assertEquals(1, orgs.size)

        val company = orgs.first()
        assertEquals("Wasi Beauty Care", company.name)
        assertEquals("PVT", company.shortName)
        assertEquals(JobSector.PRIVATE, company.sector)
        assertEquals("2026-12-22T00:00:00Z", company.deadlineDateIso)
        assertEquals(2, company.posts.size)
        assertEquals("2", company.posts[0].vacancy)
        assertEquals("Savar city • 0 to 4 years • ৳20000–40000", company.posts[0].metaSubtitle)
        assertEquals("https://bdjobs.com/h/details/1568307", company.posts[0].applicationSite)
    }

    @Test
    fun sortPostsByVacancyDescending_putsHighestVacancyFirst() {
        val posts = listOf(
            com.example.jobwidget.data.JobPost(id = 1, jobTitle = "Not Specific Role", organizationId = 1, vacancy = null, vacancyNotSpecific = true),
            com.example.jobwidget.data.JobPost(id = 2, jobTitle = "Small Role", organizationId = 1, vacancy = "3"),
            com.example.jobwidget.data.JobPost(id = 3, jobTitle = "Large Role", organizationId = 1, vacancy = "1,250"),
            com.example.jobwidget.data.JobPost(id = 4, jobTitle = "Medium Role", organizationId = 1, vacancy = "45"),
            com.example.jobwidget.data.JobPost(id = 5, jobTitle = "Unknown Role", organizationId = 1, vacancy = null, vacancyNotSpecific = false)
        )

        val sorted = JobRepository.sortPostsByVacancyDescending(posts)

        assertEquals(listOf(3, 4, 2, 1, 5), sorted.map { it.id })
    }

    @Test
    fun jwtUtils_extractsAndInspectsExpiryAndAccount() {
        val sampleJwt =
            "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpZCI6MSwibmFtZSI6IlRvbm1veSIsImVtYWlsIjoidG9ubW95QGV4YW1wbGUuY29tIiwiZXhwIjoxODAwMDAwMDAwfQ.signature12345"

        assertEquals(sampleJwt, JwtUtils.extractJwtToken("Authorization: Bearer $sampleJwt"))

        val validStatus = JwtUtils.inspectToken(sampleJwt, nowEpochSec = 1790000000L)
        assertTrue(validStatus.isValidFormat)
        assertFalse(validStatus.isExpired)
        assertEquals("Tonmoy • tonmoy@example.com", validStatus.accountLabel)

        val expiredStatus = JwtUtils.inspectToken(sampleJwt, nowEpochSec = 1800000001L)
        assertTrue(expiredStatus.isValidFormat)
        assertTrue(expiredStatus.isExpired)

        val emptyStatus = JwtUtils.inspectToken("")
        assertTrue(emptyStatus.isEmpty)
        assertFalse(emptyStatus.isExpired)
    }

    @Test
    fun bdjobsJobDetails_parsesAgeResponsibilitiesAndRequirements() {
        val sampleDetailJson = """
            {
              "statuscode": "0",
              "message": "Success",
              "data": [
                {
                  "JobId": "1568297",
                  "Age": "24 to 38 years",
                  "JobLocation": "Dhaka",
                  "experience": "<ul><li>1 to 5 years</li><li>Hotel, Resort</li></ul>",
                  "JobDescription": "<ul><li>Manage branch operations.</li><li>Improve guest service.</li></ul>",
                  "EducationRequirements": "<ul><li>BBA in Hospitality Management</li></ul>",
                  "AdditionJobRequirements": "<ul><li>Fluent in English &amp; Bangla.</li></ul>",
                  "SkillsRequired": "Hospitality Management, Team Leadership"
                }
              ]
            }
        """.trimIndent()

        val parsed = BdjobsPrivateApiClient.parseJobDetailJson(sampleDetailJson)
        assertNotNull(parsed)
        assertEquals("24 to 38 years", parsed!!.age)
        assertEquals("Dhaka", parsed.location)
        assertEquals("1 to 5 years", parsed.experience)
        assertTrue(parsed.responsibilities!!.contains("• Manage branch operations."))
        assertTrue(parsed.responsibilities!!.contains("• Improve guest service."))
        assertTrue(parsed.requirements!!.contains("Education"))
        assertTrue(parsed.requirements!!.contains("Fluent in English & Bangla."))
        assertTrue(parsed.requirements!!.contains("Hospitality Management, Team Leadership"))

        // Verify exact Prime Essential Store structure (JobId 1568265)
        val primeJson = """
            {
              "statuscode": "0",
              "message": "Success",
              "data": [
                {
                  "JobId": "1568265",
                  "Age": "20 to 30 years",
                  "JobLocation": "Dhaka",
                  "experience": "<ul><li>1 to 3 years</li><li>Freshers are also encouraged to apply.</li></ul>",
                  "JobDescription": "<p><strong>Key Job Responsibilities:</strong></p><ul><li><p>Order Confirmation: Call customers to confirm orders placed via our website.</p></li><li><p>Omnichannel Support: Respond professionally to customer messages.</p></li></ul>",
                  "EducationRequirements": "<ul><li>Higher Secondary</li><li>Bachelor/Honors</li></ul>",
                  "AdditionJobRequirements": "<ul><li>Age 20 to 30 years</li><li>Only Female</li></ul>",
                  "SkillsRequired": ""
                }
              ]
            }
        """.trimIndent()

        val primeParsed = BdjobsPrivateApiClient.parseJobDetailJson(primeJson)
        assertNotNull(primeParsed)
        assertEquals("20 to 30 years", primeParsed!!.age)
        assertEquals("1 to 3 years", primeParsed.experience)
        assertTrue(primeParsed.responsibilities!!.contains("Order Confirmation"))
        assertTrue(primeParsed.requirements!!.contains("Higher Secondary"))
        assertTrue(primeParsed.requirements!!.contains("Only Female"))
    }

    @Test
    fun bdjobsIndustries_andApiV1Parsing_supportAll28IndustriesAndStringSalary() {
        assertEquals(29, BdjobsIndustries.ALL.size)
        assertEquals(BdjobsIndustries.ALL_JOBS_INDUSTRY_ID, BdjobsIndustries.ALL.first().id)
        assertEquals("All Jobs", BdjobsIndustries.findById(BdjobsIndustries.ALL_JOBS_INDUSTRY_ID).name)
        assertEquals(1, BdjobsIndustries.DEFAULT_INDUSTRY_ID)
        assertEquals("Bank/ Non-Bank Fin. Institution", BdjobsIndustries.findById(1).name)
        assertEquals("Others", BdjobsIndustries.findById(-10).name)
        assertEquals("Bank/ Non-Bank Fin. Institution", BdjobsIndustries.findById(99999).name)
        assertEquals(
            "https://api.bdjobs.com/jobs/api/v1/JobSearch/GetJobSearch?rpp=50&pg=1",
            BdjobsPrivateApiClient.buildSearchUrl(
                industryId = BdjobsIndustries.ALL_JOBS_INDUSTRY_ID,
                page = 1,
                pageSize = 50
            )
        )
        assertEquals(
            "https://api.bdjobs.com/jobs/api/v1/JobSearch/GetJobSearch?industry=11&rpp=50&pg=2",
            BdjobsPrivateApiClient.buildSearchUrl(industryId = 11, page = 2, pageSize = 50)
        )

        val apiV1Json = """
            {
              "message": "Success",
              "statuscode": "1",
              "premiumData": [
                {
                  "Jobid": "1567743",
                  "jobTitle": "Application Security Engineer",
                  "companyName": "Nagad Limited",
                  "deadlineDB": "2026-12-26T00:00:00Z",
                  "experience": "At least 5 years",
                  "location": "Dhaka",
                  "Vacancies": 1,
                  "Salary": "--"
                }
              ],
              "data": [
                {
                  "Jobid": "1568010",
                  "jobTitle": "Treasury Officer",
                  "companyName": "BRAC Saajan Exchange Limited (BSEL)",
                  "deadlineDB": "2027-01-14T00:00:00Z",
                  "experience": "NA",
                  "location": "Merul Badda",
                  "Vacancies": 1,
                  "Salary": "Tk. 25000 - 30000 (Monthly)"
                }
              ],
              "common": {
                "totalpages": 3
              }
            }
        """.trimIndent()

        val (totalPages, orgs) = BdjobsPrivateApiClient.parsePrivateJobsPage(apiV1Json)
        assertEquals(3, totalPages)
        assertEquals(2, orgs.size)

        val nagad = orgs.first { it.name == "Nagad Limited" }
        assertEquals("Dhaka • At least 5 years", nagad.posts.first().metaSubtitle)

        val bsel = orgs.first { it.name.startsWith("BRAC Saajan") }
        assertEquals("Merul Badda • Tk. 25000 - 30000 (Monthly)", bsel.posts.first().metaSubtitle)
        assertEquals(null, bsel.experienceText)
    }

    @Test
    fun bpscAndBscsParsers_extractCircularsDatesAndPdfs() {
        val sampleBpscHtml = """
            <table>
              <tr class="table-tr">
                <td class="table-td" data-column="id">১</td>
                <!-- <td class="table-td">12/7/2026</td>-->
                <td class="table-td" data-column="title">৫১ তম বি.সি.এস (বিশেষ) পরীক্ষা-২০২৬ এর লিখিত পরীক্ষা সংক্রান্ত প্রেস বিজ্ঞপ্তি</td>
                <td class="table-td" data-column="pdf">
                  <a class="table-td-icon" href="https://objectstorage.ap-dcc-gazipur-1.oraclecloud15.com/n/a/b/B/o/circular51.pdf">pdf</a>
                </td>
                <td class="table-td" data-column="exam_type"><span>বিসিএস পরীক্ষা</span></td>
                <td class="table-td centered print-none"><a href="/pages/psc-exams/bcs-51-notice">দেখুন</a></td>
              </tr>
              <tr class="table-tr">
                <td class="table-td" data-column="id">২</td>
                <!-- <td class="table-td">12/13/2026</td>-->
                <td class="table-td" data-column="title">উপসহকারী প্রকৌশলী পদের নিয়োগ বিজ্ঞপ্তি</td>
                <td class="table-td" data-column="files">
                  <a class="table-td-icon" href="/uploads/noncadre.pdf">pdf</a>
                </td>
                <td class="table-td" data-column="exam_type"><span>নন-ক্যাডার পরীক্ষা</span></td>
                <td class="table-td centered print-none"><a href="/pages/notices/nc-notice">দেখুন</a></td>
              </tr>
            </table>
        """.trimIndent()

        val bpscOrgs = BpscApiClient.parseBpscHtml(sampleBpscHtml)
        assertEquals(2, bpscOrgs.size)
        assertEquals(GovtSource.BPSC, bpscOrgs[0].govtSource)
        assertEquals("BPSC • BCS", bpscOrgs[0].shortName)
        assertEquals("2026-12-07", bpscOrgs[0].jobCreatedAt)
        assertEquals("https://objectstorage.ap-dcc-gazipur-1.oraclecloud15.com/n/a/b/B/o/circular51.pdf", bpscOrgs[0].circularPdfUrl)
        assertTrue(bpscOrgs[0].id in 10_000_000..99_999_999)

        assertEquals("BPSC • NC", bpscOrgs[1].shortName)
        assertEquals("https://bpsc.gov.bd/uploads/noncadre.pdf", bpscOrgs[1].circularPdfUrl)
        assertEquals("2026-12-13", bpscOrgs[1].jobCreatedAt)

        val bscsDomJson = """
            "[{\"title\":\"Assistant Director of Bangladesh Bank\",\"rowText\":\"31-12-2026\",\"requirements\":\"Four year Honors/Masters degree with minimum CGPA 3.00\",\"pdfUrl\":\"https://erecruitment.bb.org.bd/onlineapp/circular_ad.pdf\",\"detailUrl\":\"https://erecruitment.bb.org.bd/onlineapp/joblist.php\"}]"
        """.trimIndent()
        val bscsOrgs = BscsPortalActivity.parseBscsDomJson(bscsDomJson)
        assertEquals(1, bscsOrgs.size)
        assertEquals(GovtSource.BSCS, bscsOrgs[0].govtSource)
        assertEquals("BB BSCS", bscsOrgs[0].shortName)
        assertEquals("Assistant Director of Bangladesh Bank", bscsOrgs[0].name)
        assertEquals("Four year Honors/Masters degree with minimum CGPA 3.00", bscsOrgs[0].posts.first().requirementsText)
        assertEquals("2026-12-31", bscsOrgs[0].deadlineDateIso)
        assertEquals("https://erecruitment.bb.org.bd/onlineapp/circular_ad.pdf", bscsOrgs[0].circularPdfUrl)
        assertTrue(bscsOrgs[0].id in 100_000_000..199_999_999)

        assertEquals("2026-12-28", BscsPortalActivity.extractDateIso("Last Date: 28 Dec 2026"))
        assertEquals("2026-12-31", BscsPortalActivity.extractDateIso("Deadline Dec 31, 2026"))
        assertEquals("2027-01-14", BscsPortalActivity.extractDateIso("14/01/2027"))
    }

    @Test
    fun ntrcaArmyNavyParsers_extractCircularsAndMedia() {
        val sampleNtrcaHtml = """
            <table>
              <tr class="table-tr">
                <td class="table-td" data-column="id">১</td>
                <!-- <td class="table-td">11/19/2026</td>-->
                <td class="table-td" data-column="title">৮ম এনটিআরসিএ গণবিজ্ঞপ্তি ও নিয়োগ বিজ্ঞপ্তি ২০২৬</td>
                <td class="table-td" data-column="files">
                  <a class="table-td-icon" href="https://objectstorage.ap-dcc-gazipur-1.oraclecloud15.com/n/a/b/V/o/office-ntrca/ntrca8.pdf">pdf</a>
                </td>
                <td class="table-td centered print-none"><a href="/pages/notices/ntrca8">দেখুন</a></td>
              </tr>
            </table>
        """.trimIndent()
        val ntrcaOrgs = NtrcaApiClient.parseNtrcaHtml(sampleNtrcaHtml)
        assertEquals(1, ntrcaOrgs.size)
        assertEquals(GovtSource.NTRCA, ntrcaOrgs[0].govtSource)
        assertEquals("2026-11-19", ntrcaOrgs[0].jobCreatedAt)
        assertTrue(ntrcaOrgs[0].id in 200_000_000..299_999_999)

        val sampleArmyNews = """
            <table>
              <tr>
                <td>1</td><td>18/11/2026</td>
                <td><a href="https://join.army.mil.bd/home/page/news-view/ABC">৯৮তম বিএমএ দীর্ঘমেয়াদি কোর্স</a></td>
                <td><a href="https://join.army.mil.bd/upl/doc/news/bma98.pdf">Download</a></td>
              </tr>
            </table>
        """.trimIndent()
        val armyOrgs = DefenseForcesApiClient.parseArmyHtml(sampleArmyNews)
        assertEquals(1, armyOrgs.size)
        assertEquals(GovtSource.ARMY, armyOrgs[0].govtSource)
        assertEquals("2026-11-18", armyOrgs[0].jobCreatedAt)
        assertEquals("https://join.army.mil.bd/upl/doc/news/bma98.pdf", armyOrgs[0].circularPdfUrl)
        assertTrue(armyOrgs[0].id in 300_000_000..399_999_999)

        val sampleNavyBatchJson = """
            {"data":{"status":"200","data":{"officer":[{"candidate_type":"Officer Cadet","name":"OC-2027B","circular_start_date":"2026-11-20 00:00:00","circular_close_date":"2027-01-07 23:59:00","circular_pdf":"https://pub-a20.r2.dev/oc2027b.pdf"}]}}}
        """.trimIndent()
        val navyOrgs = DefenseForcesApiClient.parseNavyRunningBatchJson(sampleNavyBatchJson)
        assertEquals(1, navyOrgs.size)
        assertEquals(GovtSource.NAVY, navyOrgs[0].govtSource)
        assertEquals("2027-01-07", navyOrgs[0].deadlineDateIso)
        assertEquals("https://pub-a20.r2.dev/oc2027b.pdf", navyOrgs[0].circularPdfUrl)
        assertTrue(navyOrgs[0].id in 400_000_000..499_999_999)
    }

    @Test
    fun govBdSslHelper_onlyAllowsGovMilAndOracleHosts() {
        assertTrue(GovBdSslHelper.isGovFallbackHost("ntrca.gov.bd"))
        assertTrue(GovBdSslHelper.isGovFallbackHost("bpsc.gov.bd"))
        assertTrue(GovBdSslHelper.isGovFallbackHost("join.army.mil.bd"))
        assertTrue(GovBdSslHelper.isGovFallbackHost("objectstorage.ap-dcc-gazipur-1.oraclecloud15.com"))
        assertFalse(GovBdSslHelper.isGovFallbackHost("example.com"))
        assertFalse(GovBdSslHelper.isGovFallbackHost("evilgov.bd"))
        assertFalse(GovBdSslHelper.isGovFallbackHost(null))
    }
}
