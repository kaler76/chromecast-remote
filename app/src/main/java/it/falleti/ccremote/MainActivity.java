package it.falleti.ccremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.SSLContext;

import it.falleti.ccremote.core.CertManager;
import it.falleti.ccremote.core.Keys;
import it.falleti.ccremote.core.PairingClient;
import it.falleti.ccremote.core.RemoteClient;

public class MainActivity extends Activity implements RemoteClient.Listener {

    private static final String SERVICE_TYPE = "_androidtvremote2._tcp.";
    private static final String PREFS = "remote", KEY_HOST = "host", KEY_NAME = "name";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    private SharedPreferences prefs;
    private CertManager certs;
    private RemoteClient remote;
    private boolean started;
    private boolean pairingInProgress;
    private boolean crashReportOpen;

    private TextView status, detail, volume;
    private View power;

    // Discovery
    private NsdManager nsd;
    private NsdManager.DiscoveryListener discovery;
    private final ArrayDeque<NsdServiceInfo> resolveQueue = new ArrayDeque<>();
    private boolean resolving;
    private final List<String[]> found = new ArrayList<>(); // {nome, ip}
    private ArrayAdapter<String> foundAdapter;

    private final Runnable reconnect = this::connect;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        certs = new CertManager(new File(getFilesDir(), "client.p12"));
        nsd = (NsdManager) getSystemService(Context.NSD_SERVICE);

        status = findViewById(R.id.status);
        detail = findViewById(R.id.detail);
        volume = findViewById(R.id.volume);
        power = findViewById(R.id.btn_power);

        findViewById(R.id.status_box).setOnClickListener(v -> chooseTv());

        bindKey(R.id.btn_power, Keys.POWER, false);
        bindKey(R.id.btn_input, Keys.TV_INPUT, false);
        bindKey(R.id.btn_settings, Keys.SETTINGS, false);
        bindKey(R.id.btn_up, Keys.DPAD_UP, true);
        bindKey(R.id.btn_down, Keys.DPAD_DOWN, true);
        bindKey(R.id.btn_left, Keys.DPAD_LEFT, true);
        bindKey(R.id.btn_right, Keys.DPAD_RIGHT, true);
        bindKey(R.id.btn_ok, Keys.DPAD_CENTER, false);
        bindKey(R.id.btn_back, Keys.BACK, false);
        bindKey(R.id.btn_home, Keys.HOME, false);
        bindKey(R.id.btn_mute, Keys.VOLUME_MUTE, false);
        bindKey(R.id.btn_vol_down, Keys.VOLUME_DOWN, true);
        bindKey(R.id.btn_vol_up, Keys.VOLUME_UP, true);
        bindKey(R.id.btn_rew, Keys.MEDIA_REWIND, true);
        bindKey(R.id.btn_play, Keys.MEDIA_PLAY_PAUSE, false);
        bindKey(R.id.btn_ff, Keys.MEDIA_FAST_FORWARD, true);
        bindKey(R.id.btn_assistant, Keys.ASSIST, false);

        bindApp(R.id.app_youtube, "https://www.youtube.com");
        bindApp(R.id.app_netflix, "https://www.netflix.com/title");
        bindApp(R.id.app_prime, "https://app.primevideo.com");
        bindApp(R.id.app_disney, "https://www.disneyplus.com");

        findViewById(R.id.btn_keyboard).setOnClickListener(v -> showKeyboard());

        setConnected(false);
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        if (showCrashReport()) return;
        if (host() == null) {
            status.setText(R.string.tap_to_choose);
            chooseTv();
        } else {
            connect();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        ui.removeCallbacks(reconnect);
        disconnect();
        stopDiscovery();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        bg.shutdownNow();
    }

    // ------------------------------------------------------------------ connessione

    private String host() {
        return prefs.getString(KEY_HOST, null);
    }

    private void connect() {
        ui.removeCallbacks(reconnect);
        String host = host();
        if (host == null || !started || pairingInProgress) return;
        disconnect();
        status.setText(getString(R.string.connecting, prefs.getString(KEY_NAME, host)));
        bg.execute(() -> {
            try {
                SSLContext ctx = certs.sslContext();
                ui.post(() -> {
                    if (!started || !host.equals(host())) return;
                    remote = new RemoteClient(ctx, host, Build.MODEL, Build.MANUFACTURER, this);
                    remote.connect();
                });
            } catch (Exception e) {
                ui.post(() -> status.setText(getString(R.string.error, e.getMessage())));
            }
        });
    }

