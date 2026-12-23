import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Process;
import java.lang.reflect.Method;
import org.json.JSONObject;

/** Separate fixed-component fixture launcher; derived from ControlFloatingLaunch.
 * Root must review and qualify this artifact separately. Probe never launches an Activity. */
public final class FixtureFloatingLaunch {
  public static void main(String[] args) throws Exception {
    if (Process.myUid() != 0) throw new SecurityException("root operator required");
    if (args.length != 6 || !(args[0].equals("probe") || args[0].equals("launch")))
      throw new IllegalArgumentException("mode nonce left top right bottom required");
    if (!args[1].matches("[0-9a-f]{32}")) throw new IllegalArgumentException("nonce");
    Rect bounds = new Rect(Integer.parseInt(args[2]), Integer.parseInt(args[3]),
      Integer.parseInt(args[4]), Integer.parseInt(args[5]));
    if (bounds.left < 0 || bounds.top < 0 || bounds.width() != 1220
      || !(bounds.height() == 1952 || bounds.height() == 1830))
      throw new IllegalArgumentException("saved logical size required");
    ActivityOptions options = ActivityOptions.makeBasic().setLaunchDisplayId(0).setLaunchBounds(bounds);
    Method mode = ActivityOptions.class.getDeclaredMethod("setLaunchWindowingMode", int.class);
    mode.invoke(options, 5);
    Class<?> manager = Class.forName("android.app.ActivityManager");
    Object service = manager.getDeclaredMethod("getService").invoke(null);
    Class<?> api = Class.forName("android.app.IActivityManager");
    Method collect = Intent.class.getDeclaredMethod("collectExtraIntentKeys");
    Method start = api.getMethod("startActivityAsUserWithFeature",
      Class.forName("android.app.IApplicationThread"), String.class, String.class, Intent.class,
      String.class, android.os.IBinder.class, String.class, int.class, int.class,
      Class.forName("android.app.ProfilerInfo"), Bundle.class, int.class);
    JSONObject receipt = new JSONObject();
    receipt.put("schema", 1).put("mode", args[0]).put("uid", Process.myUid())
      .put("bounds", bounds.flattenToString()).put("display", 0).put("windowing_mode", 5)
      .put("launch_method", start.toString()).put("nonce", args[1]);
    if (args[0].equals("launch")) {
      Intent intent = new Intent().setComponent(new ComponentName("app.smallthingz.control.qa.mcpprovider",
        "app.smallthingz.control.qa.mcpprovider.FixtureActivity"));
      intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
      intent.putExtra("mcpfixture_floating_nonce", args[1]);
      collect.invoke(intent);
      Object result = start.invoke(service, null, "com.android.shell", null, intent,
        null, null, null, 0, 0, null, options.toBundle(), 0);
      receipt.put("start_result", result);
    } else receipt.put("launched", false);
    System.out.println(receipt.toString());
  }
}
