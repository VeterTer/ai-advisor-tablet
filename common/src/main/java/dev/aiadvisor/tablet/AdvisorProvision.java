package dev.aiadvisor.tablet;

import com.google.gson.*;
import com.sun.net.httpserver.*;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;
import static java.nio.charset.StandardCharsets.UTF_8;

final class AdvisorProvision implements AutoCloseable {
    @FunctionalInterface interface Validator {boolean accept(String token,String key,String provider,String endpoint);}
    private static final Logger LOG=Logger.getLogger("AI Advisor Tablet");
    private final HttpsServer server;
    private final ExecutorService workers;
    private final String url;
    private AdvisorProvision(HttpsServer server,ExecutorService workers,String url) {
        this.server=server;this.workers=workers;this.url=url;
    }
    String url(){return url;}
    static AdvisorProvision fromEnvironment(Validator validator) {
        String advertise=System.getenv("AI_ADVISOR_PROVISION_URL");
        if(advertise==null||advertise.isBlank())return null;
        try {
            URI uri=URI.create(advertise);
            if(!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null
                ||uri.getQuery()!=null||uri.getFragment()!=null||!"/v1/key".equals(uri.getPath()))throw new IllegalArgumentException();
            String listen=Objects.toString(System.getenv("AI_ADVISOR_PROVISION_BIND"),"127.0.0.1");
            int port=Integer.parseInt(Objects.toString(System.getenv("AI_ADVISOR_PROVISION_PORT"),"8443"));
            char[] password=Objects.requireNonNull(System.getenv("AI_ADVISOR_TLS_PASSWORD")).toCharArray();
            SSLContext tls;
            try {
                KeyStore ks=KeyStore.getInstance("PKCS12");
                try(var is=Files.newInputStream(Path.of(Objects.requireNonNull(System.getenv("AI_ADVISOR_TLS_PKCS12"))))){ks.load(is,password);}
                KeyManagerFactory kf=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                kf.init(ks,password);
                tls=SSLContext.getInstance("TLS");
                tls.init(kf.getKeyManagers(),null,null);
            }finally{Arrays.fill(password,'\0');}
            HttpsServer https=HttpsServer.create(new InetSocketAddress(listen,port),16);
            https.setHttpsConfigurator(new HttpsConfigurator(tls){
                @Override public void configure(HttpsParameters p) {
                    SSLParameters flags=getSSLContext().getDefaultSSLParameters();
                    flags.setProtocols(new String[]{"TLSv1.3","TLSv1.2"});
                    p.setSSLParameters(flags);
                }
            });
            var executor=new ThreadPoolExecutor(2,4,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(16),r->{
                Thread t=new Thread(r,"advisor-https");t.setDaemon(true);return t;
            });
            https.setExecutor(executor);
            https.createContext("/v1/key",e->process(e,validator));
            https.start();
            return new AdvisorProvision(https,executor,uri.toASCIIString());
        }catch(Exception|LinkageError ex){LOG.warning("Advisor HTTPS key provisioning is disabled: invalid TLS or bind configuration");return null;}
    }
    private static void process(HttpExchange exchange,Validator validator) {
        try(exchange) {
            exchange.getResponseHeaders().set("Cache-Control","no-store");
            String content=Objects.toString(exchange.getRequestHeaders().getFirst("Content-Type"),"");
            if(!"/v1/key".equals(exchange.getRequestURI().getPath())||exchange.getRequestURI().getQuery()!=null){
                exchange.sendResponseHeaders(404,-1);return;
            }
            if(!"POST".equals(exchange.getRequestMethod())||!content.toLowerCase(Locale.ROOT).startsWith("application/json")){
                exchange.sendResponseHeaders(405,-1);return;
            }
            byte[] body=exchange.getRequestBody().readNBytes(5001);
            if(body.length>5000){exchange.sendResponseHeaders(413,-1);return;}
            boolean ok=false;
            try{
                JsonObject j=JsonParser.parseString(new String(body,UTF_8)).getAsJsonObject();
                ok=validator.accept(value(j,"token",100),value(j,"key",2048),value(j,"provider",20),value(j,"endpoint",400));
            }catch(RuntimeException ignored){}finally{Arrays.fill(body,(byte)0);}
            exchange.sendResponseHeaders(ok?204:403,-1);
        } catch(IOException ignored){}
    }
    private static String value(JsonObject j,String name,int limit) {
        var field=j.get(name);
        if(field==null||!field.isJsonPrimitive()||!field.getAsJsonPrimitive().isString())throw new IllegalArgumentException();
        String s=field.getAsString();
        if(s.length()>limit)throw new IllegalArgumentException();
        return s;
    }
    @Override public void close() {server.stop(0);workers.shutdownNow();}
}
