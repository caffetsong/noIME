package com.wetype.xclip.transport;

import com.wetype.xclip.Proto;
import com.wetype.xclip.Transport;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;

/**
 * wetap 传输实现：TLS + HTTP/1.1 + Kb-* 签名头 + AES-256-ECB 业务体。
 *
 * <p>这是「路线 A」解出的真实协议（见 docs_xclip.md《协议规范》与 re/mmtls/README.md）。
 * 取代原先未实现的 MMTLS 传输——实际传输就是标准 HTTPS，没有自研握手。
 *
 * <p>需要的东西（都来自同一次官方 App 会话抓取）：
 * <ul>
 *   <li>uin</li>
 *   <li>会话密钥：32 字节 ASCII（轮换后要重抓）</li>
 *   <li>suffix：密钥最后 4 个字符（Kb-SharedKeySuffix）</li>
 *   <li>devBlob：165 字节设备信息（out/dev_blob.bin，真机抓一次即可长期用）</li>
 * </ul>
 *
 * <p>call() 的入参 req 是业务 payload（会放进 BaseReq.field5），返回值是响应
 * 解密后 BaseReq.field6 的内容（即 SendRsp / GetGroupInfoRsp 这一层）。
 * 推送（WebSocket 长连接）尚未实现；业务层请用轮询（refreshGroup）。
 */
public final class WetapTransport implements Transport {

    public static final String DEFAULT_HOST = "wetype.weixin.qq.com";
    public static final int DEFAULT_PORT = 443;

    private static final String VERSION = "4.0.2.60401";
    private static final String OS_TYPE = "1";
    private static final String SCENE = "1";
    private static final String SYSTEM_VERSION = "33";
    private static final String PACKAGE_TYPE = "2";
    private static final String UA = "WeType/4.0.2 (Android 13)";
    /** 硬编码在 App 里的签名盐 */
    private static final String SALT = "aI0wC6qT1nB3nN5r";

    private final String host;
    private final int port;
    private final long uin;
    private final byte[] key;
    private final String suffix;
    private final byte[] devBlob;
    private final SecureRandom random = new SecureRandom();
    private PushListener listener;

    public WetapTransport(long uin, String keyAscii, String suffix, byte[] devBlob) {
        this(DEFAULT_HOST, DEFAULT_PORT, uin, keyAscii.getBytes(StandardCharsets.US_ASCII),
                suffix, devBlob);
    }

    public WetapTransport(String host, int port, long uin, byte[] key, String suffix, byte[] devBlob) {
        if (key.length != 16 && key.length != 24 && key.length != 32) {
            throw new IllegalArgumentException("bad key length: " + key.length);
        }
        this.host = host;
        this.port = port;
        this.uin = uin;
        this.key = key;
        this.suffix = suffix;
        this.devBlob = devBlob;
    }

    @Override
    public void connect() throws TransportException {
        // 纯 HTTP 传输，无需握手；幂等空操作
    }

    @Override
    public byte[] call(int cmdId, int subCmd, byte[] req, int timeoutMs) throws TransportException {
        try {
            return doCall(cmdId, subCmd, req, timeoutMs);
        } catch (TransportException e) {
            throw e;
        } catch (Exception e) {
            throw new TransportException("wetap call failed: " + e, e);
        }
    }

    private byte[] doCall(int cmdId, int subCmd, byte[] req, int timeoutMs) throws Exception {
        // 1) BaseReq { f2=uin, f3=subCmd, f4=devBlob, f5=payload }
        byte[] body = Proto.of()
                .varint(2, uin)
                .varint(3, subCmd)
                .bytes(4, devBlob)
                .bytes(5, req == null ? new byte[0] : req)
                .toByteArray();

        // 2) AES-256-ECB + PKCS5(=PKCS7) 加密
        byte[] cipherText = aesEcb(true, body);
        String bodyMd5 = hexUpper(md5(cipherText));

        // 3) 请求头
        String ts = String.valueOf(System.currentTimeMillis());
        String trace = randomTrace();
        String task = String.valueOf(100 + random.nextInt(900));
        String sign = sign(cmdId, subCmd, ts, bodyMd5, trace, task);

        URL url = new URL("https://" + host + ":" + port + "/api_v2");
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Content-Type", "application/octet-stream");
        conn.setRequestProperty("Content-Length", String.valueOf(cipherText.length));
        conn.setRequestProperty("Kb-Uin", String.valueOf(uin));
        conn.setRequestProperty("Kb-CmdId", String.valueOf(cmdId));
        conn.setRequestProperty("Kb-SubCmdId", String.valueOf(subCmd));
        conn.setRequestProperty("Kb-OsType", OS_TYPE);
        conn.setRequestProperty("Kb-Version", VERSION);
        conn.setRequestProperty("Kb-SystemVersion", SYSTEM_VERSION);
        conn.setRequestProperty("Kb-PackageType", PACKAGE_TYPE);
        conn.setRequestProperty("Kb-SharedKeySuffix", suffix);
        conn.setRequestProperty("Kb-TimeStamp", ts);
        conn.setRequestProperty("Kb-TraceId", trace);
        conn.setRequestProperty("Kb-TaskId", task);
        conn.setRequestProperty("Kb-Scene", SCENE);
        conn.setRequestProperty("Kb-CompressionType", "1");
        conn.setRequestProperty("Kb-BodyMd5", bodyMd5);
        conn.setRequestProperty("Kb-Sign", sign);

        try (OutputStream os = conn.getOutputStream()) {
            os.write(cipherText);
            os.flush();
        }

        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        byte[] resp = readAll(in);
        conn.disconnect();

        if (code >= 400) {
            String text = new String(resp, StandardCharsets.ISO_8859_1);
            if (text.contains("decrypt error")) {
                throw new TransportException("会话密钥已轮换（decrypt error）：请重新抓取 cur_key.json");
            }
            throw new TransportException("HTTP " + code + ": " + text.trim());
        }
        if (resp.length == 0 || resp.length % 16 != 0) {
            throw new TransportException("bad response length " + resp.length);
        }

        // 4) 解密并解出 BaseReq.field6（响应可能有 2~3 字节前缀，逐个偏移尝试）
        byte[] plain = aesEcb(false, resp);
        byte[] f6 = unwrapField6(plain);
        if (f6 == null) {
            throw new TransportException("response has no field 6 (len=" + plain.length + ")");
        }
        return f6;
    }

