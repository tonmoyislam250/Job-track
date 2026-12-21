package com.example.jobwidget.data

data class BdjobsIndustry(
    val id: Int,
    val name: String
)

object BdjobsIndustries {
    const val ALL_JOBS_INDUSTRY_ID = 0
    const val DEFAULT_INDUSTRY_ID = 1

    val ALL: List<BdjobsIndustry> = listOf(
        BdjobsIndustry(ALL_JOBS_INDUSTRY_ID, "All Jobs"),
        BdjobsIndustry(3, "Agro based Industry"),
        BdjobsIndustry(21, "Airline/ Travel/ Tourism"),
        BdjobsIndustry(5, "Architecture/ Engineering/ Construction"),
        BdjobsIndustry(14, "Automobile/Industrial Machine"),
        BdjobsIndustry(1, "Bank/ Non-Bank Fin. Institution"),
        BdjobsIndustry(27, "E-commerce/F-commerce"),
        BdjobsIndustry(19, "Education"),
        BdjobsIndustry(8, "Electronics/ Consumer Durables"),
        BdjobsIndustry(15, "Energy/ Power/ Fuel"),
        BdjobsIndustry(23, "Entertainment/ Recreation"),
        BdjobsIndustry(26, "Fire, Safety & Protection"),
        BdjobsIndustry(24, "Food & Beverage Industry"),
        BdjobsIndustry(2, "Garments/ Textile"),
        BdjobsIndustry(18, "Govt./ Semi-Govt./ Autonomous"),
        BdjobsIndustry(20, "Hospital/ Diagnostic Center"),
        BdjobsIndustry(13, "Hotel/Restaurant"),
        BdjobsIndustry(11, "Information Technology (IT)"),
        BdjobsIndustry(16, "Logistics/ Transportation"),
        BdjobsIndustry(7, "Manufacturing (Heavy Industry)"),
        BdjobsIndustry(22, "Manufacturing (Light Industry)"),
        BdjobsIndustry(10, "Media (Satellite/ Print/ Online)/ Advertising/ Event Mgt."),
        BdjobsIndustry(17, "NGO/Development"),
        BdjobsIndustry(-10, "Others"),
        BdjobsIndustry(4, "Pharmaceuticals"),
        BdjobsIndustry(6, "Real Estate/ Development"),
        BdjobsIndustry(25, "Security Service"),
        BdjobsIndustry(12, "Telecommunication"),
        BdjobsIndustry(9, "Wholesale/ Retail/ Export-Import")
    )

    private val byId: Map<Int, BdjobsIndustry> = ALL.associateBy { it.id }

    fun findById(id: Int): BdjobsIndustry {
        return byId[id] ?: byId.getValue(DEFAULT_INDUSTRY_ID)
    }

    fun isValidId(id: Int): Boolean = byId.containsKey(id)
}
