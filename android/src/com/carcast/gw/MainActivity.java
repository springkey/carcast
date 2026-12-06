package com.carcast.gw;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.AbsListView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.content.pm.PackageManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 主界面（v1.5.0 重构）。
 *
 * 布局：固定标题栏（车映投屏 + 右上角设置）→ 正文三步引导
 *   ① 手机连接车机热点（右侧直达 Wi-Fi 设置）
 *   ② 开始投屏（全屏幕 / 按应用，默认全屏）
 *   ③ 车机浏览器输入地址（地址 + 复制）
 * 投屏参数、怎么用、说明、诊断日志全部收进右上角「设置」。
 *
 * 「按应用」依赖 Android 14 的 MediaProjectionConfig：#createConfigForUserChoice 会让系统
 * 在授权弹窗里再给一次T("整个屏幕 / 单个应用", "Entire screen / Single app")的选择；#createConfigForDefaultDisplay 直接全屏。
 */
public class MainActivity extends Activity {

    private static final int REQ_CAPTURE = 3001;
    private static final int REQ_AUDIO_PERM = 3002;
    private static final int REQ_NOTIF = 3003;

    /** 首启隐私同意与投屏参数都放这一份私有 SharedPreferences */
    /** 商店后台与隐私政策里登记的联系邮箱，只用于展示 */
    private static final String MAIL = "173472163@qq.com";

    private static final String SP_NAME = "carcast";
    private static final String SP_PRIVACY = "privacy_ok";

    private static final int C_BG = 0xFF0B0D10;
    private static final int C_CARD = 0xFF14171C;
    private static final int C_TXT = 0xFFF4F5F7;
    private static final int C_SUB = 0xFF8D94A1;
    private static final int C_DIM = 0xFF6B7280;
    private static final int C_LINE = 0xFF232833;
    private static final int C_BLUE = 0xFF3B7DFF;
    private static final int C_GREEN = 0xFF38D39F;
    private static final int C_WARN = 0xFFF2B544;
    private static final int C_BAD = 0xFFF2606A;

    private TextView addrView;
    private TextView sslView;
    private TextView statusView;
    private TextView portWarnView;
    private Button actionBtn;
    private RadioButton modeFull;
    private RadioButton modeApp;
    private int verTaps = 0;
    private long verTapAt = 0;
    private Spinner spRes;
    private Spinner spFps;
    private Spinner spQuality;
    /** 投屏参数记忆（0/1/2 对应三个下拉项），设置里改完关掉再开不会被重置 */
    private static final int DEFAULT_PORT = 8080;
    private int pRes = 1;   // 默认 1080p
    private int pFps = 1;
    private int pQual = 1;
    /** 是否把手机声音一起传过去（Android 10+ 需要录音权限） */
    private boolean pAudio = true;
    private CheckBox cbAudio;
    /** 多网卡候选地址；点地址可切换（手机同时连热点/家庭 Wi-Fi 时常取错网卡） */
    private List<String> ipOptions = new ArrayList<String>();
    private int ipIndex = 0;

    /** 跟随系统语言：中文系统用中文，其余用英文（系统切语言会重建 Activity，这里每次都重读） */
    private static void refreshLang() {
        I18n.refresh();
    }

