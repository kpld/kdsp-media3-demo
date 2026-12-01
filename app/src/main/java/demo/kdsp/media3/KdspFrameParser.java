package demo.kdsp.media3;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java parsing of the KDSP wire format (see protocol.md in the KDSP
 * demo repo). No Android or Media3 dependency, so it is unit-testable on
 * the JVM against real bytes captured from kdsp_server.py.
 *
 * <p>Wire format: 22-byte little-endian header (magic {@code KDSP},
 * version 0x01, flags bit0 = keyframe, uint32 sequence, uint64
 * timestamp_ms, uint32 payload_length) followed by one H.264 access unit
 * in Annex B format.
 */
public final class KdspFrameParser {

    public static final int HEADER_SIZE = 22;
    public static final int MAX_PAYLOAD_BYTES = 8 * 1024 * 1024; // spec sanity limit
    public static final byte VERSION = 0x01;
    public static final int FLAG_KEYFRAME = 0x01;

    private static final byte[] MAGIC = {'K', 'D', 'S', 'P'};

    private KdspFrameParser() {}

    /** One parsed KDSP frame header. */
    public static final class Header {
        public final boolean keyframe;
        public final long sequence;      // uint32
        public final long timestampMs;   // uint64, sender clock
        public final int payloadLength;  // uint32

        Header(boolean keyframe, long sequence, long timestampMs, int payloadLength) {
            this.keyframe = keyframe;
            this.sequence = sequence;
            this.timestampMs = timestampMs;
            this.payloadLength = payloadLength;
        }
    }

    /** One NAL unit inside an Annex B payload (offsets exclude the start code). */
    public static final class NalUnit {
        public final int offset;  // start of the NAL header byte
        public final int length;  // bytes including the NAL header byte
        public final int type;    // NAL unit type (header byte & 0x1F)

        NalUnit(int offset, int length, int type) {
            this.offset = offset;
            this.length = length;
            this.type = type;
        }
    }

    /** Parses the 22-byte header at {@code off}. Returns null if the magic does not match. */
    public static Header parseHeader(byte[] buf, int off) {
        if (buf.length - off < HEADER_SIZE) {
            return null;
        }
        for (int i = 0; i < 4; i++) {
            if (buf[off + i] != MAGIC[i]) {
                return null;
            }
        }
        if (buf[off + 4] != VERSION) {
            return null;
        }
        int flags = buf[off + 5] & 0xFF;
        long sequence = readU32Le(buf, off + 6);
        long timestampMs = readU64Le(buf, off + 10);
        int payloadLength = (int) readU32Le(buf, off + 18);
        return new Header((flags & FLAG_KEYFRAME) != 0, sequence, timestampMs, payloadLength);
    }

    /**
     * Resynchronisation scan: returns the offset of the next {@code KDSP}
     * magic at or after {@code off}, or -1 if there is none.
     */
    public static int findMagic(byte[] data, int off, int limit) {
        for (int i = off; i + 4 <= limit; i++) {
            if (data[i] == 'K' && data[i + 1] == 'D' && data[i + 2] == 'S' && data[i + 3] == 'P') {
                return i;
            }
        }
        return -1;
    }

    /** Splits an Annex B payload into its NAL units (3- or 4-byte start codes). */
    public static List<NalUnit> splitAnnexB(byte[] payload) {
        return splitAnnexB(payload, 0, payload.length);
    }

    public static List<NalUnit> splitAnnexB(byte[] payload, int off, int len) {
        List<NalUnit> nals = new ArrayList<>();
        int end = off + len;
        int pos = off;
        while (pos < end) {
            int scLen = startCodeLength(payload, pos, end);
            if (scLen == 0) {
                pos++;
                continue;
            }
            int nalStart = pos + scLen;
            if (nalStart >= end) {
                break; // trailing start code, no NAL behind it
            }
            int next = nalStart;
            int nextScLen = 0;
            while (next < end) {
                nextScLen = startCodeLength(payload, next, end);
                if (nextScLen > 0) {
                    break;
                }
                next++;
            }
            int nalEnd = (nextScLen > 0) ? next : end;
            int type = payload[nalStart] & 0x1F;
            nals.add(new NalUnit(nalStart, nalEnd - nalStart, type));
            pos = nalEnd;
        }
        return nals;
    }

    /** Returns the payload bytes of the first NAL unit of the given type, or null. */
    public static byte[] firstNalOfType(byte[] payload, List<NalUnit> nals, int type) {
        for (NalUnit nal : nals) {
            if (nal.type == type) {
                byte[] out = new byte[nal.length];
                System.arraycopy(payload, nal.offset, out, 0, nal.length);
                return out;
            }
        }
        return null;
    }

    /**
     * Re-emits an Annex B payload with normalised 4-byte start codes, i.e.
     * the byte-stream sample layout a MediaCodec H.264 decoder expects.
     *
     * <p>Why Annex B and not length-prefixed (AVCC)? The Android software
     * decoder (C2SoftAvcDec / libavc ih264d) scans every input buffer for
     * Annex B start codes ({@code 00 00 01}) to find NAL units
     * ({@code ih264d_find_start_code}); it does no AVCC conversion. An AVCC
     * sample contains no start code at all, so the decoder finds no NAL
     * unit, reports INSUFFICIENTDATA and, after enough frames, dies with a
     * fatal error (0x4259 = FATAL + UNSUPPORTEDPARAM + INSUFFICIENTDATA) —
     * exactly the black-screen failure seen on the phone (logcat 2026-12-01,
     * c2.android.avc.decoder, 33 frames then error 0xe). The wire is
     * already Annex B, so this only normalises the wire's mixed 3/4-byte
     * start codes to uniform 4-byte {@code 00 00 00 01}. Hardware decoders
     * accept Annex B samples too (it is Media3's TsExtractor/H264Reader
     * layout), so this works on both decoders.
     */
    public static byte[] toAnnexB(byte[] payload, List<NalUnit> nals) {
        int total = 0;
        for (NalUnit nal : nals) {
            total += 4 + nal.length;
        }
        byte[] out = new byte[total];
        int p = 0;
        for (NalUnit nal : nals) {
            out[p++] = 0;
            out[p++] = 0;
            out[p++] = 0;
            out[p++] = 1;
            System.arraycopy(payload, nal.offset, out, p, nal.length);
            p += nal.length;
        }
        return out;
    }

    /** Length of the Annex B start code at pos (3 or 4), or 0 if there is none. */
    static int startCodeLength(byte[] data, int pos, int end) {
        if (pos + 3 <= end
                && data[pos] == 0 && data[pos + 1] == 0 && data[pos + 2] == 1) {
            return 3;
        }
        if (pos + 4 <= end
                && data[pos] == 0 && data[pos + 1] == 0 && data[pos + 2] == 0 && data[pos + 3] == 1) {
            return 4;
        }
        return 0;
    }

    static long readU32Le(byte[] buf, int off) {
        return ((long) (buf[off] & 0xFF))
                | ((long) (buf[off + 1] & 0xFF) << 8)
                | ((long) (buf[off + 2] & 0xFF) << 16)
                | ((long) (buf[off + 3] & 0xFF) << 24);
    }

    static long readU64Le(byte[] buf, int off) {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v |= ((long) (buf[off + i] & 0xFF)) << (8 * i);
        }
        return v;
    }
}
