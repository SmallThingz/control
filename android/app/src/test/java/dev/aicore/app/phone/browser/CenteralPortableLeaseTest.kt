// SPDX-License-Identifier: MIT
package dev.aicore.app.phone.browser

import com.smallthingz.mysync.client.Result as SyncResult
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Unit semantic seam only. Real installed-service transport/epoch/principal
 * behavior is tested by shared AAR and actual native paired provider fixtures;
 * this test never claims a mocked Binder request is the production protocol. */
@RunWith(RobolectricTestRunner::class)
@Config(application=android.app.Application::class,manifest=Config.NONE,sdk=[35])
class CenteralPortableLeaseTest {
    private val account="a".repeat(64)
    private val local="b".repeat(64)
    private val desktop="c".repeat(64)
    private val revoked="d".repeat(64)
    private val seed=JSONObject().put("account",account).put("writer",desktop).put("sequence",1)
        .put("records",JSONObject().put("auto_run",JSONObject()))
    private val writeKey="writer/$local/index"
    private fun planner(request:JSONObject):JSONObject=when(request.getString("op")){
        "decode_head"->{assertEquals(account,request.getString("account"));assertEquals(desktop,request.getString("writer"));assertEquals("fixture-index-head",request.getString("text"));JSONObject().put("body",JSONObject().put("kind","inline").put("value",seed))}
        "accept_index"->{assertEquals(seed.toString(),request.getJSONObject("previous").toString());assertEquals(seed.toString(),request.getJSONObject("next").toString());JSONObject().put("changed",false)}
        else->error("Unexpected fixture plan")
    }
    private inner class Lease:ControlPortableLease {
        override val account=this@CenteralPortableLeaseTest.account
        override val localDevice=local
        override val activeDevices=setOf(local,desktop)
        var reads=0;var writes=0;var finishes=0;var closes=0
        var writeResult:SyncResult<Unit> = SyncResult.Ok(Unit)
        var last:ByteArray?=null
        override fun read(key:String):SyncResult<ByteArray>{reads++;return if(key=="writer/$desktop/index")SyncResult.Ok("fixture-index-head".toByteArray())else SyncResult.Absent}
        override fun write(key:String,payload:ByteArray):SyncResult<Unit>{assertEquals(writeKey,key);writes++;last=payload.copyOf();return writeResult}
        override fun finish():SyncResult<Unit>{finishes++;return SyncResult.Ok(Unit)}
        override fun close(){closes++}
    }
    @Test fun realRemoteSeedRequiredAndUnknownRetiresOriginalWithoutReplay(){
        val lease=Lease();val client=CenteralPortableClient(lease,::planner)
        assertEquals(setOf(local,desktop),client.activeDevices)
        assertThrows(IllegalStateException::class.java){client.write(writeKey,byteArrayOf(1))}
        assertThrows(IllegalStateException::class.java){client.read("writer/$revoked/index")}
        assertEquals(0,lease.writes);assertEquals(0,lease.reads)
        assertTrue(client.adoptDesktopSeed(desktop,seed))
        val payload=byteArrayOf(1,0,-1,42)
        assertEquals(CenteralPortableClient.WriteOutcome.APPLIED,client.write(writeKey,payload));assertArrayEquals(payload,lease.last)
        lease.writeResult=SyncResult.Unknown
        assertEquals(CenteralPortableClient.WriteOutcome.UNKNOWN,client.write(writeKey,payload))
        assertThrows(IllegalStateException::class.java){client.write(writeKey,payload)}
        assertEquals(2,lease.writes);assertEquals(1,lease.closes);client.close();assertEquals(0,lease.finishes);assertEquals(1,lease.closes)
    }
    @Test fun successfulOrAbsentReadClosesExactOriginalOnce(){
        val lease=Lease();CenteralPortableClient(lease,::planner).use{client->assertNull(client.read(writeKey));assertTrue(client.adoptDesktopSeed(desktop,seed))}
        assertEquals(1,lease.finishes);assertEquals(1,lease.closes);assertEquals(0,lease.writes)
    }
    @Test fun authoritativeRejectionNeverAllowsAnotherMutation(){
        val lease=Lease();val client=CenteralPortableClient(lease,::planner);assertTrue(client.adoptDesktopSeed(desktop,seed));lease.writeResult=SyncResult.Rejected
        assertEquals(CenteralPortableClient.WriteOutcome.REJECTED,client.write(writeKey,byteArrayOf(9)))
        assertThrows(IllegalStateException::class.java){client.write(writeKey,byteArrayOf(9))};client.close()
        assertEquals(1,lease.writes);assertEquals(1,lease.closes);assertEquals(0,lease.finishes)
    }
}
