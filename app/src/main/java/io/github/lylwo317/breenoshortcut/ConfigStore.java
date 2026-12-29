package io.github.lylwo317.breenoshortcut;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 配置数据模型、常量定义及本地/跨进程读写工具类。
 */
public final class ConfigStore {
    public static final String SELF_PKG = "io.github.lylwo317.breenoshortcut";
    public static final String BREENO_PKG = "com.heytap.speechassist";
    public static final String LAUNCHER_PKG = "com.android.launcher";
    public static final String MIHOME_PKG = "com.xiaomi.smarthome";

    public static final Uri CONFIG_URI = Uri.parse("content://io.github.lylwo317.breenoshortcut.config/json");

    public static final String ACTION_RUN_SHORTCUT = "io.github.lylwo317.breenoshortcut.RUN_SHORTCUT";
    public static final String ACTION_SPEAK_PREVIEW = "io.github.lylwo317.breenoshortcut.SPEAK_PREVIEW";
    public static final String ACTION_QUERY_SHORTCUTS = "io.github.lylwo317.breenoshortcut.QUERY_SHORTCUTS";
    public static final String ACTION_SHORTCUTS_RESULT = "io.github.lylwo317.breenoshortcut.SHORTCUTS_RESULT";
    public static final String ACTION_CONFIG_UPDATED = "io.github.lylwo317.breenoshortcut.CONFIG_UPDATED";
    public static final String ACTION_PING = "io.github.lylwo317.breenoshortcut.PING";
    public static final String ACTION_PONG = "io.github.lylwo317.breenoshortcut.PONG";

    public static final String EXTRA_PKG = "pkg";
    public static final String EXTRA_ID = "id";
    public static final String EXTRA_SPEAK_TEXT = "speak_text";
    public static final String EXTRA_TTS_ENGINE = "tts_engine";
    public static final String EXTRA_REPLY_PKG = "reply_pkg";
    public static final String EXTRA_SHORTCUTS_JSON = "shortcuts_json";
    public static final String EXTRA_CONFIG_JSON = "config_json";
    public static final String EXTRA_PING_SOURCE = "ping_source";

    public static final String SOURCE_LAUNCHER = "launcher";
    public static final String SOURCE_BREENO = "breeno";

    public static final String ENGINE_OPLUS = "com.oplus.ttsaccessibilityengine";
    public static final String ENGINE_GOOGLE = "com.google.android.tts";

    private static final String PREF_NAME = "breeno_shortcut_prefs";
    private static final String KEY_CONFIG_JSON = "config_json";

    private static final String[] WAKE_PREFIXES = new String[]{"小布小布", "你好小布", "小布"};

    /**
     * 单条语音口令与桌面快捷方式的映射规则。
     */
    public static final class Rule {
        public String pkg;
        public String id;
        public String label;
        public List<String> phrases = new ArrayList<>();
        /** "" = follow global speakText; "-" = mute; any other string = custom speak text (supports {label}). */
        public String customSpeak = "";
        public boolean enabled = true;

        /**
         * 构造空规则实例，供 JSON 反序列化使用。
         */
        public Rule() {}

        /**
         * 使用默认播报配置构造规则（跟随全局播报内容）。
         */
        public Rule(String pkg, String id, String label, String[] phrases, boolean enabled) {
            this(pkg, id, label, phrases, "", enabled);
        }

        /**
         * 构造规则并清理口令数组中的空白项。
         */
        public Rule(String pkg, String id, String label, String[] phrases, String customSpeak, boolean enabled) {
            this.pkg = pkg;
            this.id = id;
            this.label = label;
            this.customSpeak = customSpeak == null ? "" : customSpeak.trim();
            this.enabled = enabled;
            if (phrases != null) {
                for (String p : phrases) {
                    String t = p == null ? "" : p.trim();
                    if (!t.isEmpty()) this.phrases.add(t);
                }
            }
        }

