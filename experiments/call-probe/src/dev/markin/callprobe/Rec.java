package dev.markin.callprobe;
import android.app.*;
import android.content.*;
import android.media.*;
import android.os.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** Rotates audio sources every 3 s and logs, each second: audio mode, speaker, source, level, silenced. */
public class Rec extends Service {
    static final int RATE = 16000;
    static final int[] SRC = {MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.CAMCORDER, MediaRecorder.AudioSource.UNPROCESSED};
    static final String[] NAME = {"MIC", "VOICE_RECOGNITION", "VOICE_COMMUNICATION", "CAMCORDER", "UNPROCESSED"};
    static volatile boolean running = false;
    static final StringBuilder LOG = new StringBuilder();
    Thread worker;

    static synchronized void log(String s) { LOG.append(s).append('\n'); if (LOG.length() > 400_000) LOG.delete(0, 100_000); }

    @Override public int onStartCommand(Intent i, int f, int id) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("p", "Probe", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "p").setContentTitle("Call Probe слушает")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now).setOngoing(true).build();
        startForeground(1, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        if (!running) { running = true; worker = new Thread(this::loop); worker.start(); }
        return START_NOT_STICKY;
    }

    void loop() {
        AudioManager am = getSystemService(AudioManager.class);
        File dir = new File(getExternalFilesDir(null), "probe-" + new SimpleDateFormat("MMdd-HHmmss", Locale.US).format(new Date()));
        dir.mkdirs();
        log("=== старт " + new Date() + " · Android " + Build.VERSION.RELEASE + " · " + Build.MODEL + " · папка " + dir.getName());
        Map<String, FileOutputStream> wavs = new HashMap<>();
        Map<String, Long> sizes = new HashMap<>();
        int k = 0;
        while (running) {
            int s = k % SRC.length; k++;
            String src = NAME[s];
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord r;
            try {
                r = new AudioRecord(SRC[s], RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE * 2));
                if (r.getState() != AudioRecord.STATE_INITIALIZED) { log(t() + " " + src + " не открылся"); r.release(); sleep(1000); continue; }
                r.startRecording();
            } catch (Exception e) { log(t() + " " + src + " ошибка: " + e); sleep(1000); continue; }
            short[] buf = new short[RATE];
            for (int sec = 0; sec < 3 && running; sec++) {
                int got = 0;
                while (got < buf.length && running) { int n = r.read(buf, got, buf.length - got); if (n <= 0) break; got += n; }
                double sum = 0; int peak = 0;
                for (int j = 0; j < got; j++) { sum += (double) buf[j] * buf[j]; peak = Math.max(peak, Math.abs(buf[j])); }
                double db = got == 0 ? -120 : 10 * Math.log10(sum / got / (32768.0 * 32768.0) + 1e-12);
                Boolean silenced = null;
                AudioRecordingConfiguration c = r.getActiveRecordingConfiguration();
                if (c != null) silenced = c.isClientSilenced();
                log(String.format(Locale.US, "%s %-19s mode=%s speaker=%s a11y=%s level=%6.1f dB peak=%5d silenced=%s",
                        t(), src, mode(am.getMode()), speaker(am), A11y.on ? "on" : "off", db, peak, silenced));
                try {
                    String key = src;
                    FileOutputStream o = wavs.get(key);
                    if (o == null) { o = new FileOutputStream(new File(dir, src + ".wav")); o.write(new byte[44]); wavs.put(key, o); sizes.put(key, 0L); }
                    byte[] b = new byte[got * 2];
                    for (int j = 0; j < got; j++) { b[2 * j] = (byte) buf[j]; b[2 * j + 1] = (byte) (buf[j] >> 8); }
                    o.write(b); sizes.put(key, sizes.get(key) + b.length);
                } catch (IOException e) { log("wav: " + e); }
            }
            r.stop(); r.release();
        }
        for (Map.Entry<String, FileOutputStream> e : wavs.entrySet()) {
            try { e.getValue().close(); header(new File(dir, e.getKey() + ".wav"), sizes.get(e.getKey())); } catch (IOException x) { log("wav: " + x); }
        }
        log("=== стоп " + new Date() + " · записи: " + dir.getAbsolutePath());
    }

    static String speaker(AudioManager am) {
        AudioDeviceInfo d = am.getCommunicationDevice();
        return d == null ? "?" : (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ? "on" : "off");
    }
    static String mode(int m) {
        switch (m) { case AudioManager.MODE_IN_CALL: return "IN_CALL"; case AudioManager.MODE_IN_COMMUNICATION: return "IN_COMM";
            case AudioManager.MODE_RINGTONE: return "RING"; case AudioManager.MODE_NORMAL: return "NORMAL"; default: return "" + m; }
    }
    static String t() { return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()); }
    static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) {} }

    static void header(File f, long data) throws IOException {
        RandomAccessFile w = new RandomAccessFile(f, "rw");
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes()).putInt((int) (36 + data)).put("WAVE".getBytes()).put("fmt ".getBytes()).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes()).putInt((int) data);
        w.seek(0); w.write(b.array()); w.close();
    }

    @Override public void onDestroy() { running = false; if (worker != null) try { worker.join(4000); } catch (InterruptedException ignored) {} }
    @Override public IBinder onBind(Intent i) { return null; }
}
