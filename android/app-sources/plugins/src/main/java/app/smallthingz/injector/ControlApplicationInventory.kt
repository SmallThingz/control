package app.smallthingz.injector

import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Catalog revision detects page shifts without retaining another complete inventory in memory. */
internal fun controlApplicationInventory(state: ApplicationCatalogState, filter: String,
    selected: Set<String>?, args: JSONObject, sessionUnavailable: ApplicationUnavailableReason? = null,
    settingsRevision: Long? = null): JSONObject {
    if (args.has("settings_revision") && args.getLong("settings_revision") != settingsRevision)
        return JSONObject().put("status", "conflict").put("settings_revision", settingsRevision ?: JSONObject.NULL)
            .put("message", "Application selection changed or is pending. Restart at offset 0.")
    val inventory = state.catalog?.apps.orEmpty().sortedBy { it.packageName }
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(JSONArray(listOf(filter, args.optString("section", "installed"), args.optString("query")))
        .toString().toByteArray(Charsets.UTF_8))
    for (app in inventory) {
        digest.update(JSONArray(listOf(app.packageName, app.label, app.uid, app.system, app.evidence.name,
            JSONArray(app.sharedPackages.sorted()))).toString().toByteArray(Charsets.UTF_8))
    }
    val revision = digest.digest().joinToString("") { "%02x".format(it) }
    if (args.has("inventory_revision") && args.getString("inventory_revision") != revision)
        return JSONObject().put("status", "conflict").put("inventory_revision", revision)
            .put("message", "Application inventory changed. Restart at offset 0.")
    val apps = inventory.filter {
        it.system == (args.optString("section", "installed") == "system") &&
            (it.label.contains(args.optString("query"), true) || it.packageName.contains(args.optString("query"), true))
    }
    return controlPage(apps, args) { controlApplicationDetailsItem(it, filter, selected, sessionUnavailable) }
        .put("inventory_revision", revision).put("loading", state.loading)
        .put("settings_revision", settingsRevision ?: JSONObject.NULL)
        .put("selection_source", "saved_inputs")
        .put("error", state.error ?: JSONObject.NULL).put("notice", state.catalog?.notice ?: JSONObject.NULL)
}
