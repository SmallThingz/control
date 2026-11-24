import dev.aicore.app.phone.PhoneProviderConsentRequestCodes
import dev.aicore.app.phone.PhoneProviderConsentRequestCodesTest
import org.junit.internal.TextListener
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import kotlin.system.exitProcess

fun main() {
    val code = PhoneProviderConsentRequestCodes.settings(9_216)
    println("ORIGINAL_COLLISION code=" + code + " approvalOwns=" + PhoneProviderConsentRequestCodes.isApproval(code))
    val core = JUnitCore()
    core.addListener(TextListener(System.out))
    val result = core.run(Request.method(PhoneProviderConsentRequestCodesTest::class.java,
        "settingsLaunch9217PassesTheApprovalFirstResultGate"))
    println("NEGATIVE_COUNTS tests=" + result.runCount + " failures=" + result.failureCount + " ignored=" + result.ignoreCount)
    exitProcess(if (result.wasSuccessful()) 0 else 1)
}
