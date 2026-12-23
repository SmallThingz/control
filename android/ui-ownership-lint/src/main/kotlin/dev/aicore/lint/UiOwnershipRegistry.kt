package dev.aicore.lint

import com.android.tools.lint.client.api.IssueRegistry
import com.android.tools.lint.client.api.Vendor
import com.android.tools.lint.detector.api.CURRENT_API

class UiOwnershipRegistry : IssueRegistry() {
    override val api = CURRENT_API
    override val issues = listOf(UiAppearanceDetector.ISSUE, UiThemeDetector.ISSUE)
    override val vendor = Vendor(vendorName = "Control")
}
