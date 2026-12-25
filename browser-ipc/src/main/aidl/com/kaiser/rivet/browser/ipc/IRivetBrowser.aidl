package com.kaiser.rivet.browser.ipc;

import com.kaiser.rivet.browser.ipc.IBrowserClientEvents;

// Append methods with new IDs. Driving calls are only accepted on the driving feature set.
oneway interface IRivetBrowser {
    void connect(int version, int features, long clientHi, long clientLo, IBrowserClientEvents events) = 0;
    void status(long channelHi, long channelLo, long sequence) = 1;
    void command(long channelHi, long channelLo, long sequence, String op, String argsJson) = 2;
}
