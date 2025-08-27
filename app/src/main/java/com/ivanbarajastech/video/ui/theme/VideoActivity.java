package com.ivanbarajastech.video.ui.theme;
import android.view.GestureDetector;
import androidx.core.view.GestureDetectorCompat;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.annotation.SuppressLint;
import android.content.Context;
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

/**
 * - Reproduce .mp4 desde almacenamiento local (descargados previamente).
 * - Descubre servidor en LAN; permite IP manual (solo 1 vez en toda la vida de la app).
 * - Audio: pantalla activa o modo TODOS (v==9) con progresión 2 min + fade-in.
 * - Auto-salida de TODOS; reanudación del cambiador; inmunidad breve para evitar reentrada.
 * - Sin SharedPreferences: persistencia por archivos internos.
 */
public class VideoActivity extends AppCompatActivity {

    private static final String TAG = "VideoActivity";
    private boolean audible = false;                 // estado lógico: audible vs silenciado
    private Runnable playerFade = null;              // runnable del fade interno
    private static final float MIN_VOL = 0.02f;      // no uses 0 duro (evita clic/pops)
    private static final float ACTIVE_VOL = 0.55f;   // volumen de operación (ajusta a gusto)
    private static final int FADE_IN_MS = 1000;      // fade-in normal
    private static final int FADE_OUT_MS = 400;
    private GestureDetectorCompat gestureDetector;
    // ---- Reproductor ----
    private ExoPlayer player;
    private PlayerView playerView;

    // ---- Subred / server ----
    private static final String SUBRED = "192.168.0.";

    private static final int PUERTO = 8080;
    private static final int CONTROL_PUERTO = PUERTO;

    // Si tus scripts viven en raíz del host de control, deja PATH vacío:
    private static final String CONTROL_PATH = ""; // o "/control/" si aplica
    private static final String PATH_VIDEOS = "/Beauty/";

    // Archivos de persistencia (sin SharedPreferences)
    private File ipFile;            // guarda la IP manual (ej: "192.168.0.50")
    private File promptShownFlag;   // solo para marcar que ya mostramos el diálogo 1 vez

    // IP y base URL por defecto
    private String ip = SUBRED + "101";
    private String baseUrl = "http://" + SUBRED + "101:" + PUERTO + PATH_VIDEOS;

    // ---- Timers / polling ----
    private final Handler handler = new Handler(Looper.getMainLooper());

    // ---- Pantallas / sonido ----
    private final Random random = new Random();
    private int numPantalla;
    // Número de ESTA pantalla (1..9)
    private final int numeroPantalla = 6;

    // ---- Estado de ciclo de vida ----
    private volatile boolean destroyed = false;
    private volatile boolean started = false;

    // ---- Polling y modo "todos" ----
    private static final int POLL_MS = 3_000;           // get_pantalla cada 3 s
    private static final int TOTAL_SCREENS = 9;         // total pantallas
    private static final int ALL_ON_TOTAL_MS = 120_000; // 2 min progresivo
    private static final int FADE_DURATION_MS = 10_000; // 10 s fade
    private static final int FADE_STEP_MS = 500;        // paso de fade

    private boolean allModeArmed = false;
    private boolean allModeRunning = false;
    private Runnable allModeStartRunnable = null;
    private Runnable fadeRunnable = null;

    // Auto-salida del modo TODOS tras 2 min
    private Runnable allModeAutoExitRunnable = null;

    // Anti-reentrada a 9 tras auto-salida
    private static final int NINE_IMMUNITY_MS = 10_000; // 10s de inmunidad
    private long ignoreNineUntilMs = 0L;

    // Recordatorio del último valor del server (informativo)
    private int lastServerPantalla = -1;

    // Control del cambiador local (30 s)
    private boolean screenChangerPaused = false;  // true cuando v == 9
    private boolean screenChangerRunning = false; // si el runnable está programado

    private static final int LONG_PRESS_MS = 500;
    private boolean centerDown = false;
    private long centerDownAt = 0L;

