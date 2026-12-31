package com.example.jobwidget

import com.example.jobwidget.data.JobSector
import com.example.jobwidget.data.NextjobzApiClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NextjobzApiClientTest {

    @Test
    fun encryptDecrypt_roundTrips() {
        val original = """{"pageNo":1,"pageSize":100,"intUserId":0}"""
        val encrypted = NextjobzApiClient.encrypt(original)
        val decrypted = NextjobzApiClient.decrypt(encrypted)
        assertEquals(original, decrypted)
    }

    @Test
    fun parsePrivateJobsJson_groupsByCompanyAndExtractsFields() {
        val json = """
            {
              "totalCount": 2,
              "data": [
                {
                  "jobMasterId": 90361,
                  "jobTitle": "Senior Manager- Legal",
                  "companyName": "Dekko ISHO Group",
                  "jobLocation": "Dhaka",
                  "workType": "Onsite",
                  "employmentType": "Full-Time",
                  "jobSkills": "Land Laws, Forest Regulations",
                  "toDate": "2027-01-28T18:00:00",
                  "url": "senior-manager-legal-IJOB202689726",
                  "intCompanyPhotoId": "79owOcIzfu",
                  "salaryRange": "Negotiable",
                  "isSalaryHidden": false,
                  "yearsOfExperience": "N/A",
                  "educationalDegreeName": "[\"LLB (Bachelor of Laws)\"]",
                  "jobDescription": "<p>Handle legal matters.</p>"
                },
                {
                  "jobMasterId": 90362,
                  "jobTitle": "Junior Legal Officer",
                  "companyName": "Dekko ISHO Group",
                  "jobLocation": "Dhaka",
                  "toDate": "2027-01-20T18:00:00",
                  "url": "junior-legal-officer-IJOB202689727"
                }
              ]
            }
        """.trimIndent()

        val orgs = NextjobzApiClient.parsePrivateJobsJson(json, isAkijFamily = false)
        assertEquals(1, orgs.size)
        val org = orgs.first()
        assertEquals("Dekko ISHO Group", org.name)
        assertEquals("NXTJ", org.shortName)
        assertEquals(JobSector.PRIVATE, org.sector)
        assertEquals("https://nextjobz.com.bd/api/Document/DownloadFile?id=79owOcIzfu", org.logoPath)
        assertEquals("2027-01-20", org.deadlineDateIso)
        assertEquals(2, org.posts.size)
        assertEquals("https://nextjobz.com.bd/jobs/senior-manager-legal-IJOB202689726", org.posts[0].applicationSite)
        assertTrue(org.posts[0].requirementsText.orEmpty().contains("LLB (Bachelor of Laws)"))
    }

    @Test
    fun parseGovtJobsJson_parsesEpochDeadlineAndDetails() {
        val json = """
            {
              "totalGovtCount": 1,
              "items": [
                {
                  "id": 2287,
                  "jobCode": "RVC1797875787702",
                  "jobTitle": "Assistant Accounts Officer",
                  "organizationName": "Department of Youth Development",
                  "organizationNameBn": "যুব উন্নয়ন অধিদপ্তর",
                  "salaryLowest": 12500,
                  "salaryHighest": 30230,
                  "grade": "১১",
                  "deadline": 1800439200,
                  "vacancyCount": 1,
                  "ageLowest": 18,
                  "ageHighest": 32,
                  "educationalRequirements": "[\"Master's in Commerce\"]",
                  "website": "https://djmu.gov.bd",
                  "applicationPortal": "https://djmu.teletalk.com.bd",
                  "memoNumber": "48.04.0000"
                }
              ]
            }
        """.trimIndent()

        val orgs = NextjobzApiClient.parseGovtJobsJson(json)
        assertEquals(1, orgs.size)
        val org = orgs.first()
        assertEquals("Department of Youth Development", org.name)
        assertEquals("GOVT", org.shortName)
        assertNotNull(org.deadlineDateIso)
        assertEquals("2027-01-20", org.deadlineDateIso)
        assertEquals("https://djmu.teletalk.com.bd", org.applicationSite)
        assertEquals("1", org.posts.first().vacancy)
        assertEquals("18 - 32 yrs", org.ageText)
    }

    @Test
    fun parseSpottedJobsJson_parsesItems() {
        val json = """
            {
              "statusCode": 200,
              "success": true,
              "result": {
                "items": [
                  {
                    "id": 84,
                    "title": "BSO - Agent Acquisition",
                    "companyName": "The Premier Bank PLC",
                    "logoUrl": null,
                    "deadline": "2026-12-31",
                    "url": "https://nextjobz.com.bd/spotted-jobs/bso-NJ-SP-1083"
                  }
                ],
                "totalPages": 1
              }
            }
        """.trimIndent()

        val orgs = NextjobzApiClient.parseSpottedJobsJson(json)
        assertEquals(1, orgs.size)
        val org = orgs.first()
        assertEquals("The Premier Bank PLC", org.name)
        assertEquals("SPOT", org.shortName)
        assertEquals("2026-12-31", org.deadlineDateIso)
        assertEquals("https://nextjobz.com.bd/nextjobzLogo.png", org.logoPath)
        assertEquals("https://nextjobz.com.bd/spotted-jobs/bso-NJ-SP-1083", org.applicationSite)
    }
}
