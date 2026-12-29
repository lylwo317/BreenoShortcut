package io.github.lylwo317.breenoshortcut;

import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 模块主界面，提供作用域连通性检测、语音口令规则管理、桌面快捷方式导入、TTS 与全局设置、配置导入导出及更新检查。
 */
public class MainActivity extends AppCompatActivity {
    private static final int SCAN_NONE = 0;
    private static final int SCAN_FIRST_INIT = 1;
    private static final int SCAN_MANUAL = 2;

    private static final long PING_TIMEOUT_MS = 1800L;
    private static final long SCAN_TIMEOUT_MS = 2500L;
    private static final String UPDATE_API_URL = "https://api.github.com/repos/lylwo317/BreenoShortcut/releases/latest";
    private static final String UPDATE_PREF_KEY = "last_update_check_ms";
    private static final long UPDATE_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L;
    private static final int UPDATE_CONNECT_TIMEOUT_MS = 6000;
    private static final int UPDATE_READ_TIMEOUT_MS = 7000;

    private final AtomicBoolean checkingUpdate = new AtomicBoolean(false);

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Map<String, String> appLabelCache = new HashMap<>();
    private ConfigStore.Config config;

    // Pages & Nav
    private LinearLayout topBarContainer;
    private MaterialToolbar topAppBar;
    private NestedScrollView pageShortcuts;
    private NestedScrollView pageSettings;
    private BottomNavigationView bottomNav;

    // Status card views
    private MaterialCardView statusCard;
    private MaterialCardView cardGlobalPaused;
    private MaterialCardView emptyStateCard;
    private TextView tvStatusSummary;
    private TextView tvLauncherBadge;
    private TextView tvBreenoBadge;
    private TextView tvSetupGuide;
    private TextView tvRulesHeader;
    private boolean checkingScope = false;
    private boolean launcherConnected = false;
    private boolean breenoConnected = false;
    private boolean firstScanTriggered = false;
    private boolean hasPausedOnce = false;

    // Settings views
    private MaterialSwitch swGlobalEnabled;
    private MaterialSwitch swAutoAll;
    private MaterialSwitch swSpeakEnabled;
    private MaterialSwitch swDebugLog;
    private TextView tvGlobalEnabledTitle;
    private TextView tvGlobalEnabledDesc;
    private TextView tvAutoAllTitle;
    private TextView tvAutoAllDesc;
    private TextView tvSpeakEnabledTitle;
    private TextView tvSpeakEnabledDesc;
    private TextView tvDebugLogTitle;
    private TextView tvDebugLogDesc;
    private TextView tvSpeakText;
    private TextView tvTtsEngine;

    private LinearLayout rulesContainer;
    private BroadcastReceiver scopeReceiver;
    private int pendingScanMode = SCAN_NONE;
    private TextToSpeech localPreviewTts;

    private final Runnable pingTimeoutRunnable = new Runnable() {
        @Override
        public void run() {
            checkingScope = false;
            updateStatusCard();
        }
    };

    private final Runnable scanTimeoutRunnable = new Runnable() {
        @Override
        public void run() {
            if (pendingScanMode != SCAN_NONE) {
                int mode = pendingScanMode;
                pendingScanMode = SCAN_NONE;
                if (mode == SCAN_MANUAL) {
                    showMissingLauncherDialog();
                } else if (mode == SCAN_FIRST_INIT) {
                    updateStatusCard();
                }
            }
        }
    };

    /**
     * 初始化界面主题、Edge-to-Edge 边距、配置数据、广播监听，并触发作用域检测与自动更新检查。
     */
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        // 按当前深浅色模式设置状态栏与导航栏图标前景色
        WindowInsetsControllerCompat insetsCtrl = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (insetsCtrl != null) {
            boolean lightBars = !isNightMode();
            insetsCtrl.setAppearanceLightStatusBars(lightBars);
            insetsCtrl.setAppearanceLightNavigationBars(lightBars);
        }
        setContentView(R.layout.activity_main);

