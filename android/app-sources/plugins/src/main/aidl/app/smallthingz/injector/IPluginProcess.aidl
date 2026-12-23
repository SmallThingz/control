package app.smallthingz.injector;
import android.os.ParcelFileDescriptor;

interface IPluginProcess {
    oneway void launch(in ParcelFileDescriptor archive, in ParcelFileDescriptor result, String installation, String stateToken, String hook, String runtime, String event, String inputs) = 1;
    oneway void destroy() = 16777114;
}
