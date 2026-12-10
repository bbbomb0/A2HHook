// SPDX-License-Identifier: GPL-3.0-or-later
import android.os.ParcelFileDescriptor;

import java.io.Closeable;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Atomic 64-byte framed A2FP packet writer over anonymous kernel pipefs fd.
 * Every packet is <= 1984 B <= PIPE_BUF (4096 B) for atomic single-write().
 * Zero disk PCM!
 */
final class A2fpPipeWriter implements Closeable {
    static final int A2FP_MAGIC = 0x50463241; /* "A2FP" little-endian */
    static final short A2FP_VERSION = 1;
    static final short A2FP_HEADER_BYTES = 64;
    static final int A2FP_MAX_PCM_FRAMES = 480;

    static final short KIND_PCM = 1;
    static final short KIND_BOUNDARY = 2;
    static final short KIND_SCOPE_MARK = 3;
    static final short KIND_SCOPE_DONE = 4;
    static final short KIND_EOF = 5;

    static final int FLAG_RAW_ZERO = 1 << 0;
    static final int FLAG_CLOCK_STABLE = 1 << 1;

    private final ParcelFileDescriptor pfd;
    private final FileOutputStream out;
    private final byte[] pktBytes = new byte[A2FP_HEADER_BYTES + A2FP_MAX_PCM_FRAMES * 4];
    private final ByteBuffer pktBuf = ByteBuffer.wrap(pktBytes).order(ByteOrder.LITTLE_ENDIAN);
    private long seq = 0L;

    A2fpPipeWriter(int rawFd) throws IOException {
        if (rawFd < 0) {
            throw new IllegalArgumentException("Invalid anonymous pipe fd: " + rawFd);
        }
        this.pfd = ParcelFileDescriptor.adoptFd(rawFd);
        this.out = new FileOutputStream(this.pfd.getFileDescriptor());
    }

    private void putHeader(short kind, short channels, int sampleRate, short frames,
                           int gainQ16, int flags, long scopeGen,
                           long hwFrame, long hwNs, long convNs) {
        pktBuf.clear();
        pktBuf.putInt(A2FP_MAGIC);           /* +0x00 */
        pktBuf.putShort(A2FP_VERSION);       /* +0x04 */
        pktBuf.putShort(A2FP_HEADER_BYTES);  /* +0x06 */
        pktBuf.putShort(kind);               /* +0x08 */
        pktBuf.putShort(channels);           /* +0x0A */
        pktBuf.putInt(sampleRate);           /* +0x0C */
        pktBuf.putShort(frames);             /* +0x10 */
        pktBuf.putShort((short) (gainQ16 & 0xFFFF)); /* +0x12 */
        pktBuf.putInt(flags);                /* +0x14 */
        pktBuf.putLong(++seq);               /* +0x18 */
        pktBuf.putLong(scopeGen);            /* +0x20 */
        pktBuf.putLong(hwFrame);             /* +0x28 */
        pktBuf.putLong(hwNs);                /* +0x30 */
        pktBuf.putLong(convNs);              /* +0x38 */
    }

    synchronized void writePcmMono16k(short[] samples, int offset, int frames,
                                      int gainQ16, int flags, long scopeGen,
                                      long hwFrame, long hwNs, long convNs) throws IOException {
        int remaining = frames;
        int pos = offset;
        long frameCursor = hwFrame;
        while (remaining > 0) {
            int chunk = Math.min(remaining, A2FP_MAX_PCM_FRAMES);
            putHeader(KIND_PCM, (short) 1, 16000, (short) chunk,
                    gainQ16, flags, scopeGen, frameCursor, hwNs, convNs);
            for (int i = 0; i < chunk; i++) {
                pktBuf.putShort(samples[pos + i]);
            }
            out.write(pktBytes, 0, A2FP_HEADER_BYTES + chunk * 2);
            pos += chunk;
            frameCursor += chunk;
            remaining -= chunk;
        }
    }

    synchronized void writeControl(short kind, long scopeGen, long hwFrame,
                                   long hwNs, long convNs) throws IOException {
        putHeader(kind, (short) 1, 16000, (short) 0, 0, 0, scopeGen, hwFrame, hwNs, convNs);
        out.write(pktBytes, 0, A2FP_HEADER_BYTES);
    }

    @Override
    public synchronized void close() throws IOException {
        try {
            out.close();
        } finally {
            pfd.close();
        }
    }
}
