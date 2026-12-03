package app.smallthingz.injector

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.rosan.dhizuku.api.Dhizuku
import rikka.shizuku.Shizuku
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.util.Base64

internal class ControlAppReads(
    contextProvider: () -> Context,
    private val incidentReader: () -> List<PluginIncident>,
) {
    constructor(context: Context) : this({ context }, { readStoredPluginIncidents(context) })

    private val context by lazy(contextProvider)
    private val store by lazy { PluginStore(context) }
    private val runtime by lazy { PluginRuntime(context) }
    fun read(tool: PluginTool, args: JSONObject): JSONObject = when(tool) {
        PluginTool.SETTINGS -> ControlAppSettings.read(context)
        PluginTool.APPLICATION_DETAILS -> ControlApplicationDetails(context).read(args)
        PluginTool.LAUNCHER_TARGETS -> readControlLauncherTargets(context, args)
        PluginTool.APPLICATIONS -> {
            val plugin = store.get(args.getString("plugin_id"))
            if (plugin == null) JSONObject().put("status","not_found") else {
                val input = requireNotNull(plugin.manifest.ui?.inputs?.singleOrNull {
                    it.type == PluginInputType.APPLICATIONS
                }) { "Plugin does not have one application grid." }
                val filter = requireNotNull(input.applicationFilter)
                val state = InstalledApplicationCatalog.snapshot(context,filter,args.optBoolean("refresh",false))
                val selection = readControlApplicationSettings(context, plugin, input)
                val page = controlApplicationInventory(state, filter, selection.savedSelection, args,
                    selection.sessionUnavailable, selection.settingsRevision)
                    .put("installation_id",plugin.installationId).put("input_id", input.id)
                    .put("selection_status", selection.status)
                if (selection.status == "conflict" || store.get(plugin.manifest.id)?.installationId != plugin.installationId)
                    JSONObject().put("status", "conflict") else page
            }
        }
        PluginTool.PERMISSIONS -> {
            val shizuku = runCatching {
                if(!Shizuku.pingBinder()) CapabilityState.UNAVAILABLE
                else if(Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED) CapabilityState.GRANTED
                else CapabilityState.NEEDS_CONSENT
            }.getOrDefault(CapabilityState.UNKNOWN)
            val dhizuku = runCatching {
                if(!Dhizuku.init(context)) CapabilityState.UNAVAILABLE
                else if(Dhizuku.isPermissionGranted()) CapabilityState.GRANTED else CapabilityState.NEEDS_CONSENT
            }.getOrDefault(CapabilityState.UNKNOWN)
            JSONObject().put("permissions",JSONArray(CapabilityAccess.overview(context,shizuku,dhizuku).map {
                JSONObject().put("permission",it.capability.name.lowercase()).put("name",it.title)
                    .put("state",it.state.name.lowercase())
            })).put("root_state_is_last_check",true)
        }
        PluginTool.CATALOGS -> controlNamedPage(PluginCatalog(context).sources(),args,"catalogs") {
            JSONObject().put("url",it.url).put("document_url",it.documentUrl).put("sha256",it.sha256).put("builtin",it.builtin)
        }
        PluginTool.CATALOG_ENTRIES -> {
            val catalog=PluginCatalog(context)
            val listing=catalog.loadListing(catalogSource(catalog,args))
            controlPage(listing.entries,args) { entryJson(it) }.put("stale",listing.stale)
                .put("refresh_error",listing.refreshError ?: JSONObject.NULL)
        }
        PluginTool.CATALOG_MANIFEST -> {
            val catalog=PluginCatalog(context);val entry=catalogEntry(catalog,args)
            // Reuse the verified source manifest used for installation review.
            textChunk(catalog.manifestDocument(entry).toString(),args).put("entry",entryJson(entry))
        }
        PluginTool.INCIDENTS -> {
            val rows=incidentReader().filter { !args.has("plugin_id") || it.pluginId==args.getString("plugin_id") }
            if(args.optBoolean("grouped",true)) controlPage(groupPluginIncidents(rows),args) { group ->
                incidentJson(group.latest).put("group_id",group.ids.min()).put("occurrence_count",group.occurrences.size)
                    .put("acknowledged",group.acknowledged).put("recovery_verified",group.verified)
            } else controlPage(rows.sortedByDescending { it.id },args,::incidentJson)
        }
        PluginTool.INCIDENT -> incidentReader().firstOrNull { it.id==args.getLong("incident_id") }
            ?.let { textChunk(it.diagnostic(),args).put("incident",incidentJson(it)) }
            ?: JSONObject().put("status","not_found")
        PluginTool.INCIDENT_OCCURRENCES -> {
            val group = groupPluginIncidents(incidentReader()).firstOrNull { it.ids.min() == args.getLong("group_id") }
            if (group == null) JSONObject().put("status", "not_found")
            else controlPage(group.occurrences.sortedBy { it.id }, args, ::incidentJson)
                .put("group_id", args.getLong("group_id"))
        }
        PluginTool.HISTORY -> controlPage(runtime.listReceipts(args.getString("plugin_id")),args) {
            JSONObject().put("receipt_key",it.key).put("plugin_id",it.id).put("event",it.event)
                .put("status",it.status).put("revision",it.revision)
                .put("installation_id",it.generation ?: JSONObject.NULL)
                .put("message",it.message.substringBefore('\n').take(512))
        }
        PluginTool.LOG -> {
            val key=args.getString("receipt_key");val receipt=runtime.status(key)
            if(receipt==null || receipt.id!=args.getString("plugin_id")) JSONObject().put("status","not_found")
            else textChunk(runtime.log(key).orEmpty(),args)
        }
        PluginTool.FILES -> {
            val plugin=store.get(args.getString("plugin_id"))
            if(plugin==null) JSONObject().put("status","not_found") else {
                val base=plugin.directory.toPath()
                val paths=Files.walk(base).use { stream -> stream.filter { Files.isRegularFile(it,NOFOLLOW_LINKS) }
                    .map { base.relativize(it).toString() }.sorted().toArray().map { it as String } }
                controlPage(paths,args) { JSONObject().put("path",it).put("size",Files.size(base.resolve(it))) }
                    .put("installation_id",plugin.installationId)
            }
        }
        PluginTool.FILE -> {
            val plugin=store.get(args.getString("plugin_id"))
            if(plugin==null) JSONObject().put("status","not_found")
            else if(plugin.installationId!=args.getString("installation_id")) JSONObject().put("status","conflict")
            else {
                val relative=PluginManifest.path(args.getString("path"))
                val base=plugin.directory.toPath()
                var path=base
                require(!Files.isSymbolicLink(base))
                for(segment in relative.split('/')) { path=path.resolve(segment);require(!Files.isSymbolicLink(path)) }
                require(Files.isRegularFile(path,NOFOLLOW_LINKS))
                FileChannel.open(path,READ,NOFOLLOW_LINKS).use { channel ->
                    val offset=args.optLong("offset",0);channel.position(offset)
                    val buffer=ByteBuffer.allocate(3072);channel.read(buffer)
                    binaryChunk(buffer.array().copyOf(buffer.position()),offset,channel.size())
                }.put("installation_id",plugin.installationId)
            }
        }
        PluginTool.CRASHES -> if (Build.VERSION.SDK_INT < 30)
            JSONObject().put("items",JSONArray()).put("total",0).put("next_offset",JSONObject.NULL).put("available",false)
        else controlPage(exits().filter { args.optBoolean("include_expected") ||
            it.reason !in setOf(ApplicationExitInfo.REASON_EXIT_SELF,ApplicationExitInfo.REASON_PACKAGE_UPDATED) },args) {
                JSONObject().put("pid",it.pid).put("timestamp",it.timestamp).put("reason",it.reason)
                    .put("status",it.status).put("description",it.description?.take(1024) ?: JSONObject.NULL)
                    .put("process",it.processName)
            }.put("available",Build.VERSION.SDK_INT>=30)
        PluginTool.CRASH_TRACE -> if (Build.VERSION.SDK_INT < 30)
            JSONObject().put("status","unavailable").put("available",false)
        else {
            val exit=exits().firstOrNull { it.pid==args.getInt("pid") && it.timestamp==args.getLong("timestamp") }
            val stream=exit?.traceInputStream
            if(stream==null) JSONObject().put("status","not_found")
            else stream.use {
                val offset=args.optLong("offset",0);require(offset<=32*1024*1024)
                var remaining=offset
                while(remaining>0) { val skipped=it.skip(remaining);if(skipped>0) remaining-=skipped else {
                    if(it.read()==-1) break;remaining--
                } }
                val bytes=if(remaining>0) byteArrayOf() else readControlBytes(it,3073)
                JSONObject().put("encoding","base64").put("data",Base64.getEncoder().encodeToString(bytes.take(3072).toByteArray()))
                    .put("next_offset",if(bytes.size>3072) offset+3072 else JSONObject.NULL)
            }
        }
        PluginTool.INTEGRATIONS -> controlNamedPage(ControlAccess.approvedClients(context),args,"integrations") {
            JSONObject().put("client_id",it.clientId).put("package",it.caller.packageName)
                .put("label",it.label).put("scope",if (it.scopeNames.toSet() == PluginTool.entries.map { tool -> tool.wireName }.toSet())
                    it.scope.name.lowercase() else "tools")
                .put("scope_names",JSONArray(it.scopeNames))
        }
        PluginTool.AUTOMATIONS -> controlNamedPage(Automations(context).list(),args,"automations",::automationJson)
        else -> error("Not a read tool")
    }
    private fun exits(): List<ApplicationExitInfo> = if(Build.VERSION.SDK_INT>=30)
        context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName,0,64) else emptyList()
}

