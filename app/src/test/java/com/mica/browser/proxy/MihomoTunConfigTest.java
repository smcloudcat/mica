package com.mica.browser.proxy;

import static org.junit.Assert.assertEquals;

import java.lang.reflect.Method;

import org.junit.Test;

/** Pure config regression: invokes the production formatter, not a test copy. */
public class MihomoTunConfigTest {

    private static String socks5Params(String password) throws Exception {
        ProxyEntry entry = new ProxyEntry();
        entry.type = "socks5";
        entry.password = password;
        Method append = MihomoCore.class.getDeclaredMethod(
                "appendParams", StringBuilder.class, String.class, ProxyEntry.class);
        append.setAccessible(true);
        StringBuilder yaml = new StringBuilder();
        append.invoke(null, yaml, "socks5", entry);
        return yaml.toString();
    }

    @Test
    public void socks5WithoutPasswordEnablesUdpRelay() throws Exception {
        assertEquals("    udp: true\n", socks5Params(""));
    }

    @Test
    public void socks5NullPasswordDoesNotEmitCredentials() throws Exception {
        assertEquals("    udp: true\n", socks5Params(null));
    }

    @Test
    public void socks5PasswordIsRetainedAlongsideUdpRelay() throws Exception {
        assertEquals("    udp: true\n    password: \"secret: # value\"\n",
                socks5Params("secret: # value"));
    }

    @Test
    public void socks5PasswordEscapesQuotesAndBackslashes() throws Exception {
        assertEquals("    udp: true\n    password: \"a\\\"b\\\\c\"\n",
                socks5Params("a\"b\\c"));
    }
}