    static String T(String zh, String en) {
        return I18n.T(zh, en);
    }

    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Runnable tick = new Runnable() {
        public void run() {
            refresh();
            ui.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        refreshLang();
        setContentView(buildUi());
        gatePrivacy();
        ensureNotifPermission();
    }

    // ---------------------------------------------------------------- 合规：隐私同意与通知权限

    private SharedPreferences prefs() {
        return getSharedPreferences(SP_NAME, MODE_PRIVATE);
    }

    /** 首启必须先同意隐私政策；不同意就退出，不做任何采集 */
    private void gatePrivacy() {
        if (prefs().getBoolean(SP_PRIVACY, false)) return;
        showPrivacy(true);
    }

    /** 隐私政策正文放在 assets，中英各一份，跟着系统语言走；也便于商店后台复用同一份文本 */
    private String privacyText() {
        String f = I18n.EN ? "privacy-en.txt" : "privacy-zh.txt";
        InputStream in = null;
        try {
            in = getAssets().open(f);
            InputStreamReader rd = new InputStreamReader(in, "UTF-8");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            char[] buf = new char[4096];
            int n;
            while ((n = rd.read(buf)) > 0) {
                bo.write(new String(buf, 0, n).getBytes("UTF-8"));
            }
            return bo.toString("UTF-8");
        } catch (Throwable e) {
            DiagLog.log("privacy_read_fail", f + " " + e.getClass().getSimpleName());
            return T("隐私政策读取失败，请重新安装应用。", "The privacy policy could not be read. Please reinstall the app.");
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** gate=true 时是首启同意框（同意/不同意退出），false 时是设置里回看的只读弹框 */
    private void showPrivacy(final boolean gate) {
        ScrollView sc = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(privacyText());
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTextColor(C_SUB);
        tv.setLineSpacing(dp(4), 1f);
        tv.setPadding(dp(20), dp(14), dp(20), dp(14));
        sc.addView(tv);

        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle(T("隐私政策", "Privacy policy"));
        b.setView(sc);
        if (gate) {
            b.setCancelable(false);
            b.setPositiveButton(T("同意并继续", "Agree and continue"), new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    prefs().edit().putBoolean(SP_PRIVACY, true).apply();
                    DiagLog.log("privacy_ok", null);
                }
            });
            b.setNegativeButton(T("不同意，退出", "Disagree, exit"), new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    DiagLog.log("privacy_declined", null);
                    finish();
                }
            });
        } else {
            b.setPositiveButton(T("关闭", "Close"), null);
        }
        b.show();
    }

    /** Android 13 起通知要运行时授权：投屏状态通知靠它，拒绝也不影响投屏，只是看不到通知 */
    private void ensureNotifPermission() {
        if (Build.VERSION.SDK_INT < 33) return;
        try {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED) return;
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        } catch (Throwable e) {
            DiagLog.log("notif_perm_fail", e.getClass().getSimpleName());
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        ui.post(tick);
    }

    @Override
    protected void onStop() {
        ui.removeCallbacks(tick);
        super.onStop();
    }

    // ---------------------------------------------------------------- 界面构建

    private View buildUi() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(C_BG);
        outer.addView(buildHeader());

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        outer.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(18), dp(4), dp(18), dp(40));
        scroll.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        body.addView(cardConnect());
        body.addView(cardStart());
        body.addView(cardAddress());
        body.addView(footHint());
        return outer;
    }

    /** 固定标题栏：左侧产品名，右侧设置，二者并列 */
    private View buildHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(C_BG);
        header.setPadding(dp(20), dp(14), dp(14), dp(8));

        TextView title = text(T("车映投屏", "CarCast"), 23, C_TXT, true);
        header.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button setBtn = new Button(this);
        setBtn.setText(T("设置", "Settings"));
        setBtn.setAllCaps(false);
        setBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        setBtn.setTextColor(0xFFC7CCD6);
        setBtn.setBackground(rounded(C_LINE, 12));
        setBtn.setPadding(dp(12), 0, dp(12), 0);
        // 宽度按英文 "Settings" 留量：比中文「设置」多两个英文字符的宽度（78 → 92dp）
        header.addView(setBtn, new LinearLayout.LayoutParams(dp(92), dp(40)));
        setBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                openSettings();
            }
        });
        return header;
    }

    /** 步骤 1：连接车机热点，右侧直达 Wi-Fi 设置 */
    private View cardConnect() {
        LinearLayout card = card();
        card.addView(stepHead("1", T("手机连接车机热点", "Phone joins the car hotspot"),
                T("车机「设置 → 连接」开启热点，这台手机连上它", "Turn on the hotspot on the car (Settings → Connectivity), then join it from this phone")));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(16);
        row.setLayoutParams(rlp);

        row.addView(text(T("点右侧按钮直达 Wi-Fi 列表，连上后返回本页", "Tap the button to open Wi-Fi, then come back here"), 13, C_DIM, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button wifiBtn = new Button(this);
        wifiBtn.setText(T("打开 Wi-Fi", "Open Wi-Fi"));
        wifiBtn.setAllCaps(false);
        wifiBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        wifiBtn.setTextColor(Color.WHITE);
        wifiBtn.setBackground(rounded(C_BLUE, 13));
        row.addView(wifiBtn, new LinearLayout.LayoutParams(dp(120), dp(46)));
        wifiBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                openWifiSettings();
            }
        });

        card.addView(row);
        return card;
    }

    /** 步骤 2：选择投屏范围并开始 */
    private View cardStart() {
        LinearLayout card = card();
        card.addView(stepHead("2", T("开始投屏", "Start cast"),
                T("先选投屏范围，再点下面的开始按钮", "Pick a range, then tap Start below")));

        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = dp(12);
        group.setLayoutParams(glp);

        modeFull = radio(T("全屏幕投屏", "Entire screen"), true);
        group.addView(modeFull, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        modeApp = radio(T("按应用投屏", "Single app"), false);
        if (Build.VERSION.SDK_INT >= 34) {
            modeApp = radio(T("按应用投屏（只投一个 App）", "Single app (one app only)"), false);
        } else {
            modeApp = radio(T("按应用投屏（需 Android 14 及以上）", "Single app (Android 14+)"), false);
            modeApp.setEnabled(false);
            modeApp.setTextColor(0xFF5D6470);
        }
        group.addView(modeApp, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // RadioGroup 在动态 addView 时偶发两个都显示选中（会让T("按应用", "By app")被误判为已选），这里显式互斥兜底
        modeFull.setId(1001);
        modeApp.setId(1002);
        View.OnClickListener modeClick = new View.OnClickListener() {
            public void onClick(View v) {
                boolean full = v == modeFull;
                modeFull.setChecked(full);
                modeApp.setChecked(!full);
            }
        };
        modeFull.setOnClickListener(modeClick);
        modeApp.setOnClickListener(modeClick);
        card.addView(group);

        actionBtn = new Button(this);
        actionBtn.setText(T("开始投屏", "Start cast"));
        actionBtn.setAllCaps(false);
        actionBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        actionBtn.setTextColor(Color.WHITE);
        actionBtn.setTypeface(null, Typeface.BOLD);
        actionBtn.setBackground(rounded(C_BLUE, 14));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        blp.topMargin = dp(14);
        card.addView(actionBtn, blp);
        actionBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                onActionClick();
            }
        });

        statusView = text("", 13, C_SUB, false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(12);
        card.addView(statusView, slp);
        return card;
    }

    /** 步骤 3：车机浏览器输入地址 */
    private View cardAddress() {
        LinearLayout card = card();
        card.addView(stepHead("3", T("车机浏览器输入地址", "Open the address in the car browser"),
                T("输入下面这行（https，证书提示点「继续前往」）", "Type the line below (https; tap Continue on the certificate warning)")));

        // 地址整行独占，避免长 IP 被右侧按钮挤断；复制按钮放到下一行右对齐
        addrView = text(T("未连接网络", "Not connected"), 18, 0xFF5D6470, true);
        addrView.setTextIsSelectable(false);
        addrView.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (ipOptions.size() > 1) {
                    ipIndex = (ipIndex + 1) % ipOptions.size();
                    refresh();
                    Toast.makeText(MainActivity.this, T("已切换到本机另一张网卡的地址", "Switched to another NIC address"), Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(MainActivity.this, T("本机只有一个可用地址", "Only one address available"), Toast.LENGTH_SHORT).show();
                }
            }
        });
        addrView.setPadding(dp(13), dp(11), dp(13), dp(11));
        addrView.setBackground(rounded(0xFF1B1F26, 12));
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(14);
        card.addView(addrView, alp);

        // 明文 http 备用入口：主地址走 https（车机把 http 自动升级成 https，主端口讲 TLS）
        sslView = text("", 12, C_DIM, false);
        sslView.setPadding(dp(13), dp(9), dp(13), dp(10));
        sslView.setBackground(rounded(0xFF15181E, 12));
        sslView.setVisibility(View.GONE);
        LinearLayout.LayoutParams slp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp2.topMargin = dp(8);
        card.addView(sslView, slp2);
        sslView.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                copyHttpsAddress();
            }
        });

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);

        Button copyBtn = new Button(this);
        copyBtn.setText(T("复制地址", "Copy address"));
        copyBtn.setAllCaps(false);
        copyBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        copyBtn.setTextColor(0xFFC7CCD6);
        copyBtn.setBackground(rounded(C_LINE, 12));
        copyBtn.setPadding(dp(10), 0, dp(10), 0);
        // 复制地址：留出英文 "Copy address" 的宽度（100 → 128dp）
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(128), dp(42));
        clp.topMargin = dp(10);
        btnRow.addView(copyBtn, clp);

        btnRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(btnRow);
        copyBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                copyPrimaryAddress();
            }
        });

        portWarnView = text("", 12, C_WARN, false);
        portWarnView.setVisibility(View.GONE);
        LinearLayout.LayoutParams pwlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pwlp.topMargin = dp(10);
        card.addView(portWarnView, pwlp);

        TextView tip = text(T("先在手机浏览器里打开这个地址：能看到「等待手机开始投屏」就说明手机端正常，再去车机打开。\n", "Open this address in the phone browser first: if you see the waiting screen, the phone side is fine — then open it in the car.\n")
                + T("建议在车机浏览器里存为书签，下次一键打开；手机重新开始投屏后，车机页面会自动恢复，不用刷新。", "Tip: bookmark it in the car browser. After the phone restarts casting, the car page recovers by itself — no refresh needed.")
                + (ipOptions.size() > 1 ? T("\n本机有多个地址，点上面的地址可切换。", "\nMultiple addresses detected; tap the address above to switch.") : ""),
                12, C_DIM, false);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(10);
        card.addView(tip, tlp);
        return card;
    }

    private View footHint() {
        TextView t = text(T("画面只在手机与车机之间的局域网内传输，不经过任何服务器，也不需要联网。", "Video stays on the local network between phone and car — no servers, no internet needed."),
                12, C_DIM, false);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(18);
        t.setLayoutParams(p);
        return t;
    }

    // ---------------------------------------------------------------- 设置弹窗

    /** 关于车映投屏：版本号、是否最新、作者；诊断日志彩蛋随版本号一起搬到这里 */
    private void showAbout() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(10), dp(20), dp(12));

        box.addView(text(T("车映投屏", "CarCast"), 20, C_TXT, true));
        TextView sub = text(T("把手机屏幕投到车机浏览器，车机端不用装任何东西。", "Cast your phone screen to the car browser; nothing to install on the car."), 12, C_SUB, false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(6);
        box.addView(sub, slp);

        String code = "";
        try {
            code = String.valueOf(getPackageManager().getPackageInfo(getPackageName(), 0).versionCode);
        } catch (Throwable ignored) {
        }
        final TextView verBtn = text(T("版本 ", "Version ") + Live.VERSION
                + (code.length() > 0 ? "（versionCode " + code + "）" : ""), 15, C_TXT, false);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = dp(14);
        box.addView(verBtn, vlp);

        boolean online = hasNetwork();
        TextView latest = text(online
                ? T("最新版本：已是最新（本地记录 ", "Latest: up to date (local record ") + Live.VERSION + "）"
                : T("最新版本：未联网，无法核验（本地记录 ", "Latest: offline, cannot verify (local record ") + Live.VERSION + "）",
                13, online ? C_GREEN : C_WARN, false);
        LinearLayout.LayoutParams llp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp2.topMargin = dp(6);
        box.addView(latest, llp2);

        TextView author = text(T("作者：GW", "Author: GW"), 14, C_TXT, false);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(12);
        box.addView(author, alp);

        // 联系邮箱紧跟在作者下面，与隐私政策里的联系方式保持一致
        TextView mail = text(T("联系邮箱：" + MAIL, "Email: " + MAIL), 14, C_SUB, false);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(6);
        box.addView(mail, mlp);

        // 彩蛋：连点版本 3 次显示诊断日志入口（原在设置页，随版本号一起搬来）
        final Button logBtn = new Button(this);
        logBtn.setText(T("查看诊断日志", "View diagnostics"));
        logBtn.setAllCaps(false);
        logBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        logBtn.setTextColor(0xFFC7CCD6);
        logBtn.setBackground(rounded(C_LINE, 12));
        logBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams lbp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        lbp.topMargin = dp(12);
        box.addView(logBtn, lbp);
        logBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showLog();
            }
        });
        verBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                long now = System.currentTimeMillis();
                if (now - verTapAt > 2000) verTaps = 0;
                verTapAt = now;
                verTaps++;
                if (verTaps >= 3) {
                    verTaps = 0;
                    logBtn.setVisibility(View.VISIBLE);
                    Toast.makeText(MainActivity.this, T("已显示「查看诊断日志」", "Diagnostics entry shown"), Toast.LENGTH_SHORT).show();
                }
            }
        });

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this)
                .setTitle(T("关于车映投屏", "About CarCast"))
                .setView(sv)
                .setNegativeButton(T("关闭", "Close"), null)
                .show();
    }

    /** 有没有可用网络（只用来区分「能核验」与「未联网」，不做实际联网查询） */
    private boolean hasNetwork() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 使用说明：原「怎么用」+「说明」两块收进独立弹框，设置页因此短一截 */
    private void showManual() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(6), dp(18), dp(10));
        box.addView(sectionTitle(T("怎么用", "How to use"), true));
        box.addView(text(T("1 · 车机「设置 → 连接」开启热点，这台手机连上该热点（第 1 步的按钮可直接跳到 Wi-Fi 列表）。\n", "1 · Turn on the hotspot on the car (Settings → Connectivity); the button in step 1 opens the Wi-Fi list.\n")
                + T("2 · 回到本页，在第 2 步选「全屏幕投屏」或「按应用投屏」，点「开始投屏」，系统弹录屏授权时选「立即开始」。\n", "2 · Back here, pick Entire screen or Single app in step 2, tap Start cast, and accept the system capture prompt.\n")
                + T("3 · 车机浏览器地址栏输入第 3 步显示的地址（例如 https://192.168.66.136:8080），进去后点画面唤出工具条。\n", "3 · In the car browser type the address from step 3 (e.g. https://192.168.66.136:8080); tap the picture to show the toolbar.\n")
                + T("4 · 车机页面会自己等待与重连，手机重新开始投屏后不需要刷新车机页面。\n", "4 · The car page waits and reconnects by itself; no need to refresh it after restarting the cast.\n")
                + T("5 · 停止投屏请回到本 App 点「停止投屏」。", "5 · To stop, come back to this app and tap Stop cast."), 13, C_SUB, false));

        box.addView(sectionTitle(T("说明", "Notes"), false));
        box.addView(text(T("· 车机页默认按「适应」显示：整幅可见、四周留黑；想贴边满屏就点「填充」。\n", "· The car page defaults to Fit: the whole screen is visible with black bars; tap Fill to crop to the edges.\n")
                + T("· 投屏在后台进行，切到微信、地图、视频 App 都能继续投，锁屏则画面停在最后一帧。\n", "· Casting runs in the background — switching to chat, maps or video apps keeps it going; the picture freezes on the last frame when the phone locks.\n")
                + T("· 手机横竖屏切换后会自动适配车机屏幕，无需重新投屏。\n", "· Landscape/portrait changes adapt automatically; no need to restart the cast.\n")
                + T("· 「按应用投屏」需要 Android 14 及以上，系统会在授权时再让你挑具体哪个 App；低版本系统只能全屏投。\n", "· Single app needs Android 14+; the system asks which app during authorization. Older systems can only cast the whole screen.\n")
                + T("· 这个授权页由系统绘制：页里「共享一个应用 / 整个屏幕」的下拉是系统的最后确认入口，App 无法预设或隐藏。\n", "· That prompt belongs to the system: the one app / entire screen dropdown there is its final switch; apps cannot preset or hide it.\n")
                + T("· 默认 1080p / 20 帧 / 质量 75，若车机上卡顿，先降帧率或质量。\n", "· Defaults: 1080p / 20 fps / quality 75. If the car stutters, lower fps or quality first.\n")
                + T("· 上面三个参数改完会在下一次点「开始投屏」时生效，正在投屏时不受影响。\n", "· These three parameters apply on the next Start cast; the running cast is unaffected.\n")
                + T("· 车机打不开地址时按顺序查：① 点上面的「连接自检」；② 用手机浏览器打开同一地址自测；③ 关掉手机上的 VPN / 代理；④ 车机热点若开了「访客网络 / 设备隔离」就关掉。", "· If the car cannot open the address, check in order: ① tap Self-check above; ② open the same address in the phone browser; ③ turn off VPN/proxy on the phone; ④ turn off guest network / AP isolation on the hotspot."), 12, C_DIM, false));

        ScrollView sv = new ScrollView(this);
        sv.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle(T("使用说明", "User guide"))
                .setView(sv)
                .setNegativeButton(T("关闭", "Close"), null)
                .show();
    }

    private void openSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(6), dp(18), dp(10));

        box.addView(sectionTitle(T("投屏参数", "Cast settings"), true));

        spRes = spinner(new String[]{T("720p（流畅）", "720p (smooth)"), T("1080p（清晰，推荐）", "1080p (sharp, recommended)"), T("原画（最吃性能）", "Native (heaviest)")}, pRes);
        spFps = spinner(new String[]{T("15 帧", "15 fps"), T("20 帧（推荐）", "20 fps (recommended)"), T("30 帧", "30 fps")}, pFps);
        spQuality = spinner(new String[]{T("画质 60", "Quality 60"), T("画质 75（推荐）", "Quality 75 (recommended)"), T("画质 90", "Quality 90")}, pQual);
        bindParam(spRes, 0);
        bindParam(spFps, 1);
        bindParam(spQuality, 2);

        LinearLayout params = new LinearLayout(this);
        params.setOrientation(LinearLayout.VERTICAL);
        params.setBackground(rounded(C_CARD, 14));
        params.setPadding(dp(14), dp(12), dp(14), dp(14));
        params.addView(paramRow(T("分辨率", "Resolution"), spRes));
        params.addView(paramRow(T("帧率", "Frame rate"), spFps));
        params.addView(paramRow(T("JPEG 质量", "JPEG quality"), spQuality));
        cbAudio = new CheckBox(this);
        cbAudio.setText(T("传输手机声音", "Send phone audio"));
        cbAudio.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        cbAudio.setTextColor(0xFFC7CCD6);
        cbAudio.setChecked(pAudio);
        cbAudio.setButtonTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{C_BLUE, 0xFF7C8492}));
        if (Build.VERSION.SDK_INT < 29) {
            cbAudio.setEnabled(false);
            cbAudio.setTextColor(0xFF5D6470);
            cbAudio.setText(T("传输手机声音（需 Android 10 及以上）", "Send phone audio (Android 10+)"));
        }
        cbAudio.setPadding(dp(4), dp(12), 0, 0);
        cbAudio.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                pAudio = checked;
            }
        });
        params.addView(cbAudio, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(params, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- 车机控制（v1.8.1）：无障碍授权引导，含「由受限设置控制」的解除步骤 ----
        box.addView(sectionTitle(T("车机控制", "Car control"), false));
        LinearLayout ctrlCard = new LinearLayout(this);
        ctrlCard.setOrientation(LinearLayout.VERTICAL);
        ctrlCard.setBackground(rounded(C_CARD, 14));
        ctrlCard.setPadding(dp(14), dp(12), dp(14), dp(14));
        ctrlCard.addView(text(Live.ctrlOn
                ? T("已开启 · 车机网页可以点击、滑动操作这台手机", "On · the car page can tap and swipe this phone")
                : T("未开启 · 车机网页只能看画面，不能操作手机", "Off · the car page can only watch the picture"), 13,
                Live.ctrlOn ? C_GREEN : C_SUB, false));

        TextView ctrlHint = text(T("无障碍列表里若显示灰色「由受限设置控制」（侧载安装的 App 都会被这样限制）：\n", "If the accessibility list shows a grey \'Controlled by restricted setting\' (sideloaded apps are limited like this):\n")
                + T("① 先点一次那个灰项，弹出「受限设置」后点确定——这一步不能省，系统要靠它才放出解锁入口\n", "1) Tap that grey item once; when the Restricted setting dialog appears tap OK - this step is required for the system to reveal the unlock entry\n")
                + T("② 进「应用信息」，右上角 ⋮ 或页面底部找「允许受限制的设置」，用锁屏密码确认\n", "2) Open App info, find \'Allow restricted settings\' in the top-right menu or at the bottom, confirm with your screen lock\n")
                + T("③ 回到无障碍，开关就能打开了\n", "3) Go back to Accessibility and the switch will work\n")
                + T("三星若开着「自动拦截程序（Auto Blocker）」，需先在 安全与隐私 里关掉它。", "On Samsung, turn off \'Auto Blocker\' in Security and privacy first."), 12, C_DIM, false);
        LinearLayout.LayoutParams chp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chp.topMargin = dp(8);
        ctrlCard.addView(ctrlHint, chp);

        Button a11yBtn = new Button(this);
        a11yBtn.setText(T("打开无障碍设置", "Open accessibility settings"));
        a11yBtn.setAllCaps(false);
        a11yBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        a11yBtn.setTextColor(0xFFC7CCD6);
        a11yBtn.setBackground(rounded(C_LINE, 12));
        LinearLayout.LayoutParams abp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        abp.topMargin = dp(12);
        ctrlCard.addView(a11yBtn, abp);
        a11yBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                openAccessibilitySettings();
            }
        });

        Button infoBtn = new Button(this);
        infoBtn.setText(T("应用信息（解除受限设置）", "App info (allow restricted settings)"));
        infoBtn.setAllCaps(false);
        infoBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        infoBtn.setTextColor(0xFFC7CCD6);
        infoBtn.setBackground(rounded(C_LINE, 12));
        LinearLayout.LayoutParams ibp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        ibp.topMargin = dp(8);
        ctrlCard.addView(infoBtn, ibp);
        infoBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                openAppInfo();
            }
        });

        box.addView(ctrlCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        box.addView(sectionTitle(T("教程", "Tutorial"), false));
        Button manualBtn = new Button(this);
        manualBtn.setText(T("使用说明", "User guide"));
        manualBtn.setAllCaps(false);
        manualBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        manualBtn.setTextColor(0xFFC7CCD6);
        manualBtn.setBackground(rounded(C_LINE, 12));
        box.addView(manualBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));
        manualBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showManual();
            }
        });

        Button checkBtn = new Button(this);
        checkBtn.setText(T("连接自检（车机打不开点这里）", "Self-check (tap here if the car cannot connect)"));
        checkBtn.setAllCaps(false);
        checkBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        checkBtn.setTextColor(0xFFC7CCD6);
        checkBtn.setBackground(rounded(C_LINE, 12));
        // 英文文案比中文长，窄屏会换成两行：高度交给文字自己撑（下限仍是 46dp），不再写死，避免裁字
        checkBtn.setMinHeight(dp(46));
        checkBtn.setGravity(Gravity.CENTER);
        checkBtn.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cblp.topMargin = dp(18);
        box.addView(checkBtn, cblp);
        checkBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showConnectCheck();
            }
        });

        box.addView(sectionTitle(T("关于", "About"), false));
        Button aboutBtn = new Button(this);
        aboutBtn.setText(T("关于车映投屏", "About CarCast"));
        aboutBtn.setAllCaps(false);
        aboutBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        aboutBtn.setTextColor(0xFFC7CCD6);
        aboutBtn.setBackground(rounded(C_LINE, 12));
        LinearLayout.LayoutParams aboutLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        aboutLp.topMargin = dp(6);
        box.addView(aboutBtn, aboutLp);
        aboutBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showAbout();
            }
        });

        Button privacyBtn = new Button(this);
        privacyBtn.setText(T("隐私政策", "Privacy policy"));
        privacyBtn.setAllCaps(false);
        privacyBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        privacyBtn.setTextColor(0xFFC7CCD6);
        privacyBtn.setBackground(rounded(C_LINE, 12));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        plp.topMargin = dp(6);
        box.addView(privacyBtn, plp);
        privacyBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showPrivacy(false);
            }
        });

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this)
                .setTitle(T("设置", "Settings"))
                .setView(sv)
                .setPositiveButton(T("关闭", "Close"), null)
                .show();
    }

    /** 下拉框选中即写回记忆字段，下次打开设置保持上次选择 */
    private void bindParam(final Spinner sp, final int which) {
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (which == 0) pRes = position;
                else if (which == 1) pFps = position;
                else pQual = position;
            }

            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    private LinearLayout paramRow(String name, Spinner sp) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(8);
        r.setLayoutParams(rp);
        r.addView(text(name, 14, 0xFFC7CCD6, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(sp, new LinearLayout.LayoutParams(dp(180), ViewGroup.LayoutParams.WRAP_CONTENT));
        return r;
    }

    // ---------------------------------------------------------------- 组件工厂

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(rounded(C_CARD, 18));
        c.setPadding(dp(16), dp(15), dp(16), dp(16));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(12);
        c.setLayoutParams(p);
        return c;
    }

    /** 步骤头：渐变圆形序号 + 标题 + 副标题，序号有明显视觉重量 */
    private LinearLayout stepHead(String num, String title, String sub) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        // 序号做成三层：外层半透明渐变光晕 + 内层实心渐变圆 + 大号数字，比单个色块更醒目
        GradientDrawable halo = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0x3D3B7DFF, 0x2238D39F});
        halo.setShape(GradientDrawable.OVAL);
        FrameLayout ring = new FrameLayout(this);
        ring.setBackground(halo);

        TextView badge = new TextView(this);
        badge.setText(num);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23);
        badge.setTextColor(Color.WHITE);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{C_BLUE, C_GREEN});
        g.setShape(GradientDrawable.OVAL);
        badge.setBackground(g);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(dp(44), dp(44));
        bp.gravity = Gravity.CENTER;
        ring.addView(badge, bp);
        row.addView(ring, new LinearLayout.LayoutParams(dp(54), dp(54)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(title, 18, C_TXT, true));
        TextView s = text(sub, 12, C_SUB, false);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = dp(4);
        col.addView(s, sp);

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(13);
        row.addView(col, clp);
        return row;
    }

    private RadioButton radio(String label, boolean checked) {
        RadioButton r = new RadioButton(this);
        r.setText(label);
        r.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        r.setTextColor(0xFFD5D9E0);
        // 用单一颜色 tint 会把"未选中"也染成蓝色，看起来像两个都被选中；按状态分色
        r.setButtonTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{C_BLUE, 0xFF7C8492}));
        r.setChecked(checked);
        r.setPadding(dp(4), dp(8), 0, dp(8));
        return r;
    }

    private TextView sectionTitle(String s, boolean first) {
        TextView t = text(s, 13, C_SUB, true);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = first ? dp(8) : dp(22);
        p.bottomMargin = dp(8);
        t.setLayoutParams(p);
        return t;
    }

    private Spinner spinner(String[] items, int def) {
        Spinner sp = new Spinner(this);
        sp.setAdapter(new ParamAdapter(items));
        sp.setSelection(def);
        // 设置弹窗是深底的，系统默认下拉项文字在深底上几乎看不见，统一给深底浅字
        sp.setPopupBackgroundDrawable(rounded(0xFF2C3038, 10));
        return sp;
    }

    /** 深色下拉适配器：收起态与展开项都用浅色字，避免"深字压深底"选中行看不清 */
    private class ParamAdapter extends ArrayAdapter<String> {
        ParamAdapter(String[] items) {
            super(MainActivity.this, android.R.layout.simple_spinner_item, items);
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        }

        private TextView cell(String s, boolean dropdown) {
            TextView t = new TextView(MainActivity.this);
            t.setText(s);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, dropdown ? 14 : 13);
            t.setTextColor(0xFFE6E8EC);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPadding(dp(dropdown ? 14 : 6), 0, dp(dropdown ? 14 : 6), 0);
            t.setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(dropdown ? 40 : 38)));
            return t;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            return cell(getItem(position), false);
        }

        @Override
        public View getDropDownView(int position, View convertView, ViewGroup parent) {
            return cell(getItem(position), true);
        }
    }

    private TextView text(String s, int sizeSp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        t.setTextColor(color);
        t.setLineSpacing(dp(4), 1f);
        if (bold) t.setTypeface(null, Typeface.BOLD);
        return t;
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ---------------------------------------------------------------- 行为

    /** 跳系统无障碍列表；打不开时给手动路径（部分 ROM 会拦截隐式 intent） */
    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Throwable t) {
            DiagLog.log("a11y_open_fail", t.getClass().getSimpleName());
            Toast.makeText(this, T("打不开无障碍设置，请手动进 设置 → 无障碍", "Cannot open accessibility settings; go to Settings -> Accessibility manually"), Toast.LENGTH_LONG).show();
        }
    }

    /** 跳本应用的应用信息页：解除「受限设置」要在这里点「允许受限制的设置」 */
    private void openAppInfo() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable t) {
            DiagLog.log("appinfo_open_fail", t.getClass().getSimpleName());
            Toast.makeText(this, T("打不开应用信息，请手动进 设置 → 应用程序", "Cannot open app info; go to Settings -> Apps manually"), Toast.LENGTH_LONG).show();
        }
    }

    private void openWifiSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
            return;
        } catch (Exception ignored) {
        }
        try {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        } catch (Exception e) {
            Toast.makeText(this, T("无法打开系统设置，请手动进入 Wi-Fi 列表", "Cannot open system settings; open the Wi-Fi list manually"), Toast.LENGTH_LONG).show();
        }
    }

    private String currentAddress() {
        List<String> now = Net.ips();
        if (!now.isEmpty() && !now.equals(ipOptions)) {
            ipOptions = now;
            if (ipIndex >= ipOptions.size()) ipIndex = 0;
        }
        String ip = ipOptions.isEmpty() ? null : ipOptions.get(ipIndex);
        if (TextUtils.isEmpty(ip)) return null;
        // 未开始投屏时 sslPort 还是 0，按默认端口先把地址显示出来，方便提前存书签
        int port = Live.sslPort > 0 ? Live.sslPort : DEFAULT_PORT;
        return "https://" + ip + ":" + port;
    }

    /** 主地址就是 https 地址（明文入口已删） */
    private String currentHttpsAddress() {
        return currentAddress();
    }

    /** 主地址：https 优先（车机会把 http:// 自动升级成 https://，主端口直接讲 TLS） */
    private String primaryAddress() {
        String https = currentHttpsAddress();
        return https != null ? https : currentAddress();
    }

    private void copyPrimaryAddress() {
        String s = primaryAddress();
        if (TextUtils.isEmpty(s)) {
            Toast.makeText(this, T("还没拿到本机地址，请先连接热点", "No local address yet; connect to the hotspot first"), Toast.LENGTH_SHORT).show();
            return;
        }
        copyText(s, T("地址", "Address"));
    }

    private void copyAddress() {
        copyText(currentAddress(), T("http 地址", "http address"));
    }

    private void copyHttpsAddress() {
        String s = currentHttpsAddress();
        if (TextUtils.isEmpty(s)) {
            Toast.makeText(this, T("还没开始投屏，https 入口未起", "Cast not started; https endpoint is down"), Toast.LENGTH_SHORT).show();
            return;
        }
        copyText(s, T("https 地址", "https address"));
    }

    private void copyText(String addr, String what) {
        if (TextUtils.isEmpty(addr)) {
            Toast.makeText(this, T("还没拿到本机地址，请先连接热点", "No local address yet; connect to the hotspot first"), Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(T("CarCast 地址", "CarCast address"), addr));
                Toast.makeText(this, what + T("已复制：", "Copied: ") + addr, Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, T("复制失败", "Copy failed"), Toast.LENGTH_SHORT).show();
        }
    }

    /** 自检：列出监听状态、收发计数与全部网卡地址，区分T("手机端没起服务", "Phone service is not running")与T("车机连不过来", "The car cannot reach the phone") */
    private void showConnectCheck() {
        final int port = Live.port;
        final boolean running = Live.running;
        new Thread(new Runnable() {
            public void run() {
                final String probe = running ? ("https " + Live.sslPort + T(" 端口监听中", " · listening")) : T("未投屏，服务未启动", "Not casting; service not started");
                final String dump = Net.dump();
                final String addr = primaryAddress();
                ui.post(new Runnable() {
                    public void run() {
                        AlertDialog.Builder b = new AlertDialog.Builder(MainActivity.this);
                        b.setTitle(T("连接自检", "Self-check"));
                        String verdict;
                        if (!running) {
                            verdict = T("还没开始投屏，服务没起。点「开始投屏」。", "Casting has not started; tap Start cast.");
                        } else if (Live.tcpIn == 0) {
                            verdict = T("车机一次都没连到本机（TCP 连接 0 次）：包没到手机，属于网络这一跳 —— 车机侧代理/隔离，或两边不在同一网段。", "The car never reached this phone (0 TCP connections): packets are not arriving - car-side proxy/isolation, or the two sides are not on the same subnet.");
                        } else if (Live.requests > 0) {
                            verdict = T("车机已经取到页面（收到 ", "The car has fetched the page (received ") + Live.requests + T(" 个请求），手机端完全正常；若画面不出，前台点一下画面唤出工具条看状态。", " requests); the phone side is fine. If the picture does not show, tap it to bring up the toolbar and check the status.");
                        } else {
                            verdict = T("收到连接但没有合法 HTTP 请求，可能是浏览器探测或网络设备干扰。", "Connections arrived but no valid HTTP request - likely browser probing or network interference.");
                        }
                        b.setMessage(T("服务：", "Service: ") + (running
                                        ? T("投屏中，https 端口 ", "Casting, https port ") + Live.sslPort
                                        : T("未在投屏", "Not casting"))
                                + T("\n服务端口：", "\nService port: ") + probe
                                + T("\n收到连接：", "\nConnections: ") + Live.tcpIn + T(" 次", "")
                                + T("\n收到请求：", "\nRequests: ") + Live.requests + T(" 个", "") + (Live.lastReq == null ? "" : T("，最近 ", ", last ") + Live.lastReq)
                                + T("\n结论：", "\nConclusion: ") + verdict
                                + T("\n\n车机要访问：", "\n\nThe car should open: ") + (addr == null ? T("（没拿到地址，连上热点）", "(no address yet; connect to the hotspot)") : addr)
                                + T("\n本机地址：\n", "\nLocal addresses:\n") + (TextUtils.isEmpty(dump) ? T("（无）", "(none)") : dump)
                                + T("\n\n若服务端口正常而车机仍打不开，说明卡在网络这一跳：", "\n\nIf the port is fine but the car still cannot open it, the problem is the network hop:")
                                + T("\n1 用手机浏览器打开上面的地址，能看到「等待手机开始投屏」就说明服务没问题；", "\n1 Open the address above in the phone browser; the waiting screen means the service is fine;")
                                + T("\n2 关掉手机上的 VPN / 代理类 App 再试；", "\n2 Turn off VPN/proxy apps on the phone and retry;")
                                + T("\n3 车机热点若带「访客网络 / 设备隔离 / AP 隔离」，关掉它；", "\n3 Turn off guest network / AP isolation on the hotspot;")
                                + T("\n4 仍不通就重启一次车机浏览器，或换个第三方浏览器打开。", "\n4 Still failing: restart the car browser, or try another browser."));
                        b.setPositiveButton(T("知道了", "Got it"), null);
                        b.show();
                    }
                });
            }
        }).start();
    }

    private void showLog() {
        List<String> lines = DiagLog.snapshot(40);
        String body = lines.isEmpty() ? T("暂无日志。开始投屏后会有记录。", "No logs yet. Entries appear after casting starts.") : TextUtils.join("\n", lines);
        new AlertDialog.Builder(this)
                .setTitle(T("诊断日志（最近 ", "Diagnostics (last ") + lines.size() + T(" 条）", " entries)"))
                .setMessage(body)
                .setPositiveButton(T("清空", "Clear"), new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        DiagLog.clear();
                        Toast.makeText(MainActivity.this, T("已清空", "Cleared"), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(T("关闭", "Close"), null)
                .show();
    }

    private void onActionClick() {
        if (Live.running) {
            Intent stop = new Intent(this, CaptureService.class);
            stop.setAction(CaptureService.ACTION_STOP);
            startService(stop);
            ui.postDelayed(tick, 400);
            return;
        }
        // 会话被系统结束过：清掉旧服务后直接重新走授权，用户不用「停止 → 开始」两步
        if (Live.sessionDead) {
            Intent stop = new Intent(this, CaptureService.class);
            stop.setAction(CaptureService.ACTION_STOP);
            startService(stop);
            ui.postDelayed(new Runnable() {
                public void run() {
                    requestCapture();
                }
            }, 350);
            return;
        }
        requestCapture();
    }

    /** 发起录屏授权（先确保录音权限） */
    private void requestCapture() {
        // 声音要录音权限：没授权先申请，拿到后再走录屏授权
        if (Build.VERSION.SDK_INT >= 29 && pAudio
                && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_AUDIO_PERM);
            return;
        }
        MediaProjectionManager mgr = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        if (mgr == null) {
            Toast.makeText(this, T("系统不支持屏幕投屏", "This system does not support screen casting"), Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = null;
        try {
            if (Build.VERSION.SDK_INT >= 34 && modeApp != null && modeApp.isChecked()) {
                // 系统会在授权页再给一次T("整个屏幕 / 单个应用", "Entire screen / Single app")的选择
                intent = mgr.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice());
            } else if (Build.VERSION.SDK_INT >= 34) {
                intent = mgr.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay());
            }
        } catch (Throwable ignored) {
            intent = null;
        }
        if (intent == null) intent = mgr.createScreenCaptureIntent();
        try {
            startActivityForResult(intent, REQ_CAPTURE);
        } catch (Exception e) {
            Toast.makeText(this, T("无法发起录屏授权：", "Cannot request screen capture: ") + e.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_AUDIO_PERM) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            onActionClick();
        } else {
            pAudio = false;
            Toast.makeText(this, T("没有录音权限，本次只投画面；设置里可再开声音", "No audio permission; casting video only. Sound can be enabled in settings."), Toast.LENGTH_LONG).show();
            onActionClick();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_CAPTURE) return;
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, T("已取消录屏授权", "Screen capture authorization cancelled"), Toast.LENGTH_SHORT).show();
            return;
        }
        int res = pRes == 0 ? 720 : pRes == 1 ? 1080 : 0;
        int fps = pFps == 0 ? 15 : pFps == 1 ? 20 : 30;
        int q = pQual == 0 ? 60 : pQual == 1 ? 75 : 90;

        Intent svc = new Intent(this, CaptureService.class);
        svc.putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode);
        svc.putExtra(CaptureService.EXTRA_RESULT_DATA, data);
        svc.putExtra(CaptureService.EXTRA_RES, res);
        svc.putExtra(CaptureService.EXTRA_FPS, fps);
        svc.putExtra(CaptureService.EXTRA_QUALITY, q);
        svc.putExtra(CaptureService.EXTRA_AUDIO, pAudio);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(svc);
        } else {
            startService(svc);
        }
        Toast.makeText(this, T("已开始投屏，切到要投的界面即可", "Casting started; switch to the screen you want to share"), Toast.LENGTH_SHORT).show();
        ui.postDelayed(tick, 800);
    }

    private void refresh() {
        String addr = currentAddress();
        String primary = addr;
        if (sslView != null) sslView.setVisibility(View.GONE);
        if (Live.running) {
            addrView.setTextColor(0xFF4D8DFF);
            addrView.setText(TextUtils.isEmpty(primary) ? T("请先连接 Wi-Fi / 热点", "Connect to Wi-Fi / hotspot first") : primary);
            actionBtn.setText(T("停止投屏", "Stop cast"));
            actionBtn.setBackground(rounded(0xFF2A2F38, 14));

            String st = T("投屏中 · ", "Casting · ") + Live.w + "×" + Live.h + " · "
                    + Math.round(Live.fps) + T(" 帧/秒 · ", " fps · ") + Math.round(Live.kbps) + T(" kbps · 已连 ", " kbps · ")
                    + Live.clients + T(" 台车机", " viewer(s)");
            if (Live.error != null) st = T("投屏中（", "Casting (") + Live.error + "）";
            statusView.setText(st);
            statusView.setTextColor(Live.error != null ? C_WARN : C_GREEN);

            if (Live.sslPort != 8080) {
                portWarnView.setVisibility(View.VISIBLE);
                portWarnView.setText(T("8080 被占用，当前 https 端口是 ", "8080 is in use; the current https port is ") + Live.sslPort + T("；请用上面显示的地址，别沿用旧书签", "; use the address shown above, not an old bookmark"));
            } else {
                portWarnView.setVisibility(View.GONE);
            }
        } else {
            addrView.setTextColor(0xFF5D6470);
            addrView.setText(TextUtils.isEmpty(primary) ? T("未连接网络", "Not connected") : primary);
            actionBtn.setText(Live.sessionDead ? T("重新授权投屏", "Re-authorize cast") : T("开始投屏", "Start cast"));
            actionBtn.setBackground(rounded(C_BLUE, 14));
            portWarnView.setVisibility(View.GONE);
            if (Live.error != null) {
                statusView.setText(T("未运行：", "Not running: ") + Live.error);
                statusView.setTextColor(C_BAD);
            } else {
                statusView.setText(T("未投屏。点「开始投屏」，系统会请求一次录屏授权。", "Not casting. Tap Start cast; the system will ask for screen capture permission once."));
                statusView.setTextColor(C_SUB);
            }
        }
    }
}