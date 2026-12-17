package com.wetype.xclip;

import java.util.ArrayList;
import java.util.List;

/** 业务消息（字段号与线上报文一致，见 README §6） */
public final class Messages {

    // ---------- 枚举 ----------
    public static final int TYPE_TEXT_ORI = 1;   // 纯文本（正文在 binary_data）
    public static final int TYPE_TEXT_COS = 2;   // 大文本（data = COS URL）
    public static final int TYPE_IMAGE_COS = 6;  // 图片（data = JSON: path/md5/key）

    public static final int PLATFORM_ANDROID = 1;
    public static final int PLATFORM_PC = 6;

    // filter 位
    public static final int FILTER_BOUND_LIST = 1;
    public static final int FILTER_CLIPBOARD = 2;
    public static final int FILTER_HOT_WORDS = 4;
    public static final int FILTER_ALL = FILTER_BOUND_LIST | FILTER_CLIPBOARD | FILTER_HOT_WORDS;

    // ---------- ClipboardMsg ----------
    public static final class ClipboardMsg {
        public long version;
        public int type;
        public String data = "";
        public long expireAt;
        public long expiration;
        public byte[] binaryData;
        public long fromUin;
        public byte[] extraInfo;
        public String traceId = "";

        public static ClipboardMsg text(String text, String traceId) {
            ClipboardMsg m = new ClipboardMsg();
            m.type = TYPE_TEXT_ORI;
            m.binaryData = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            m.traceId = traceId;
            return m;
        }

        public String textOf() {
            if (binaryData != null && binaryData.length > 0) {
                return new String(binaryData, java.nio.charset.StandardCharsets.UTF_8);
            }
            return data == null ? "" : data;
        }

        public byte[] encode() {
            Proto p = Proto.of()
                    .varint(1, version)
                    .varint(2, type);
            if (data != null && !data.isEmpty()) p.str(3, data);
            if (expireAt != 0) p.varint(4, expireAt);
            if (expiration != 0) p.varint(5, expiration);
            if (binaryData != null && binaryData.length > 0) p.bytes(6, binaryData);
            if (fromUin != 0) p.varint(7, fromUin);
            if (extraInfo != null && extraInfo.length > 0) p.bytes(8, extraInfo);
            if (traceId != null && !traceId.isEmpty()) p.str(9, traceId);
            return p.toByteArray();
        }

        public static ClipboardMsg decode(byte[] raw) {
            ClipboardMsg m = new ClipboardMsg();
            Proto.Reader r = new Proto.Reader(raw);
            while (r.hasMore()) {
                int[] t = r.nextTag();
                switch (t[0]) {
                    case 1: m.version = r.readVarint(); break;
                    case 2: m.type = (int) r.readVarint(); break;
                    case 3: m.data = r.readString(); break;
                    case 4: m.expireAt = r.readVarint(); break;
                    case 5: m.expiration = r.readVarint(); break;
                    case 6: m.binaryData = r.readBytes(); break;
                    case 7: m.fromUin = r.readVarint(); break;
                    case 8: m.extraInfo = r.readBytes(); break;
                    case 9: m.traceId = r.readString(); break;
                    default: r.skip(t[1]);
                }
            }
            return m;
        }
    }

    // ---------- SendClipboardMsg ----------
    public static byte[] encodeSendReq(long uin, int platform, ClipboardMsg msg, long groupId) {
        return Proto.of()
                .varint(1, uin)
                .varint(2, platform)
                .bytes(3, msg.encode())
                .varint(4, groupId)
                .toByteArray();
    }

    public static final class SendRsp {
        public int errCode;
        public long version;

        public static SendRsp decode(byte[] raw) {
            SendRsp s = new SendRsp();
            Proto.Reader r = new Proto.Reader(raw);
            while (r.hasMore()) {
                int[] t = r.nextTag();
                if (t[0] == 1) s.errCode = (int) r.readVarint();
                else if (t[0] == 2) s.version = r.readVarint();
                else r.skip(t[1]);
            }
            return s;
        }
    }

    // ---------- GetGroupInfo ----------
    public static byte[] encodeGroupInfoReq(long uin, int platform, int filter,
                                            long clipVersion, long hotWordsVersion) {
        Proto p = Proto.of().varint(1, uin).varint(2, platform).varint(3, filter);
        if (clipVersion != 0) p.varint(4, clipVersion);
        if (hotWordsVersion != 0) p.varint(5, hotWordsVersion);
        return p.toByteArray();
    }

