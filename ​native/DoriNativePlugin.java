package com.bionotes.shortnotes;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.WindowManager;
import androidx.activity.result.ActivityResult;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.getcapacitor.Bridge;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.google.firebase.FirebaseApp;
import com.google.firebase.messaging.FirebaseMessaging;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

@CapacitorPlugin(name = "DoriNative")
public class DoriNativePlugin extends Plugin {
    public static WeakReference<Bridge> bridgeRef = null;

    public static void emitJs(String fnName, String arg) {
        if (bridgeRef == null) return;
        Bridge b = bridgeRef.get();
        if (b == null || b.getActivity() == null || b.getWebView() == null) return;
        String safeArg = JSONObject.quote(arg == null ? "" : arg);
        String js = "if(typeof " + fnName + "==='function'){" + fnName + "(" + safeArg + ");}";
        b.getActivity().runOnUiThread(() -> b.getWebView().evaluateJavascript(js, null));
    }

    @PluginMethod
    public void getAppInfo(PluginCall call) {
        SharedPreferences prefs = getContext().getSharedPreferences("dori_prefs", Context.MODE_PRIVATE);
        JSObject ret = new JSObject();
        ret.put("isNative", true);
        ret.put("sdk", Build.VERSION.SDK_INT);
        ret.put("flagSecure", prefs.getBoolean("flag_secure", true));
        call.resolve(ret);
    }

