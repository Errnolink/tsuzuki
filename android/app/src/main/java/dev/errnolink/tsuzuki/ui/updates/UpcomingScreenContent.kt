package dev.errnolink.tsuzuki.ui.updates

import androidx.compose.runtime.Composable
import java.time.YearMonth
import mihon.feature.upcoming.UpcomingScreenModel
import tachiyomi.domain.manga.model.Manga

@Composable
fun UpcomingScreenContent(
    state: UpcomingScreenModel.State,
    setSelectedYearMonth: (YearMonth) -> Unit,
    onClickUpcoming: (Manga) -> Unit,
    showUpdatingMangas: () -> Unit,
    hideUpdatingMangas: () -> Unit,
    isPredictReleaseDate: Boolean,
) {
    DayReleases(state, setSelectedYearMonth, onClickUpcoming, showUpdatingMangas, hideUpdatingMangas, isPredictReleaseDate)
}
