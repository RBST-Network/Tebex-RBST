package io.tebex.plugin.store;

import io.tebex.plugin.BukkitPluginPlatform;
import io.tebex.plugin.TebexBukkitPlugin;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static io.tebex.plugin.store.Views.*;

public final class StoreManager implements Listener, CommandExecutor, AutoCloseable {
    final TebexBukkitPlugin plugin;
    final BukkitPluginPlatform platform;
    final Ledger db;
    final Products products;
    final History history;
    final StoreSync sync;
    final Views views;
    final boolean hasLP;
    volatile boolean running=true,ready;
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Map<UUID,Menu> active=new HashMap<>();
    private final Map<UUID,Request> pending=new HashMap<>();
    private final Map<UUID,Long> cooldown=new HashMap<>();
    private final Map<UUID,UUID> latest=new HashMap<>();
    static final String STAFF="rbst.store.staff.";
    static final class Refusal extends RuntimeException { Refusal(String s){super(s);} }
    public StoreManager(TebexBukkitPlugin plugin,BukkitPluginPlatform platform){
        this.plugin=plugin;this.platform=platform;
        Map<String,String> env=System.getenv();
        String url=env.getOrDefault("RBST_STORE_JDBC","jdbc:sqlite:"+new File(plugin.getDataFolder(),"rbst-store.db").getAbsolutePath());
        if(url.startsWith("jdbc:mysql:"))url="jdbc:mariadb:"+url.substring("jdbc:mysql:".length());
        db=new Ledger(url,env.getOrDefault("RBST_STORE_USER",""),env.getOrDefault("RBST_STORE_PASSWORD",""));
        hasLP=Bukkit.getPluginManager().isPluginEnabled("LuckPerms");
        products=new Products(this);history=new History(db);sync=new StoreSync(this);views=new Views(this);
    }
    public void start(){
        plugin.registerEvents(this);
        for(String label:Arrays.asList("storeadmin","purchases","recoverpurchases")){
            PluginCommand c=plugin.getCommand(label);
            c.setExecutor(this);c.setTabCompleter((sender,cmd,alias,args)->Collections.emptyList());
        }
        worker.execute(()->{
            try{products.load();db.connect();ready=true;sync.start();}
            catch(Exception e){warn("Startup",e);}
        });
        platform.setDeliveryObserver(sync::delivery);
        for(Player p:Bukkit.getOnlinePlayers())identify(p);
    }
    void warn(String part,Throwable e){plugin.getLogger().warning("RBST "+part+" failed ("+e.getClass().getSimpleName()+"). Check /storeadmin.");}
    void submit(Ledger.Work<?> w){
        if(running)worker.execute(()->{try{db.connect();w.run();}catch(Exception e){warn("Ledger",e);}});
    }
    void main(Runnable task){if(running&&plugin.isEnabled())Bukkit.getScheduler().runTask(plugin,task);}
    void tell(String who,String message){
        main(()->{Player p=Bukkit.getPlayer(UUID.fromString(who));if(p!=null)p.sendMessage(GOLD+"STORE §8» §f"+message);});
    }
    boolean command(String cmd)throws Exception{
        Future<Boolean> f=Bukkit.getScheduler().callSyncMethod(plugin,()->running&&Bukkit.dispatchCommand(Bukkit.getConsoleSender(),cmd));
        try{return f.get(10,TimeUnit.SECONDS);}finally{f.cancel(false);}
    }
    /** Trusted in-process callers only. No raw payment IDs, billing details or staff notes. */
    public CompletableFuture<List<Map<String,String>>> historyFor(UUID player){
        CompletableFuture<List<Map<String,String>>> result=new CompletableFuture<>();
        if(!ready||!running){result.completeExceptionally(new IllegalStateException("History not ready"));return result;}
        worker.execute(()->{
            try{
                db.connect();
                List<Map<String,String>> records=new ArrayList<>();
                for(Ledger.Row r:db.owned("item",player.toString())){
                    Map<String,String> item=new LinkedHashMap<>();
                    item.put("product",products.title(r));item.put("quantity",r.get("qty"));
                    item.put("support",r.id.substring(0,8));item.put("delivery",products.delivery(r));
                    item.put("payment",db.one("payment",r.parent).get("state"));item.put("time",Long.toString(r.stamp));
                    records.add(Collections.unmodifiableMap(item));
                }
                result.complete(Collections.unmodifiableList(records));
            }catch(Exception e){result.completeExceptionally(new IllegalStateException("History unavailable"));}
        });
        return result;
    }
    @Override public void close(){
        if(!running)return;
        running=false;platform.setDeliveryObserver(null);
        sync.close();pending.clear();
        for(Player p:Bukkit.getOnlinePlayers())if(active.containsKey(p.getUniqueId()))p.closeInventory();
        active.clear();
        worker.execute(()->{try{db.close();}catch(Exception e){warn("Close",e);}});
        worker.shutdown();
    }
    private void identify(Player p){
        String name=p.getName(),id=p.getUniqueId().toString();
        submit(()->db.write(()->{db.identity(id,name);return null;}));
    }
    @EventHandler public void joined(PlayerJoinEvent e){identify(e.getPlayer());}
    @EventHandler public void quit(PlayerQuitEvent e){
        UUID id=e.getPlayer().getUniqueId();active.remove(id);pending.remove(id);latest.remove(id);cooldown.remove(id);
    }
    private static boolean has(Player p,String a){return p.hasPermission(STAFF+a);}
    private boolean may(Player p,Page q){
        if(q.route.equals("purchases"))return q.staff && has(p,"lookup");
        if(q.route.equals("dashboard")||q.route.equals("global")){
            if(!has(p,"admin"))return false;
            if(q.id.equals("Audit")||q.id.equals("Attempts"))return has(p,"audit")&&has(p,"lookup");
            if(q.id.equals("Analytics"))return has(p,"analytics");
            return has(p,"lookup");
        }
        if(q.staff){
            if(!has(p,"lookup"))return false;
            if(q.route.equals("catalog"))return has(p,"grant");
            if(q.route.equals("audit"))return has(p,"history");
            return true;
        }
        return q.who.equals(p.getUniqueId().toString())&&p.hasPermission("rbst.store.purchases");
    }
    static final class Page {
        final String who,route,id;final boolean staff,oldest;final int page,filter;
        Page(String who,boolean staff,String route,String id,int page,int filter,boolean oldest){
            this.who=who;this.staff=staff;this.route=route;this.id=id;this.page=page;this.filter=filter;this.oldest=oldest;
        }
        static Page purchases(String viewer,boolean lookup){
            return lookup ? new Page("",true,"purchases","",0,0,false)
                : new Page(viewer,false,"home","",0,0,false);
        }
        Page go(String next,String ref){return new Page(who,staff,next,ref,0,0,false);}
        Page adjust(int delta,int filter,boolean oldest){return new Page(who,staff,route,id,Math.max(0,page+delta),filter,oldest);}
    }
    static final class Menu implements InventoryHolder {
        final UUID viewer;final Page q;final View v;final Inventory inv;
        Menu(UUID viewer,Page q,View v){
            this.viewer=viewer;this.q=q;this.v=v;
            inv=Bukkit.createInventory(this,45,v.title);
            v.slots.forEach((i,b)->{
                Material mat=Material.getMaterial(b.icon);
                if(mat==null&&"CLOCK".equals(b.icon))mat=Material.getMaterial("WATCH");
                ItemStack stack=new ItemStack(mat==null?Material.PAPER:mat);
                ItemMeta meta=stack.getItemMeta();
                meta.setDisplayName(GOLD+"§l"+b.label);meta.setLore(Arrays.asList(b.lines));
                stack.setItemMeta(meta);inv.setItem(i,stack);
            });
        }
        public Inventory getInventory(){return inv;}
    }
    private <T> void async(Player p,Ledger.Work<T> work,Consumer<T> done){
        worker.execute(()->{
            try{db.connect();T v=work.run();main(()->{if(p.isOnline())done.accept(v);});}
            catch(Refusal e){main(()->p.sendMessage("§c"+e.getMessage()));}
            catch(Exception|LinkageError e){warn("Action",e);main(()->p.sendMessage("§cStore action unavailable. Check the audit before retrying."));}
        });
    }
    void refreshEmpty(String who){
        main(()->{
            for(Menu menu:new ArrayList<>(active.values())){
                Page page=menu.q;
                if(!menu.v.empty || !(page.route.equals("purchases") || page.route.equals("home")))continue;
                if(!who.isEmpty() && !who.equals(page.who))continue;
                Player p=Bukkit.getPlayer(menu.viewer);
                if(p!=null && may(p,page))open(p,page,menu);
            }
        });
    }
    private void open(Player p,Page q){open(p,q,null);}
    private void open(Player p,Page q,Menu expected){
        if(!may(p,q)){p.sendMessage("§cAccess denied.");return;}
        UUID viewer=p.getUniqueId(),ticket=UUID.randomUUID();latest.put(viewer,ticket);
        Set<String> access=new HashSet<>();
        for(String a:"verify redeliver revoke extend transfer notes history grant".split(" "))if(has(p,a))access.add(a);
        async(p,()->views.build(q.who,q.staff,q.route,q.id,q.page,q.filter,q.oldest,access),v->{
            if(expected!=null && (active.get(viewer)!=expected || (v.empty && expected.v.status.equals(v.status))))return;
            if(ticket.equals(latest.get(viewer))&&may(p,q)){
                Menu m=new Menu(viewer,q,v);
                if(p.openInventory(m.inv)!=null)active.put(viewer,m);
            }
        });
    }
    private void account(Player p,String target,boolean staff){
        if(staff&&!has(p,"lookup")){p.sendMessage("§cAccess denied.");return;}
        Player live=Bukkit.getPlayerExact(target);
        String ref=live==null?target:live.getUniqueId().toString();
        async(p,()->db.resolve(ref),who->{
            if(who.isEmpty()){p.sendMessage("§cUnknown or ambiguous account. Use the player's UUID.");return;}
            Page q=new Page(who,staff,"home","",0,0,false);
            if(may(p,q)){open(p,q);refresh(who);}
        });
    }
    void refresh(String u){
        submit(()->{Ledger.Row row=db.one("player",u);sync.lookup(u,row==null?u:row.get("name"));return null;});
    }
    @EventHandler public void closed(InventoryCloseEvent e){
        if(e.getInventory().getHolder() instanceof Menu)
            active.remove(e.getPlayer().getUniqueId(),(Menu)e.getInventory().getHolder());
    }
    @EventHandler(priority=EventPriority.HIGHEST)
    public void drag(InventoryDragEvent e){if(e.getInventory().getHolder() instanceof Menu)e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST)
    public void click(InventoryClickEvent e){
        if(!(e.getInventory().getHolder() instanceof Menu))return;
        e.setCancelled(true);
        Menu m=(Menu)e.getInventory().getHolder();
        Button b=m.v.slots.get(e.getRawSlot());
        if(b==null||b.action.isEmpty()||!(e.getWhoClicked() instanceof Player))return;
        Player p=(Player)e.getWhoClicked();
        if(!p.getUniqueId().equals(m.viewer)||!may(p,m.q))return;
        main(()->{
            if(!p.isOnline()||!may(p,m.q)||active.get(p.getUniqueId())!=m)return;
            p.closeInventory();route(p,m.q,b.action);
        });
    }
    void route(Player p,Page q,String action){
        String[] a=action.split(":",3);
        switch(a[0]){
            case "close":return;
            case "personal":account(p,p.getUniqueId().toString(),false);return;
            case "prizes":p.performCommand("rbstsupporttickets:eventrewards");return;
            case "syncfeed":if(has(p,"lookup"))sync.requestRefresh();open(p,q.adjust(-q.page,q.filter,q.oldest));return;
            case "purchases":open(p,Page.purchases(p.getUniqueId().toString(),has(p,"lookup")));return;
            case "account":account(p,a[1],true);return;
            case "next":open(p,q.adjust(1,q.filter,q.oldest));return;
            case "prev":open(p,q.adjust(-1,q.filter,q.oldest));return;
            case "sort":open(p,q.adjust(-q.page,q.filter,!q.oldest));return;
            case "filter":open(p,q.adjust(-q.page,(q.filter+1)%FILTERS.length,q.oldest));return;
            case "refresh":refresh(q.who);open(p,q);return;
            case "orders":open(p,q.go("orders".equals(q.route)?"home":"orders",""));return;
            case "change":if(q.staff)prompt(p,q.who,a[1],a[2]);return;
            default:open(p,q.go(a[0],a.length>1?a[1]:""));
        }
    }
    static final class Request {
        final String who,op,id,key=UUID.randomUUID().toString(); final long created=System.currentTimeMillis();
        Request(String who,String op,String id){this.who=who;this.op=op;this.id=id;}
    }
    void prompt(Player p,String who,String op,String id){
        if(!has(p,"lookup")||!has(p,op)){p.sendMessage("§cAccess denied.");return;}
        Request r=new Request(who,op,id);pending.put(p.getUniqueId(),r);
        String arg="transfer".equals(op)?"<destination UUID> ":"extend".equals(op)?"<days> ":"";
        p.sendMessage(GOLD+"Confirm "+op+" §f"+id+" §7for "+who+" within 60 seconds");
        p.sendMessage("§f/storeadmin confirm "+r.key.substring(0,8)+" "+arg+"<reason>");
    }
    void confirm(Player p,String[] args){
        UUID actor=p.getUniqueId();Request r=pending.remove(actor);
        if(r==null||args.length<3||System.currentTimeMillis()-r.created>60000||!r.key.startsWith(args[1])||args[1].length()!=8
            ||!has(p,"lookup")||!has(p,r.op)){p.sendMessage("§cInvalid or expired request.");return;}
        int pos=2;String value="";
        if(r.op.equals("transfer")||r.op.equals("extend")){
            if(args.length<4){p.sendMessage("§cMissing reason.");return;}
            value=args[pos++];if(r.op.equals("transfer"))value=Rules.uuid(value);
        }
        String reason=Rules.text(String.join(" ",Arrays.copyOfRange(args,pos,args.length)));
        String argument=value;
        async(p,()->products.change(actor.toString(),r.who,r.op.equals("notes")?"note":r.op,r.id,argument,reason,r.key),
            answer->{p.sendMessage(GOLD+answer);account(p,r.who,true);});
    }
    public boolean onCommand(CommandSender sender,Command cmd,String label,String[] args){
        if(!ready||!running){sender.sendMessage("Store history unavailable. Check startup logs.");return true;}
        if(!(sender instanceof Player)){
            if(sender instanceof ConsoleCommandSender&&cmd.getName().equals("storeadmin")&&args.length==2&&args[0].equals("import")&&args[1].equals("confirm")){
                submit(()->db.write(()->{
                    int n=history.load(new File(plugin.getDataFolder(),"history.tsv"));
                    db.audit("console","","","import",n+" rows");
                    plugin.getLogger().info("Processed "+n+" history rows.");return null;
                }));
            }else sender.sendMessage("In-game menu. Console import: storeadmin import confirm");
            return true;
        }
        Player p=(Player)sender;UUID id=p.getUniqueId();long now=System.currentTimeMillis();
        if(now-cooldown.getOrDefault(id,0L)<600)return true;cooldown.put(id,now);
        switch(cmd.getName()){
            case "purchases":
                if(args.length>0)account(p,args[0],true);
                else {
                    Page entry=Page.purchases(id.toString(),has(p,"lookup"));
                    open(p,entry);
                    if(!entry.staff&&may(p,entry))refresh(entry.who);
                }
                break;
            case "recoverpurchases":
                if(!p.hasPermission("rbst.store.recover")){p.sendMessage("§cAccess denied.");break;}
                async(p,()->products.recover(id.toString(),id.toString()),answer->p.sendMessage(GOLD+answer));break;
            case "storeadmin":
                if(args.length>0&&"confirm".equalsIgnoreCase(args[0]))confirm(p,args);
                else open(p,new Page("",true,"dashboard","",0,0,false));break;
            default:break;
        }
        return true;
    }
}
