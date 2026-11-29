package dev.markin.callprobe;
import android.app.Activity;
import android.content.Intent;
import android.os.*;
import android.provider.Settings;
import android.widget.*;
import android.view.*;

public class Main extends Activity {
    TextView log; Handler h = new Handler(Looper.getMainLooper());
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestPermissions(new String[]{"android.permission.RECORD_AUDIO", "android.permission.POST_NOTIFICATIONS"}, 1);
        LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setPadding(32, 96, 32, 32);
        TextView help = new TextView(this); help.setTextSize(15);
        help.setText("1. «Старт», потом позвони (например, на автоответчик) — сначала без громкой связи, потом с громкой.\n"
                + "2. Включи спец. возможность «Call Probe» и повтори звонок.\n3. «Стоп» и «Поделиться журналом».");
        l.addView(help);
        LinearLayout row = new LinearLayout(this);
        row.addView(btn("Старт", v -> startForegroundService(new Intent(this, Rec.class))));
        row.addView(btn("Стоп", v -> stopService(new Intent(this, Rec.class))));
        l.addView(row);
        LinearLayout row2 = new LinearLayout(this);
        row2.addView(btn("Спец. возможности", v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        row2.addView(btn("Поделиться журналом", v -> {
            Intent s = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, Rec.LOG.toString());
            startActivity(Intent.createChooser(s, "Журнал Call Probe"));
        }));
        l.addView(row2);
        ScrollView sv = new ScrollView(this);
        log = new TextView(this); log.setTextSize(11); log.setTypeface(android.graphics.Typeface.MONOSPACE); log.setTextIsSelectable(true);
        sv.addView(log); l.addView(sv);
        setContentView(l);
        h.post(new Runnable() { public void run() {
            String s = Rec.LOG.toString(); log.setText(s.length() > 6000 ? s.substring(s.length() - 6000) : s); h.postDelayed(this, 1000); } });
    }
    Button btn(String t, View.OnClickListener c) { Button b = new Button(this); b.setText(t); b.setOnClickListener(c); return b; }
}
