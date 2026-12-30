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
                if(result!=null)app.submit(()->db.write(()->{history.lookup(uuid,result);return null;}));
            }catch(Exception e){app.warn("Player sync",e);}
        });
    }
    private void poll(){
        try{
            if(!platform.isSetup()){health="Waiting for secret";return;}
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
            if(System.currentTimeMillis()<resume)return;
            int requested=cycle%6==0?1:page;
            JsonObject response=fetch(requested);
            JsonArray data=array(response,"data");
            if(!response.has("data")||!response.get("data").isJsonArray())throw new IOException("Unexpected feed");
            JsonObject meta=obj(response,"meta");
            String last=first(val(response,"last_page"),val(meta,"last_page"),val(obj(meta,"pagination"),"total_pages"));
            boolean more=data.size()>0 && (last.matches("[0-9]+")?requested<Integer.parseInt(last):
                !first(val(response,"next_page_url"),val(obj(response,"links"),"next"),val(obj(obj(meta,"pagination"),"links"),"next")).isEmpty());
            app.worker.submit(()->db.write(()->{
                for(JsonElement e:data)if(e.isJsonObject())history.parse(e.getAsJsonObject(),"",0);
                return null;
            })).get(30,TimeUnit.SECONDS);
            if(requested==page){
                page=more?page+1:1;
                if(!more)resume=System.currentTimeMillis()+120000;
            }
            health="Page "+requested+" synced "+java.time.Instant.now().toString().substring(11,19)+" UTC";
        }catch(Exception e){
            health="Feed unavailable - cached data";
            resume=System.currentTimeMillis()+300000;app.warn("Payment feed",e);
        }
    }
    private long resume;
    private JsonObject fetch(int page) throws Exception {
        HttpURLConnection c=(HttpURLConnection)new URL("https://plugin.tebex.io/payments?paged=1&page="+page).openConnection();
        c.setInstanceFollowRedirects(false);c.setConnectTimeout(6000);c.setReadTimeout(12000);
        c.setRequestProperty("X-Tebex-Secret",platform.getPlatformConfig().getSecretKey());
        c.setRequestProperty("Accept","application/json");
        try{
            if(c.getResponseCode()!=200)throw new IOException("Feed unavailable");
            try(InputStream in=c.getInputStream()){
                return JsonParser.parseString(new String(read(in,8388608),StandardCharsets.UTF_8)).getAsJsonObject();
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
