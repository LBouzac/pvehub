package com.lbouzac.pvehub;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;

/** Affiche l'interface web du serveur PVE Hub en plein écran. Seul réglage : l'adresse du serveur. */
public class MainActivity extends Activity {
    private WebView web;
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("pvehub", MODE_PRIVATE);
        getWindow().setStatusBarColor(0xffeef3f9); // theme_color du manifest web
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true); // thème, apps mémorisées (localStorage)
        CookieManager.getInstance().setAcceptCookie(true); // session « pvehub »
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (u.getHost() != null && u.getHost().equals(Uri.parse(server()).getHost())) return false;
                // liens vers les apps, le Store, la doc… : navigateur du téléphone
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (ActivityNotFoundException ignored) {}
                return true;
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) unreachable(e.getDescription().toString());
            }
        });
        setContentView(web);

        if (state != null) web.restoreState(state);
        else if (server().isEmpty()) askServer(null);
        else web.loadUrl(server());
    }

    private String server() { return prefs.getString("url", ""); }

    /** « 192.168.1.10:8080 » → « http://192.168.1.10:8080 ». */
    static String normalize(String in) {
        String u = in.trim().replaceAll("/+$", "");
        if (u.isEmpty()) return u;
        return u.matches("(?i)^https?://.*") ? u : "http://" + u;
    }

    private void askServer(String error) {
        EditText field = new EditText(this);
        field.setHint("http://192.168.1.10:8080");
        field.setText(server());
        field.setSingleLine();
        new AlertDialog.Builder(this)
                .setTitle("Adresse du serveur PVE Hub")
                .setMessage(error == null ? "Ton adresse locale (http://IP:8080) ou Tailscale (https://…)." : error)
                .setView(field)
                .setCancelable(false)
                .setPositiveButton("Se connecter", (d, w) -> {
                    String u = normalize(field.getText().toString());
                    if (u.isEmpty()) { askServer("Indique une adresse."); return; }
                    prefs.edit().putString("url", u).apply();
                    web.clearHistory();
                    web.loadUrl(u);
                })
                .show();
    }

    private void unreachable(String why) {
        new AlertDialog.Builder(this)
                .setTitle("Serveur injoignable")
                .setMessage(server() + "\n\n" + why)
                .setCancelable(false)
                .setPositiveButton("Réessayer", (d, w) -> web.loadUrl(server()))
                .setNegativeButton("Changer d'adresse", (d, w) -> askServer(null))
                .show();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush(); // garder la session si Android tue l'app
    }
}
