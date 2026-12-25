package com.bionotes.shortnotes;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.PowerManager;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.json.JSONObject;

public class DoriMessagingService extends FirebaseMessagingService {
    private static final String CHANNEL_ID = "bio_notes_updates";

    @Override
    public void onNewToken(String token) {
        super.onNewToken(token);
        getSharedPreferences("dori_prefs", MODE_PRIVATE).edit().putString("fcm_token", token).apply();
        DoriNativePlugin.emitJs("window.__onDoriFcmToken", token);
    }

    @Override
    public void onMessageReceived(RemoteMessage remoteMessage) {
        Map<String, String> data = remoteMessage.getData();
        if (data == null || data.isEmpty()) return;

        SharedPreferences prefs = getSharedPreferences("dori_prefs", MODE_PRIVATE);
        String myUid = prefs.getString("uid", "");
        String senderUid = data.get("senderUid");
        if (senderUid != null && !senderUid.isEmpty() && senderUid.equals(myUid)) return;

        String type = data.get("type");
        String roomId = data.get("roomId");
        String msgId = data.get("msgId");
        boolean stealth = !"0".equals(data.get("stealthNotif")) && prefs.getBoolean("stealth_notif", true);

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock wl = pm != null ? pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BioNotes:PushWake") : null;
        try {
            if (wl != null) wl.acquire(8000L);
            if ("dori_msg".equals(type) && roomId != null && msgId != null && !msgId.isEmpty()) {
                markMessageDelivered(prefs, roomId, msgId);
            }
            showNeutralNotification("dori_call".equals(type), stealth);
        } catch (Exception ignored) {
        } finally {
            if (wl != null && wl.isHeld()) wl.release();
        }
    }

    private void markMessageDelivered(SharedPreferences prefs, String roomId, String msgId) {
        try {
            String apiKey = prefs.getString("api_key", "");
            String projectId = prefs.getString("project_id", "");
            String refreshToken = prefs.getString("refresh_token", "");
            String idToken = prefs.getString("id_token", "");
            if (apiKey.isEmpty() || projectId.isEmpty()) return;

            if (!refreshToken.isEmpty()) {
                String refreshed = refreshFirebaseIdToken(apiKey, refreshToken, prefs);
                if (refreshed != null && !refreshed.isEmpty()) idToken = refreshed;
            }
            if (idToken.isEmpty()) return;

            String docUrl = "https://firestore.googleapis.com/v1/projects/" + projectId
                + "/databases/(default)/documents/dori_rooms/" + roomId + "/messages/" + msgId;

            HttpURLConnection getConn = (HttpURLConnection) new URL(docUrl + "?mask.fieldPaths=status").openConnection();
            getConn.setRequestMethod("GET");
            getConn.setConnectTimeout(4500);
            getConn.setReadTimeout(4500);
            getConn.setRequestProperty("Authorization", "Bearer " + idToken);
            if (getConn.getResponseCode() == 200) {
                String body = readStream(getConn);
                JSONObject json = new JSONObject(body);
                JSONObject fields = json.optJSONObject("fields");
                JSONObject statusObj = fields != null ? fields.optJSONObject("status") : null;
                String currentStatus = statusObj != null ? statusObj.optString("stringValue", "") : "";
                if (!"sent".equals(currentStatus)) return; // Never downgrade seen/delivered
            }
            getConn.disconnect();

            HttpURLConnection patchConn = (HttpURLConnection) new URL(docUrl + "?updateMask.fieldPaths=status").openConnection();
            patchConn.setRequestMethod("POST");
            patchConn.setRequestProperty("X-HTTP-Method-Override", "PATCH");
            patchConn.setRequestProperty("Authorization", "Bearer " + idToken);
            patchConn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            patchConn.setConnectTimeout(4500);
            patchConn.setReadTimeout(4500);
            patchConn.setDoOutput(true);
            String payload = "{\"fields\":{\"status\":{\"stringValue\":\"delivered\"}}}";
            try (OutputStream os = patchConn.getOutputStream()) {
                os.write(payload.getBytes(StandardCharsets.UTF_8));
            }
            patchConn.getResponseCode();
            patchConn.disconnect();
        } catch (Exception ignored) {}
    }

    private String refreshFirebaseIdToken(String apiKey, String refreshToken, SharedPreferences prefs) {
        try {
            URL url = new URL("https://securetoken.googleapis.com/v1/token?key=" + apiKey);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(4500);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            conn.setDoOutput(true);
            String form = "grant_type=refresh_token&refresh_token=" + refreshToken;
            try (OutputStream os = conn.getOutputStream()) {
                os.write(form.getBytes(StandardCharsets.UTF_8));
            }
            if (conn.getResponseCode() == 200) {
                JSONObject res = new JSONObject(readStream(conn));
                String newId = res.optString("id_token", "");
                String newRef = res.optString("refresh_token", refreshToken);
                if (!newId.isEmpty()) {
                    prefs.edit().putString("id_token", newId).putString("refresh_token", newRef).apply();
                    return newId;
                }
            }
            conn.disconnect();
        } catch (Exception ignored) {}
        return null;
    }

    private String readStream(HttpURLConnection conn) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        }
        return sb.toString();
    }

    private void showNeutralNotification(boolean isCall, boolean stealth) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, "android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Notes Sync", NotificationManager.IMPORTANCE_HIGH);
            ch.enableVibration(!stealth || isCall);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(this, isCall ? 91 : 90, open, flags);

        String title = "Bio Notes";
        String text = stealth
            ? (isCall ? "Study session reminder" : "New note revision synced")
            : (isCall ? "Incoming audio call" : "New message");

        NotificationCompat.Builder nb = new NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setPriority(isCall ? NotificationCompat.PRIORITY_HIGH : NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pi);
        nm.notify(isCall ? 1002 : 1001, nb.build());
    }
}
