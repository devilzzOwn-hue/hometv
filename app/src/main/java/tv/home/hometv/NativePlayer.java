package tv.home.hometv;

import android.app.Activity;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.SurfaceView;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The Fire Stick's own video player (Media3 / ExoPlayer), used instead of the web page's player when it can.
 * Video is drawn on a SurfaceView underneath the WebView; while it plays, the WebView turns transparent so the
 * page's controls, subtitles and menus sit on top of the picture. The page drives it through
 * window.HomeTVNative and receives events through window.hometvNativeEvent(name, data).
 */
public class NativePlayer implements Player.Listener {
    private static final int BG = Color.rgb(12, 16, 22);

    private final Activity act;
    private final WebView web;
    private final SurfaceView surface;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ExoPlayer player;
    private Tracks lastTracks = Tracks.EMPTY;
    private boolean sentMeta;
    private int errCount;
    private long errWindow;

    // read from the JavaScript bridge thread
    private volatile double pos = 0, dur = -1;
    private volatile boolean playing, pwr, buffering, ended, active;
    private volatile String tracksJson = "{\"audio\":[],\"text\":[]}";

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (player == null || !active) return;
            long d = player.getDuration();
            dur = d == C.TIME_UNSET ? -1 : d / 1000.0;
            pos = Math.max(0, player.getCurrentPosition()) / 1000.0;
            playing = player.isPlaying();
            pwr = player.getPlayWhenReady();
            main.postDelayed(this, 250);
        }
    };

    public NativePlayer(Activity act, WebView web, SurfaceView surface) {
        this.act = act;
        this.web = web;
        this.surface = surface;
    }

    private void ensure() {
        if (player != null) return;
        DefaultExtractorsFactory ef = new DefaultExtractorsFactory()
                .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
                        | DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS)
                .setConstantBitrateSeekingEnabled(true);
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent("HomeTV")
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(20000)
                .setReadTimeoutMs(30000);
        DefaultMediaSourceFactory msf = new DefaultMediaSourceFactory(new DefaultDataSource.Factory(act, http), ef);
        // if a hardware decoder fails, try the next available decoder instead of giving up
        DefaultRenderersFactory rf = new DefaultRenderersFactory(act).setEnableDecoderFallback(true);
        player = new ExoPlayer.Builder(act, rf).setMediaSourceFactory(msf).build();
        player.setVideoSurfaceView(surface);
        player.addListener(this);
    }

    private void emit(final String name, final String data) {
        main.post(new Runnable() { @Override public void run() {
            if (web == null) return;
            web.evaluateJavascript("window.hometvNativeEvent&&hometvNativeEvent(" + JSONObject.quote(name) + ","
                    + JSONObject.quote(data == null ? "" : data) + ")", null);
        } });
    }

    // ---------------------------------------------------------------- called from the page
    @JavascriptInterface public boolean available() { return true; }

    /** type: "hls", "ts" or "file". startSec > 0 starts there. audioLang: preferred audio language ("" = default). */
    @JavascriptInterface
    public void play(final String url, final String type, final double startSec, final String audioLang) {
        main.post(new Runnable() { @Override public void run() {
            try {
                ensure();
            } catch (Throwable t) {
                emit("error", "The built-in player couldn't start: " + t);
                return;
            }
            active = true; ended = false; sentMeta = false; pos = 0; dur = -1; buffering = true; pwr = true;
            errCount = 0; errWindow = 0;
            lastTracks = Tracks.EMPTY;
            tracksJson = "{\"audio\":[],\"text\":[]}";
            web.setBackgroundColor(Color.TRANSPARENT);
            MediaItem.Builder b = new MediaItem.Builder().setUri(url);
            if ("hls".equals(type)) b.setMimeType(MimeTypes.APPLICATION_M3U8);
            TrackSelectionParameters.Builder pb = player.getTrackSelectionParameters().buildUpon()
                    .clearOverrides()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true);       // built-in subtitles stay off until chosen with CC
            if (audioLang != null && !audioLang.isEmpty()) pb.setPreferredAudioLanguage(audioLang);
            player.setTrackSelectionParameters(pb.build());
            long start = (long) (startSec * 1000);
            if (start > 0) player.setMediaItem(b.build(), start); else player.setMediaItem(b.build());
            player.prepare();
            player.setPlayWhenReady(true);
            main.removeCallbacks(tick);
            main.post(tick);
        } });
    }

    @JavascriptInterface public void pause() {
        pwr = false;
        main.post(new Runnable() { @Override public void run() { if (player != null) player.pause(); } });
    }

    @JavascriptInterface public void resume() {
        pwr = true;
        main.post(new Runnable() { @Override public void run() {
            if (player == null) return;
            if (player.getPlaybackState() == Player.STATE_ENDED) player.seekTo(0);
            player.play();
        } });
    }

    @JavascriptInterface public void seek(final double sec) {
        pos = Math.max(0, sec);
        ended = false;
        main.post(new Runnable() { @Override public void run() { if (player != null) player.seekTo((long) (Math.max(0, sec) * 1000)); } });
    }

    @JavascriptInterface public void stop() {
        active = false;
        pos = 0; dur = -1; playing = false; pwr = false; buffering = false; ended = false;
        main.post(new Runnable() { @Override public void run() {
            main.removeCallbacks(tick);
            if (player != null) { player.stop(); player.clearMediaItems(); }
            if (web != null) web.setBackgroundColor(BG);
        } });
    }

    @JavascriptInterface public String state() {
        return "{\"pos\":" + pos + ",\"dur\":" + dur + ",\"playing\":" + playing + ",\"pwr\":" + pwr
                + ",\"buffering\":" + buffering + ",\"ended\":" + ended + "}";
    }

    @JavascriptInterface public String tracks() { return tracksJson; }

    @JavascriptInterface public void selectAudio(final int group, final int track) { select(group, track, false); }
    @JavascriptInterface public void selectText(final int group, final int track) { select(group, track, true); }

    @JavascriptInterface public void textOff() {
        main.post(new Runnable() { @Override public void run() {
            if (player == null) return;
            player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build());
        } });
    }

    private void select(final int group, final int track, final boolean text) {
        main.post(new Runnable() { @Override public void run() {
            if (player == null || group < 0 || group >= lastTracks.getGroups().size()) return;
            Tracks.Group g = lastTracks.getGroups().get(group);
            if (track < 0 || track >= g.length) return;
            TrackSelectionParameters.Builder pb = player.getTrackSelectionParameters().buildUpon()
                    .setOverrideForType(new TrackSelectionOverride(g.getMediaTrackGroup(), track));
            if (text) pb.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false);
            player.setTrackSelectionParameters(pb.build());
        } });
    }

    public void release() {
        active = false;
        main.removeCallbacks(tick);
        if (player != null) { player.release(); player = null; }
    }

    // ---------------------------------------------------------------- player events
    @Override public void onPlaybackStateChanged(int state) {
        if (!active || player == null) return;
        buffering = state == Player.STATE_BUFFERING;
        if (state == Player.STATE_BUFFERING) emit("waiting", null);
        if (state == Player.STATE_READY && !sentMeta) {
            sentMeta = true;
            long d = player.getDuration();
            dur = d == C.TIME_UNSET ? -1 : d / 1000.0;
            emit("loadedmetadata", null);
        }
        if (state == Player.STATE_ENDED) {
            ended = true; playing = false; pwr = false;
            long d = player.getDuration();
            if (d != C.TIME_UNSET) pos = d / 1000.0;
            emit("ended", null);
        }
    }

    @Override public void onIsPlayingChanged(boolean isPlaying) {
        if (!active) return;
        playing = isPlaying;
        if (isPlaying) { buffering = false; emit("playing", null); }
    }

    @Override public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
        if (!active) return;
        pwr = playWhenReady;
        emit(playWhenReady ? "play" : "pause", null);
    }

    /* IPTV streams often carry a damaged frame or drop the connection for a moment. Up to 3 times a minute the
       player quietly reopens the stream where it was (just past the bad spot); only then does the page hear about it. */
    @Override public void onPlayerError(PlaybackException e) {
        if (!active || player == null) return;
        long now = System.currentTimeMillis();
        if (now - errWindow > 60000) { errWindow = now; errCount = 0; }
        errCount++;
        if (errCount <= 3) {
            emit("recovering", e.getErrorCodeName());
            long p = Math.max(0, player.getCurrentPosition());
            boolean seekable = player.isCurrentMediaItemSeekable() && player.getDuration() != C.TIME_UNSET;
            if (seekable) player.seekTo(p + (e.errorCode >= 4000 && e.errorCode < 5000 ? 1000 : 0));
            player.prepare();
            player.setPlayWhenReady(true);
            return;
        }
        emit("error", e.getErrorCodeName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
    }

    @Override public void onCues(CueGroup group) {
        if (!active) return;
        StringBuilder sb = new StringBuilder();
        for (Cue c : group.cues) {
            if (c.text == null) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(c.text.toString());
        }
        emit("cues", sb.toString());
    }

    @Override public void onTracksChanged(Tracks t) {
        lastTracks = t;
        try {
            JSONArray audio = new JSONArray(), text = new JSONArray();
            int gi = 0;
            for (Tracks.Group g : t.getGroups()) {
                int type = g.getType();
                if (type == C.TRACK_TYPE_AUDIO || type == C.TRACK_TYPE_TEXT) {
                    for (int i = 0; i < g.length; i++) {
                        if (!g.isTrackSupported(i)) continue;
                        Format f = g.getTrackFormat(i);
                        JSONObject o = new JSONObject().put("g", gi).put("i", i)
                                .put("lang", f.language == null ? "" : f.language)
                                .put("label", f.label == null ? "" : f.label)
                                .put("sel", g.isTrackSelected(i))
                                .put("ch", f.channelCount);
                        (type == C.TRACK_TYPE_AUDIO ? audio : text).put(o);
                    }
                }
                gi++;
            }
            tracksJson = new JSONObject().put("audio", audio).put("text", text).toString();
        } catch (Exception e) {
            tracksJson = "{\"audio\":[],\"text\":[]}";
        }
        if (active) emit("tracks", null);
    }
}
