package dev.aicore.app.phone

import android.content.Intent
import android.net.Uri
import android.view.View
import dev.aicore.app.BuildConfig
import dev.aicore.app.R
import smallthingz.ui.reverb.ReverbAboutDetails
import smallthingz.ui.reverb.ReverbAboutDialog
import smallthingz.ui.reverb.ReverbProductIdentity
import smallthingz.ui.reverb.ReverbTheme

internal fun View.phoneAboutDialog(theme: ReverbTheme, identity: ReverbProductIdentity, onDismiss: () -> Unit) =
    ReverbAboutDialog(
        anchor = this,
        theme = theme,
        details = ReverbAboutDetails(
            identity = identity,
            paneLabel = context.getString(R.string.rc_about_control),
            name = context.getString(R.string.app_name),
            version = context.getString(R.string.rc_about_version, BuildConfig.VERSION_NAME),
            repositoryTitle = context.getString(R.string.rc_about_repository),
            repositoryLabel = PROJECT_REPOSITORY,
            repositoryError = context.getString(R.string.rc_control_source_unavailable),
        ),
        openRepository = {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$PROJECT_REPOSITORY")))
            }.isSuccess
        },
        onDismiss = onDismiss,
    )

private const val PROJECT_REPOSITORY = "SmallThingz/control"
