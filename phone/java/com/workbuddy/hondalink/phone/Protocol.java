package com.workbuddy.hondalink.phone;

/** 与车机端一致的局域网协议常量。 */
final class Protocol {
    private Protocol() {}

    static final int PORT = 47811;
    static final String DISC = "HHLINK1:DISC";

    static final String T_OFFER = "offer";
    static final String T_PAIR = "pair";
    static final String T_PAIRED = "paired";
    static final String T_HELLO = "hello";
    static final String T_HERE = "here";
    static final String T_DATA = "data";

    /** 超过该时长没收到数据包判定为离线(仅影响状态显示, 数据保留最后值)。 */
    static final long STALE_MS = 4000L;
}
