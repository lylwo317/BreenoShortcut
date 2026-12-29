package io.github.lylwo317.breenoshortcut;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.LauncherApps;
import android.content.pm.ShortcutInfo;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * libxposed 模块入口，分别注入小布助手（语音识别拦截与取消）和系统桌面（启动快捷方式、查询固定快捷方式与托管 TTS 播报）。
 */
public class BreenoShortcutHook extends XposedModule {
    private static final String LOG_TAG = "BreenoShortcut";
    private static final String TAG = "[BreenoShortcut] ";

    private static volatile BreenoShortcutHook moduleInstance = null;

    private static final long LISTENING_WINDOW_MS = 15000L;
    private static final long ASR_MATCH_FRESH_MS = 6000L;
    private static final long INTERCEPT_GUARD_MS = 4000L;
    private static final long CMD_EXEC_COOLDOWN_MS = 2500L;
    private static final long KILL_SELF_DELAY_MS = 50L;
    private static final int STREAM_ASR_SOURCE = -1001;

    private static volatile Handler mainHandler;
    private static volatile Context breenoAppContext = null;
    private static volatile WeakReference<Activity> activeActivityRef = new WeakReference<>(null);
    private static volatile WeakReference<Object> activeTcpClientRef = new WeakReference<>(null);
    private static volatile WeakReference<View> blankCancelViewRef = new WeakReference<>(null);

    private static volatile long lastListeningMs = 0L;
    private static volatile String lastMatchedNorm = "";
    private static volatile ConfigStore.Rule lastMatchedRule = null;
    private static volatile long lastMatchedMs = 0L;
    private static volatile int matchedSourceHash = 0;
    private static final AtomicBoolean sessionIntercepted = new AtomicBoolean(false);
    private static volatile long lastInterceptMs = 0L;

    private static volatile long lastCmdExecMs = 0L;
    private static volatile String lastLoggedText = "";

    private static final AtomicBoolean launcherReceiverRegistered = new AtomicBoolean(false);
    private static final AtomicBoolean breenoReceiverRegistered = new AtomicBoolean(false);

    // Launcher-hosted TTS (immune to ColorOS Hans Freezer)
    private static final Object LAUNCHER_TTS_LOCK = new Object();
    private static volatile TextToSpeech launcherTts = null;
    private static volatile String launcherTtsEngine = "";
    private static volatile boolean launcherTtsReady = false;

    private static volatile ConfigStore.Config currentConfig = ConfigStore.createDefault();
    private static volatile Map<String, ConfigStore.Rule> phraseMap = currentConfig.buildPhraseMap();
    private static volatile Map<String, ConfigStore.Rule> pinnedShortcutMap = Collections.emptyMap();

    /**
     * 统一日志输出，优先走 XposedModule 日志接口，未初始化时回退到 Android Log。
     */
    private static void logMsg(String msg) {
        BreenoShortcutHook inst = moduleInstance;
        if (inst != null) {
            inst.log(Log.INFO, LOG_TAG, msg);
        } else {
            Log.i(LOG_TAG, msg);
        }
    }

    /**
     * Hook 指定类上所有与 {@code methodName} 同名的非抽象声明方法。
     */
    private void hookAllMethods(Class<?> cls, String methodName, XposedInterface.Hooker hooker) {
        for (Method m : cls.getDeclaredMethods()) {
            if (!methodName.equals(m.getName())) continue;
            if (Modifier.isAbstract(m.getModifiers())) continue;
            hook(m).intercept(hooker);
        }
    }

    /**
     * Hook 指定类上声明的全部构造方法。
     */
    private void hookAllConstructors(Class<?> cls, XposedInterface.Hooker hooker) {
        for (Constructor<?> c : cls.getDeclaredConstructors()) {
            hook(c).intercept(hooker);
        }
    }

    /**
     * libxposed 目标包就绪回调，按包名分别挂载小布助手或系统桌面的 Hook。
     */
    @Override
    public void onPackageReady(PackageReadyParam param) {
        moduleInstance = this;
        String pkg = param.getPackageName();
        String proc = Application.getProcessName();
        if (ConfigStore.BREENO_PKG.equals(pkg)) {
            logMsg(TAG + "Initializing in " + proc + " (libxposed api=" + getApiVersion() + ")");
            hookBreenoConfigSync();
            hookActivityLifecycle();
            hookBlankCancelView();
            hookBreenoStableProtocol(param.getClassLoader());
            hookTextView();
        } else if (ConfigStore.LAUNCHER_PKG.equals(pkg)) {
            logMsg(TAG + "Initializing in " + proc + " (libxposed api=" + getApiVersion() + ")");
            hookLauncherReceiver();
        }
    }

