package dev.aicore.app.phone

import android.content.Intent
import android.net.Uri
import dev.aicore.app.BuildConfig
import dev.aicore.app.R
import smallthingz.ui.reverb.ReverbAboutDetails
import smallthingz.ui.reverb.ReverbProductTopBar
import smallthingz.ui.reverb.ReverbTheme

internal fun ReverbProductTopBar.openPhoneAbout(theme: ReverbTheme, onDismiss: () -> Unit): Boolean =
    openAbout(
        theme = theme,
        details = ReverbAboutDetails(
            name = context.getString(R.string.app_name),
            version = context.getString(R.string.rc_about_version, BuildConfig.VERSION_NAME),
            repositoryTitle = context.getString(R.string.rc_about_repository),
            repositoryLabel = PROJECT_REPOSITORY,
            repositoryError = context.getString(R.string.rc_control_source_unavailable),
        ),
        paneLabel = context.getString(R.string.rc_about_control),
        openRepository = {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$PROJECT_REPOSITORY")))
            }.isSuccess
        },
        onUserDismiss = onDismiss,
        onWindowDismissed = onDismiss,
    )

private const val PROJECT_REPOSITORY = "ItsMeSamey/control"
