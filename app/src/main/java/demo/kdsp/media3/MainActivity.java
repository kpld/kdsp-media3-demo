package demo.kdsp.media3;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.ui.PlayerView;

/**
 * Minimal demo activity: plays a KDSP private-protocol stream with
 * AndroidX Media3 1.11.1.
 *
 * <p>What this proves (see the README): the KDSP protocol layer is a
 * custom {@link KdspDataSource} and the frame parsing is a custom
 * {@link KdspExtractor}; decoding is the stock MediaCodec H.264
 * renderer. The URL points at the machine running
 * {@code kdsp_server.py} from the KDSP demo repo (default port 19350).
 */
public final class MainActivity extends Activity {

    // Last known LAN address of the Windows PC that runs kdsp_server.py.
    // Change it to the machine that runs the server (ipconfig on Windows,
    // then kdsp://<that-ip>:19350). The field is editable in the UI.
    private static final String DEFAULT_URL = "kdsp://192.168.0.108:19350";

    private PlayerView playerView;
    private EditText urlField;
    private TextView statusView;
    @Nullable private ExoPlayer player;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        playerView = findViewById(R.id.player_view);
        urlField = findViewById(R.id.url_field);
        statusView = findViewById(R.id.status_view);
        Button playButton = findViewById(R.id.play_button);

        urlField.setText(DEFAULT_URL);
        playButton.setOnClickListener(v -> play(urlField.getText().toString().trim()));
        setStatus("Ready. Point the URL at the machine running kdsp_server.py, then Play.");
    }

    private void play(String urlText) {
        releasePlayer();
        Uri uri;
        try {
            uri = Uri.parse(urlText);
        } catch (Exception e) {
            setStatus("Bad URL: " + urlText);
            return;
        }
        if (!"kdsp".equals(uri.getScheme()) || uri.getHost() == null) {
            setStatus("URL must look like kdsp://<server-ip>:19350");
            return;
        }
        setStatus("Connecting to " + urlText + " ...");
        ProgressiveMediaSource.Factory mediaSourceFactory =
                new ProgressiveMediaSource.Factory(
                        new KdspDataSource.Factory(), new KdspExtractorsFactory());
        player = new ExoPlayer.Builder(this).setMediaSourceFactory(mediaSourceFactory).build();
        playerView.setPlayer(player);
        player.addListener(
                new Player.Listener() {
                    @Override
                    public void onPlaybackStateChanged(@Player.State int state) {
                        switch (state) {
                            case Player.STATE_BUFFERING:
                                setStatus("Buffering from " + urlText + " ...");
                                break;
                            case Player.STATE_READY:
                                setStatus("Playing " + urlText);
                                break;
                            case Player.STATE_ENDED:
                                setStatus("Stream ended.");
                                break;
                            case Player.STATE_IDLE:
                                break;
                        }
                    }

                    @Override
                    public void onPlayerError(PlaybackException error) {
                        setStatus(
                                "Player error: " + error.getErrorCodeName() + ": " + error.getMessage());
                    }
                });
        player.setMediaItem(MediaItem.fromUri(uri));
        player.prepare();
        player.play();
    }

    /** Single-line player state shown under the video. */
    private void setStatus(String text) {
        statusView.setText(text);
    }

    @Override
    protected void onStop() {
        super.onStop();
        releasePlayer();
    }

    private void releasePlayer() {
        if (player != null) {
            player.release();
            player = null;
            playerView.setPlayer(null);
        }
    }
}
