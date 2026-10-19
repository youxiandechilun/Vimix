package com.vimix.workbench.service.media;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 媒体请求按环境变量走代理：与本机 curl／Python 行为一致，NO_PROXY 与回环地址直连。 */
class EnvironmentProxyTest {

    private final MediaHttp.EnvironmentProxy proxy = new MediaHttp.EnvironmentProxy(Map.of(
            "HTTPS_PROXY", "http://127.0.0.1:7897", "http_proxy", "127.0.0.1:8080",
            "NO_PROXY", "localhost,*.docker.internal,.internal.test,api.example.com"));

    @Test
    void httpsUsesHttpsProxy() {
        Proxy p = proxy.select(URI.create("https://grok2.yuanai.uk/v1/media/videos/x")).get(0);
        assertEquals(Proxy.Type.HTTP, p.type());
        assertEquals(7897, ((InetSocketAddress) p.address()).getPort());
    }

    @Test
    void httpUsesLowercaseHttpProxyWithoutScheme() {
        Proxy p = proxy.select(URI.create("http://files.example.org/a.png")).get(0);
        assertEquals(8080, ((InetSocketAddress) p.address()).getPort());
    }

    @Test
    void noProxyAndLoopbackGoDirect() {
        for (String url : new String[] {"https://api.example.com/v1", "https://sub.api.example.com/v1", "https://host.docker.internal/x",
                "https://a.internal.test/x", "http://127.0.0.1:18080/x", "http://localhost/x"}) {
            assertEquals(Proxy.NO_PROXY, proxy.select(URI.create(url)).get(0), url);
        }
    }

    @Test
    void noEnvironmentMeansDirect() {
        assertEquals(Proxy.NO_PROXY, new MediaHttp.EnvironmentProxy(Map.of()).select(URI.create("https://x.y/z")).get(0));
    }
}
