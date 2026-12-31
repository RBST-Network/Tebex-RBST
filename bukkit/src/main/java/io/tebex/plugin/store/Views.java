package io.tebex.plugin.store;

import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import io.tebex.plugin.store.Ledger.Row;

final class Views {
    static final String GOLD="§x§D§0§A§6§7§A", GRAY="§7", WHITE="§f";
    static final String[] FILTERS={"All","Complete","Pending","Failed","Active","Refunded","Disputed","Ranks","Keys","Embers","Tags","Cosmetics","Bundles","Subscriptions","Gifts","Complimentary"};
    static final DateTimeFormatter DATE=DateTimeFormatter.ofPattern("MM/dd/yy HH:mm").withZone(ZoneId.of("America/New_York"));
    static String date(long n){return n<=0?"Unknown":DATE.format(Instant.ofEpochMilli(n))+" ET";}
    static class Button {
        final String icon,label,action;final String[] lines;
        Button(String icon,String label,String action,String... lines){
            this.icon=icon;this.label=label;this.action=action;this.lines=lines;
        }
    }
    static class View {
        final String title;
        boolean empty;
        String status="";
        final Map<Integer,Button> slots=new HashMap<>();
        View(String title){this.title=title;}
        void add(int i,String icon,String name,String action,String... lines){slots.put(i,new Button(icon,name,action,lines));}
        void list(List<Button> rows,int page){
            page=Math.max(0,Math.min(page,Math.max(0,(rows.size()-1)/21)));
            int first=page*21;
            for(int j=0;j<21&&first+j<rows.size();j++)slots.put(10+(j/7)*9+j%7,rows.get(first+j));
            if(rows.isEmpty())add(22,"PAPER","No entries","","§7Try another filter or refresh.");
            if(page>0)add(38,"ARROW","Previous page","prev");
            if(first+21<rows.size())add(42,"ARROW","Next page","next");
            add(40,"BOOK","Page "+(page+1)+" / "+Math.max(1,(rows.size()+20)/21),"","§7"+rows.size()+" entries");
        }
    }
    final Ledger db;final Products products;final StoreManager app;
    Views(StoreManager m){app=m;db=m.db;products=m.products;}
    static String icon(String name){
        switch(Rules.category(name)){
            case "Keys":return "TRIPWIRE_HOOK"; case "Tags":return "NAME_TAG";
            case "Embers":return "BLAZE_POWDER";case "Ranks":return "DIAMOND_CHESTPLATE";
            case "Cosmetics":return "NETHER_STAR";default:return "CHEST";
        }
    }
    static String price(Row p){return "yes".equals(p.get("manual"))?"Complimentary":p.get("currency").isEmpty()?"Unavailable":p.get("currency")+" "+p.get("amount");}
    static String sums(Map<String,BigDecimal> totals){StringJoiner s=new StringJoiner(" / ");totals.forEach((k,v)->s.add(k+" "+v.toPlainString()));return totals.isEmpty()?"No recorded spend":s.toString();}
    static boolean matches(String f,String state){return "All".equals(f)||f.equalsIgnoreCase(state)||("Disputed".equals(f)&&"Chargeback".equals(state));}
    // Page by payment rather than product or command. A bundle counts once.
    static View purchases(Ledger db,int page) throws Exception {return purchases(db,page,"Waiting for Tebex");}
    static View purchases(Ledger db,int page,String status) throws Exception {
        View v=new View("RBST • All Purchases");
        List<Row> payments=db.query("payment",null,null,22,Math.multiplyExact(page,21));
        v.add(4,"EMERALD","All Purchases","","§7Newest orders first","§7Click a purchase to inspect its buyer.");
        for(int j=0;j<Math.min(payments.size(),21);j++){
            Row p=payments.get(j);
            String buyer=Rules.uuid(p.owner);
            Row profile=buyer.isEmpty()?null:db.one("player",buyer);
            String label=profile==null?"":profile.get("name");
            if(label.isEmpty())label=buyer.isEmpty()?History.first(p.get("displayName"),"Unlinked buyer"):buyer;
            List<Row> items=db.children("item",p.id);
            String title="Product details unavailable";
            if(!items.isEmpty()){
                Row first=items.get(0);
                title=first.get("name");
                if(title.isEmpty()){
                    Row product=db.one("product",first.get("pid"));
                    title=product==null?"Package "+first.get("pid"):product.get("name");
                }
                title+=" ×"+first.get("qty");
                if(items.size()>1)title+=" + "+(items.size()-1)+" more";
            }
            v.add(10+(j/7)*9+j%7,items.isEmpty()?"PAPER":icon(title),label,
                buyer.isEmpty()?"":"account:"+buyer,WHITE+title,GRAY+date(p.stamp),
                WHITE+price(p)+" §8• §f"+p.get("state"),GRAY+p.id,
                buyer.isEmpty()?"§7No linked player UUID":GOLD+"Click to view account");
        }
        v.empty=payments.isEmpty();v.status=status;
        if(v.empty)v.add(22,"PAPER","No recorded purchases","syncfeed",GRAY+status,GOLD+"Click to check Tebex");
        v.add(36,"BARRIER","Close","close");
        v.add(37,"BOOK","Refresh","syncfeed",GRAY+status,"§7Check Tebex for the latest orders.");
        if(page>0)v.add(38,"ARROW","Previous page","prev");
        v.add(40,"PAPER","Page "+(page+1),"");
        if(payments.size()>21)v.add(42,"ARROW","Next page","next");
        v.add(44,"CHEST","My Purchases","personal");
        return v;
    }

