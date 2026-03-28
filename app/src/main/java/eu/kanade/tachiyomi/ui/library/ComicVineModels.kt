package eu.kanade.tachiyomi.ui.library

import java.time.LocalDate

enum class DatePrecision {
    EXACT,
    MONTH_ONLY,
    YEAR_ONLY,
}

data class UpcomingIssue(
    val mangaId: Long,
    val mangaTitle: String,
    val thumbnailUrl: String?,
    val issueTitle: String,
    val issueNumber: String?,
    val storeDate: LocalDate,
    val displayDate: String,
    val datePrecision: DatePrecision,
    val coverUrl: String?,
    val description: String?,
    val amazonUrl: String? = null,
    val publisher: String? = null,
)

data class UpcomingDay(
    val date: LocalDate,
    val displayDate: String,
    val datePrecision: DatePrecision,
    val issues: List<UpcomingIssue>,
)