        /**
         * 将当前规则序列化为 {@link JSONObject}。
         */
        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("pkg", pkg == null ? "" : pkg);
                obj.put("id", id == null ? "" : id);
                obj.put("label", label == null ? "" : label);
                obj.put("customSpeak", customSpeak == null ? "" : customSpeak);
                obj.put("enabled", enabled);
                JSONArray arr = new JSONArray();
                for (String p : phrases) arr.put(p);
                obj.put("phrases", arr);
            } catch (Throwable ignored) {}
            return obj;
        }

        /**
         * 从 {@link JSONObject} 反序列化规则实例。
         */
        public static Rule fromJson(JSONObject obj) {
            Rule r = new Rule();
            r.pkg = obj.optString("pkg", "");
            r.id = obj.optString("id", "");
            r.label = obj.optString("label", r.id);
            r.customSpeak = obj.optString("customSpeak", "").trim();
            r.enabled = obj.optBoolean("enabled", true);
            JSONArray arr = obj.optJSONArray("phrases");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String p = arr.optString(i, "").trim();
                    if (!p.isEmpty()) r.phrases.add(p);
                }
            }
            return r;
        }

        /**
         * 将口令列表拼接为用于界面展示的逗号分隔字符串。
         */
        public String phrasesDisplay() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < phrases.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(phrases.get(i));
            }
            return sb.toString();
        }
    }

    /**
     * 模块全局配置，包含总开关、TTS 设置及所有规则列表。
     */
    public static final class Config {
        public boolean enabled = true;
        public boolean autoMatchAllPinned = false;
        public boolean debugLog = false;
        public boolean initializedFromDesktop = false;
        public boolean speakOnComplete = true;
        public String speakText = "好的，完成";
        public String ttsEngine = ENGINE_OPLUS;
        public List<Rule> rules = new ArrayList<>();

        /**
         * 将当前配置序列化为 {@link JSONObject}。
         */
        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("enabled", enabled);
                obj.put("autoMatchAllPinned", autoMatchAllPinned);
                obj.put("debugLog", debugLog);
                obj.put("initializedFromDesktop", initializedFromDesktop);
                obj.put("speakOnComplete", speakOnComplete);
                obj.put("speakText", speakText == null ? "好的，完成" : speakText);
                obj.put("ttsEngine", ttsEngine == null ? ENGINE_OPLUS : ttsEngine);
                JSONArray arr = new JSONArray();
                for (Rule r : rules) arr.put(r.toJson());
                obj.put("rules", arr);
            } catch (Throwable ignored) {}
            return obj;
        }

        /**
         * 将当前配置序列化为带缩进的 JSON 字符串，用于导出展示。
         */
        public String toPrettyJson() {
            try {
                return toJson().toString(2);
            } catch (Throwable t) {
                return toJson().toString();
            }
        }

        /**
         * 构建归一化口令到启用规则的快速查找表。
         */
        public Map<String, Rule> buildPhraseMap() {
            Map<String, Rule> map = new HashMap<>();
            for (Rule r : rules) {
                if (!r.enabled || r.pkg == null || r.pkg.isEmpty() || r.id == null || r.id.isEmpty()) continue;
                for (String p : r.phrases) {
                    String norm = normalizeCommand(p);
                    if (!norm.isEmpty()) {
                        map.put(norm, r);
                    }
                }
            }
            return map;
        }

        /**
         * 从 JSON 字符串解析配置；为空或解析失败时返回默认配置。
         */
        public static Config fromJsonString(String raw) {
            if (raw == null || raw.trim().isEmpty()) {
                return createDefault();
            }
            try {
                JSONObject obj = new JSONObject(raw);
                Config c = new Config();
                c.enabled = obj.optBoolean("enabled", true);
                c.autoMatchAllPinned = obj.optBoolean("autoMatchAllPinned", false);
                c.debugLog = obj.optBoolean("debugLog", false);
                c.initializedFromDesktop = obj.optBoolean("initializedFromDesktop", false);
                c.speakOnComplete = obj.optBoolean("speakOnComplete", true);
                c.speakText = obj.optString("speakText", "好的，完成");
                c.ttsEngine = obj.optString("ttsEngine", ENGINE_OPLUS);
                JSONArray arr = obj.optJSONArray("rules");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject ro = arr.optJSONObject(i);
                        if (ro != null) c.rules.add(Rule.fromJson(ro));
                    }
                }
                return c;
            } catch (Throwable t) {
                return createDefault();
            }
        }
    }

    /**
     * 创建一份默认配置实例。
     */
    public static Config createDefault() {
        Config c = new Config();
        c.enabled = true;
        c.autoMatchAllPinned = false;
        c.debugLog = false;
        c.initializedFromDesktop = false;
        c.speakOnComplete = true;
        c.speakText = "好的，完成";
        c.ttsEngine = ENGINE_OPLUS;
        return c;
    }

    /**
     * 解析规则执行后实际需要播报的文本。
     * 优先使用规则的自定义播报（{@code "-"} 表示静音）；否则跟随全局配置，并替换 {@code {label}} 占位符。
     */
    public static String resolveSpeakText(Config cfg, Rule rule) {
        // 规则级播报设置优先："-" 表示显式静音
        if (rule != null && rule.customSpeak != null && !rule.customSpeak.isEmpty()) {
            if ("-".equals(rule.customSpeak)) {
                return "";
            }
            String lbl = (rule.label != null && !rule.label.isEmpty()) ? rule.label : rule.id;
            return rule.customSpeak.replace("{label}", lbl == null ? "" : lbl);
        }
        // 未设置规则级播报时回退到全局播报开关与模板
        if (cfg == null || !cfg.speakOnComplete || cfg.speakText == null || cfg.speakText.trim().isEmpty()) {
            return "";
        }
        String lbl = (rule != null && rule.label != null && !rule.label.isEmpty())
                ? rule.label : (rule != null && rule.id != null ? rule.id : "");
        return cfg.speakText.trim().replace("{label}", lbl);
    }

    /**
     * 对语音识别文本进行归一化：去除空白与标点、剥离常见唤醒词前缀并转为小写。
     */
    public static String normalizeCommand(String raw) {
        if (raw == null) return "";
        // 去除空白及中英文标点
        String s = raw.replaceAll("[\\s\\p{Punct}。？！，、：；“”‘’]+", "");
        // 仅剥离首个匹配的唤醒词前缀，且保留至少 1 个有效字符
        for (String wp : WAKE_PREFIXES) {
            if (s.startsWith(wp) && s.length() > wp.length()) {
                s = s.substring(wp.length());
                break;
            }
        }
        return s.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 从本应用 SharedPreferences 读取原始配置 JSON；若不存在则写入默认配置并返回。
     */
    public static String loadRawLocal(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY_CONFIG_JSON, null);
        // 首次安装或存储被清空时自动写入默认配置
        if (raw == null || raw.trim().isEmpty()) {
            Config def = createDefault();
            raw = def.toJson().toString();
            sp.edit().putString(KEY_CONFIG_JSON, raw).apply();
        }
        return raw;
    }

    /**
     * 从本应用 SharedPreferences 加载并解析配置对象。
     */
    public static Config loadLocal(Context ctx) {
        return Config.fromJsonString(loadRawLocal(ctx));
    }

    /**
     * 将配置持久化到本地 SharedPreferences，并发送广播实时同步到小布助手进程。
     */
    public static void saveLocalAndBroadcast(Context ctx, Config cfg) {
        String raw = cfg.toJson().toString();
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CONFIG_JSON, raw)
                .apply();
        // 持久化后立即向小布助手定向发送热更新广播
        Intent bc = new Intent(ACTION_CONFIG_UPDATED);
        bc.setPackage(BREENO_PKG);
        bc.putExtra(EXTRA_CONFIG_JSON, raw);
        ctx.sendBroadcast(bc);
    }

    /**
     * 供小布助手等外部进程通过 {@link ConfigProvider} 读取配置；失败时回退为默认配置。
     */
    public static Config loadFromProvider(Context ctx) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(CONFIG_URI, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                String raw = c.getString(0);
                if (raw != null && !raw.trim().isEmpty()) {
                    return Config.fromJsonString(raw);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            // 确保跨进程游标及时关闭，避免 Binder/Cursor 泄漏
            if (c != null) {
                try { c.close(); } catch (Throwable ignored) {}
            }
        }
        return createDefault();
    }
}