    private void disconnect() {
        if (remote != null) {
            remote.close();
            remote = null;
        }
        setConnected(false);
    }

    private void setConnected(boolean c) {
        float a = c ? 1f : 0.45f;
        int[] ids = {R.id.controls};
        for (int id : ids) findViewById(id).setAlpha(a);
        if (!c) {
            volume.setText("");
            detail.setText("");
        }
    }

    // RemoteClient.Listener (thread di rete) ------------------------------------

    @Override
    public void onConnected(String vendor, String model) {
        ui.post(() -> {
            String name = prefs.getString(KEY_NAME, host());
            status.setText(getString(R.string.connected, name));
            detail.setText((vendor + " " + model).trim());
            setConnected(true);
        });
    }

    @Override
    public void onPairingRequired() {
        ui.post(() -> {
            remote = null;
            setConnected(false);
            if (started) startPairing();
        });
    }

    @Override
    public void onDisconnected(String reason) {
        ui.post(() -> {
            remote = null;
            setConnected(false);
            if (!started) return;
            status.setText(getString(R.string.disconnected, reason));
            ui.postDelayed(reconnect, 3000);
        });
    }

    @Override
    public void onPowerState(boolean on) {
        ui.post(() -> power.setSelected(on));
    }

    @Override
    public void onVolume(int level, int max, boolean muted) {
        ui.post(() -> volume.setText(muted ? getString(R.string.muted)
                : String.format(Locale.ITALY, "%d / %d", level, max)));
    }

    @Override
    public void onCurrentApp(String packageName) {
        ui.post(() -> detail.setText(packageName));
    }

    // ------------------------------------------------------------------ pairing

    private void startPairing() {
        if (pairingInProgress) return;
        pairingInProgress = true;
        String host = host();
        status.setText(R.string.pairing_start);
        bg.execute(() -> {
            PairingClient pc = null;
            try {
                pc = new PairingClient(certs.sslContext(), certs.certificate());
                pc.start(host, Build.MODEL);
                PairingClient ready = pc;
                ui.post(() -> {
                    if (alive()) askCode(ready);
                    else bg.execute(ready::close);
                });
            } catch (Exception e) {
                if (pc != null) pc.close();
                ui.post(() -> {
                    pairingInProgress = false;
                    status.setText(getString(R.string.pairing_failed, e.getMessage()));
                });
            }
        });
    }

