package app.smallthingz.injector

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class LocalMiuiRecoverySettlementTest {
    @Test fun linksExcludeOnlyReviewedFailuresAfterCommittedVerifiedSuccess() {
        val generation = "c4b376d4-64e5-41ab-9c00-50919618bddb"
        val candidate = "9f44cd3e-c71a-48b1-b5ef-a98dd1e1a2c3"
        val query = PACKAGE_REFRESH_UNRESTORED.replace("\n", " ")
        val activeQuery = PACKAGE_REFRESH_ACTIVE_WORK.replace("\n", " ")
        val requests = listOf("@job/$candidate/packages/next", "@job/$candidate/interval/2000")
        val guards = listOf("running", "waiting", "unknown", "fail")
        fun admission(label: String) = requests.joinToString("\n") { key ->
            """
                .parameter set ?3 '$key'
                SELECT 'admission','$label','$key',(SELECT count(*) FROM ($activeQuery)),
                    (SELECT count(*) FROM ($query)),(SELECT count(*) FROM local_miui_recoveries);
            """.trimIndent()
        }
        val candidateAdmission = """
            .parameter set ?2 '$candidate'
            ${admission("clear")}
            ${guards.joinToString("\n") { status ->
                """
                    INSERT INTO receipts VALUES('@job/$candidate/packages/fresh',?1,?2,'interval','$status',
                        'Hook exited with code 1. Side effects may have occurred.','fresh',1700);
                    ${admission(status)}
                    DELETE FROM receipts WHERE key='@job/$candidate/packages/fresh';
                """.trimIndent()
            }}
            SELECT 'retained',group_concat(revision,',') FROM
                (SELECT revision FROM receipts WHERE revision IN (1600,1651) ORDER BY revision);
            SELECT 'proof-generation',generation FROM receipts WHERE key='local';
            .parameter set ?2 '$generation'
        """.trimIndent()
        val sql = """
            CREATE TABLE receipts(key TEXT UNIQUE,id TEXT,generation TEXT,event TEXT,status TEXT,message TEXT,log TEXT,revision INTEGER);
            CREATE TABLE configure_dispatch(key TEXT,superseded_by TEXT);
            CREATE TABLE verified_session_receipts(key TEXT PRIMARY KEY,verification TEXT);
            CREATE TABLE local_miui_recoveries(id TEXT PRIMARY KEY,key TEXT,body TEXT);
            .parameter set ?1 '$MIUI_RETENTION_ID'
            .parameter set ?2 '$generation'
            INSERT INTO receipts VALUES('@job/$generation/packages/original',?1,?2,'interval','fail',
                'Hook exited with code 1. Side effects may have occurred.','original',1600);
            INSERT INTO receipts VALUES('old-enable',?1,?2,'enable','unknown',
                'MIUI Enable exited with code 1. Recovery remains unconfirmed.','old recovery',1651);
            INSERT INTO receipts VALUES('local',?1,?2,'enable','running','Recovering MIUI','',1662);
            INSERT INTO local_miui_recoveries VALUES(?1,'local','reserved candidate');
            SELECT 'before',group_concat(revision,',') FROM (SELECT revision FROM ($query) ORDER BY revision);
            BEGIN;
            UPDATE receipts SET status='success',message='$MIUI_REFRESH_VERIFIED',revision=1663 WHERE key='local';
            INSERT INTO verified_session_receipts VALUES('@job/$generation/packages/original','local'),('old-enable','local');
            DELETE FROM local_miui_recoveries WHERE key='local';
            ROLLBACK;
            SELECT 'reservation',count(*) FROM local_miui_recoveries;
            SELECT 'rollback',group_concat(revision,',') FROM (SELECT revision FROM ($query) ORDER BY revision);
            BEGIN;
            UPDATE receipts SET status='success',message='$MIUI_REFRESH_VERIFIED',revision=1663 WHERE key='local';
            INSERT INTO verified_session_receipts VALUES('@job/$generation/packages/original','local'),('old-enable','local');
            DELETE FROM local_miui_recoveries WHERE key='local';
            COMMIT;
            SELECT 'settled',count(*) FROM ($query);
            SELECT 'reservation',count(*) FROM local_miui_recoveries;
            SELECT 'original',status,revision,log FROM receipts WHERE key='old-enable';
            $candidateAdmission
            UPDATE receipts SET message='Completed enable' WHERE key='local';
            SELECT 'ordinary',count(*) FROM ($query);
            UPDATE receipts SET message='$MIUI_REFRESH_VERIFIED',status='unknown' WHERE key='local';
            SELECT 'unknown-proof',count(*) FROM ($query) WHERE key<>'local';
            UPDATE receipts SET status='success',generation='other' WHERE key='local';
            SELECT 'other-generation',count(*) FROM ($query);
            UPDATE receipts SET generation=?2 WHERE key='local';
            UPDATE receipts SET message='Hook timed out. Side effects may have occurred.' WHERE key='old-enable';
            SELECT 'unreviewed-timeout',revision FROM ($query);
        """.trimIndent().lines().joinToString("\n", postfix = "\n") { it.trimStart() }
        val process = ProcessBuilder("sqlite3", "-batch", "-bail", ":memory:").redirectErrorStream(true).start()
        process.outputStream.bufferedWriter().use { it.write(sql) }
        val text = process.inputStream.bufferedReader().readText()
        assertEquals(text, 0, process.waitFor())
        val lines = text.trim().lines()
        val admissions = lines.filter { it.startsWith("admission|") }
        assertEquals(2 * (1 + guards.size), admissions.size)
        val plugin = InstalledPlugin(PluginManifest.parse("""
            {"id":"$MIUI_RETENTION_ID","name":"MIUI","version":"0.1.0","description":"Fixture",
             "backend":"root","runtime":"shell","hooks":{"enable":"hook","disable":"hook","run":"hook"},
             "triggers":{"intervalMinutes":15,"packageChanges":true}}
        """.trimIndent()), File(candidate), File("state"), true)
        assertNull(plugin.manifest.session)
        // submit checks the pending table for all events; manual Run does not use the automatic history barrier.
        assertFalse(usesPackageRefreshBarrier(plugin, "run", "manual-run"))
        for (line in admissions) {
            val row = line.split('|')
            val label = row[1]
            assertTrue(row[2] in requests)
            assertTrue(usesPackageRefreshBarrier(plugin, "interval", row[2]))
            val expected = when (label) {
                "clear" -> listOf("0", "0", "0")
                "running", "waiting" -> listOf("1", "0", "0")
                "unknown", "fail" -> listOf("0", "1", "0")
                else -> error("Unexpected admission case: $line")
            }
            assertEquals(line, expected, row.drop(3))
            assertEquals(line, label == "clear", packageRefreshEligible(plugin, candidate, approved = true,
                blocked = row.drop(3).any { it != "0" }))
        }
        assertEquals(listOf("before|1600,1651", "reservation|1", "rollback|1600,1651",
            "settled|0", "reservation|0", "original|unknown|1651|old recovery",
            "retained|1600,1651", "proof-generation|$generation", "ordinary|2",
            "unknown-proof|2", "other-generation|2", "unreviewed-timeout|1651"),
            lines.filterNot { it.startsWith("admission|") })
    }
}
