package com.wetype.xclip;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 极简 protobuf 编码器（varint / length-delimited），避免依赖 protoc 与 protobuf 运行时。
 * 只覆盖本项目用到的类型：int32/int64/bool/string/bytes/嵌套消息。
 */
public final class Proto {

    private final ByteArrayOutputStream buf = new ByteArrayOutputStream();

    public static Proto of() {
        return new Proto();
    }

    public Proto varint(int field, long value) {
        tag(field, 0);
        writeVarint(value);
        return this;
    }

    public Proto bool(int field, boolean value) {
        return varint(field, value ? 1 : 0);
    }

    public Proto str(int field, String value) {
        if (value == null) return this;
        tag(field, 2);
        byte[] b = value.getBytes(StandardCharsets.UTF_8);
        writeVarint(b.length);
        buf.write(b, 0, b.length);
        return this;
    }

    public Proto bytes(int field, byte[] value) {
        if (value == null) return this;
        tag(field, 2);
        writeVarint(value.length);
        buf.write(value, 0, value.length);
        return this;
    }

    public Proto msg(int field, Proto child) {
        return bytes(field, child.toByteArray());
    }

    public byte[] toByteArray() {
        return buf.toByteArray();
    }

    private void tag(int field, int wire) {
        writeVarint(((long) field << 3) | wire);
    }

    private void writeVarint(long v) {
        while ((v & ~0x7FL) != 0) {
            buf.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        buf.write((int) v);
    }

    // ---------------- 解码 ----------------

    public static final class Reader {
        private final byte[] data;
        private int pos;

        public Reader(byte[] data) {
            this.data = data;
        }

        public boolean hasMore() {
            return pos < data.length;
        }

        /** 读一个 tag，返回 [field, wireType]；调用方自行 readVarint/readBytes/skip */
        public int[] nextTag() {
            long tag = readVarint();
            return new int[]{(int) (tag >>> 3), (int) (tag & 7)};
        }

        public long readVarint() {
            long result = 0;
            int shift = 0;
            while (true) {
                int b = data[pos++] & 0xFF;
                result |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
            }
            return result;
        }

        public byte[] readBytes() {
            int len = (int) readVarint();
            if (len < 0 || pos + len > data.length) {
                // 容错：有些响应的长度字段比实际余量略大（原实现按切片截断）
                len = Math.max(0, data.length - pos);
            }
            byte[] out = new byte[len];
            System.arraycopy(data, pos, out, 0, len);
            pos += len;
            return out;
        }

        public String readString() {
            return new String(readBytes(), StandardCharsets.UTF_8);
        }

        public void skip(int wireType) {
            switch (wireType) {
                case 0: readVarint(); break;
                case 1: pos += 8; break;
                case 2: pos += (int) readVarint(); break;
                case 5: pos += 4; break;
                default: throw new IllegalStateException("bad wire " + wireType);
            }
        }
    }
}
