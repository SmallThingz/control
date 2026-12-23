package app.smallthingz.mcp.sample;

import app.smallthingz.mcp.provider.McpCall;
import app.smallthingz.mcp.provider.McpInputs;
import app.smallthingz.mcp.provider.McpProviderService;
import app.smallthingz.mcp.provider.McpTool;
import java.util.Arrays;
import java.util.Collection;
import org.json.JSONException;
import org.json.JSONObject;

import static app.smallthingz.mcp.sample.SampleSettings.SHOW_DETAILS;

public final class SampleProviderService extends McpProviderService {
    @Override protected Collection<McpTool> registeredTools() {
        return Arrays.asList(
                McpTool.action("get_status", "Read whether extra details are shown.", "1",
                        McpInputs.none(), (call, args) -> readStatus()),
                McpTool.action("set_show_details", "Change the sample’s saved extra-details setting.", "1",
                        McpInputs.none().bool(SHOW_DETAILS, "Whether to show extra details in the status dialog."),
                        (call, args) -> saveDetails(call, args.bool(SHOW_DETAILS))),
                McpTool.ui("open_status_dialog", "Open the sample’s status dialog while the app is in use.", "1",
                        McpInputs.none(), MainActivity.class, (activity, call, args) -> openStatusDialog(activity)));
    }

    JSONObject readStatus() throws JSONException {
        boolean showDetails;
        try {
            showDetails = SampleSettings.showDetails(SampleSettings.preferences(this));
        } catch (RuntimeException failure) {
            return McpTool.error("Could not read the extra-details setting.", "settings_read_failed");
        }
        String text = showDetails ? "Extra details are on." : "Extra details are off.";
        return McpTool.result(text, new JSONObject().put(SHOW_DETAILS, showDetails));
    }

    private JSONObject saveDetails(McpCall call, boolean showDetails) throws JSONException {
        call.requireAccess();
        boolean saved;
        try {
            saved = SampleSettings.save(SampleSettings.preferences(this), showDetails);
        } catch (RuntimeException failure) {
            saved = false;
        }
        if (!saved) {
            return McpTool.error("Could not save the extra-details setting.", "settings_write_failed");
        }
        return McpTool.result("Extra-details setting saved.",
                new JSONObject().put(SHOW_DETAILS, showDetails).put("persisted", true));
    }

    static JSONObject openStatusDialog(MainActivity activity) throws JSONException {
        boolean shown = activity.showStatusDialog();
        String state = shown ? "shown" : "already_showing";
        String text = shown ? "Opened the sample status dialog." : "The sample status dialog is already open.";
        return McpTool.result(text, new JSONObject().put("state", state));
    }
}
