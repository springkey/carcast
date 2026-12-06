package com.carcast.gw;

/** 进程内共享的运行时状态。Activity 与 Service 之间靠它通行，避免广播开销。 */
public final class Live {

    public static final String VERSION = "1.10.2";

    public static volatile boolean running = false;
    public static volatile int port = 8080;
    public static volatile int w = 0;
    public static volatile int h = 0;
    public static volatile float fps = 0f;
    public static volatile float kbps = 0f;
    public static volatile int clients = 0;
    public static volatile String error = null;

    /** 诊断计数：区分「车机的包根本没到」与「包到了但按 https 访问」 */
    /** https 自签入口端口（0 = 未启动） */
    public static volatile int sslPort = 0;
    /** 录屏会话被系统结束过（Android 14 一次性 token），需要用户再点一次授权才能恢复 */
    public static volatile boolean sessionDead = false;

    public static volatile int tcpIn = 0;
    public static volatile int requests = 0;
    public static volatile int tlsProbe = 0;
    public static volatile String lastReq = null;

    /** 音频：ADTS 帧环形缓冲与开关状态 */
    public static final AudioRing audioRing = new AudioRing();
    public static volatile boolean audioOn = false;

    /** 最新一帧 JPEG */
    public static volatile byte[] frame = null;
    public static volatile long seq = 0L;

    // 车机控制（v1.8.0）：无障碍服务是否就绪、已注入事件数、画布真实尺寸（归一化坐标的换算基准）
    public static volatile boolean ctrlOn = false;
    public static volatile int inputCount = 0;
    public static volatile int shotW = 0;
    public static volatile int shotH = 0;

    private Live() {}
}