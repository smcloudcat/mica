package cn.czzu.mica;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.util.Rational;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.WebChromeClient.CustomViewCallback;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.Toast;
import com.google.gson.JsonObject;
import com.google.gson.JsonElement;
import java.util.Map;
import java.util.function.IntConsumer;

/** Only the fullscreen custom view can enter PiP. The original WebView owns playback. */
final class VideoRoom {
    private final Activity activity;
    private final FrameLayout root;
    private final IntConsumer skip;
    private FrameLayout layer;
    private HorizontalScrollView controls;
    private View touch;
    private CustomViewCallback callback;
    private WebView owner;
    private int orientation;
    private boolean waitingPip, keepAwake, gestures;
    private final Runnable resetPip = () -> { if (!activityInPip()) restoreControls(); };
    VideoRoom(Activity activity, FrameLayout root, IntConsumer skip) {
        this.activity = activity; this.root = root; this.skip = skip;
    }
    boolean active() { return layer != null; }
    boolean owns(WebView web) { return active() && owner==web; }
    boolean inPip() { return active() && (waitingPip || activityInPip()); }
    private boolean activityInPip() { return activity.isInPictureInPictureMode(); }
    private int dp(int n) { return Math.round(n*activity.getResources().getDisplayMetrics().density); }
    private void message(String text) { Toast.makeText(activity,text,Toast.LENGTH_SHORT).show(); }
    private Button button(LinearLayout row, String label, View.OnClickListener action) {
        Button b=new Button(activity); b.setText(label); b.setTextSize(13); b.setTextColor(Color.WHITE);
        b.setAllCaps(false); b.setBackgroundColor(0xcc182230); b.setMinWidth(dp(52)); b.setMinimumWidth(dp(52));
        b.setPadding(dp(12),0,dp(12),0); b.setOnClickListener(action);
        row.addView(b,new LinearLayout.LayoutParams(-2,dp(44))); return b;
    }
    void show(WebView web, View custom, CustomViewCallback done) {
        if (active() || custom==null || custom.getParent()!=null || done==null || activityInPip()) {
            if (done!=null) done.onCustomViewHidden(); return;
        }
        orientation=activity.getRequestedOrientation(); owner=web; callback=done;
        keepAwake=(activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)!=0;
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        layer=new FrameLayout(activity); layer.setBackgroundColor(Color.BLACK);
        layer.setClickable(true); layer.addView(custom,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        // Gesture zones only occupy the middle band and are explicitly opt-in.
        LinearLayout zones=new LinearLayout(activity); touch=zones; touch.setVisibility(View.GONE);
        for (int direction : new int[]{-10,0,10}) {
            View area=new View(activity);
            if (direction!=0) {
                area.setContentDescription(direction<0?"后退十秒":"前进十秒");
                area.setOnClickListener(v -> skip.accept(direction));
                android.view.GestureDetector detector=new android.view.GestureDetector(activity,new android.view.GestureDetector.SimpleOnGestureListener(){
                    @Override public boolean onDown(MotionEvent e) { return true; }
                    @Override public boolean onDoubleTap(MotionEvent e) { area.performClick(); return true; }
                });
                area.setOnTouchListener((v,e)->detector.onTouchEvent(e));
            }
            zones.addView(area,new LinearLayout.LayoutParams(0,-1,1));
        }
        layer.addView(touch,new FrameLayout.LayoutParams(-1,dp(130),Gravity.CENTER));
        controls=new HorizontalScrollView(activity); LinearLayout row=new LinearLayout(activity); controls.addView(row);
        button(row,"退出",v -> close());
        button(row,"横竖屏",v -> {
            boolean landscape=root.getWidth()>root.getHeight();
            try { activity.setRequestedOrientation(landscape?ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT:ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE); }
            catch (RuntimeException ex) { message("当前系统限制旋转"); }
        });
        button(row,"画中画",v -> enterPip());
        button(row,"双击跳转：关",v -> {
            gestures=!gestures; boolean on=gestures; touch.setVisibility(on?View.VISIBLE:View.GONE);
            ((Button)v).setText(on?"双击跳转：开":"双击跳转：关");
            if (on) message("双击视频中部左侧后退、右侧前进 10 秒");
        });
        layer.addView(controls,new FrameLayout.LayoutParams(-2,dp(44),Gravity.TOP|Gravity.CENTER_HORIZONTAL));
        root.addView(layer,new FrameLayout.LayoutParams(-1,-1)); layer.bringToFront(); custom.requestFocus();
    }
    private void enterPip() {
        if (inPip() || !active()) return;
        if (!activity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) { message("设备不支持画中画"); return; }
        waitingPip=true; controls.setVisibility(View.GONE); touch.setVisibility(View.GONE);
        try {
            Rational ratio = root.getWidth()>=root.getHeight()?new Rational(16,9):new Rational(9,16);
            if (activity.enterPictureInPictureMode(new PictureInPictureParams.Builder().setAspectRatio(ratio).build())) {
                root.postDelayed(resetPip,2000); return;
            }
        } catch (RuntimeException ignored) { /* permission or OEM restrictions */ }
        restoreControls(); message("画中画未启动，请检查系统权限");
    }
    private void restoreControls() {
        waitingPip=false;
        if (active() && controls!=null) {
            controls.setVisibility(View.VISIBLE);
            if (gestures) touch.setVisibility(View.VISIBLE);
        }
    }
    void pipChanged(boolean enabled) {
        root.removeCallbacks(resetPip); waitingPip=false; if (!enabled) restoreControls();
    }
    void close() {
        if (!active()) return;
        CustomViewCallback done=callback; callback=null; owner=null;
        FrameLayout old=layer; layer=null; waitingPip=false; gestures=false; controls=null; touch=null; root.removeCallbacks(resetPip);
        root.removeView(old); old.removeAllViews();
        if (!keepAwake) activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        try { activity.setRequestedOrientation(orientation); } catch (RuntimeException ignored) { }
        if (done!=null) try { done.onCustomViewHidden(); } catch (RuntimeException ignored) { }
    }
    static double number(JsonObject p,String key) {
        JsonElement v=p.get(key);
        if (v==null||!v.isJsonPrimitive()||!v.getAsJsonPrimitive().isNumber()) return Double.NaN;
        return v.getAsDouble();
    }
    static Map<String,Object> action(JsonObject p) {
        if (p.get("command")==null || !p.get("command").isJsonPrimitive() || !p.get("command").getAsJsonPrimitive().isString()) throw new IllegalArgumentException("无效的视频操作");
        String command=p.get("command").getAsString();
        if ("sample".equals(command)) return Map.of("command",command);
        double seconds=number(p,"seconds"), duration=number(p,"duration");
        if ("seek".equals(command) && seconds>=0 && seconds<duration && duration>=1 && duration<=604800)
            return Map.of("command",command,"seconds",seconds,"duration",duration);
        throw new IllegalArgumentException("无效的视频操作");
    }
    static Map<String,Object> parse(String raw) {
        if (raw==null || raw.length()>256) return null;
        try {
            JsonObject p=SafeHttp.JSON.fromJson(raw,JsonObject.class);
            if (p==null || p.size()!=3 || !p.has("playing") || !p.get("playing").isJsonPrimitive() || !p.get("playing").getAsJsonPrimitive().isBoolean()) return null;
            double position=number(p,"position"), duration=number(p,"duration");
            if (!(duration>=1 && duration<=604800 && position>=0 && position<=duration)) return null;
            return Map.of("position",position,"duration",duration,"playing",p.get("playing").getAsBoolean());
        } catch (RuntimeException bad) { return null; }
    }
}
