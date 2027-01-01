package local.q13w.control;

import android.content.Context;
import android.media.AudioManager;
import android.provider.Settings;
import android.util.Log;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

// minimal streamable http mcp json-rpc 2.0 server
final class McpServer {
    private static final String TAG = "Q13WControlMCP";

    private final Context ctx;
    private final ControlPrefs prefs;
    private final TvAudioHal hal;
    private final int port;
    private volatile boolean running;
    private ServerSocket serverSocket;
    private ExecutorService pool;
    private final String sessionId = UUID.randomUUID().toString();

    McpServer(Context ctx, ControlPrefs prefs, TvAudioHal hal) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = prefs;
        this.hal = hal;
        this.port = prefs.getPort();
    }

    synchronized void start() {
        if (running) return;
        running = true;
        pool = Executors.newFixedThreadPool(8);
        Thread t = new Thread(this::acceptLoop, "q13w-mcp-accept");
        t.setDaemon(true);
        t.start();
    }

    synchronized void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {}
        if (pool != null) pool.shutdownNow();
    }

    boolean isRunning() {
        return running;
    }

    int getPort() {
        return port;
    }

    private void acceptLoop() {
        try {
            serverSocket = new ServerSocket();
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new InetSocketAddress("0.0.0.0", port));
            Log.i(TAG, "MCP listening on :" + port);
            while (running) {
                Socket sock = serverSocket.accept();
                pool.execute(() -> handleClient(sock));
            }
        } catch (Throwable t) {
            if (running) Log.e(TAG, "acceptLoop error", t);
            running = false;
        }
    }

    private void handleClient(Socket sock) {
        try {
            sock.setSoTimeout(15000);
            InputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();

            String reqLine = readLine(in);
            if (reqLine == null || reqLine.isEmpty()) return;
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) {
                sendText(out, 400, "Bad Request", "text/plain", "bad request", null);
                return;
            }
            String method = parts[0];
            String path = parts[1];
            int qm = path.indexOf('?');
            if (qm >= 0) path = path.substring(0, qm);

            Map<String, String> headers = new HashMap<>();
            String line;
            int headerCount = 0;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                if (++headerCount > 64) {
                    sendText(out, 431, "Request Header Fields Too Large", "text/plain", "too many headers", null);
                    return;
                }
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(line.substring(0, colon).trim().toLowerCase(Locale.US),
                        line.substring(colon + 1).trim());
                }
            }

            if ("GET".equals(method) && "/health".equals(path)) {
                sendJson(out, 200, "OK",
                    "{\"ok\":true,\"service\":\"q13w-control\",\"version\":\"" + ControlService.VERSION + "\"}", null);
                return;
            }

            if (!"/mcp".equals(path)) {
                sendText(out, 404, "Not Found", "text/plain", "not found", null);
                return;
            }

            if (!isAuthorized(headers.get("authorization"))) {
                sendJson(out, 401, "Unauthorized",
                    "{\"error\":\"unauthorized\"}", null);
                return;
            }

            if ("DELETE".equals(method)) {
                sendText(out, 200, "OK", "text/plain", "", null);
                return;
            }
            if ("GET".equals(method)) {
                sendText(out, 405, "Method Not Allowed", "text/plain", "use POST", null);
                return;
            }
            if (!"POST".equals(method)) {
                sendText(out, 405, "Method Not Allowed", "text/plain", "unsupported method", null);
                return;
            }

            byte[] bodyBytes;
            String te = headers.get("transfer-encoding");
            if (te != null && te.toLowerCase(Locale.US).contains("chunked")) {
                bodyBytes = readChunkedBody(in, 262144);
                if (bodyBytes == null) {
                    sendJson(out, 400, "Bad Request", "{\"error\":\"invalid chunked body\"}", null);
                    return;
                }
            } else {
                int contentLen = 0;
                String cl = headers.get("content-length");
                if (cl != null) {
                    try {
                        contentLen = Integer.parseInt(cl);
                    } catch (NumberFormatException nfe) {
                        sendJson(out, 400, "Bad Request", "{\"error\":\"invalid content-length\"}", null);
                        return;
                    }
                }
                if (contentLen < 0 || contentLen > 262144) {
                    sendJson(out, 400, "Bad Request", "{\"error\":\"invalid content-length\"}", null);
                    return;
                }
                bodyBytes = new byte[contentLen];
                int off = 0;
                while (off < contentLen) {
                    int n = in.read(bodyBytes, off, contentLen - off);
                    if (n < 0) break;
                    off += n;
                }
                if (off < contentLen) {
                    sendJson(out, 400, "Bad Request", "{\"error\":\"truncated body\"}", null);
                    return;
                }
            }
            String body = new String(bodyBytes, StandardCharsets.UTF_8);
            JSONObject req = new JSONObject(body);
            boolean hasId = req.has("id") && !req.isNull("id");
            String rpcMethod = req.optString("method", "");
            if (!hasId || rpcMethod.startsWith("notifications/")) {
                sendText(out, 202, "Accepted", "text/plain", "", sessionId);
                return;
            }
            Object id = req.get("id");
            JSONObject params = req.optJSONObject("params");
            if (params == null) params = new JSONObject();

            JSONObject resp = dispatchRpc(id, rpcMethod, params);
            sendJson(out, 200, "OK", resp.toString(), sessionId);
        } catch (JSONException je) {
            try {
                sendJson(sock.getOutputStream(), 400, "Bad Request",
                    rpcError(JSONObject.NULL, -32700, "parse error").toString(), null);
            } catch (Exception ignored) {}
        } catch (Throwable t) {
            Log.w(TAG, "client error: " + t.getMessage());
        } finally {
            try { sock.close(); } catch (IOException ignored) {}
        }
    }

    private boolean isAuthorized(String authHeader) {
        if (authHeader == null || !authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) return false;
        String got = authHeader.substring(7).trim();
        String expected = prefs.getToken();
        if (expected.isEmpty()) return false;
        return MessageDigest.isEqual(
            got.getBytes(StandardCharsets.UTF_8),
            expected.getBytes(StandardCharsets.UTF_8));
    }

    private JSONObject dispatchRpc(Object id, String method, JSONObject params) throws JSONException {
        switch (method) {
            case "initialize": {
                String pv = params.optString("protocolVersion", "2025-03-26");
                JSONObject res = new JSONObject();
                res.put("protocolVersion", pv);
                JSONObject caps = new JSONObject();
                JSONObject toolsCap = new JSONObject();
                toolsCap.put("listChanged", false);
                caps.put("tools", toolsCap);
                res.put("capabilities", caps);
                JSONObject info = new JSONObject();
                info.put("name", "q13w-control");
                info.put("version", ControlService.VERSION);
                res.put("serverInfo", info);
                return rpcResult(id, res);
            }
            case "ping":
                return rpcResult(id, new JSONObject());
            case "tools/list": {
                JSONObject res = new JSONObject();
                res.put("tools", buildToolsList());
                return rpcResult(id, res);
            }
            case "tools/call": {
                String name = params.optString("name", "");
                JSONObject args = params.optJSONObject("arguments");
                if (args == null) args = new JSONObject();
                return rpcResult(id, callTool(name, args));
            }
            default:
                return rpcError(id, -32601, "method not found: " + method);
        }
    }

    private JSONArray buildToolsList() throws JSONException {
        JSONArray tools = new JSONArray();

        tools.put(toolDef("open_tv_channel",
            "Открыть один из 20 российских федеральных телеканалов на проекторе Q13W через Кинопоиск ТВ (либо эфир). Поддерживает названия, цифры 1-20 и словесные номера (первый канал, второй канал ... двадцатый канал).",
            new JSONObject().put("channel", new JSONObject()
                .put("type", "string")
                .put("description", "Название канала, номер 1-20 или словесный номер, например ТНТ, 2, второй канал, СТС, эфир")),
            new JSONArray().put("channel")));

        tools.put(toolDef("open_app",
            "Открыть приложение или системное меню на проекторе TouYinger Q13W.",
            new JSONObject().put("app", new JSONObject()
                .put("type", "string")
                .put("enum", new JSONArray()
                    .put("youtube").put("kinopoisk").put("tv").put("vlc").put("airscreen").put("miracast")
                    .put("hdmi").put("bluetooth").put("light").put("light_system")
                    .put("keystone").put("home").put("control"))
                .put("description", "Приложение или экран")),
            new JSONArray().put("app")));

        tools.put(toolDef("set_dual_audio",
            "Настроить вывод звука проектора: mode (both — оба, alice — только Алиса, projector — только проектор), задержка динамиков Q13W (0-250 мс), громкость проектора (0-100), громкость Алисы (0-100), auto_profile (вкл/выкл автовыбор профиля) и default_profile (имя профиля по умолчанию для Кинопоиска). Поддерживает также enabled=true/false.",
            new JSONObject()
                .put("mode", new JSONObject().put("type", "string")
                    .put("enum", new JSONArray().put("both").put("alice").put("projector"))
                    .put("description", "Режим вывода звука: both (проектор + Алиса), alice (только Алиса), projector (только проектор)."))
                .put("enabled", new JSONObject().put("type", "boolean")
                    .put("description", "Включить (true = both) или выключить (false = projector) двойной звук."))
                .put("delay_ms", new JSONObject().put("type", "integer").put("minimum", 0).put("maximum", 250)
                    .put("description", "Задержка динамиков проектора I2S0 в миллисекундах (0-250)."))
                .put("speaker_volume", new JSONObject().put("type", "integer").put("minimum", 0).put("maximum", 100)
                    .put("description", "Громкость встроенных динамиков проектора (0-100)."))
                .put("alice_volume", new JSONObject().put("type", "integer").put("minimum", 0).put("maximum", 100)
                    .put("description", "Громкость потока на Яндекс Станцию Мини 3 (0-100)."))
                .put("auto_profile", new JSONObject().put("type", "boolean")
                    .put("description", "Включить или выключить автовыбор профиля в Кинопоиске."))
                .put("default_profile", new JSONObject().put("type", "string")
                    .put("description", "Имя профиля по умолчанию в Кинопоиске."))
                .put("auto_return_after_cast", new JSONObject().put("type", "boolean")
                    .put("description", "Автоматически возвращаться к предыдущему приложению после окончания трансляции AirScreen или Miracast.")),
            new JSONArray()));

        tools.put(toolDef("set_volume",
            "Управление общей громкостью медиапотока на проекторе Q13W.",
            new JSONObject()
                .put("action", new JSONObject().put("type", "string")
                    .put("enum", new JSONArray().put("up").put("down").put("mute").put("unmute").put("set"))
                    .put("description", "Действие с громкостью: up, down, mute, unmute или set."))
                .put("level", new JSONObject().put("type", "integer").put("minimum", 0).put("maximum", 100)
                    .put("description", "Целевой уровень громкости (0-100), используется при action=set."))
                .put("delta", new JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 100)
                    .put("description", "Шаг изменения громкости для up/down (1-100, по умолчанию 5).")),
            new JSONArray().put("action")));

        tools.put(toolDef("set_light",
            "Настроить яркость LED-лампы, яркость картинки (PQ), контраст, динамическую подсветку и HDR на проекторе Q13W. В тихом режиме (quiet) шум вентиляторов зафиксирован заводом, а яркость LED безопасно регулируется в пределах 1-30% (выше 30% автоматически ограничивается для термозащиты).",
            new JSONObject()
                .put("brightness", new JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 100)
                    .put("description", "Целевая яркость LED-лампы в % (1-30 в тихом режиме quiet, 1-100 в обычных режимах)."))
                .put("action", new JSONObject().put("type", "string")
                    .put("enum", new JSONArray().put("up").put("down").put("min").put("max").put("reset"))
                    .put("description", "Быстрое действие с яркостью LED: up, down, min (1%), max (30% в quiet / 100% в обычном), reset (сброс NLA, PQ=50, контраст=50)."))
                .put("delta", new JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 50)
                    .put("description", "Шаг изменения яркости LED для up/down (1-50, по умолчанию 5)."))
                .put("pq_brightness", new JSONObject().put("type", "integer").put("minimum", 0).put("maximum", 100)
                    .put("description", "Яркость картинки PQ (0-100, сток 50)."))
                .put("contrast", new JSONObject().put("type", "integer").put("minimum", 0).put("maximum", 100)
                    .put("description", "Контраст картинки PQ (0-100, сток 50)."))
                .put("dynamic_bl", new JSONObject().put("type", "boolean")
                    .put("description", "Динамическая подсветка (недоступна в тихом режиме quiet)."))
                .put("hdr", new JSONObject().put("type", "boolean")
                    .put("description", "Включить или выключить HDR."))
                .put("screen_dim", new JSONObject().put("type", "integer").put("minimum", 0).put("maximum", 80)
                    .put("description", "Программное затемнение экрана поверх LED-яркости в % (0-80, 0 = выкл).")),
            new JSONArray()));

        tools.put(toolDef("get_status",
            "Получить текущее состояние проектора Q13W: режим вывода, захват звука, поток на Алису, задержку I2S0, громкости, свет/шум/температуру и каналы.",
            new JSONObject(),
            new JSONArray()));

        return tools;
    }

    private JSONObject toolDef(String name, String desc, JSONObject props, JSONArray required) throws JSONException {
        JSONObject schema = new JSONObject();
        schema.put("type", "object");
        schema.put("properties", props);
        if (required.length() > 0) schema.put("required", required);
        return new JSONObject()
            .put("name", name)
            .put("description", desc)
            .put("inputSchema", schema);
    }

    private JSONObject callTool(String name, JSONObject args) throws JSONException {
        String text;
        boolean isErr = false;
        switch (name) {
            case "open_tv_channel": {
                String chName = args.optString("channel", "").trim();
                String norm = Channels.normalize(chName);
                if (norm.isEmpty() || "эфир".equals(norm) || "тв".equals(norm) || "ефир".equals(norm)) {
                    boolean ok = AppLauncher.openTvChannel(ctx, null);
                    text = ok ? "Открыл ТВ-эфир в Кинопоиске." : "Не удалось открыть Кинопоиск.";
                    isErr = !ok;
                    prefs.setLastCommand("tv эфир");
                } else {
                    Channels.Channel ch = Channels.resolve(chName);
                    if (ch == null) {
                        text = "Канал «" + chName + "» не найден. Доступны: " + Channels.listNames();
                        isErr = true;
                        prefs.setLastCommand("канал? " + chName);
                    } else {
                        boolean ok = AppLauncher.openTvChannel(ctx, ch);
                        text = ok ? "Включил канал " + ch.name + " в Кинопоиске." : "Не удалось запустить канал " + ch.name;
                        isErr = !ok;
                        prefs.setLastCommand("tv " + ch.name);
                    }
                }
                break;
            }
            case "open_app": {
                String app = args.optString("app", "");
                String r = AppLauncher.openApp(ctx, app);
                if (r == null) {
                    text = "Неизвестное приложение: " + app;
                    isErr = true;
                } else {
                    text = r;
                    isErr = r.startsWith("Не удалось") || r.contains("не найден");
                }
                prefs.setLastCommand("app " + app);
                break;
            }
            case "set_dual_audio": {
                String mode = prefs.getAudioMode();
                if (!args.isNull("mode")) {
                    String m = normalizeMode(args.optString("mode", ""));
                    if (m == null) {
                        String raw = args.optString("mode", "").trim();
                        text = "Неизвестный режим: " + raw + ". Доступны: both, alice, projector.";
                        isErr = true;
                        prefs.setLastCommand("mode? " + raw);
                        break;
                    }
                    mode = m;
                } else if (!args.isNull("enabled")) {
                    mode = args.optBoolean("enabled") ? ControlPrefs.MODE_BOTH : ControlPrefs.MODE_PROJECTOR;
                }
                int delay = !args.isNull("delay_ms")
                    ? ControlPrefs.clamp(args.optInt("delay_ms", prefs.getDelayMs()), 0, ControlPrefs.MAX_DELAY_MS)
                    : prefs.getDelayMs();
                int spkVol = !args.isNull("speaker_volume")
                    ? ControlPrefs.clamp(args.optInt("speaker_volume", prefs.getSpeakerVolume()), 0, 100)
                    : prefs.getSpeakerVolume();
                int aliceVol = !args.isNull("alice_volume")
                    ? ControlPrefs.clamp(args.optInt("alice_volume", prefs.getAliceVolume()), 0, 100)
                    : prefs.getAliceVolume();
                prefs.setAudioMode(mode);
                prefs.setDelayMs(delay);
                prefs.setSpeakerVolume(spkVol);
                prefs.setAliceVolume(aliceVol);
                if (!args.isNull("speaker_volume") || !args.isNull("alice_volume")) {
                    prefs.saveVolumeAnchor(spkVol, aliceVol);
                }
                if (!args.isNull("auto_profile")) {
                    prefs.setAutoProfileEnabled(args.optBoolean("auto_profile"));
                }
                if (!args.isNull("default_profile")) {
                    prefs.setDefaultProfile(args.optString("default_profile", ""));
                }
                if (!args.isNull("auto_return_after_cast")) {
                    prefs.setAutoReturnAfterCastEnabled(args.optBoolean("auto_return_after_cast"));
                }
                ControlService.applyCurrentMode(ctx);
                TvAudioHal.Status st = hal.readStatus(ctx);
                int effectiveDelay = ControlPrefs.MODE_BOTH.equals(mode) ? delay : 0;
                String modeRu = ControlPrefs.MODE_BOTH.equals(mode) ? "оба"
                    : (ControlPrefs.MODE_ALICE.equals(mode) ? "алиса" : "проектор");
                text = String.format(Locale.US,
                    "Режим: %s. Задержка I2S0: %d мс, проектор: %d/100, алиса: %d/100.",
                    modeRu, st.i2sDelayMs, spkVol, aliceVol);
                prefs.setLastCommand(mode + " " + effectiveDelay + "ms " + spkVol + "/" + aliceVol);
                break;
            }
            case "set_volume": {
                String action = args.optString("action", "").trim().toLowerCase(Locale.ROOT);
                int step = !args.isNull("delta")
                    ? ControlPrefs.clamp(args.optInt("delta", 5), 1, 100)
                    : (!args.isNull("level") ? ControlPrefs.clamp(args.optInt("level", 5), 1, 100) : 5);
                if (ControlPrefs.MODE_ALICE.equals(prefs.getAudioMode())) {
                    int cur = prefs.getAliceVolume();
                    AudioManager amAlice = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                    int nextAlice = cur;
                    switch (action) {
                        case "up":
                            nextAlice = ControlPrefs.clamp(cur + step, 0, 100);
                            prefs.setAliceVolume(nextAlice);
                            prefs.saveVolumeAnchor(prefs.getSpeakerVolume(), nextAlice);
                            text = "Громкость Алисы увеличена: " + nextAlice + "/100";
                            break;
                        case "down":
                            nextAlice = ControlPrefs.clamp(cur - step, 0, 100);
                            prefs.setAliceVolume(nextAlice);
                            prefs.saveVolumeAnchor(prefs.getSpeakerVolume(), nextAlice);
                            text = "Громкость Алисы уменьшена: " + nextAlice + "/100";
                            break;
                        case "mute":
                            if (cur > 0) prefs.setSavedAliceVolume(cur);
                            nextAlice = 0;
                            prefs.setAliceVolume(0);
                            text = "Звук на Алисе выключен.";
                            break;
                        case "unmute": {
                            nextAlice = cur > 0 ? cur : prefs.getSavedAliceVolume();
                            prefs.setAliceVolume(nextAlice);
                            text = "Звук на Алисе включён: " + nextAlice + "/100";
                            break;
                        }
                        case "set":
                            nextAlice = ControlPrefs.clamp(args.optInt("level", cur), 0, 100);
                            prefs.setAliceVolume(nextAlice);
                            prefs.saveVolumeAnchor(prefs.getSpeakerVolume(), nextAlice);
                            text = "Громкость Алисы установлена на " + nextAlice + "/100";
                            break;
                        default:
                            text = "Неизвестное действие громкости: " + action;
                            isErr = true;
                    }
                    if (!isErr && amAlice != null) {
                        int maxA = Math.max(1, amAlice.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                        ControlService.markInternalVolSync();
                        amAlice.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round((nextAlice / 100f) * maxA), 0);
                        hal.setSpeakerMuted(true);
                    }
                    prefs.setLastCommand("alice vol " + action);
                    break;
                }
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                if (am == null) {
                    text = "AudioManager недоступен.";
                    isErr = true;
                } else {
                    int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                    int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                    int rawStep = Math.round((step / 100f) * max);
                    if (step > 0 && rawStep == 0) rawStep = 1;
                    ControlService.markInternalVolSync();
                    switch (action) {
                        case "up": {
                            if (am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
                            }
                            int target = ControlPrefs.clamp(cur + rawStep, 0, max);
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                            text = "Громкость проектора увеличена: " + target + "/" + max;
                            break;
                        }
                        case "down": {
                            int target = ControlPrefs.clamp(cur - rawStep, 0, max);
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                            text = "Громкость проектора уменьшена: " + target + "/" + max;
                            break;
                        }
                        case "mute":
                            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0);
                            text = "Звук на проекторе выключен.";
                            break;
                        case "unmute":
                            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
                            text = "Звук на проекторе включён.";
                            break;
                        case "set": {
                            int pct = ControlPrefs.clamp(args.optInt("level", 50), 0, 100);
                            int target = Math.round((pct / 100f) * max);
                            if (target > 0 && am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
                            }
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                            text = "Громкость проектора установлена на " + target + "/" + max;
                            break;
                        }
                        default:
                            text = "Неизвестное действие громкости: " + action;
                            isErr = true;
                    }
                    if (!isErr) {
                        if (!"mute".equals(action) && !am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                            int pct = ControlPrefs.clamp(Math.round((am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f) / max), 0, 100);
                            prefs.setSpeakerVolume(pct);
                            if (ControlPrefs.MODE_BOTH.equals(prefs.getAudioMode())) {
                                int linked = prefs.computeLinkedAlice(pct);
                                prefs.setAliceVolume(linked);
                                if ("set".equals(action)) {
                                    prefs.saveVolumeAnchor(pct, linked);
                                }
                            }
                        }
                        if (ControlPrefs.MODE_BOTH.equals(prefs.getAudioMode())) {
                            hal.setSpeakerDelayMs(prefs.getDelayMs());
                        } else {
                            hal.setSpeakerDelayMs(0);
                        }
                    }
                }
                prefs.setLastCommand("vol " + action);
                break;
            }
            case "set_light": {
                ControlService.syncLightNow(ctx);
                TvAudioHal.LightStatus ls = hal.readLightStatus(ctx);
                boolean quiet = ls.quietMode;
                int maxPct = quiet ? TvAudioHal.QUIET_MAX_PCT : 100;
                int curPct = ls.ledPct >= 1 ? ls.ledPct : (quiet ? prefs.getQuietLedPct() : prefs.getNormalLedPct());
                int step = !args.isNull("delta")
                    ? ControlPrefs.clamp(args.optInt("delta", 5), 1, 50)
                    : 5;
                StringBuilder msg = new StringBuilder();
                boolean changedAny = false;
                boolean clampedQuiet = false;

                String action = args.optString("action", "").trim().toLowerCase(Locale.ROOT);
                if ("reset".equals(action)) {
                    if (quiet) {
                        hal.setQuietLedPct(TvAudioHal.QUIET_MAX_PCT);
                    } else {
                        hal.restoreStockBacklightNla();
                        hal.setDynamicBlEnabled(ctx, false);
                    }
                    prefs.resetLightPrefs();
                    ControlService.applyScreenDim(ctx, 0);
                    hal.setPqBrightness(50);
                    hal.setContrast(50);
                    msg.append("Сбросил свет в сток (затемнение выкл, PQ 50, контраст 50). ");
                    changedAny = true;
                } else if (!action.isEmpty() || !args.isNull("brightness")) {
                    int target = curPct;
                    if (!args.isNull("brightness")) {
                        int req = args.optInt("brightness", curPct);
                        if (quiet && req > TvAudioHal.QUIET_MAX_PCT) {
                            clampedQuiet = true;
                        }
                        target = ControlPrefs.clamp(req, 1, maxPct);
                    } else if ("min".equals(action)) {
                        target = 1;
                    } else if ("max".equals(action)) {
                        target = maxPct;
                    } else if ("up".equals(action)) {
                        if (quiet && curPct + step > TvAudioHal.QUIET_MAX_PCT) {
                            clampedQuiet = true;
                        }
                        target = ControlPrefs.clamp(curPct + step, 1, maxPct);
                    } else if ("down".equals(action)) {
                        target = ControlPrefs.clamp(curPct - step, 1, maxPct);
                    } else {
                        text = "Неизвестное действие set_light: " + action;
                        isErr = true;
                        prefs.setLastCommand("light? " + action);
                        break;
                    }
                    boolean ok;
                    if (quiet) {
                        ok = hal.setQuietLedPct(target);
                        if (ok) {
                            prefs.setQuietLedPct(target);
                            prefs.setNlaCustomActive(target < TvAudioHal.QUIET_MAX_PCT);
                        }
                    } else {
                        ok = hal.setNormalLedPct(ctx, target);
                        if (ok) {
                            prefs.setNormalLedPct(target);
                            prefs.setNlaCustomActive(false);
                        }
                    }
                    if (!ok) {
                        text = "Не удалось изменить яркость LED.";
                        isErr = true;
                        prefs.setLastCommand("light err");
                        break;
                    }
                    changedAny = true;
                    msg.append("Яркость LED: ").append(target).append("%");
                    if (clampedQuiet) {
                        msg.append(" (ограничено потолком 30% для термозащиты в тихом режиме)");
                    }
                    msg.append(". ");
                }

                if (!args.isNull("pq_brightness")) {
                    int v = ControlPrefs.clamp(args.optInt("pq_brightness", 50), 0, 100);
                    hal.setPqBrightness(v);
                    msg.append("PQ яркость: ").append(v).append(". ");
                    changedAny = true;
                }
                if (!args.isNull("contrast")) {
                    int v = ControlPrefs.clamp(args.optInt("contrast", 50), 0, 100);
                    hal.setContrast(v);
                    msg.append("Контраст: ").append(v).append(". ");
                    changedAny = true;
                }
                if (!args.isNull("dynamic_bl")) {
                    boolean want = args.optBoolean("dynamic_bl");
                    if (want && quiet) {
                        msg.append("Динамическая подсветка недоступна в тихом режиме. ");
                        if (!changedAny) isErr = true;
                    } else {
                        hal.setDynamicBlEnabled(ctx, want);
                        msg.append("Динамическая подсветка: ").append(want ? "вкл" : "выкл").append(". ");
                    }
                    changedAny = true;
                }
                if (!args.isNull("hdr")) {
                    boolean want = args.optBoolean("hdr");
                    hal.setHdrEnabled(want);
                    msg.append("HDR: ").append(want ? "вкл" : "выкл").append(". ");
                    changedAny = true;
                }
                if (!args.isNull("screen_dim")) {
                    int dim = ControlPrefs.clamp(args.optInt("screen_dim", 0), 0, 80);
                    prefs.setScreenDimPct(dim);
                    ControlService.applyScreenDim(ctx, dim);
                    msg.append("Затемнение экрана: ").append(dim == 0 ? "выкл" : (dim + "%")).append(". ");
                    changedAny = true;
                }

                if (!changedAny) {
                    text = "Не указаны параметры для set_light.";
                    isErr = true;
                    break;
                }
                TvAudioHal.LightStatus after = hal.readLightStatus(ctx);
                msg.append(String.format(Locale.US, "Режим: %s, PWM: %d/255, вентиляторы: %d/%d.",
                    after.noiseModeName, after.ledPwm, after.fan1Pwm, after.fan2Pwm));
                text = msg.toString().trim();
                prefs.setLastCommand("light " + (after.ledPct >= 0 ? after.ledPct + "%" : after.noiseModeName));
                break;
            }
            case "get_status": {
                TvAudioHal.Status st = hal.readStatus(ctx);
                TvAudioHal.LightStatus ls = hal.readLightStatus(ctx);
                AudioStreamer as = ControlService.getStreamer(ctx);
                JSONObject j = new JSONObject();
                j.put("audio_mode", prefs.getAudioMode());
                j.put("hal_available", st.halAvailable);
                j.put("capture_active", as.isCapturing());
                j.put("streaming_active", as.isStreaming());
                j.put("packets_sent", as.getPacketsSent());
                j.put("last_peak", as.getLastPeak());
                j.put("capture_error", as.getLastError());
                j.put("configured_delay_ms", prefs.getDelayMs());
                j.put("effective_delay_ms", ControlPrefs.MODE_BOTH.equals(prefs.getAudioMode()) ? prefs.getDelayMs() : 0);
                j.put("configured_speaker_volume", prefs.getSpeakerVolume());
                j.put("configured_alice_volume", prefs.getAliceVolume());
                j.put("actual_i2s0_delay_ms", st.i2sDelayMs);
                j.put("actual_i2s0_soft_mute", st.i2sMuted);
                j.put("actual_i2s0_preci_db", st.i2sPreciDb);
                j.put("bt_a2dp_connected", st.btConnected);
                j.put("mini3_target", prefs.getRxHost() + ":" + prefs.getRxPort());
                j.put("media_volume", st.musicVol);
                j.put("media_volume_max", st.musicMax);
                j.put("tv_channels_count", Channels.ALL.size());
                j.put("auto_profile_enabled", prefs.isAutoProfileEnabled());
                j.put("accessibility_active", ProfileAutoSelectService.isActive());
                j.put("default_profile", prefs.getDefaultProfile());
                j.put("auto_return_after_cast", prefs.isAutoReturnAfterCastEnabled());
                j.put("last_cast_return", prefs.getLastCastReturn());
                j.put("last_command", prefs.getLastCommand());
                JSONArray nlaArr = new JSONArray();
                for (int v : ls.nlaPoints) nlaArr.put(v);
                JSONObject light = new JSONObject();
                light.put("noise_mode", ls.noiseModeName);
                light.put("bright_model", ls.brightModel);
                light.put("quiet_mode", ls.quietMode);
                light.put("high_altitude", ls.highAltitude);
                light.put("led_pwm", ls.ledPwm);
                light.put("led_pct", ls.ledPct);
                light.put("nla_custom", ls.nlaCustom);
                light.put("nla_points", nlaArr);
                light.put("fan1_pwm", ls.fan1Pwm);
                light.put("fan2_pwm", ls.fan2Pwm);
                light.put("temp1", ls.temp1);
                light.put("temp2", ls.temp2);
                light.put("chip_temp", ls.chipTemp);
                light.put("pq_brightness", ls.pqBrightness);
                light.put("contrast", ls.contrast);
                light.put("dynamic_bl", ls.dynamicBl);
                light.put("hdr", ls.hdrEnabled);
                light.put("screen_dim", prefs.getScreenDimPct());
                light.put("overlay_allowed", Settings.canDrawOverlays(ctx));
                j.put("light", light);
                text = j.toString();
                prefs.setLastCommand("status");
                break;
            }
            default:
                text = "Неизвестный инструмент: " + name;
                isErr = true;
        }
        return new JSONObject()
            .put("content", new JSONArray().put(new JSONObject().put("type", "text").put("text", text)))
            .put("isError", isErr);
    }

    private JSONObject rpcResult(Object id, JSONObject result) throws JSONException {
        return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result);
    }

    private JSONObject rpcError(Object id, int code, String msg) throws JSONException {
        return new JSONObject().put("jsonrpc", "2.0").put("id", id)
            .put("error", new JSONObject().put("code", code).put("message", msg));
    }

    private static String normalizeMode(String raw) {
        String m = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        switch (m) {
            case "both":
            case "оба":
            case "двойной":
            case "dual":
            case "all":
                return ControlPrefs.MODE_BOTH;
            case "alice":
            case "алиса":
            case "колонка":
            case "мини":
            case "mini3":
                return ControlPrefs.MODE_ALICE;
            case "projector":
            case "проектор":
            case "speaker":
            case "динамики":
                return ControlPrefs.MODE_PROJECTOR;
            default:
                return null;
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') {
                if (buf.size() >= 8192) throw new IOException("line too long");
                buf.write(c);
            }
        }
        if (c == -1 && buf.size() == 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    private static byte[] readChunkedBody(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] tmp = new byte[4096];
        while (true) {
            String sizeLine = readLine(in);
            if (sizeLine == null) return null;
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
            int chunkLen;
            try {
                chunkLen = Integer.parseInt(sizeLine.trim(), 16);
            } catch (NumberFormatException nfe) {
                return null;
            }
            if (chunkLen < 0 || out.size() + chunkLen > maxBytes) return null;
            if (chunkLen == 0) {
                // drain trailing headers until blank line
                String tr;
                while ((tr = readLine(in)) != null && !tr.isEmpty()) {}
                return out.toByteArray();
            }
            int rem = chunkLen;
            while (rem > 0) {
                int n = in.read(tmp, 0, Math.min(tmp.length, rem));
                if (n < 0) return null;
                out.write(tmp, 0, n);
                rem -= n;
            }
            readLine(in); // trailing crlf
        }
    }

    private static void sendJson(OutputStream out, int code, String reason, String json, String sid) throws IOException {
        sendText(out, code, reason, "application/json; charset=utf-8", json, sid);
    }

    private static void sendText(OutputStream out, int code, String reason, String ct, String body, String sid) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        h.append("Content-Type: ").append(ct).append("\r\n");
        h.append("Content-Length: ").append(b.length).append("\r\n");
        if (sid != null) {
            h.append("Mcp-Session-Id: ").append(sid).append("\r\n");
        }
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes(StandardCharsets.US_ASCII));
        out.write(b);
        out.flush();
    }
}
