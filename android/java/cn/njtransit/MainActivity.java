package cn.njtransit;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.util.Log;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** APK-owned HTTPS origin. No socket listener, JS/native bridge, server URL or file:// access. */
public final class MainActivity extends Activity {
    private static final String TAG="NanjingTransit";
    private static final String HOST="appassets.androidplatform.net";
    private static final String HOME="https://"+HOST+"/";
    private static volatile FutureTask<PhoneEngine> engine;
    private WebView browser;
    private FrameLayout content;
    private TextView status;
    private LinearLayout loading;

    private static synchronized FutureTask<PhoneEngine> start(Context context) {
        if(engine==null) {
            Context app=context.getApplicationContext();
            engine=new FutureTask<>(()->{
                long t=SystemClock.elapsedRealtime();
                File work=new File(app.getNoBackupFilesDir(),MobileVersion.DATA_VERSION);
                PhoneData.install(asset -> app.getAssets().open(asset,android.content.res.AssetManager.ACCESS_STREAMING),work);
                var result=new PhoneEngine(app.getFilesDir(),true);
                Log.i(TAG,"Local network loaded in "+(SystemClock.elapsedRealtime()-t)+" ms");
                return result;
            });
            new Thread(engine,"transit-init").start();
        }
        return engine;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        content=new FrameLayout(this);
        content.setBackgroundColor(Color.rgb(238,242,247));
        content.setOnApplyWindowInsetsListener((v,i)->{
            if(Build.VERSION.SDK_INT>=30) {
                var b=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
                v.setPadding(b.left,b.top,b.right,b.bottom);
            } else {
                v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),
                        i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());
            }
            return i;
        });
        if(Build.VERSION.SDK_INT>=30)getWindow().setDecorFitsSystemWindows(false);
        setContentView(content);
        loading=new LinearLayout(this);
        loading.setBackgroundColor(Color.rgb(238,242,247));
        loading.setClickable(true);
        loading.setGravity(Gravity.CENTER);
        loading.setOrientation(LinearLayout.VERTICAL);
        ImageView mark=new ImageView(this);
        mark.setImageDrawable(getApplicationInfo().loadIcon(getPackageManager()));
        loading.addView(mark,dp(88),dp(88));
        TextView title=label("南京通勤",26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        loading.addView(title);
        loading.addView(new ProgressBar(this),dp(30),dp(30));
        status=label("正在准备七市线网，首次启动需要一点时间…",14);
        loading.addView(status);
        content.addView(loading,FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.MATCH_PARENT);
        // Render immediately. Disk and network operations run on worker threads.
        var task=start(this);
        new Thread(()->{
            try {
                PhoneEngine ready=task.get();
                runOnUiThread(()->{
                    if(!isFinishing() && !isDestroyed())open(ready);
                });
            } catch(Exception error) {
                Log.e(TAG,"Cannot load data",error);
                runOnUiThread(()->{
                    if(isFinishing()||isDestroyed())return;
                    status.setText("无法加载本地线网。请检查剩余存储空间，关闭应用后重试。");
                    Button retry=new Button(this);
                    retry.setText("重新加载");
                    retry.setOnClickListener(v->{synchronized(MainActivity.class){engine=null;}recreate();});
                    loading.addView(retry);
                });
            }
        },"transit-startup").start();
    }

    private TextView label(String value,int size) {
        var text=new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setGravity(Gravity.CENTER);
        text.setPadding(dp(18),dp(16),dp(18),dp(16));
        text.setTextColor(Color.rgb(48,72,106));
        return text;
    }

    private int dp(int n){return Math.round(getResources().getDisplayMetrics().density*n);}
    private static boolean local(Uri u){
        return "https".equals(u.getScheme()) && HOST.equals(u.getEncodedAuthority());
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void open(PhoneEngine app) {
        browser=new WebView(this);
        browser.setBackgroundColor(Color.rgb(238,242,247));
        WebSettings s=browser.getSettings();
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(false);
        s.setGeolocationEnabled(false);
        s.setSupportMultipleWindows(false);
        s.setUserAgentString(s.getUserAgentString()+" NanjingTransit/"+MobileVersion.NAME);
        browser.setWebChromeClient(new WebChromeClient());
        browser.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView web,WebResourceRequest req) {
                var u=req.getUrl();
                if(!"GET".equals(req.getMethod()))return error(405,"请求方式不支持");
                if(local(u)) {
                    try {
                        String path=u.getPath();
                        if(path==null || path.contains("..") || path.contains("\\") || !path.startsWith("/"))
                            return error(404,"资源不存在");
                        if(path.startsWith("/api/")) {
                            var params=new HashMap<String,String>();
                            for(String name:u.getQueryParameterNames())params.put(name,u.getQueryParameter(name));
                            long tick=SystemClock.elapsedRealtime();
                            byte[] data=app.request(path,params,"1".equals(params.get("archive")));
                            if(path.equals("/api/routes"))Log.i(TAG,"Computed itinerary in "+(SystemClock.elapsedRealtime()-tick)+" ms");
                            return reply(200,"application/json",new ByteArrayInputStream(data));
                        }
                        if(path.equals("/") || path.equals("/demo"))path="/index.html";
                        return reply(200,mime(path),getAssets().open("static"+path));
                    } catch(IllegalArgumentException failure) {
                        return error(400,Objects.toString(failure.getMessage(),"请检查查询条件"));
                    } catch(FileNotFoundException absent) {return error(404,"资源不存在");}
                    catch(Exception failure) {
                        Log.e(TAG,"Local response failed",failure);
                        return error(503,"暂时无法完成查询，请稍后再试。");
                    }
                }
                if(!req.isForMainFrame() && "https".equals(u.getScheme()) &&
                        "tile.openstreetmap.org".equals(u.getEncodedAuthority()) && u.getPath()!=null &&
                        u.getPath().matches("/[0-9]+/[0-9]+/[0-9]+\\.png"))return null;
                return error(403,"仅允许应用内资源");
            }

            @Override public boolean shouldOverrideUrlLoading(WebView web,WebResourceRequest req) {
                var u=req.getUrl();
                if(local(u))return u.getPath()==null || u.getPath().startsWith("/api/");
                if(req.isForMainFrame() && req.hasGesture() && "https".equals(u.getScheme())) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW,u).addCategory(Intent.CATEGORY_BROWSABLE)); }
                    catch(ActivityNotFoundException missing){Toast.makeText(MainActivity.this,"请使用浏览器打开链接",Toast.LENGTH_SHORT).show();}
                }
                return true;
            }

            private void ready() {
                if(loading==null)return;
                content.removeView(loading);
                loading=null;
            }
            @Override public void onPageCommitVisible(WebView w,String url) {ready();}
            @Override public void onPageFinished(WebView w,String url) {ready();}
        });
        content.addView(browser,0,new FrameLayout.LayoutParams(-1,-1));
        browser.loadUrl(HOME);
    }

    static String mime(String path) {
        if(path.endsWith(".html"))return "text/html";
        if(path.endsWith(".css"))return "text/css";
        if(path.endsWith(".js"))return "application/javascript";
        if(path.endsWith(".json"))return "application/json";
        if(path.endsWith(".jpg"))return "image/jpeg";
        if(path.endsWith(".png"))return "image/png";
        if(path.endsWith(".bin"))return "application/octet-stream";
        if(path.endsWith(".svg"))return "image/svg+xml";
        return "text/plain";
    }

    private static WebResourceResponse reply(int code,String type,InputStream data) {
        var headers=new HashMap<String,String>();
        headers.put("Cache-Control","no-store");
        headers.put("X-Content-Type-Options","nosniff");
        headers.put("Content-Security-Policy","default-src 'self'; script-src 'self'; img-src 'self' data: https://tile.openstreetmap.org; style-src 'self' 'unsafe-inline'; object-src 'none'; base-uri 'none'; frame-src 'none'; form-action 'self'");
        return new WebResourceResponse(type,type.startsWith("image/")?null:"UTF-8",code,code==200?"OK":"Error",headers,data);
    }
    private static WebResourceResponse error(int code,String message) {
        String json="{\"message\":"+JSONObject.quote(message)+"}";
        return reply(code,"application/json",new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }
    @Override public void onBackPressed() {
        if(browser==null){finish();return;}
        browser.evaluateJavascript("window.closeTransitPanel ? closeTransitPanel() : false",result->{
            if("true".equals(result)) return;
            if(browser!=null && browser.canGoBack())browser.goBack();
            else finish();
        });
    }
    @Override protected void onPause(){if(browser!=null)browser.onPause();super.onPause();}
    @Override protected void onResume(){super.onResume();if(browser!=null)browser.onResume();}
    @Override protected void onDestroy(){
        if(browser!=null){
            content.removeView(browser);
            browser.destroy();
            browser=null;
        }
        super.onDestroy();
    }
}
