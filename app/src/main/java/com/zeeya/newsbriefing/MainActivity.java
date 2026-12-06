package com.zeeya.newsbriefing;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 앱이 열리면 GitHub 저장소의 오늘 브리핑 원고를 받아 폰 TTS로 바로 읽어준다.
 * 갤럭시 '모드 및 루틴'에서 매일 06:00에 이 앱을 열도록 설정해 쓴다.
 */
public class MainActivity extends Activity {

    private static final String BRIEFING_URL =
            "https://raw.githubusercontent.com/0zeeya0/daily-news-briefing/main/briefings/latest.txt";

    private static final String PREFS = "briefing";
    private static final String KEY_CACHE = "cache";
    private static final String KEY_RATE = "rate";
    private static final int MAX_CHUNK = 1500;

    private final Handler main = new Handler(Looper.getMainLooper());

    private TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean playing = false;
    private boolean autoStarted = false;

    private final List<String> chunks = new ArrayList<>();
    private int index = 0;
    private float rate = 1.0f;

    private TextView status;
    private TextView body;
    private Button playButton;
    private Button rateLabel;
    private ScrollView scroll;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 잠금 화면 위에서도 열리고, 재생 중에는 화면이 꺼지지 않게
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        rate = getSharedPreferences(PREFS, MODE_PRIVATE).getFloat(KEY_RATE, 1.0f);
        buildUi();
        raiseVolume();

