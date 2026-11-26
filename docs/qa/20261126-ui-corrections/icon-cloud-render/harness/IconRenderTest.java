package cloud.icon;

import android.app.Application;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadow.api.Shadow;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=Application.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class IconRenderTest {
  private final File output = new File(System.getProperty("control.render.output"));
  private final JSONArray evidence = new JSONArray();
  private final Map<String,int[]> dayPixels = new HashMap<>();

  @Test public void actualAdaptiveResourcesStayDarkAndIdenticalAcrossNightModes() throws Exception {
    assertEquals(36, Build.VERSION.SDK_INT);
    assertTrue(output.isDirectory());
    Context app=RuntimeEnvironment.getApplication();
    for (int dpi : new int[]{160,421}) for (boolean dark : new boolean[]{false,true}) {
      Configuration cfg=new Configuration(app.getResources().getConfiguration());
      cfg.densityDpi=dpi; cfg.fontScale=1f;
      cfg.uiMode=(cfg.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) |
          (dark ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
      Context c=app.createConfigurationContext(cfg);
      assertEquals(dpi,c.getResources().getDisplayMetrics().densityDpi);
      int id=c.getResources().getIdentifier("ic_launcher","mipmap","app.smallthingz.control");
      assertTrue("Actual APK icon must resolve",id!=0);
      String mode=dark ? "dark" : "light";
      for (int dp : new int[]{48,96}) {
        int size=Math.round(dp*dpi/160f);
        Drawable drawable=c.getDrawable(id);
        assertTrue("Platform adaptive resource required",drawable instanceof AdaptiveIconDrawable);
        AdaptiveIconDrawable icon=(AdaptiveIconDrawable)drawable;
        int[] pixels=render(icon,size,"adaptive-"+mode+"-dpi"+dpi+"-"+dp+"dp",c);
        assertEquals("Adaptive outside corner is transparent",0,Color.alpha(pixels[0]));
        long nontransparent=Arrays.stream(pixels).filter(p->Color.alpha(p)>0).count();
        assertTrue("Actual artwork not empty",nontransparent>size*size/2);
        assertTrue("Adaptive mask leaves a transparent boundary",nontransparent<size*size);
        String key="adaptive-"+dpi+"-"+dp;
        if (!dark) dayPixels.put(key,pixels); else assertArrayEquals("Fixed icon day/night artwork",dayPixels.get(key),pixels);
        if (dp==48) {
          Drawable mono=icon.getMonochrome();
          assertNotNull("API33+ monochrome layer preserved",mono);
          int[] m=render(mono,size,"monochrome-layer-"+mode+"-dpi"+dpi,c);
          assertTrue("Monochrome artwork not empty",Arrays.stream(m).anyMatch(p->Color.alpha(p)>0));
        }
      }
      int plateId=c.getResources().getIdentifier("reverb_brand_plate","drawable","app.smallthingz.control");
      assertTrue(plateId!=0);
      int[] plate=render(c.getDrawable(plateId),128,"plate-"+mode+"-dpi"+dpi,c);
      long colors=Arrays.stream(plate).distinct().count();
      assertTrue("Real texture must vary",colors>1);
      for(int p:plate) {
        assertEquals(255,Color.alpha(p));
        assertTrue("Plate stays dark",Math.max(Color.red(p),Math.max(Color.green(p),Color.blue(p)))<40);
      }
    }
    JSONObject result=new JSONObject();result.put("sdk",Build.VERSION.SDK_INT);
    result.put("renderer","Robolectric native Android graphics; isolated resources, not installed device");
    result.put("themed_launcher_integration",false);result.put("monochrome_scope","actual drawable layer only; launcher tint/composition not simulated");
    result.put("captures",evidence);
    Files.writeString(new File(output,"icon-result.json").toPath(),result.toString(2)+"\n");
  }

  private int[] render(Drawable drawable,int size,String name,Context context) throws Exception {
    Bitmap bitmap=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888);
    try {
      Canvas canvas=new Canvas(bitmap);
      String bitmapBackend=Shadow.extract(bitmap).getClass().getName();
      String canvasBackend=Shadow.extract(canvas).getClass().getName();
      assertTrue("Native bitmap renderer required: "+bitmapBackend,bitmapBackend.contains("Native"));
      drawable.setBounds(0,0,size,size);drawable.draw(canvas);
      int[] pixels=new int[size*size];bitmap.getPixels(pixels,0,size,0,0,size,size);
      File file=new File(output,name+".png");assertFalse(file.exists());
      try(FileOutputStream stream=new FileOutputStream(file)){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,stream));}
      JSONObject row=new JSONObject();row.put("file",file.getName());row.put("width",size);row.put("height",size);
      row.put("density_dpi",context.getResources().getDisplayMetrics().densityDpi);
      row.put("ui_mode",context.getResources().getConfiguration().uiMode);
      row.put("bitmap_backend",bitmapBackend);row.put("canvas_backend",canvasBackend);
      row.put("drawable",drawable.getClass().getName());evidence.put(row);return pixels;
    } finally { bitmap.recycle(); }
  }
}
