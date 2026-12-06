package com.carcast.gw;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.os.Build;

import java.nio.ByteBuffer;

/**
 * 采集"手机里其他应用正在播放的声音"（Android 10+ AudioPlaybackCapture），
 * 编码为 AAC-LC 128kbps，按 ADTS 帧写入 AudioRing，供 /audio 流直接给浏览器 <audio> 播放。
 *
 * 注意：受系统限制，设置了"禁止被录制"的 App（如部分音乐/视频客户端）其声音抓不到；
 * 通话、系统提示音等非 MEDIA/GAME/USAGE_UNKNOWN 的音频也不会被捕获。
 */
public final class AudioCapture {

    private static final int SAMPLE_RATE = 48000;
    private static final int CHANNELS = 2;
    private static final int BITRATE = 128000;
    private static final long DEQUEUE_TIMEOUT_US = 10000L;

    private final AudioRing ring;
    private AudioRecord record;
    private MediaCodec encoder;
    private Thread thread;
    private volatile boolean running = false;

    public AudioCapture(AudioRing ring) {
        this.ring = ring;
    }

    public boolean start(MediaProjection projection) {
        if (Build.VERSION.SDK_INT < 29) {
            DiagLog.log("audio_skip", "需 Android 10 及以上");
            return false;
        }
        try {
            AudioPlaybackCaptureConfiguration cfg = new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build();
            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build();
            int min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(min * 2, 16384);
            record = new AudioRecord.Builder()
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(bufSize)
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build();
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                DiagLog.log("audio_failed", "AudioRecord 初始化失败 state=" + record.getState());
                release();
                return false;
            }
            MediaFormat out = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS);
            out.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            out.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE);
            out.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            encoder.configure(out, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();
            record.startRecording();
            running = true;
            thread = new Thread(new Runnable() {
                public void run() {
                    loop();
                }
            }, "carcast-audio");
            thread.setDaemon(true);
            thread.start();
            DiagLog.log("audio_start", SAMPLE_RATE + "Hz " + CHANNELS + "ch " + (BITRATE / 1000) + "kbps AAC");
            return true;
        } catch (Throwable t) {
            DiagLog.log("audio_failed", t.getClass().getSimpleName() + ": " + brief(t.getMessage()));
            release();
            return false;
        }
    }

    public void stop() {
        running = false;
        Thread t = thread;
        thread = null;
        if (t != null) {
            try {
                t.join(800);
            } catch (InterruptedException ignored) {
            }
        }
        release();
        DiagLog.log("audio_stop", null);
    }

    private void loop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        byte[] pcm = new byte[8192];
        long ptsUs = 0;
        while (running) {
            try {
                int inIdx = encoder.dequeueInputBuffer(DEQUEUE_TIMEOUT_US);
                if (inIdx >= 0) {
                    ByteBuffer ib = encoder.getInputBuffer(inIdx);
                    if (ib != null) {
                        ib.clear();
                        int cap = Math.min(pcm.length, ib.remaining());
                        int n = record.read(pcm, 0, cap);
                        if (n > 0) {
                            ib.put(pcm, 0, n);
                            encoder.queueInputBuffer(inIdx, 0, n, ptsUs, 0);
                            ptsUs += n * 1000000L / (SAMPLE_RATE * CHANNELS * 2);
                        } else {
                            encoder.queueInputBuffer(inIdx, 0, 0, ptsUs, 0);
                        }
                    }
                }
                int outIdx = encoder.dequeueOutputBuffer(info, 0);
                while (outIdx >= 0) {
                    if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        ByteBuffer ob = encoder.getOutputBuffer(outIdx);
                        if (ob != null) {
                            ob.position(info.offset);
                            ob.limit(info.offset + info.size);
                            byte[] aac = new byte[info.size];
                            ob.get(aac);
                            byte[] frame = adts(aac);
                            ring.write(frame, 0, frame.length);
                        }
                    }
                    encoder.releaseOutputBuffer(outIdx, false);
                    outIdx = encoder.dequeueOutputBuffer(info, 0);
                }
            } catch (Throwable t) {
                DiagLog.log("audio_err", t.getClass().getSimpleName() + ": " + brief(t.getMessage()));
                break;
            }
        }
    }

    /** AAC 原始帧 → ADTS（7 字节头），浏览器才能按 audio/aac 边收边播 */
    private static byte[] adts(byte[] aac) {
        int len = aac.length + 7;
        byte[] out = new byte[len];
        int profile = 1;      // AAC LC：ADTS 里写 profile-1
        int freqIdx = 3;      // 48000Hz
        int chanCfg = 2;
        out[0] = (byte) 0xFF;
        out[1] = (byte) 0xF1;                                     // MPEG-4, layer 0, 无 CRC
        out[2] = (byte) ((profile << 6) | (freqIdx << 2) | (chanCfg >> 2));
        out[3] = (byte) (((chanCfg & 3) << 6) | ((len >> 11) & 0x03));
        out[4] = (byte) ((len >> 3) & 0xFF);
        out[5] = (byte) (((len & 7) << 5) | 0x1F);
        out[6] = (byte) 0xFC;
        System.arraycopy(aac, 0, out, 7, aac.length);
        return out;
    }

    private void release() {
        if (record != null) {
            try {
                record.stop();
            } catch (Throwable ignored) {
            }
            try {
                record.release();
            } catch (Throwable ignored) {
            }
            record = null;
        }
        if (encoder != null) {
            try {
                encoder.stop();
            } catch (Throwable ignored) {
            }
            try {
                encoder.release();
            } catch (Throwable ignored) {
            }
            encoder = null;
        }
    }

    private static String brief(String s) {
        if (s == null) return "";
        String one = s.replace('\n', ' ');
        return one.length() > 80 ? one.substring(0, 80) : one;
    }
}
