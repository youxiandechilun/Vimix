package com.vimix.workbench.service.media;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.util.Map;
import java.nio.file.*;
import java.time.Duration;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MediaDirectNetworkTest {
    @TempDir Path root;
    @Test void explicitBindOverridesProxyAndUsesSelectedSource() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",ex->{
            byte[] data=ex.getRemoteAddress().getAddress().getHostAddress().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200,data.length);ex.getResponseBody().write(data);ex.close();
        });
        server.start();
        try(var client=MediaHttp.networkClient(Map.of("VIMIX_MEDIA_DIRECT_BIND","127.0.0.1","HTTPS_PROXY","http://127.0.0.1:1"))) {
            assertEquals(Proxy.NO_PROXY,client.proxy().orElseThrow().select(URI.create("https://api.example.com")).getFirst());
            var response=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/")).build(),HttpResponse.BodyHandlers.ofString());
            assertEquals(200,response.statusCode());assertEquals("127.0.0.1",response.body());
        } finally {server.stop(0);}
    }
    @Test void invalidOrNonLocalBindNeverFallsBack() {
        for(String bind:new String[]{"api.example.com","127.0.0.1:9000","198.51.100.10"})
            assertThrows(IllegalStateException.class,()->MediaHttp.networkClient(Map.of("VIMIX_MEDIA_DIRECT_BIND",bind)));
    }
    @Test void rangedPythonTransportReturnsAnOrdinaryCompleteResponse() throws Exception {
        Path script=Path.of("../integrations/media/direct_download.py").toAbsolutePath().normalize();
        String python=System.getenv().getOrDefault("VIMIX_PYTHON",System.getProperty("os.name").startsWith("Windows")
                ? Path.of("../.venv/Scripts/python.exe").toAbsolutePath().normalize().toString() : "python3");
        byte[] expected=new byte[140000];new java.util.Random(7).nextBytes(expected);
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",ex->{
            String[] range=ex.getRequestHeaders().getFirst("Range").substring(6).split("-");
            int from=Integer.parseInt(range[0]),to=Integer.parseInt(range[1]);
            ex.getResponseHeaders().add("Content-Range","bytes "+from+"-"+to+"/"+expected.length);
            ex.getResponseHeaders().add("ETag","\"test-original\"");
            ex.sendResponseHeaders(206,to-from+1);ex.getResponseBody().write(expected,from,to-from+1);ex.close();
        });server.start();
        try (var client=MediaHttp.networkClient(Map.of("VIMIX_MEDIA_DIRECT_BIND","127.0.0.1","VIMIX_PYTHON",python,
                "VIMIX_MEDIA_RANGE_SCRIPT",script.toString(),"VIMIX_MEDIA_DOWNLOAD_CACHE",root.toString()))) {
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/"))
                    .header("Accept","video/*").timeout(Duration.ofSeconds(15)).build();
            var response=client.sendAsync(request,HttpResponse.BodyHandlers.ofByteArray()).get(20,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(200,response.statusCode());assertArrayEquals(expected,response.body());
            assertEquals(expected.length,response.headers().firstValueAsLong("Content-Length").orElseThrow());
        } finally {server.stop(0);}
    }
    @Test void nativeInterfaceTransportUploadsCompleteRequest() throws Exception {
        byte[] body="原生上传".repeat(12000).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",ex->{
            byte[] received=ex.getRequestBody().readAllBytes();
            byte[] response=java.util.Arrays.equals(body,received) ? "exact".getBytes() : "different".getBytes();
            ex.sendResponseHeaders(200,response.length);ex.getResponseBody().write(response);ex.close();
        });server.start();
        String python=System.getenv().getOrDefault("VIMIX_PYTHON",System.getProperty("os.name").startsWith("Windows")
                ? Path.of("../.venv/Scripts/python.exe").toAbsolutePath().normalize().toString() : "python3");
        try(var client=MediaHttp.networkClient(Map.of("VIMIX_MEDIA_DIRECT_BIND","127.0.0.1","VIMIX_PYTHON",python,
                "VIMIX_MEDIA_NATIVE_SCRIPT",Path.of("../integrations/media/direct_request.py").toAbsolutePath().normalize().toString()))) {
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/"))
                    .timeout(Duration.ofSeconds(15)).POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            var response=client.send(request,HttpResponse.BodyHandlers.ofString());
            assertEquals(200,response.statusCode());assertEquals("exact",response.body());
        } finally {server.stop(0);}
    }
    @Test void localizedTransportErrorCannotHideTheActualExitCode() throws Exception {
        Path failed=root.resolve("failed.py");
        Files.writeString(failed,"import sys\nsys.stdin.buffer.read()\nsys.stderr.buffer.write(bytes([129]))\nraise SystemExit(55)\n");
        String python=System.getenv().getOrDefault("VIMIX_PYTHON",System.getProperty("os.name").startsWith("Windows")
                ? Path.of("../.venv/Scripts/python.exe").toAbsolutePath().normalize().toString() : "python3");
        try(var client=MediaHttp.networkClient(Map.of("VIMIX_MEDIA_DIRECT_BIND","127.0.0.1","VIMIX_PYTHON",python,"VIMIX_MEDIA_NATIVE_SCRIPT",failed.toString()))) {
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:1/")).POST(HttpRequest.BodyPublishers.ofString("{} ")).build();
            var error=assertThrows(java.io.IOException.class,()->client.send(request,HttpResponse.BodyHandlers.ofString()));
            assertTrue(error.getMessage().contains("退出码=55"));
        }
    }
    @Test void provenHandshakeFailureIsNotAnUnknownSubmittedGeneration() throws Exception {
        Path failed=root.resolve("no-http.py");Files.writeString(failed,"import sys\nsys.stdin.buffer.read()\nraise SystemExit(72)\n");
        String python=System.getenv().getOrDefault("VIMIX_PYTHON",System.getProperty("os.name").startsWith("Windows")
                ? Path.of("../.venv/Scripts/python.exe").toAbsolutePath().normalize().toString() : "python3");
        try(var client=MediaHttp.networkClient(Map.of("VIMIX_MEDIA_DIRECT_BIND","127.0.0.1","VIMIX_PYTHON",python,"VIMIX_MEDIA_NATIVE_SCRIPT",failed.toString()))) {
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:1/")).POST(HttpRequest.BodyPublishers.ofString("{} ")).build();
            var error=assertThrows(MediaAdapter.RejectedException.class,()->client.send(request,HttpResponse.BodyHandlers.ofString()));
            assertEquals("MEDIA_NOT_SUBMITTED",error.errorCode());assertTrue(error.retryable());
        }
    }
    @Test void partialUploadExitRequiresFrozenImageEditProof() throws Exception {
        Path failed=root.resolve("missing-prompt.py");
        Files.writeString(failed,"""
                import json, pathlib, sys
                spec = json.load(sys.stdin)
                if 'requiredImagePromptStart' in spec:
                    assert spec['method'] == 'POST'
                    assert spec['requestBodyBytes'] == 32768
                    assert spec['requiredImagePromptStart'] == 24576
                    assert pathlib.Path(spec['bodyFile']).stat().st_size == spec['requestBodyBytes']
                raise SystemExit(73)
                """);
        String python=System.getenv().getOrDefault("VIMIX_PYTHON",System.getProperty("os.name").startsWith("Windows")
                ? Path.of("../.venv/Scripts/python.exe").toAbsolutePath().normalize().toString() : "python3");
        try(var client=new DirectCurlClient("127.0.0.1",Map.of("VIMIX_PYTHON",python,"VIMIX_MEDIA_NATIVE_SCRIPT",failed.toString()))) {
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:1/"))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[32768])).build();
            var handler=HttpResponse.BodyHandlers.ofString();
            var error=assertThrows(MediaAdapter.RejectedException.class,()->client.sendImageEdit(request,handler,24576));
            assertEquals("MEDIA_NOT_SUBMITTED",error.errorCode());assertTrue(error.retryable());
            assertThrows(java.io.IOException.class,()->client.send(request,handler));
            assertThrows(java.io.IOException.class,()->client.sendImageEdit(request,handler,32768));
        }
    }
}
