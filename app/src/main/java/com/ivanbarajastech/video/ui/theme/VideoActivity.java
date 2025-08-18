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

import java.io.File;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * VideoActivity:
 * - Reproduce videos .mp4 de un directorio HTTP en modo kiosco (sin controles).
 * - Detecta automáticamente la IP del servidor en el rango 192.168.0.1-100.
 * - Si no encuentra, permite ingresar la IP manualmente por diálogo.
 * - Controla el audio según "pantalla activa" vía HTTP.
 */
public class VideoActivity extends AppCompatActivity {

    private static final String TAG = "VideoActivity";

    // ---- Reproductor ----
    private ExoPlayer player;
    private PlayerView playerView;

    // ---- Subred / server ----
    private static final String SUBRED = "192.168.0.";
    private static final int PUERTO = 8080;
    //private static final String PATH_VIDEOS = "/Perfectbody/"; // ruta de la carpeta donde están los .mp4



    //private static final String PATH_VIDEOS = "/Apartheidfood/";
    //private static final String PATH_VIDEOS = "/Atentados de falsa bandera/";
    //private static final String PATH_VIDEOS = "/Badboys/";
    //private static final String PATH_VIDEOS = "/Banquetesvsbasuras/";
    private static final String PATH_VIDEOS = "/Beauty/";
    //private static final String PATH_VIDEOS = "/Beauty for beauties/";

    // IP actual (solo host), por defecto la que tenías:
    private String ip = "192.168.0.101";
    // URL base actual (incluye host:puerto y path de videos)
    private String baseUrl = "http://" + SUBRED + "101:" + PUERTO + PATH_VIDEOS;

    // ---- Handlers / timers ----
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final int intervaloMs = 10_000;

    // ---- Pantallas / sonido ----
    private final Random random = new Random();
    private int numPantalla;
    private final int numeroPantalla = 6;

    // ---- Estado ----
    private volatile boolean destroyed = false;
    private volatile boolean started = false; // para no arrancar dos veces handlers/playback

    private final Runnable cambiarPantalla = new Runnable() {
        @Override
        public void run() {
            if (destroyed) return;
            numPantalla = random.nextInt(12) + 1;
            Log.d(TAG, "Nuevo valor pantalla: " + numPantalla);
            actualizarValor(VideoActivity.this, "pantalla", String.valueOf(numPantalla));

            if (numeroPantalla == 12) {
                handler.postDelayed(this, 300_000); // 5 min
            } else {
                handler.postDelayed(this, 30_000);  // 30 seg
            }
        }
    };

