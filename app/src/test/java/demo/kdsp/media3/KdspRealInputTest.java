package demo.kdsp.media3;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import androidx.media3.extractor.DefaultExtractorInput;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.PositionHolder;
import android.net.Uri;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import org.junit.Test;

/**
 * Drives the REAL {@link KdspExtractor} through the REAL Media3
 * {@link DefaultExtractorInput} over a {@link DataSource} that returns
 * tiny, TCP-like partial reads (down to 1 byte). The earlier
 * {@link KdspExtractorTest} used a fake input whose readFully always
 * returned the full amount in one call, so it could not catch a bug
 * that only shows up with chunked reads — which is exactly what a
 * live socket delivers.
 */
public final class KdspRealInputTest {

    /** DataSource over a byte array that returns at most a few bytes per read. */
    static final class ChunkedDataSource implements DataSource {
        private static final int[] CHUNKS = {1, 2, 3, 5, 17, 100, 1000, 8192};
        private final byte[] data;
        private int position;
        private int chunkIndex;

        ChunkedDataSource(byte[] data) {
            this.data = data;
        }

        @Override
        public void addTransferListener(TransferListener transferListener) {}

        @Override
        public long open(DataSpec dataSpec) {
            position = 0;
            return C.LENGTH_UNSET;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            if (position >= data.length) {
                return C.RESULT_END_OF_INPUT;
            }
            int chunk = CHUNKS[chunkIndex++ % CHUNKS.length];
            int n = Math.min(Math.min(chunk, length), data.length - position);
            System.arraycopy(data, position, buffer, offset, n);
            position += n;
            return n;
        }

        @Override
        public Uri getUri() {
            return null;
        }

        @Override
        public void close() {}
    }

    private static byte[] resourceBytes(String name) throws IOException {
        try (InputStream in = KdspRealInputTest.class.getResourceAsStream("/" + name)) {
            assertNotNull("test resource missing: " + name, in);
            return in.readAllBytes();
        }
    }

    private KdspExtractorTest.CapturingExtractorOutput runRealInput(byte[] bytes, int maxReads)
            throws Exception {
        ChunkedDataSource source = new ChunkedDataSource(bytes);
        source.open(null); // test seam: ChunkedDataSource.open ignores the spec
        DefaultExtractorInput input = new DefaultExtractorInput(source, 0, C.LENGTH_UNSET);
        KdspExtractor extractor = new KdspExtractor();
        KdspExtractorTest.CapturingExtractorOutput out = new KdspExtractorTest.CapturingExtractorOutput();
        assertTrue("sniff must accept a KDSP stream through DefaultExtractorInput",
                extractor.sniff(input));
        extractor.init(out);
        PositionHolder holder = new PositionHolder();
        for (int i = 0; i < maxReads; i++) {
            int result = extractor.read(input, holder);
            if (result == Extractor.RESULT_END_OF_INPUT) {
                break;
            }
        }
        return out;
    }

    @Test
    public void chunkedReadsEmitAll51Frames() throws Exception {
        byte[] data = resourceBytes("kdsp_sample.bin");
        KdspExtractorTest.CapturingExtractorOutput out = runRealInput(data, 500);
        KdspExtractorTest.CapturingTrackOutput track = out.trackOutput;
        assertNotNull("format must be declared", track.format);
        assertEquals("every frame must become one sample", 51, track.samples.size());
        assertEquals(0L, (long) track.timesUs.get(0));
        for (int i = 1; i < track.timesUs.size(); i++) {
            assertTrue(track.timesUs.get(i) > track.timesUs.get(i - 1));
        }
        long lastUs = track.timesUs.get(track.timesUs.size() - 1);
        System.out.println("51-frame chunked run: last timestamp = " + lastUs + " us");
        assertTrue("last timestamp must be ~2s of media", lastUs > 1_900_000 && lastUs < 2_100_000);
    }

    @Test
    public void chunkedReadsEmitAll299CapturedFrames() throws Exception {
        byte[] data = resourceBytes("kdsp_capture.bin");
        KdspExtractorTest.CapturingExtractorOutput out = runRealInput(data, 2000);
        KdspExtractorTest.CapturingTrackOutput track = out.trackOutput;
        assertNotNull("format must be declared", track.format);
        System.out.println("299-frame chunked run: samples = " + track.samples.size()
                + ", lastUs = " + track.timesUs.get(track.timesUs.size() - 1));
        assertEquals("every captured frame must become one sample", 299, track.samples.size());
        for (int i = 1; i < track.timesUs.size(); i++) {
            assertTrue(track.timesUs.get(i) > track.timesUs.get(i - 1));
        }
    }
}
