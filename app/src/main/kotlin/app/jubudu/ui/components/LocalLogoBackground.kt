package app.jubudu.ui.components

import androidx.compose.runtime.staticCompositionLocalOf
import app.jubudu.domain.model.LogoBackground

/**
 * The user's chosen backing plate for bundled sender logos, provided once at
 * the app root (see `JubuduApp`) rather than threaded through every
 * [SenderAvatar] call site - avatars render in the inbox, conversations,
 * search, Finance and Alerts, and none of those screens otherwise care about
 * this preference.
 */
val LocalLogoBackground = staticCompositionLocalOf { LogoBackground.WHITE }
