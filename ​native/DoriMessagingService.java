package com.bionotes.shortnotes;

import android.app.ActivityManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.json.JSONObject;

public class DoriMessagingService extends FirebaseMessagingService {
    private static final String TAG = "BioNotesPush";
    private static final String CHANNEL_ID = "bio_notes_reminders_v2";
    private static final int SAGE_ACCENT = 0xFF4A8364;

    private static final String[][] COZY_BIO_REMINDERS = new String[][] {
        {"n1", "Ch. 01 • कोशिका", "Biology revise time 🌿", "Koshika ki sanrachna wala chhota note baki hai… mitochondria & ribosome 2 min me dekh lo!"},
        {"n2", "Ch. 02 • पादप कार्यिकी", "Padap kaaryiki pdhna baki hai 🌱", "Chlorophyll, Grana & Stroma wala easy equation aaj ek baar revise kar lena!"},
        {"n4", "Ch. 04 • आनुवंशिकी", "Chhota sa Bio recap ✨", "DNA aur RNA ka pyara short table pending hai — bas ek nazar daal lo!"},
        {"n3", "Ch. 03 • मानव शरीर", "Paachan tantra revision time ☕", "Pepsin, HCl aur pitt ras wale highlighted points ek baar phir dekh lo."},
        {"n5", "Ch. 05 • परिसंचरण", "Aaj ka sweet study nudge 🫀", "Hridaya ke 4 kaksh & BP (120/80 mmHg) wala note wait kar raha hai."},
        {"n6", "Ch. 06 • पादप हार्मोन", "Bas 1 quick page baki hai 🌸", "Auxin, Gibberellin, Cytokinin & ABA ka easy trick note ready hai."}
    };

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