    View build(String who,boolean staff,String route,String id,int page,int filter,boolean oldest,Set<String> access)throws Exception{
        if("purchases".equals(route)){
            if(!staff)throw new SecurityException("Staff lookup required");
            return purchases(db,page,app.sync.health);
        }
        View v=new View("RBST • "+("home".equals(route)?"Purchases":route));
        List<Button> rows=new ArrayList<>();
        String f=FILTERS[filter];
        String name=who;
        Row pl=db.one("player",who);
        if(pl!=null)name=pl.get("name");
        if("dashboard".equals(route)){
            v.add(4,"NETHER_STAR","STORE MANAGEMENT","","§7"+app.sync.health,"§7Webhooks: "+app.sync.hookHealth);
            String[] modes={"Recent","Failed","Pending","Refunded","Disputed","Subscriptions","Catalog","Review","Audit","Analytics","Attempts"};
            for(int j=0;j<modes.length;j++)v.add(j<7?10+j:19+j-7,"BOOK",modes[j],"global:"+modes[j],"§7Browse store records.");
            v.add(40,"PAPER","Account lookup","","§f/purchases <name or UUID>","§7Use UUID for ambiguous names.");
            return v;
        }
        if("global".equals(route)){
            v.add(36,"ARROW","Back","dashboard");
            if("Analytics".equals(id)){
                Map<String,BigDecimal> totals=new TreeMap<>();int paid=0,manual=0,held=0;
                for(Row p:db.all("payment")){
                    if("yes".equals(p.get("manual")))manual++;
                    else if(Rules.PAID.equals(p.get("state"))){paid++;Rules.total(totals,p.get("state"),p.get("currency"),p.get("amount"));}
                    else held++;
                }
                v.add(13,"EMERALD","Imported payments","","§7Complete: §f"+paid,"§7Complimentary: §f"+manual,"§7Other statuses: §f"+held);
                int i=19;for(Map.Entry<String,BigDecimal> e:totals.entrySet())if(i<36)v.add(i++,"GOLD_INGOT",e.getKey()+" "+e.getValue(),"","§7Gross recorded amounts.");
                return v;
            }
            String table="Audit".equals(id)?"audit":"Attempts".equals(id)?"attempt":"Review".equals(id)?"review":"Catalog".equals(id)?"product":
                "Subscriptions".equals(id)?"subscription":("Failed".equals(id)||"Pending".equals(id))?"delivery":"payment";
            for(Row r:db.all(table)){
                if(Arrays.asList("Failed","Pending","Refunded","Disputed").contains(id)&&!matches(id,r.get("state")))continue;
                String title=History.first(r.get("action"),r.get("name"),r.get("reason"),r.get("state"),id);
                rows.add(new Button("PAPER",title,r.owner.isEmpty()?"":"account:"+r.owner,"§7"+date(r.stamp),
                    WHITE+r.owner,GRAY+History.first(r.get("reason"),r.get("op"),r.get("pid"),r.get("type")),
                    GRAY+History.first(r.get("actor"),r.parent,r.id)));
            }
            v.list(rows,page);return v;
        }
        v.add(36,"ARROW","home".equals(route)?"Close":"Back","home".equals(route)?"close":"home");
        if("detail".equals(route)){
            Row i=db.one("item",id);
            if(i==null||!i.owner.equals(who))throw new StoreManager.Refusal("This product moved. Refresh.");
            Row p=db.one("payment",i.parent);
            String nameOfItem=products.title(i);
            String legacy=Rules.legacy(nameOfItem);
            v.add(4,icon(nameOfItem),nameOfItem,"","§7Quantity: §f"+i.get("qty"),GRAY+date(i.stamp),
                "§7Order: §f"+(who.equals(p.owner)?price(p):"Gift or transfer"),
                "§7Payment: §f"+p.get("state"),"§7Delivery: §f"+products.delivery(i),
                "§7Expires: §f"+(products.expires(i)>0?date(products.expires(i)):"See product terms"),
                legacy.isEmpty()?"":GRAY+"Legacy suggestion: "+legacy,staff?"§8Item "+i.id:"§8Support ID "+i.id.substring(0,8));
            v.add(22,"BOOK","Purchase support","","§7Open a private RBST billing ticket.","§7Include your support ID, never card data.");
            if(staff){
                String[] actions={"verify","redeliver","revoke","extend","transfer","notes"};
                for(int k=0;k<actions.length;k++)if(access.contains(actions[k]))
                    v.add(10+k,"PAPER",actions[k],"change:"+actions[k]+":"+id,"§7Requires confirmation and a reason.");
                v.add(31,"BOOK","Order reference","","§7"+p.id,"§7Product "+i.get("pid"),"§7Owner "+who);
            }
            return v;
        }
        if("catalog".equals(route)){
            for(Row p:db.all("product")){
                if(!"false".equals(p.get("disabled")))continue;
                boolean mapped=!products.rule(p.id).isEmpty();
                rows.add(new Button(icon(p.get("name")),p.get("name"),mapped?"change:grant:"+p.id:"",
                    "§7Package "+p.id,"§7"+p.get("type")+" • "+p.get("expiry"),"§7List price: "+p.get("price"),
                    mapped?GOLD+"Issue one complimentary unit":"§cReview delivery mapping first"));
            }
        }else if("audit".equals(route)){
            for(Row a:db.owned("audit",who))rows.add(new Button("PAPER",a.get("action"),"",GRAY+date(a.stamp),WHITE+a.get("reason"),GRAY+a.get("actor")));
        }else{
            List<Row> orders=db.owned("payment",who);
            Map<String,BigDecimal> totals=new TreeMap<>();
            for(Row p:orders)if(!"yes".equals(p.get("manual")))Rules.total(totals,p.get("state"),p.get("currency"),p.get("amount"));
            String first=orders.isEmpty()?"Unknown":date(orders.get(orders.size()-1).stamp);
            String last=orders.isEmpty()?"Unknown":date(orders.get(0).stamp);
            v.add(4,"EMERALD",name+" • "+orders.size()+" orders","","§7Recorded spend",WHITE+sums(totals),"§7First: "+first,"§7Latest: "+last,"§8History may be incomplete during sync.");
            v.add(0,"HOPPER","Filter • "+f,"filter",GOLD+"Click to cycle");
            v.add(8,"CLOCK",oldest?"Oldest first":"Newest first","sort");
            if(!staff)v.add(41,"CHEST","My Event Rewards","prizes",GRAY+"Complimentary • excluded from spend");
            v.add(37,"BOOK","Refresh","refresh","§7Check Tebex and reopen to see updates.");
            v.add(43,"PAPER","Orders / Products","orders");
            if(staff)v.add(1,"ARROW","All Purchases","purchases");
            if(staff&&access.contains("grant"))v.add(44,"GOLD_INGOT","Create grant","catalog");
            if(staff&&access.contains("history"))v.add(35,"BOOK","Account audit","audit");
            if(staff&&access.contains("notes"))v.add(34,"PAPER","Add note","change:notes:account");
            if("orders".equals(route)){
                for(Row p:orders)if(matches(f,p.get("state")))rows.add(new Button("PAPER",price(p),"",GRAY+date(p.stamp),
                    WHITE+p.get("state"),"§7Products: "+db.children("item",p.id).size(),staff?GRAY+p.id:"§8Support ID "+Rules.key(p.id).substring(0,8)));
            }else{
                Set<String> shown=new HashSet<>();
                for(Row i:db.owned("item",who)){
                    Row p=db.one("payment",i.parent);if(p==null)continue;
                    shown.add(p.id);
                    String title=products.title(i),delivery=products.delivery(i);
                    boolean gift=!p.owner.equals(who);
                    if(!matches(f,p.get("state"))&&!f.equals(delivery)&&!f.equals(Rules.category(title))
                        &&!("Gifts".equals(f)&&gift)&&!("Active".equals(f)&&products.active(i)&&"yes".equals(i.get("managed"))))continue;
                    rows.add(new Button(icon(title),title+" ×"+i.get("qty"),"detail:"+i.id,GRAY+date(i.stamp),
                        WHITE+(gift?"Gift or transfer":p.get("state")),"§7Delivery: §f"+delivery,
                        "yes".equals(i.get("revoked"))?"§cRevoked":GOLD+"Click for details"));
                }
                for(Row p:orders)if(!shown.contains(p.id)&&matches(f,p.get("state")))
                    rows.add(new Button("PAPER","Order • "+price(p),"",GRAY+date(p.stamp),WHITE+p.get("state"),"§7Product details unavailable or transferred."));
                for(Row d:db.owned("delivery",who)){
                    Row link=db.one("number",d.parent);
                    if(link!=null&&shown.contains(link.parent))continue;
                    if(!matches(f,d.get("state")))continue;
                    Row prod=db.one("product",d.get("pid"));
                    rows.add(new Button("CHEST",prod==null?"Delivery event":prod.get("name"),"",GRAY+date(d.stamp),
                        "§7Command: "+d.get("state"),"§8Not counted as a payment."));
                }
                if("All".equals(f)||"Subscriptions".equals(f))for(Row r:db.owned("subscription",who))
                    rows.add(new Button("CLOCK","Subscription","","§7"+r.get("state"),"§7Next: "+r.get("next")));
            }
        }
        v.empty=rows.isEmpty()&&"home".equals(route)&&filter==0;
        if(oldest)Collections.reverse(rows);
        v.list(rows,page);return v;
    }
}
