package demo.kdsp.media3;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.container.NalUnitUtil;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.TrackOutput;
import demo.kdsp.media3.KdspFrameParser.Header;
import demo.kdsp.media3.KdspFrameParser.NalUnit;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Media3 {@link Extractor} for the KDSP private protocol (see protocol.md
 * in the KDSP demo repo). This is the frame-header parsing from the
 * ijkplayer/FFmpeg demo, re-expressed as a Media3 Extractor: it reads
 * 22-byte KDSP headers, cuts the byte stream into H.264 access units
 * and hands them to the sample queue. Decoding and rendering stay stock
 * (system MediaCodec H.264 renderer).
 *
 * <p>Timestamps: the wire carries the sender's wall clock in
 * milliseconds. Samples are emitted relative to the first frame's
 * timestamp, in microseconds, clamped to be monotonic. Sequence gaps
 * (dropped frames, e.g. with the server's {@code --drop} flag) are
 * counted and otherwise ignored.
 *
 * <p>Seeking is not supported: the stream is live and unseekable.
 */
public final class KdspExtractor implements Extractor {

    private static final int HEADER_SIZE = KdspFrameParser.HEADER_SIZE;
    private static final int MAGIC_INT = 0x4B445350; // 'K' 'D' 'S' 'P'

    private ExtractorOutput output;
    private TrackOutput trackOutput;

    private final byte[] headerBuf = new byte[HEADER_SIZE];
    private final byte[] oneByte = new byte[1];
    private byte[] payloadBuf = new byte[64 * 1024];

    private boolean formatDeclared;
    private long firstTimestampMs = C.TIME_UNSET;
    private long lastTimeUs;
    private long expectedSequence;
    private boolean haveSequence;
    private long droppedFrames;

    @Override
    public boolean sniff(ExtractorInput input) throws IOException {
        byte[] probe = new byte[HEADER_SIZE];
        if (!input.peekFully(probe, 0, HEADER_SIZE, /* allowEndOfInput= */ true)) {
            return false;
        }
        input.resetPeekPosition();
        return KdspFrameParser.parseHeader(probe, 0) != null;
    }

    @Override
    public void init(ExtractorOutput output) {
        this.output = output;
        trackOutput = output.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
        output.seekMap(new SeekMap.Unseekable(C.TIME_UNSET));
        output.endTracks();
    }

    @Override
    public int read(ExtractorInput input, PositionHolder seekPosition) throws IOException {
        Header header = readHeader(input);
        if (header == null) {
            return RESULT_END_OF_INPUT;
        }
        if (header.payloadLength < 0 || header.payloadLength > KdspFrameParser.MAX_PAYLOAD_BYTES) {
            // Declared length is impossible: the stream is desynchronised.
            // Drop this header and resync on the next read.
            return RESULT_CONTINUE;
        }
        byte[] payload = readPayload(input, header.payloadLength);
        if (payload == null) {
            return RESULT_END_OF_INPUT;
        }
        emitSample(header, payload);
        return RESULT_CONTINUE;
    }

    @Override
    public void seek(long position, long timeUs) {
        // Live stream: nothing to seek to. The player never seeks because
        // the SeekMap is Unseekable.
    }

    @Override
    public void release() {
        // No resources held.
    }

    /** Reads one KDSP header, resynchronising on the magic if necessary. Null on EOF. */
    private Header readHeader(ExtractorInput input) throws IOException {
        if (!input.readFully(headerBuf, 0, HEADER_SIZE, /* allowEndOfInput= */ true)) {
            return null; // clean EOF before a full header
        }
        Header header = KdspFrameParser.parseHeader(headerBuf, 0);
        if (header != null) {
            return header;
        }
        // Bad header (magic mismatch, or a version we do not speak):
        // scan forward one byte at a time until the next KDSP magic
        // (protocol.md receiver rule 1), then read the rest of that header.
        // The magic may already start inside the bytes we just read.
        int window = 0; // rolling 4-byte window, big-endian
        for (int i = 0; i < 4; i++) {
            window = (window << 8) | (headerBuf[i] & 0xFF);
        }
        for (int i = 4; i < HEADER_SIZE; i++) {
            window = ((window << 8) | (headerBuf[i] & 0xFF)) & 0xFFFFFFFF;
            if (window == MAGIC_INT) {
                // Magic occupies headerBuf[i-3..i]; the bytes after it
                // (i+1..21) are already the start of the new header.
                int afterMagic = HEADER_SIZE - 1 - i;
                System.arraycopy(headerBuf, i - 3, headerBuf, 0, 4 + afterMagic);
                if (!input.readFully(
                        headerBuf, 4 + afterMagic, HEADER_SIZE - 4 - afterMagic,
                        /* allowEndOfInput= */ true)) {
                    return null;
                }
                return KdspFrameParser.parseHeader(headerBuf, 0);
            }
        }
        while (true) {
            if (!input.readFully(oneByte, 0, 1, /* allowEndOfInput= */ true)) {
                return null;
            }
            window = ((window << 8) | (oneByte[0] & 0xFF)) & 0xFFFFFFFF;
            if (window == MAGIC_INT) {
                break;
            }
        }
        headerBuf[0] = 'K';
        headerBuf[1] = 'D';
        headerBuf[2] = 'S';
        headerBuf[3] = 'P';
        if (!input.readFully(headerBuf, 4, HEADER_SIZE - 4, /* allowEndOfInput= */ true)) {
            return null;
        }
        return KdspFrameParser.parseHeader(headerBuf, 0);
    }

    /** Reads exactly {@code length} payload bytes. Null on EOF. */
    private byte[] readPayload(ExtractorInput input, int length) throws IOException {
        if (length > payloadBuf.length) {
            payloadBuf = new byte[length];
        }
        try {
            input.readFully(payloadBuf, 0, length);
        } catch (EOFException e) {
            return null;
        }
        byte[] out = new byte[length];
        System.arraycopy(payloadBuf, 0, out, 0, length);
        return out;
    }

    private void emitSample(Header header, byte[] payload) {
        if (firstTimestampMs == C.TIME_UNSET) {
            firstTimestampMs = header.timestampMs;
            lastTimeUs = 0;
        }
        long timeUs = (header.timestampMs - firstTimestampMs) * 1000L;
        if (timeUs < lastTimeUs) {
            timeUs = lastTimeUs; // keep sample timestamps monotonic
        }
        lastTimeUs = timeUs;

        if (haveSequence) {
            long gap = (header.sequence - expectedSequence) & 0xFFFFFFFFL;
            if (gap > 0 && gap < 1_000_000L) {
                droppedFrames += gap;
            }
        }
        expectedSequence = (header.sequence + 1) & 0xFFFFFFFFL;
        haveSequence = true;

        List<NalUnit> nals = KdspFrameParser.splitAnnexB(payload);
        if (nals.isEmpty()) {
            return;
        }
        if (!formatDeclared) {
            byte[] sps = KdspFrameParser.firstNalOfType(payload, nals, 7);
            byte[] pps = KdspFrameParser.firstNalOfType(payload, nals, 8);
            if (sps != null && pps != null) {
                declareFormat(sps, pps);
            }
        }
        if (!formatDeclared) {
            return; // cannot emit a sample before the decoder config exists
        }
        // Samples are emitted in Annex B (byte-stream) layout: every NAL
        // preceded by a 4-byte start code. The Android software decoder
        // (C2SoftAvcDec / libavc) only scans for start codes, so the old
        // length-prefixed (AVCC) layout made it find no NAL unit at all
        // and die with a fatal error after ~33 frames (black screen).
        // Hardware decoders accept Annex B samples too.
        byte[] sample = KdspFrameParser.toAnnexB(payload, nals);
        trackOutput.sampleData(new ParsableByteArray(sample), sample.length);
        trackOutput.sampleMetadata(
                timeUs,
                header.keyframe ? C.BUFFER_FLAG_KEY_FRAME : 0,
                sample.length,
                /* offset= */ 0,
                /* cryptoData= */ null);
    }

    private void declareFormat(byte[] sps, byte[] pps) {
        NalUnitUtil.SpsData spsData = NalUnitUtil.parseSpsNalUnit(sps, 0, sps.length);
        List<byte[]> csd = new ArrayList<>(2);
        csd.add(sps);
        csd.add(pps);
        Format format =
                new Format.Builder()
                        .setId("0")
                        .setSampleMimeType(MimeTypes.VIDEO_H264)
                        .setWidth(spsData.width)
                        .setHeight(spsData.height)
                        .setInitializationData(csd)
                        // Largest frame in this stream is ~37 KB. Without an
                        // explicit max input size the Qualcomm decoder
                        // (c2.qti.avc.decoder) falls back to 16 KB V4L2 input
                        // buffers and then rejects every ~20 KB frame
                        // ("Unsupported input buffer", decoder out=0). Declare
                        // a value comfortably above the largest frame so the
                        // decoder sizes its input buffers to fit.
                        .setMaxInputSize(65536)
                        .build();
        trackOutput.format(format);
        formatDeclared = true;
    }

    /** Frames skipped because of sequence gaps; for diagnostics only. */
    public long getDroppedFrames() {
        return droppedFrames;
    }
}
