package com.ivanbarajastech.video.ui.theme;

import android.view.GestureDetector;
import androidx.core.view.GestureDetectorCompat;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.util.Log;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;

import com.android.volley.AuthFailureError;
import com.android.volley.DefaultRetryPolicy;
import com.android.volley.Request;
import com.android.volley.RequestQueue;
import com.android.volley.toolbox.JsonObjectRequest;
import com.android.volley.toolbox.StringRequest;
import com.android.volley.toolbox.Volley;
import com.ivanbarajastech.video.R;

import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.HashMap;
import java.util.Map;

/**
 * - Reproduce .mp4 desde almacenamiento local (descargados previamente).
 * - Descubre servidor en LAN; permite IP manual (persistidas).
 * - Control: get_pantalla.php (GET, puerto 80), update_acceso.php (POST JSON/FORM, puerto 80).
 * - Audio: SOLO suena si v == numeroPantalla; en v==9 (TODOS) hace offset+fade y auto-salida.
 * - Modo OFFLINE SOLO para descargas: la API SIEMPRE se sigue llamando.
 */
public class VideoActivity extends AppCompatActivity {

    private static final String TAG = "VideoActivity";

    // ===== Volumen (ExoPlayer) =====
    private boolean audible = false;
    private Runnable playerFade = null;
    private static final float MIN_VOL = 0.00f;
    private static final float ACTIVE_VOL = 1.0f;
    private static final int FADE_IN_MS = 1000;
    private static final int FADE_OUT_MS = 400;

    // ---- Reproductor ----
    private ExoPlayer player;
    private PlayerView playerView;
    private boolean immersiveApplied = false;

    // ---- Subred / server ----
    private static final String SUBRED = "192.168.0.";
    private static final int PUERTO_VIDEOS = 8080; // servidor de VIDEOS (HTTP)
    // APIs de control SIN puerto explícito (80 por defecto)
    private static final String CONTROL_PATH = "";     // "" | "/control" | "control/"

    // Carpeta en el server de videos
    private static final String PATH_VIDEOS = "/9/";

    // Persistencia (archivos)
    private File ipVideosFile;
    private File ipControlFile;
    private File ipLegacyFile;          // compat con "ip_manual.txt"
    private File promptShownFlag;
    private Toast progressToast;

    // Flag de "caché completa": congela descargas, PERO no toca la API
    private static final String CACHE_FLAG_NAME = "cache_complete.flag";
    private File cacheCompleteFlag;
    private volatile boolean downloadsFrozen = false; // <<<<<< reemplaza a serverDisabled

    // IPs y base URL (videos)
    private String ipVideos = SUBRED + "101";
    private String ipControl = ipVideos; // por defecto igual a videos, se puede cambiar
    private String baseUrlVideos = "";

    // ---- Timers / polling ----
    private final Handler handler = new Handler(Looper.getMainLooper());

    // ---- Pantallas / sonido ----
    private final Random random = new Random();
    private int numPantalla;
    private final int numeroPantalla = 9;

    // ---- Estado de ciclo de vida ----
    private volatile boolean destroyed = false;
    private volatile boolean started = false;
    private boolean playbackBootstrapped = false;

    // ---- Polling y modo "todos" ----
    private static final int POLL_MS = 1_000;           // get_pantalla cada 1 s
    private static final int TOTAL_SCREENS = 9;
    private static final int RAMP_TOTAL_MS = 120_000;   // 2 min de rampa
    private static final int HOLD_ALL_MS  = 120_000;    // 2 min todos juntos
    private static final int FADE_DURATION_MS = 10_000; // 10 s fade
    private static final int FADE_STEP_MS = 500;

    private boolean allModeArmed = false;
    private RequestQueue netQueue;
    private boolean allModeRunning = false;
    private Runnable allModeStartRunnable = null;
    private Runnable allModeAutoExitRunnable = null;
    private static final int NINE_IMMUNITY_MS = 10_000;
    private long ignoreNineUntilMs = 0L;

    private int lastServerPantalla = -1;

    // Cambiador local (30 s)
    private boolean screenChangerPaused = false;
    private boolean screenChangerRunning = false;

    // Control remoto (long-press)
    private static final int LONG_PRESS_MS = 500;
    private boolean centerDown = false;
    private long centerDownAt = 0L;

    // ===== Descarga local =====
    private File videosDir;
    private final List<File> videosLocales = new ArrayList<>();
    private int idxLocal = 0;
    private volatile boolean descargasEnCurso = false;

    private GestureDetectorCompat gestureDetector;

    // ===== Helpers URL =====
    private static String normalizePath(String path, boolean needLeading, boolean needTrailing) {
        if (path == null) path = "";
        path = path.trim();
        if (path.equals("/")) return "/";

        while (path.startsWith("//")) path = path.substring(1);
        while (path.endsWith("//")) path = path.substring(0, path.length() - 1);

        if (path.startsWith("/")) path = path.substring(1);
        if (path.endsWith("/"))   path = path.substring(0, path.length() - 1);

        if (path.isEmpty()) return "";

        String out = path;
        if (needLeading)  out = "/" + out;
        if (needTrailing) out = out + "/";
        return out;
    }

    private String buildVideoBase(String hostIp) {
        String pv = normalizePath(PATH_VIDEOS, true, true); // "/1/"
        return "http://" + hostIp + ":" + PUERTO_VIDEOS + pv;
    }

