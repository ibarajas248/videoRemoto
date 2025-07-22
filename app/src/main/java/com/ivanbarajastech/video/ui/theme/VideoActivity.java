package com.ivanbarajastech.video.ui.theme;

import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.widget.VideoView;
import android.widget.MediaController;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;
import com.android.volley.Request;
import com.android.volley.RequestQueue;
import com.android.volley.toolbox.JsonObjectRequest;
import com.android.volley.toolbox.StringRequest;
import com.android.volley.toolbox.Volley;
import com.google.firebase.storage.FirebaseStorage;
import com.google.firebase.storage.StorageReference;
import com.ivanbarajastech.video.R;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
public class VideoActivity extends AppCompatActivity {

    private VideoView videoView;
    private ExoPlayer player;
    private PlayerView playerView;
    private final FirebaseStorage storage = FirebaseStorage.getInstance();
    private static final String TAG = "VideoActivity";
    private final String baseUrl = "http://192.168.0.3:8080/";


    private Handler handler = new Handler();
    private final int intervalo = 10000; // 2 minutos

    private Random random = new Random();
    private int numPantalla;


    private int numeroPantalla=1;

    private Runnable cambiarPantalla = new Runnable() {
        @Override
        public void run() {
            numPantalla = random.nextInt(15) + 1;
            System.out.println("Nuevo valor: " + numPantalla);
            actualizarValor(VideoActivity.this, "pantalla", String.valueOf(numPantalla));
            handler.postDelayed(this, 30000); // Repetir cada 30 seg
        }
    };

