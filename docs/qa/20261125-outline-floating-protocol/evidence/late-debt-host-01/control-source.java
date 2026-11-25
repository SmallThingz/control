package smallthingz.ui.components;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import static smallthingz.ui.components.NativeOutlineFloatingContract.EXPECTED_FIXTURES;

/** Two exact runner methods, retained field declarations, tiny Android/reporting doubles. */
class LateDebtControl {
    /*__FIELDS__*/
    /*__METHODS__*/

    private static final class Activity {
        final int task;
        boolean destroyed;
        Activity(int task) { this.task=task; }
        int getTaskId() { return task; }
        boolean isDestroyed() { return destroyed; }
    }
    private static final class Bundle {
        final Map<String,Object> values=new HashMap<>();
        void putInt(String key,int value) { values.put(key,value); }
        void putBoolean(String key,boolean value) { values.put(key,value); }
        void putLong(String key,long value) { values.put(key,value); }
        void putAll(Bundle other) { values.putAll(other.values); }
        boolean getBoolean(String key) { return Boolean.TRUE.equals(values.get(key)); }
        int getInt(String key) { return (Integer)values.get(key); }
    }
    private static final class SystemClock {
        private static long synthetic=100;
        static long elapsedRealtimeNanos() { return ++synthetic; }
    }
    private final List<String> phases=new ArrayList<>();
    private final List<Bundle> reports=new ArrayList<>();
    private int mainChecks;
    private void requireMain() { mainChecks++; } // No Android Looper/thread claim.
    private Bundle identity() { Bundle b=new Bundle(); b.putBoolean("synthetic_identity",true); return b; }
    private Bundle fixtureState() { Bundle b=new Bundle(); b.putBoolean("synthetic_fixture_report",true); return b; }
    private void phase(String name,Bundle bundle) { phases.add(name); reports.add(bundle); }

