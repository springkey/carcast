package com.carcast.gw;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * 前台服务：MediaProjection 抓屏 → JPEG → 存到 Live，由 HttpServer 分发。
 *
 * v1.4 新增：
 *  - 屏幕方向/尺寸变化时，用同一个 projection 重建 VirtualDisplay 与 ImageReader（r8）
 *  - 端口优先固定 8080，换端口时留痕（供界面提示更新书签）
 *  - 关键事件写入 DiagLog（onStop 原因、方向重建、帧停滞），用于定位 r7 热切换断流
 */
public class CaptureService extends Service {

    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";
    public static final String EXTRA_RES = "res";
    public static final String EXTRA_FPS = "fps";
    public static final String EXTRA_QUALITY = "quality";
    public static final String EXTRA_AUDIO = "audio";
    public static final String ACTION_STOP = "com.carcast.gw.STOP";

    private static final int NOTIF_ID = 41;
    private static final String CHANNEL = "carcast_capture";
    private static final long ORIENTATION_CHECK_MS = 1000L;
    /** 换尺寸后等这么久还没新帧才认为 resize 没生效；太短会在旋转瞬间误回滚成旧方向画布 */
    private static final long RESIZE_VERIFY_MS = 2600;
    private static final long ORIENTATION_DEBOUNCE_MS = 400L;
    private static final long FRAME_STALL_MS = 3000L;
    private static final long STALL_LOG_INTERVAL_MS = 5000L;

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread captureThread;
    private Handler captureHandler;
    private HttpServer http;
    private AudioCapture audio;
    private boolean audioEnabled = true;

    private int resLevel = 1080;
    private int targetW;
    private int targetH;
    private int dpi = 420;
    private int fpsLimit = 20;
    private int quality = 75;
    private boolean rebuilding = false;
    private int[] pendingSize = null;
    private long pendingSince = 0L;
    private boolean sessionDead = false;
    private int rebuildGeneration = 0;
    private ImageReader pendingCloseReader = null;
    private boolean frameSizeLogged = false;

    private long lastEncodeMs = 0L;
    private long statWindowStart = 0L;
    private int statFrames = 0;
    private long statBytes = 0L;
    private long lastFrameMs = 0L;
    private long lastStallLogMs = 0L;