    private final Runnable verificarRunnable = new Runnable() {
        @Override
        public void run() {
            verificarPantallaYControlarSonido(getApplicationContext());
            handler.postDelayed(this, intervalo); // vuelve a ejecutar después de 2 min
        }
    };



    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_video2);





        playerView = findViewById(R.id.playerView);

        videoView = findViewById(R.id.videoView);
        videoView.setMediaController(new MediaController(this));


        handler.post(cambiarPantalla);
        handler.post(verificarRunnable);

        // Comienza con intento de reproducir desde Firebase
        //reproducirVideoDesdeFirebase();
        //reproducirVideoDesdeFirebase();
        //reproducirVideoLocal();
        //reproducirVideoDesdeRed();




        buscarYReproducirVideoAleatorio(baseUrl);
        //actualizarValor(VideoActivity.this, "clave_wifi", "12345678");


    }


    private void verificarPantallaYControlarSonido(Context context) {
        String url = "http://192.168.0.3/get_pantalla.php";
        Log.d("PantallaCheck", "Iniciando petición a: " + url);

        RequestQueue queue = Volley.newRequestQueue(context);
        StringRequest request = new StringRequest(Request.Method.GET, url,
                response -> {
                    Log.d("PantallaCheck", "Respuesta del servidor: " + response);
                    try {
                        JSONObject json = new JSONObject(response);
                        String valor = json.getString("valor");
                        Log.d("PantallaCheck", "Valor recibido: " + valor);

                        // Comparar con tu número de pantalla
                        if (valor != null && Integer.parseInt(valor) == numeroPantalla) {
                            Log.d("PantallaCheck", "Coincide con pantalla: " + numeroPantalla);
                            activarSonido(context);
                        } else {
                            Log.d("PantallaCheck", "No coincide. Se silencia.");
                            silenciarSonido(context);
                        }

                    } catch (Exception e) {
                        Log.e("PantallaCheck", "Error al procesar JSON: " + e.getMessage());
                        e.printStackTrace();
                    }
                },
                error -> {
                    Log.e("PantallaCheck", "Error en la petición HTTP: " + error.toString());
                    error.printStackTrace();
                }
        );

        queue.add(request);
    }


    private void activarSonido(Context context) {
        Log.d("AUDIO_CONTROL", "Activando sonido...");
        AudioManager audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audioManager != null) {
            audioManager.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
            int volumen = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2;
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volumen, 0); // 0 = sin mostrar UI
        }
    }

    private void silenciarSonido(Context context) {
        Log.d("AUDIO_CONTROL", "Silenciando sonido...");
        AudioManager audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audioManager != null) {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0); // 0 = sin mostrar UI
        }
    }

    private void buscarYReproducirVideoAleatorio(String baseUrl) {
        new Thread(() -> {
            try {
                Document doc = Jsoup.connect(baseUrl).get();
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
                    runOnUiThread(() ->
                            Toast.makeText(this, "No se encontraron videos .mp4", Toast.LENGTH_LONG).show()
                    );
                }

            } catch (Exception e) {
                e.printStackTrace();
                runOnUiThread(() ->
                        Toast.makeText(this, "Error al cargar videos", Toast.LENGTH_LONG).show()
                );
            }
        }).start();
    }

    public void actualizarValor(Context context, String tipo, String valor) {
        String url = "http://192.168.0.3/update_acceso.php";// Cambia la IP y ruta si es necesario

        RequestQueue queue = Volley.newRequestQueue(context);

        JSONObject jsonBody = new JSONObject();
        try {
            jsonBody.put("tipo", tipo);
            jsonBody.put("valor", valor);
        } catch (JSONException e) {
            e.printStackTrace();
        }

        JsonObjectRequest request = new JsonObjectRequest(
                Request.Method.POST,
                url,
                jsonBody,
                response -> {
                    // Éxito
                    Log.d("RESPUESTA", response.toString());
                    //Toast.makeText(context, "Actualizado correctamente", Toast.LENGTH_SHORT).show();
                },
                error -> {
                    // Error
                    Log.e("ERROR_RESPUESTA", error.toString());
                   // Toast.makeText(context, "Error al actualizar", Toast.LENGTH_SHORT).show();
                }
        );

        queue.add(request);
    }


    private void reproducirVideoDesdeFirebase() {
        StorageReference listaRef = storage.getReference().child("videos");
        listaRef.listAll().addOnSuccessListener(listResult -> {
            List<StorageReference> items = listResult.getItems();
            if (!items.isEmpty()) {
                Collections.shuffle(items);
                StorageReference videoRef = items.get(0);
                videoRef.getDownloadUrl().addOnSuccessListener(this::iniciarReproduccion)
                        .addOnFailureListener(error -> {
                            Log.e(TAG, "Error al obtener URL de video", error);
                            buscarYReproducirVideoAleatorio(baseUrl);
                        });
            } else {
                Log.w(TAG, "No hay videos en Firebase");
                buscarYReproducirVideoAleatorio(baseUrl);
            }
        }).addOnFailureListener(e -> {
            Log.e(TAG, "Error al listar archivos en Firebase", e);
            buscarYReproducirVideoAleatorio(baseUrl);
        });
    }

    private void reproducirVideoLocal() {
        List<File> videosLocales = buscarVideosEnUsb();
        if (!videosLocales.isEmpty()) {
            File video = videosLocales.get(new Random().nextInt(videosLocales.size()));
            iniciarReproduccion(Uri.fromFile(video));
        } else {
            Log.e(TAG, "No se encontraron videos locales.");
        }
    }

    private void playVideo(String videoUrl) {
        if (player != null) {
            player.release();  // Libera el anterior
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
                    Log.i(TAG, "Video finalizado. Reproduciendo otro...");
                    buscarYReproducirVideoAleatorio(baseUrl);
                }
            }
        });
    }


    @Override
    protected void onStop() {
        super.onStop();
        if (player != null) {
            player.release();
        }
    }
    private void reproducirVideoDesdeRed() {
        String baseUrl = "http://192.168.0.3:8080/";

        new Thread(() -> {
            try {
                Log.d("VIDEO_DEBUG", "Conectando a: " + baseUrl);

                Connection connection = Jsoup.connect(baseUrl)
                        .userAgent("Mozilla/5.0")
                        .timeout(5000);

                Document doc = connection.get();
                Log.d("VIDEO_DEBUG", "Documento HTML descargado correctamente");

                Elements links = doc.select("a[href$=.mp4]");
                List<String> listaVideos = new ArrayList<>();

                for (Element link : links) {
                    String videoUrl = link.absUrl("href");
                    Log.d("VIDEO_DEBUG", "Encontrado: " + videoUrl);

                    if (videoUrl.startsWith("http")) {
                        listaVideos.add(videoUrl);
                    }
                }

                Log.d("VIDEO_DEBUG", "Total de videos encontrados: " + listaVideos.size());

                if (!listaVideos.isEmpty()) {
                    String videoUrl = listaVideos.get(new Random().nextInt(listaVideos.size()));
                    Log.d("VIDEO_DEBUG", "Seleccionado para reproducir: " + videoUrl);

                    runOnUiThread(() -> {
                        Toast.makeText(this, "Reproduciendo: " + videoUrl, Toast.LENGTH_SHORT).show();
                        iniciarReproduccion(Uri.parse(videoUrl));
                    });
                } else {
                    Log.d("VIDEO_DEBUG", "No se encontraron archivos .mp4 en el servidor");
                    runOnUiThread(() -> Toast.makeText(this, "No se encontraron videos .mp4", Toast.LENGTH_LONG).show());
                }

            } catch (Exception e) {
                Log.e("VIDEO_DEBUG", "Error accediendo al servidor", e);
                runOnUiThread(() -> Toast.makeText(this, "Error: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }





    private List<File> buscarVideosEnUsb() {
        List<File> archivosVideo = new ArrayList<>();
        File storageRoot = new File("/storage");

        File[] posiblesUnidades = storageRoot.listFiles(file ->
                file.isDirectory() &&
                        file.canRead() &&
                        !file.getAbsolutePath().contains("emulated") &&
                        !file.getAbsolutePath().contains("self")
        );

        if (posiblesUnidades != null) {
            for (File unidad : posiblesUnidades) {
                Log.i(TAG, "Posible USB detectado: " + unidad.getAbsolutePath());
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

        File[] files = dir.listFiles(file ->
                !file.isHidden() && file.canRead()
        );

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


    private void iniciarReproduccion(Uri uri) {
        videoView.setVideoURI(uri);
        videoView.setOnCompletionListener(mp -> {
            Log.i(TAG, "Video finalizado. Reproduciendo siguiente...");
            reproducirVideoLocal();  // puedes cambiar a reproducirVideoDesdeFirebase() si prefieres seguir online
        });
        videoView.start();
    }
}
