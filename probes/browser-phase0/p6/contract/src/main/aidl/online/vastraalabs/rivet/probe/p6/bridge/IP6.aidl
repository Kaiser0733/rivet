package online.vastraalabs.rivet.probe.p6.bridge;

// Exact, bounded UTF-8 buffers. No raw Gecko/DOM/cookie/image/URL interface.
interface IP6 {
    byte[] call(in byte[] payload);
}