    private final Runnable verificarRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed) return;
            verificarPantallaYControlarSonido(getApplicationContext());
            handler.postDelayed(this, intervaloMs); // cada 10 seg
        }
    };

    @OptIn(markerClass = UnstableApi.class)
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_video2);

        connectToWifiIfNotConnected();
        playerView = findViewById(R.id.playerView);

        // ---- SIN CONTROLES (video puro) ----
        playerView.setUseController(false);
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER);
        playerView.setKeepScreenOn(true);
        // consumir toques para que jamás muestre UI
        playerView.setOnTouchListener((v, e) -> true);

        enableImmersiveMode();

        // 1) Intentar con la IP por defecto (192.168.0.101)
        // 2) Si no responde, escanear 192.168.0.1..100
        // 3) Si tampoco, pedir IP manual
        ensureBaseUrlThenStart();
    }

    // ---- Flujo de arranque seguro ----
    private void ensureBaseUrlThenStart() {
        new Thread(() -> {
            if (destroyed) return;

            // Paso 1: probar la actual (por defecto 192.168.0.101)
            if (checkUrlReachable(baseUrl, 2000)) {
                Log.i(TAG, "Servidor encontrado en IP por defecto: " + ip + " -> " + baseUrl);
                runOnUiThread(this::startHandlersAndPlaybackOnce);
                return;
            }

            // Paso 2: escanear 1..100
            String foundIp = scanForServer(1, 100, 1200);
            if (foundIp != null) {
                ip = foundIp; // solo host
                baseUrl = "http://" + ip + ":" + PUERTO + PATH_VIDEOS;
                Log.i(TAG, "Servidor detectado automáticamente: " + ip + " -> " + baseUrl);
                runOnUiThread(this::startHandlersAndPlaybackOnce);
                return;
            }

            // Paso 3: pedir IP manual
            runOnUiThread(this::showManualIpDialog);
        }).start();
    }

    private void startHandlersAndPlaybackOnce() {
        if (started || destroyed) return;
        started = true;
        handler.post(cambiarPantalla);
        handler.post(verificarRunnable);
        buscarYReproducirVideoAleatorio(baseUrl);
    }

    // ---- Modo inmersivo (oculta status/navigation bars) ----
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

    // ---- Chequeo de disponibilidad de URL ----
    private boolean checkUrlReachable(String url, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(url);
            conn = (HttpURLConnection) u.openConnection();
            conn.setRequestMethod("GET"); // HEAD podría bastar, pero algunos servidores no lo soportan bien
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
        NetworkInfo activeNetwork = cm.getActiveNetworkInfo();

        if (activeNetwork != null && activeNetwork.isConnected() && activeNetwork.getType() == ConnectivityManager.TYPE_WIFI) {
            Log.i(TAG, "Ya está conectado a Wi-Fi");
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
            if (!wifiManager.isWifiEnabled()) {
                wifiManager.setWifiEnabled(true);
            }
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


    // Escanea SUBRED.1..max (incluye)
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

    // ---- Diálogo para IP manual ----
    private void showManualIpDialog() {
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
                .setTitle("Ingresar IP manual")
                .setMessage("No se encontró el servidor en la red.\nIngresa los últimos dígitos de la IP (1-254). Ej: '50' para " + SUBRED + "50")
                .setView(container)
                .setCancelable(false)
                .setPositiveButton("Probar", null)
                .setNegativeButton("Cancelar", (d, w) -> {
                    Toast.makeText(this, "Sin servidor. No se puede reproducir.", Toast.LENGTH_LONG).show();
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
                            Toast.makeText(this, "Servidor: " + ip, Toast.LENGTH_SHORT).show();
                            dialog.dismiss();
                            startHandlersAndPlaybackOnce();
                        } else {
                            Toast.makeText(this, "No responde: " + url, Toast.LENGTH_SHORT).show();
                        }
                    });
                }).start();
            });
        });

        dialog.show();
    }

    // ---- Control de sonido por “pantalla activa” ----
    private void verificarPantallaYControlarSonido(Context context) {
        // NOTA: según tu código original, estos endpoints NO usan puerto.
        // Si en tu entorno SÍ usan puerto, cambia a "http://" + ip + ":" + PUERTO + "/get_pantalla.php"
        String url = "http://" + ip + "/get_pantalla.php";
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

                        if (valor != null) {
                            int v = Integer.parseInt(valor);
                            if (v == numeroPantalla || v == 12) {
                                activarSonido(context);
                            } else {
                                silenciarSonido(context);
                            }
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

    private void activarSonido(Context context) {
        Log.d("AUDIO_CONTROL", "Activando sonido...");
        AudioManager audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audioManager != null) {
            audioManager.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
            int volumen = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2;
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volumen, 0);
        }
    }

    private void silenciarSonido(Context context) {
        Log.d("AUDIO_CONTROL", "Silenciando sonido...");
        AudioManager audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audioManager != null) {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
        }
    }

    // ---- Buscar .mp4 y reproducir aleatorio ----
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
        // igual que arriba: cambia si tu endpoint usa puerto
        String url = "http://" + ip + "/update_acceso.php";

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
        if (player != null) {
            player.release();
        }
        player = new ExoPlayer.Builder(this).build();
        playerView.setPlayer(player);

        MediaItem mediaItem = MediaItem.fromUri(Uri.parse(videoUrl));
        player.setMediaItem(mediaItem);
        player.prepare();
        player.play();

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_ENDED) {
                    buscarYReproducirVideoAleatorio(baseUrl);
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                Log.e(TAG, "Error de reproducción: " + error.getMessage());
                handler.postDelayed(() -> buscarYReproducirVideoAleatorio(baseUrl), 5_000);
            }
        });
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
        handler.removeCallbacks(cambiarPantalla);
        handler.removeCallbacks(verificarRunnable);
        if (player != null) {
            player.release();
            player = null;
        }
    }

    // ---- Búsqueda de videos en USB (si la necesitas) ----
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
}
