package app.smallthingz.injector

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import org.json.JSONObject
import java.util.UUID

/** One-use, short-lived dispatch tickets; an exported intent cannot manufacture a permission grant. */
internal object ControlPermissionRequests {
    private data class Ticket(val caller: ControlAccess.Caller, val capability: Capability,
        val expires: Long, val finished: () -> Unit, val failed: (Exception) -> Unit)
    private val tickets = mutableMapOf<String, Ticket>()
    private val expiry = java.util.concurrent.ScheduledThreadPoolExecutor(1).apply {
        setKeepAliveTime(10, java.util.concurrent.TimeUnit.SECONDS) // seconds; there is no permanent idle permission worker
        allowCoreThreadTimeOut(true)
        removeOnCancelPolicy = true
    }
    @Synchronized fun issue(caller: ControlAccess.Caller, capability: Capability, finished: () -> Unit, failed: (Exception) -> Unit): String {
        check(tickets.size < 16) { "Too many pending permission requests." }
        val token = UUID.randomUUID().toString()
        tickets[token] = Ticket(caller, capability, SystemClock.elapsedRealtime() + 120_000, finished, failed)
        try { expiry.schedule({ cancel(token) }, 120, java.util.concurrent.TimeUnit.SECONDS) }
        catch (failure: RuntimeException) { tickets.remove(token); throw failure }
        return token
    }
    fun cancel(token: String) {
        synchronized(this) { tickets.remove(token) }?.finished?.invoke()
    }
    fun consume(context: Context, token: String,
        dispatch: (Capability, () -> Unit, (Exception?) -> Unit) -> Unit) {
        val ticket = synchronized(this) { tickets.remove(token) } ?: return
        val completed = java.util.concurrent.atomic.AtomicBoolean()
        val finish: (Exception?) -> Unit = { failure ->
            if (completed.compareAndSet(false, true)) {
                try { if (failure != null) ticket.failed(failure) }
                finally { ticket.finished() }
            }
        }
        try {
            if (ticket.expires < SystemClock.elapsedRealtime()) {
                finish(null)
                return
            }
            val handedOff = ControlAccess.dispatchManagement(context, ticket.caller) {
                dispatch(ticket.capability, { requireNotNull(ticket.caller.authorization).requireAccess() }, finish)
                true
            } == true
            if (!handedOff) finish(null)
        } catch (failure: Exception) {
            // Storage/unavailable is not a new grant and must not escape the Activity callback.
            // No automatic retry: retain an unknown receipt and retire this consumed ticket.
            finish(failure)
        }
    }
}

