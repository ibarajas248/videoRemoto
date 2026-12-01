package com.ivanbarajastech.video.ui.theme;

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
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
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

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.HttpURLConnection;
import java.net.NetworkInterface;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * - Reproduce .mp4 desde almacenamiento local (descargados previamente).
 * - Descubre servidor en LAN y reconecta automáticamente.
 * - Audio: pantalla activa o modo TODOS (v==9) con progresión 2 min + fade-in.
 * - Al terminar los 2 min: auto-salida de TODOS, reanuda cambiador 30s, Pantalla 1 fuerza cambio post-9,
 *   e inmunidad a 9 por 10s para evitar re-entrada inmediata.
 * - Mantiene búsqueda USB opcional.
 */
public class VideoActivity extends AppCompatActivity {

    private static final String TAG = "VideoActivity";

    // ---- Reproductor ----
    private ExoPlayer player;
    private PlayerView playerView;

    // ---- Subred / server ----
    private static final String SUBRED = "192.168.2.";
    // Se prueban ambos puertos porque XAMPP puede estar configurado en 80 o 8080.
    private static final int[] PUERTOS = {80, 8080};
    // IP conocida del computador donde está corriendo XAMPP.
    private static final String SERVIDOR_IP = "192.168.2.9";
    //private static final String PATH_VIDEOS = "/Aestheticboy/";
    private static final String PATH_VIDEOS = "/1/";

    // IP y base URL
    private String ip = SERVIDOR_IP;
    private int puertoServidor = PUERTOS[0];
    private String baseUrl = buildServerUrl(SERVIDOR_IP, PATH_VIDEOS);

    private static final class ServerLocation {
        final String host;
        final int port;

        ServerLocation(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }

    private static final class VideoListing {
        final String baseUrl;
        final List<String> urls;

        VideoListing(String baseUrl, List<String> urls) {
            this.baseUrl = baseUrl;
            this.urls = urls;
        }
    }

    // ---- Timers / polling ----
    private final Handler handler = new Handler(Looper.getMainLooper());

    // ---- Pantallas / sonido ----
    private final Random random = new Random();
    private int numPantalla;
    // Número de ESTA pantalla (1..9)
    private final int numeroPantalla = 1;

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

    // ======== NUEVO: Descarga local y reproducción desde disco ========
    private File videosDir;                       // carpeta local
    private final List<File> videosLocales = new ArrayList<>();
    private int idxLocal = 0;
    private volatile boolean descargasEnCurso = false;

    // ---- Reconexión automática / modo offline ----
    private volatile boolean servidorConectado = false;
    private volatile boolean buscandoServidor = false;
    private int fallosApiConsecutivos = 0;
    private static final int FALLOS_OFFLINE = 2;
    private static final long RECONEXION_MS = 10_000L;
    private static final long OFFLINE_AUDIO_INTERVAL_MS = 180_000L; // 3 minutos
    private static final long OFFLINE_AUDIO_DURATION_MS = 30_000L;  // 30 segundos
    private boolean offlineAudioActivo = false;
    private boolean offlineAudioReproduciendo = false;
    private Runnable offlineAudioInicioRunnable = null;
    private Runnable offlineAudioFinRunnable = null;
    private RequestQueue requestQueue;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private volatile boolean solicitudWifiEnCurso = false;
    private final Runnable vigilanciaRedRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed) return;

