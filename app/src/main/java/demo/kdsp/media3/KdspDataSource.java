package demo.kdsp.media3;

import android.net.Uri;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;

/**
 * Media3 {@link DataSource} for the KDSP private protocol (see protocol.md
 * in the KDSP demo repo). This is the kdsp.c protocol layer from the
 * ijkplayer/FFmpeg demo, re-expressed as a Media3 DataSource: it only
 * moves bytes — it opens a TCP connection to the KDSP server and hands
 * the raw stream to the extractor. It knows nothing about frames.
 *
 * <p>URI form: {@code kdsp://host:port} (default port 19350). The server
 * starts streaming as soon as a client connects; there is no handshake
 * in protocol v1.
 */
public final class KdspDataSource implements DataSource {

    public static final int DEFAULT_PORT = 19350;
    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 10_000;

    /** Factory for {@link androidx.media3.exoplayer.source.ProgressiveMediaSource}. */
    public static final class Factory implements DataSource.Factory {
        @Override
        public DataSource createDataSource() {
            return new KdspDataSource();
        }
    }

    private final List<TransferListener> transferListeners = new ArrayList<>();

    @Nullable private Uri uri;
    @Nullable private Socket socket;
    @Nullable private InputStream input;
    private long bytesRead;

    @Override
    public void addTransferListener(TransferListener transferListener) {
        transferListeners.add(transferListener);
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException {
        uri = dataSpec.uri;
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
            throw new IOException("KDSP URI has no host: " + uri);
        }
        int port = uri.getPort() != -1 ? uri.getPort() : DEFAULT_PORT;
        openSocket(host, port);
        bytesRead = 0;
        // Live, unbounded stream: the length is unknown.
        return C.LENGTH_UNSET;
    }

    /**
     * Opens the TCP connection. Package-private so tests can call the
     * socket path directly (building an Android {@link Uri} is impossible
     * on the JVM — framework stubs — so {@link #open} itself, which only
     * parses the URI and delegates here, is covered by the phone test).
     */
    void openSocket(String host, int port) throws IOException {
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
        socket.setSoTimeout(READ_TIMEOUT_MS);
        input = socket.getInputStream();
    }

    /**
     * Test seam: feeds {@link #read(byte[], int, int)} from the given
     * stream instead of a socket, so the read/close logic can be tested
     * on the JVM with real recorded server bytes. A live TCP connect
     * from a JVM on this VM is blocked by the runtime's network
     * permission (other_tcp: Deny) and is covered by the phone test.
     */
    void useStreamForTest(InputStream in) {
        this.input = in;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (input == null) {
            throw new IOException("KDSP data source not open");
        }
        int n;
        try {
            n = input.read(buffer, offset, length);
        } catch (SocketTimeoutException e) {
            // A dead server must surface as a player error, not a silent hang.
            throw new IOException("KDSP read timed out after " + READ_TIMEOUT_MS + " ms", e);
        }
        if (n == C.RESULT_END_OF_INPUT) {
            return C.RESULT_END_OF_INPUT;
        }
        bytesRead += n;
        return n;
    }

    @Override
    public Uri getUri() {
        return uri;
    }

    @Override
    public void close() throws IOException {
        uri = null;
        if (input != null) {
            try {
                input.close();
            } finally {
                input = null;
            }
        }
        if (socket != null) {
            try {
                socket.close();
            } finally {
                socket = null;
            }
        }
    }

    /** Bytes read since {@link #open(DataSpec)}; for diagnostics only. */
    public long getBytesRead() {
        return bytesRead;
    }
}
