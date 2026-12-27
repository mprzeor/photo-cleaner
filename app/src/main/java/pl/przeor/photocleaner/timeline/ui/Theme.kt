package pl.przeor.photocleaner.timeline.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Frame colour for files without a capture date in their metadata. */
val UndatedRed = Color(0xFFE53935)

/** Frame colour for photos whose capture date is not the one in their name. */
val OtherDateOrange = Color(0xFFFB8C00)

/** The same for text; darker in the light theme, to be readable there. */
val OtherDateOrangeText: Color
    @Composable get() = if (isSystemInDarkTheme()) OtherDateOrange else Color(0xFFA34700)

/** Frame colour for files not taken with a Samsung Galaxy. */
val ForeignBlue = Color(0xFF1E88E5)

/** Frame colour for files not named the way a Samsung Galaxy names them. */
val OtherNameGreen = Color(0xFF43A047)
