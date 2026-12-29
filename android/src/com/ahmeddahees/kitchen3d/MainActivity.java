package com.ahmeddahees.kitchen3d;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.ConsoleMessage;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.HashMap;
import java.util.Map;

public class MainActivity extends Activity {

    private static final String ORIGIN = "https://appassets.local/";
    private static final int BUNDLED_VERSION = 1;

    private WebView web;
    private File updateDir;
    private File versionFile;
    private volatile int activeVersion = BUNDLED_VERSION;
    private final Bridge bridge = new Bridge();
    private ValueCallback<Uri[]> filePathCallback;
    private boolean retriedBundled = false;
    private static final int REQ_FILE = 4101;

    private static final String SHIM =
        "(function(){if(window.__appShell)return;window.__appShell=1;" +
        "var blobs={};var co=URL.createObjectURL;" +
        "URL.createObjectURL=function(b){var u=co.call(URL,b);blobs[u]=b;return u;};" +
        "function save(name,dataUrl,type){var i=dataUrl.indexOf(',');" +
        "try{AndroidApp.saveFile(name,dataUrl.slice(i+1),type||'');}catch(e){}}" +
        "document.addEventListener('click',function(e){var t=e.target;" +
        "var a=t&&t.closest?t.closest('a[download]'):null;if(!a)return;" +
        "var href=a.getAttribute('href')||'';var name=a.getAttribute('download')||'file';" +
        "if(href.indexOf('blob:')===0){e.preventDefault();e.stopPropagation();" +
        "fetch(href).then(function(r){return r.blob();}).then(function(b){var fr=new FileReader();" +
        "fr.onload=function(){save(name,String(fr.result),b.type||'');};fr.readAsDataURL(b);}).catch(function(){});}" +
        "else if(href.indexOf('data:')===0){e.preventDefault();e.stopPropagation();save(name,href,'');}" +
        "},true);" +
        "window.print=function(){try{AndroidApp.printPage();}catch(e){}};" +
        "})();";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        updateDir = new File(getFilesDir(), "update");
        updateDir.mkdirs();
        versionFile = new File(updateDir, "version.txt");
        activeVersion = Math.max(BUNDLED_VERSION, readStoredVersion());
        if (activeVersion > BUNDLED_VERSION) {
            File f = new File(updateDir, "index.html");
            if (!f.exists() || f.length() < 1024) {
                dropUpdate();
            }
        }

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        web.addJavascriptInterface(bridge, "AndroidApp");
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                return true;
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb,
                                             FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = cb;
                try {
                    Intent i = params.createIntent();
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(i, REQ_FILE);
                    return true;
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
            }
        });
        web.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String ua, String cd, String mime, long len) {
                if (url.startsWith("data:")) {
                    int i = url.indexOf(',');
                    if (i > 0) {
                        try {
                            bridge.saveFile("export", url.substring(i + 1), mime);
                        } catch (Exception e) {
                        }
                    }
                    return;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception e) {
                }
            }
        });

        setContentView(web);
        web.loadUrl(ORIGIN + "index.html");
        new Thread(new Runnable() {
            public void run() {
                checkUpdate();
            }
        }).start();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_FILE) {
            if (filePathCallback != null) {
                Uri[] out = null;
                if (res == RESULT_OK && data != null && data.getData() != null) {
                    out = new Uri[]{data.getData()};
                }
                filePathCallback.onReceiveValue(out);
                filePathCallback = null;
            }
            return;
        }
        super.onActivityResult(req, res, data);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
        }
        super.onDestroy();
    }

    // ---------- OTA ----------

    private int readStoredVersion() {
        try {
            if (!versionFile.exists()) return 0;
            byte[] buf = new byte[32];
            FileInputStream in = new FileInputStream(versionFile);
            int n = in.read(buf);
            in.close();
            if (n <= 0) return 0;
            return Integer.parseInt(new String(buf, 0, n, "UTF-8").trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private void checkUpdate() {
        try {
            byte[] mf = httpGet(getString(R.string.feed_url), 256 * 1024);
            if (mf == null) return;
            JSONObject m = new JSONObject(new String(mf, "UTF-8"));
            int v = m.getInt("version");
            if (v <= activeVersion) return;
            String pageUrl = m.getString("page");
            String sha = m.getString("sha256").toLowerCase();
            String sig = m.getString("sig");
            byte[] page = httpGet(pageUrl, 8 * 1024 * 1024);
            if (page == null || page.length < 1024) return;
            if (!sha256hex(page).equals(sha)) return;
            if (!verifySig(sig, v + ":" + sha)) return;

            File tmp = new File(updateDir, "index.html.tmp");
            FileOutputStream o = new FileOutputStream(tmp);
            o.write(page);
            o.getFD().sync();
            o.close();
            File dst = new File(updateDir, "index.html");
            if (dst.exists()) dst.delete();
            if (!tmp.renameTo(dst)) return;
            FileOutputStream vf = new FileOutputStream(versionFile);
            vf.write(String.valueOf(v).getBytes("UTF-8"));
            vf.close();
            final int nv = v;
            runOnUiThread(new Runnable() {
                public void run() {
                    toast("تم تنزيل تحديث " + nv + ". هيتفعّل لما تقفل التطبيق وتفتحه تاني.");
                }
            });
        } catch (Exception e) {
            // offline or feed missing: keep running the bundled page
        }
    }

    private boolean verifySig(String sigB64, String msg) {
        try {
            byte[] key = Base64.decode(getString(R.string.update_pubkey), Base64.DEFAULT);
            PublicKey pk = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(key));
            Signature sg = Signature.getInstance("SHA256withRSA");
            sg.initVerify(pk);
            sg.update(msg.getBytes("UTF-8"));
            return sg.verify(Base64.decode(sigB64, Base64.DEFAULT));
        } catch (Exception e) {
            return false;
        }
    }

    private static String sha256hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte x : d) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private byte[] httpGet(String url, int max) throws IOException {
        String u = url;
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "Kitchen3D-App/" + activeVersion);
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) return null;
                u = loc.startsWith("http") ? loc : new URL(new URL(u), loc).toString();
                continue;
            }
            if (code != 200) {
                c.disconnect();
                return null;
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                total += n;
                if (total > max) break;
            }
            in.close();
            c.disconnect();
            return bo.toByteArray();
        }
        return null;
    }

    private void dropUpdate() {
        try {
            new File(updateDir, "index.html").delete();
        } catch (Exception e) {
        }
        try {
            versionFile.delete();
        } catch (Exception e) {
        }
        activeVersion = BUNDLED_VERSION;
    }

    // ---------- page serving ----------

    private class Client extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            Uri u = req.getUrl();
            if (u == null || !"https".equals(u.getScheme()) || !"appassets.local".equals(u.getHost())) {
                return null;
            }
            String path = u.getPath();
            if (path == null || path.equals("/")) path = "/index.html";
            String name = path.substring(1);

            try {
                if (name.equals("index.html")) {
                    File f = new File(updateDir, "index.html");
                    if (activeVersion > BUNDLED_VERSION && f.exists() && f.length() >= 1024) {
                        try {
                            return resp(new FileInputStream(f), "text/html");
                        } catch (IOException e) {
                            dropUpdate();
                        }
                    }
                    return resp(getAssets().open("index.html"), "text/html");
                }
                if (name.equals("manifest.webmanifest")) {
                    return resp(getAssets().open("manifest.webmanifest"), "application/manifest+json");
                }
                if (name.equals("icon.svg")) {
                    return resp(getAssets().open("icon.svg"), "image/svg+xml");
                }
            } catch (IOException e) {
                // fall through to 404
            }
            Map<String, String> h = new HashMap<String, String>();
            h.put("Cache-Control", "no-store");
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", h,
                    new ByteArrayInputStream(new byte[0]));
        }

        private WebResourceResponse resp(InputStream in, String mime) {
            Map<String, String> h = new HashMap<String, String>();
            h.put("Cache-Control", "no-store");
            WebResourceResponse r = new WebResourceResponse(mime, "utf-8", 200, "OK", h, in);
            return r;
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
            if (req != null && req.isForMainFrame() && !retriedBundled) {
                Uri u = req.getUrl();
                if (u != null && "appassets.local".equals(u.getHost())) {
                    retriedBundled = true;
                    dropUpdate();
                    view.loadUrl(ORIGIN + "index.html");
                }
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            view.evaluateJavascript(SHIM, null);
        }
    }

    // ---------- bridge ----------

    private class Bridge {
        @JavascriptInterface
        public void saveFile(String name, String b64, String mime) {
            try {
                byte[] data = Base64.decode(b64, Base64.DEFAULT);
                String safe = (name == null || name.length() == 0) ? "file" : name.replaceAll("[\\\\/:*?\"<>|]", "_");
                String type = (mime == null || mime.length() == 0) ? "application/octet-stream" : mime;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.MediaColumns.DISPLAY_NAME, safe);
                    cv.put(MediaStore.MediaColumns.MIME_TYPE, type);
                    cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (uri != null) {
                        OutputStream os = getContentResolver().openOutputStream(uri);
                        os.write(data);
                        os.close();
                        toast("تم حفظ الملف في التنزيلات: " + safe);
                        return;
                    }
                }
                File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) dir = getFilesDir();
                File f = new File(dir, safe);
                FileOutputStream fo = new FileOutputStream(f);
                fo.write(data);
                fo.close();
                toast("تم حفظ الملف: " + f.getAbsolutePath());
            } catch (Exception e) {
                toast("تعذر حفظ الملف");
            }
        }

        @JavascriptInterface
        public void printPage() {
            runOnUiThread(new Runnable() {
                public void run() {
                    try {
                        PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
                        String job = "Kitchen3D";
                        PrintDocumentAdapter ad = web.createPrintDocumentAdapter(job);
                        pm.print(job, ad, new PrintAttributes.Builder().build());
                    } catch (Exception e) {
                        toast("تعذر فتح الطباعة");
                    }
                }
            });
        }

        @JavascriptInterface
        public int pageVersion() {
            return activeVersion;
        }
    }

    private void toast(final String msg) {
        runOnUiThread(new Runnable() {
            public void run() {
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        });
    }
}