        String type = firstNonEmpty(data.get("type"), data.get("kind"), "dori_msg");
        String roomId = data.get("roomId");
        String msgId = data.get("msgId");
        boolean isCall = "dori_call".equals(type);
        boolean isPing = msgId != null && msgId.startsWith("ping-");
        boolean stealth = !"0".equals(data.get("stealthNotif")) && prefs.getBoolean("stealth_notif", true);

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock wl = pm != null ? pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BioNotes:PushWake") : null;
        try {
            if (wl != null) wl.acquire(8000L);

            String prevStatus = "";
            if ("dori_msg".equals(type) && !isPing && roomId != null && !roomId.isEmpty() && msgId != null && !msgId.isEmpty()) {
                prevStatus = markMessageDelivered(prefs, myUid, roomId, msgId);
            }

            // Suppress banner if user is already actively inside the app OR already read this message
            boolean appInForeground = isAppInForeground(pm);
            boolean alreadySeen = "seen".equals(prevStatus);
            if (!isPing && (appInForeground || alreadySeen)) {
                return;
            }

            showCozyNotification(prefs, data, isCall, stealth);
        } catch (Exception e) {
            Log.w(TAG, "Push handling error: " + e.getMessage());
        } finally {
            if (wl != null && wl.isHeld()) wl.release();
        }
    }

    private boolean isAppInForeground(PowerManager pm) {
        try {
            if (pm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH && !pm.isInteractive()) {
                return false;
            }
            ActivityManager.RunningAppProcessInfo info = new ActivityManager.RunningAppProcessInfo();
            ActivityManager.getMyMemoryState(info);
            return info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
        } catch (Exception ignored) {
            return false;
        }
    }

    private String markMessageDelivered(SharedPreferences prefs, String myUid, String roomId, String msgId) {
        HttpURLConnection getConn = null;
        HttpURLConnection patchConn = null;
        try {
            String apiKey = prefs.getString("api_key", "");
            String projectId = prefs.getString("project_id", "");
            String refreshToken = prefs.getString("refresh_token", "");
            String idToken = prefs.getString("id_token", "");
            if (apiKey.isEmpty() || projectId.isEmpty()) return "";

            if (!refreshToken.isEmpty()) {
                String refreshed = refreshFirebaseIdToken(apiKey, refreshToken, prefs);
                if (refreshed != null && !refreshed.isEmpty()) idToken = refreshed;
            }
            if (idToken.isEmpty()) return "";

            String encProject = encPath(projectId);
            String encRoom = encPath(roomId);
            String encMsg = encPath(msgId);
            String docUrl = "https://firestore.googleapis.com/v1/projects/" + encProject
                + "/databases/(default)/documents/dori_rooms/" + encRoom + "/messages/" + encMsg;

            String currentStatus = "";
            long msgTs = 0L;
            getConn = (HttpURLConnection) new URL(docUrl + "?mask.fieldPaths=status&mask.fieldPaths=ts").openConnection();
            getConn.setRequestMethod("GET");
            getConn.setConnectTimeout(4500);
            getConn.setReadTimeout(4500);
            getConn.setRequestProperty("Authorization", "Bearer " + idToken);
            if (getConn.getResponseCode() == 200) {
                String body = readStream(getConn);
                JSONObject json = new JSONObject(body);
                JSONObject fields = json.optJSONObject("fields");
                if (fields != null) {
                    JSONObject statusObj = fields.optJSONObject("status");
                    if (statusObj != null) currentStatus = statusObj.optString("stringValue", "");
                    JSONObject tsObj = fields.optJSONObject("ts");
                    if (tsObj != null) {
                        String tsStr = tsObj.optString("integerValue", "");
                        if (!tsStr.isEmpty()) {
                            try { msgTs = Long.parseLong(tsStr); } catch (NumberFormatException ignored) {}
                        } else {
                            msgTs = (long) tsObj.optDouble("doubleValue", 0.0);
                        }
                    }
                }
                if (!"sent".equals(currentStatus)) {
                    return currentStatus; // Never downgrade seen/delivered
                }
            } else {
                Log.w(TAG, "GET status HTTP " + getConn.getResponseCode());
            }

            // PATCH message status -> delivered
            patchConn = (HttpURLConnection) new URL(docUrl + "?updateMask.fieldPaths=status").openConnection();
            patchConn.setRequestMethod("POST");
            patchConn.setRequestProperty("X-HTTP-Method-Override", "PATCH");
            patchConn.setRequestProperty("Authorization", "Bearer " + idToken);
            patchConn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            patchConn.setConnectTimeout(4500);
            patchConn.setReadTimeout(4500);
            patchConn.setDoOutput(true);
            String payload = new JSONObject()
                .put("fields", new JSONObject().put("status", new JSONObject().put("stringValue", "delivered")))
                .toString();
            try (OutputStream os = patchConn.getOutputStream()) {
                os.write(payload.getBytes(StandardCharsets.UTF_8));
            }
            int patchCode = patchConn.getResponseCode();
            if (patchCode < 200 || patchCode >= 300) {
                Log.w(TAG, "PATCH delivered HTTP " + patchCode);
            }

            // Best-effort room watermark update so sender sees grey double-tick even faster
            if (myUid != null && !myUid.isEmpty() && msgTs > 0L && patchCode >= 200 && patchCode < 300) {
                patchRoomDeliveredWatermark(encProject, encRoom, myUid, msgTs, idToken);
            }
            return currentStatus;
        } catch (Exception e) {
            Log.w(TAG, "markMessageDelivered failed: " + e.getMessage());
            return "";
        } finally {
            if (getConn != null) getConn.disconnect();
            if (patchConn != null) patchConn.disconnect();
        }
    }

    private void patchRoomDeliveredWatermark(String encProject, String encRoom, String myUid, long msgTs, String idToken) {
        HttpURLConnection conn = null;
        try {
            if (!myUid.matches("[A-Za-z0-9_]+")) return;
            String url = "https://firestore.googleapis.com/v1/projects/" + encProject
                + "/databases/(default)/documents/dori_rooms/" + encRoom
                + "?updateMask.fieldPaths=lastDeliveredMsgTs." + myUid
                + "&updateMask.fieldPaths=updatedAt";
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setRequestProperty("X-HTTP-Method-Override", "PATCH");
            conn.setRequestProperty("Authorization", "Bearer " + idToken);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(3500);
            conn.setDoOutput(true);
            JSONObject fields = new JSONObject()
                .put("lastDeliveredMsgTs", new JSONObject().put("mapValue", new JSONObject()
                    .put("fields", new JSONObject().put(myUid, new JSONObject().put("integerValue", String.valueOf(msgTs))))))
                .put("updatedAt", new JSONObject().put("integerValue", String.valueOf(System.currentTimeMillis())));
            String payload = new JSONObject().put("fields", fields).toString();
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload.getBytes(StandardCharsets.UTF_8));
            }
            conn.getResponseCode();
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String refreshFirebaseIdToken(String apiKey, String refreshToken, SharedPreferences prefs) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("https://securetoken.googleapis.com/v1/token?key=" + URLEncoder.encode(apiKey, "UTF-8"));
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(4500);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            conn.setDoOutput(true);
            String form = "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(refreshToken, "UTF-8");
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
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    private String encPath(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s;
        }
    }

    private String firstNonEmpty(String... vals) {
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    private boolean isBoringFallback(String s) {
        if (s == null) return true;
        String t = s.trim();
        return t.isEmpty()
            || "Bio Notes".equalsIgnoreCase(t)
            || "New note".equalsIgnoreCase(t)
            || "New note revision synced".equalsIgnoreCase(t)
            || "Study session reminder".equalsIgnoreCase(t);
    }

    private String[] nextCozyReminder(SharedPreferences prefs) {
        int idx = prefs.getInt("stealth_notif_cursor", 0);
        if (idx < 0) idx = 0;
        String[] item = COZY_BIO_REMINDERS[idx % COZY_BIO_REMINDERS.length];
        prefs.edit().putInt("stealth_notif_cursor", (idx + 1) % COZY_BIO_REMINDERS.length).apply();
        return item;
    }

    private String readStream(HttpURLConnection conn) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        }
        return sb.toString();
    }

    private void showCozyNotification(SharedPreferences prefs, Map<String, String> data, boolean isCall, boolean stealth) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, "android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Study Reminders", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Cozy biology revision reminders");
            ch.enableVibration(!stealth || isCall);
            ch.enableLights(true);
            ch.setLightColor(SAGE_ACCENT);
            nm.createNotificationChannel(ch);
        }

        String rawTitle = data.get("title");
        String rawBody = data.get("body");
        String rawTag = data.get("tag");
        String noteId = firstNonEmpty(data.get("noteId"), "");
        String openScreen = firstNonEmpty(data.get("openScreen"), "notes");

        String title;
        String body;
        String subTag;
        if (stealth) {
            if (isBoringFallback(rawTitle) || isBoringFallback(rawBody)) {
                String[] pick = nextCozyReminder(prefs);
                if (noteId.isEmpty()) noteId = pick[0];
                subTag = !isBoringFallback(rawTag) ? rawTag.trim() : (isCall ? "Study Break" : pick[1]);
                title = !isBoringFallback(rawTitle) ? rawTitle.trim() : (isCall ? "Study session reminder 🌙" : pick[2]);
                body = !isBoringFallback(rawBody) ? rawBody.trim() : (isCall ? "Chhota sa break le lo — Biology short notes wait kar rahe hain ☕" : pick[3]);
            } else {
                title = rawTitle.trim();
                body = rawBody.trim();
                subTag = firstNonEmpty(rawTag, "Short Notes");
            }
        } else {
            title = !isBoringFallback(rawTitle) ? rawTitle.trim() : (isCall ? "Incoming audio call" : "New message");
            body = !isBoringFallback(rawBody) ? rawBody.trim() : (isCall ? "Cozy audio call..." : "Open app to read");
            subTag = "";
        }

        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra("openScreen", openScreen);
        if (!noteId.isEmpty()) open.putExtra("noteId", noteId);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(this, isCall ? 91 : 90, open, flags);

        NotificationCompat.Builder nb = new NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setColor(SAGE_ACCENT)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(subTag.isEmpty()
                ? new NotificationCompat.BigTextStyle().setBigContentTitle(title).bigText(body)
                : new NotificationCompat.BigTextStyle().setBigContentTitle(title).bigText(body).setSummaryText(subTag))
            .setCategory(isCall && !stealth ? NotificationCompat.CATEGORY_CALL : NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setPriority(isCall ? NotificationCompat.PRIORITY_HIGH : NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pi);

        if (!subTag.isEmpty()) {
            nb.setSubText(subTag);
        }
        nm.notify(isCall ? 1002 : 1001, nb.build());
    }
}
