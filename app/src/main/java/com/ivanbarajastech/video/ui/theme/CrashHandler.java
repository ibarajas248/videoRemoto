package com.ivanbarajastech.video.ui.theme;



import android.content.Context;
import android.content.Intent;

/**
 * Clase CrashHandler
 * Se encarga de "atrapar" cualquier excepción no controlada en la app
 * y reiniciar la actividad principal (VideoActivity).
 */
public class CrashHandler implements Thread.UncaughtExceptionHandler {

    private final Context context;

    public CrashHandler(Context context) {
        // Guardamos el contexto de aplicación para poder lanzar el intent incluso tras un crash
        this.context = context.getApplicationContext();
    }

    @Override
    public void uncaughtException(Thread t, Throwable e) {
        // Reinicia la app en caso de crash
        Intent intent = new Intent(context, com.ivanbarajastech.video.ui.theme.VideoActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        context.startActivity(intent);


        // Mata el proceso actual (para reiniciar limpio)
        android.os.Process.killProcess(android.os.Process.myPid());
        System.exit(1);
    }
}
