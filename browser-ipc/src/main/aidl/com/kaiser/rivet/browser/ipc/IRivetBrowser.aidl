package com.kaiser.rivet.browser.ipc;

import com.kaiser.rivet.browser.ipc.IBrowserClientEvents;

// Append methods with new IDs. No page or action payload exists on this channel.
oneway interface IRivetBrowser {
    void connect(int version, int features, long clientHi, long clientLo, IBrowserClientEvents events) = 0;
    void status(long channelHi, long channelLo, long sequence) = 1;
}