    // Control SIN puerto (80)
    private String controlUrl(String endpoint) {
        String cp = normalizePath(CONTROL_PATH, true, false); // "/control" o ""
        String sep = cp.isEmpty() ? "/" : (cp + "/");
        return "http://" + ipControl + sep + endpoint;
    }

    // ---- Cambiador cada 30 s ----
    private final Runnable cambiarPantalla = new Runnable() {
        @Override public void run() {
            if (destroyed || screenChangerPaused) { screenChangerRunning = false; return; }
            screenChangerRunning = true;

            numPantalla = random.nextInt(TOTAL_SCREENS) + 1; // 1..9
            //if (numPantalla == 9) numPantalla = 1;
            Log.d(TAG, "Nuevo valor pantalla (local/random): " + numPantalla);

            // La API SIEMPRE se llama (sin condicionar por downloadsFrozen)
            actualizarValor(VideoActivity.this, "pantalla", String.valueOf(numPantalla));

            long delay = (numeroPantalla == 9) ? 300_000L : 30_000L;
            handler.postDelayed(this, delay);
        }
    };

    private void pauseScreenChanger() {
        if (!screenChangerPaused) {
            Log.i(TAG, "Pausando cambiador local (v == 9)");
            screenChangerPaused = true;
            handler.removeCallbacks(cambiarPantalla);
            screenChangerRunning = false;
        }
    }

    private void resumeScreenChanger() {
        if (screenChangerPaused) {
            Log.i(TAG, "Reanudando cambiador local (v != 9)");
            screenChangerPaused = false;
            if (!screenChangerRunning && !destroyed) {
                screenChangerRunning = true;
                handler.postDelayed(cambiarPantalla, 30_000L);
            }
        }
    }

    // Polling de API SIEMPRE activo (no depende de downloadsFrozen)
    private final Runnable verificarRunnable = new Runnable() {
        @Override public void run() {
            if (destroyed) return;
            verificarPantallaYControlarSonido(getApplicationContext());
            handler.postDelayed(this, POLL_MS);
        }
    };

