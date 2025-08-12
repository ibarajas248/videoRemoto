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
import androidx.media3.common.PlaybackException;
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


    private String ip="192.168.0.100";


    //private final String baseUrl = "http://"+ip+":8080/Fit/";
   //private final String baseUrl = "http://"+ip+":8080/AestheticFood/";
    private final String baseUrl = "http://"+ip+":8080/Perfectbody/";


    private Handler handler = new Handler();
    private final int intervalo = 10000;

    private Random random = new Random();
    private int numPantalla;


    private int numeroPantalla=3;

    private Runnable cambiarPantalla = new Runnable() {
        @Override
        public void run() {
            numPantalla = random.nextInt(12) + 1;
            System.out.println("Nuevo valor: " + numPantalla);
            actualizarValor(VideoActivity.this, "pantalla", String.valueOf(numPantalla));
            if (numeroPantalla==12){
                handler.postDelayed(this, 300000);

            }else{
                handler.postDelayed(this, 30000); // Repetir cada 30 seg
            }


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






        buscarYReproducirVideoAleatorio(baseUrl);



    }


    private void verificarPantallaYControlarSonido(Context context) {
        String url = "http://"+ip+"/get_pantalla.php";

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
                        } else if (valor != null && Integer.parseInt(valor) == 12){
                            activarSonido(context);

                        }else {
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
    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(cambiarPantalla);
        handler.removeCallbacks(verificarRunnable);
        if (player != null) player.release();
    }
    private void buscarYReproducirVideoAleatorio(String baseUrl) {
        new Thread(() -> {
            try {
                Document doc = Jsoup.connect(baseUrl).timeout(5000).get();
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
                        handler.postDelayed(() -> buscarYReproducirVideoAleatorio(baseUrl), 10000);
                    });

                }

            } catch (Exception e) {
                e.printStackTrace();
                runOnUiThread(() -> {
                    Toast.makeText(this, "Error al cargar videos. Reintentando...", Toast.LENGTH_SHORT).show();
                    handler.postDelayed(() -> buscarYReproducirVideoAleatorio(baseUrl), 10000);
                });
            }
        }).start();
    }

    public void actualizarValor(Context context, String tipo, String valor) {
        String url = "http://"+ip+"/update_acceso.php";// Cambia la IP y ruta si es necesario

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
                    buscarYReproducirVideoAleatorio(baseUrl);
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                Log.e(TAG, "Error de reproducción: " + error.getMessage());
                // Evita reproducir el mismo video defectuoso
                handler.postDelayed(() -> buscarYReproducirVideoAleatorio(baseUrl), 5000);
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



}