    @PluginMethod
    public void setFlagSecure(PluginCall call) {
        boolean enabled = call.getBoolean("enabled", true);
        getContext().getSharedPreferences("dori_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("flag_secure", enabled).apply();
        Activity act = getActivity();
        if (act != null) {
            act.runOnUiThread(() -> {
                if (enabled) act.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                else act.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
            });
        }
        JSObject ret = new JSObject();
        ret.put("ok", true);
        ret.put("enabled", enabled);
        call.resolve(ret);
    }

    @PluginMethod
    public void ensureMediaPermissions(PluginCall call) {
        Activity act = getActivity();
        if (act != null) {
            List<String> req = new ArrayList<>();
            if (ContextCompat.checkSelfPermission(act, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                req.add(Manifest.permission.RECORD_AUDIO);
            }
            if (ContextCompat.checkSelfPermission(act, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                req.add(Manifest.permission.CAMERA);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(act, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                req.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(act, "android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                req.add("android.permission.POST_NOTIFICATIONS");
            }
            if (!req.isEmpty()) {
                ActivityCompat.requestPermissions(act, req.toArray(new String[0]), 4041);
            }
        }
        JSObject ret = new JSObject();
        ret.put("ok", true);
        call.resolve(ret);
    }

    @PluginMethod
    public void syncAuthSession(PluginCall call) {
        SharedPreferences.Editor ed = getContext().getSharedPreferences("dori_prefs", Context.MODE_PRIVATE).edit();
        ed.putString("id_token", call.getString("idToken", ""));
        ed.putString("refresh_token", call.getString("refreshToken", ""));
        ed.putString("uid", call.getString("uid", ""));
        ed.putString("api_key", call.getString("apiKey", ""));
        ed.putString("project_id", call.getString("projectId", ""));
        ed.putString("room_id", call.getString("roomId", ""));
        ed.putBoolean("stealth_notif", call.getBoolean("stealthNotif", true));
        ed.apply();
        JSObject ret = new JSObject();
        ret.put("ok", true);
        call.resolve(ret);
    }

    @PluginMethod
    public void getFcmToken(PluginCall call) {
        try {
            if (FirebaseApp.getApps(getContext()).isEmpty()) {
                JSObject ret = new JSObject();
                ret.put("configured", false);
                ret.put("token", "");
                call.resolve(ret);
                return;
            }
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
                JSObject ret = new JSObject();
                if (task.isSuccessful() && task.getResult() != null) {
                    String tok = task.getResult();
                    getContext().getSharedPreferences("dori_prefs", Context.MODE_PRIVATE)
                        .edit().putString("fcm_token", tok).apply();
                    ret.put("configured", true);
                    ret.put("token", tok);
                } else {
                    ret.put("configured", true);
                    ret.put("token", "");
                }
                call.resolve(ret);
            });
        } catch (Exception e) {
            JSObject ret = new JSObject();
            ret.put("configured", false);
            ret.put("token", "");
            call.resolve(ret);
        }
    }

    @PluginMethod
    public void startCallService(PluginCall call) {
        Intent i = new Intent(getContext(), DoriCallService.class);
        i.putExtra("title", call.getString("title", "Bio Notes"));
        ContextCompat.startForegroundService(getContext(), i);
        JSObject ret = new JSObject();
        ret.put("ok", true);
        call.resolve(ret);
    }

    @PluginMethod
    public void stopCallService(PluginCall call) {
        getContext().stopService(new Intent(getContext(), DoriCallService.class));
        JSObject ret = new JSObject();
        ret.put("ok", true);
        call.resolve(ret);
    }

    @PluginMethod
    public void startScreenShareService(PluginCall call) {
        MediaProjectionManager mpm = (MediaProjectionManager) getContext().getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null) {
            JSObject ret = new JSObject();
            ret.put("ok", false);
            call.resolve(ret);
            return;
        }
        startActivityForResult(call, mpm.createScreenCaptureIntent(), "handleScreenCaptureResult");
    }

    @ActivityCallback
    private void handleScreenCaptureResult(PluginCall call, ActivityResult result) {
        JSObject ret = new JSObject();
        if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
            DoriScreenShareService.pendingResultCode = result.getResultCode();
            DoriScreenShareService.pendingData = result.getData();
            ContextCompat.startForegroundService(getContext(), new Intent(getContext(), DoriScreenShareService.class));
            ret.put("ok", true);
        } else {
            ret.put("ok", false);
        }
        call.resolve(ret);
    }

    @PluginMethod
    public void stopScreenShareService(PluginCall call) {
        getContext().stopService(new Intent(getContext(), DoriScreenShareService.class));
        JSObject ret = new JSObject();
        ret.put("ok", true);
        call.resolve(ret);
    }

    @PluginMethod
    public void saveImageToGallery(PluginCall call) {
        JSObject ret = new JSObject();
        try {
            String dataUrl = call.getString("dataUrl", "");
            String fileName = call.getString("fileName", "note-snap-" + System.currentTimeMillis() + ".jpg");
            int comma = dataUrl.indexOf(',');
            String b64 = comma >= 0 ? dataUrl.substring(comma + 1) : dataUrl;
            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/BioNotes");
                Uri uri = getContext().getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    try (OutputStream os = getContext().getContentResolver().openOutputStream(uri)) {
                        if (os != null) os.write(bytes);
                    }
                    ret.put("ok", true);
                } else {
                    ret.put("ok", false);
                }
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "BioNotes");
                if (!dir.exists()) dir.mkdirs();
                File out = new File(dir, fileName);
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    fos.write(bytes);
                }
                ret.put("ok", true);
            }
        } catch (Exception e) {
            ret.put("ok", false);
        }
        call.resolve(ret);
    }

    @PluginMethod
    public void vibratePattern(PluginCall call) {
        try {
            Vibrator v = (Vibrator) getContext().getSystemService(Context.VIBRATOR_SERVICE);
            JSArray arr = call.getArray("pattern");
            long[] pat = new long[]{0, 90, 120, 90};
            if (arr != null && arr.length() > 0) {
                pat = new long[arr.length()];
                for (int i = 0; i < arr.length(); i++) pat[i] = arr.optLong(i, 60);
            }
            if (v != null && v.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(VibrationEffect.createWaveform(pat, -1));
                } else {
                    v.vibrate(pat, -1);
                }
            }
        } catch (Exception ignored) {}
        call.resolve();
    }

    @PluginMethod
    public void minimizeApp(PluginCall call) {
        Activity act = getActivity();
        if (act != null) act.runOnUiThread(() -> act.moveTaskToBack(true));
        call.resolve();
    }
}
