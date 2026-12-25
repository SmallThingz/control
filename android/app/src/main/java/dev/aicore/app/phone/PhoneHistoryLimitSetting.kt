package dev.aicore.app.phone

import android.content.Context
import dev.aicore.app.R
import smallthingz.ui.reverb.ReverbEnvironment
import smallthingz.ui.reverb.ReverbHistoryLimitSetting

internal class PhoneHistoryLimitSetting(
    context: Context, environment: ReverbEnvironment, inputAllowed: () -> Boolean, onChange: (Int) -> Unit,
) : ReverbHistoryLimitSetting(
    context, environment, context.getString(R.string.rc_settings_tool_history_limit),
    PhoneHistoryLimit.DEFAULT, PhoneHistoryLimit.MIN, PhoneHistoryLimit.MAX, PhoneHistoryLimit.LAST_STEP,
    PhoneHistoryLimit::step, PhoneHistoryLimit::capacity, inputAllowed, onChange,
)
