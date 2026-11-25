package smallthingz.ui.components;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static smallthingz.ui.components.NativeOutlineFloatingContract.canCloseOwnedTask;

/** Only extracted closeIfOwned and its real fields; Android objects/reporting are tiny doubles. */
class CloseOnceControl {
    /*__EXACT_RUNNER_FIELDS__*/
    /*__EXACT_CLOSE_METHOD__*/

    private static final class Activity {
        int task, calls;
        boolean root, completed;
        RuntimeException unknownAfterDispatch;
        Runnable duringDispatch = () -> {};
        Activity(int task, boolean root) { this.task=task; this.root=root; }
        int getTaskId() { return task; }
        boolean isTaskRoot() { return root; }
        void finishAndRemoveTask() {
            calls++;
            duringDispatch.run();
            if (unknownAfterDispatch != null) throw unknownAfterDispatch;
            completed=true; // Synthetic completion only, never an Android lifecycle observation.
        }
    }
    private static final class Bundle {
        final Map<String,Object> values=new HashMap<>();
        void putInt(String key,int value) { values.put(key,value); }
        void putBoolean(String key,boolean value) { values.put(key,value); }
    }
    private final List<String> phases=new ArrayList<>();
    private final List<Bundle> reports=new ArrayList<>();
    private int mainChecks;
    private void requireMain() { mainChecks++; } // Android Looper/main-thread identity is not tested.
    private Bundle failureBundle(Throwable failure) {
        Bundle value=new Bundle(); value.values.put("synthetic_failure",failure); return value;
    }
    private void phase(String name,Bundle value) { phases.add(name); reports.add(value); }

    private static int tests,passed;
    private interface Check { void run(); }
    private static void check(boolean ok,String reason) { if(!ok)throw new AssertionError(reason); }
    private static void test(String name,Check body) {
        tests++;
        try {body.run();passed++;System.out.println("{\"name\":\""+name+"\",\"passed\":true}");}
        catch(Throwable failure) {
            System.out.println("{\"name\":\""+name+"\",\"passed\":false}");
            System.err.println(name);failure.printStackTrace(System.err);
        }
    }
    private Activity tracked(int task) {
        Activity a=new Activity(task,true); ownedTasks.put(a,task);
        // Observe the actual extracted method's set during dispatch; the double never adds to it.
        a.duringDispatch=()->check(closeRequestedTasks.contains(task),"Close request was not marked before dispatch");
        return a;
    }
    private static void throwsSame(RuntimeException expected,Runnable body) {
        try {body.run();} catch(RuntimeException actual) {check(actual==expected,"Original unknown exception lost");return;}
        throw new AssertionError("Unknown close exception did not propagate");
    }
    private static void unresolved(CloseOnceControl c,Activity a) {
        check(!c.closeIfOwned(a),"Unowned closure accepted");
        check(a.calls==0 && !a.completed && c.closeRequestedTasks.isEmpty(),"Unowned close dispatched/recorded");
        check(c.cleanupUnresolved,"Unresolved cleanup not retained");
        check(c.phases.equals(List.of("outline_unowned_cleanup_required")) && c.reports.size()==1,"Missing unresolved report");
        Bundle report=c.reports.get(0);
        check(report.values.get("outline_unowned_task_id").equals(a.task),"Wrong reported current task");
        check(Boolean.FALSE.equals(report.values.get("outline_cleanup_authority")),"False authority not reported");
        check(report.values.get("synthetic_failure") instanceof IllegalStateException,"Missing authority failure");
        check(c.mainChecks==1,"Main-thread guard was not called");
    }
    public static void main(String[] ignored) {
        test("successful_close_called_twice_dispatches_once",()->{
            CloseOnceControl c=new CloseOnceControl();Activity a=c.tracked(42);
            check(c.closeIfOwned(a) && c.closeIfOwned(a),"Owned close rejected");
            check(a.calls==1 && a.completed && c.closeRequestedTasks.equals(Set.of(42)),"Close repeated or marker missing");
            check(!c.cleanupUnresolved && c.phases.isEmpty() && c.mainChecks==2,"Unexpected unresolved report");
        });
        test("unknown_after_dispatch_retained_second_call_never_redispatches",()->{
            CloseOnceControl c=new CloseOnceControl();Activity a=c.tracked(42);
            RuntimeException unknown=new IllegalStateException("synthetic unknown completion");a.unknownAfterDispatch=unknown;
            throwsSame(unknown,()->c.closeIfOwned(a));
            check(a.calls==1 && !a.completed && c.closeRequestedTasks.equals(Set.of(42)),"Unknown request not retained");
            check(c.closeIfOwned(a),"Repeated owned request lost authority");
            check(a.calls==1 && !a.completed,"Unknown completion redispatched or invented");
            check(c.phases.isEmpty() && c.mainChecks==2,"Unexpected reporting/guard behavior");
        });
        test("two_activity_references_same_owned_task_dispatch_once",()->{
            CloseOnceControl c=new CloseOnceControl();Activity first=c.tracked(42),second=c.tracked(42);
            check(first!=second && c.ownedTasks.size()==2,"Distinct tracked references required");
            check(c.closeIfOwned(first) && c.closeIfOwned(second),"Owned reference rejected");
            check(first.calls==1 && second.calls==0 && c.closeRequestedTasks.equals(Set.of(42)),"Task-level deduplication failed");
        });
        test("unknown_first_reference_prevents_second_reference_redispatch",()->{
            CloseOnceControl c=new CloseOnceControl();Activity first=c.tracked(42),second=c.tracked(42);
            RuntimeException unknown=new IllegalStateException("synthetic unknown completion");first.unknownAfterDispatch=unknown;
            throwsSame(unknown,()->c.closeIfOwned(first));check(c.closeIfOwned(second),"Second owned reference rejected");
            check(first.calls==1 && second.calls==0 && !first.completed && !second.completed,"Unknown cross-reference close replayed");
            check(c.closeRequestedTasks.equals(Set.of(42)),"Task marker lost");
        });
        test("changed_task_zero_dispatch_and_unresolved",()->{
            CloseOnceControl c=new CloseOnceControl();Activity a=c.tracked(42);a.task=43;unresolved(c,a);
        });
        test("nonroot_zero_dispatch_and_unresolved",()->{
            CloseOnceControl c=new CloseOnceControl();Activity a=c.tracked(42);a.root=false;unresolved(c,a);
        });
        test("untracked_zero_dispatch_and_unresolved",()->{
            CloseOnceControl c=new CloseOnceControl();unresolved(c,new Activity(42,true));
        });
        test("negative_current_task_zero_dispatch_and_unresolved",()->{
            CloseOnceControl c=new CloseOnceControl();Activity a=c.tracked(42);a.task=-1;unresolved(c,a);
        });
        System.out.println("{\"summary\":true,\"tests\":"+tests+",\"passed\":"+passed+"}");
        if(tests!=passed)System.exit(1);
    }
}
