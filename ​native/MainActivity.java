package com.bionotes.shortnotes;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.WindowManager;
import android.webkit.WebSettings;
import androidx.activity.OnBackPressedCallback;
import com.getcapacitor.BridgeActivity;
import java.lang.ref.WeakReference;

public class MainActivity extends BridgeActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(DoriNativePlugin.class);
        super.onCreate(savedInstanceState);

        DoriNativePlugin.bridgeRef = new WeakReference<>(getBridge());

        SharedPreferences prefs = getSharedPreferences("dori_prefs", MODE_PRIVATE);
        if (prefs.getBoolean("flag_secure", true)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }

        if (getBridge() != null && getBridge().getWebView() != null) {
            WebSettings ws = getBridge().getWebView().getSettings();
            ws.setMediaPlaybackRequiresUserGesture(false);
            ws.setDomStorageEnabled(true);
            ws.setJavaScriptEnabled(true);
        }

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (getBridge() != null && getBridge().getWebView() != null) {
                    getBridge().getWebView().evaluateJavascript(
                        "(function(){return (typeof window.__doriHandleBack==='function')?!!window.__doriHandleBack():false;})()",
                        value -> {
                            if (!"true".equals(value)) {
                                moveTaskToBack(true);
                            }
                        }
                    );
                } else {
                    moveTaskToBack(true);
                }
            }
        });
    }
}