        tts = new TextToSpeech(this, code -> {
            if (code != TextToSpeech.SUCCESS) {
                setStatus("음성 엔진을 시작하지 못했습니다. 설정 > 일반 > 글자 읽어주기에서 엔진을 확인해 주세요.");
                return;
            }
            int lang = tts.setLanguage(Locale.KOREAN);
            if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
                setStatus("한국어 음성 데이터가 없습니다. 음성 엔진 설정에서 한국어를 내려받아 주세요.");
                try {
                    startActivity(new Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA));
                } catch (Exception ignored) { }
                return;
            }
            tts.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            tts.setSpeechRate(rate);
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { }
                @Override public void onDone(String id) { main.post(() -> onChunkDone(id)); }
                @Override public void onError(String id) { main.post(() -> onChunkDone(id)); }
            });
            ttsReady = true;
            maybeAutoStart();
        });

        loadBriefing();
    }

    // ---------- 음량 ----------

    private int savedVolume = -1;

    /** 앱 시작 시 미디어 음량 비율 (0.5 = 50%) */
    private static final float VOLUME_RATIO = 0.5f;

    /** 스피커로 나갈 때만 미디어 음량을 VOLUME_RATIO 로 맞춘다. 이어폰·블루투스 연결 시에는 그대로 둔다. */
    private void raiseVolume() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am == null || headphonesConnected(am)) return;
        try {
            if (savedVolume < 0) savedVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            am.setStreamVolume(AudioManager.STREAM_MUSIC,
                    Math.round(am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * VOLUME_RATIO), 0);
        } catch (SecurityException ignored) {
            // 방해 금지 모드 등으로 막히면 현재 음량 유지
        }
    }

    /** 브리핑이 끝나거나 앱을 닫으면 원래 음량으로 되돌린다. */
    private void restoreVolume() {
        if (savedVolume < 0) return;
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        try {
            if (am != null) am.setStreamVolume(AudioManager.STREAM_MUSIC, savedVolume, 0);
        } catch (SecurityException ignored) { }
        savedVolume = -1;
    }

    private static boolean headphonesConnected(AudioManager am) {
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            switch (d.getType()) {
                case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                case AudioDeviceInfo.TYPE_USB_HEADSET:
                    return true;
                default:
                    if (android.os.Build.VERSION.SDK_INT >= 31
                            && d.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET) return true;
            }
        }
        return false;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        raiseVolume();
        // 루틴이 이미 떠 있는 앱을 다시 열면 새 원고를 받아 처음부터 재생
        stopSpeaking();
        autoStarted = false;
        loadBriefing();
    }

    @Override
    protected void onDestroy() {
        restoreVolume();
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        super.onDestroy();
    }

    // ---------- 원고 불러오기 ----------

    private void loadBriefing() {
        setStatus("오늘 브리핑을 불러오는 중…");
        new Thread(() -> {
            String text = null;
            String error = null;
            try {
                text = download(BRIEFING_URL + "?t=" + System.currentTimeMillis());
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_CACHE, text).apply();
            } catch (Exception e) {
                error = e.getMessage();
                text = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CACHE, null);
            }
            final String result = text;
            final String err = error;
            main.post(() -> onBriefingLoaded(result, err));
        }).start();
    }

    private static String download(String address) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setUseCaches(false);
        conn.setRequestProperty("Cache-Control", "no-cache");
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return out.toString(StandardCharsets.UTF_8.name());
            }
        } finally {
            conn.disconnect();
        }
    }

    private void onBriefingLoaded(String text, String error) {
        chunks.clear();
        index = 0;
        if (text == null || text.trim().isEmpty()) {
            setStatus("브리핑을 불러오지 못했습니다" + (error != null ? " (" + error + ")" : "") + ". 인터넷 연결을 확인하고 새로고침을 눌러 주세요.");
            body.setText("");
            return;
        }

        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.KOREA) {{
            setTimeZone(TimeZone.getTimeZone("Asia/Seoul"));
        }}.format(new Date());
        String firstLine = text.trim().split("\n", 2)[0];
        boolean isToday = firstLine.contains(today);

        if (!isToday) {
            chunks.add("오늘 브리핑이 아직 준비되지 않아, 가장 최근 브리핑을 재생합니다.");
        }
        splitIntoChunks(text);
        body.setText(text.trim());

        int chars = text.replaceAll("\\s", "").length();
        int minutes = Math.max(1, Math.round(chars / (320f * rate)));
        String head = isToday ? "오늘 브리핑" : "최근 브리핑 (오늘 것 아님)";
        if (error != null) head += " · 저장본";
        setStatus(head + " · 약 " + minutes + "분 · " + chunks.size() + "단락");

        maybeAutoStart();
    }

    private void splitIntoChunks(String text) {
        for (String para : text.trim().split("\\n\\s*\\n")) {
            String p = para.replaceAll("^#+\\s*", "").replaceAll("[*_`>]", "").trim();
            if (p.isEmpty()) continue;
            while (p.length() > MAX_CHUNK) {
                int cut = Math.max(p.lastIndexOf(". ", MAX_CHUNK), p.lastIndexOf("다. ", MAX_CHUNK));
                if (cut < MAX_CHUNK / 3) cut = MAX_CHUNK; else cut += 1;
                chunks.add(p.substring(0, cut).trim());
                p = p.substring(cut).trim();
            }
            if (!p.isEmpty()) chunks.add(p);
        }
    }

    // ---------- 재생 제어 ----------

    private void maybeAutoStart() {
        if (ttsReady && !chunks.isEmpty() && !autoStarted) {
            autoStarted = true;
            playChimeThen(R.raw.chime_start, this::startSpeaking);
        }
    }

    /** 효과음(rawId)을 재생한 뒤 next 를 실행한다. 재생에 실패하면 바로 next. */
    private void playChimeThen(int rawId, Runnable next) {
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            android.content.res.AssetFileDescriptor afd = getResources().openRawResourceFd(rawId);
            mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            afd.close();
            mp.setOnCompletionListener(p -> { p.release(); main.postDelayed(next, 300); });
            mp.setOnErrorListener((p, w, e) -> { p.release(); main.post(next); return true; });
            mp.prepare();
            mp.start();
        } catch (Exception e) {
            next.run();
        }
    }

    private void startSpeaking() {
        if (!ttsReady || chunks.isEmpty()) return;
        if (index >= chunks.size()) index = 0;
        playing = true;
        playButton.setText("일시정지");
        speakCurrent();
    }

    private void speakCurrent() {
        tts.speak(chunks.get(index), TextToSpeech.QUEUE_FLUSH, null, "c" + index);
    }

    private void stopSpeaking() {
        playing = false;
        if (tts != null) tts.stop();
        if (playButton != null) playButton.setText("재생");
    }

    private void onChunkDone(String id) {
        if (!playing || !("c" + index).equals(id)) return;
        index++;
        if (index < chunks.size()) {
            speakCurrent();
        } else {
            playing = false;
            index = 0;
            playButton.setText("다시 듣기");
            setStatus("브리핑을 모두 읽었습니다.");
            main.postDelayed(() -> playChimeThen(R.raw.chime_end, this::restoreVolume), 400);
        }
    }

    private void jump(int delta) {
        if (chunks.isEmpty()) return;
        index = Math.max(0, Math.min(chunks.size() - 1, index + delta));
        if (playing) speakCurrent();
    }

    private void changeRate(float delta) {
        rate = Math.max(0.6f, Math.min(2.0f, Math.round((rate + delta) * 10) / 10f));
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putFloat(KEY_RATE, rate).apply();
        rateLabel.setText(String.format(Locale.KOREA, "%.1fx", rate));
        if (tts != null) {
            tts.setSpeechRate(rate);
            if (playing) speakCurrent();
        }
    }

    // ---------- 화면 ----------

    private void buildUi() {
        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, dp(28), pad, pad);
        root.setBackgroundColor(Color.WHITE);

        TextView title = new TextView(this);
        title.setText("아침 뉴스 브리핑");
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.BLACK);
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(14);
        status.setTextColor(Color.DKGRAY);
        status.setPadding(0, dp(6), 0, dp(12));
        root.addView(status);

        LinearLayout controls = row();
        controls.addView(button("◀ 이전", v -> jump(-1)));
        playButton = button("재생", v -> { if (playing) stopSpeaking(); else startSpeaking(); });
        controls.addView(playButton);
        controls.addView(button("다음 ▶", v -> jump(1)));
        root.addView(controls);

        LinearLayout speed = row();
        speed.addView(button("느리게", v -> changeRate(-0.1f)));
        rateLabel = button(String.format(Locale.KOREA, "%.1fx", rate), v -> { });
        rateLabel.setEnabled(false);
        speed.addView(rateLabel);
        speed.addView(button("빠르게", v -> changeRate(0.1f)));
        speed.addView(button("새로고침", v -> { stopSpeaking(); autoStarted = false; loadBriefing(); }));
        root.addView(speed);

        scroll = new ScrollView(this);
        body = new TextView(this);
        body.setTextSize(16);
        body.setTextColor(Color.BLACK);
        body.setLineSpacing(0, 1.3f);
        body.setPadding(0, dp(12), 0, dp(24));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return b;
    }

    private void setStatus(String s) {
        status.setText(s);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