        config = ConfigStore.loadLocal(this);
        bindViews();
        applyEdgeToEdgeInsets();
        syncSettingsUi();
        renderRules();
        updateGlobalUiState();
        registerScopeReceiver();
        checkScopeStatus();
        maybeAutoCheckUpdate();
    }

    /**
     * 标记页面至少暂停过一次，便于下次回到前台时重新检测尚未就绪的作用域。
     */
    @Override
    protected void onPause() {
        super.onPause();
        hasPausedOnce = true;
    }

    /**
     * 从后台返回且存在未连接的作用域时，自动重新发起一次检测。
     */
    @Override
    protected void onResume() {
        super.onResume();
        if (hasPausedOnce && !(launcherConnected && breenoConnected) && !checkingScope) {
            checkScopeStatus();
        }
    }

    /**
     * 释放延迟回调、注销广播接收器并销毁本地试听用 {@link TextToSpeech} 实例。
     */
    @Override
    protected void onDestroy() {
        super.onDestroy();
        uiHandler.removeCallbacksAndMessages(null);
        if (scopeReceiver != null) {
            try { unregisterReceiver(scopeReceiver); } catch (Throwable ignored) {}
            scopeReceiver = null;
        }
        if (localPreviewTts != null) {
            try { localPreviewTts.shutdown(); } catch (Throwable ignored) {}
            localPreviewTts = null;
        }
    }

    /**
     * 绑定视图控件并配置点击事件、开关监听与底部导航切换逻辑。
     */
    private void bindViews() {
        topBarContainer = findViewById(R.id.topBarContainer);
        topAppBar = findViewById(R.id.topAppBar);
        pageShortcuts = findViewById(R.id.pageShortcuts);
        pageSettings = findViewById(R.id.pageSettings);
        bottomNav = findViewById(R.id.bottomNav);

        statusCard = findViewById(R.id.statusCard);
        cardGlobalPaused = findViewById(R.id.cardGlobalPaused);
        emptyStateCard = findViewById(R.id.emptyStateCard);
        tvStatusSummary = findViewById(R.id.tvStatusSummary);
        tvLauncherBadge = findViewById(R.id.tvLauncherBadge);
        tvBreenoBadge = findViewById(R.id.tvBreenoBadge);
        tvSetupGuide = findViewById(R.id.tvSetupGuide);
        tvRulesHeader = findViewById(R.id.tvRulesHeader);
        rulesContainer = findViewById(R.id.rulesContainer);

        MaterialButton btnRefreshScope = findViewById(R.id.btnRefreshScope);
        MaterialButton btnResumeGlobal = findViewById(R.id.btnResumeGlobal);
        MaterialButton btnScan = findViewById(R.id.btnScan);

        View.OnClickListener recheckClick = v -> checkScopeStatus();
        statusCard.setOnClickListener(recheckClick);
        btnRefreshScope.setOnClickListener(recheckClick);

        btnResumeGlobal.setOnClickListener(v -> {
            config.enabled = true;
            saveConfig(true);
            syncSettingsUi();
            updateGlobalUiState();
        });

        btnScan.setOnClickListener(v -> requestDesktopShortcuts(SCAN_MANUAL));

        // Settings views
        swGlobalEnabled = findViewById(R.id.swGlobalEnabled);
        swAutoAll = findViewById(R.id.swAutoAll);
        swSpeakEnabled = findViewById(R.id.swSpeakEnabled);
        swDebugLog = findViewById(R.id.swDebugLog);

        tvGlobalEnabledTitle = findViewById(R.id.tvGlobalEnabledTitle);
        tvGlobalEnabledDesc = findViewById(R.id.tvGlobalEnabledDesc);
        tvAutoAllTitle = findViewById(R.id.tvAutoAllTitle);
        tvAutoAllDesc = findViewById(R.id.tvAutoAllDesc);
        tvSpeakEnabledTitle = findViewById(R.id.tvSpeakEnabledTitle);
        tvSpeakEnabledDesc = findViewById(R.id.tvSpeakEnabledDesc);
        tvDebugLogTitle = findViewById(R.id.tvDebugLogTitle);
        tvDebugLogDesc = findViewById(R.id.tvDebugLogDesc);

        tvSpeakText = findViewById(R.id.tvSpeakText);
        tvTtsEngine = findViewById(R.id.tvTtsEngine);

        swGlobalEnabled.setOnClickListener(v -> {
            config.enabled = swGlobalEnabled.isChecked();
            applySwitchTextStyle(tvGlobalEnabledTitle, tvGlobalEnabledDesc, config.enabled);
            saveConfig(true);
            updateGlobalUiState();
        });

        swAutoAll.setOnClickListener(v -> {
            config.autoMatchAllPinned = swAutoAll.isChecked();
            applySwitchTextStyle(tvAutoAllTitle, tvAutoAllDesc, config.autoMatchAllPinned);
            saveConfig(true);
        });

        swSpeakEnabled.setOnClickListener(v -> {
            config.speakOnComplete = swSpeakEnabled.isChecked();
            applySwitchTextStyle(tvSpeakEnabledTitle, tvSpeakEnabledDesc, config.speakOnComplete);
            saveConfig(true);
        });

        swDebugLog.setOnClickListener(v -> {
            config.debugLog = swDebugLog.isChecked();
            applySwitchTextStyle(tvDebugLogTitle, tvDebugLogDesc, config.debugLog);
            saveConfig(true);
        });

        findViewById(R.id.rowSpeakText).setOnClickListener(v -> showSpeakTextDialog());
        findViewById(R.id.rowTtsEngine).setOnClickListener(v -> showTtsEngineDialog());
        findViewById(R.id.btnExport).setOnClickListener(v -> exportConfigToClipboard());
        findViewById(R.id.btnImport).setOnClickListener(v -> showImportJsonDialog());

        String versionName = getCurrentVersionName();
        TextView tvUpdateVersion = findViewById(R.id.tvUpdateVersion);
        tvUpdateVersion.setText("当前版本 v" + versionName);
        findViewById(R.id.rowCheckUpdate).setOnClickListener(v -> checkForUpdates(true));
        final String githubUrl = "https://github.com/lylwo317/BreenoShortcut";
        View rowGithub = findViewById(R.id.rowGithub);
        rowGithub.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(githubUrl)));
            } catch (Throwable t) {
                Toast.makeText(this, "无法打开浏览器", Toast.LENGTH_SHORT).show();
            }
        });
        rowGithub.setOnLongClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("GitHub", githubUrl));
                Toast.makeText(this, "已复制项目主页链接", Toast.LENGTH_SHORT).show();
            }
            return true;
        });

        bottomNav.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            if (id == R.id.nav_shortcuts) {
                topAppBar.setTitle(R.string.app_name);
                topAppBar.setSubtitle("语音直达桌面快捷方式");
                pageShortcuts.setVisibility(View.VISIBLE);
                pageSettings.setVisibility(View.GONE);
                return true;
            } else if (id == R.id.nav_settings) {
                topAppBar.setTitle("设置");
                topAppBar.setSubtitle(null);
                pageShortcuts.setVisibility(View.GONE);
                pageSettings.setVisibility(View.VISIBLE);
                return true;
            }
            return false;
        });
    }

    /**
     * 适配系统状态栏与导航栏安全区，为顶部栏、内容滚动区和底部导航设置内边距。
     */
    private void applyEdgeToEdgeInsets() {
        final View shortcutsContent = pageShortcuts.getChildAt(0);
        final View settingsContent = pageSettings.getChildAt(0);
        final int hPad = dp(20);
        final int topPad = dp(16);
        final int baseBottom = dp(28);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, windowInsets) -> {
            Insets sys = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            topBarContainer.setPadding(0, sys.top, 0, 0);
            shortcutsContent.setPadding(hPad, topPad, hPad, baseBottom);
            settingsContent.setPadding(hPad, topPad, hPad, baseBottom);
            bottomNav.setPadding(0, 0, 0, sys.bottom);
            return windowInsets;
        });
    }

    /**
     * 将内存中的 {@link ConfigStore.Config} 同步显示到设置页各开关与文本项。
     */
    private void syncSettingsUi() {
        swGlobalEnabled.setChecked(config.enabled);
        applySwitchTextStyle(tvGlobalEnabledTitle, tvGlobalEnabledDesc, config.enabled);


        swAutoAll.setChecked(config.autoMatchAllPinned);
        applySwitchTextStyle(tvAutoAllTitle, tvAutoAllDesc, config.autoMatchAllPinned);

        swSpeakEnabled.setChecked(config.speakOnComplete);
        applySwitchTextStyle(tvSpeakEnabledTitle, tvSpeakEnabledDesc, config.speakOnComplete);

        swDebugLog.setChecked(config.debugLog);
        applySwitchTextStyle(tvDebugLogTitle, tvDebugLogDesc, config.debugLog);

        tvSpeakText.setText(config.speakText == null || config.speakText.isEmpty() ? "好的，完成" : config.speakText);
        tvTtsEngine.setText(resolveEngineDisplayName(config.ttsEngine));
    }

    /**
     * 根据全局启用开关更新暂停提示卡片的可见性及规则列表透明度。
     */
    private void updateGlobalUiState() {
        if (cardGlobalPaused != null) {
            cardGlobalPaused.setVisibility(config.enabled ? View.GONE : View.VISIBLE);
        }
        if (rulesContainer != null) {
            rulesContainer.setAlpha(config.enabled ? 1.0f : 0.48f);
        }
    }

    /**
     * 注册接收器以处理桌面/小布的心跳回复（{@code ACTION_PONG}）以及桌面快捷方式扫描结果。
     */
    private void registerScopeReceiver() {
        scopeReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                if (ConfigStore.ACTION_PONG.equals(action)) {
                    String src = intent.getStringExtra(ConfigStore.EXTRA_PING_SOURCE);
                    if (ConfigStore.SOURCE_LAUNCHER.equals(src)) {
                        launcherConnected = true;
                        // 首次连上桌面且尚未完成初始化时，自动触发一次快捷方式扫描
                        if (!config.initializedFromDesktop && !firstScanTriggered) {
                            firstScanTriggered = true;
                            requestDesktopShortcuts(SCAN_FIRST_INIT);
                        }
                    } else if (ConfigStore.SOURCE_BREENO.equals(src)) {
                        breenoConnected = true;
                    }
                    // 两个作用域都已响应时提前取消超时计时
                    if (launcherConnected && breenoConnected) {
                        uiHandler.removeCallbacks(pingTimeoutRunnable);
                        checkingScope = false;
                    }
                    updateStatusCard();
                } else if (ConfigStore.ACTION_SHORTCUTS_RESULT.equals(action)) {
                    uiHandler.removeCallbacks(scanTimeoutRunnable);
                    int mode = pendingScanMode;
                    if (mode == SCAN_NONE) return;
                    pendingScanMode = SCAN_NONE;
                    handleDesktopShortcutsResult(intent.getStringExtra(ConfigStore.EXTRA_SHORTCUTS_JSON), mode);
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(ConfigStore.ACTION_PONG);
        filter.addAction(ConfigStore.ACTION_SHORTCUTS_RESULT);
        registerReceiver(scopeReceiver, filter, Context.RECEIVER_EXPORTED);
    }

    /**
     * 向系统桌面和小布助手发送心跳广播，检测两者作用域是否均已激活并设置超时回调。
     */
    private void checkScopeStatus() {
        checkingScope = true;
        launcherConnected = false;
        breenoConnected = false;
        updateStatusCard();
        uiHandler.removeCallbacks(pingTimeoutRunnable);
        uiHandler.postDelayed(pingTimeoutRunnable, PING_TIMEOUT_MS);

        Intent pLauncher = new Intent(ConfigStore.ACTION_PING);
        pLauncher.setPackage(ConfigStore.LAUNCHER_PKG);
        pLauncher.putExtra(ConfigStore.EXTRA_REPLY_PKG, getPackageName());
        sendBroadcast(pLauncher);

        Intent pBreeno = new Intent(ConfigStore.ACTION_PING);
        pBreeno.setPackage(ConfigStore.BREENO_PKG);
        pBreeno.putExtra(ConfigStore.EXTRA_REPLY_PKG, getPackageName());
        sendBroadcast(pBreeno);
    }

    /**
     * 根据检测状态更新顶部状态卡片的配色、文案、徽章及新手引导显示。
     */
    private void updateStatusCard() {
        if (statusCard == null) return;
        boolean allOk = launcherConnected && breenoConnected;

        if (checkingScope && !allOk) {
            statusCard.setCardBackgroundColor(m3Color(com.google.android.material.R.attr.colorSurfaceContainerLow));
            statusCard.setStrokeColor(m3Color(com.google.android.material.R.attr.colorOutlineVariant));
            statusCard.setStrokeWidth(dp(1));
            tvStatusSummary.setText("正在检测模块作用域状态…");
            tvStatusSummary.setTextColor(m3Color(com.google.android.material.R.attr.colorOnSurface));
        } else if (allOk) {
            statusCard.setCardBackgroundColor(colorGreenContainer());
            statusCard.setStrokeColor(colorGreenBorder());
            statusCard.setStrokeWidth(dp(1));
            tvStatusSummary.setText("模块运行正常");
            tvStatusSummary.setTextColor(colorOnGreenContainer());
        } else {
            statusCard.setCardBackgroundColor(m3Color(com.google.android.material.R.attr.colorErrorContainer));
            statusCard.setStrokeColor(m3Color(androidx.appcompat.R.attr.colorError));
            statusCard.setStrokeWidth(dp(1));
            tvStatusSummary.setText("尚未在模块管理器中就绪");
            tvStatusSummary.setTextColor(m3Color(com.google.android.material.R.attr.colorOnErrorContainer));
        }

        styleBadge(tvLauncherBadge, "系统桌面", launcherConnected);
        styleBadge(tvBreenoBadge, "小布助手", breenoConnected);
        tvSetupGuide.setVisibility(!checkingScope && !allOk ? View.VISIBLE : View.GONE);
    }

    /**
     * 按连接状态渲染单个作用域（系统桌面/小布助手）的胶囊徽章样式。
     */
    private void styleBadge(TextView tv, String name, boolean ok) {
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(dp(999));
        if (ok) {
            pill.setColor(isNightMode() ? Color.argb(60, 129, 199, 132) : Color.argb(40, 20, 108, 46));
            tv.setText("● " + name + " 已连接");
            tv.setTextColor(colorOnGreenContainer());
        } else if (checkingScope) {
            pill.setColor(m3Color(com.google.android.material.R.attr.colorSurfaceContainerHighest));
            tv.setText("○ " + name + " 检测中");
            tv.setTextColor(m3Color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        } else {
            pill.setColor(isNightMode() ? Color.argb(55, 255, 180, 171) : Color.argb(30, 179, 38, 30));
            tv.setText("✕ " + name + " 未连接");
            tv.setTextColor(m3Color(com.google.android.material.R.attr.colorOnErrorContainer));
        }
        tv.setBackground(pill);
    }

    /**
     * 重新构建并渲染规则列表卡片，或在其为空时展示空状态引导卡片。
     */
    private void renderRules() {
        rulesContainer.removeAllViews();
        tvRulesHeader.setText(config.rules.isEmpty()
                ? "语音口令规则"
                : "语音口令规则 (" + config.rules.size() + ")");

        if (config.rules.isEmpty()) {
            emptyStateCard.setVisibility(View.VISIBLE);
            return;
        }
        emptyStateCard.setVisibility(View.GONE);

        LayoutInflater inflater = LayoutInflater.from(this);
        for (int i = 0; i < config.rules.size(); i++) {
            final int idx = i;
            final ConfigStore.Rule rule = config.rules.get(i);
            final MaterialCardView card = (MaterialCardView) inflater.inflate(R.layout.item_rule_card, rulesContainer, false);

            final TextView tvTitle = card.findViewById(R.id.tvRuleTitle);
            final TextView tvSource = card.findViewById(R.id.tvRuleSource);
            final TextView tvPhraseBadge = card.findViewById(R.id.tvPhraseBadge);
            final TextView tvSpeakBadge = card.findViewById(R.id.tvSpeakBadge);
            final MaterialSwitch swRuleEnabled = card.findViewById(R.id.swRuleEnabled);
            MaterialButton btnTest = card.findViewById(R.id.btnTest);
            MaterialButton btnEdit = card.findViewById(R.id.btnEdit);
            MaterialButton btnDelete = card.findViewById(R.id.btnDelete);

            tvTitle.setText(rule.label != null && !rule.label.isEmpty() ? rule.label : rule.id);
            tvSource.setText(resolveAppDisplayName(rule.pkg) + "  ·  " + rule.id);
            tvPhraseBadge.setText("口令：" + rule.phrasesDisplay());

            // 仅在规则覆盖了全局播报策略（静音或自定义文本）时展示播报徽章
            if ("-".equals(rule.customSpeak)) {
                tvSpeakBadge.setVisibility(View.VISIBLE);
                tvSpeakBadge.setText("播报：已静音");
            } else if (rule.customSpeak != null && !rule.customSpeak.isEmpty()) {
                tvSpeakBadge.setVisibility(View.VISIBLE);
                tvSpeakBadge.setText("播报：" + rule.customSpeak);
            } else {
                tvSpeakBadge.setVisibility(View.GONE);
            }

            swRuleEnabled.setChecked(rule.enabled);
            applyRuleCardStyle(card, tvTitle, tvSource, tvPhraseBadge, tvSpeakBadge, rule.enabled);

            swRuleEnabled.setOnClickListener(v -> {
                rule.enabled = swRuleEnabled.isChecked();
                applyRuleCardStyle(card, tvTitle, tvSource, tvPhraseBadge, tvSpeakBadge, rule.enabled);
                saveConfig(true);
            });

            btnTest.setOnClickListener(v -> testRule(rule));
            btnEdit.setOnClickListener(v -> showEditRuleDialog(rule, idx));
            btnDelete.setOnClickListener(v -> {
                config.rules.remove(idx);
                saveConfig(true);
                renderRules();
            });

            rulesContainer.addView(card);
        }
    }

    /**
     * 根据单条规则的启用状态切换卡片边框、文字色和口令/播报胶囊配色。
     */
    private void applyRuleCardStyle(
            MaterialCardView card,
            TextView tvTitle,
            TextView tvSource,
            TextView tvPhraseBadge,
            TextView tvSpeakBadge,
            boolean active
    ) {
        GradientDrawable phrasePill = new GradientDrawable();
        phrasePill.setCornerRadius(dp(12));
        GradientDrawable speakPill = new GradientDrawable();
        speakPill.setCornerRadius(dp(12));

        if (active) {
            card.setCardBackgroundColor(m3Color(com.google.android.material.R.attr.colorSurfaceContainerLow));
            card.setStrokeColor(m3Color(com.google.android.material.R.attr.colorOutlineVariant));
            card.setStrokeWidth(dp(1));

            tvTitle.setTextColor(m3Color(com.google.android.material.R.attr.colorOnSurface));
            tvSource.setTextColor(m3Color(com.google.android.material.R.attr.colorOnSurfaceVariant));
            tvSource.setAlpha(0.85f);

            phrasePill.setColor(m3Color(com.google.android.material.R.attr.colorPrimaryContainer));
            tvPhraseBadge.setTextColor(m3Color(com.google.android.material.R.attr.colorOnPrimaryContainer));
            tvPhraseBadge.setTypeface(Typeface.DEFAULT_BOLD);

            speakPill.setColor(m3Color(com.google.android.material.R.attr.colorSecondaryContainer));
            tvSpeakBadge.setTextColor(m3Color(com.google.android.material.R.attr.colorOnSecondaryContainer));
        } else {
            card.setCardBackgroundColor(m3Color(com.google.android.material.R.attr.colorSurfaceContainerLow));
            card.setStrokeWidth(0);

            int muted = m3Color(com.google.android.material.R.attr.colorOnSurfaceVariant);
            tvTitle.setTextColor(muted);
            tvSource.setTextColor(muted);
            tvSource.setAlpha(0.65f);

            int highest = m3Color(com.google.android.material.R.attr.colorSurfaceContainerHighest);
            phrasePill.setColor(highest);
            tvPhraseBadge.setTextColor(muted);
            tvPhraseBadge.setTypeface(Typeface.DEFAULT);

            speakPill.setColor(highest);
            tvSpeakBadge.setTextColor(muted);
        }
        tvPhraseBadge.setBackground(phrasePill);
        tvSpeakBadge.setBackground(speakPill);
    }

    /**
     * 根据开关状态调整设置项标题和说明文字的强调/弱化配色。
     */
    private void applySwitchTextStyle(TextView tvTitle, TextView tvDesc, boolean active) {
        if (active) {
            tvTitle.setTextColor(m3Color(com.google.android.material.R.attr.colorOnSurface));
            tvDesc.setTextColor(m3Color(androidx.appcompat.R.attr.colorPrimary));
            tvDesc.setAlpha(0.9f);
        } else {
            int muted = m3Color(com.google.android.material.R.attr.colorOnSurfaceVariant);
            tvTitle.setTextColor(muted);
            tvDesc.setTextColor(muted);
            tvDesc.setAlpha(0.75f);
        }
    }

    /**
     * 解析并缓存包名对应的应用显示名称，获取失败时回退为包名本身。
     */
    private String resolveAppDisplayName(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "";
        String cached = appLabelCache.get(pkg);
        if (cached != null) return cached;
        String label = pkg;
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) {
                label = cs.toString();
            }
        } catch (Throwable ignored) {}
        appLabelCache.put(pkg, label);
        return label;
    }

    /**
     * 向系统桌面派发单条规则的快捷方式执行与 TTS 播报广播，用于界面内一键测试。
     */
    private void testRule(ConfigStore.Rule rule) {
        if (!launcherConnected) {
            Toast.makeText(this, "系统桌面作用域尚未连接，请先按顶部引导启用模块并重启桌面", Toast.LENGTH_LONG).show();
            return;
        }
        Intent bc = new Intent(ConfigStore.ACTION_RUN_SHORTCUT);
        bc.setPackage(ConfigStore.LAUNCHER_PKG);
        bc.putExtra(ConfigStore.EXTRA_PKG, rule.pkg);
        bc.putExtra(ConfigStore.EXTRA_ID, rule.id);
        String spoken = ConfigStore.resolveSpeakText(config, rule);
        if (!spoken.isEmpty()) {
            bc.putExtra(ConfigStore.EXTRA_SPEAK_TEXT, spoken);
            bc.putExtra(ConfigStore.EXTRA_TTS_ENGINE, config.ttsEngine);
        }
        sendBroadcast(bc);
        Toast.makeText(this, "已触发桌面快捷方式：" + rule.label, Toast.LENGTH_SHORT).show();
    }

    /**
     * 向系统桌面请求已固定的快捷方式列表，并按模式启动扫描超时保护。
     */
    private void requestDesktopShortcuts(int mode) {
        pendingScanMode = mode;
        uiHandler.removeCallbacks(scanTimeoutRunnable);
        uiHandler.postDelayed(scanTimeoutRunnable, SCAN_TIMEOUT_MS);

        Intent q = new Intent(ConfigStore.ACTION_QUERY_SHORTCUTS);
        q.setPackage(ConfigStore.LAUNCHER_PKG);
        q.putExtra(ConfigStore.EXTRA_REPLY_PKG, getPackageName());
        sendBroadcast(q);
        if (mode != SCAN_FIRST_INIT) {
            Toast.makeText(this, "正在扫描桌面快捷方式…", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 手动扫描桌面超时未响应时弹出排查与重检引导对话框。
     */
    private void showMissingLauncherDialog() {
        new MaterialAlertDialogBuilder(this)
                .setTitle("未连接系统桌面")
                .setMessage("暂未收到系统桌面的响应。请确认已在 Vector / 新版 LSPosed（API 101+）中启用「小布捷径」，并强行停止重启系统桌面。")
                .setPositiveButton("重新检测", (d, w) -> checkScopeStatus())
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 解析桌面返回的快捷方式列表，区分首次自动初始化与手动导入模式弹出多选导入对话框。
     */
    private void handleDesktopShortcutsResult(String json, int mode) {
        final List<String[]> allItems = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(json == null ? "[]" : json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String pkg = o.optString("pkg", "");
                String id = o.optString("id", "");
                String label = o.optString("label", id);
                String appLabel = o.optString("appLabel", "");
                if (pkg.isEmpty() || id.isEmpty()) continue;
                // 排除小布和本模块自身，避免导入无意义的自触发项
                if (ConfigStore.BREENO_PKG.equals(pkg) || ConfigStore.SELF_PKG.equals(pkg)) continue;
                if (!appLabel.isEmpty()) {
                    appLabelCache.put(pkg, appLabel);
                }
                allItems.add(new String[]{pkg, id, label, appLabel});
            }
        } catch (Throwable ignored) {}

        if (allItems.isEmpty()) {
            config.initializedFromDesktop = true;
            saveConfig(false);
            new MaterialAlertDialogBuilder(this)
                    .setTitle("桌面暂无固定快捷方式")
                    .setMessage("请先在米家 App（场景 → 右上角更多 → 添加到桌面）或微信小程序里将需要语音控制的功能「添加到桌面」，然后点击「从桌面导入」。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }

        Set<String> existingKeys = new HashSet<>();
        for (ConfigStore.Rule r : config.rules) {
            existingKeys.add(r.pkg + "\n" + r.id);
        }

        final List<String[]> newItems = new ArrayList<>();
        final List<String[]> existingItems = new ArrayList<>();
        for (String[] m : allItems) {
            if (!existingKeys.contains(m[0] + "\n" + m[1])) {
                newItems.add(m);
            } else {
                existingItems.add(m);
            }
        }

        if (mode == SCAN_FIRST_INIT) {
            if (newItems.isEmpty()) {
                config.initializedFromDesktop = true;
                saveConfig(false);
                return;
            }
            final String[] labels = new String[newItems.size()];
            final boolean[] checked = new boolean[newItems.size()];
            for (int i = 0; i < newItems.size(); i++) {
                String[] m = newItems.get(i);
                String appName = (m.length > 3 && !m[3].isEmpty()) ? m[3] : resolveAppDisplayName(m[0]);
                labels[i] = m[2] + "  (" + appName + ")";
                checked[i] = false;
            }
            new MaterialAlertDialogBuilder(this)
                    .setTitle("检测到 " + newItems.size() + " 个桌面快捷方式，请选择导入")
                    .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) -> checked[which] = isChecked)
                    .setPositiveButton("导入选中", (dialog, which) -> {
                        int added = 0;
                        // 倒序插入列表头部，保持用户在弹窗中看到的原始顺序
                        for (int i = newItems.size() - 1; i >= 0; i--) {
                            if (!checked[i]) continue;
                            String[] m = newItems.get(i);
                            config.rules.add(0, new ConfigStore.Rule(m[0], m[1], m[2], new String[]{m[2]}, true));
                            added++;
                        }
                        config.initializedFromDesktop = true;
                        saveConfig(added > 0);
                        renderRules();
                    })
                    .setNegativeButton("暂不导入", (dialog, which) -> {
                        config.initializedFromDesktop = true;
                        saveConfig(false);
                    })
                    .show();
            return;
        }

        // 手动导入时将未添加项排在前面，方便优先勾选
        final List<String[]> orderedItems = new ArrayList<>(newItems.size() + existingItems.size());
        orderedItems.addAll(newItems);
        orderedItems.addAll(existingItems);

        final String[] labels = new String[orderedItems.size()];
        final boolean[] checked = new boolean[orderedItems.size()];
        for (int i = 0; i < orderedItems.size(); i++) {
            String[] m = orderedItems.get(i);
            boolean isNew = i < newItems.size();
            String appName = (m.length > 3 && !m[3].isEmpty()) ? m[3] : resolveAppDisplayName(m[0]);
            labels[i] = m[2] + "  (" + appName + ")" + (isNew ? "" : " · 已添加");
            checked[i] = false;
        }

        String dialogTitle = newItems.isEmpty()
                ? "桌面快捷方式（" + existingItems.size() + " 个，均已添加）"
                : "从桌面导入（" + newItems.size() + " 个未添加）";

        new MaterialAlertDialogBuilder(this)
                .setTitle(dialogTitle)
                .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("导入选中", (dialog, which) -> {
                    int added = 0;
                    for (int i = orderedItems.size() - 1; i >= 0; i--) {
                        if (!checked[i]) continue;
                        String[] m = orderedItems.get(i);
                        config.rules.add(0, new ConfigStore.Rule(m[0], m[1], m[2], new String[]{m[2]}, true));
                        added++;
                    }
                    if (added == 0) {
                        Toast.makeText(this, "未选择要导入的快捷方式", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    config.initializedFromDesktop = true;
                    saveConfig(true);
                    renderRules();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 弹出规则编辑/新建对话框，校验必填项并保存后刷新列表。
     */
    private void showEditRuleDialog(final ConfigStore.Rule existing, final int editIndex) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_edit_rule, null, false);
        final TextInputEditText etLabel = view.findViewById(R.id.etRuleLabel);
        final TextInputEditText etPhrases = view.findViewById(R.id.etRulePhrases);
        final TextInputEditText etCustomSpeak = view.findViewById(R.id.etRuleCustomSpeak);
        final TextInputEditText etPkg = view.findViewById(R.id.etRulePkg);
        final TextInputEditText etId = view.findViewById(R.id.etRuleId);

        etLabel.setText(existing != null ? existing.label : "");
        etPhrases.setText(existing != null ? existing.phrasesDisplay() : "");
        etCustomSpeak.setText(existing != null ? existing.customSpeak : "");
        etPkg.setText(existing != null ? existing.pkg : ConfigStore.MIHOME_PKG);
        etId.setText(existing != null ? existing.id : "");

        new MaterialAlertDialogBuilder(this)
                .setTitle(editIndex >= 0 ? "编辑规则" : "添加规则")
                .setView(view)
                .setPositiveButton("保存", (d, w) -> {
                    String pkg = textOf(etPkg);
                    String id = textOf(etId);
                    String label = textOf(etLabel);
                    String phrasesRaw = textOf(etPhrases);
                    String customSpeak = textOf(etCustomSpeak);
                    if (pkg.isEmpty() || id.isEmpty() || phrasesRaw.isEmpty()) {
                        Toast.makeText(this, "包名、快捷方式 ID 和口令不能为空", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (label.isEmpty()) label = id;
                    // 支持中英文逗号或换行符分隔多条口令
                    String[] parts = phrasesRaw.split("[,，\\n]+");
                    ConfigStore.Rule newRule = new ConfigStore.Rule(pkg, id, label, parts, customSpeak,
                            existing == null || existing.enabled);
                    if (editIndex >= 0) {
                        config.rules.set(editIndex, newRule);
                    } else {
                        config.rules.add(0, newRule);
                    }
                    saveConfig(true);
                    renderRules();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 安全读取输入框的去除首尾空白后的文本内容。
     */
    private String textOf(TextInputEditText et) {
        return et.getText() == null ? "" : et.getText().toString().trim();
    }

    /**
     * 查询系统中已安装的 TTS 服务引擎，返回包名到显示名称的有序映射（优先标注 OPPO 语音）。
     */
    private Map<String, String> queryInstalledTtsEngines() {
        Map<String, String> engines = new LinkedHashMap<>();
        try {
            PackageManager pm = getPackageManager();
            List<ResolveInfo> list = pm.queryIntentServices(new Intent("android.intent.action.TTS_SERVICE"), 0);
            if (list != null) {
                for (ResolveInfo ri : list) {
                    if (ri == null || ri.serviceInfo == null) continue;
                    String pkg = ri.serviceInfo.packageName;
                    if (pkg == null || pkg.isEmpty() || engines.containsKey(pkg)) continue;
                    CharSequence appLabel = ri.serviceInfo.applicationInfo != null
                            ? ri.serviceInfo.applicationInfo.loadLabel(pm)
                            : ri.loadLabel(pm);
                    String label = appLabel != null && appLabel.length() > 0 ? appLabel.toString() : pkg;
                    if (ConfigStore.ENGINE_OPLUS.equals(pkg)) {
                        label = label + "（推荐 · 接近小布）";
                    }
                    engines.put(pkg, label);
                }
            }
        } catch (Throwable ignored) {}
        return engines;
    }

    /**
     * 将 TTS 引擎包名转换为界面友好的中文显示名称。
     */
    private String resolveEngineDisplayName(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "跟随系统默认";
        if (ConfigStore.ENGINE_OPLUS.equals(pkg)) return "OPPO 语音";
        if (ConfigStore.ENGINE_GOOGLE.equals(pkg)) return "Google 语音";
        Map<String, String> installed = queryInstalledTtsEngines();
        String name = installed.get(pkg);
        return name != null ? name : pkg;
    }

    /**
     * 弹出 TTS 引擎选择列表（OPPO 语音置顶，末尾包含跟随系统默认），选中后保存并试听。
     */
    private void showTtsEngineDialog() {
        Map<String, String> installed = queryInstalledTtsEngines();
        final List<String> pkgList = new ArrayList<>();
        final List<String> nameList = new ArrayList<>();

        // 若安装了 OPPO 语音则置顶推荐，其余引擎保持查询顺序
        if (installed.containsKey(ConfigStore.ENGINE_OPLUS)) {
            pkgList.add(ConfigStore.ENGINE_OPLUS);
            nameList.add(installed.get(ConfigStore.ENGINE_OPLUS));
        }
        for (Map.Entry<String, String> entry : installed.entrySet()) {
            if (!ConfigStore.ENGINE_OPLUS.equals(entry.getKey())) {
                pkgList.add(entry.getKey());
                nameList.add(entry.getValue());
            }
        }
        pkgList.add("");
        nameList.add("跟随系统默认");

        new MaterialAlertDialogBuilder(this)
                .setTitle("选择语音播报引擎")
                .setItems(nameList.toArray(new String[0]), (d, which) -> {
                    config.ttsEngine = pkgList.get(which);
                    tvTtsEngine.setText(resolveEngineDisplayName(config.ttsEngine));
                    saveConfig(false);
                    String sample = (config.speakText == null ? "好的，完成" : config.speakText).replace("{label}", "测试");
                    previewSpeak(sample, config.ttsEngine);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 试听指定 TTS 引擎：桌面已连接时优先通过桌面宿主播报，否则在本地进程初始化临时 {@link TextToSpeech} 播放。
     */
    private void previewSpeak(final String text, final String enginePkg) {
        // 桌面已连接时优先通过桌面宿主播报，以与实际语音触发环境一致
        if (launcherConnected) {
            Intent prev = new Intent(ConfigStore.ACTION_SPEAK_PREVIEW);
            prev.setPackage(ConfigStore.LAUNCHER_PKG);
            prev.putExtra(ConfigStore.EXTRA_SPEAK_TEXT, text);
            prev.putExtra(ConfigStore.EXTRA_TTS_ENGINE, enginePkg);
            sendBroadcast(prev);
            return;
        }
        if (localPreviewTts != null) {
            try { localPreviewTts.shutdown(); } catch (Throwable ignored) {}
            localPreviewTts = null;
        }
        final TextToSpeech[] holder = new TextToSpeech[1];
        TextToSpeech.OnInitListener listener = status -> {
            if (status == TextToSpeech.SUCCESS && holder[0] != null) {
                try {
                    holder[0].setLanguage(Locale.SIMPLIFIED_CHINESE);
                    holder[0].setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build());
                    holder[0].speak(text, TextToSpeech.QUEUE_FLUSH, null, "bmh_preview");
                } catch (Throwable ignored) {}
            }
        };
        holder[0] = (enginePkg == null || enginePkg.isEmpty())
                ? new TextToSpeech(this, listener)
                : new TextToSpeech(this, listener, enginePkg);
        localPreviewTts = holder[0];
    }

    /**
     * 构建带 Material Outlined 样式和标准边距的单输入框容器，供弹窗复用。
     */
    private FrameLayout wrapSingleInput(String hint, String initialText, int inputType, int minLines, final TextInputEditText[] out) {
        TextInputLayout til = new TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        til.setHint(hint);
        TextInputEditText et = new TextInputEditText(til.getContext());
        et.setText(initialText == null ? "" : initialText);
        et.setInputType(inputType);
        if (minLines > 1) {
            et.setMinLines(minLines);
            et.setMaxLines(12);
        }
        til.addView(et);
        out[0] = et;

        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(24), dp(12), dp(24), dp(4));
        box.addView(til, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    /**
     * 弹出全局默认语音播报内容编辑对话框（支持 {@code {label}} 占位符）。
     */
    private void showSpeakTextDialog() {
        final TextInputEditText[] holder = new TextInputEditText[1];
        FrameLayout box = wrapSingleInput("播报内容（支持 {label}）",
                config.speakText == null ? "好的，完成" : config.speakText,
                InputType.TYPE_CLASS_TEXT, 1, holder);
        new MaterialAlertDialogBuilder(this)
                .setTitle("自定义语音播报内容")
                .setMessage("默认「好的，完成」。也支持写「好的，已执行{label}」自动填入规则名。")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String val = textOf(holder[0]);
                    config.speakText = val.isEmpty() ? "好的，完成" : val;
                    tvSpeakText.setText(config.speakText);
                    saveConfig(true);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 将当前配置格式化为带缩进的 JSON 并复制到系统剪贴板。
     */
    private void exportConfigToClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("BreenoShortcut Config", config.toPrettyJson()));
                Toast.makeText(this, "配置 JSON 已复制到剪贴板", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable t) {
            Toast.makeText(this, "复制失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 弹出 JSON 导入对话框（若剪贴板内容为 JSON 对象则自动预填），校验通过后覆盖保存并重建界面。
     */
    private void showImportJsonDialog() {
        // 剪贴板首字符为 '{' 时自动预填，减少手动粘贴操作
        String prefill = "";
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence clip = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                if (clip != null && clip.toString().trim().startsWith("{")) {
                    prefill = clip.toString();
                }
            }
        } catch (Throwable ignored) {}

        final TextInputEditText[] holder = new TextInputEditText[1];
        FrameLayout box = wrapSingleInput("粘贴配置 JSON 文本", prefill,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, 5, holder);
        new MaterialAlertDialogBuilder(this)
                .setTitle("导入配置 JSON")
                .setView(box)
                .setPositiveButton("导入并覆盖", (d, w) -> {
                    String raw = textOf(holder[0]);
                    if (!raw.startsWith("{")) {
                        Toast.makeText(this, "JSON 格式无效", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    try {
                        new JSONObject(raw);
                        ConfigStore.Config parsed = ConfigStore.Config.fromJsonString(raw);
                        parsed.initializedFromDesktop = true;
                        config = parsed;
                        saveConfig(true);
                        recreate();
                    } catch (Throwable t) {
                        Toast.makeText(this, "解析失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 获取当前应用的 versionName；读取失败时返回默认版本号 {@code "1.0.0"}。
     */
    private String getCurrentVersionName() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (pi != null && pi.versionName != null && !pi.versionName.trim().isEmpty()) {
                return pi.versionName.trim();
            }
        } catch (Throwable ignored) {}
        return "1.0.0";
    }

    /**
     * 按 24 小时冷却间隔静默触发一次 GitHub Release 更新检查。
     */
    private void maybeAutoCheckUpdate() {
        SharedPreferences sp = getSharedPreferences("breenoshortcut_ui", Context.MODE_PRIVATE);
        long lastCheck = sp.getLong(UPDATE_PREF_KEY, 0L);
        long now = System.currentTimeMillis();
        if (now - lastCheck < UPDATE_CHECK_INTERVAL_MS) {
            return;
        }
        checkForUpdates(false);
    }

    /**
     * 在后台线程请求 GitHub 最新 Release 接口并比对版本号，发现新版本时弹窗引导下载。
     */
    private void checkForUpdates(final boolean manual) {
        if (!checkingUpdate.compareAndSet(false, true)) {
            if (manual) {
                Toast.makeText(this, "正在检查更新…", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (manual) {
            Toast.makeText(this, "正在检查更新…", Toast.LENGTH_SHORT).show();
        }
        final String localVersion = getCurrentVersionName();
        // 先更新检查时间戳，避免网络异常时每次启动重复请求
        getSharedPreferences("breenoshortcut_ui", Context.MODE_PRIVATE)
                .edit()
                .putLong(UPDATE_PREF_KEY, System.currentTimeMillis())
                .apply();

        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(UPDATE_API_URL);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(UPDATE_CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(UPDATE_READ_TIMEOUT_MS);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                conn.setRequestProperty("User-Agent", "BreenoShortcut/" + localVersion);

                int code = conn.getResponseCode();
                if (code != HttpURLConnection.HTTP_OK) {
                    throw new IllegalStateException("HTTP " + code);
                }

                StringBuilder sb = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line);
                    }
                }

                JSONObject obj = new JSONObject(sb.toString());
                final String tagName = obj.optString("tag_name", "").trim();
                final String body = obj.optString("body", "").trim();
                final String htmlUrl = obj.optString("html_url", "").trim();

                if (tagName.isEmpty() || htmlUrl.isEmpty()) {
                    throw new IllegalStateException("Empty release metadata");
                }

                final boolean newer = isNewerVersion(tagName, localVersion);
                uiHandler.post(() -> {
                    checkingUpdate.set(false);
                    if (isFinishing() || isDestroyed()) return;
                    if (newer) {
                        String msg = body.isEmpty() ? "已有新版本发布，建议前往下载更新。" : body;
                        new MaterialAlertDialogBuilder(this)
                                .setTitle("发现新版本 " + tagName)
                                .setMessage(msg)
                                .setNegativeButton("稍后", null)
                                .setPositiveButton("前往下载", (d, w) -> {
                                    try {
                                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(htmlUrl)));
                                    } catch (Throwable t) {
                                        Toast.makeText(this, "无法打开浏览器", Toast.LENGTH_SHORT).show();
                                    }
                                })
                                .show();
                    } else if (manual) {
                        Toast.makeText(this, "当前已是最新版本 (v" + localVersion + ")", Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Throwable t) {
                uiHandler.post(() -> {
                    checkingUpdate.set(false);
                    if (manual && !isFinishing() && !isDestroyed()) {
                        Toast.makeText(this, "检查失败，请稍后重试", Toast.LENGTH_SHORT).show();
                    }
                });
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }, "BreenoShortcut-UpdateCheck").start();
    }

    /**
     * 按语义化数字段逐位比较远端标签版本是否高于本地版本。
     */
    private static boolean isNewerVersion(String remoteTag, String localVersion) {
        int[] remote = parseVersionParts(remoteTag);
        int[] local = parseVersionParts(localVersion);
        int len = Math.max(remote.length, local.length);
        for (int i = 0; i < len; i++) {
            int r = i < remote.length ? remote[i] : 0;
            int l = i < local.length ? local[i] : 0;
            if (r != l) {
                return r > l;
            }
        }
        return false;
    }

    /**
     * 将版本字符串（如 {@code v1.2.3-beta}）拆解为纯数字版本段数组。
     */
    private static int[] parseVersionParts(String raw) {
        if (raw == null) return new int[]{0};
        String s = raw.trim();
        // 去掉 v/V 前缀及 -beta 等预发布后缀
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1);
        }
        int dash = s.indexOf('-');
        if (dash >= 0) {
            s = s.substring(0, dash);
        }
        String[] tokens = s.split("\\.");
        int[] parts = new int[tokens.length];
        for (int i = 0; i < tokens.length; i++) {
            try {
                parts[i] = Integer.parseInt(tokens[i].replaceAll("[^0-9]", ""));
            } catch (Throwable ignored) {
                parts[i] = 0;
            }
        }
        return parts;
    }

    /**
     * 保存配置到本地并广播同步到小布助手，按需弹出成功提示。
     */
    private void saveConfig(boolean toast) {
        ConfigStore.saveLocalAndBroadcast(this, config);
        if (toast) {
            Toast.makeText(this, "已保存并实时同步到小布", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 判断当前是否处于系统深色模式。
     */
    private boolean isNightMode() {
        int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    /**
     * 读取当前主题下的 Material 3 颜色属性，缺失时回退为灰色。
     */
    private int m3Color(int attr) {
        return MaterialColors.getColor(this, attr, Color.GRAY);
    }

    /**
     * 返回适配深浅色模式的「正常状态」绿色卡片背景色。
     */
    private int colorGreenContainer() {
        return isNightMode() ? Color.parseColor("#183823") : Color.parseColor("#E6F4EA");
    }

    /**
     * 返回适配深浅色模式的「正常状态」绿色前景色。
     */
    private int colorOnGreenContainer() {
        return isNightMode() ? Color.parseColor("#A8DAB5") : Color.parseColor("#137333");
    }

    /**
     * 返回适配深浅色模式的「正常状态」绿色边框色。
     */
    private int colorGreenBorder() {
        return isNightMode() ? Color.parseColor("#3C7D50") : Color.parseColor("#A8DAB5");
    }

    /**
     * 将 dp 值按当前屏幕密度换算为像素值。
     */
    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