internal fun catalogSource(catalog: PluginCatalog,args: JSONObject) =
    requireNotNull(catalog.sources().firstOrNull { it.url==args.getString("url") }) { "Catalog source is not configured." }
internal fun catalogEntry(catalog: PluginCatalog,args: JSONObject) =
    requireNotNull(catalog.load(catalogSource(catalog,args)).firstOrNull { it.key==args.getString("entry_key") }) { "Catalog entry changed." }
internal fun entryJson(entry: CatalogEntry) = JSONObject().put("entry_key",entry.key).put("name",entry.name)
    .put("description",entry.description).put("release",entry.release.toJson())
internal fun incidentJson(row: PluginIncident) = JSONObject().put("incident_id",row.id).put("plugin_id",row.pluginId)
    .put("event",row.event).put("status",row.status).put("title",row.title.take(512))
    .put("revision",row.revision).put("installation_id",row.generation ?: JSONObject.NULL)
    .put("recorded_at",row.recordedAt ?: JSONObject.NULL).put("acknowledged",row.acknowledged)
    .put("recovery_verified",row.verified)
internal fun automationJson(status: AutomationStatus): JSONObject {
    val a=status.automation
    val action=when(val action=a.action) {
        is AutomationAction.LaunchApp -> JSONObject().put("type","launch_app").put("value",action.packageName)
        is AutomationAction.ScreenTimeout -> JSONObject().put("type","screen_timeout").put("value",action.seconds)
        is AutomationAction.Haptics -> JSONObject().put("type","haptics").put("value",action.enabled)
    }
    return JSONObject().put("automation_id",a.id).put("action",action).put("interval_minutes",a.intervalMinutes)
        .put("enabled",a.enabled).put("schedule",status.schedule.name.lowercase())
        .put("last_result",status.lastResult?.let { JSONObject().put("timestamp",it.timestampMillis).put("message",it.message) } ?: JSONObject.NULL)
}
internal fun <T> controlPage(values: List<T>,args: JSONObject,encode:(T)->JSONObject): JSONObject {
    val offset=args.optInt("offset",0);val limit=args.optInt("limit",20)
    val selected=mutableListOf<JSONObject>()
    var bytes=0
    for(value in values.drop(offset).take(limit)) {
        val item=encode(value)
        val size=item.toString().toByteArray(Charsets.UTF_8).size
        if(selected.isNotEmpty() && bytes+size>4096) break
        selected += item; bytes += size
    }
    return JSONObject().put("items",JSONArray(selected)).put("total",values.size)
        .put("next_offset",if(offset.toLong()+selected.size<values.size) offset+selected.size else JSONObject.NULL)
}
private fun <T> controlNamedPage(values: List<T>,args: JSONObject,name: String,encode:(T)->JSONObject) =
    controlPage(values,args,encode).apply { put(name,getJSONArray("items"));remove("items") }

