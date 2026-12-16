package com.kaiser.rivet.browser.ipc;

oneway interface IBrowserClientEvents {
    void connected(int version, int features, long clientHi, long clientLo,
                   long channelHi, long channelLo) = 0;
    void state(long channelHi, long channelLo, long sequence, int code) = 1;
}