    // ============ Ciclo de vida ============
    @OptIn(markerClass = UnstableApi.class)
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_video2);
        Thread.setDefaultUncaughtExceptionHandler(new CrashHandler(this));

        ipVideosFile = new File(getFilesDir(), "ip_videos.txt");
        ipControlFile = new File(getFilesDir(), "ip_control.txt");
        ipLegacyFile = new File(getFilesDir(), "ip_manual.txt"); // compat
        promptShownFlag = new File(getFilesDir(), "ip_prompt_shown.flag");
        cacheCompleteFlag = new File(getFilesDir(), CACHE_FLAG_NAME);

        netQueue = Volley.newRequestQueue(getApplicationContext());

        if (cacheCompleteFlag.exists()) {
            downloadsFrozen = true; // SOLO congela descargas de videos
            Log.i(TAG, "Modo offline de DESCARGAS: caché completa detectada. La API sigue activa.");
        }

        // Cargar IPs persistidas
        String vSaved = leerIpGuardada(ipVideosFile);
        String cSaved = leerIpGuardada(ipControlFile);
        String legacy = leerIpGuardada(ipLegacyFile);

        if (vSaved != null && !vSaved.trim().isEmpty()) ipVideos = vSaved.trim();
        else if (legacy != null && !legacy.trim().isEmpty()) ipVideos = legacy.trim();

        if (cSaved != null && !cSaved.trim().isEmpty()) ipControl = cSaved.trim();
        else if (vSaved != null && !vSaved.trim().isEmpty()) ipControl = vSaved.trim();
        else if (legacy != null && !legacy.trim().isEmpty()) ipControl = legacy.trim();

        enableImmersiveModeOnce();
        baseUrlVideos = buildVideoBase(ipVideos);
        Log.i(TAG, "Base videos inicial: " + baseUrlVideos + "  (CONTROL en " + ipControl + ")");

        playerView = findViewById(R.id.playerView);
        gestureDetector = new GestureDetectorCompat(
                this,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onDown(MotionEvent e) { return true; }
                    @Override public void onLongPress(MotionEvent e) {
                        if (playerView != null) playerView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        showRolePickerDialog();
                    }
                }
        );
        playerView.setUseController(false);
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER);
        playerView.setKeepScreenOn(true);
        playerView.setOnTouchListener((v, event) -> { gestureDetector.onTouchEvent(event); return true; });
        playerView.setKeepContentOnPlayerReset(true);
        playerView.setShutterBackgroundColor(Color.BLACK);
        playerView.setBackgroundColor(Color.BLACK);

        enableImmersiveMode();

        if (downloadsFrozen) {
            // Arranque directo sin intentar descargar más
            startHandlersAndPlaybackOnce();   // incluye polling de API
            bootstrapLocalPlaybackIfAvailable();
        } else {
            ensureBaseUrlThenStart();
            if (!yaSeMostroDialogoIp()) {
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    if (!isFinishing() && (player == null || !player.isPlaying())) {
                        showManualIpDialogUnaVezParaVideos();
                    }
                }, 5000);
            }
        }
    }

    private void ensureBaseUrlThenStart() {
        new Thread(() -> {
            if (destroyed) {
                runOnUiThread(() -> {
                    startHandlersAndPlaybackOnce();
                    bootstrapLocalPlaybackIfAvailable();
                });
                return;
            }

            if (downloadsFrozen) {
                // No intentamos contactar servidor de VIDEOS
                runOnUiThread(() -> {
                    startHandlersAndPlaybackOnce(); // API activa
                    bootstrapLocalPlaybackIfAvailable();
                });
                return;
            }

            if (checkUrlReachable(baseUrlVideos, 2000)) {
                Log.i(TAG, "Servidor de VIDEOS disponible en IP actual: " + ipVideos);
                runOnUiThread(() -> { startHandlersAndPlaybackOnce(); iniciarDescargaDeCarpetaYLuegoReproducir(baseUrlVideos); });
                return;
            }

            String defIp = SUBRED + "101";
            String basePorDefecto = buildVideoBase(defIp);
            if (!baseUrlVideos.equals(basePorDefecto) && checkUrlReachable(basePorDefecto, 2000)) {
                ipVideos = defIp; baseUrlVideos = basePorDefecto;
                guardarIp(ipVideosFile, ipVideos);
                Log.i(TAG, "Servidor de VIDEOS en IP por defecto: " + ipVideos);
                // Si control no estaba definido, herédalo
                if (ipControl == null || ipControl.isEmpty()) {
                    ipControl = ipVideos;
                    guardarIp(ipControlFile, ipControl);
                }
                runOnUiThread(() -> { startHandlersAndPlaybackOnce(); iniciarDescargaDeCarpetaYLuegoReproducir(baseUrlVideos); });
                return;
            }

            String foundIp = scanForServer(1, 100, 1200);
            if (foundIp != null) {
                ipVideos = foundIp; baseUrlVideos = buildVideoBase(ipVideos);
                guardarIp(ipVideosFile, ipVideos);
                // si no hay control guardado, hereda
                if (leerIpGuardada(ipControlFile) == null) {
                    ipControl = ipVideos;
                    guardarIp(ipControlFile, ipControl);
                }
                Log.i(TAG, "Servidor de VIDEOS detectado automáticamente: " + ipVideos);
                runOnUiThread(() -> { startHandlersAndPlaybackOnce(); iniciarDescargaDeCarpetaYLuegoReproducir(baseUrlVideos); });
                return;
            }

            runOnUiThread(() -> {
                if (!yaSeMostroDialogoIp()) { showManualIpDialogUnaVezParaVideos(); }
                else { intentarReproLocalSiHay(); }
            });
        }).start();
    }

    private void startHandlersAndPlaybackOnce() {
        if (started || destroyed) return;
        started = true;
        handler.post(cambiarPantalla);
        // El polling de API SIEMPRE corre
        long jitter = 500L + random.nextInt(2500);
        handler.postDelayed(verificarRunnable, jitter);
    }

    private void enableImmersiveMode() { enableImmersiveModeOnce(); }

    private boolean yaSeMostroDialogoIp() { return promptShownFlag.exists(); }

    private void marcarDialogoMostradoUnaVez() {
        try {
            if (!promptShownFlag.exists()) {
                try (FileOutputStream fos = new FileOutputStream(promptShownFlag)) { fos.write("shown".getBytes()); }
            }
        } catch (Exception e) { Log.e(TAG, "No se pudo marcar prompt mostrado", e); }
    }

    private void guardarIp(File file, String ip) {
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(ip.getBytes()); fos.flush();
            Log.i(TAG, "IP guardada en " + file.getName() + ": " + ip);
        } catch (Exception e) { Log.e(TAG, "Error guardando IP en " + file.getName(), e); }
    }

    private String leerIpGuardada(File file) {
        try {
            if (file == null || !file.exists()) return null;
            try (BufferedReader br = new BufferedReader(new FileReader(file))) {
                String line = br.readLine();
                return (line == null) ? null : line.trim();
            }
        } catch (Exception e) { Log.e(TAG, "Error leyendo " + file.getName(), e); return null; }
    }

    // ===== Networking helpers =====
    private boolean checkUrlReachable(String url, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(url);
            conn = (HttpURLConnection) u.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            return (code >= 200 && code < 400);
        } catch (Exception e) { return false; }
        finally { if (conn != null) conn.disconnect(); }
    }

    @SuppressLint("MissingPermission")
    private void connectToWifiIfNotConnected() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkInfo an = cm.getActiveNetworkInfo();
        if (an != null && an.isConnected() && an.getType() == ConnectivityManager.TYPE_WIFI) { Log.i(TAG, "Wi-Fi OK"); return; }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiNetworkSpecifier specifier = new WifiNetworkSpecifier.Builder().setSsid("Ned").setWpa2Passphrase("flanders").build();
            NetworkRequest request = new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).setNetworkSpecifier(specifier).build();
            ConnectivityManager connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            connectivityManager.requestNetwork(request, new android.net.ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) { connectivityManager.bindProcessToNetwork(network); Log.i(TAG, "Conectado a red Ned"); }
            });
        } else {
            WifiManager wifiManager = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (!wifiManager.isWifiEnabled()) wifiManager.setWifiEnabled(true);
            WifiConfiguration wifiConfig = new WifiConfiguration();
            wifiConfig.SSID = String.format("\"%s\"", "Ned");
            wifiConfig.preSharedKey = String.format("\"%s\"", "Flanders");
            int netId = wifiManager.addNetwork(wifiConfig);
            wifiManager.disconnect();
            wifiManager.enableNetwork(netId, true);
            wifiManager.reconnect();
            Log.i(TAG, "Intentando conectar a red Ned");
        }
    }

    private String scanForServer(int start, int end, int timeoutMsPerHost) {
        for (int i = start; i <= end && !destroyed; i++) {
            String host = SUBRED + i;
            String testUrl = buildVideoBase(host);
            if (checkUrlReachable(testUrl, timeoutMsPerHost)) return host;
        }
        return null;
    }

    // ===== Menú para elegir qué IP cambiar =====
    private void showRolePickerDialog() {
        String[] items = new String[] { "Cambiar IP VIDEOS (8080)", "Cambiar IP CONTROL (80)" };
        new AlertDialog.Builder(this)
                .setTitle("Configurar IP")
                .setItems(items, (d, which) -> {
                    if (which == 0) showManualIpDialogForVideos();
                    else showManualIpDialogForControl();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    // ---- Dialogos separados ----
    private void showManualIpDialogForVideos() {
        final EditText editText = buildIpEditText();
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Cambiar IP del servidor de VIDEOS (8080)")
                .setMessage("Ingresa los últimos dígitos (1-254) de " + SUBRED + "X")
                .setView(wrap(editText))
                .setPositiveButton("Probar", null)
                .setNegativeButton("Cancelar", (d, w) -> d.dismiss())
                .create();

        dialog.setOnShowListener(dlg -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Integer n = parseSuffix(editText);
            if (n == null) return;
            String host = SUBRED + n;
            String url  = buildVideoBase(host);

            new Thread(() -> {
                boolean ok = checkUrlReachable(url, 2000);
                runOnUiThread(() -> {
                    if (ok || downloadsFrozen) {
                        ipVideos = host; baseUrlVideos = url;
                        guardarIp(ipVideosFile, ipVideos);
                        Toast.makeText(this, "VIDEOS/IP: " + ipVideos + (downloadsFrozen ? " (descargas congeladas)" : ""), Toast.LENGTH_SHORT).show();
                        dialog.dismiss();
                        if (!downloadsFrozen) iniciarDescargaDeCarpetaYLuegoReproducir(baseUrlVideos);
                        // si control no configurado, hereda
                        if (leerIpGuardada(ipControlFile) == null) {
                            ipControl = ipVideos;
                            guardarIp(ipControlFile, ipControl);
                        }
                    } else {
                        Toast.makeText(this, "Servidor de videos no respondió: " + host, Toast.LENGTH_LONG).show();
                    }
                });
            }).start();
        }));
        dialog.show();
    }

    private void showManualIpDialogForControl() {
        final EditText editText = buildIpEditText();
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Cambiar IP del servidor de CONTROL (80)")
                .setMessage("Ingresa los últimos dígitos (1-254) de " + SUBRED + "X\nEj.: 9 → http://" + SUBRED + "9/get_pantalla.php")
                .setView(wrap(editText))
                .setPositiveButton("Guardar", null)
                .setNegativeButton("Cancelar", (d, w) -> d.dismiss())
                .create();

        dialog.setOnShowListener(dlg -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Integer n = parseSuffix(editText);
            if (n == null) return;
            String host = SUBRED + n;
            ipControl = host;
            guardarIp(ipControlFile, ipControl);
            Toast.makeText(this, "CONTROL/IP: " + ipControl, Toast.LENGTH_SHORT).show();
            dialog.dismiss();
        }));
        dialog.show();
    }

    private EditText buildIpEditText() {
        final EditText editText = new EditText(this);
        editText.setInputType(InputType.TYPE_CLASS_PHONE);
        editText.setHint(SUBRED + "XXX  (solo los últimos 1-3 dígitos)");
        editText.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});
        return editText;
    }

    private FrameLayout wrap(EditText editText) {
        FrameLayout container = new FrameLayout(this);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int margin = (int) (16 * getResources().getDisplayMetrics().density);
        params.leftMargin = margin; params.rightMargin = margin;
        editText.setLayoutParams(params);
        container.addView(editText);
        return container;
    }

    private Integer parseSuffix(EditText editText) {
        String sufijo = editText.getText().toString().trim();
        int n;
        try { n = Integer.parseInt(sufijo); }
        catch (Exception e) { editText.setError("Solo 1-254"); return null; }
        if (n < 1 || n > 254) { editText.setError("Rango 1-254"); return null; }
        return n;
    }

    private void showManualIpDialogUnaVezParaVideos() {
        marcarDialogoMostradoUnaVez();
        if (destroyed) return;

        final EditText editText = buildIpEditText();

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Ingresar IP manual de VIDEOS (solo una vez)")
                .setMessage("No se encontró el servidor de VIDEOS.\nIngresa los últimos dígitos (1-254). Ej: '50' para " + SUBRED + "50")
                .setView(wrap(editText))
                .setCancelable(false)
                .setPositiveButton("Probar", null)
                .setNegativeButton("Omitir", (d, w) -> {
                    Toast.makeText(this, "Continuando sin IP manual. Reproduciré local y API seguirá activa.", Toast.LENGTH_LONG).show();
                    intentarReproLocalSiHay();
                })
                .create();

        dialog.setOnShowListener(dlg -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Integer n = parseSuffix(editText);
            if (n == null) return;

            String host = SUBRED + n;
            String url  = buildVideoBase(host);

            new Thread(() -> {
                boolean ok = checkUrlReachable(url, 2000);
                runOnUiThread(() -> {
                    ipVideos = host; baseUrlVideos = url;
                    guardarIp(ipVideosFile, ipVideos);
                    // si el control no está configurado, herédalo
                    if (leerIpGuardada(ipControlFile) == null) {
                        ipControl = ipVideos;
                        guardarIp(ipControlFile, ipControl);
                    }
                    Toast.makeText(this, "VIDEOS IP: " + ipVideos + (downloadsFrozen ? " (descargas congeladas)" : ""), Toast.LENGTH_SHORT).show();
                    dialog.dismiss();
                    startHandlersAndPlaybackOnce();
                    if (!downloadsFrozen && ok) {
                        iniciarDescargaDeCarpetaYLuegoReproducir(baseUrlVideos);
                    } else {
                        intentarReproLocalSiHay();
                    }
                });
            }).start();
        }));

        dialog.show();
    }

    // ======== AUDIO: reglas exactas ========
    private void verificarPantallaYControlarSonido(Context context) {
        final String url = controlUrl("get_pantalla.php"); // SIN puerto explícito
        Log.d("PantallaCheck", "GET: " + url);

        StringRequest request = new StringRequest(
                Request.Method.GET,
                url,
                response -> {
                    Log.d("PantallaCheck", "Respuesta: " + response);
                    try {
                        JSONObject json = new JSONObject(response);
                        String valor = json.optString("valor", null);

                        if (valor == null || valor.equals("null") || valor.isEmpty()) {
                            lastServerPantalla = -1;
                            cancelAllMode();
                            cancelAllModeAutoExit();
                            resumeScreenChanger();
                            //silenciarSonido(context);
                            activarSonido(context);
                            return;
                        }

                        int v = Integer.parseInt(valor.trim());
                        lastServerPantalla = v;

                        boolean nineImmune = (System.currentTimeMillis() < ignoreNineUntilMs);

                        if (v == 9 && !nineImmune) {
                            // MODO TODOS
                            pauseScreenChanger();
                            if (!allModeArmed && !allModeRunning) {
                                armAllMode(context);
                            }
                            if (allModeAutoExitRunnable == null) {
                                allModeAutoExitRunnable = () -> {
                                    if (destroyed) return;
                                    Log.i(TAG, "Auto-salida de modo TODOS tras rampa+sostén");
                                    ignoreNineUntilMs = System.currentTimeMillis() + NINE_IMMUNITY_MS;
                                    cancelAllMode();
                                    setAudible(false);
                                    resumeScreenChanger();
                                    if (numeroPantalla == 1) {
                                        int next = random.nextInt(TOTAL_SCREENS) + 1;
                                        if (next == 9) next = 1;
                                        actualizarValor(VideoActivity.this, "pantalla", String.valueOf(next));
                                    }
                                    allModeAutoExitRunnable = null;
                                };
                                handler.postDelayed(allModeAutoExitRunnable, RAMP_TOTAL_MS + HOLD_ALL_MS);
                            }
                            return;
                        }

                        // v != 9 o 9 pero con inmunidad
                        if (allModeArmed || allModeRunning) cancelAllMode();
                        cancelAllModeAutoExit();
                        resumeScreenChanger();

                        if (v == numeroPantalla) {
                            activarSonido(context);
                        } else {
                            silenciarSonido(context);
                        }

                    } catch (Exception e) {
                        Log.e("PantallaCheck", "Error JSON: " + e.getMessage(), e);
                        //silenciarSonido(context);
                        activarSonido(context);

                    }
                },
                error -> {
                    Log.e("PantallaCheck", "HTTP error: " + error);
                    //silenciarSonido(context);
                    activarSonido(context);
                });
        request.setShouldCache(false);
        request.setRetryPolicy(new DefaultRetryPolicy(1000, 0, 1f));
        netQueue.add(request);
    }

    // Programa el encendido progresivo (según numeroPantalla) y fade-in local para TODOS
    private void armAllMode(Context context) {
        allModeArmed = true;
        allModeRunning = false;

        int order = Math.max(1, Math.min(numeroPantalla, TOTAL_SCREENS));

        long stepBetweenStarts = 0L;
        if (TOTAL_SCREENS > 1) {
            stepBetweenStarts = Math.max(0L,
                    Math.round((RAMP_TOTAL_MS - FADE_DURATION_MS) / (double)(TOTAL_SCREENS - 1)));
        }
        long offsetMs = (order - 1L) * stepBetweenStarts;

        Log.i(TAG, "Armando modo TODOS. pantalla=" + numeroPantalla +
                " offset=" + offsetMs + "ms  (step=" + stepBetweenStarts + "ms)");

        if (player != null) {
            cancelPlayerFade();
            player.setVolume(MIN_VOL);
            audible = false;
        }

        allModeStartRunnable = new Runnable() {
            @Override public void run() {
                if (destroyed) return;
                allModeRunning = true;
                Log.i(TAG, "Inicio FADE TODOS en pantalla " + numeroPantalla);
                startPlayerFade(player.getVolume(), ACTIVE_VOL, FADE_DURATION_MS, FADE_STEP_MS);
                audible = true;
            }
        };
        handler.postDelayed(allModeStartRunnable, offsetMs);
    }

    private void cancelAllMode() {
        if (allModeStartRunnable != null) {
            handler.removeCallbacks(allModeStartRunnable);
            allModeStartRunnable = null;
        }
        allModeArmed = false;
        allModeRunning = false;
    }

    private void cancelAllModeAutoExit() {
        if (allModeAutoExitRunnable != null) {
            handler.removeCallbacks(allModeAutoExitRunnable);
            allModeAutoExitRunnable = null;
        }
    }

    // ===== Callbacks de audio =====
    private void activarSonido(Context context) { setAudible(true); }
    private void silenciarSonido(Context context) { setAudible(false); }

    // =================== Reproducción ===================
    private void playVideo(String videoUrl) {
        if (player == null) return;
        MediaItem mediaItem = MediaItem.fromUri(Uri.parse(videoUrl));
        player.setMediaItem(mediaItem, /* resetPosition= */ true);
        player.prepare();
        player.play();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        if (player != null) { player.release(); player = null; }
        destroyed = true;
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (player == null) {
            player = new ExoPlayer.Builder(this).build();
            playerView.setPlayer(player);
            player.setRepeatMode(Player.REPEAT_MODE_OFF);

            // Arrancar siempre en silencio
            player.setVolume(MIN_VOL);
            audible = false;

            ensureSystemVolumeNotZero();

            player.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_ENDED) {
                        reproducirSiguienteLocal();
                    }
                }
                @Override public void onPlayerError(PlaybackException error) {
                    Log.e(TAG, "Error de reproducción: " + error.getMessage());
                    if (!isFinishing()) {
                        handler.postDelayed(VideoActivity.this::reproducirSiguienteLocal, 2000);
                    }
                }
            });
        }

        // Arranque inmediato si ya hay videos locales
        bootstrapLocalPlaybackIfAvailable();
    }

    private void ensureSystemVolumeNotZero() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null && am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
                int half = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2);
                am.setStreamVolume(AudioManager.STREAM_MUSIC, half, 0);
            }
        } catch (Exception e) {
            Log.w(TAG, "No se pudo ajustar volumen del sistema: " + e.getMessage());
        }
    }

    // =================== Descarga local + reproducción local ===================
    private void iniciarDescargaDeCarpetaYLuegoReproducir(String baseUrl) {
        if (descargasEnCurso || downloadsFrozen) return; // <<<<<< bloquea solo descargas
        descargasEnCurso = true;

        videosDir = new File(getExternalFilesDir(null), "videos_kiosco");
        if (!videosDir.exists()) videosDir.mkdirs();

        long jitter = 2000 + random.nextInt(7000);
        handler.postDelayed(() -> descargarSecuencial(baseUrl), jitter);
    }

    private void showProgressToast(String msg) {
        runOnUiThread(() -> {
            try { if (progressToast != null) progressToast.cancel(); } catch (Exception ignore) {}
            progressToast = Toast.makeText(VideoActivity.this, msg, Toast.LENGTH_SHORT);
            progressToast.show();
        });
    }

    private void descargarSecuencial(String baseUrl) {
        new Thread(() -> {
            try {
                if (downloadsFrozen) { descargasEnCurso = false; return; }
                Document doc = Jsoup.connect(baseUrl)
                        .timeout(8000)
                        .userAgent("Mozilla/5.0")
                        .get();

                // Captura .mp4 (insensible a mayúsculas, permite query ?)
                Elements links = doc.select("a[href~=(?i)\\.mp4($|\\?)]");

                List<String> urls = new ArrayList<>();
                for (Element link : links) {
                    String hrefAbs = link.attr("abs:href");
                    if (hrefAbs == null || hrefAbs.isEmpty()) {
                        try { hrefAbs = new URL(new URL(baseUrl), link.attr("href")).toString(); }
                        catch (Exception ignore) {}
                    }
                    if (hrefAbs != null && !hrefAbs.isEmpty()) urls.add(hrefAbs);
                }

                // Orden alfanumérico A→Z
                Collections.sort(urls, String.CASE_INSENSITIVE_ORDER);

                if (urls.isEmpty()) {
                    Log.w(TAG, "No hay .mp4 en el servidor");
                    showProgressToast("No se encontraron videos en el servidor");
                    descargasEnCurso = false;
                    return;
                }

                final int total = urls.size();
                int okCount = 0;

                for (int i = 0; i < total; i++) {
                    if (destroyed || downloadsFrozen) return;

                    final int indexHuman = i + 1;
                    showProgressToast("Descargando " + indexHuman + "/" + total);

                    String u = urls.get(i);
                    boolean ok = descargarSiNoExiste(u, videosDir);
                    if (ok) okCount++;
                }

                // Al terminar TODA la lista
                refrescarCatalogoLocal();

                if (okCount == total && !videosLocales.isEmpty()) {
                    showProgressToast("Descarga completada: " + okCount + "/" + total + ". Iniciando reproducción…");
                    runOnUiThread(() -> {
                        if (player != null) {
                            idxLocal = 0;
                            reproducirSiguienteLocal();
                        }
                        markCacheCompleteAndFreezeDownloads(); // <<<<<< congela descargas, API sigue
                    });
                } else {
                    showProgressToast("Descarga incompleta: " + okCount + "/" + total + ". Reproduciendo lo disponible…");
                    runOnUiThread(() -> {
                        if (!videosLocales.isEmpty()) {
                            idxLocal = 0;
                            reproducirSiguienteLocal();
                        }
                    });
                }

            } catch (Exception e) {
                Log.e(TAG, "Fallo al preparar descargas", e);
                if (!downloadsFrozen)
                    handler.postDelayed(() -> descargarSecuencial(baseUrl), 10_000);
            } finally {
                descargasEnCurso = false;
            }
        }).start();
    }

    private void markCacheCompleteAndFreezeDownloads() {
        try {
            if (!cacheCompleteFlag.exists()) {
                try (FileOutputStream fos = new FileOutputStream(cacheCompleteFlag)) {
                    fos.write("1".getBytes());
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "No se pudo marcar caché completa", e);
        }
        downloadsFrozen = true;
        // IMPORTANTE: NO tocar el polling ni detener la netQueue.
        Log.i(TAG, "Caché completa. Descargas CONGELADAS. API sigue activa.");
    }

    private void refrescarCatalogoLocal() {
        File[] list = (videosDir != null) ? videosDir.listFiles(f ->
                f.isFile() && f.getName().toLowerCase().matches(".*\\.(mp4|mkv|mov|avi)$")) : null;

        videosLocales.clear();
        if (list != null) {
            Collections.addAll(videosLocales, list);
            Collections.sort(videosLocales, (f1, f2) -> f1.getName().compareToIgnoreCase(f2.getName()));
        }
        idxLocal = 0;
    }

    private boolean descargarSiNoExiste(String urlStr, File dir) {
        HttpURLConnection conn = null;
        try {
            String nombre = Uri.parse(urlStr).getLastPathSegment();
            if (nombre == null || nombre.trim().isEmpty()) {
                nombre = "video_" + System.currentTimeMillis() + ".mp4";
            }
            File destino = new File(dir, nombre);

            if (destino.exists() && destino.length() > 0) {
                Log.i(TAG, "Existe: " + destino.getName());
                return true;
            }

            Log.i(TAG, "Descargando: " + urlStr);
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Kiosk/1.0");

            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(destino)) {
                    byte[] buf = new byte[8192];
                    int read;
                    long total = 0L;
                    while ((read = in.read(buf)) != -1) {
                        out.write(buf, 0, read);
                        total += read;
                    }
                    out.flush();
                    Log.i(TAG, "OK " + destino.getName() + " (" + total + " bytes)");
                    return true;
                }
            } else {
                Log.w(TAG, "HTTP " + code + " en " + urlStr);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error descargando " + urlStr, e);
            try {
                String nombre = Uri.parse(urlStr).getLastPathSegment();
                if (nombre != null) {
                    File incompleto = new File(dir, nombre);
                    if (incompleto.exists() && incompleto.length() == 0) {
                        // limpiar basuras
                        //noinspection ResultOfMethodCallIgnored
                        incompleto.delete();
                    }
                }
            } catch (Exception ignore) { }
        } finally {
            if (conn != null) conn.disconnect();
        }
        return false;
    }

    private void reproducirSiguienteLocal() {
        if (player == null) return;

        if (videosLocales.isEmpty()) {
            if (videosDir == null) videosDir = new File(getExternalFilesDir(null), "videos_kiosco");
            refrescarCatalogoLocal();
            if (videosLocales.isEmpty()) {
                handler.postDelayed(this::reproducirSiguienteLocal, 2000);
                return;
            }
        }

        if (idxLocal >= videosLocales.size()) {
            idxLocal = 0; // vuelve al primero, manteniendo el orden A→Z
        }

        File f = videosLocales.get(idxLocal++);
        Uri uri = Uri.fromFile(f);

        player.setMediaItem(MediaItem.fromUri(uri), /* resetPosition= */ true);
        player.prepare();
        player.play();
    }

    private void intentarReproLocalSiHay() {
        videosDir = new File(getExternalFilesDir(null), "videos_kiosco");
        File[] list = (videosDir != null) ? videosDir.listFiles(
                f -> f.isFile() && f.getName().toLowerCase().matches(".*\\.(mp4|mkv|mov|avi)$")
        ) : null;

        if (list != null && list.length > 0) {
            refrescarCatalogoLocal();
            startHandlersAndPlaybackOnce();
            reproducirSiguienteLocal();
            Toast.makeText(this, "Reproduciendo videos guardados. API activa.", Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, "No hay servidor de videos ni videos locales.", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (player != null && player.getPlaybackState() == Player.STATE_READY && !player.isPlaying()) {
            player.play();
        }
        if (player != null && (player.getPlaybackState() == Player.STATE_IDLE || player.getMediaItemCount() == 0)) {
            bootstrapLocalPlaybackIfAvailable();
        }
    }

    // ===== Utilidades de fade por-player =====
    private void cancelPlayerFade() {
        if (playerFade != null) {
            handler.removeCallbacks(playerFade);
            playerFade = null;
        }
    }

    private void startPlayerFade(float from, float to, int durMs, int stepMs) {
        if (player == null) return;
        cancelPlayerFade();

        final int steps = Math.max(1, durMs / stepMs);
        final float delta = (to - from) / (float) steps;
        final float[] v = { from };
        player.setVolume(clamp01(v[0]));

        playerFade = new Runnable() {
            int i = 0;
            @Override public void run() {
                if (player == null) return;
                v[0] += delta;
                player.setVolume(clamp01(v[0]));
                i++;
                if (i < steps) handler.postDelayed(this, stepMs);
                else playerFade = null;
            }
        };
        handler.postDelayed(playerFade, stepMs);
    }

    private float clamp01(float x) { return Math.max(0f, Math.min(1f, x)); }

    private void setAudible(boolean makeAudible) {
        if (player == null) return;
        if (audible == makeAudible) return; // evita re-aplicar
        audible = makeAudible;
        if (makeAudible) {
            startPlayerFade(player.getVolume(), ACTIVE_VOL, FADE_IN_MS, 50);
        } else {
            startPlayerFade(player.getVolume(), MIN_VOL, FADE_OUT_MS, 40);
        }
    }

    // ===== Entradas del control remoto =====
    @Override
    public boolean onKeyDown(int keyCode, android.view.KeyEvent event) {
        if (keyCode == android.view.KeyEvent.KEYCODE_MENU
                || keyCode == android.view.KeyEvent.KEYCODE_INFO) {
            showRolePickerDialog();
            return true;
        }
        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == android.view.KeyEvent.KEYCODE_ENTER) {
            if (!centerDown) {
                centerDown = true;
                centerDownAt = System.currentTimeMillis();
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, android.view.KeyEvent event) {
        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == android.view.KeyEvent.KEYCODE_ENTER) {
            long held = System.currentTimeMillis() - centerDownAt;
            centerDown = false;
            if (held >= LONG_PRESS_MS) {
                showRolePickerDialog();
                return true;
            }
        }
        return super.onKeyUp(keyCode, event);
    }

    // ===== HTTP al servidor de control (SIEMPRE activo) =====
    public void actualizarValor(Context context, String tipo, String valor) {
        final String url = controlUrl("update_acceso.php"); // SIN puerto
        Log.d(TAG, "UPDATE POST(JSON): " + url + "  (" + tipo + "=" + valor + ")");

        try {
            JSONObject body = new JSONObject();
            body.put("tipo", tipo);
            body.put("valor", valor);

            JsonObjectRequest jsonReq = new JsonObjectRequest(
                    Request.Method.POST,
                    url,
                    body,
                    response -> Log.d("RESPUESTA", "OK(JSON): " + response),
                    error -> {
                        int code = (error != null && error.networkResponse != null) ? error.networkResponse.statusCode : -1;
                        String resp = (error != null && error.networkResponse != null && error.networkResponse.data != null)
                                ? new String(error.networkResponse.data) : "";
                        Log.e("ERROR_RESPUESTA", "POST JSON code=" + code + " body=" + resp, error);

                        // Fallback a form-urlencoded si el server no acepta JSON
                        if (code >= 400 || (resp != null && resp.toLowerCase().contains("falta"))) {
                            Log.w(TAG, "Reintentando update por FORM...");
                            actualizarValorForm(context, tipo, valor);
                        }
                    }
            ) {
                @Override public String getBodyContentType() { return "application/json; charset=UTF-8"; }
            };
            jsonReq.setShouldCache(false);
            jsonReq.setRetryPolicy(new DefaultRetryPolicy(2000, 0, 1f));
            netQueue.add(jsonReq);
        } catch (JSONException e) {
            Log.e(TAG, "JSON build error", e);
            actualizarValorForm(context, tipo, valor);
        }
    }

    private void actualizarValorForm(Context context, String tipo, String valor) {
        final String url = controlUrl("update_acceso.php"); // SIN puerto
        Log.d(TAG, "UPDATE POST(FORM): " + url + "  (" + tipo + "=" + valor + ")");

        StringRequest req = new StringRequest(
                Request.Method.POST,
                url,
                response -> Log.d("RESPUESTA", "OK(FORM): " + response),
                error -> {
                    int code = (error != null && error.networkResponse != null) ? error.networkResponse.statusCode : -1;
                    String body = (error != null && error.networkResponse != null && error.networkResponse.data != null)
                            ? new String(error.networkResponse.data) : "";
                    Log.e("ERROR_RESPUESTA", "FORM code=" + code + " body=" + body, error);
                }
        ) {
            @Override
            protected Map<String, String> getParams() throws AuthFailureError {
                Map<String, String> params = new HashMap<>();
                params.put("tipo", tipo);
                params.put("valor", valor);
                return params;
            }
            @Override
            public String getBodyContentType() {
                return "application/x-www-form-urlencoded; charset=UTF-8";
            }
        };
        req.setShouldCache(false);
        req.setRetryPolicy(new DefaultRetryPolicy(2000, 0, 1f));
        netQueue.add(req);
    }

    private void enableImmersiveModeOnce() {
        if (immersiveApplied) return;
        immersiveApplied = true;
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat insets = ViewCompat.getWindowInsetsController(getWindow().getDecorView());
        if (insets != null) {
            insets.hide(WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.navigationBars());
            insets.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    private void bootstrapLocalPlaybackIfAvailable() {
        if (destroyed || playbackBootstrapped) return;

        if (videosDir == null) {
            videosDir = new File(getExternalFilesDir(null), "videos_kiosco");
        }
        File[] list = (videosDir != null) ? videosDir.listFiles(
                f -> f.isFile() && f.getName().toLowerCase().matches(".*\\.(mp4|mkv|mov|avi)$")
        ) : null;

        if (list != null && list.length > 0) {
            refrescarCatalogoLocal();
            if (!started) startHandlersAndPlaybackOnce();
            if (player != null) {
                idxLocal = 0;
                reproducirSiguienteLocal();
                playbackBootstrapped = true;
                Log.i(TAG, "Playback local bootstrapped: " + videosLocales.size() + " items");
            }
        }
    }
}
