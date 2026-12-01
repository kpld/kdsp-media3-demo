package demo.kdsp.media3;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.TrackOutput;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/**
 * JVM tests for {@link KdspExtractor} against real bytes captured from
 * kdsp_server.py, using fakes for the Media3 input/output interfaces.
 */
public final class KdspExtractorTest {

    /** Minimal in-memory {@link ExtractorInput} over a byte array. */
    static final class ArrayExtractorInput implements ExtractorInput {
        private final byte[] data;
        private int position;
        private int peekPosition;

        ArrayExtractorInput(byte[] data) {
            this.data = data;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            int n = Math.min(length, data.length - position);
            if (n <= 0) {
                return C.RESULT_END_OF_INPUT;
            }
            System.arraycopy(data, position, buffer, offset, n);
            position += n;
            peekPosition = position;
            return n;
        }

        @Override
        public boolean readFully(byte[] target, int offset, int length, boolean allowEndOfInput)
                throws IOException {
            if (data.length - position < length) {
                if (allowEndOfInput) {
                    return false;
                }
                throw new EOFException();
            }
            System.arraycopy(data, position, target, offset, length);
            position += length;
            peekPosition = position;
            return true;
        }

        @Override
        public void readFully(byte[] target, int offset, int length) throws IOException {
            readFully(target, offset, length, false);
        }

        @Override
        public int skip(int length) {
            int n = Math.min(length, data.length - position);
            position += n;
            peekPosition = position;
            return n;
        }

        @Override
        public boolean skipFully(int length, boolean allowEndOfInput) {
            if (data.length - position < length) {
                return false;
            }
            position += length;
            peekPosition = position;
            return true;
        }

        @Override
        public void skipFully(int length) throws IOException {
            if (!skipFully(length, false)) {
                throw new EOFException();
            }
        }

        @Override
        public int peek(byte[] target, int offset, int length) {
            int n = Math.min(length, data.length - peekPosition);
            if (n <= 0) {
                return C.RESULT_END_OF_INPUT;
            }
            System.arraycopy(data, peekPosition, target, offset, n);
            peekPosition += n;
            return n;
        }

        @Override
        public boolean peekFully(byte[] target, int offset, int length, boolean allowEndOfInput) {
            if (data.length - peekPosition < length) {
                return false;
            }
            System.arraycopy(data, peekPosition, target, offset, length);
            peekPosition += length;
            return true;
        }

        @Override
        public void peekFully(byte[] target, int offset, int length) throws IOException {
            if (!peekFully(target, offset, length, false)) {
                throw new EOFException();
            }
        }

        @Override
        public boolean advancePeekPosition(int length, boolean allowEndOfInput) {
            if (data.length - peekPosition < length) {
                return false;
            }
            peekPosition += length;
            return true;
        }

        @Override
        public void advancePeekPosition(int length) throws IOException {
            if (!advancePeekPosition(length, false)) {
                throw new EOFException();
            }
        }

        @Override
        public void resetPeekPosition() {
            peekPosition = position;
        }

        @Override
        public <E extends Throwable> void setRetryPosition(long position, E e) {
            this.position = (int) position;
            this.peekPosition = (int) position;
        }

        @Override
        public long getPeekPosition() {
            return peekPosition;
        }

        @Override
        public long getPosition() {
            return position;
        }

        @Override
        public long getLength() {
            return data.length;
        }
    }

    /** Captures everything the extractor emits. */
    static final class CapturingTrackOutput implements TrackOutput {
        Format format;
        final List<Long> timesUs = new ArrayList<>();
        final List<Integer> flags = new ArrayList<>();
        final List<byte[]> samples = new ArrayList<>();
        private byte[] pending;

        @Override
        public void format(Format format) {
            this.format = format;
        }

        @Override
        public void sampleData(ParsableByteArray data, int length) {
            byte[] bytes = new byte[length];
            System.arraycopy(data.getData(), data.getPosition(), bytes, 0, length);
            data.skipBytes(length);
            pending = bytes;
        }

        @Override
        public void sampleData(ParsableByteArray data, int length, int sampleDataPart) {
            sampleData(data, length);
        }

        @Override
        public int sampleData(
                androidx.media3.common.DataReader input,
                int length,
                boolean allowEndOfInput,
                int sampleDataPart) throws IOException {
            byte[] bytes = new byte[length];
            int read = 0;
            while (read < length) {
                int n = input.read(bytes, read, length - read);
                if (n == C.RESULT_END_OF_INPUT) {
                    if (allowEndOfInput) {
                        break;
                    }
                    throw new EOFException();
                }
                read += n;
            }
            byte[] exact = new byte[read];
            System.arraycopy(bytes, 0, exact, 0, read);
            pending = exact;
            return read;
        }

        @Override
        public void sampleMetadata(long timeUs, int sampleFlags, int size, int offset,
                CryptoData cryptoData) {
            assertNotNull("sampleData must precede sampleMetadata", pending);
            assertEquals("sampleMetadata size must match sampleData bytes",
                    pending.length, size);
            timesUs.add(timeUs);
            flags.add(sampleFlags);
            samples.add(pending);
            pending = null;
        }
    }

    static final class CapturingExtractorOutput implements ExtractorOutput {
        final CapturingTrackOutput trackOutput = new CapturingTrackOutput();
        SeekMap seekMap;