    public static final class DeviceInfo {
        public String name = "";
        public int platform;
        public long bindTime;
        public String clientVersion = "";
        public boolean supportFileTransfer;
        public String originName = "";
    }

    public static final class BoundDevice {
        public long uin;
        public DeviceInfo device = new DeviceInfo();
    }

    public static final class GroupInfo {
        public long groupId;
        public final List<BoundDevice> devices = new ArrayList<>();
        public ClipboardMsg clipboard;
        public long funcSwitch;
        public int errCode;
        public String deviceRemarkName = "";

        public static GroupInfo decode(byte[] raw) {
            GroupInfo g = new GroupInfo();
            Proto.Reader r = new Proto.Reader(raw);
            while (r.hasMore()) {
                int[] t = r.nextTag();
                switch (t[0]) {
                    case 1: decodeGroup(g, r.readBytes()); break;
                    case 2: g.errCode = (int) r.readVarint(); break;
                    case 3: g.deviceRemarkName = r.readString(); break;
                    default: r.skip(t[1]);
                }
            }
            return g;
        }

        private static void decodeGroup(GroupInfo g, byte[] raw) {
            Proto.Reader r = new Proto.Reader(raw);
            while (r.hasMore()) {
                int[] t = r.nextTag();
                switch (t[0]) {
                    case 1: g.groupId = r.readVarint(); break;
                    case 2: g.devices.add(decodeBound(r.readBytes())); break;
                    case 3: g.clipboard = ClipboardMsg.decode(r.readBytes()); break;
                    case 5: g.funcSwitch = r.readVarint(); break;
                    default: r.skip(t[1]);
                }
            }
        }

        private static BoundDevice decodeBound(byte[] raw) {
            BoundDevice b = new BoundDevice();
            Proto.Reader r = new Proto.Reader(raw);
            while (r.hasMore()) {
                int[] t = r.nextTag();
                if (t[0] == 1) b.uin = r.readVarint();
                else if (t[0] == 2) decodeDevice(b.device, r.readBytes());
                else r.skip(t[1]);
            }
            return b;
        }

        private static void decodeDevice(DeviceInfo d, byte[] raw) {
            Proto.Reader r = new Proto.Reader(raw);
            while (r.hasMore()) {
                int[] t = r.nextTag();
                switch (t[0]) {
                    case 1: d.name = r.readString(); break;
                    case 2: d.platform = (int) r.readVarint(); break;
                    case 3: d.bindTime = r.readVarint(); break;
                    case 4: d.clientVersion = r.readString(); break;
                    case 5: d.supportFileTransfer = r.readVarint() != 0; break;
                    case 6: d.originName = r.readString(); break;
                    default: r.skip(t[1]);
                }
            }
        }
    }

    // ---------- 推送 ----------
    /** Push(ev=4): { 1: group_id, 2: ClipboardMsg } */
    public static final class PushClipboard {
        public long groupId;
        public ClipboardMsg msg;

        public static PushClipboard decode(byte[] raw) {
            PushClipboard p = new PushClipboard();
            Proto.Reader r = new Proto.Reader(raw);
            while (r.hasMore()) {
                int[] t = r.nextTag();
                if (t[0] == 1) p.groupId = r.readVarint();
                else if (t[0] == 2) p.msg = ClipboardMsg.decode(r.readBytes());
                else r.skip(t[1]);
            }
            return p;
        }
    }

    /** Push(ev=1): { 1: operate, 2: {1: name, 2: platform}, 3: bind_id } */
    public static final class PushBindReconfirm {
        public long operate;
        public String deviceName = "";
        public int platform;
        public String bindId = "";

        public static PushBindReconfirm decode(byte[] raw) {
            PushBindReconfirm p = new PushBindReconfirm();
            Proto.Reader r = new Proto.Reader(raw);
            while (r.hasMore()) {
                int[] t = r.nextTag();
                switch (t[0]) {
                    case 1: p.operate = r.readVarint(); break;
                    case 2: {
                        Proto.Reader d = new Proto.Reader(r.readBytes());
                        while (d.hasMore()) {
                            int[] dt = d.nextTag();
                            if (dt[0] == 1) p.deviceName = d.readString();
                            else if (dt[0] == 2) p.platform = (int) d.readVarint();
                            else d.skip(dt[1]);
                        }
                        break;
                    }
                    case 3: p.bindId = r.readString(); break;
                    default: r.skip(t[1]);
                }
            }
            return p;
        }
    }

    private Messages() {
    }
}