    /**
     * 在系统桌面进程后台线程中执行 TTS 播报（避开 ColorOS Hans 冻结），目标引擎不可用时回退系统默认引擎。
     */
    private static void speakInLauncher(final Context appCtx, final String text, final String enginePkg, final long delayMs) {
        if (appCtx == null || text == null || text.trim().isEmpty()) return;
        final String cleanText = text.trim();
        final String targetEngine = enginePkg == null ? "" : enginePkg.trim();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (delayMs > 0) {
                        Thread.sleep(delayMs);
                    }
                    // 优先使用指定引擎；未就绪时回退到系统默认 TTS 引擎
                    TextToSpeech tts = ensureLauncherTts(appCtx, targetEngine);
                    if (tts == null || !launcherTtsReady) {
                        logMsg(TAG + "Launcher TTS (" + targetEngine + ") not ready, fallback to default");
                        tts = ensureLauncherTts(appCtx, "");
                    }
                    if (tts == null || !launcherTtsReady) {
                        logMsg(TAG + "Launcher TTS unavailable, skip speaking");
                        return;
                    }
                    final String uttId = "bs_l_" + System.currentTimeMillis();
                    final CountDownLatch done = new CountDownLatch(1);
                    tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override
                        public void onStart(String utteranceId) {}

                        @Override
                        public void onDone(String utteranceId) {
                            if (uttId.equals(utteranceId)) done.countDown();
                        }

                        @Override
                        public void onError(String utteranceId) {
                            if (uttId.equals(utteranceId)) done.countDown();
                        }
                    });
                    int res = tts.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, uttId);
                    logMsg(TAG + "Launcher TTS (" + launcherTtsEngine + ") speak [" + cleanText + "] res=" + res);
                    if (res == TextToSpeech.SUCCESS) {
                        // 等待本次播报结束或超时，避免线程提前退出
                        done.await(4500L, TimeUnit.MILLISECONDS);
                    }
                } catch (Throwable t) {
                    logMsg(TAG + "Launcher TTS error: " + t);
                }
            }
        }, "BreenoShortcut-TTS").start();
    }

    /**
     * 线程安全地获取或重建指定引擎的桌面宿主 {@link TextToSpeech} 实例。
     */
    private static TextToSpeech ensureLauncherTts(Context appCtx, final String enginePkg) {
        synchronized (LAUNCHER_TTS_LOCK) {
            // 同一引擎已就绪时直接复用，避免重复初始化开销
            if (launcherTts != null && launcherTtsReady && enginePkg.equals(launcherTtsEngine)) {
                return launcherTts;
            }
            // 切换引擎或旧实例未就绪时先释放，防止连接泄漏
            if (launcherTts != null) {
                try { launcherTts.shutdown(); } catch (Throwable ignored) {}
                launcherTts = null;
                launcherTtsReady = false;
                launcherTtsEngine = "";
            }
            final CountDownLatch initLatch = new CountDownLatch(1);
            final TextToSpeech[] holder = new TextToSpeech[1];
            TextToSpeech.OnInitListener listener = new TextToSpeech.OnInitListener() {
                @Override
                public void onInit(int status) {
                    if (status == TextToSpeech.SUCCESS && holder[0] != null) {
                        try {
                            // 使用助手语音通道，与系统语音播报行为保持一致
                            holder[0].setLanguage(Locale.SIMPLIFIED_CHINESE);
                            holder[0].setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build());
                            launcherTtsReady = true;
                        } catch (Throwable t) {
                            logMsg(TAG + "Launcher TTS configure error: " + t);
                        }
                    } else {
                        logMsg(TAG + "Launcher TTS init failed (" + enginePkg + ") status=" + status);
                    }
                    initLatch.countDown();
                }
            };
            holder[0] = enginePkg.isEmpty()
                    ? new TextToSpeech(appCtx, listener)
                    : new TextToSpeech(appCtx, listener, enginePkg);
            try {
                // 最多等待 3 秒完成异步绑定
                initLatch.await(3000L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {}
            if (launcherTtsReady) {
                launcherTts = holder[0];
                launcherTtsEngine = enginePkg;
                return launcherTts;
            }
            try { holder[0].shutdown(); } catch (Throwable ignored) {}
            return null;
        }
    }

    /**
     * 向请求方包名回复 {@link ConfigStore#ACTION_PONG} 广播，用于模块作用域连通性检测。
     */
    private static void sendPong(Context ctx, String replyPkg, String source) {
        if (ctx == null || replyPkg == null || replyPkg.isEmpty()) return;
        try {
            Intent pong = new Intent(ConfigStore.ACTION_PONG);
            pong.setPackage(replyPkg);
            pong.putExtra(ConfigStore.EXTRA_PING_SOURCE, source);
            ctx.sendBroadcast(pong);
        } catch (Throwable ignored) {}
    }

    /**
     * 在系统桌面进程注册广播接收器，处理快捷方式启动、固定快捷方式查询、TTS 试听与心跳检测。
     */
    private void hookLauncherReceiver() {
        try {
            XposedInterface.Hooker registerHook = chain -> {
                Object result = chain.proceed();
                Object thisObj = chain.getThisObject();
                if (!(thisObj instanceof Context)) return result;
                // CAS 确保同一进程内只注册一次广播接收器
                if (!launcherReceiverRegistered.compareAndSet(false, true)) return result;
                final Context appCtx = ((Context) thisObj).getApplicationContext();
                if (appCtx == null) {
                    launcherReceiverRegistered.set(false);
                    return result;
                }
                try {
                    IntentFilter filter = new IntentFilter();
                    filter.addAction(ConfigStore.ACTION_RUN_SHORTCUT);
                    filter.addAction(ConfigStore.ACTION_SPEAK_PREVIEW);
                    filter.addAction(ConfigStore.ACTION_QUERY_SHORTCUTS);
                    filter.addAction(ConfigStore.ACTION_PING);

                    BroadcastReceiver receiver = new BroadcastReceiver() {
                        @Override
                        public void onReceive(Context context, Intent intent) {
                            String action = intent.getAction();
                            if (ConfigStore.ACTION_PING.equals(action)) {
                                sendPong(context, intent.getStringExtra(ConfigStore.EXTRA_REPLY_PKG), ConfigStore.SOURCE_LAUNCHER);
                            } else if (ConfigStore.ACTION_SPEAK_PREVIEW.equals(action)) {
                                String speakText = intent.getStringExtra(ConfigStore.EXTRA_SPEAK_TEXT);
                                String ttsEngine = intent.getStringExtra(ConfigStore.EXTRA_TTS_ENGINE);
                                if (speakText != null && !speakText.trim().isEmpty()) {
                                    speakInLauncher(appCtx, speakText, ttsEngine, 0L);
                                }
                            } else if (ConfigStore.ACTION_RUN_SHORTCUT.equals(action)) {
                                String pkg = intent.getStringExtra(ConfigStore.EXTRA_PKG);
                                String id = intent.getStringExtra(ConfigStore.EXTRA_ID);
                                String speakText = intent.getStringExtra(ConfigStore.EXTRA_SPEAK_TEXT);
                                String ttsEngine = intent.getStringExtra(ConfigStore.EXTRA_TTS_ENGINE);
                                if (pkg == null || id == null) return;
                                try {
                                    LauncherApps la = (LauncherApps) context.getSystemService(Context.LAUNCHER_APPS_SERVICE);
                                    if (la == null) return;
                                    la.startShortcut(pkg, id, null, null, Process.myUserHandle());
                                    logMsg(TAG + "Launcher started shortcut: pkg=" + pkg + " id=" + id);
                                } catch (Throwable t) {
                                    logMsg(TAG + "Launcher failed to start shortcut (" + pkg + "/" + id + "): " + t);
                                }
                                if (speakText != null && !speakText.trim().isEmpty()) {
                                    // 延迟 280ms 播报，避开快捷方式启动瞬间的音频焦点竞争
                                    speakInLauncher(appCtx, speakText, ttsEngine, 280L);
                                }
                            } else if (ConfigStore.ACTION_QUERY_SHORTCUTS.equals(action)) {
                                String replyPkg = intent.getStringExtra(ConfigStore.EXTRA_REPLY_PKG);
                                if (replyPkg == null || replyPkg.isEmpty()) return;
                                try {
                                    LauncherApps la = (LauncherApps) context.getSystemService(Context.LAUNCHER_APPS_SERVICE);
                                    if (la == null) return;
                                    // 仅查询当前用户下已固定到桌面的快捷方式
                                    LauncherApps.ShortcutQuery q = new LauncherApps.ShortcutQuery();
                                    q.setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED);
                                    List<ShortcutInfo> list = la.getShortcuts(q, Process.myUserHandle());
                                    JSONArray arr = new JSONArray();
                                    android.content.pm.PackageManager pm = context.getPackageManager();
                                    if (list != null) {
                                        for (ShortcutInfo si : list) {
                                            if (si == null) continue;
                                            JSONObject o = new JSONObject();
                                            String sPkg = si.getPackage();
                                            o.put("pkg", sPkg);
                                            o.put("id", si.getId());
                                            CharSequence lbl = si.getShortLabel();
                                            o.put("label", lbl != null && lbl.length() > 0 ? lbl.toString() : si.getId());
                                            try {
                                                CharSequence appLbl = pm.getApplicationLabel(pm.getApplicationInfo(sPkg, 0));
                                                if (appLbl != null && appLbl.length() > 0) {
                                                    o.put("appLabel", appLbl.toString());
                                                }
                                            } catch (Throwable ignored) {}
                                            arr.put(o);
                                        }
                                    }
                                    Intent resp = new Intent(ConfigStore.ACTION_SHORTCUTS_RESULT);
                                    resp.setPackage(replyPkg);
                                    resp.putExtra(ConfigStore.EXTRA_SHORTCUTS_JSON, arr.toString());
                                    context.sendBroadcast(resp);
                                    logMsg(TAG + "Sent " + arr.length() + " pinned shortcuts to " + replyPkg);
                                } catch (Throwable t) {
                                    logMsg(TAG + "Failed to query pinned shortcuts: " + t);
                                }
                            }
                        }
                    };
                    appCtx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
                    logMsg(TAG + "Registered shortcut runner + TTS + query receiver in " + ConfigStore.LAUNCHER_PKG);
                } catch (Throwable t) {
                    launcherReceiverRegistered.set(false);
                    logMsg(TAG + "Failed to register receiver in launcher: " + t);
                }
                return result;
            };
            hookAllMethods(Application.class, "onCreate", registerHook);
            hookAllMethods(Activity.class, "onCreate", registerHook);
        } catch (Throwable t) {
            logMsg(TAG + "Failed to hook launcher: " + t);
        }
    }

    /**
     * 在小布助手进程初始化配置加载，并注册配置热更新、桌面快捷方式缓存与心跳响应广播接收器。
     */
    private void hookBreenoConfigSync() {
        try {
            XposedInterface.Hooker initHook = chain -> {
                Object result = chain.proceed();
                Object thisObj = chain.getThisObject();
                if (!(thisObj instanceof Context)) return result;
                final Context appCtx = ((Context) thisObj).getApplicationContext();
                if (appCtx != null) {
                    breenoAppContext = appCtx;
                }
                if (!breenoReceiverRegistered.compareAndSet(false, true)) return result;
                if (appCtx == null) {
                    breenoReceiverRegistered.set(false);
                    return result;
                }
                try {
                    // 先通过 ContentProvider 拉取最新持久化配置，再监听后续热更新广播
                    applyConfig(ConfigStore.loadFromProvider(appCtx), appCtx);

                    IntentFilter filter = new IntentFilter();
                    filter.addAction(ConfigStore.ACTION_CONFIG_UPDATED);
                    filter.addAction(ConfigStore.ACTION_SHORTCUTS_RESULT);
                    filter.addAction(ConfigStore.ACTION_PING);
                    appCtx.registerReceiver(new BroadcastReceiver() {
                        @Override
                        public void onReceive(Context context, Intent intent) {
                            String action = intent.getAction();
                            if (ConfigStore.ACTION_PING.equals(action)) {
                                sendPong(context, intent.getStringExtra(ConfigStore.EXTRA_REPLY_PKG), ConfigStore.SOURCE_BREENO);
                            } else if (ConfigStore.ACTION_CONFIG_UPDATED.equals(action)) {
                                String raw = intent.getStringExtra(ConfigStore.EXTRA_CONFIG_JSON);
                                ConfigStore.Config cfg = raw != null
                                        ? ConfigStore.Config.fromJsonString(raw)
                                        : ConfigStore.loadFromProvider(context);
                                applyConfig(cfg, context);
                            } else if (ConfigStore.ACTION_SHORTCUTS_RESULT.equals(action)) {
                                updatePinnedCache(intent.getStringExtra(ConfigStore.EXTRA_SHORTCUTS_JSON));
                            }
                        }
                    }, filter, Context.RECEIVER_EXPORTED);
                    logMsg(TAG + "Config loaded (" + phraseMap.size() + " phrases) & live sync registered");
                } catch (Throwable t) {
                    breenoReceiverRegistered.set(false);
                    logMsg(TAG + "Failed to init config sync in Breeno: " + t);
                }
                return result;
            };
            hookAllMethods(Application.class, "onCreate", initHook);
            hookAllMethods(Activity.class, "onCreate", initHook);
        } catch (Throwable t) {
            logMsg(TAG + "Failed to hook Breeno config sync: " + t);
        }
    }

    /**
     * 应用新配置并重建口令索引；若开启自动匹配全部桌面快捷方式，则向桌面请求最新快照。
     */
    private static void applyConfig(ConfigStore.Config cfg, Context ctx) {
        if (cfg == null) return;
        currentConfig = cfg;
        phraseMap = cfg.buildPhraseMap();
        logMsg(TAG + "Applied config: enabled=" + cfg.enabled
                + " autoMatchAll=" + cfg.autoMatchAllPinned
                + " phrases=" + phraseMap.size());
        if (cfg.autoMatchAllPinned && ctx != null) {
            requestPinnedSnapshot(ctx);
        }
    }

    /**
     * 向系统桌面发送广播，请求返回所有已固定的桌面快捷方式列表。
     */
    private static void requestPinnedSnapshot(Context ctx) {
        try {
            Intent q = new Intent(ConfigStore.ACTION_QUERY_SHORTCUTS);
            q.setPackage(ConfigStore.LAUNCHER_PKG);
            q.putExtra(ConfigStore.EXTRA_REPLY_PKG, ConfigStore.BREENO_PKG);
            ctx.sendBroadcast(q);
        } catch (Throwable ignored) {}
    }

    /**
     * 解析桌面返回的快捷方式 JSON，刷新用于自动匹配的归一化映射缓存（排除小布和本模块自身）。
     */
    private static void updatePinnedCache(String json) {
        Map<String, ConfigStore.Rule> map = new HashMap<>();
        try {
            JSONArray arr = new JSONArray(json == null ? "[]" : json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String pkg = o.optString("pkg", "");
                String id = o.optString("id", "");
                String label = o.optString("label", id);
                if (pkg.isEmpty() || id.isEmpty()) continue;
                // 排除小布与本模块自身的快捷方式，防止自触发循环
                if (ConfigStore.BREENO_PKG.equals(pkg) || ConfigStore.SELF_PKG.equals(pkg)) continue;
                String norm = ConfigStore.normalizeCommand(label);
                if (!norm.isEmpty()) {
                    map.put(norm, new ConfigStore.Rule(pkg, id, label, new String[]{label}, true));
                }
            }
        } catch (Throwable ignored) {}
        pinnedShortcutMap = map;
        logMsg(TAG + "Cached " + map.size() + " pinned desktop shortcuts for auto-match");
    }

    /**
     * 根据归一化口令查找匹配规则：优先匹配用户显式配置，未命中且开启自动匹配时再查桌面快捷方式缓存。
     */
    private static ConfigStore.Rule findMatchedRule(String norm) {
        if (norm == null || norm.isEmpty()) return null;
        ConfigStore.Rule matched = phraseMap.get(norm);
        ConfigStore.Config cfg = currentConfig;
        if (matched == null && cfg != null && cfg.autoMatchAllPinned) {
            matched = pinnedShortcutMap.get(norm);
        }
        return matched;
    }

    /**
     * 重置单轮语音会话的拦截与匹配状态，在新的聆听周期开始时调用。
     */
    private static void resetSessionState() {
        sessionIntercepted.set(false);
        lastMatchedNorm = "";
        lastMatchedRule = null;
        lastMatchedMs = 0L;
        matchedSourceHash = 0;
        lastLoggedText = "";
    }

    /**
     * 清空当前已命中的待提交规则状态（识别文本继续变化且不再匹配时调用）。
     */
    private static void clearMatchedState() {
        lastMatchedNorm = "";
        lastMatchedRule = null;
        lastMatchedMs = 0L;
        matchedSourceHash = 0;
    }

    /**
     * 统一处理流式 ASR 或界面文本识别结果：命中规则时立即触发拦截，文本变化失配时清除挂起命中。
     */
    private static void onRecognizedText(Context ctx, int sourceHash, String raw, boolean fromStreamAsr) {
        ConfigStore.Config cfg = currentConfig;
        if (cfg == null || !cfg.enabled) return;
        String norm = ConfigStore.normalizeCommand(raw);
        if (norm.isEmpty()) return;

        long now = SystemClock.elapsedRealtime();
        // 已拦截的保护窗口内直接忽略后续识别回调，避免重复触发
        if (sessionIntercepted.get() && (now - lastInterceptMs) < INTERCEPT_GUARD_MS) {
            return;
        }

        if (fromStreamAsr) {
            lastListeningMs = now;
        }

        if (cfg.debugLog && fromStreamAsr && !norm.equals(lastLoggedText)) {
            lastLoggedText = norm;
            logMsg(TAG + "streamAsr: [" + norm + "]");
        }

        ConfigStore.Rule matched = findMatchedRule(norm);
        if (matched != null) {
            lastMatchedNorm = norm;
            lastMatchedRule = matched;
            lastMatchedMs = now;
            matchedSourceHash = sourceHash;
            executeIntercept(ctx, norm, matched);
        } else if (fromStreamAsr || (matchedSourceHash != 0 && sourceHash == matchedSourceHash)) {
            // 同一来源的识别文本继续变长/变化且不再命中时，撤销之前挂起的匹配
            if (lastMatchedRule != null) {
                if (cfg.debugLog) {
                    logMsg(TAG + "Cleared matched [" + lastMatchedNorm + "] because text changed to: [" + norm + "]");
                }
                clearMatchedState();
            }
        }
    }

    /**
     * Zero-obfuscation hooks: ONLY Android framework APIs, @PayloadName protocol models, and public SDK classes.
     */
    private void hookBreenoStableProtocol(ClassLoader cl) {
        if (cl == null) return;

        // 1. VoiceStartEventPayload: reset per-utterance state cleanly
        try {
            Class<?> voiceStartCls = Class.forName(
                    "com.heytap.speech.engine.protocol.event.payload.speechRecognizer.VoiceStartEventPayload",
                    false, cl);
            hookAllConstructors(voiceStartCls, chain -> {
                resetSessionState();
                lastListeningMs = SystemClock.elapsedRealtime();
                ConfigStore.Config cfg = currentConfig;
                if (cfg != null && cfg.autoMatchAllPinned && pinnedShortcutMap.isEmpty() && breenoAppContext != null) {
                    requestPinnedSnapshot(breenoAppContext);
                }
                return chain.proceed();
            });
            logMsg(TAG + "Hooked VoiceStartEventPayload");
        } catch (Throwable t) {
            logMsg(TAG + "VoiceStartEventPayload hook skipped: " + t);
        }

        // 2. VoiceCompleteEventPayload: guard commit packet during intercept window
        try {
            Class<?> voiceCompleteCls = Class.forName(
                    "com.heytap.speech.engine.protocol.event.payload.speechRecognizer.VoiceCompleteEventPayload",
                    false, cl);
            hookAllConstructors(voiceCompleteCls, chain -> {
                ConfigStore.Config cfg = currentConfig;
                List<Object> argList = chain.getArgs();
                if (cfg != null && cfg.enabled && argList.size() == 2) {
                    Object a0 = argList.get(0);
                    Object a1 = argList.get(1);
                    boolean typesOk = (a0 == null || a0 instanceof String)
                            && (a1 == null || a1 instanceof Boolean);
                    if (typesOk && !Boolean.TRUE.equals(a1)) {
                        long now = SystemClock.elapsedRealtime();
                        // 情况 A：本轮已执行拦截，强制将提交包改为 cancel=true 阻止云端响应
                        if (sessionIntercepted.get() && (now - lastInterceptMs) < INTERCEPT_GUARD_MS) {
                            Object[] args = argList.toArray();
                            args[0] = "interruptByUI_8";
                            args[1] = Boolean.TRUE;
                            return chain.proceed(args);
                        }
                        // 情况 B：命中结果仍新鲜但尚未派发拦截，补触发一次并取消提交
                        ConfigStore.Rule matched = lastMatchedRule;
                        String norm = lastMatchedNorm;
                        if (matched != null && norm != null && !norm.isEmpty() && (now - lastMatchedMs) <= ASR_MATCH_FRESH_MS) {
                            logMsg(TAG + "VoiceComplete intercepted -> forced cancel=true for [" + norm + "]");
                            Object[] args = argList.toArray();
                            args[0] = "interruptByUI_8";
                            args[1] = Boolean.TRUE;
                            executeIntercept(breenoAppContext, norm, matched);
                            return chain.proceed(args);
                        }
                    }
                }
                return chain.proceed();
            });
            logMsg(TAG + "Hooked VoiceCompleteEventPayload");
        } catch (Throwable t) {
            logMsg(TAG + "VoiceCompleteEventPayload hook skipped: " + t);
        }

        // 3. ProtoMessage (TapConnect SDK): TCP safety net
        try {
            Class<?> protoCls = Class.forName("com.heytap.connect.service.ProtoMessage", false, cl);
            hookAllConstructors(protoCls, chain -> {
                List<Object> argList = chain.getArgs();
                if (argList.size() >= 3 && argList.get(2) instanceof String) {
                    String json = (String) argList.get(2);
                    if (!json.contains("\"VoiceAudio\"") && json.contains("\"VoiceComplete\"")) {
                        long now = SystemClock.elapsedRealtime();
                        boolean shouldCancel = (sessionIntercepted.get() && (now - lastInterceptMs) < INTERCEPT_GUARD_MS)
                                || (lastMatchedRule != null && (now - lastMatchedMs) <= ASR_MATCH_FRESH_MS);
                        boolean hasCancelTrue = json.contains("\"cancel\":true");
                        // 在 TCP 报文层再做一次兜底改写，防止漏过构造器拦截
                        if (shouldCancel && !hasCancelTrue) {
                            Object[] args = argList.toArray();
                            args[2] = json.replace("\"payload\":{", "\"payload\":{\"cancel\":true,\"reason\":\"interruptByUI_8\",");
                            logMsg(TAG + "TCP VoiceComplete patched to cancel=true");
                            return chain.proceed(args);
                        }
                    }
                }
                return chain.proceed();
            });
            logMsg(TAG + "Hooked ProtoMessage");
        } catch (Throwable t) {
            logMsg(TAG + "ProtoMessage hook skipped: " + t);
        }

        // 4. StreamAsrRecorder: receive streaming ASR directly on engine thread
        try {
            Class<?> asrRecorderCls = Class.forName(
                    "com.heytap.speech.engine.constant.StreamAsrRecorder", false, cl);
            final Method getBeanMethod = asrRecorderCls.getMethod("getStreamASRBean");
            hookAllMethods(asrRecorderCls, "updateStreamASRBean", chain -> {
                Object result = chain.proceed();
                try {
                    Object bean = getBeanMethod.invoke(chain.getThisObject());
                    if (bean != null) {
                        Object txt = bean.getClass().getMethod("getText").invoke(bean);
                        if (txt instanceof String && !((String) txt).isEmpty()) {
                            onRecognizedText(breenoAppContext, STREAM_ASR_SOURCE, (String) txt, true);
                        }
                    }
                } catch (Throwable ignored) {}
                return result;
            });
            logMsg(TAG + "Hooked StreamAsrRecorder.updateStreamASRBean");
        } catch (Throwable t) {
            logMsg(TAG + "StreamAsrRecorder hook skipped: " + t);
        }

        // 5. TcpConnectClient: fallback TCP sever when outside floating window
        try {
            Class<?> tcpCls = Class.forName(
                    "com.heytap.speech.engine.connect.core.client.TcpConnectClient", false, cl);
            XposedInterface.Hooker captureTcp = chain -> {
                Object result = chain.proceed();
                Object thisObj = chain.getThisObject();
                if (thisObj != null) {
                    activeTcpClientRef = new WeakReference<>(thisObj);
                }
                return result;
            };
            hookAllConstructors(tcpCls, captureTcp);
            hookAllMethods(tcpCls, "connect", captureTcp);
            logMsg(TAG + "Hooked TcpConnectClient");
        } catch (Throwable t) {
            logMsg(TAG + "TcpConnectClient hook skipped: " + t);
        }

        // 6. HeytapSpeechEngine.onDirectiveFilter$speechEngine_release: drop stray server directives
        try {
            Class<?> engineCls = Class.forName("com.heytap.speech.engine.HeytapSpeechEngine", false, cl);
            hookAllMethods(engineCls, "onDirectiveFilter$speechEngine_release", chain -> {
                long now = SystemClock.elapsedRealtime();
                if (sessionIntercepted.get() && (now - lastInterceptMs) < INTERCEPT_GUARD_MS) {
                    ConfigStore.Config cfg = currentConfig;
                    if (cfg != null && cfg.debugLog) {
                        logMsg(TAG + "Dropped stray server directive via onDirectiveFilter");
                    }
                    return Boolean.TRUE;
                }
                return chain.proceed();
            });
            logMsg(TAG + "Hooked HeytapSpeechEngine.onDirectiveFilter");
        } catch (Throwable t) {
            logMsg(TAG + "HeytapSpeechEngine directive filter hook skipped: " + t);
        }
    }

    /**
     * Hook 小布浮窗根视图或 {@code main_view_controller} 的点击监听，记录用于原生取消聆听的空白区域视图。
     */
    private void hookBlankCancelView() {
        try {
            hookAllMethods(View.class, "setOnClickListener", chain -> {
                Object result = chain.proceed();
                Object thisObj = chain.getThisObject();
                List<Object> args = chain.getArgs();
                if (!(thisObj instanceof View) || args.isEmpty() || args.get(0) == null) {
                    return result;
                }
                View v = (View) thisObj;
                // 优先通过浮窗根视图类名识别，再兜底检查资源 ID 名称
                String clsName = v.getClass().getSimpleName();
                boolean isFloatRoot = clsName.contains("FloatWindowRootView");
                if (!isFloatRoot && v.getId() != View.NO_ID) {
                    try {
                        String entry = v.getResources().getResourceEntryName(v.getId());
                        if ("main_view_controller".equals(entry)) {
                            isFloatRoot = true;
                        }
                    } catch (Throwable ignored) {}
                }
                if (isFloatRoot) {
                    blankCancelViewRef = new WeakReference<>(v);
                    ConfigStore.Config cfg = currentConfig;
                    if (cfg != null && cfg.debugLog) {
                        logMsg(TAG + "Captured blank-cancel view: " + clsName);
                    }
                }
                return result;
            });
            logMsg(TAG + "Hooked View.setOnClickListener for blank-cancel view");
        } catch (Throwable t) {
            logMsg(TAG + "Failed to hook View.setOnClickListener: " + t);
        }
    }

    /**
     * 跟踪小布助手当前活跃的 {@link Activity} 引用，供兜底关闭流程使用。
     */
    private void hookActivityLifecycle() {
        try {
            hookAllMethods(Activity.class, "onResume", chain -> {
                Object result = chain.proceed();
                Object thisObj = chain.getThisObject();
                if (thisObj instanceof Activity) {
                    activeActivityRef = new WeakReference<>((Activity) thisObj);
                    lastLoggedText = "";
                }
                return result;
            });
            hookAllMethods(Activity.class, "onPause", chain -> {
                Object thisObj = chain.getThisObject();
                if (thisObj instanceof Activity) {
                    Activity cur = activeActivityRef.get();
                    if (cur == thisObj) {
                        activeActivityRef = new WeakReference<>(null);
                    }
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            logMsg(TAG + "Failed to hook Activity lifecycle: " + t);
        }
    }

    /**
     * Hook {@link TextView#setText} 作为流式 ASR 的补充识别来源，并检测「聆听中 / 正在听」提示以重置会话。
     */
    private void hookTextView() {
        try {
            hookAllMethods(TextView.class, "setText", chain -> {
                Object result = chain.proceed();
                ConfigStore.Config cfg = currentConfig;
                if (cfg == null || !cfg.enabled) return result;
                Object thisObj = chain.getThisObject();
                List<Object> args = chain.getArgs();
                if (!(thisObj instanceof TextView) || args.isEmpty() || !(args.get(0) instanceof CharSequence)) {
                    return result;
                }

                TextView tv = (TextView) thisObj;
                String raw = args.get(0).toString();
                String norm = ConfigStore.normalizeCommand(raw);
                if (norm.isEmpty()) return result;

                if (norm.contains("聆听中") || norm.contains("正在听")) {
                    // 检测到新一轮聆听提示，清理上一轮状态并刷新监听时间窗
                    resetSessionState();
                    lastListeningMs = SystemClock.elapsedRealtime();
                    if (cfg.autoMatchAllPinned && pinnedShortcutMap.isEmpty()) {
                        requestPinnedSnapshot(tv.getContext().getApplicationContext());
                    }
                    return result;
                }

                long now = SystemClock.elapsedRealtime();
                // 仅在聆听时间窗内参与匹配，避免误拦截普通界面文案
                if (lastListeningMs == 0L || (now - lastListeningMs) > LISTENING_WINDOW_MS) {
                    return result;
                }
                // 400ms 内相同命中文本跳过，防止 UI 反复刷新重入
                if (norm.equals(lastMatchedNorm) && (now - lastMatchedMs) < 400L) {
                    return result;
                }

                onRecognizedText(tv.getContext(), System.identityHashCode(tv), raw, false);
                return result;
            });
            logMsg(TAG + "Hooked TextView.setText in " + ConfigStore.BREENO_PKG);
        } catch (Throwable t) {
            logMsg(TAG + "Failed to hook TextView.setText: " + t);
        }
    }

    /**
     * 懒加载获取主线程 {@link Handler}。
     */
    private static Handler getMainHandler() {
        if (mainHandler == null) {
            mainHandler = new Handler(Looper.getMainLooper());
        }
        return mainHandler;
    }

    /**
     * 反射调用当前捕获的 {@code TcpConnectClient#close()}，在兜底退出时断开语音云端连接。
     */
    private static void severTcpConnection(String reason) {
        Object tcp = activeTcpClientRef.get();
        if (tcp != null) {
            try {
                Method closeMethod = tcp.getClass().getMethod("close");
                closeMethod.invoke(tcp);
                logMsg(TAG + "Severed TcpConnectClient.close() (" + reason + ")");
            } catch (Throwable t) {
                logMsg(TAG + "TcpConnectClient.close() failed: " + t);
            }
        }
    }

    /**
     * 执行命中后的拦截动作：带冷却与幂等保护，立即派发快捷方式及 TTS 播报广播，并优先模拟点击空白区原生取消聆听。
     */
    private static void executeIntercept(final Context ctx, final String cmd, final ConfigStore.Rule rule) {
        long ts = SystemClock.elapsedRealtime();
        // CAS 保证单轮对话只执行一次拦截
        if (!sessionIntercepted.compareAndSet(false, true)) {
            return;
        }
        // 全局冷却保护，避免短时间内重复触发快捷方式
        if (ts - lastCmdExecMs < CMD_EXEC_COOLDOWN_MS) {
            return;
        }
        lastCmdExecMs = ts;
        lastInterceptMs = ts;

        final View blankView = blankCancelViewRef.get();
        final boolean hasBlankCancel = blankView != null && blankView.isAttachedToWindow();
        final Context appCtx = ctx != null ? ctx.getApplicationContext() : breenoAppContext;

        // 1. Dispatch shortcut + Launcher-hosted TTS immediately
        try {
            logMsg(TAG + "Dispatching shortcut: [" + cmd + "] -> " + rule.pkg + "/" + rule.id);
            ConfigStore.Config cfg = currentConfig;
            String spoken = ConfigStore.resolveSpeakText(cfg, rule);

            Intent bc = new Intent(ConfigStore.ACTION_RUN_SHORTCUT);
            bc.setPackage(ConfigStore.LAUNCHER_PKG);
            bc.putExtra(ConfigStore.EXTRA_PKG, rule.pkg);
            bc.putExtra(ConfigStore.EXTRA_ID, rule.id);
            if (!spoken.isEmpty()) {
                bc.putExtra(ConfigStore.EXTRA_SPEAK_TEXT, spoken);
                bc.putExtra(ConfigStore.EXTRA_TTS_ENGINE, cfg != null ? cfg.ttsEngine : ConfigStore.ENGINE_OPLUS);
            }
            if (appCtx != null) {
                appCtx.sendBroadcast(bc);
            }
        } catch (Throwable t) {
            logMsg(TAG + "Failed to dispatch shortcut broadcast: " + t);
        }

        // 2. Native blank-area performClick() cancel (sends official CancelRecord, no process kill)
        if (hasBlankCancel) {
            getMainHandler().post(new Runnable() {
                @Override
                public void run() {
                    try {
                        boolean clicked = blankView.performClick();
                        logMsg(TAG + "Triggered native blank-area performClick() res=" + clicked);
                    } catch (Throwable t) {
                        logMsg(TAG + "blankView.performClick() failed, falling back: " + t);
                        fallbackForceClose(appCtx);
                    }
                }
            });
        } else {
            logMsg(TAG + "No attached blank-cancel view, using fallback close");
            fallbackForceClose(appCtx);
        }
    }

    /**
     * 无可用空白取消视图时的兜底退出：断开 TCP、恢复媒体静音状态、关闭当前 Activity 并延迟结束进程。
     */
    private static void fallbackForceClose(final Context appCtx) {
        severTcpConnection("fallback");
        if (appCtx != null) {
            try {
                // 尝试解除媒体流静音，防止强杀进程导致音量状态残留异常
                AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
                }
            } catch (Throwable ignored) {}
        }
        getMainHandler().post(new Runnable() {
            @Override
            public void run() {
                try {
                    Activity act = activeActivityRef.get();
                    if (act != null && !act.isFinishing()) {
                        act.finish();
                    }
                } catch (Throwable ignored) {}
                // 延迟一小段时间再杀进程，给 finish() 与广播留出收尾窗口
                getMainHandler().postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        Process.killProcess(Process.myPid());
                    }
                }, KILL_SELF_DELAY_MS);
            }
        });
    }
}
