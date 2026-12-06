package it.falleti.ccremote;

import android.app.Application;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Salva lo stack trace di ogni crash in files/crash.txt: MainActivity lo mostra al riavvio. */
public class App extends Application {

    static File crashFile(android.content.Context c) {
        return new File(c.getFilesDir(), "crash.txt");
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                StringWriter sw = new StringWriter();
                PrintWriter pw = new PrintWriter(sw);
                pw.println(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ITALY).format(new Date()));
                pw.println("App " + BuildConfigInfo.version(this) + " | " + Build.MANUFACTURER + " " + Build.MODEL
                        + " | Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
                pw.println("Thread: " + t.getName());
                e.printStackTrace(pw);
                pw.flush();
                try (FileOutputStream out = new FileOutputStream(crashFile(this))) {
                    out.write(sw.toString().getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {
            }
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    static final class BuildConfigInfo {
        static String version(android.content.Context c) {
            try {
                return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            } catch (Exception e) {
                return "?";
            }
        }
    }
}