    private static int tests,passed;
    private static void check(boolean ok,String reason) { if(!ok)throw new AssertionError(reason); }
    private static void test(String name,Runnable body) {
        tests++;
        try {body.run();passed++;System.out.println("{\"name\":\""+name+"\",\"passed\":true}");}
        catch(Throwable error) {System.out.println("{\"name\":\""+name+"\",\"passed\":false}");System.err.println(name);error.printStackTrace(System.err);}
    }
    private static LateDebtControl completedOwner() {
        LateDebtControl c=new LateDebtControl();
        Activity a=new Activity(42);c.primary=a;c.primaryTask=42;c.proceed=true;c.consumed=true;
        c.fixturesStarted=EXPECTED_FIXTURES;c.fixturesCompleted=EXPECTED_FIXTURES;
        c.recordOwnedCreation(a); // The actual method establishes owned list/map, before cleanup.
        check(c.owned.equals(List.of(a)) && c.ownedTasks.get(a)==42,"Ownership was not recorded");
        check(!c.cleanupUnresolved && c.phases.isEmpty(),"Normal creation accrued late debt");
        // Arrange the earlier completed cleanup snapshot; do not execute or mirror cleanup loops.
        c.cleanupTargets.add(a);c.closeRequestedTasks.add(42);a.destroyed=true;
        c.cleanupStarted=true;c.destroyed.countDown();
        return c;
    }
    private static void lateEvidence(LateDebtControl c,Activity late,int expectedOwned) {
        check(c.owned.contains(late) && c.ownedTasks.get(late)==late.task,"Late owned task was not retained");
        check(c.cleanupUnresolved,"Late cleanup debt was not retained");
        check(c.phases.equals(List.of("outline_late_owned_cleanup_required")) && c.reports.size()==1,"Late phase missing");
        check(c.reports.get(0).getInt("outline_late_owned_task_id")==late.task
                && c.reports.get(0).getBoolean("outline_cleanup_authority"),"Late authority evidence wrong");
        check(c.destroyed.getCount()==0,"Earlier destruction latch was not already released");
        Bundle state=c.cleanupState(true);
        check(state.getBoolean("outline_cleanup_unresolved"),"Snapshot lost unresolved state");
        check(!state.getBoolean("outline_owned_all_destroyed"),"Fresh snapshot missed the pending late owner");
        check(!state.getBoolean("outline_cleanup_complete") && !state.getBoolean("outline_protocol_complete"),"Late debt falsely certified complete");
        check(state.getInt("outline_owned_activities")==expectedOwned,"Snapshot used stale owned count");
    }
    public static void main(String[] ignored) {
        test("normal_owned_before_cleanup_known_counts_complete",()->{
            LateDebtControl c=completedOwner();Bundle state=c.cleanupState(true);
            check(state.getBoolean("outline_cleanup_complete") && state.getBoolean("outline_protocol_complete"),"Known normal completion refused");
            check(state.getBoolean("outline_owned_all_destroyed") && state.getBoolean("outline_primary_close_requested"),"Fresh destruction/close evidence missing");
            check(state.getInt("outline_owned_activities")==1 && state.getInt("outline_owned_close_requests")==1
                    && state.getInt("outline_task_id")==42,"Known completion counts/task changed");
            check(state.getBoolean("synthetic_identity") && state.getBoolean("synthetic_fixture_report"),"Composed reports lost");
            check(state.values.get("outline_cleanup_snapshot_elapsed_ns") instanceof Long && c.mainChecks==2,"Snapshot marker/guard missing");
        });
        test("failed_terminal_checks_cannot_report_complete",()->{
            LateDebtControl c=completedOwner();Bundle state=c.cleanupState(false);
            check(!state.getBoolean("outline_cleanup_complete") && !state.getBoolean("outline_protocol_complete"),"Failed terminal checks certified complete");
        });
        test("released_latch_cannot_certify_current_undestroyed_owner",()->{
            LateDebtControl c=completedOwner();c.primary.destroyed=false;
            check(c.destroyed.getCount()==0,"Earlier latch was not released");
            Bundle state=c.cleanupState(true);
            check(!state.getBoolean("outline_owned_all_destroyed") && !state.getBoolean("outline_cleanup_complete")
                    && !state.getBoolean("outline_protocol_complete"),"Fresh owner destruction was not checked");
        });
        test("zero_close_requests_cannot_certify_protocol",()->{
            LateDebtControl c=completedOwner();c.closeRequestedTasks.clear();Bundle state=c.cleanupState(true);
            check(state.getBoolean("outline_cleanup_complete") && !state.getBoolean("outline_protocol_complete"),"Zero-close protocol passed");
            check(state.getInt("outline_owned_close_requests")==0 && !state.getBoolean("outline_primary_close_requested"),"Zero-close evidence wrong");
        });
        test("extra_close_request_cannot_certify_protocol",()->{
            LateDebtControl c=completedOwner();c.closeRequestedTasks.add(99);Bundle state=c.cleanupState(true);
            check(state.getBoolean("outline_cleanup_complete") && !state.getBoolean("outline_protocol_complete"),"Extra-close protocol passed");
            check(state.getInt("outline_owned_close_requests")==2 && state.getBoolean("outline_primary_close_requested"),"Extra-close evidence wrong");
        });
        test("one_close_for_wrong_task_cannot_certify_protocol",()->{
            LateDebtControl c=completedOwner();c.closeRequestedTasks.clear();c.closeRequestedTasks.add(99);Bundle state=c.cleanupState(true);
            check(state.getBoolean("outline_cleanup_complete") && !state.getBoolean("outline_protocol_complete"),"Missing primary close accepted at count one");
            check(state.getInt("outline_owned_close_requests")==1 && !state.getBoolean("outline_primary_close_requested"),"Wrong-task close evidence wrong");
        });
        test("late_owned_after_empty_abort_snapshot_blocks_complete_with_released_latch",()->{
            LateDebtControl c=new LateDebtControl();c.cleanupStarted=true;c.destroyed.countDown();
            Bundle before=c.cleanupState(true);
            check(before.getBoolean("outline_cleanup_complete") && !before.getBoolean("outline_protocol_complete"),"Empty abort setup invalid");
            Activity late=new Activity(77);c.recordOwnedCreation(late);lateEvidence(c,late,1);
            check(c.cleanupTargets.isEmpty() && !late.isDestroyed(),"Late task was silently certified by old targets");
        });
        test("late_owned_after_existing_targets_snapshot_blocks_complete_with_released_latch",()->{
            LateDebtControl c=completedOwner();Bundle before=c.cleanupState(true);
            check(before.getBoolean("outline_protocol_complete"),"Normal prior state was not complete");
            Activity original=c.primary,late=new Activity(77);c.recordOwnedCreation(late);lateEvidence(c,late,2);
            check(c.cleanupTargets.equals(List.of(original)) && c.cleanupTargets.stream().allMatch(Activity::isDestroyed),"Earlier targets not preserved");
            check(!late.isDestroyed() && !c.closeRequestedTasks.contains(77),"Pending late task incorrectly completed");
            check(before.getBoolean("outline_protocol_complete"),"Fresh state mutated the prior value snapshot");
        });
        test("late_debt_remains_unresolved_in_repeated_fresh_snapshots",()->{
            LateDebtControl c=completedOwner();Activity late=new Activity(77);c.recordOwnedCreation(late);lateEvidence(c,late,2);
            late.destroyed=true; // A synthetic flag is not reconciliation of the earlier latch/snapshot.
            Bundle later=c.cleanupState(true);
            check(c.cleanupUnresolved && !later.getBoolean("outline_cleanup_complete")
                    && !later.getBoolean("outline_protocol_complete"),"Late debt disappeared without reconciliation");
            check(later.getBoolean("outline_owned_all_destroyed"),"Later destruction state was not freshly observed");
        });
        System.out.println("{\"summary\":true,\"tests\":"+tests+",\"passed\":"+passed+"}");
        if(tests!=passed)System.exit(1);
    }
}
