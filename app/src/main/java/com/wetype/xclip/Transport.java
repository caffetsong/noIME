package com.wetype.xclip;

/**
 * 传输层抽象。业务层只依赖这个接口，MMTLS 的实现在子包里可替换。
 *
 * 实现要求：
 *  - call() 同步返回响应体（失败抛 TransportException）
 *  - 推送通过 PushListener 回调（事件号 + 原始字节）
 */
public interface Transport extends AutoCloseable {

    /** 建立会话（做握手 / 恢复）。幂等。 */
    void connect() throws TransportException;

    /** 发一个业务任务，同步返回响应体。 */
    byte[] call(int cmdId, int subCmd, byte[] req, int timeoutMs) throws TransportException;

    /** 注册推送监听（ev = PushMsgEvent 的数值） */
    void setPushListener(PushListener listener);

    @Override
    void close();

    interface PushListener {
        void onPush(int eventType, byte[] body);
    }

    class TransportException extends Exception {
        public TransportException(String msg) {
            super(msg);
        }

        public TransportException(String msg, Throwable cause) {
            super(msg, cause);
        }
    }
}