    /** Kb-Sign = SHA256_HEX_UPPER(OsType+Version+Scene+CmdId+SubCmdId+TimeStamp+BodyMd5+Uin+TraceId+TaskId+SALT) */
    private String sign(int cmdId, int subCmd, String ts, String bodyMd5, String trace, String task) throws Exception {
        String pre = OS_TYPE + VERSION + SCENE + cmdId + subCmd + ts + bodyMd5
                + uin + trace + task + SALT;
        return hexUpper(sha256(pre.getBytes(StandardCharsets.US_ASCII)));
    }

    private byte[] aesEcb(boolean encrypt, byte[] data) throws Exception {
        Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
        c.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                new SecretKeySpec(key, "AES"));
        return c.doFinal(data);
    }

    /**
     * 在解密后的明文里找到顶层 field 6（bytes）并返回其内容。
     * 响应有 2~3 字节长度前缀，所以从偏移 0..6 逐个尝试解析。
     */
    /**
     * 在解密后的明文里找到顶层 field 6（bytes）并返回其内容。
     *
     * 响应有 2~3 字节前缀，且服务端给的 field6 长度偶尔比实际剩余字节数略大
     * （Python 侧靠切片静默截断，见 xclip_client._fields）。这里做同样的容错：
     * 长度超出剩余时取剩余部分。
     */
    private static byte[] unwrapField6(byte[] plain) {
        for (int off = 0; off <= 6 && off < plain.length; off++) {
            int p = off;
            long f2 = -1;
            byte[] f6 = null;
            while (p < plain.length) {
                long[] tag = readVarintAt(plain, p);
                if (tag == null) break;
                p = (int) tag[1];
                int field = (int) (tag[0] >>> 3);
                int wire = (int) (tag[0] & 7);
                if (wire == 0) {
                    long[] v = readVarintAt(plain, p);
                    if (v == null) break;
                    p = (int) v[1];
                    if (field == 2) f2 = v[0];
                } else if (wire == 2) {
                    long[] n = readVarintAt(plain, p);
                    if (n == null) break;
                    p = (int) n[1];
                    long len = n[0];
                    int avail = plain.length - p;
                    if (len < 0 || len > avail) len = avail; // 截断容错
                    byte[] sub = new byte[(int) len];
                    System.arraycopy(plain, p, sub, 0, (int) len);
                    p += (int) len;
                    if (field == 6) f6 = sub;
                    if (len == 0) break;
                } else if (wire == 5) {
                    p += 4;
                } else if (wire == 1) {
                    p += 8;
                } else {
                    break;
                }
            }
            if (f6 != null && f2 > 10000) {
                return f6;
            }
        }
        return null;
    }

    /** 读 varint，返回 {值, 新位置}；失败返回 null */
    private static long[] readVarintAt(byte[] b, int p) {
        long v = 0;
        int shift = 0;
        while (p < b.length) {
            int x = b[p++] & 0xFF;
            v |= (long) (x & 0x7F) << shift;
            if ((x & 0x80) == 0) return new long[]{v, p};
            shift += 7;
            if (shift > 63) return null;
        }
        return null;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        if (in == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toByteArray();
    }

    private String randomTrace() {
        String alphabet = "abcdefghijklmnopqrstuvwxyz";
        StringBuilder sb = new StringBuilder(16);
        for (int i = 0; i < 16; i++) sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
        return sb.toString();
    }

    private static byte[] md5(byte[] data) throws Exception {
        return MessageDigest.getInstance("MD5").digest(data);
    }

    private static byte[] sha256(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(data);
    }

    private static String hexUpper(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02X", x & 0xFF));
        return sb.toString();
    }

    @Override
    public void setPushListener(PushListener listener) {
        this.listener = listener;
    }

    /** 推送未实现（长连接推送通道暂未恢复）；当前接收靠业务层轮询 refreshGroup。 */
    @Override
    public void close() {
        // nothing to close
    }
}