    private void askCode(PairingClient pc) {
        EditText input = new EditText(this);
        input.setHint(R.string.code_hint);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6), new InputFilter.AllCaps()});
        input.setGravity(Gravity.CENTER);
        input.setTextSize(28);
        input.setLetterSpacing(0.3f);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        box.addView(input, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(R.string.pairing_title)
                .setMessage(R.string.pairing_message)
                .setView(box)
                .setCancelable(false)
                .setPositiveButton(R.string.pair, null)
                .setNegativeButton(android.R.string.cancel, (dlg, w) -> {
                    bg.execute(pc::close);
                    pairingInProgress = false;
                    status.setText(R.string.pairing_cancelled);
                })
                .create();
        d.setOnShowListener(x -> {
            Button ok = d.getButton(AlertDialog.BUTTON_POSITIVE);
            View.OnClickListener submit = v -> {
                String code = input.getText().toString();
                ok.setEnabled(false);
                bg.execute(() -> {
                    try {
                        pc.finish(code);
                        ui.post(() -> {
                            d.dismiss();
                            pairingInProgress = false;
                            toast(getString(R.string.paired));
                            connect();
                        });
                    } catch (PairingClient.PairingException e) {
                        ui.post(() -> {
                            if (e.badCode) {
                                input.setError(e.getMessage());
                                ok.setEnabled(true);
                            } else {
                                d.dismiss();
                                pairingInProgress = false;
                                status.setText(getString(R.string.pairing_failed, e.getMessage()));
                            }
                        });
                    } catch (Exception e) {
                        pc.close();
                        ui.post(() -> {
                            d.dismiss();
                            pairingInProgress = false;
                            status.setText(getString(R.string.pairing_failed, e.getMessage()));
                        });
                    }
                });
            };
            ok.setOnClickListener(submit);
            input.setOnEditorActionListener((tv, actionId, ev) -> {
                if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_NULL) {
                    if (ok.isEnabled()) submit.onClick(ok);
                    return true;
                }
                return false;
            });
        });
        if (alive()) d.show();
        input.requestFocus();
    }

    // ------------------------------------------------------------------ scelta TV

    private void chooseTv() {
        found.clear();
        foundAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>());
        refreshFoundList();

        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(R.string.choose_tv)
                .setAdapter(foundAdapter, (dlg, which) -> {
                    if (which < found.size()) {
                        selectTv(found.get(which)[0], found.get(which)[1]);
                    } else if (which == found.size()) {
                        askManualIp();
                    } else {
                        resetPairing();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        d.setOnDismissListener(x -> stopDiscovery());
        if (alive()) d.show();
        startDiscovery();
    }

    private void refreshFoundList() {
        if (foundAdapter == null) return;
        foundAdapter.clear();
        for (String[] f : found) foundAdapter.add(f[0] + "\n" + f[1]);
        foundAdapter.add(getString(R.string.manual_ip));
        foundAdapter.add(getString(R.string.reset_pairing));
        foundAdapter.notifyDataSetChanged();
    }

    private void selectTv(String name, String ip) {
        prefs.edit().putString(KEY_HOST, ip).putString(KEY_NAME, name).apply();
        connect();
    }

    private void askManualIp() {
        EditText input = new EditText(this);
        input.setHint("192.168.1.50");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        String cur = host();
        if (cur != null) input.setText(cur);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        box.addView(input, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        AlertDialog ad = new AlertDialog.Builder(this)
                .setTitle(R.string.manual_ip)
                .setMessage(R.string.manual_ip_message)
                .setView(box)
                .setPositiveButton(android.R.string.ok, (dlg, w) -> {
                    String ip = input.getText().toString().trim();
                    if (!ip.isEmpty()) selectTv(ip, ip);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        if (alive()) ad.show();
    }

    private void resetPairing() {
        AlertDialog ad = new AlertDialog.Builder(this)
                .setTitle(R.string.reset_pairing)
                .setMessage(R.string.reset_pairing_message)
                .setPositiveButton(android.R.string.ok, (dlg, w) -> {
                    disconnect();
                    certs.reset();
                    if (host() != null) startPairing();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        if (alive()) ad.show();
    }

    private void startDiscovery() {
        stopDiscovery();
        discovery = new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String t, int e) {}
            @Override public void onStopDiscoveryFailed(String t, int e) {}
            @Override public void onDiscoveryStarted(String t) {}
            @Override public void onDiscoveryStopped(String t) {}
            @Override public void onServiceLost(NsdServiceInfo s) {}

            @Override
            public void onServiceFound(NsdServiceInfo s) {
                ui.post(() -> {
                    resolveQueue.add(s);
                    resolveNext();
                });
            }
        };
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery);
        } catch (Exception e) {
            discovery = null;
        }
    }

    private void stopDiscovery() {
        if (discovery != null) {
            try {
                nsd.stopServiceDiscovery(discovery);
            } catch (Exception ignored) {
            }
            discovery = null;
        }
        resolveQueue.clear();
    }

    @SuppressWarnings("deprecation")
    private void resolveNext() {
        if (resolving || resolveQueue.isEmpty()) return;
        resolving = true;
        NsdServiceInfo s = resolveQueue.poll();
        nsd.resolveService(s, new NsdManager.ResolveListener() {
            @Override
            public void onResolveFailed(NsdServiceInfo i, int e) {
                ui.post(() -> {
                    resolving = false;
                    resolveNext();
                });
            }

            @Override
            public void onServiceResolved(NsdServiceInfo i) {
                InetAddress a = i.getHost();
                String ip = a == null ? null : a.getHostAddress();
                String name = i.getServiceName();
                ui.post(() -> {
                    resolving = false;
                    if (ip != null) {
                        boolean dup = false;
                        for (String[] f : found) if (f[1].equals(ip)) dup = true;
                        if (!dup) {
                            found.add(new String[]{name, ip});
                            refreshFoundList();
                        }
                    }
                    resolveNext();
                });
            }
        });
    }

    // ------------------------------------------------------------------ tastiera

    private void showKeyboard() {
        if (!ready()) return;
        EditText input = new EditText(this);
        input.setHint(R.string.keyboard_hint);
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.END);
        Button del = new Button(this);
        del.setText(R.string.backspace);
        del.setOnClickListener(v -> sendKey(Keys.DEL));
        Button enter = new Button(this);
        enter.setText(R.string.enter);
        enter.setOnClickListener(v -> sendKey(Keys.ENTER));
        row.addView(del);
        row.addView(enter);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        box.addView(input);
        box.addView(row);

        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(R.string.keyboard)
                .setMessage(R.string.keyboard_message)
                .setView(box)
                .setPositiveButton(R.string.send, null)
                .setNegativeButton(R.string.close, null)
                .create();
        Runnable send = () -> {
            String t = input.getText().toString();
            if (!t.isEmpty() && ready()) {
                remote.sendText(t);
                input.setText("");
            }
        };
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> send.run()));
        input.setOnEditorActionListener((tv, id, ev) -> {
            send.run();
            return true;
        });
        if (alive()) d.show();
        input.requestFocus();
    }

    // ------------------------------------------------------------------ tasti

    private boolean ready() {
        return remote != null && remote.isReady();
    }

    private void sendKey(int code) {
        if (ready()) remote.sendKey(code);
    }

    private void bindApp(int id, String link) {
        findViewById(id).setOnClickListener(v -> {
            if (!ready()) return;
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            remote.launchApp(link);
        });
    }

    /** Invio al tocco; con repeat=true il tasto si ripete tenendolo premuto. */
    private void bindKey(int id, int code, boolean repeat) {
        View v = findViewById(id);
        Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            sendKey(code);
            ui.postDelayed(tick[0], 110);
        };
        v.setOnTouchListener((view, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.setPressed(true);
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    sendKey(code);
                    if (repeat) ui.postDelayed(tick[0], 450);
                    return true;
                case MotionEvent.ACTION_UP:
                    ui.removeCallbacks(tick[0]);
                    view.setPressed(false);
                    view.performClick();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    ui.removeCallbacks(tick[0]);
                    view.setPressed(false);
                    return true;
                default:
                    return true;
            }
        });
        v.setOnClickListener(x -> { /* accessibilità: l'invio avviene su ACTION_DOWN */ });
    }

    /** I tasti volume del telefono controllano il volume del TV. */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (ready() && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            remote.sendKey(keyCode == KeyEvent.KEYCODE_VOLUME_UP ? Keys.VOLUME_UP : Keys.VOLUME_DOWN);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (ready() && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    private boolean alive() {
        return !isFinishing() && !isDestroyed();
    }

    /** Se l'ultima esecuzione è andata in crash mostra il log (condivisibile) prima di riconnettersi. */
    private boolean showCrashReport() {
        File f = App.crashFile(this);
        if (crashReportOpen) return true;
        if (!f.exists()) return false;
        String log;
        try {
            log = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log = String.valueOf(e);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
        String text = log;
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextIsSelectable(true);
        tv.setTextSize(11);
        tv.setPadding(dp(20), dp(8), dp(20), 0);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(tv);
        crashReportOpen = true;
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(R.string.crash_title)
                .setView(sv)
                .setPositiveButton(R.string.share, (x, w) -> {
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("text/plain");
                    i.putExtra(Intent.EXTRA_SUBJECT, "TV Remote crash");
                    i.putExtra(Intent.EXTRA_TEXT, text);
                    startActivity(Intent.createChooser(i, getString(R.string.share)));
                })
                .setNegativeButton(R.string.close, null)
                .create();
        d.setOnDismissListener(x -> {
            crashReportOpen = false;
            if (started) {
                if (host() == null) chooseTv();
                else connect();
            }
        });
        if (alive()) d.show();
        return true;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
