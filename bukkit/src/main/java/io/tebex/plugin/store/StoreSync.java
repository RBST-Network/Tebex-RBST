package io.tebex.plugin.store;

import com.google.gson.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.tebex.plugin.BukkitPluginPlatform;
import io.tebex.plugin.store.Ledger.Row;
import io.tebex.sdk.obj.QueuedCommand;
import io.tebex.sdk.obj.PlayerLookupInfo;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static io.tebex.plugin.store.History.*;
import static io.tebex.plugin.store.Rules.*;

final class StoreSync {
    private final StoreManager app;
    private final Ledger db;
    private final History history;
    private final BukkitPluginPlatform platform;
    private final ScheduledExecutorService net=Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService hooks=Executors.newFixedThreadPool(2);
    private final Map<String,Long> looked=new ConcurrentHashMap<>();
    private HttpServer listener;
    private int page=1, cycle;
    volatile String health="Waiting for Tebex", hookHealth="Off";
    StoreSync(StoreManager m){
        app=m;db=m.db;platform=m.platform;history=m.history;
    }
    void start(){
        net.scheduleWithFixedDelay(this::poll,10,20,TimeUnit.SECONDS);
        String secret=System.getenv("RBST_WEBHOOK_SECRET");
        if(secret==null||secret.isEmpty())return;
        try{
            int port=Integer.parseInt(System.getenv().getOrDefault("RBST_WEBHOOK_PORT","18741"));
            listener=HttpServer.create(new InetSocketAddress("127.0.0.1",port),32);
            listener.createContext("/tebex",x->receive(x,secret));
            listener.setExecutor(hooks); listener.start(); hookHealth="Listening";
        }catch(Exception e){hookHealth="Unavailable";app.warn("Webhook",e);}
    }
    void close(){
        if(listener!=null)listener.stop(0);
        net.shutdownNow();hooks.shutdownNow();
    }
    void delivery(QueuedCommand q,String state){
        if(q.getPlayer()==null||q.getPayment()==null||q.getPayment()<=0)return;
        String uid=uuid(platform.resolveCommandPlayerId(q.getPlayer()));
        String id=String.valueOf(q.getId()),pay=String.valueOf(q.getPayment()),pid=String.valueOf(q.getPackageId());
        app.submit(()->db.write(()->{
            if(uid.isEmpty()){history.review(id,"Unresolved delivery UUID");return null;}
            Row r=db.one("delivery",id);
            if(r!=null&&(!r.owner.equals(uid)||!r.parent.equals(pay))){history.review(id,"Command ID collision");return null;}
            if(r!=null&&("Pending".equals(state)||"Dispatched".equals(r.get("state"))))return null;
            db.save(new Row("delivery",id).owner(uid).parent(pay).set("state",state).set("pid",pid));
            if("Dispatched".equals(state))app.tell(uid,"Store command processed. View /purchases.");
            return null;
        }));
    }
    void lookup(String uuid,String name){
        if(!platform.isSetup()||uuid.isEmpty()||name.isEmpty()||net.isShutdown())return;
        long now=System.currentTimeMillis();
        if(now-looked.getOrDefault(uuid,0L)<120000)return;
        if(looked.size()>10000)looked.clear();
        looked.put(uuid,now);
        net.execute(()->{
            try{
                PlayerLookupInfo result=platform.getSDK().getPlayerLookupInfo(name).get(15,TimeUnit.SECONDS);
                if(result!=null)app.submit(()->{db.write(()->{history.lookup(uuid,result);return null;});app.refreshEmpty(uuid);return null;});
            }catch(Exception e){app.warn("Player sync",e);}
        });
    }
    private long lastRequest;
    private boolean firstReport=true;
    private volatile long lastManual;
    synchronized void requestRefresh(){
        long now=System.currentTimeMillis();
        if(net.isShutdown() || now-lastManual<15000)return;
        lastManual=now;
        net.execute(()->{
            if(System.currentTimeMillis()-lastRequest<15000 || System.currentTimeMillis()<retryAfter)return;
            resume=0;
            poll(true);
        });
    }
    private void poll(){poll(false);}
    private void poll(boolean latest){
        try{
            if(!platform.isSetup()){health="Waiting for Tebex connection";return;}
            if(cycle++%15==0){
                try{
                    List<io.tebex.sdk.obj.Package> packages=platform.getSDK().getPackages().get(15,TimeUnit.SECONDS);
                    if(packages!=null&&!packages.isEmpty())app.submit(()->db.write(()->{
                        Set<String> seen=new HashSet<>();
                        for(io.tebex.sdk.obj.Package p:packages){
                            String id=String.valueOf(p.getId());
                            seen.add(id);
                            db.save(new Row("product",id).set("name",text(p.getName())).set("price",p.getPrice())
                                .set("type",p.getType()).set("disabled",p.isDisabled()).set("expiry",p.getExpiryLength()+" "+p.getExpiryPeriod()));
                        }
                        for(Row old:db.all("product"))if(!seen.contains(old.id))db.save(old.set("disabled",true));
                        return null;
                    }));
                }catch(Exception e){app.warn("Catalogue",e);}
            }
            long now=System.currentTimeMillis();
            if(now<resume || now<retryAfter || now-lastRequest<10000)return;
            lastRequest=now;
            int requested=latest||cycle%6==0?1:page;
            JsonObject response=fetch(requested);
            JsonArray data=array(response,"data");
            JsonObject meta=obj(response,"meta");
            String last=first(val(response,"last_page"),val(meta,"last_page"),val(obj(meta,"pagination"),"total_pages"));
            boolean more=data.size()>0 && (last.matches("[0-9]+")?requested<Integer.parseInt(last):
                !first(val(response,"next_page_url"),val(obj(response,"links"),"next"),val(obj(obj(meta,"pagination"),"links"),"next")).isEmpty());
            int accepted=app.worker.submit(()->db.write(()->history.importFeed(data))).get(30,TimeUnit.SECONDS);
            if(requested==page){
                page=more?page+1:1;
                if(!more)resume=System.currentTimeMillis()+120000;
            }
            String report="Page "+requested+(last.matches("[0-9]+")?"/"+last:"")+" • "+accepted+"/"+data.size()+" payments accepted";
            if(accepted<data.size()){
                health=report+" • Review skipped rows";
                app.plugin.getLogger().warning("RBST payment feed: "+health);
            }else{
                health=report;
                if(firstReport || requested==1 && more && cycle%6!=0 || requested>1 && !more)
                    app.plugin.getLogger().info("RBST payment feed: "+health);
            }
            firstReport=false;
            app.refreshEmpty("");
        }catch(Exception|LinkageError e){
            Throwable root=e;
            while(root.getCause()!=null && root.getCause()!=root)root=root.getCause();
            String detail=root instanceof FeedError?root.getMessage():root.getClass().getSimpleName();
            health="Feed unavailable: "+detail;
            retryAfter=System.currentTimeMillis()+("HTTP 429".equals(detail)?300000:60000);
            app.plugin.getLogger().warning("RBST payment feed: "+health+"; retry scheduled.");
            app.refreshEmpty("");
        }
    }
    private long resume,retryAfter;
    static final class FeedError extends IOException { FeedError(String message){super(message);} }
    static JsonObject envelope(JsonElement raw)throws IOException{
        if(raw!=null&&raw.isJsonArray()){
            JsonObject o=new JsonObject();o.add("data",raw);return o;
        }
        if(raw!=null&&raw.isJsonObject()){
            JsonObject o=raw.getAsJsonObject();
            if(o.has("data")&&o.get("data").isJsonArray())return o;
            if(o.has("payments")&&o.get("payments").isJsonArray()){o.add("data",o.get("payments"));return o;}
        }
        throw new FeedError("unexpected payment response");
    }
    private JsonObject fetch(int page) throws Exception {
        HttpURLConnection c=(HttpURLConnection)new URL("https://plugin.tebex.io/payments?paged=1&page="+page).openConnection();
        c.setInstanceFollowRedirects(false);c.setConnectTimeout(6000);c.setReadTimeout(12000);
        c.setRequestProperty("X-Tebex-Secret",platform.getPlatformConfig().getSecretKey());
        c.setRequestProperty("Accept","application/json");
        try{
            int code=c.getResponseCode();
            if(code!=200)throw new FeedError("HTTP "+code);
            try(InputStream in=c.getInputStream()){
                return envelope(JsonParser.parseString(new String(read(in,8388608),StandardCharsets.UTF_8)));
            }
        }finally{c.disconnect();}
    }
    static byte[] read(InputStream in,int max)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] b=new byte[8192];int n;
        while((n=in.read(b))!=-1){if(out.size()+n>max)throw new IOException("Body limit");out.write(b,0,n);}
        return out.toByteArray();
    }
    private void receive(HttpExchange x,String secret)throws IOException{
        int code=400;String body="{}";
        try{
            if(!"POST".equals(x.getRequestMethod())||!"/tebex".equals(x.getRequestURI().getPath())){code=405;return;}
            byte[] bytes=read(x.getRequestBody(),1048576);
            if(!signed(secret,bytes,x.getRequestHeaders().getFirst("X-Signature"))){code=403;return;}
            JsonObject e=JsonParser.parseString(new String(bytes,StandardCharsets.UTF_8)).getAsJsonObject();
            if("validation.webhook".equals(val(e,"type"))){
                JsonObject answer=new JsonObject();answer.addProperty("id",val(e,"id"));body=answer.toString();
            }else{
                app.worker.submit(()->db.write(()->{history.webhook(e);return null;})).get(12,TimeUnit.SECONDS);
            }
            code=200;
        }catch(Exception e){code=503;app.warn("Webhook",e);}
        finally{
            byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().set("Content-Type","application/json");
            try{x.sendResponseHeaders(code,bytes.length);x.getResponseBody().write(bytes);}finally{x.close();}
        }
    }
}