internal class ControlAppMutations(private val context: Context) {
    fun mutate(tool: PluginTool,args: JSONObject,caller: ControlAccess.Caller, runtimeKey: String,
        finished: () -> Unit, complete:(JSONObject)->Unit): JSONObject? {
        val control=CatalogReplacementControl { action ->
            ControlAccess.dispatchManagement(context,caller) { action();true }==true
        }
        fun accepted()=JSONObject().put("status","succeeded")
        return when(tool) {
            PluginTool.SET_THEME -> {
                context.mainExecutor.execute {
                    try {
                        control.authorized {
                            ControlAppSettings.requestTheme(context, args.getString("mode"),
                                beforePersist = { requireNotNull(caller.authorization).requireAccess() }, complete = complete)
                        }
                    } catch (_: PluginInstallCancelled) { complete(JSONObject().put("status", "cancelled")) }
                    catch (error: Exception) {
                        complete(JSONObject().put("status", "unknown").withReceiptMessage(error.message.orEmpty()))
                    }
                }
                null // Durable completion owns this receipt; a lost response never resubmits a selection.
            }
            PluginTool.ADD_CATALOG -> {
                PluginCatalog(context).addSource(args.getString("url"),control);accepted()
            }
            PluginTool.INSTALL_CATALOG -> {
                val catalog=PluginCatalog(context);val entry=catalogEntry(catalog,args)
                require(entry.release.sha256==args.getString("sha256")) { "Catalog entry changed since review." }
                val plugin=catalog.installFromControl(entry,control)
                accepted().put("plugin_id",plugin.manifest.id).put("installation_id",plugin.installationId)
            }
            PluginTool.ADD_TILE -> {
                val activity=PluginHost.visibleSessionActivity(context)
                    ?: return JSONObject().put("status","needs_foreground").put("message","Open injector to request a tile.")
                context.mainExecutor.execute {
                    try {
                        control.authorized {
                            PluginQuickSettings.requestAdd(activity,args.getString("plugin_id"),args.getString("installation_id")) {
                                complete(JSONObject().put("status",if(it.ready) "succeeded" else "cancelled")
                                    .put("platform_result",it.platformResult))
                            }
                        }
                    } catch (_: PluginInstallCancelled) { complete(JSONObject().put("status","cancelled")) }
                    catch (error: Exception) { complete(JSONObject().put("status","failed").withReceiptMessage(error.message.orEmpty())) }
                }
                null // Receipt remains unknown until Android's result; reusing the key never repeats the prompt.
            }
            PluginTool.CHANGE_AUTOMATION -> {
                val automations=Automations(context);val id=args.getInt("automation_id")
                val activity=PluginHost.visibleSessionActivity(context)
                control.authorized {
                    when(args.getString("action")) {
                        "enable" -> accepted().put("automation",automationJson(automations.setEnabled(id,true)))
                        "disable" -> accepted().put("automation",automationJson(automations.setEnabled(id,false)))
                        "remove" -> { automations.remove(id);accepted() }
                        else -> {
                            val result=automations.executeFromControl(id,args.getString("action")=="restore",activity)
                            JSONObject().put("status",controlAutomationStatus(result.message))
                                .put("result",JSONObject().put("timestamp",result.timestampMillis).put("message",result.message))
                        }
                    }
                }
            }
            else -> control.authorized {
                when(tool) {
                    PluginTool.RESET_INPUTS, PluginTool.RESTORE_CHANGES -> {
                        val runtime = PluginRuntime(context)
                        val id = args.getString("plugin_id")
                        val generation = args.getString("installation_id")
                        val receipt = if (tool == PluginTool.RESET_INPUTS)
                            runtime.configureInputs(id,generation,emptyMap(),runtimeKey,reset=true)
                        else runtime.restoreChanges(id,generation,args.getLong("receipt_revision"),runtimeKey)
                        JSONObject().put("status",when(receipt.status) {
                            "success" -> "succeeded"; "fail" -> "failed"; else -> receipt.status
                        }).put("plugin_id",id).put("event",receipt.event).withReceiptMessage(receipt.message)
                    }
                    PluginTool.REMOVE_CATALOG -> { PluginCatalog(context).removeSource(args.getString("url"));accepted() }
                    PluginTool.EDIT_INCIDENTS -> {
                        val array=args.getJSONArray("incident_ids")
                        val ids=(0 until array.length()).map { array.getLong(it) }.distinct()
                        val runtime=PluginRuntime(context)
                        when(args.getString("action")) {
                            "delete" -> runtime.editIncidents(ids,true)
                            "acknowledge" -> runtime.setIncidentAcknowledged(ids,true)
                            else -> runtime.setIncidentAcknowledged(ids,false)
                        }
                        accepted().put("incident_ids",array)
                    }
                    PluginTool.REVOKE_INTEGRATION -> {
                        val client=ControlAccess.approvedClients(context).firstOrNull { it.clientId==args.getString("client_id") }
                        if(client!=null) check(ControlAccess.revoke(context,client.caller))
                        accepted()
                    }
                    PluginTool.ADD_AUTOMATION -> {
                        val value=args.getString("value")
                        val action=when(args.getString("action")) {
                            "launch_app" -> AutomationAction.LaunchApp(value)
                            "screen_timeout" -> AutomationAction.ScreenTimeout(value.toInt())
                            else -> AutomationAction.Haptics(when(value) { "true" -> true; "false" -> false; else -> error("Expected true or false.") })
                        }
                        accepted().put("automation",automationJson(Automations(context).add(action,args.getInt("interval_minutes"))))
                    }
                    PluginTool.REQUEST_PERMISSION -> {
                        val capability=Capability.valueOf(args.getString("permission").uppercase())
                        if (capability !in setOf(Capability.ROOT,Capability.SHIZUKU,Capability.DHIZUKU) &&
                            CapabilityAccess.overview(context).first { it.capability==capability }.state==CapabilityState.GRANTED)
                            return@authorized accepted().put("permission",args.getString("permission")).put("already_granted",true)
                        val token=ControlPermissionRequests.issue(caller,capability,finished) { failure ->
                            complete(JSONObject().put("status", "unknown")
                                .withReceiptMessage(failure.message ?: "Permission request outcome unconfirmed"))
                        }
                        try {
                            context.startActivity(Intent(context,PermissionsActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("control_permission_request",token))
                        } catch (failure: RuntimeException) {
                            ControlPermissionRequests.cancel(token)
                            throw failure
                        }
                        JSONObject().put("status","pending_user").put("permission",args.getString("permission"))
                            .put("message","Permission UI requested. Android may require injector in the foreground; get_permissions reports the actual grant.")
                    }
                    else -> error("Not an app mutation")
                }
            }
        }
    }
}

internal fun controlAutomationStatus(message: String): String = when {
    message in setOf("Setting applied.","Original setting restored.","Setting already matches.","Launch requested.") -> "succeeded"
    "could not be saved" in message || "could not be verified" in message || "could not complete" in message -> "unknown"
    else -> "failed"
}