    // ---- Simulador/cambiador de pantalla cada 30 s ----
    private final Runnable cambiarPantalla = new Runnable() {
        @Override
        public void run() {
            if (destroyed || screenChangerPaused) {
                screenChangerRunning = false;
                return;
            }
            screenChangerRunning = true;

            numPantalla = random.nextInt(TOTAL_SCREENS) + 1; // aleatorio 1..9
            if (numPantalla == 9) numPantalla = 1; // evita 9 en modo normal
            Log.d(TAG, "Nuevo valor pantalla (local/random): " + numPantalla);
            actualizarValor(VideoActivity.this, "pantalla", String.valueOf(numPantalla));

            long delay = (numeroPantalla == 9) ? 300_000L : 30_000L; // tu lógica original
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

    private final Runnable verificarRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed) return;
            verificarPantallaYControlarSonido(getApplicationContext());
            handler.postDelayed(this, POLL_MS);
        }
    };

    // ======== Descarga local y reproducción desde disco ========
    private File videosDir;                       // carpeta local
    private final List<File> videosLocales = new ArrayList<>();
    private int idxLocal = 0;
    private volatile boolean descargasEnCurso = false;

    @OptIn(markerClass = UnstableApi.class)
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_video2);
        Thread.setDefaultUncaughtExceptionHandler(new CrashHandler(this));

        // Archivos de persistencia
        ipFile = new File(getFilesDir(), "ip_manual.txt");
        promptShownFlag = new File(getFilesDir(), "ip_prompt_shown.flag");

        // Si hay IP guardada, úsala antes que la por defecto
        String ipGuardada = leerIpGuardada();
        if (ipGuardada != null && !ipGuardada.trim().isEmpty()) {
            ip = ipGuardada.trim();
            baseUrl = "http://" + ip + ":" + PUERTO + PATH_VIDEOS;
            Log.i(TAG, "IP guardada detectada: " + ip);
        }

        connectToWifiIfNotConnected();
        playerView = findViewById(R.id.playerView);
        gestureDetector = new GestureDetectorCompat(
                this,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onDown(MotionEvent e) {
                        return true; // imprescindible para que onLongPress dispare
                    }
                    @Override public void onLongPress(MotionEvent e) {
                        if (playerView != null) {
                            playerView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        }
                        showManualIpDialogAnytime();
                    }
                }
        );



        // --- Modo kiosco + consumir toques pasando por el detector ---
        playerView.setUseController(false);
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER);
        playerView.setKeepScreenOn(true);
        playerView.setOnTouchListener((v, event) -> {
            gestureDetector.onTouchEvent(event);
            return true; // consumimos el toque para que no aparezcan controles
        });
        ensureBaseUrlThenStart();

        // IMPORTANTE: solo mostramos el diálogo 1 vez en toda la vida de la app
        // y solo si aún no se inició reproducción tras unos segundos.
        if (!yaSeMostroDialogoIp()) {
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                if (!isFinishing() && (player == null || !player.isPlaying())) {
                    // Solo si no hay reproducción y sigue sin servidor
                    showManualIpDialogUnaVez();
                }
            }, 5000);
        }
    }

    private void ensureBaseUrlThenStart() {
        new Thread(() -> {
            if (destroyed) return;

            // 1) Intenta IP actual (puede ser la guardada)
            if (checkUrlReachable(baseUrl, 2000)) {
                Log.i(TAG, "Servidor disponible en IP actual: " + ip);
                runOnUiThread(() -> {
                    startHandlersAndPlaybackOnce();
                    iniciarDescargaDeCarpetaYLuegoReproducir(baseUrl);
                });
                return;
            }

            // 2) Si falla, intenta la por defecto .101 (solo si la actual no era .101)
            String basePorDefecto = "http://" + SUBRED + "101:" + PUERTO + PATH_VIDEOS;
            if (!baseUrl.equals(basePorDefecto) && checkUrlReachable(basePorDefecto, 2000)) {
                ip = SUBRED + "101";
                baseUrl = basePorDefecto;
                Log.i(TAG, "Servidor en IP por defecto: " + ip);
                runOnUiThread(() -> {
                    startHandlersAndPlaybackOnce();
                    iniciarDescargaDeCarpetaYLuegoReproducir(baseUrl);
                });
                return;
            }

            // 3) Scaneo automático de subred
            String foundIp = scanForServer(1, 100, 1200);
            if (foundIp != null) {
                ip = foundIp;
                baseUrl = "http://" + ip + ":" + PUERTO + PATH_VIDEOS;
                Log.i(TAG, "Servidor detectado automáticamente: " + ip);
                runOnUiThread(() -> {
                    startHandlersAndPlaybackOnce();
                    iniciarDescargaDeCarpetaYLuegoReproducir(baseUrl);
                });
                return;
            }

            // 4) Si todo falla, solo mostramos el diálogo si nunca se mostró
            runOnUiThread(() -> {
                if (!yaSeMostroDialogoIp()) {
                    showManualIpDialogUnaVez();
                } else {
                    // Nunca más mostrar: intentar local
                    intentarReproLocalSiHay();
                }
            });
        }).start();
    }

    private void startHandlersAndPlaybackOnce() {
        if (started || destroyed) return;
        started = true;

        // Activo por requerimiento (cada 30 s), pero se pausa con v == 9
        handler.post(cambiarPantalla);

        // Poll de audio/control
        long jitter = 500L + random.nextInt(2500); // para desfasar equipos
        handler.postDelayed(verificarRunnable, jitter);
    }

    // Inmersivo
    private void enableImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat insets =
                ViewCompat.getWindowInsetsController(getWindow().getDecorView());
        if (insets != null) {
            insets.hide(WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.navigationBars());
            insets.setSystemBarsBehavior(
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enableImmersiveMode();
    }

    // ===== Persistencia SIN SharedPreferences =====
    private boolean yaSeMostroDialogoIp() {
        return promptShownFlag.exists();
    }

    private void marcarDialogoMostradoUnaVez() {
        try {
            if (!promptShownFlag.exists()) {
                try (FileOutputStream fos = new FileOutputStream(promptShownFlag)) {
                    fos.write("shown".getBytes());
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "No se pudo marcar prompt mostrado", e);
        }
    }

    private void guardarIpManual(String ipManual) {
        try (FileOutputStream fos = new FileOutputStream(ipFile)) {
            fos.write(ipManual.getBytes());
            fos.flush();
            Log.i(TAG, "IP manual guardada: " + ipManual);
        } catch (Exception e) {
            Log.e(TAG, "Error guardando IP manual", e);
        }
    }

    private String leerIpGuardada() {
        try {
            if (!ipFile.exists()) return null;
            try (BufferedReader br = new BufferedReader(new FileReader(ipFile))) {
                String line = br.readLine();
                return (line == null) ? null : line.trim();
            }
        } catch (Exception e) {
            Log.e(TAG, "Error leyendo IP guardada", e);
            return null;
        }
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
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    @SuppressLint("MissingPermission")
    private void connectToWifiIfNotConnected() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkInfo an = cm.getActiveNetworkInfo();

        if (an != null && an.isConnected() && an.getType() == ConnectivityManager.TYPE_WIFI) {
            Log.i(TAG, "Wi-Fi OK");
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiNetworkSpecifier specifier = new WifiNetworkSpecifier.Builder()
                    .setSsid("Ned")
                    .setWpa2Passphrase("flanders")
                    .build();

            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .setNetworkSpecifier(specifier)
                    .build();

            ConnectivityManager connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            connectivityManager.requestNetwork(request, new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    connectivityManager.bindProcessToNetwork(network);
                    Log.i(TAG, "Conectado a red Ned");
                }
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
            String testUrl = "http://" + host + ":" + PUERTO + PATH_VIDEOS;
            if (checkUrlReachable(testUrl, timeoutMsPerHost)) {
                return host;
            }
        }
        return null;
    }

    private void showManualIpDialogAnytime() {
        if (destroyed) return;

        final EditText editText = new EditText(this);
        editText.setInputType(InputType.TYPE_CLASS_PHONE);
        editText.setHint(SUBRED + "XXX  (solo los últimos 1-3 dígitos)");
        editText.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});

        FrameLayout container = new FrameLayout(this);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        int margin = (int) (16 * getResources().getDisplayMetrics().density);
        params.leftMargin = margin; params.rightMargin = margin;
        editText.setLayoutParams(params);
        container.addView(editText);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Cambiar IP del servidor")
                .setMessage("Ingresa los últimos dígitos (1-254) de " + SUBRED + "X")
                .setView(container)
                .setPositiveButton("Probar", null)
                .setNegativeButton("Cancelar", (d, w) -> d.dismiss())
                .create();

        dialog.setOnShowListener(dlg -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String sufijo = editText.getText().toString().trim();
                int n;
                try { n = Integer.parseInt(sufijo); } catch (Exception e) { editText.setError("Solo 1-254"); return; }
                if (n < 1 || n > 254) { editText.setError("Rango 1-254"); return; }

                String host = SUBRED + n;
                String url  = "http://" + host + ":" + PUERTO + PATH_VIDEOS;

                new Thread(() -> {
                    boolean ok = checkUrlReachable(url, 2000);
                    runOnUiThread(() -> {
                        if (ok) {
                            ip = host;
                            baseUrl = url;
                            guardarIpManual(ip);
                            Toast.makeText(this, "Servidor: " + ip, Toast.LENGTH_SHORT).show();
                            dialog.dismiss();

                            // Reinicia descargas y sigue reproduciendo local mientras tanto
                            iniciarDescargaDeCarpetaYLuegoReproducir(baseUrl);
                        } else {
                            Toast.makeText(this, "No respondió: " + host, Toast.LENGTH_LONG).show();
                        }
                    });
                }).start();
            });
        });
        dialog.show();
    }


    // ===== Diálogo manual — SOLO UNA VEZ =====
    private void showManualIpDialogUnaVez() {
        // marcar como mostrado SIEMPRE para no repetirlo en el futuro
        marcarDialogoMostradoUnaVez();

        if (destroyed) return;

        final EditText editText = new EditText(this);
        editText.setInputType(InputType.TYPE_CLASS_PHONE);
        editText.setHint(SUBRED + "XXX  (solo los últimos 1-3 dígitos)");
        editText.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});

        FrameLayout container = new FrameLayout(this);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        int margin = (int) (16 * getResources().getDisplayMetrics().density);
        params.leftMargin = margin;
        params.rightMargin = margin;
        editText.setLayoutParams(params);
        container.addView(editText);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Ingresar IP manual (solo una vez)")
                .setMessage("No se encontró el servidor en la red.\nIngresa los últimos dígitos de la IP (1-254). Ej: '50' para " + SUBRED + "50")
                .setView(container)
                .setCancelable(false)
                .setPositiveButton("Probar", null)
                .setNegativeButton("Omitir", (d, w) -> {
                    Toast.makeText(this, "Continuando sin IP manual. Usaré detección y/o videos locales.", Toast.LENGTH_LONG).show();
                    intentarReproLocalSiHay();
                })
                .create();

        dialog.setOnShowListener(dlg -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String sufijo = editText.getText().toString().trim();
                if (sufijo.isEmpty()) {
                    editText.setError("Ingresa un número (1-254)");
                    return;
                }
                int n;
                try {
                    n = Integer.parseInt(sufijo);
                } catch (NumberFormatException e) {
                    editText.setError("Solo números (1-254)");
                    return;
                }
                if (n < 1 || n > 254) {
                    editText.setError("Rango permitido: 1-254");
                    return;
                }
                String host = SUBRED + n;
                String url = "http://" + host + ":" + PUERTO + PATH_VIDEOS;

                new Thread(() -> {
                    boolean ok = checkUrlReachable(url, 2000);
                    runOnUiThread(() -> {
                        if (ok) {
                            ip = host;
                            baseUrl = url;
                            guardarIpManual(ip); // persistir IP manual
                            Toast.makeText(this, "Servidor: " + ip, Toast.LENGTH_SHORT).show();
                            dialog.dismiss();
                            startHandlersAndPlaybackOnce();
                            iniciarDescargaDeCarpetaYLuegoReproducir(baseUrl);
                        } else {
                            // No responde, pero ya no volveremos a mostrar el diálogo
                            guardarIpManual(host); // aún así guardamos lo que ingresó (por si luego aparece)
                            dialog.dismiss();
                            Toast.makeText(this, "La IP ingresada no respondió. Reproduciendo local si existe.", Toast.LENGTH_LONG).show();
                            intentarReproLocalSiHay();
                        }
                    });
                }).start();

            });
        });

        dialog.show();
    }

    // ---- Control de sonido por “pantalla activa” + MODO TODOS ----
    private void verificarPantallaYControlarSonido(Context context) {
       // String url = "http://" + ip + "/get_pantalla.php"; // agrega :PUERTO si aplica
        String url = "http://" + ip + ":" + CONTROL_PUERTO + CONTROL_PATH + "get_pantalla.php";
        Log.d("PantallaCheck", "GET: " + url);

        RequestQueue queue = Volley.newRequestQueue(context);
        StringRequest request = new StringRequest(
                Request.Method.GET,
                url,
                response -> {
                    Log.d("PantallaCheck", "Respuesta: " + response);
                    try {
                        JSONObject json = new JSONObject(response);
                        String valor = json.optString("valor", null);
                        Log.d("PantallaCheck", "Valor recibido: " + valor);

                        if (valor == null) {
                            lastServerPantalla = -1;
                            cancelAllMode();
                            cancelAllModeAutoExit();
                            resumeScreenChanger();
                            silenciarSonido(context);
                            return;
                        }

                        int v = Integer.parseInt(valor);
                        lastServerPantalla = v;

                        // ¿Estamos en inmunidad post-9?
                        boolean nineImmune = (System.currentTimeMillis() < ignoreNineUntilMs);

                        if (v == 9 && !nineImmune) {
                            // --- MODO TODOS normal ---
                            pauseScreenChanger();

                            if (!allModeArmed && !allModeRunning) {
                                armAllMode(context);
                            }

                            // Programa (una sola vez) la auto-salida tras 2 minutos
                            if (allModeAutoExitRunnable == null) {
                                allModeAutoExitRunnable = () -> {
                                    if (destroyed) return;
                                    Log.i(TAG, "Auto-salida de modo TODOS tras 2 minutos");

                                    // 1) Evitar re-entrar a 9 durante unos segundos
                                    ignoreNineUntilMs = System.currentTimeMillis() + NINE_IMMUNITY_MS;

                                    // 2) Salir de modo todos y reanudar cambiador 30s
                                    cancelAllMode();
                                    resumeScreenChanger();

                                    // 3) Forzar un valor inicial post-9 (solo pantalla 1)
                                    if (numeroPantalla == 1) {
                                        int next = random.nextInt(TOTAL_SCREENS) + 1;
                                        if (next == 9) next = 1;
                                        Log.i(TAG, "Pantalla 1 fuerza cambio post-9 a: " + next);
                                        actualizarValor(VideoActivity.this, "pantalla", String.valueOf(next));
                                    }
                                    allModeAutoExitRunnable = null;
                                };
                                handler.postDelayed(allModeAutoExitRunnable, ALL_ON_TOTAL_MS);
                            }
                            return;
                        }

                        // --- Cualquier valor distinto de 9, o 9 pero en inmunidad ---
                        if (allModeArmed || allModeRunning) {
                            cancelAllMode();
                        }
                        cancelAllModeAutoExit();
                        resumeScreenChanger();

                        // Modo individual
                        if (v == numeroPantalla) {
                            activarSonido(context);
                        } else {
                            silenciarSonido(context);
                        }

                    } catch (Exception e) {
                        Log.e("PantallaCheck", "Error JSON: " + e.getMessage(), e);
                    }
                },
                error -> Log.e("PantallaCheck", "HTTP error: " + error));
        queue.add(request);
    }

    // Programa el encendido progresivo (según numeroPantalla) y fade-in local
    private void armAllMode(Context context) {
        allModeArmed = true;
        allModeRunning = false;

        int order = Math.max(1, Math.min(numeroPantalla, TOTAL_SCREENS));
        long offsetMs = Math.round((order - 1) * (ALL_ON_TOTAL_MS / (double) TOTAL_SCREENS));

        Log.i(TAG, "Armando modo TODOS. numeroPantalla=" + numeroPantalla + " offsetMs=" + offsetMs + "ms");

        // Asegura volumen mínimo antes de programar el fade
        if (player != null) {
            cancelPlayerFade();
            player.setVolume(MIN_VOL);
            audible = false; // estado lógico en "silencio"
        }

        allModeStartRunnable = new Runnable() {
            @Override
            public void run() {
                if (destroyed) return;
                allModeRunning = true;
                Log.i(TAG, "Iniciando FADE modo TODOS en pantalla " + numeroPantalla);
                // Sube con el mismo tiempo que tenías configurado para el fade
                startPlayerFade(player.getVolume(), ACTIVE_VOL, FADE_DURATION_MS, FADE_STEP_MS);
                audible = true; // ya estamos audibles
            }
        };
        handler.postDelayed(allModeStartRunnable, offsetMs);
    }


    private void cancelAllMode() {
        if (allModeStartRunnable != null) {
            handler.removeCallbacks(allModeStartRunnable);
            allModeStartRunnable = null;
        }
        if (fadeRunnable != null) {
            handler.removeCallbacks(fadeRunnable);
            fadeRunnable = null;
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

    private void startFadeToHalfVolume(Context context, int durationMs, int stepMs) {
        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;

        final int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        final int target = Math.max(1, max ); // mitad aprox (puedes ajustar)
        final int current = am.getStreamVolume(AudioManager.STREAM_MUSIC);

        final int steps = Math.max(1, durationMs / stepMs);
        final float delta = (target - current) / (float) steps;

        final long[] i = {0};
        fadeRunnable = new Runnable() {
            @Override
            public void run() {
                if (destroyed) return;

                int newVol = Math.round(current + (i[0] + 1) * delta);
                newVol = Math.max(0, Math.min(max, newVol));
                am.setStreamVolume(AudioManager.STREAM_MUSIC, newVol, 0);

                i[0]++;
                if (i[0] < steps) {
                    handler.postDelayed(this, stepMs);
                } else {
                    fadeRunnable = null;
                    Log.i(TAG, "Fade completo. Volumen=" + am.getStreamVolume(AudioManager.STREAM_MUSIC));
                }
            }
        };

        handler.post(fadeRunnable);
    }

    private void activarSonido(Context context) {
        audible = true;

    }

    private void silenciarSonido(Context context) {

        audible = false;

    }


    // ---- (Conservado) Buscar .mp4 en servidor (no se usa por defecto) ----
    private void buscarYReproducirVideoAleatorio(String baseUrl) {
        new Thread(() -> {
            try {
                Document doc = Jsoup.connect(baseUrl)
                        .timeout(5000)
                        .userAgent("Mozilla/5.0")
                        .get();

                Elements links = doc.select("a[href$=.mp4]");
                List<String> videoUrls = new ArrayList<>();
                for (Element link : links) {
                    String href = link.attr("href");
                    if (!href.startsWith("http")) {
                        href = baseUrl + href;
                    }
                    videoUrls.add(href);
                }

                if (!videoUrls.isEmpty()) {
                    Collections.shuffle(videoUrls);
                    String randomVideo = videoUrls.get(0);
                    runOnUiThread(() -> playVideo(randomVideo));
                } else {
                    runOnUiThread(() -> {
                        Toast.makeText(this, "No se encontraron videos .mp4", Toast.LENGTH_LONG).show();
                        handler.postDelayed(() -> buscarYReproducirVideoAleatorio(this.baseUrl), 10_000);
                    });
                }
            } catch (Exception e) {
                Log.e(TAG, "Error cargando lista de videos", e);
                runOnUiThread(() -> {
                    Toast.makeText(this, "Error al cargar videos. Reintentando...", Toast.LENGTH_SHORT).show();
                    handler.postDelayed(() -> buscarYReproducirVideoAleatorio(this.baseUrl), 10_000);
                });
            }
        }).start();
    }

    public void actualizarValor(Context context, String tipo, String valor) {
        //String url = "http://" + ip + "/update_acceso.php"; // agrega :PUERTO si aplica
        String url = "http://" + ip + ":" + CONTROL_PUERTO + CONTROL_PATH + "update_acceso.php";
        RequestQueue queue = Volley.newRequestQueue(context);
        JSONObject jsonBody = new JSONObject();
        try {
            jsonBody.put("tipo", tipo);
            jsonBody.put("valor", valor);
        } catch (JSONException e) {
            Log.e(TAG, "JSON body error", e);
        }

        JsonObjectRequest request = new JsonObjectRequest(
                Request.Method.POST,
                url,
                jsonBody,
                response -> Log.d("RESPUESTA", response.toString()),
                error -> Log.e("ERROR_RESPUESTA", String.valueOf(error))
        );
        queue.add(request);
    }

    private void playVideo(String videoUrl) {
        if (player == null) return; // ya se crea en onStart()

        player.stop();
        MediaItem mediaItem = MediaItem.fromUri(Uri.parse(videoUrl));
        player.setMediaItem(mediaItem);
        player.prepare();
        player.play();
    }



    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        if (player != null) {
            player.release();
            player = null;
        }
        destroyed = true;
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (player == null) {
            player = new ExoPlayer.Builder(this).build();
            playerView.setPlayer(player);
            player.setRepeatMode(Player.REPEAT_MODE_OFF);

            player.addListener(new Player.Listener() {
                @Override
                public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_ENDED) {
                        // Encadenar desde LOCAL
                        reproducirSiguienteLocal();
                    }
                }

                @Override
                public void onPlayerError(PlaybackException error) {
                    Log.e(TAG, "Error de reproducción: " + error.getMessage());
                    if (!isFinishing()) {
                        // Reintenta con el siguiente LOCAL para no tocar servidor
                        handler.postDelayed(VideoActivity.this::reproducirSiguienteLocal, 2000);
                    }
                }
            });
        }
    }

    // ---- Búsqueda de videos en USB (opcional) ----
    private List<File> buscarVideosEnUsb() {
        List<File> archivosVideo = new ArrayList<>();
        File storageRoot = new File("/storage");

        File[] posiblesUnidades = storageRoot.listFiles(file ->
                file.isDirectory()
                        && file.canRead()
                        && !file.getAbsolutePath().contains("emulated")
                        && !file.getAbsolutePath().contains("self")
        );

        if (posiblesUnidades != null) {
            for (File unidad : posiblesUnidades) {
                Log.i(TAG, "Posible USB: " + unidad.getAbsolutePath());
                buscarVideosEnDirectorio(unidad, archivosVideo);
            }
        } else {
            Log.w(TAG, "No se encontraron unidades en /storage");
        }

        if (archivosVideo.isEmpty()) {
            Log.i(TAG, "No se encontraron archivos de video en dispositivos USB.");
        }
        return archivosVideo;
    }

    private void buscarVideosEnDirectorio(File dir, List<File> lista) {
        if (dir == null || !dir.canRead()) return;
        File[] files = dir.listFiles(file -> !file.isHidden() && file.canRead());
        if (files == null) return;

        for (File file : files) {
            if (file.isDirectory()) {
                buscarVideosEnDirectorio(file, lista);
            } else {
                String name = file.getName().toLowerCase();
                if (name.endsWith(".mp4") || name.endsWith(".mkv") || name.endsWith(".avi") || name.endsWith(".mov")) {
                    lista.add(file);
                }
            }
        }
    }

    // =================== Descarga local + reproducción local ===================

    private void iniciarDescargaDeCarpetaYLuegoReproducir(String baseUrl) {
        if (descargasEnCurso) return;
        descargasEnCurso = true;

        // Carpeta privada de la app (no requiere permisos)
        videosDir = new File(getExternalFilesDir(null), "videos_kiosco");
        if (!videosDir.exists()) videosDir.mkdirs();

        // Un pequeño jitter para repartir carga inicial entre TVs
        long jitter = 2000 + random.nextInt(7000);
        handler.postDelayed(() -> descargarSecuencial(baseUrl), jitter);
    }

    private void descargarSecuencial(String baseUrl) {
        new Thread(() -> {
            try {
                // 1) Obtener listado de .mp4 UNA sola vez
                Document doc = Jsoup.connect(baseUrl)
                        .timeout(8000)
                        .userAgent("Mozilla/5.0")
                        .get();

                Elements links = doc.select("a[href$=.mp4]");
                List<String> urls = new ArrayList<>();
                for (Element link : links) {
                    String href = link.attr("href");
                    if (!href.startsWith("http")) href = baseUrl + href;
                    urls.add(href);
                }

                if (urls.isEmpty()) {
                    Log.w(TAG, "No hay .mp4 en el servidor");
                    runOnUiThread(() ->
                            Toast.makeText(this, "No se encontraron videos en el servidor", Toast.LENGTH_LONG).show()
                    );
                    descargasEnCurso = false;
                    return;
                }

                // 2) Descarga secuencial (no saturar server)
                int okCount = 0;
                for (String u : urls) {
                    if (destroyed) return;
                    boolean ok = descargarSiNoExiste(u, videosDir);
                    if (ok) okCount++;

                    // Al tener el primer archivo listo, ya podemos arrancar playback local
                    if (okCount == 1 && (player != null)) {
                        runOnUiThread(this::reproducirSiguienteLocal);
                    }
                }

                // 3) Construir catálogo local completo
                refrescarCatalogoLocal();

                if (videosLocales.isEmpty()) {
                    Log.w(TAG, "Descarga terminada pero no hay archivos locales.");
                    runOnUiThread(() ->
                            Toast.makeText(this, "No se logró guardar videos localmente", Toast.LENGTH_LONG).show()
                    );
                } else {
                    runOnUiThread(() -> {
                        if (player != null) {
                            if (player.getPlaybackState() == Player.STATE_IDLE) {
                                reproducirSiguienteLocal();
                            }
                        }
                    });
                }
            } catch (Exception e) {
                Log.e(TAG, "Fallo al preparar descargas", e);
                runOnUiThread(() ->
                        Toast.makeText(this, "Error preparando descargas. Reintento en 10s...", Toast.LENGTH_SHORT).show()
                );
                handler.postDelayed(() -> descargarSecuencial(baseUrl), 10_000);
            } finally {
                descargasEnCurso = false;
            }
        }).start();
    }

    private void refrescarCatalogoLocal() {
        File[] list = videosDir.listFiles(f ->
                f.isFile() && f.getName().toLowerCase().matches(".*\\.(mp4|mkv|mov|avi)$"));
        videosLocales.clear();
        if (list != null) {
            Collections.addAll(videosLocales, list);
        }
        Collections.shuffle(videosLocales);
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
            refrescarCatalogoLocal();
            if (videosLocales.isEmpty()) {
                handler.postDelayed(this::reproducirSiguienteLocal, 2000);
                return;
            }
        }

        if (idxLocal >= videosLocales.size()) {
            idxLocal = 0;
            Collections.shuffle(videosLocales);
        }

        File f = videosLocales.get(idxLocal++);
        Uri uri = Uri.fromFile(f);

        player.stop();
        player.setMediaItem(MediaItem.fromUri(uri));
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
            startHandlersAndPlaybackOnce();   // no hace nada si ya estaba iniciado
            reproducirSiguienteLocal();

            Toast.makeText(this, "Sin servidor. Reproduciendo videos guardados.", Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, "No se encontró servidor ni videos locales.", Toast.LENGTH_LONG).show();
        }
    }
    @Override
    protected void onResume() {
        super.onResume();
        if (player != null && player.getPlaybackState() == Player.STATE_READY && !player.isPlaying()) {
            player.play(); // reanuda si quedó pausado
        }
    }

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
        player.setVolume(Math.max(0f, Math.min(1f, v[0])));

        playerFade = new Runnable() {
            int i = 0;
            @Override public void run() {
                if (player == null) return;
                v[0] += delta;
                player.setVolume(Math.max(0f, Math.min(1f, v[0])));
                i++;
                if (i < steps) handler.postDelayed(this, stepMs);
                else playerFade = null;
            }
        };
        handler.postDelayed(playerFade, stepMs);
    }

    // Cambia estado audible con debounce (no re-aplica si ya está igual)
    private void setAudible(boolean makeAudible) {
        if (player == null) return;
        if (audible == makeAudible) return; // nada que hacer

        audible = makeAudible;
        if (makeAudible) {
            // sube suave al nivel operativo
            startPlayerFade(player.getVolume(), ACTIVE_VOL, FADE_IN_MS, 50);
        } else {
            // baja suave y deja un mínimo (evita “clicks”)
            startPlayerFade(player.getVolume(), MIN_VOL, FADE_OUT_MS, 40);
        }
    }



    @Override
    public boolean onKeyDown(int keyCode, android.view.KeyEvent event) {
        if (keyCode == android.view.KeyEvent.KEYCODE_MENU
                || keyCode == android.view.KeyEvent.KEYCODE_INFO) {
            showManualIpDialogAnytime();
            return true;
        }
        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == android.view.KeyEvent.KEYCODE_ENTER) {
            if (!centerDown) {
                centerDown = true;
                centerDownAt = System.currentTimeMillis();
            }
            return true; // consumimos para detectar long-press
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
                // Pulsación larga en OK → abrir diálogo IP
                showManualIpDialogAnytime();
                return true;
            }
        }
        return super.onKeyUp(keyCode, event);
    }

}
