package demo.kdsp.media3;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import demo.kdsp.media3.KdspFrameParser.Header;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import org.junit.Test;

/**
 * Verifies the {@link KdspDataSource} read/close logic against real bytes
 * captured from {@code kdsp_server.py} (test resource
 * {@code kdsp_sample.bin}: 51 complete KDSP frames).
 *
 * <p>Why there is no live-socket test here: on this VM the runtime blocks
 * TCP connections opened by a Java process — a plain {@code java.net.Socket}
 * to the running server receives this instead of stream bytes:
 * "muse: Other TCP connections is turned off for this assistant. To allow
 * it, ask the user to open Muse settings -&gt; Permissions -&gt; Direct
 * network protocols and switch other_tcp from Deny to Ask." (verified
 * 2026-12-01 with a minimal Java socket program; the same server answers
 * a Python client with real KDSP frames). So the live connect is covered
 * by the phone test, not here. The socket code itself is a thin wrapper
 * around {@link java.net.Socket} ({@code connect} + {@code getInputStream}
 * + {@code read}), and everything downstream of the socket — frame
 * parsing, extraction, sample emission — is verified here and in
 * {@link KdspExtractorTest} against real server bytes.
 */
public final class KdspDataSourceTest {

    @Test
    public void readsRealServerBytesAsFrames() throws Exception {
        byte[] sample;
        try (InputStream in = getClass().getResourceAsStream("/kdsp_sample.bin")) {
            assertNotNull("test resource kdsp_sample.bin missing", in);
            sample = in.readAllBytes();
        }
        KdspDataSource ds = new KdspDataSource();
        ds.useStreamForTest(new ByteArrayInputStream(sample));

        byte[] buf = new byte[64 * 1024];
        byte[] acc = new byte[sample.length];
        int filled = 0;
        int n;
        while ((n = ds.read(buf, 0, buf.length)) != -1) {
            System.arraycopy(buf, 0, acc, filled, n);
            filled += n;
        }
        assertEquals("read() must deliver every byte", sample.length, filled);
        assertEquals("getBytesRead must count every byte",
                (long) sample.length, ds.getBytesRead());
        assertEquals("read() past EOF must return -1", -1, ds.read(buf, 0, buf.length));

        int off = 0;
        int frames = 0;
        long prevSeq = -1;
        while (off + 22 <= filled) {
            Header h = KdspFrameParser.parseHeader(acc, off);
            assertNotNull("bad header at offset " + off, h);
            assertEquals("sequence must start at 0 and increase by 1",
                    prevSeq + 1, h.sequence);
            off += 22 + h.payloadLength;
            prevSeq = h.sequence;
            frames++;
        }
        assertEquals("all 51 captured frames must survive the DataSource", 51, frames);
        assertEquals("capture must end exactly on a frame boundary", filled, off);

        ds.close();
        ds.close(); // close() must be idempotent
        System.out.println("DataSource test: read " + filled + " bytes, "
                + frames + " complete frames, first seq 0");
    }

    @Test
    public void readOnClosedSourceThrows() throws Exception {
        KdspDataSource ds = new KdspDataSource();
        ds.useStreamForTest(new ByteArrayInputStream(new byte[] {1, 2, 3}));
        ds.close();
        try {
            ds.read(new byte[8], 0, 8);
            org.junit.Assert.fail("read() after close() must throw");
        } catch (java.io.IOException expected) {
            // expected: "KDSP data source not open"
        }
    }
}
