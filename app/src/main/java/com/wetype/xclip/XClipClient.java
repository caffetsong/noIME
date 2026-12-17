package com.wetype.xclip;

import java.util.UUID;

/**
 * 跨设备剪贴板客户端（业务层，与传输实现解耦）。
 *
 * <pre>
 * Transport t = new MmtlsTransport(host, port, appId, ...);
 * XClipClient c = new XClipClient(t, uin, groupId);
 * c.setListener(...);
 * c.connect();
 * c.sendText("hello");
 * </pre>
 *
 * 见 README §16（实现路线）与 §5~§9（协议）。
 */
public final class XClipClient implements Transport.PushListener {

    public static final int CMD_WETAP = 4814;

    public static final int SUB_UPDATE_DEVICE = 30;
    public static final int SUB_CONFIRM_BIND = 32;
    public static final int SUB_GROUP_INFO = 34;
    public static final int SUB_SEND_CLIPBOARD = 36;
    public static final int SUB_COS_UPLOAD = 60;

    public static final int EV_BIND_RECONFIRM = 1;
    public static final int EV_BIND_SUCCESS = 2;
    public static final int EV_CLIPBOARD = 4;
    public static final int EV_UNBIND = 6;

    private final Transport transport;
    private final int platform;

    private long uin;
    private long groupId;
    private long clipboardVersion;
    private long hotWordsVersion;

    private Listener listener;
    private int timeoutMs = 15000;

    public XClipClient(Transport transport, long uin, long groupId) {
        this(transport, uin, groupId, Messages.PLATFORM_ANDROID);
    }

    public XClipClient(Transport transport, long uin, long groupId, int platform) {
        this.transport = transport;
        this.uin = uin;
        this.groupId = groupId;
        this.platform = platform;
    }

    public interface Listener {
        /** 收到其他设备复制的文本 */
        default void onText(Messages.ClipboardMsg msg) {
        }

        /** 收到图片（data 为 JSON：path/md5/key，需自行下载 + 解密） */
        default void onImage(Messages.ClipboardMsg msg) {
        }

        /** 有设备请求绑定（需要本机确认时调 confirmBind） */
        default void onBindReconfirm(Messages.PushBindReconfirm info) {
        }

        default void onUnbind(long groupId) {
        }

        default void onError(Throwable t) {
        }
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public void setTimeoutMs(int ms) {
        this.timeoutMs = ms;
    }

    public void connect() throws Transport.TransportException {
        transport.setPushListener(this);
        transport.connect();
        if (groupId != 0) {
            refreshGroup();
        }
    }

    /** 拉组信息，刷新 groupId / 版本号，并回放最近一条剪贴板 */
    public Messages.GroupInfo refreshGroup() throws Transport.TransportException {
        byte[] req = Messages.encodeGroupInfoReq(
                uin, platform, Messages.FILTER_ALL, clipboardVersion, hotWordsVersion);
        byte[] resp = transport.call(CMD_WETAP, SUB_GROUP_INFO, req, timeoutMs);

        Messages.GroupInfo g = Messages.GroupInfo.decode(resp);
        if (g.errCode != 0) {
            throw new Transport.TransportException("GetGroupInfo err=" + g.errCode);
        }
        this.groupId = g.groupId;
        this.funcSwitch = g.funcSwitch;
        messagesSeen(g);
        return g;
    }

    private long funcSwitch;

    public long getFuncSwitch() {
        return funcSwitch;
    }

    /** 发送纯文本 */
    public long sendText(String text) throws Transport.TransportException {
        return send(Messages.ClipboardMsg.text(text, newTraceId()));
    }

    /** 发送任意 ClipboardMsg（图片需先上传 COS，data 放 JSON） */
    public long send(Messages.ClipboardMsg msg) throws Transport.TransportException {
        if (groupId == 0) {
            throw new Transport.TransportException("未绑定：groupId=0，需先走匹配码流程");
        }
        byte[] req = Messages.encodeSendReq(uin, platform, msg, groupId);
        byte[] resp = transport.call(CMD_WETAP, SUB_SEND_CLIPBOARD, req, timeoutMs);

        Messages.SendRsp rsp = Messages.SendRsp.decode(resp);
        if (rsp.errCode != 0) {
            throw new Transport.TransportException("SendClipboardMsg err=" + rsp.errCode);
        }
        if (rsp.version > clipboardVersion) {
            clipboardVersion = rsp.version;
        }
        return rsp.version;
    }

    /** 本机确认绑定（收到 onBindReconfirm 后调用） */
    public void confirmBind(String bindId) throws Transport.TransportException {
        byte[] req = Proto.of()
                .varint(1, uin)
                .varint(2, platform)
                .str(3, bindId)
                .toByteArray();
        transport.call(CMD_WETAP, SUB_CONFIRM_BIND, req, timeoutMs);
    }

    /** 上报本机设备信息 */
    public void reportDevice(String name) throws Transport.TransportException {
        Proto dev = Proto.of().str(1, name).varint(2, platform);
        byte[] req = Proto.of()
                .varint(1, uin)
                .varint(2, platform)
                .msg(3, dev)
                .toByteArray();
        transport.call(CMD_WETAP, SUB_UPDATE_DEVICE, req, timeoutMs);
    }

    // ---------------- 推送分发 ----------------

    @Override
    public void onPush(int eventType, byte[] body) {
        try {
            switch (eventType) {
                case EV_CLIPBOARD: {
                    Messages.PushClipboard p = Messages.PushClipboard.decode(body);
                    if (p.msg == null) return;
                    if (p.msg.version > clipboardVersion) {
                        clipboardVersion = p.msg.version;
                    }
                    if (p.msg.type == Messages.TYPE_TEXT_ORI
                            || p.msg.type == Messages.TYPE_TEXT_COS) {
                        if (listener != null) listener.onText(p.msg);
                    } else if (p.msg.type == Messages.TYPE_IMAGE_COS) {
                        if (listener != null) listener.onImage(p.msg);
                    }
                    break;
                }
                case EV_BIND_RECONFIRM: {
                    Messages.PushBindReconfirm p = Messages.PushBindReconfirm.decode(body);
                    if (listener != null) listener.onBindReconfirm(p);
                    break;
                }
                case EV_UNBIND: {
                    Proto.Reader r = new Proto.Reader(body);
                    long gid = 0;
                    while (r.hasMore()) {
                        int[] t = r.nextTag();
                        if (t[0] == 1) gid = r.readVarint();
                        else r.skip(t[1]);
                    }
                    groupId = 0;
                    if (listener != null) listener.onUnbind(gid);
                    break;
                }
                default:
                    break;
            }
        } catch (Throwable t) {
            if (listener != null) listener.onError(t);
        }
    }

    private void messagesSeen(Messages.GroupInfo g) {
        if (g.clipboard == null) return;
        if (g.clipboard.version > clipboardVersion) {
            clipboardVersion = g.clipboard.version;
        }
    }

    public long getUin() {
        return uin;
    }

    public long getGroupId() {
        return groupId;
    }

    public long getClipboardVersion() {
        return clipboardVersion;
    }

    public static String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
