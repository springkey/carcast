package com.carcast.gw;

/**
 * 音频环形缓冲：AudioCapture 写入 ADTS 帧，/audio 客户端各自按偏移读取。
 * 客户端落后超过缓冲容量时返回 -1，由调用方跳到最新位置，保证"实时优先、丢旧不卡"。
 */
public final class AudioRing {

    private static final int CAP = 1024 * 1024;   // 1MB ≈ 64s @128kbps

    private final byte[] buf = new byte[CAP];
    private long written = 0;

    public synchronized void write(byte[] d, int off, int len) {
        if (d == null || len <= 0) return;
        if (len > CAP) {
            off += len - CAP;
            len = CAP;
        }
        int pos = (int) (written % CAP);
        int first = Math.min(len, CAP - pos);
        System.arraycopy(d, off, buf, pos, first);
        if (len > first) System.arraycopy(d, off + first, buf, 0, len - first);
        written += len;
    }

    public synchronized long written() {
        return written;
    }

    /**
     * 从 from 起读最多 max 字节。
     *
     * @return >0 实际读取长度；0 暂无新数据；-1 落后超过容量，调用方应跳到 written()
     */
    public synchronized int read(long from, byte[] dst, int max) {
        if (from >= written) return 0;
        if (from < written - CAP) return -1;
        int n = (int) Math.min(written - from, max);
        if (n <= 0) return 0;
        int pos = (int) (from % CAP);
        int first = Math.min(n, CAP - pos);
        System.arraycopy(buf, pos, dst, 0, first);
        if (n > first) System.arraycopy(buf, 0, dst, first, n - first);
        return n;
    }
}