            if (!hayRedLocal()) {
                connectToWifiIfNotConnected();
            } else if (!servidorConectado && !buscandoServidor) {
                ensureBaseUrlThenStart();
            }
            handler.postDelayed(this, 10_000L);
        }
    };
    private final Runnable reconectarRunnable = () -> {
        if (!destroyed && !servidorConectado) ensureBaseUrlThenStart();
    };

    @OptIn(markerClass = UnstableApi.class)
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_video2);
        Thread.setDefaultUncaughtExceptionHandler(new CrashHandler(this));

        connectToWifiIfNotConnected();
        registrarVigilanciaRed();
        playerView = findViewById(R.id.playerView);

        // Modo kiosco
        playerView.setUseController(false);
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER);
        playerView.setKeepScreenOn(true);
        playerView.setOnTouchListener((v, e) -> true);
        enableImmersiveMode();

        ensureBaseUrlThenStart();
    }

    private void ensureBaseUrlThenStart() {
        if (destroyed || buscandoServidor) return;
        buscandoServidor = true;

        // Arranca de inmediato con videos locales mientras se busca o reconecta el servidor.
        runOnUiThread(() -> {
            startHandlersAndPlaybackOnce();
            intentarReproLocalSiHay();
        });

        new Thread(() -> {
            try {
                if (destroyed) return;

                ServerLocation foundServer = localizarServidor();
                if (foundServer != null) {
                    ip = foundServer.host;
                    puertoServidor = foundServer.port;
                    baseUrl = buildServerUrl(ip, PATH_VIDEOS);
                    servidorConectado = true;
                    fallosApiConsecutivos = 0;
                    Log.i(TAG, "Servidor detectado automáticamente: " + ip + ":" + puertoServidor);

                    handler.post(() -> {
                        detenerAudioOffline(getApplicationContext());
                        startHandlersAndPlaybackOnce();
                        iniciarDescargaDeCarpetaYLuegoReproducir(baseUrl);
                    });
                } else {
                    servidorConectado = false;
                    handler.post(() -> {
                        iniciarAudioOffline(getApplicationContext());
                    });
                    programarReconectar();
                }
            } finally {
                buscandoServidor = false;
            }
        }).start();
    }

    private void programarReconectar() {
        if (destroyed || servidorConectado) return;
        handler.removeCallbacks(reconectarRunnable);
        handler.postDelayed(reconectarRunnable, RECONEXION_MS);
    }

    private void startHandlersAndPlaybackOnce() {
        if (started || destroyed) return;
        started = true;

        // Activo por requerimiento (cada 30 s), pero se pausa con v == 9
        handler.post(cambiarPantalla);

        // Poll de audio/control
        long jitter = 500L + random.nextInt(2500); // para desfasar equipos
        handler.postDelayed(verificarRunnable, jitter);

        // IMPORTANTE: ya NO llamamos a buscarYReproducirVideoAleatorio(baseUrl)
        // La reproducción arrancará cuando haya al menos 1 video local descargado:
        // iniciarDescargaDeCarpetaYLuegoReproducir(baseUrl) se encarga.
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

    // Networking helpers
    private static String buildUrl(String host, int port, String path) {
        String portPart = (port == 80) ? "" : ":" + port;
        return "http://" + host + portPart + path;
    }

    private String buildServerUrl(String host, String path) {
        return buildUrl(host, puertoServidor, path);
    }

    private String buildApiUrl(String host, String path) {
        return buildUrl(host, puertoServidor, path);
    }

    private boolean hayRedLocal() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Network network = cm.getActiveNetwork();
            NetworkCapabilities capabilities = cm.getNetworkCapabilities(network);
            return capabilities != null && (
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            );
        }

        NetworkInfo info = cm.getActiveNetworkInfo();
        return info != null && info.isConnected();
    }

    @SuppressLint("MissingPermission")
    private void registrarVigilanciaRed() {
        connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && connectivityManager != null) {
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    handler.post(() -> {
                        servidorConectado = false;
                        fallosApiConsecutivos = 0;
                        ensureBaseUrlThenStart();
                    });
                }

                @Override
                public void onLost(Network network) {
                    handler.post(() -> {
                        servidorConectado = false;
                        fallosApiConsecutivos = FALLOS_OFFLINE;
                        marcarServidorDesconectado(getApplicationContext());
                    });
                }
            };
            connectivityManager.registerDefaultNetworkCallback(networkCallback);
        }

        handler.post(vigilanciaRedRunnable);
    }

    private void detenerVigilanciaRed() {
        handler.removeCallbacks(vigilanciaRedRunnable);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (Exception e) {
                Log.w(TAG, "No se pudo liberar el observador de red", e);
            }
        }
        networkCallback = null;
    }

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

    private synchronized RequestQueue getRequestQueue(Context context) {
        if (requestQueue == null) {
            requestQueue = Volley.newRequestQueue(context.getApplicationContext());
        }
        return requestQueue;
    }

    @SuppressLint("MissingPermission")
    private void connectToWifiIfNotConnected() {
        if (solicitudWifiEnCurso) return;

        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkInfo an = cm.getActiveNetworkInfo();

        if (an != null && an.isConnected() && an.getType() == ConnectivityManager.TYPE_WIFI) {
            solicitudWifiEnCurso = false;
            Log.i(TAG, "Wi-Fi OK");
            return;
        }

        solicitudWifiEnCurso = true;
        handler.postDelayed(() -> solicitudWifiEnCurso = false, 30_000L);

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
                    solicitudWifiEnCurso = false;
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

    private ServerLocation findServerAtHost(String host, int timeoutMs) {
        for (int port : PUERTOS) {
            String testUrl = buildUrl(host, port, "/get_pantalla.php");
            if (checkUrlReachable(testUrl, timeoutMs)) {
                return new ServerLocation(host, port);
            }
        }
        return null;
    }

    private ServerLocation localizarServidor() {
        // Primero prueba la IP conocida y luego la subred actual del TV Stick.
        ServerLocation defaultServer = findServerAtHost(SERVIDOR_IP, 1200);
        if (defaultServer != null) return defaultServer;
        return scanForServer(1, 100, 600);
    }

    private List<String> obtenerSubredesLocales() {
        Set<String> prefixes = new LinkedHashSet<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface networkInterface = interfaces.nextElement();
                if (!networkInterface.isUp() || networkInterface.isLoopback()) continue;

                Enumeration<java.net.InetAddress> addresses = networkInterface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    java.net.InetAddress address = addresses.nextElement();
                    if (!(address instanceof Inet4Address) || address.isLoopbackAddress()) continue;

                    byte[] bytes = address.getAddress();
                    if (bytes.length == 4) {
                        prefixes.add((bytes[0] & 0xff) + "." +
                                (bytes[1] & 0xff) + "." +
                                (bytes[2] & 0xff) + ".");
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "No se pudo obtener la subred local", e);
        }

        // Fallback para redes donde Android no expone la interfaz a tiempo.
        prefixes.add(SUBRED);
        return new ArrayList<>(prefixes);
    }

    private ServerLocation scanForServer(int start, int end, int timeoutMsPerHost) {
        for (String subnet : obtenerSubredesLocales()) {
            for (int i = start; i <= end && !destroyed; i++) {
                String host = subnet + i;
                // La detección consulta la API, que es el servicio que realmente necesita la app.
                ServerLocation server = findServerAtHost(host, timeoutMsPerHost);
                if (server != null) {
                    return server;
                }
            }
        }
        return null;
    }

    // ---- Control de sonido por “pantalla activa” + MODO TODOS ----
    private void verificarPantallaYControlarSonido(Context context) {
        String url = buildApiUrl(ip, "/get_pantalla.php");
        Log.d("PantallaCheck", "GET: " + url);

        RequestQueue queue = getRequestQueue(context);
        StringRequest request = new StringRequest(
                Request.Method.GET,
                url,
                response -> {
                    Log.d("PantallaCheck", "Respuesta: " + response);
                    try {
                        JSONObject json = new JSONObject(response);
                        marcarServidorConectado(context);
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
                        marcarServidorDesconectado(context);
                    }
                },
                error -> {
                    Log.e("PantallaCheck", "HTTP error: " + error);
                    marcarServidorDesconectado(context);
                });
        request.setTag(TAG);
        queue.add(request);
    }

    private void marcarServidorConectado(Context context) {
        fallosApiConsecutivos = 0;
        boolean estabaOffline = !servidorConectado;
        servidorConectado = true;
        handler.removeCallbacks(reconectarRunnable);
        detenerAudioOffline(context);

        if (estabaOffline) {
            Log.i(TAG, "Servidor reconectado automáticamente: " + ip + ":" + puertoServidor);
        }
    }

    private void marcarServidorDesconectado(Context context) {
        fallosApiConsecutivos++;
        if (fallosApiConsecutivos < FALLOS_OFFLINE) return;

        if (servidorConectado) {
            Log.w(TAG, "Servidor desconectado. Continúa reproducción local y comienza modo offline.");
        }
        servidorConectado = false;
        silenciarSonido(context);
        iniciarAudioOffline(context);
        programarReconectar();
    }

    private void iniciarAudioOffline(Context context) {
        if (destroyed || servidorConectado || offlineAudioActivo) return;

        offlineAudioActivo = true;
        programarSiguienteAudioOffline(context, OFFLINE_AUDIO_INTERVAL_MS);
        Log.i(TAG, "Modo offline activo: audio durante 30 segundos cada 3 minutos.");
    }

    private void programarSiguienteAudioOffline(Context context, long delayMs) {
        if (destroyed || servidorConectado || !offlineAudioActivo) return;

        offlineAudioInicioRunnable = () -> {
            if (destroyed || servidorConectado || !offlineAudioActivo) return;

            offlineAudioReproduciendo = true;
            activarSonido(context);
            offlineAudioFinRunnable = () -> {
                offlineAudioReproduciendo = false;
                if (!destroyed && !servidorConectado && offlineAudioActivo) {
                    silenciarSonido(context);
                    programarSiguienteAudioOffline(context, OFFLINE_AUDIO_INTERVAL_MS);
                }
            };
            handler.postDelayed(offlineAudioFinRunnable, OFFLINE_AUDIO_DURATION_MS);
        };
        handler.postDelayed(offlineAudioInicioRunnable, delayMs);
    }

    private void detenerAudioOffline(Context context) {
        offlineAudioActivo = false;
        if (offlineAudioInicioRunnable != null) {
            handler.removeCallbacks(offlineAudioInicioRunnable);
            offlineAudioInicioRunnable = null;
        }
        if (offlineAudioFinRunnable != null) {
            handler.removeCallbacks(offlineAudioFinRunnable);
            offlineAudioFinRunnable = null;
        }
        if (offlineAudioReproduciendo) {
            offlineAudioReproduciendo = false;
            silenciarSonido(context);
        }
    }

    // Programa el encendido progresivo (según numeroPantalla) y fade-in local
    private void armAllMode(Context context) {
        allModeArmed = true;
        allModeRunning = false;

        int order = Math.max(1, Math.min(numeroPantalla, TOTAL_SCREENS));
        long offsetMs = Math.round((order - 1) * (ALL_ON_TOTAL_MS / (double) TOTAL_SCREENS));

        Log.i(TAG, "Armando modo TODOS. numeroPantalla=" + numeroPantalla +
                " offsetMs=" + offsetMs + "ms");

        // Asegurar silenciado antes del fade
        silenciarSonido(context);

        allModeStartRunnable = new Runnable() {
            @Override
            public void run() {
                if (destroyed) return;
                allModeRunning = true;
                Log.i(TAG, "Iniciando FADE modo TODOS en pantalla " + numeroPantalla);
                startFadeToHalfVolume(context, FADE_DURATION_MS, FADE_STEP_MS);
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
        final int target = Math.max(1, max ); // volumen destino (mitad)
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
        Log.d("AUDIO_CONTROL", "Activando sonido (volumen máximo)...");
        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            if (fadeRunnable != null) handler.removeCallbacks(fadeRunnable);
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            am.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
            am.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0);
        }
    }

    private void silenciarSonido(Context context) {
        Log.d("AUDIO_CONTROL", "Silenciando sonido...");
        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            if (fadeRunnable != null) handler.removeCallbacks(fadeRunnable);
            am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
        }
    }

    // ---- (Conservado) Buscar .mp4 y reproducir aleatorio desde servidor ----
    // *Lo dejamos por compatibilidad, pero ya NO se usa para no saturar el server.*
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
        String url = buildApiUrl(ip, "/update_acceso.php");

        RequestQueue queue = getRequestQueue(context);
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
        request.setTag(TAG);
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
    protected void onStop() {
        super.onStop();
        if (player != null) {
            player.pause();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        destroyed = true;
        detenerVigilanciaRed();
        if (requestQueue != null) {
            requestQueue.cancelAll(TAG);
        }
        handler.removeCallbacksAndMessages(null);
        if (player != null) {
            player.release();
            player = null;
        }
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
                        // Ahora encadenamos desde LOCAL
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

            if (!servidorConectado) {
                intentarReproLocalSiHay();
            }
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

    // =================== NUEVO: Descarga local + reproducción local ===================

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
                // 1) Obtener el listado probando el puerto detectado y el alternativo.
                VideoListing listing = cargarListadoVideos();
                this.baseUrl = listing.baseUrl;
                List<String> urls = listing.urls;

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

                // Solo limpia archivos antiguos cuando todos los videos remotos
                // fueron confirmados; así una falla temporal no borra la caché útil.
                if (okCount == urls.size()) {
                    limpiarVideosObsoletos(urls);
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
                            // Si no está reproduciendo, arrancamos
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

    private VideoListing cargarListadoVideos() throws Exception {
        List<Integer> puertos = new ArrayList<>();
        puertos.add(puertoServidor);
        for (int port : PUERTOS) {
            if (!puertos.contains(port)) puertos.add(port);
        }

        Exception ultimoError = null;
        for (int port : puertos) {
            String candidateBaseUrl = buildUrl(ip, port, PATH_VIDEOS);
            try {
                Document doc = Jsoup.connect(candidateBaseUrl)
                        .timeout(8000)
                        .userAgent("Mozilla/5.0")
                        .get();

                List<String> urls = new ArrayList<>();
                for (Element link : doc.select("a[href]")) {
                    String href = link.absUrl("href");
                    if (href.isEmpty()) href = link.attr("href");
                    if (href.isEmpty()) continue;

                    String lowerHref = href.toLowerCase();
                    int queryStart = lowerHref.indexOf('?');
                    if (queryStart >= 0) lowerHref = lowerHref.substring(0, queryStart);
                    if (!lowerHref.endsWith(".mp4")) continue;

                    if (!href.startsWith("http")) {
                        href = candidateBaseUrl + href;
                    }
                    urls.add(href);
                }

                if (!urls.isEmpty()) {
                    Log.i(TAG, "Listado de videos encontrado en " + candidateBaseUrl + " (" + urls.size() + ")");
                    return new VideoListing(candidateBaseUrl, urls);
                }
                ultimoError = new IOException("La carpeta no contiene enlaces MP4: " + candidateBaseUrl);
            } catch (Exception e) {
                ultimoError = e;
                Log.w(TAG, "No se pudo leer " + candidateBaseUrl + ": " + e.getMessage());
            }
        }

        if (ultimoError != null) throw ultimoError;
        throw new IOException("No se pudo encontrar la carpeta de videos");
    }

    private void limpiarVideosObsoletos(List<String> urlsRemotas) {
        if (videosDir == null) return;

        Set<String> nombresRemotos = new HashSet<>();
        for (String url : urlsRemotas) {
            String nombre = Uri.parse(url).getLastPathSegment();
            if (nombre != null && !nombre.trim().isEmpty()) {
                nombresRemotos.add(nombre.toLowerCase());
            }
        }

        File[] archivosLocales = videosDir.listFiles(file ->
                file.isFile() && file.getName().toLowerCase().matches(".*\\.(mp4|mkv|mov|avi)$")
        );
        if (archivosLocales == null) return;

        for (File archivo : archivosLocales) {
            String nombreLocal = archivo.getName().toLowerCase();
            if (!nombresRemotos.contains(nombreLocal) && !esArchivoEnReproduccion(archivo)) {
                if (archivo.delete()) {
                    Log.i(TAG, "Eliminado video obsoleto: " + archivo.getName());
                }
            }
        }
    }

    private boolean esArchivoEnReproduccion(File archivo) {
        if (player == null || player.getCurrentMediaItem() == null ||
                player.getCurrentMediaItem().localConfiguration == null) {
            return false;
        }

        String path = player.getCurrentMediaItem().localConfiguration.uri.getPath();
        return path != null && new File(path).getAbsolutePath().equals(archivo.getAbsolutePath());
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
            // limpia archivo vacío
            try {
                String nombre = Uri.parse(urlStr).getLastPathSegment();
                if (nombre != null) {
                    File incompleto = new File(dir, nombre);
                    if (incompleto.exists() && incompleto.length() == 0) {
                        // borrar si quedó vacío
                        // si quedó parcialmente >0, podrías conservar para intento de "resume" básico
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

        // si aún no hay catálogo, reintenta luego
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
        // Carpeta donde guardas los videos descargados
        videosDir = new File(getExternalFilesDir(null), "videos_kiosco");

        File[] list = (videosDir != null) ? videosDir.listFiles(
                f -> f.isFile() && f.getName().toLowerCase().matches(".*\\.(mp4|mkv|mov|avi)$")
        ) : null;

        if (list != null && list.length > 0) {
            // Prepara catálogo y arranca handlers si aún no están
            refrescarCatalogoLocal();
            startHandlersAndPlaybackOnce();   // no hace nada si ya estaba iniciado
            reproducirSiguienteLocal();
            Log.i(TAG, "Sin servidor. Reproduciendo videos guardados.");
        } else {
            Log.w(TAG, "No se encontró servidor ni videos locales.");
        }
    }

}
