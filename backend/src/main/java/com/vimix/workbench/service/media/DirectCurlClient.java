package com.vimix.workbench.service.media;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.naming.Context;
import javax.naming.directory.InitialDirContext;
import javax.net.ssl.*;
import tools.jackson.databind.json.JsonMapper;

/** 可选的物理出口传输。curl负责TLS及100-continue；不重试POST，不使用系统代理、虚拟DNS或重定向。 */
final class DirectCurlClient extends HttpClient {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(DirectCurlClient.class);
    private final Map<String,String> env;
    private final String bind;
    private final HttpClient metadata=HttpClient.newBuilder().proxy(new MediaHttp.EnvironmentProxy(Map.of())).build();
    private final Set<Process> active=ConcurrentHashMap.newKeySet();
    DirectCurlClient(String bind,Map<String,String> env) { this.bind=bind;this.env=Map.copyOf(env); }
    private String address(String host)throws IOException {
        if(host.matches("[0-9.]+")) return host;
        String file=env.get("VIMIX_MEDIA_DIRECT_HOSTS_FILE");
        if(file!=null) {
            var value=JsonMapper.builder().build().readTree(Files.readString(Path.of(file))).path(host).asString("");
            if(value.matches("[0-9.]+")) return value;
        }
        String dns=env.get("VIMIX_MEDIA_DIRECT_DNS");
        if(dns==null || !dns.matches("[0-9.]+")) throw new IOException("直连出口缺少该域名的真实解析，不使用系统虚拟DNS");
        var config=new Hashtable<String,String>();
        config.put(Context.INITIAL_CONTEXT_FACTORY,"com.sun.jndi.dns.DnsContextFactory");
        config.put(Context.PROVIDER_URL,"dns://"+dns+"/");
        config.put("com.sun.jndi.dns.timeout.initial","2000");config.put("com.sun.jndi.dns.timeout.retries","1");
        try {
            var ctx=new InitialDirContext(config);
            try {
                var a=ctx.getAttributes(host,new String[]{"A"}).get("A");
                if(a==null) throw new IOException("直连域名没有IPv4地址");
                for(int i=0;i<a.size();i++) { String ip=a.get(i).toString();
                    if(ip.matches("[0-9.]+") && !ip.startsWith("198.18.") && !ip.startsWith("198.19.")) return ip;
                }
                throw new IOException("直连域名返回虚拟DNS地址");
            } finally {ctx.close();}
        } catch(javax.naming.NamingException ex) {throw new IOException("物理出口DNS解析失败",ex);}
    }
    private static String quoted(String s) { return "\""+s.replace("\\","\\\\").replace("\"","\\\"").replace("\r","").replace("\n","")+"\""; }
    @Override public <T> HttpResponse<T> send(HttpRequest request,HttpResponse.BodyHandler<T> handler)throws IOException,InterruptedException {
        return exchange(request,handler,new AtomicReference<Process>(),-1);
    }
    <T> HttpResponse<T> sendImageEdit(HttpRequest request,HttpResponse.BodyHandler<T> handler,long requiredPromptStart)throws IOException,InterruptedException {
        return exchange(request,handler,new AtomicReference<Process>(),requiredPromptStart);
    }
    private <T> HttpResponse<T> exchange(HttpRequest request,HttpResponse.BodyHandler<T> handler,AtomicReference<Process> process,long requiredPromptStart)throws IOException,InterruptedException {
        Path dir=Files.createTempDirectory("vimix-direct-");Process child=null;
        try {
            Path payload=dir.resolve("request.bin"),headers=dir.resolve("headers"),result=dir.resolve("response.bin"),errors=dir.resolve("error"),stats=dir.resolve("stats");
            if(request.bodyPublisher().isPresent()) {
                var done=new CompletableFuture<Void>();var output=Files.newOutputStream(payload);
                request.bodyPublisher().get().subscribe(new Flow.Subscriber<ByteBuffer>() {
                    public void onSubscribe(Flow.Subscription s){s.request(Long.MAX_VALUE);}
                    public void onNext(ByteBuffer b){try{byte[] bytes=new byte[b.remaining()];b.get(bytes);output.write(bytes);}catch(IOException e){done.completeExceptionally(e);}}
                    public void onError(Throwable e){try{output.close();}catch(IOException ignored){}done.completeExceptionally(e);}
                    public void onComplete(){try{output.close();done.complete(null);}catch(IOException e){done.completeExceptionally(e);}}
                });
                try{done.get();}catch(ExecutionException e){throw new IOException("请求体读取失败",e.getCause());}
            }
            URI uri=request.uri();int port=uri.getPort()>0?uri.getPort():uri.getScheme().equals("https")?443:80;
            List<String> cmd=new ArrayList<>(List.of(env.getOrDefault("VIMIX_CURL",System.getProperty("os.name").startsWith("Windows")?"curl.exe":"curl"),"--config","-","--noproxy","*","--interface",bind,"--http1.1",
                    "--resolve",uri.getHost()+":"+port+":"+address(uri.getHost()),"--connect-timeout","15","--max-time",Long.toString(Math.max(1,request.timeout().orElse(Duration.ofMinutes(3)).toSeconds())),
                    "--max-filesize",Long.toString(1024L*1024*1024),"--silent","--show-error","--dump-header",headers.toString(),"--output",result.toString(),
                    "--write-out","http=%{http_code} local=%{local_ip} remote=%{remote_ip} uploaded=%{size_upload} totalSec=%{time_total}"));
            if("TLSv1.2".equals(env.get("VIMIX_MEDIA_DIRECT_TLS_MAX"))) cmd.addAll(List.of("--tlsv1.2","--tls-max","1.2"));
            if(Files.exists(payload)) cmd.addAll(List.of("--data-binary","@"+payload));
            StringBuilder config=new StringBuilder("url = ").append(quoted(uri.toString())).append("\nrequest = ").append(quoted(request.method())).append('\n');
            request.headers().map().forEach((k,values)->values.forEach(v->config.append("header = ").append(quoted(k+": "+v)).append('\n')));
            String transport=config.toString();
            String rangeScript=env.get("VIMIX_MEDIA_RANGE_SCRIPT");
            String nativeScript=env.get("VIMIX_MEDIA_NATIVE_SCRIPT");
            boolean range=request.method().equals("GET") && !request.headers().firstValue("Accept").orElse("").contains("application/json");
            String script=range && rangeScript!=null ? rangeScript : nativeScript;
            long declaredBodyBytes=request.bodyPublisher().map(HttpRequest.BodyPublisher::contentLength).orElse(-1L);
            boolean imagePromptProof=script!=null && requiredPromptStart>0 && requiredPromptStart<declaredBodyBytes
                    && Files.exists(payload) && Files.size(payload)==declaredBodyBytes;
            if(script!=null) {
                cmd=List.of(env.getOrDefault("VIMIX_PYTHON","python"),"-I",script);
                var spec=new LinkedHashMap<String,Object>();spec.put("url",uri.toString());spec.put("requestHeaders",request.headers().map());
                spec.put("bind",bind);spec.put("resolve",uri.getHost()+":"+port+":"+address(uri.getHost()));spec.put("tlsMax",env.getOrDefault("VIMIX_MEDIA_DIRECT_TLS_MAX",""));
                spec.put("output",result.toString());spec.put("headers",headers.toString());spec.put("timeoutSec",request.timeout().orElse(Duration.ofMinutes(3)).toSeconds());
                spec.put("cache",env.get("VIMIX_MEDIA_DOWNLOAD_CACHE"));spec.put("curl",env.getOrDefault("VIMIX_CURL",System.getProperty("os.name").startsWith("Windows")?"curl.exe":"curl"));
                spec.put("method",request.method());spec.put("bodyFile",Files.exists(payload)?payload.toString():null);
                if(imagePromptProof){spec.put("requiredImagePromptStart",requiredPromptStart);spec.put("requestBodyBytes",declaredBodyBytes);}
                spec.put("interfaceIndex",NetworkInterface.getByInetAddress(InetAddress.getByName(bind)).getIndex());
                if(nativeScript!=null)spec.put("nativeScript",nativeScript);
                transport=JsonMapper.builder().build().writeValueAsString(spec);
            }
            child=new ProcessBuilder(cmd).redirectOutput(stats.toFile()).redirectError(errors.toFile()).start();process.set(child);active.add(child);
            try(var input=child.getOutputStream()){input.write(transport.getBytes(StandardCharsets.UTF_8));}
            if(!child.waitFor(request.timeout().orElse(Duration.ofMinutes(3)).toSeconds()+20,TimeUnit.SECONDS)) throw new IOException("媒体直连请求超过时限");
            log.info("媒体物理出口传输 {}",Files.exists(stats)?Files.readString(stats).strip():"无统计");
            if(child.exitValue()!=0) {
                String error=Files.exists(errors)?new String(Files.readAllBytes(errors),StandardCharsets.UTF_8):"";
                error=error.replaceAll("(?i)(https?://[^\\s?]+)\\?\\S+","$1?[redacted]");
                log.warn("媒体直连传输中断 code={} detail={}",child.exitValue(),error.substring(0,Math.min(error.length(),240)));
                if(child.exitValue()==72 && nativeScript!=null && "POST".equals(request.method()))
                    throw new MediaAdapter.RejectedException("MEDIA_NOT_SUBMITTED",
                            "连接或TLS握手失败，HTTP请求尚未发出，本次未扣生成积分",true);
                if(child.exitValue()==73 && imagePromptProof && "POST".equals(request.method()))
                    throw new MediaAdapter.RejectedException("MEDIA_NOT_SUBMITTED",
                            "上传中断时图片编辑所需的提示词尚未发出，本次未扣生成积分",true);
                throw new IOException("媒体直连传输未完成，传输进程退出码="+child.exitValue());
            }
            String raw=Files.readString(headers,StandardCharsets.ISO_8859_1);int status=0;Map<String,List<String>> fields=new LinkedHashMap<>();
            for(String line:raw.split("\\r?\\n")) {
                if(line.startsWith("HTTP/")){status=Integer.parseInt(line.split(" ")[1]);fields.clear();}
                else {int colon=line.indexOf(':');if(colon>0) fields.computeIfAbsent(line.substring(0,colon).strip(),k->new ArrayList<>()).add(line.substring(colon+1).strip());}
            }
            int code=status;var responseHeaders=HttpHeaders.of(fields,(a,b)->true);
            var subscriber=handler.apply(new HttpResponse.ResponseInfo(){public int statusCode(){return code;}public HttpHeaders headers(){return responseHeaders;}public Version version(){return Version.HTTP_1_1;}});
            var demand=new AtomicLong();var cancelled=new AtomicBoolean();Object monitor=new Object();
            subscriber.onSubscribe(new Flow.Subscription(){public void request(long n){if(n<=0){cancelled.set(true);subscriber.onError(new IllegalArgumentException("无效读取数量"));}else demand.getAndUpdate(v->v>Long.MAX_VALUE-n?Long.MAX_VALUE:v+n);synchronized(monitor){monitor.notifyAll();}}public void cancel(){cancelled.set(true);synchronized(monitor){monitor.notifyAll();}}});
            try(var input=Files.newInputStream(result)) {
                byte[] buffer=new byte[65536];int n;
                while(!cancelled.get() && (n=input.read(buffer))>=0){while(demand.get()==0&&!cancelled.get())synchronized(monitor){monitor.wait(100);}if(cancelled.get())break;demand.decrementAndGet();subscriber.onNext(List.of(ByteBuffer.wrap(Arrays.copyOf(buffer,n))));}
                if(!cancelled.get()) subscriber.onComplete();
            } catch(Throwable ex){subscriber.onError(ex);}
            T body;try{body=subscriber.getBody().toCompletableFuture().get();}catch(ExecutionException e){throw new IOException("响应读取失败",e.getCause());}
            return new HttpResponse<T>(){public int statusCode(){return code;}public HttpRequest request(){return request;}public Optional<HttpResponse<T>> previousResponse(){return Optional.empty();}public HttpHeaders headers(){return responseHeaders;}public T body(){return body;}public Optional<SSLSession> sslSession(){return Optional.empty();}public URI uri(){return uri;}public Version version(){return Version.HTTP_1_1;}};
        } finally {
            if(child!=null){active.remove(child);terminate(child);}
            try(var files=Files.walk(dir)){for(Path p:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}
        }
    }
    @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest r,HttpResponse.BodyHandler<T> h){
        var process=new AtomicReference<Process>();var result=new CompletableFuture<HttpResponse<T>>();
        Thread.ofVirtual().start(()->{try{result.complete(exchange(r,h,process,-1));}catch(Throwable e){result.completeExceptionally(e);}});
        result.whenComplete((v,e)->{if(result.isCancelled()&&process.get()!=null)terminate(process.get());});return result;
    }
    @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest r,HttpResponse.BodyHandler<T> h,HttpResponse.PushPromiseHandler<T> p){return sendAsync(r,h);}
    public Optional<CookieHandler> cookieHandler(){return Optional.empty();}public Optional<Duration> connectTimeout(){return Optional.of(Duration.ofSeconds(15));}public Redirect followRedirects(){return Redirect.NEVER;}
    public Optional<ProxySelector> proxy(){return metadata.proxy();}public SSLContext sslContext(){return metadata.sslContext();}public SSLParameters sslParameters(){return metadata.sslParameters();}
    public Optional<Authenticator> authenticator(){return Optional.empty();}public Version version(){return Version.HTTP_1_1;}public Optional<Executor> executor(){return Optional.empty();}
    private static void terminate(Process process) {
        if (!process.isAlive()) return;
        process.descendants().forEach(p->{if(p.isAlive())p.destroyForcibly();});
        process.destroyForcibly();
    }
    @Override public void close(){for(var p:active)terminate(p);metadata.close();}
}
