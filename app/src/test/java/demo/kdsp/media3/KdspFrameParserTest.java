package demo.kdsp.media3;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.media3.container.NalUnitUtil;
import demo.kdsp.media3.KdspFrameParser.Header;
import demo.kdsp.media3.KdspFrameParser.NalUnit;
import java.io.InputStream;
import java.util.List;
import org.junit.Test;

/** JVM tests for {@link KdspFrameParser} against real bytes from kdsp_server.py. */
public final class KdspFrameParserTest {

    static byte[] sampleBytes() throws Exception {
        try (InputStream in = KdspFrameParserTest.class.getResourceAsStream("/kdsp_sample.bin")) {
            assertNotNull("test resource kdsp_sample.bin missing", in);
            return in.readAllBytes();
        }
    }

    @Test
    public void walkAllFrames() throws Exception {
        byte[] data = sampleBytes();
        int off = 0;
        int frames = 0;
        long prevSeq = -1;
        long prevTs = -1;
        boolean sawKeyframe = false;
        while (off + KdspFrameParser.HEADER_SIZE <= data.length) {
            Header h = KdspFrameParser.parseHeader(data, off);
            assertNotNull("bad header at offset " + off, h);
            assertTrue("payload length insane at frame " + frames,
                    h.payloadLength > 0 && h.payloadLength <= KdspFrameParser.MAX_PAYLOAD_BYTES);
            assertEquals("sequence must increase by 1", prevSeq + 1, h.sequence);
            assertTrue("timestamps must not go backwards", h.timestampMs >= prevTs);
            List<NalUnit> nals = KdspFrameParser.splitAnnexB(data, off + 22, h.payloadLength);
            assertTrue("frame " + frames + " has no NAL units", !nals.isEmpty());
            boolean hasIdr = false;
            for (NalUnit nal : nals) {
                if (nal.type == 5) {
                    hasIdr = true;
                }
            }
            assertEquals("keyframe flag must match IDR presence, frame " + frames,
                    hasIdr, h.keyframe);
            if (h.keyframe) {
                sawKeyframe = true;
            }
            prevSeq = h.sequence;
            prevTs = h.timestampMs;
            off += 22 + h.payloadLength;
            frames++;
        }
        assertEquals("capture must end exactly on a frame boundary", data.length, off);
        assertEquals("expected 51 frames in the capture", 51, frames);
        assertTrue("capture must contain a keyframe", sawKeyframe);
    }

    @Test
    public void firstFrameHasSpsPpsAndDecodableSize() throws Exception {
        byte[] data = sampleBytes();
        Header h = KdspFrameParser.parseHeader(data, 0);
        assertNotNull(h);
        assertTrue("first frame must be a keyframe", h.keyframe);
        List<NalUnit> nals = KdspFrameParser.splitAnnexB(data, 22, h.payloadLength);
        byte[] sps = KdspFrameParser.firstNalOfType(data, nals, 7);
        byte[] pps = KdspFrameParser.firstNalOfType(data, nals, 8);
        assertNotNull("first frame must carry SPS", sps);
        assertNotNull("first frame must carry PPS", pps);
        NalUnitUtil.SpsData spsData = NalUnitUtil.parseSpsNalUnit(sps, 0, sps.length);
        assertTrue("SPS width must be positive", spsData.width > 0);
        assertTrue("SPS height must be positive", spsData.height > 0);
        System.out.println("sample SPS: " + spsData.width + "x" + spsData.height);
    }

    @Test
    public void annexBToAnnexBNormalisation() throws Exception {
        byte[] data = sampleBytes();
        Header h = KdspFrameParser.parseHeader(data, 0);
        assertNotNull(h);
        List<NalUnit> nals = KdspFrameParser.splitAnnexB(data, 22, h.payloadLength);
        byte[] annexb = KdspFrameParser.toAnnexB(data, nals);
        // Walk the Annex B output: every NAL must be preceded by the
        // 4-byte start code 00 00 00 01 and its bytes must match the input.
        // This is the layout the Android software decoder scans for; a
        // length-prefixed (AVCC) sample contains no start code at all and
        // the decoder finds no NAL unit in it (black screen, fatal 0x4259).
        int p = 0;
        int i = 0;
        while (p < annexb.length) {
            assertEquals("NAL " + i + " must start with 00 00 00 01",
                    0, annexb[p] & 0xFF);
            assertEquals("NAL " + i + " must start with 00 00 00 01",
                    0, annexb[p + 1] & 0xFF);
            assertEquals("NAL " + i + " must start with 00 00 00 01",
                    0, annexb[p + 2] & 0xFF);
            assertEquals("NAL " + i + " must start with 00 00 00 01",
                    1, annexb[p + 3] & 0xFF);
            int len = nals.get(i).length;
            for (int j = 0; j < len; j++) {
                assertEquals("NAL " + i + " byte " + j + " must match",
                        data[nals.get(i).offset + j], annexb[p + 4 + j]);
            }
            p += 4 + len;
            i++;
        }
        assertEquals("all NALs must be converted", nals.size(), i);
    }

    @Test
    public void resyncFindsMagicAfterGarbage() throws Exception {
        byte[] data = sampleBytes();
        byte[] garbage = new byte[100 + data.length];
        for (int i = 0; i < 100; i++) {
            garbage[i] = (byte) (i * 7 + 1); // no KDSP magic in here
        }
        System.arraycopy(data, 0, garbage, 100, data.length);
        assertNull("garbage must not parse as a header",
                KdspFrameParser.parseHeader(garbage, 0));
        assertEquals("magic must be found at offset 100",
                100, KdspFrameParser.findMagic(garbage, 0, garbage.length));
        assertNotNull("header after resync must parse",
                KdspFrameParser.parseHeader(garbage, 100));
    }
}