internal fun textChunk(value: String,args: JSONObject): JSONObject {
    val offset=args.optInt("offset",0).coerceAtMost(value.length)
    var end=minOf(value.length.toLong(),offset.toLong()+2048).toInt()
    if(end<value.length && end>offset && value[end-1].isHighSurrogate()) end--
    while(value.substring(offset,end).toByteArray(Charsets.UTF_8).size>2048) {
        end--
        if(end>offset && value[end-1].isHighSurrogate()) end--
    }
    return JSONObject().put("text",value.substring(offset,end)).put("total_characters",value.length)
        .put("next_offset",if(end<value.length) end else JSONObject.NULL)
}
private fun binaryChunk(bytes: ByteArray,offset: Long,total: Long) = JSONObject().put("encoding","base64")
    .put("data",Base64.getEncoder().encodeToString(bytes)).put("size",total)
    .put("next_offset",if(offset+bytes.size<total) offset+bytes.size else JSONObject.NULL)

private fun readControlBytes(input: java.io.InputStream, limit: Int): ByteArray {
    val bytes=ByteArray(limit)
    var used=0
    while(used<limit) {
        val count=input.read(bytes,used,limit-used)
        if(count<0) break
        if(count==0) { val next=input.read();if(next<0) break;bytes[used++]=next.toByte() }
        else used+=count
    }
    return bytes.copyOf(used)
}