    private final Runnable orientationTick = new Runnable() {
        public void run() {
            try {
                if (projection != null && !rebuilding) {
                    checkOrientation();
                    checkFrameStall();
                }
            } catch (Throwable ignored) {
            }
            if (captureHandler != null) {
                captureHandler.postDelayed(this, ORIENTATION_CHECK_MS);
            }
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        I18n.refresh();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            DiagLog.log("stop_by_user", null);
            shutdown();
            return START_NOT_STICKY;
        }
        try {
            startAsForeground();
        } catch (Throwable t) {
            Live.error = I18n.T("前台服务启动失败：", "Foreground service failed: ") + t.getClass().getSimpleName() + detail(t);
            DiagLog.log("foreground_failed", Live.error);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent == null) {
            Live.error = I18n.T("启动参数缺失", "Missing start parameters");
            return START_NOT_STICKY;
        }
        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA);
        audioEnabled = intent.getBooleanExtra(EXTRA_AUDIO, true);
        resLevel = intent.getIntExtra(EXTRA_RES, 1080);
        fpsLimit = intent.getIntExtra(EXTRA_FPS, 20);
        quality = intent.getIntExtra(EXTRA_QUALITY, 75);
        startCapture(resultCode, resultData);
        return START_NOT_STICKY;
    }

    private void startAsForeground() {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        b.setContentTitle(I18n.T("车映投屏正在投屏", "CarCast is casting"))
                .setContentText(I18n.T("车机浏览器访问手机地址即可查看", "Open the phone address in the car browser to view"))
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setOngoing(true);
        Notification n = b.build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, foregroundTypeMediaProjection());
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private int foregroundTypeMediaProjection() {
        try {
            return android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
        } catch (Throwable t) {
            return 32;
        }
    }

    private void startCapture(int resultCode, Intent resultData) {
        try {
            Live.sessionDead = false;
            MediaProjectionManager mgr = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mgr == null || resultData == null) {
                Live.error = I18n.T("没有拿到录屏授权", "Screen capture permission not granted");
                DiagLog.log("no_permission", null);
                shutdown();
                return;
            }

            DisplayMetrics dm = realMetrics();
            int sw = dm.widthPixels > 0 ? dm.widthPixels : 1080;
            int sh = dm.heightPixels > 0 ? dm.heightPixels : 1920;
            dpi = dm.densityDpi > 0 ? dm.densityDpi : 420;

            // 画布用屏幕真实分辨率：与镜像源比例严格一致，内容一定填满（转屏也不会四周空白）
            targetW = even(sw);
            targetH = even(sh);
            Live.w = targetW;
            Live.h = targetH;

            captureThread = new HandlerThread("carcast-capture");
            captureThread.start();
            captureHandler = new Handler(captureThread.getLooper());

            projection = mgr.getMediaProjection(resultCode, resultData);
            if (projection == null) {
                Live.error = I18n.T("录屏会话创建失败", "Failed to create the capture session");
                DiagLog.log("projection_null", null);
                shutdown();
                return;
            }
            // Android 14 起：必须先注册回调，再 createVirtualDisplay，否则抛 IllegalStateException
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    sessionDead = true;
                    Live.sessionDead = true;
                    rebuildGeneration++;
                    DiagLog.log("projection_onstop", "系统主动结束录屏会话");
                    Live.running = false;
                    // 保留 HTTP 服务与前台通知：车机页面继续「等待手机开始投屏」，回 App 点一次按钮即可恢复
                    Live.error = I18n.T("录屏会话被系统结束（切后台/锁屏/系统回收）。点「重新授权投屏」即可继续，不用重新连车机", "The system ended the capture session (backgrounded/locked/reclaimed). Tap Re-authorize cast to resume - no need to rejoin the car.");
                }

                /** Android 14+：旋转或配置变化时系统主动告知新的捕获尺寸，就地 resize，不重建会话 */
                @Override
                public void onCapturedContentResize(int width, int height) {
                    if (width <= 0 || height <= 0) return;
                    int[] want = {even(width), even(height)};
                    if (want[0] != targetW || want[1] != targetH) {
                        DiagLog.log("content_resized", width + "x" + height + " -> " + want[0] + "x" + want[1]);
                        rebuild(want[0], want[1], dpi);
                    }
                }
            }, captureHandler);

            imageReader = createReader(targetW, targetH);
            virtualDisplay = projection.createVirtualDisplay(
                    "carcast-vd", targetW, targetH, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    imageReader.getSurface(), null, captureHandler);

            startHttp();

            // 声音：Android 10+ 用 AudioPlaybackCapture 抓其他 App 播放的音频
            Live.audioOn = false;
            if (audioEnabled) {
                audio = new AudioCapture(Live.audioRing);
                Live.audioOn = audio.start(projection);
            } else {
                DiagLog.log("audio_off", "设置里关闭了声音");
            }
            Live.error = null;
            Live.running = true;
            statWindowStart = System.currentTimeMillis();
            lastFrameMs = System.currentTimeMillis();
            captureHandler.postDelayed(orientationTick, ORIENTATION_CHECK_MS);
            DiagLog.log("capture_start", Live.VERSION + " resize=1 | " + targetW + "x" + targetH
                    + " fps=" + fpsLimit + " q=" + quality + " port=" + Live.port);
        } catch (Throwable t) {
            Live.error = I18n.T("启动失败：", "Start failed: ") + t.getClass().getSimpleName() + detail(t);
            DiagLog.log("capture_failed", Live.error);
            shutdown();
        }
    }

    private ImageReader createReader(int w, int h) {
        ImageReader reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            public void onImageAvailable(ImageReader r) {
                onFrame(r);
            }
        }, captureHandler);
        return reader;
    }

    private DisplayMetrics realMetrics() {
        DisplayMetrics dm = null;
        try {
            DisplayMetrics real = new DisplayMetrics();
            WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                wm.getDefaultDisplay().getRealMetrics(real);
                dm = real;
            }
        } catch (Throwable ignored) {
            dm = null;
        }
        if (dm == null || dm.widthPixels <= 0 || dm.heightPixels <= 0) {
            dm = getResources().getDisplayMetrics();
        }
        return dm;
    }

    /** 手机横竖屏切换后，按新方向重算尺寸；尺寸变了才切换，且去抖 400ms 躲开旋转过程中的中间尺寸。 */
    private void checkOrientation() {
        if (projection == null || virtualDisplay == null || sessionDead) return;
        DisplayMetrics dm = realMetrics();
        int[] want = {even(dm.widthPixels), even(dm.heightPixels)};
        if (want[0] == targetW && want[1] == targetH) {
            pendingSize = null;
            return;
        }
        long now = System.currentTimeMillis();
        if (pendingSize == null || pendingSize[0] != want[0] || pendingSize[1] != want[1]) {
            pendingSize = want;
            pendingSince = now;
            return;
        }
        if (now - pendingSince < ORIENTATION_DEBOUNCE_MS) return;
        pendingSize = null;
        rebuild(want[0], want[1], dm.densityDpi > 0 ? dm.densityDpi : dpi);
    }

    /**
     * 方向/尺寸变化：**不能**再次调用 createVirtualDisplay。
     * Android 14（targetSdk 34）起，一个 MediaProjection 实例只允许 createVirtualDisplay 一次，
     * 第二次调用必抛 SecurityException（non-current MediaProjection），且会话就此失效。
     * 按官方推荐改为 VirtualDisplay#resize + #setSurface 就地更新，授权与会话原样保留。
     * 失败也不影响继续推流：保留旧 reader 与原尺寸，仅留痕。
     */
    private void rebuild(int w, int h, int newDpi) {
        if (virtualDisplay == null || rebuilding || sessionDead) return;
        rebuilding = true;
        final int prevW = targetW;
        final int prevH = targetH;
        final int prevDpi = dpi;
        final ImageReader prevReader = imageReader;
        ImageReader newReader = null;
        boolean swapped = false;
        try {
            newReader = createReader(w, h);
            virtualDisplay.resize(w, h, newDpi);
            virtualDisplay.setSurface(newReader.getSurface());
            imageReader = newReader;
            swapped = true;
            targetW = w;
            targetH = h;
            dpi = newDpi;
            Live.w = w;
            Live.h = h;
            Live.error = null;
            lastFrameMs = System.currentTimeMillis();
            DiagLog.log("orientation_resize", prevW + "x" + prevH + " -> " + w + "x" + h);
            scheduleVerify(newReader, prevReader, prevW, prevH, prevDpi);
        } catch (Throwable t) {
            DiagLog.log("resize_failed", t.getClass().getSimpleName() + detail(t));
        } finally {
            rebuilding = false;
            if (!swapped) closeQuietly(newReader);
        }
    }

    /**
     * 换尺寸后 2600ms 内新尺寸仍无帧，说明这台 ROM 上 resize/setSurface 没真正生效（典型表现是黑屏而非崩溃），
     * 此时把 surface 与尺寸回滚到切换前：宁可不转方向，也不让用户对着黑屏。
     */
    private void scheduleVerify(final ImageReader newReader, final ImageReader prevReader,
                                final int prevW, final int prevH, final int prevDpi) {
        if (prevReader == null) {
            closeQuietly(pendingCloseReader);
            pendingCloseReader = null;
            return;
        }
        final int gen = ++rebuildGeneration;
        if (pendingCloseReader != null && pendingCloseReader != prevReader) {
            closeQuietly(pendingCloseReader);
        }
        pendingCloseReader = prevReader;
        captureHandler.postDelayed(new Runnable() {
            public void run() {
                if (gen != rebuildGeneration || sessionDead) return;
                if (imageReader != newReader) {
                    if (pendingCloseReader == prevReader) {
                        closeQuietly(prevReader);
                        pendingCloseReader = null;
                    }
                    return;
                }
                if (System.currentTimeMillis() - lastFrameMs < RESIZE_VERIFY_MS) {
                    closeQuietly(prevReader);
                    if (pendingCloseReader == prevReader) pendingCloseReader = null;
                    return;
                }
                try {
                    virtualDisplay.setSurface(prevReader.getSurface());
                    virtualDisplay.resize(prevW, prevH, prevDpi);
                    imageReader = prevReader;
                    targetW = prevW;
                    targetH = prevH;
                    dpi = prevDpi;
                    Live.w = prevW;
                    Live.h = prevH;
                    lastFrameMs = System.currentTimeMillis();
                    closeQuietly(newReader);
                    pendingCloseReader = null;
                    DiagLog.log("resize_rollback", prevW + "x" + prevH + " (no frame in " + RESIZE_VERIFY_MS + "ms)");
                } catch (Throwable t) {
                    DiagLog.log("rollback_failed", t.getClass().getSimpleName() + detail(t));
                    closeQuietly(prevReader);
                    pendingCloseReader = null;
                }
            }
        }, RESIZE_VERIFY_MS);
    }

    private void closeQuietly(ImageReader r) {
        if (r == null) return;
        try { r.close(); } catch (Throwable ignored) {}
    }

    /** 长时间没有新帧时留痕：区分"系统不再给帧"和"编码卡住"。 */
    private void checkFrameStall() {
        if (!Live.running) return;
        long now = System.currentTimeMillis();
        if (lastFrameMs <= 0) return;
        long gap = now - lastFrameMs;
        if (gap > FRAME_STALL_MS && now - lastStallLogMs > STALL_LOG_INTERVAL_MS) {
            lastStallLogMs = now;
            DiagLog.log("frames_stalled", "no frame " + gap + "ms");
        }
    }

    private String detail(Throwable t) {
        StringBuilder sb = new StringBuilder();
        String m = t.getMessage();
        if (m != null && m.length() > 0) sb.append("：").append(m);
        StackTraceElement[] st = t.getStackTrace();
        if (st != null && st.length > 0) {
            String cls = st[0].getClassName();
            int dot = cls.lastIndexOf('.');
            if (dot > 0) cls = cls.substring(dot + 1);
            sb.append(" @").append(cls).append(":").append(st[0].getLineNumber());
        }
        return sb.toString();
    }

    private void startHttp() {
        if (http != null) return;
        // 优先 8080，书签才稳定；真被占用才依次后移
        int[] ports = new int[]{8080, 8081, 8082, 8090};
        for (int i = 0; i < ports.length; i++) {
            int p = ports[i];
            HttpServer s = new HttpServer(this);
            try {
                s.start(p);
                http = s;
                if (p != 8080) DiagLog.log("port_changed", "8080 busy, using " + p);
                return;
            } catch (Exception e) {
                s.stop();
            }
        }
        Live.error = I18n.T("端口被占用，无法开启本地服务", "Port is in use; local service cannot start");
        DiagLog.log("port_failed", Live.error);
    }

    private static int even(int v) {
        return Math.max(2, v & ~1);
    }

    private int[] fitSize(int sw, int sh, int res) {
        int w;
        int h;
        if (res <= 0) {
            w = sw;
            h = sh;
        } else if (sw >= sh) {
            h = res;
            w = Math.round(res * (float) sw / (float) sh);
        } else {
            w = res;
            h = Math.round(res * (float) sh / (float) sw);
        }
        w = Math.max(2, w & ~1);
        h = Math.max(2, h & ~1);
        return new int[]{w, h};
    }

    private void onFrame(ImageReader reader) {
        if (reader != imageReader) return;   // 切换后的旧 reader 回调，直接丢弃
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null) return;

            long now = System.currentTimeMillis();
            long minInterval = 1000L / Math.max(1, fpsLimit);
            if (now - lastEncodeMs < minInterval) {
                return;
            }
            lastEncodeMs = now;

            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int width = image.getWidth();
            int height = image.getHeight();
            // 车机点来的归一化坐标按画布尺寸换算成屏幕像素（画布=屏幕真实分辨率）
            Live.shotW = width;
            Live.shotH = height;
            int rowPadding = rowStride - pixelStride * width;

            Bitmap bmp;
            if (rowPadding <= 0) {
                bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                bmp.copyPixelsFromBuffer(buffer);
            } else {
                int paddedWidth = width + rowPadding / pixelStride;
                Bitmap padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888);
                padded.copyPixelsFromBuffer(buffer);
                bmp = Bitmap.createBitmap(padded, 0, 0, width, height);
                padded.recycle();
            }

            // 画布是真实分辨率（内容填满），发送前按档位缩放；档位 0 即原画不缩
            Bitmap out = bmp;
            if (resLevel > 0 && Math.min(width, height) > resLevel) {
                float k = resLevel / (float) Math.min(width, height);
                int ow = Math.max(2, ((int) (width * k)) & ~1);
                int oh = Math.max(2, ((int) (height * k)) & ~1);
                out = Bitmap.createScaledBitmap(bmp, ow, oh, true);
            }
            if (out.getWidth() != Live.w || out.getHeight() != Live.h) {
                Live.w = out.getWidth();
                Live.h = out.getHeight();
                if (!frameSizeLogged) {
                    frameSizeLogged = true;
                    DiagLog.log("frame_size", "canvas " + width + "x" + height
                            + " send " + Live.w + "x" + Live.h);
                }
            }
            ByteArrayOutputStream bo = new ByteArrayOutputStream(1 << 16);
            out.compress(Bitmap.CompressFormat.JPEG, quality, bo);
            if (out != bmp) out.recycle();
            bmp.recycle();
            byte[] jpeg = bo.toByteArray();

            Live.frame = jpeg;
            Live.seq = Live.seq + 1;
            lastFrameMs = now;

            statFrames++;
            statBytes += jpeg.length;
            long window = now - statWindowStart;
            if (window >= 1000L) {
                Live.fps = statFrames * 1000f / window;
                Live.kbps = (statBytes * 8f / 1000f) / (window / 1000f);
                statFrames = 0;
                statBytes = 0;
                statWindowStart = now;
            }
        } catch (Throwable ignored) {
        } finally {
            if (image != null) {
                try {
                    image.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void shutdown() {
        Live.running = false;
        if (captureHandler != null) {
            captureHandler.removeCallbacks(orientationTick);
        }
        if (audio != null) {
            audio.stop();
            audio = null;
        }
        Live.audioOn = false;
        if (http != null) {
            http.stop();
            http = null;
        }
        if (virtualDisplay != null) {
            try {
                virtualDisplay.release();
            } catch (Throwable ignored) {
            }
            virtualDisplay = null;
        }
        if (imageReader != null) {
            try {
                imageReader.close();
            } catch (Throwable ignored) {
            }
            imageReader = null;
        }
        if (projection != null) {
            try {
                projection.stop();
            } catch (Throwable ignored) {
            }
            projection = null;
        }
        if (captureThread != null) {
            try {
                captureThread.quitSafely();
            } catch (Throwable ignored) {
            }
            captureThread = null;
            captureHandler = null;
        }
        Live.frame = null;
        Live.clients = 0;
        DiagLog.log("service_stopped", null);
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, I18n.T("投屏中", "Casting"), NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }
}