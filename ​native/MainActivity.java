package com.bionotes.shortnotes;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.OnBackPressedCallback;
import com.getcapacitor.BridgeActivity;
import java.lang.ref.WeakReference;

/**
 * MainActivity with a native solid Bio Notes stealth cover.
 * Prevents Android WebView's cached chat GPU buffer from flashing for even
 * a single frame when resuming from Home, Recents, Back, or a notification tap.
 */
public class MainActivity extends BridgeActivity {
    private static final String[] NOTIF_EXTRA_KEYS = new String[] {
        "noteId", "note_id", "dori_note_id", "noteID",
        "openScreen", "roomId", "kind", "msgId", "google.message_id", "from"
    };

    private static final int REVEAL_SETTLE_DELAY_MS = 320;
    private static final int REVEAL_FADE_MS = 110;
    private static final int LOCK_RETRY_DELAY_MS = 120;
    private static final int MAX_LOCK_RETRIES = 14;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private View stealthCover;
    private Runnable pendingReveal;
    private Runnable pendingRetry;
    private int lockSeq = 0;
    private boolean isResumedState = false;
    private boolean needsLockOnResume = false;
    private String pendingNotifNoteId = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(DoriNativePlugin.class);
        super.onCreate(savedInstanceState);

        try {
            DoriNativePlugin.bridgeRef = new WeakReference<>(getBridge());
        } catch (Exception ignored) {}

