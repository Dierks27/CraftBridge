package com.dierks.craftbridge.jei;

import io.netty.channel.ChannelHandler;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.internal.logging.InternalLoggerFactory;
import io.netty.util.internal.logging.JdkLoggerFactory;

/** A connection for tests: Netty's in-memory channel with the given handlers in its pipeline. */
final class TestConnection {

    static {
        // Netty otherwise looks for a logging framework on the class path and starts it, which
        // on the server's class path is the server's whole console setup, and which may change
        // java.util.logging for every test that runs after these in the same JVM.
        InternalLoggerFactory.setDefaultFactory(JdkLoggerFactory.INSTANCE);
    }

    private TestConnection() {
    }

    static EmbeddedChannel open(ChannelHandler... handlers) {
        return new EmbeddedChannel(handlers);
    }

    /** For a test that makes its own channel: the logging set up above, before Netty is first used. */
    static void quietNetty() {
    }
}
