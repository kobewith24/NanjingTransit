package cn.njtransit.check;

import android.app.*;
import android.os.*;
import android.content.*;
import android.view.*;
import android.webkit.WebView;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

/** Runs as a separate, test-only, same-signature instrumentation APK, never in production. */
public final class DeviceChecks extends Instrumentation {
    private WebView web;
    private final StringBuilder checks=new StringBuilder();
    private boolean online;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        online="yes".equals(args.getString("online"));
        start();
    }

    private static WebView browser(View v) {
        if(v instanceof WebView) return (WebView)v;
        if(v instanceof ViewGroup) {
            ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++) {
                WebView child=browser(g.getChildAt(i));
                if(child!=null)return child;
            }
        }
        return null;
    }
    private String js(String script) throws Exception {
        var result=new ArrayBlockingQueue<String>(1);
        runOnMainSync(()->web.evaluateJavascript(script,r->result.offer(r==null?"null":r)));
        return result.poll(12,TimeUnit.SECONDS);
    }
    private void waitFor(String message,String expression,long max) throws Exception {
        long until=SystemClock.elapsedRealtime()+max;
        while(SystemClock.elapsedRealtime()<until) {
            String value=js("Boolean("+expression+")");
            if("true".equals(value)) {checks.append(message).append(" OK\n");return;}
            SystemClock.sleep(200);
        }
        throw new IllegalStateException(message+" failed: "+js("document.body.innerText.slice(0,400)"));
    }
    private void checkFetch(String name, String target, String condition) throws Exception {
        js("window.testData=null;fetch("+JSONObject.quote(target)+").then(r=>r.json()).then(d=>window.testData=d);true");
        waitFor(name,"window.testData && ("+condition+")",22000);
    }
    @Override public void onStart() {
        var result=new Bundle();
        try {
            var app=startActivitySync(new Intent().setClassName("cn.njtransit.app","cn.njtransit.MainActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            var found=new AtomicReference<WebView>();
            for(int i=0;i<150 && found.get()==null;i++) {
                runOnMainSync(()->found.set(browser(app.getWindow().getDecorView())));
                SystemClock.sleep(200);
            }
            web=found.get();
            if(web==null)throw new IllegalStateException("WebView not initialized");
            waitFor("index","document.querySelector('#center-pick')?.disabled===false && !!document.getElementById('phone-example')",18000);
            waitFor("local vector map","document.querySelectorAll('#picker canvas.leaflet-tile').length>0",18000);
            checkFetch("stop suggestions","/api/map/names?q=扬州·人民医院&details=true","testData.length>=3&&testData[0].id.startsWith('stop:')");
            checkFetch("offline station table","/api/rail/trains?archive=1&origin=扬州&destination=南京&date=2026-12-14",
                    "testData.source==='archive'&&testData.trains.length===45");
            checkFetch("station search","/api/map/stops?lng=118.792783&lat=31.970804&radius=700","testData.length>=2");
            checkFetch("railway deadline","/api/routes?archive=1&origin=南京南站&destination=常州北站&mode=forecast&rail=only&maxWalk=0&departure=2026-12-14T08:30",
                    "testData.routes[0].seconds===5820 && testData.routes[0].steps[0].railConnection.trainNumber==='G7431'");
            checkFetch("morning","/api/routes?archive=1&origin=扬州市图书馆&destination=总统府&mode=morning&rail=only&departure=2026-12-13T23:00",
                    "testData.routes[0].steps.some(s=>s.railConnection?.travelDate==='2026-12-14')");
            checkFetch("normal same-city forecast","/api/routes?mode=forecast&origin=明故宫&destination=总统府&departure=2030-05-06T08:10",
                    "testData.routes.length>0&&testData.routes[0].steps[0].shape.length>1");
            checkFetch("live fallback","/api/routes?mode=live&origin=明故宫&destination=总统府&rail=off",
                    "testData.mode==='live'&&testData.routes.length>0");
            if(online) {
                js("window.testData=null;const d=new Date(Date.now()+56*3600000).toISOString().slice(0,10);fetch('/api/rail/trains?origin=扬州&destination=南京&date='+d).then(r=>r.json()).then(r=>window.testData=r);true");
                waitFor("online request","window.testData && !!testData.source",12000);
                checks.append(js("JSON.stringify([testData.date,testData.source,testData.trains.length,testData.notes])")).append('\n');
            }
            js("document.querySelector('#phone-example').click()");
            waitFor("archived itinerary","location.pathname==='/demo' && document.querySelector('.rail-ticket')?.innerText.includes('C3868')",25000);
            js("document.querySelector('#route-tabs button').click();document.querySelector('.selected .rail-actions button').click()");
            waitFor("train times","document.querySelector('.selected .train-times tr.current')?.innerText.includes('C3868')",12000);
            js("closeTransitPanel();document.querySelector('input[name=rail][value=off]').click()");
            waitFor("without trains","!document.getElementById('submit').disabled && document.querySelector('#route-tabs button')?.innerText.includes('18:35') && !document.querySelector('.rail-ticket')",25000);
            js("document.querySelector('input[name=rail][value=auto]').click()");
            waitFor("with trains","!document.getElementById('submit').disabled && document.querySelector('#route-tabs button')?.innerText.includes('C3868')",25000);
            js("document.querySelector('#pick-origin').click();document.querySelector('#center-pick').click()");
            waitFor("coordinate selection","mapPicker.picked('origin') && mapPicker.value('origin',false).startsWith('wgs:')",6000);
            result.putString("stream",checks+"DEVICE PASS\n");
            finish(Activity.RESULT_OK,result);
        } catch(Throwable e) {
            result.putString("stream",checks+"DEVICE FAIL "+android.util.Log.getStackTraceString(e));
            finish(Activity.RESULT_CANCELED,result);
        }
    }
}