        @Override
        public TrackOutput track(int id, int type) {
            return trackOutput;
        }

        @Override
        public void endTracks() {}

        @Override
        public void seekMap(SeekMap seekMap) {
            this.seekMap = seekMap;
        }
    }

    private CapturingExtractorOutput runExtractor(byte[] bytes, int maxReads) throws Exception {
        KdspExtractor extractor = new KdspExtractor();
        CapturingExtractorOutput out = new CapturingExtractorOutput();
        ArrayExtractorInput input = new ArrayExtractorInput(bytes);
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
    public void sniffAcceptsKdspStream() throws Exception {
        byte[] data = KdspFrameParserTest.sampleBytes();
        KdspExtractor extractor = new KdspExtractor();
        assertTrue("sniff must accept a KDSP stream",
                extractor.sniff(new ArrayExtractorInput(data)));
    }

    @Test
    public void emitsAllFramesAsSamples() throws Exception {
        byte[] data = KdspFrameParserTest.sampleBytes();
        CapturingExtractorOutput out = runExtractor(data, 200);
        CapturingTrackOutput track = out.trackOutput;

        assertNotNull("extractor must declare a format", track.format);
        assertEquals("format must be H.264", MimeTypes.VIDEO_H264, track.format.sampleMimeType);
        assertTrue("format width must be positive", track.format.width > 0);
        assertTrue("format height must be positive", track.format.height > 0);
        assertNotNull("format must carry SPS/PPS (csd)", track.format.initializationData);
        assertEquals("csd must be SPS + PPS", 2, track.format.initializationData.size());
        assertEquals("format must declare a max input size (the QC decoder needs it)",
                65536, track.format.maxInputSize);
        System.out.println("declared format: "
                + track.format.width + "x" + track.format.height);

        assertEquals("every KDSP frame must become one sample", 51, track.samples.size());
        int maxSample = 0;
        for (byte[] sample : track.samples) {
            maxSample = Math.max(maxSample, sample.length);
        }
        assertTrue("declared max input size must cover the largest frame",
                track.format.maxInputSize > maxSample);
        System.out.println("largest sample: " + maxSample + " bytes");
        assertEquals("first sample timestamp must be 0 (relative to first frame)",
                0L, (long) track.timesUs.get(0));
        for (int i = 1; i < track.timesUs.size(); i++) {
            assertTrue("sample timestamps must increase",
                    track.timesUs.get(i) > track.timesUs.get(i - 1));
        }
        assertTrue("first sample must be a keyframe",
                (track.flags.get(0) & C.BUFFER_FLAG_KEY_FRAME) != 0);
        for (int i = 0; i < track.samples.size(); i++) {
            assertTrue("sample " + i + " must not be empty", track.samples.get(i).length > 0);
        }
        // Regression test for the black-screen bug (logcat 2026-12-01):
        // samples must be Annex B (start-code delimited). The Android
        // software decoder scans for start codes; a length-prefixed
        // (AVCC) sample has none, so the decoder finds no NAL unit,
        // reports INSUFFICIENTDATA and dies with fatal error 0x4259.
        for (int i = 0; i < track.samples.size(); i++) {
            byte[] sample = track.samples.get(i);
            assertEquals("sample " + i + " must start with 00 00 00 01",
                    0, sample[0] & 0xFF);
            assertEquals("sample " + i + " must start with 00 00 00 01",
                    0, sample[1] & 0xFF);
            assertEquals("sample " + i + " must start with 00 00 00 01",
                    0, sample[2] & 0xFF);
            assertEquals("sample " + i + " must start with 00 00 00 01",
                    1, sample[3] & 0xFF);
            List<KdspFrameParser.NalUnit> nals =
                    KdspFrameParser.splitAnnexB(sample);
            assertTrue("sample " + i + " must split into NAL units", !nals.isEmpty());
            int total = 0;
            for (KdspFrameParser.NalUnit nal : nals) {
                total += 4 + nal.length;
            }
            assertEquals("sample " + i + " must be exactly its NALs + start codes",
                    sample.length, total);
        }
        // First sample is AUD + SPS + PPS + SEI + 4 IDR slices.
        List<KdspFrameParser.NalUnit> first =
                KdspFrameParser.splitAnnexB(track.samples.get(0));
        int[] expectedTypes = {9, 7, 8, 6, 5, 5, 5, 5};
        assertEquals("first sample must have 8 NALs", expectedTypes.length, first.size());
        for (int i = 0; i < expectedTypes.length; i++) {
            assertEquals("first sample NAL " + i + " type",
                    expectedTypes[i], first.get(i).type);
        }
    }

    @Test
    public void resyncAfterGarbage() throws Exception {
        byte[] data = KdspFrameParserTest.sampleBytes();
        byte[] garbage = new byte[100 + data.length];
        for (int i = 0; i < 100; i++) {
            garbage[i] = (byte) (i * 7 + 1);
        }
        System.arraycopy(data, 0, garbage, 100, data.length);
        // No sniff here: sniff only runs on a clean stream start.
        CapturingExtractorOutput out = runExtractor(garbage, 300);
        assertEquals("all 51 frames must survive a resync", 51, out.trackOutput.samples.size());
    }
}
