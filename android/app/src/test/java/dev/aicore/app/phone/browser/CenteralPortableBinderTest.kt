package dev.aicore.app.phone.browser

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** Real ContentResolver/Provider call adapter with owned synthetic provider.
 * The pure plan response is fixture-pinned (native planner tested separately). */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, manifest = Config.NONE, sdk = [35])
class CenteralPortableBinderTest {
    private val account="a".repeat(64)
    private val generation="b".repeat(64)
    private val writer="c".repeat(64)
    private val desktop="d".repeat(64)
    private val revoked="e".repeat(64)
    private val resource=CenteralPortableClient.RESOURCE
    private val readKey="writer/$desktop/index"
    private val writeKey="writer/$writer/index"
    private val seed=JSONObject().put("account",account).put("writer",desktop).put("sequence",1)
        .put("records",JSONObject().put("auto_run",JSONObject()))
    private fun array(bytes: ByteArray)=JSONArray().apply { bytes.forEach { put(it.toInt() and 255) } }
    private fun bytes(value: JSONArray)=ByteArray(value.length()){value.getInt(it).toByte()}
    private val base:Context get()=RuntimeEnvironment.getApplication()
    private fun app(granted:Boolean=true)=object:ContextWrapper(base){
        override fun getPackageName()=CenteralPortableClient.APP
        override fun getApplicationContext():Context=this
        override fun checkSelfPermission(permission:String)=if(granted&&permission==CenteralPortableClient.PERMISSION)
            PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
    }
    private fun planner(request:JSONObject):JSONObject=when(request.getString("op")){
        "decode_head"->{
            assertEquals(account,request.getString("account"));assertEquals(desktop,request.getString("writer"))
            assertEquals("fixture-index-head",request.getString("text"))
            JSONObject().put("body",JSONObject().put("kind","inline").put("value",seed))
        }
        "accept_index"->{
            assertEquals(seed.toString(),request.getJSONObject("previous").toString())
            assertEquals(seed.toString(),request.getJSONObject("next").toString())
            JSONObject().put("changed",false)
        }
        else->error("Unexpected fixture plan")
    }
    private inner class Provider:ContentProvider(){
        val operations=mutableListOf<String>()
        var changeAfterPut=false
        var received:ByteArray?=null
        override fun onCreate()=true
        override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor?=null
        override fun getType(uri:Uri):String?=null
        override fun insert(uri:Uri,values:ContentValues?):Uri?=null
        override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?)=0
        override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?)=0
        override fun call(method:String,arg:String?,extras:Bundle?):Bundle{
            assertNull(arg)
            val input=checkNotNull(extras)
            val request=JSONObject(input.getString("request")!!)
            val op=request.getString("operation");operations+=op
            assertEquals(CenteralPortableClient.APP,input.getString("app_id"))
            if(op=="get_identity"){
                assertEquals("request",method);assertEquals(setOf("app_id","request"),input.keySet())
            }else{
                assertEquals("request_for_owner",method)
                assertEquals(setOf("app_id","request","expected_account","expected_provider_generation"),input.keySet())
                assertEquals(account,input.getString("expected_account"))
                assertEquals(generation,input.getString("expected_provider_generation"))
            }
            val result=when(op){
                "get_identity"->JSONObject().put("result","identity").put("data",JSONObject().put("public_key",account))
                "list_app_data_devices"->JSONObject().put("result","devices").put("data",JSONArray().apply{
                    put(JSONObject().put("id",writer).put("current",true).put("revoked",false))
                    put(JSONObject().put("id",desktop).put("current",false).put("revoked",false))
                    put(JSONObject().put("id",revoked).put("current",false).put("revoked",true))
                })
                "kv_get"->{
                    assertEquals(resource,request.getString("resource_id"));assertEquals(readKey,request.getString("key"))
                    JSONObject().put("result","value").put("data",array(byteArrayOf(9)))
                }
                "open_app_data"->{
                    assertEquals(resource,request.getString("resource_id"));assertArrayEquals(byteArrayOf(9),bytes(request.getJSONArray("value")))
                    JSONObject().put("result","value").put("data",array(CenteralPortableClient.envelope(readKey,"fixture-index-head".toByteArray())))
                }
                "seal_app_data"->{
                    assertEquals(resource,request.getString("resource_id"))
                    received=CenteralPortableClient.openEnvelope(writeKey,bytes(request.getJSONArray("value")))
                    JSONObject().put("result","value").put("data",array(byteArrayOf(8)))
                }
                "kv_put"->{
                    assertEquals(resource,request.getString("resource_id"));assertEquals(writeKey,request.getString("key"))
                    assertArrayEquals(byteArrayOf(8),bytes(request.getJSONArray("value")))
                    JSONObject().put("result","applied")
                }
                else->error("Unexpected Provider call")
            }
            result.put("provider_generation",if(op=="kv_put"&&changeAfterPut)"f".repeat(64) else generation)
            return Bundle().apply { putString("response",result.toString()) }
        }
    }
    private fun fixture(owner:String="com.smallthingz.centeral"):Provider{
        val info=ProviderInfo().apply{
            packageName=owner;name="$owner.Provider";authority="com.smallthingz.centeral.ipc";exported=true;enabled=true
            applicationInfo=ApplicationInfo().apply { packageName=owner;enabled=true }
        }
        val shadow=shadowOf(base.packageManager)
        shadow.addOrUpdateProvider(info)
        shadow.addPermissionInfo(PermissionInfo().apply { name=CenteralPortableClient.PERMISSION;packageName=owner })
        val provider=Provider()
        ShadowContentResolver.registerProviderInternal(info.authority,provider)
        return provider
    }
    @Test fun exactOwnerSeedAndAdoptedWriteUncertainRetire(){
        val provider=fixture()
        val client=CenteralPortableClient.connect(app(),account,::planner)
        assertEquals(setOf(writer,desktop),client.activeDevices)
        assertThrows(IllegalStateException::class.java){client.write(writeKey,byteArrayOf(1))}
        assertThrows(IllegalStateException::class.java){client.read("writer/$revoked/index")}
        assertTrue(client.adoptDesktopSeed(desktop,seed))
        val payload=byteArrayOf(1,0,-1,42)
        assertEquals(CenteralPortableClient.WriteOutcome.APPLIED,client.write(writeKey,payload))
        assertArrayEquals(payload,provider.received)
        provider.changeAfterPut=true
        assertEquals(CenteralPortableClient.WriteOutcome.UNKNOWN,client.write(writeKey,payload))
        val count=provider.operations.size
        assertEquals(CenteralPortableClient.WriteOutcome.REJECTED,client.write(writeKey,payload))
        assertEquals(count,provider.operations.size)
        assertEquals(listOf("get_identity","list_app_data_devices","kv_get","open_app_data","seal_app_data","kv_put","seal_app_data","kv_put"),provider.operations)
    }
    @Test fun rejectsWrongProviderOwnerAndMissingPermissionBeforeAnyCall(){
        val foreign=fixture("fixture.foreign")
        assertThrows(Exception::class.java){CenteralPortableClient.connect(app(),account,::planner)}
        assertTrue(foreign.operations.isEmpty())
        val proper=fixture()
        assertThrows(Exception::class.java){CenteralPortableClient.connect(app(false),account,::planner)}
        assertTrue(proper.operations.isEmpty())
    }
}
