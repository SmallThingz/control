package dev.aicore.app.phone.browser

import org.json.JSONObject

/** Only settled portable keys supersede local shared settings. Per-site,
 * excluded and unresolved conflict values remain unchanged. No preference
 * file is overwritten merely because a peer supplied a new record. */
internal object CenteralSettingsOverlay {
    fun merge(local: JSONObject, resolved: JSONObject, pending: Set<String>, defaults: JSONObject = JSONObject()): JSONObject {
        if (resolved.length()==0) return local
        val shared=local.optString("sharedSettings").takeIf(String::isNotEmpty)?.let(::JSONObject) ?: JSONObject(defaults.toString())
        var changed=!local.has("sharedSettings")
        for(name in resolved.keys()) if(name !in pending && (!shared.has(name) || shared.get(name).toString()!=resolved.get(name).toString())) {
            shared.put(name,resolved.get(name)); changed=true
        }
        if(changed) local.put("sharedSettings",shared.toString())
        return local
    }
}