        // Apply FLAG_SECURE privacy setting (blocks screenshots & Recents preview)
        try {
            SharedPreferences prefs = getSharedPreferences("dori_prefs", MODE_PRIVATE);
            if (prefs.getBoolean("flag_secure", true)) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            }
        } catch (Exception ignored) {}

        // Configure WebView settings
        WebView webView = getSafeWebView();
        if (webView != null) {
            try {
                WebSettings ws = webView.getSettings();
                ws.setMediaPlaybackRequiresUserGesture(false);
                ws.setDomStorageEnabled(true);
                ws.setJavaScriptEnabled(true);
            } catch (Exception ignored) {}
        }

        // Attach native Bio Notes cover on top of the entire WebView
        stealthCover = buildStealthBioNotesCover();
        addContentView(
            stealthCover,
            new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        );

        // If cold-started from a notification, cover immediately until Bio Notes locks in
        Intent launchIntent = getIntent();
        if (isNotifIntent(launchIntent)) {
            pendingNotifNoteId = extractNoteId(launchIntent);
            needsLockOnResume = true;
            showStealthCover();
        } else {
            stealthCover.setVisibility(View.GONE);
        }

        // Intercept Android Back button: cover & lock BEFORE moving task to background
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                WebView wv = getSafeWebView();
                if (wv != null) {
                    wv.evaluateJavascript(
                        "(function(){try{return (typeof window.__doriHandleBack==='function')?!!window.__doriHandleBack():false;}catch(e){return false;}})()",
                        value -> {
                            if (!"true".equals(value)) {
                                hideToBackgroundStealth();
                            }
                        }
                    );
                } else {
                    hideToBackgroundStealth();
                }
            }
        });
    }

    @Override
    protected void onUserLeaveHint() {
        // Fires immediately when pressing Home or Recents (before Recents snapshot)
        showStealthCover();
        needsLockOnResume = true;
        forceJsLockImmediate(null);
        super.onUserLeaveHint();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        // Cover FIRST — before super or WebView can display a single stale frame
        setIntent(intent);
        showStealthCover();
        needsLockOnResume = true;
        String nid = extractNoteId(intent);
        if (!nid.isEmpty()) {
            pendingNotifNoteId = nid;
        }
        forceJsLockImmediate(pendingNotifNoteId);
        super.onNewIntent(intent);
        if (isResumedState) {
            enforceBioNotesLockAndReveal(pendingNotifNoteId, 0);
        }
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        if (needsLockOnResume) {
            showStealthCover();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (needsLockOnResume) {
            showStealthCover();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        isResumedState = true;
        boolean coverVisible = (stealthCover != null && stealthCover.getVisibility() == View.VISIBLE);
        if (needsLockOnResume || coverVisible) {
            showStealthCover();
            enforceBioNotesLockAndReveal(pendingNotifNoteId, 0);
        }
    }

    @Override
    protected void onPause() {
        isResumedState = false;
        cancelScheduledCallbacks();
        super.onPause();
    }

    @Override
    protected void onStop() {
        // Guarantee native Bio Notes cover sits on top whenever app leaves foreground
        showStealthCover();
        needsLockOnResume = true;
        forceJsLockImmediate(null);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        cancelScheduledCallbacks();
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    /**
     * Puts the opaque Bio Notes cover up, triggers instant JS lock, and sends
     * the task to background on the next frame so chat is never snapshotted.
     */
    private void hideToBackgroundStealth() {
        showStealthCover();
        needsLockOnResume = true;
        forceJsLockImmediate(null);
        mainHandler.post(() -> {
            try {
                moveTaskToBack(true);
            } catch (Exception ignored) {}
        });
    }

    private WebView getSafeWebView() {
        try {
            if (getBridge() != null) {
                return getBridge().getWebView();
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void cancelScheduledCallbacks() {
        if (pendingReveal != null) {
            mainHandler.removeCallbacks(pendingReveal);
            pendingReveal = null;
        }
        if (pendingRetry != null) {
            mainHandler.removeCallbacks(pendingRetry);
            pendingRetry = null;
        }
    }

    /**
     * Instantly covers the WebView with the opaque native Bio Notes screen.
     */
    private void showStealthCover() {
        lockSeq++;
        cancelScheduledCallbacks();
        if (stealthCover != null) {
            stealthCover.animate().cancel();
            stealthCover.setAlpha(1f);
            stealthCover.setVisibility(View.VISIBLE);
            stealthCover.bringToFront();
        }
    }

    /**
     * Fires an immediate fire-and-forget JS lock when leaving the foreground.
     */
    private void forceJsLockImmediate(String noteId) {
        WebView wv = getSafeWebView();
        if (wv == null) return;
        try {
            wv.evaluateJavascript(buildLockJs(noteId), null);
        } catch (Exception ignored) {}
    }

    /**
     * Locks the WebView DOM to Bio Notes first, waits until Chromium commits
     * the Bio Notes frame (REVEAL_SETTLE_DELAY_MS), then smoothly fades out
     * the native cover so zero chat frames can ever leak.
     */
    private void enforceBioNotesLockAndReveal(String noteId, int attempt) {
        final int seq = lockSeq;
        WebView wv = getSafeWebView();
        if (wv == null) {
            if (attempt < MAX_LOCK_RETRIES) {
                pendingRetry = () -> {
                    if (seq == lockSeq && isResumedState) {
                        enforceBioNotesLockAndReveal(noteId, attempt + 1);
                    }
                };
                mainHandler.postDelayed(pendingRetry, LOCK_RETRY_DELAY_MS);
            } else {
                scheduleReveal(seq, 100);
            }
            return;
        }

        try {
            wv.evaluateJavascript(buildLockJs(noteId), value -> {
                if (seq != lockSeq || !isResumedState || isFinishing() || isDestroyed()) {
                    return;
                }
                if ("\"locked\"".equals(value)) {
                    // Wait for Chromium GPU surface to commit pure Bio Notes frames
                    scheduleReveal(seq, REVEAL_SETTLE_DELAY_MS);
                } else if (attempt < MAX_LOCK_RETRIES) {
                    pendingRetry = () -> {
                        if (seq == lockSeq && isResumedState) {
                            enforceBioNotesLockAndReveal(noteId, attempt + 1);
                        }
                    };
                    mainHandler.postDelayed(pendingRetry, LOCK_RETRY_DELAY_MS);
                } else {
                    // Safety exit so cover can never get stuck on offline/error screens
                    scheduleReveal(seq, 100);
                }
            });
        } catch (Exception ignored) {
            scheduleReveal(seq, 150);
        }
    }

    private void scheduleReveal(final int seq, int delayMs) {
        if (pendingReveal != null) {
            mainHandler.removeCallbacks(pendingReveal);
        }
        pendingReveal = () -> {
            pendingReveal = null;
            if (seq != lockSeq || !isResumedState || isFinishing() || isDestroyed()) {
                return;
            }
            needsLockOnResume = false;
            pendingNotifNoteId = "";
            if (stealthCover != null) {
                stealthCover.animate()
                    .alpha(0f)
                    .setDuration(REVEAL_FADE_MS)
                    .withEndAction(() -> {
                        if (seq == lockSeq && stealthCover != null) {
                            stealthCover.setVisibility(View.GONE);
                            stealthCover.setAlpha(1f);
                        }
                    })
                    .start();
            }
        };
        mainHandler.postDelayed(pendingReveal, delayMs);
    }

    /**
     * Inline lock script executed directly inside WebView.
     * Hides #chat-screen synchronously with zero transition even on older HTML,
     * and preserves pending noteId for cold-start chapter highlight.
     */
    private String buildLockJs(String noteId) {
        String safeId = (noteId == null) ? "" : noteId.replaceAll("[^a-zA-Z0-9_-]", "");
        return "(function(){"
            + "try{"
            + "var cs=document.getElementById('chat-screen');"
            + "var ns=document.getElementById('notes-screen');"
            + "var intro=document.getElementById('intro-screen');"
            + "var nid='" + safeId + "'||(window.__doriPendingNoteId||'');"
            + "if(nid){window.__doriPendingNoteId=nid;}"
            + "if(!ns||!cs){return 'not_ready';}"
            + "document.body.classList.remove('chat-unlocked');"
            + "if(intro){intro.style.transition='none';intro.classList.add('dismissed');}"
            + "cs.style.transition='none';"
            + "cs.classList.remove('active');"
            + "cs.style.display='none';"
            + "cs.style.opacity='0';"
            + "cs.style.visibility='hidden';"
            + "cs.style.pointerEvents='none';"
            + "ns.style.transition='none';"
            + "ns.classList.remove('unlocked');"
            + "ns.style.opacity='1';"
            + "ns.style.visibility='visible';"
            + "ns.style.transform='none';"
            + "ns.style.pointerEvents='auto';"
            + "try{if(document.activeElement&&document.activeElement.blur)document.activeElement.blur();}catch(e){}"
            + "var ovs=document.querySelectorAll('.full-overlay,.modal-backdrop,#dots-menu,#attach-popover,#reaction-picker,#msg-actions-bar,#eye-shield-popover,#doodle-screen');"
            + "for(var i=0;i<ovs.length;i++){ovs[i].classList.remove('open');}"
            + "if(typeof window.__doriForceLockNow==='function'){"
            + "  window.__doriForceLockNow(nid);"
            + "  if(nid)window.__doriPendingNoteId=null;"
            + "}else if(nid&&typeof window.__openBioNoteFromNotif==='function'){"
            + "  window.__openBioNoteFromNotif(nid);"
            + "  window.__doriPendingNoteId=null;"
            + "}"
            + "return 'locked';"
            + "}catch(e){return 'not_ready';}"
            + "})()";
    }

    private boolean isNotifIntent(Intent intent) {
        if (intent == null || intent.getExtras() == null) return false;
        Bundle extras = intent.getExtras();
        for (String key : NOTIF_EXTRA_KEYS) {
            if (extras.containsKey(key)) {
                return true;
            }
        }
        return false;
    }

    private String extractNoteId(Intent intent) {
        if (intent == null) return "";
        String[] keys = new String[] { "noteId", "note_id", "dori_note_id", "noteID" };
        for (String k : keys) {
            try {
                String v = intent.getStringExtra(k);
                if (v != null && !v.trim().isEmpty()) {
                    return v.trim().replaceAll("[^a-zA-Z0-9_-]", "");
                }
            } catch (Exception ignored) {}
        }
        return "";
    }

    /**
     * Programmatic native Bio Notes cream-paper skeleton cover so even the
     * brief settle moment looks 100% like the Biology Short Notes page loading.
     */
    private View buildStealthBioNotesCover() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#FDF9F1"));
        root.setClickable(true);
        root.setFocusable(true);
        root.setElevation(dp(100));

        // Cozy cream notebook header bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Color.parseColor("#F8F1E4"));
        int topPad = getStatusBarHeightPx() + dp(14);
        header.setPadding(dp(18), topPad, dp(18), dp(14));

        // Rounded sage icon badge
        View iconBox = new View(this);
        GradientDrawable iconBg = new GradientDrawable();
        iconBg.setColor(Color.parseColor("#E6F3EB"));
        iconBg.setStroke(dp(1), Color.parseColor("#554A8364"));
        iconBg.setCornerRadius(dp(13));
        iconBox.setBackground(iconBg);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        iconLp.setMarginEnd(dp(12));
        header.addView(iconBox, iconLp);

        // Title column ("जीव विज्ञान" in safe Unicode escapes)
        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("\u091C\u0940\u0935 \u0935\u093F\u091C\u094D\u091E\u093E\u0928");
        title.setTextColor(Color.parseColor("#3C2F29"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(null, Typeface.BOLD);

        TextView sub = new TextView(this);
        sub.setText("Short Notes");
        sub.setTextColor(Color.parseColor("#988679"));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);

        titleCol.addView(title);
        titleCol.addView(sub);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pill = new TextView(this);
        pill.setText("Revision");
        pill.setTextColor(Color.parseColor("#2F5E45"));
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        pill.setTypeface(null, Typeface.BOLD);
        pill.setPadding(dp(11), dp(5), dp(11), dp(5));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(Color.parseColor("#E6F3EB"));
        pillBg.setStroke(dp(1), Color.parseColor("#554A8364"));
        pillBg.setCornerRadius(dp(999));
        pill.setBackground(pillBg);
        header.addView(pill);

        root.addView(header, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        // Subtle divider
        View divider = new View(this);
        divider.setBackgroundColor(Color.parseColor("#22806A54"));
        root.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        // Soft paper card placeholders
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(18), dp(16), dp(16));

        for (int i = 0; i < 3; i++) {
            body.addView(buildNoteCardSkeleton(), makeCardParams());
        }

        root.addView(body, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ));

        return root;
    }

    private LinearLayout.LayoutParams makeCardParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = dp(14);
        return lp;
    }

    private View buildNoteCardSkeleton() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#FFFDF8"));
        bg.setStroke(dp(1), Color.parseColor("#20806A54"));
        bg.setCornerRadius(dp(20));
        card.setBackground(bg);

        card.addView(makeBar(dp(135), dp(13), "#E6F3EB"));
        card.addView(makeBar(ViewGroup.LayoutParams.MATCH_PARENT, dp(10), "#EFE7DA"));
        card.addView(makeBar(dp(210), dp(10), "#F4ECE0"));
        return card;
    }

    private View makeBar(int width, int height, String hex) {
        View v = new View(this);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(hex));
        gd.setCornerRadius(dp(8));
        v.setBackground(gd);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(width, height);
        lp.bottomMargin = dp(10);
        v.setLayoutParams(lp);
        return v;
    }

    private int getStatusBarHeightPx() {
        try {
            int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) {
                return getResources().getDimensionPixelSize(resId);
            }
        } catch (Exception ignored) {}
        return dp(28);
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            getResources().getDisplayMetrics()
        ));
    }
}