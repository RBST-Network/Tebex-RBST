package io.tebex.plugin.store;

import com.google.gson.*;
import io.tebex.sdk.obj.PlayerLookupInfo;
import io.tebex.plugin.store.Ledger.Row;
import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import static io.tebex.plugin.store.Rules.*;

/** Whitelist fields at ingress. Never store raw API responses, emails or command text. */
final class History {
    private final Ledger db;
    History(Ledger db){this.db=db;}
    static String val(JsonObject o,String k){
        JsonElement e=o.get(k);return e!=null && e.isJsonPrimitive()?text(e.getAsString()):"";
    }
    static JsonObject obj(JsonObject o,String k){
        JsonElement e=o.get(k);return e!=null&&e.isJsonObject()?e.getAsJsonObject():new JsonObject();
    }
    static JsonArray array(JsonObject o,String k){
        JsonElement e=o.get(k);return e!=null&&e.isJsonArray()?e.getAsJsonArray():new JsonArray();
    }
    static boolean absent(JsonObject o,String k){return !o.has(k)||o.get(k).isJsonNull();}
    static String first(String... args){for(String s:args)if(!s.isEmpty())return s;return "";}
    static String identity(JsonObject u){return first(uuid(val(u,"uuid")),uuid(val(u,"id")),uuid(val(u,"meta")));}
    static String txn(JsonObject o){return first(val(o,"transaction_id"),val(o,"txn_id"),val(o,"transaction"));}
    void review(String ref,String why) throws Exception {
        db.save(new Row("review",key(ref+":"+why)).parent(ref.length()<=120?ref:"").set("reason",why));
    }
    Row payment(String tx,String owner,long time,String amount,String currency,String state,String source,long eventTime) throws Exception {
        if(!ID.matcher(tx).matches()){review(key(tx),"Invalid payment identifier");return null;}
        Row r=db.one("payment",tx);
        if(r==null)r=new Row("payment",tx);
        if(!owner.isEmpty()&&!r.owner.isEmpty()&&!r.owner.equals(owner)){
            review(tx,"Conflicting buyer UUID");return null;
        }
        if(!owner.isEmpty())r.owner(owner);
        if(time>0)r.at(time).set("dated",1);
        if(amount.matches("[0-9]{1,12}(\\.[0-9]{1,8})?") && currency.matches("[A-Z]{3}"))
            r.set("amount",amount).set("currency",currency);
        // Polling must never clear a refund or dispute hold.
        boolean held=Arrays.asList("Refunded","Chargeback","Disputed","Refund pending").contains(r.get("state"));
        if(eventTime>0 && eventTime<r.number("event"))return r;
        if(eventTime>0 || r.get("state").isEmpty() || (!held && !"Review".equals(state)) ||
            "Refunded".equals(state)||"Chargeback".equals(state)){
            if(!"Refunded".equals(r.get("state")) || "Refunded".equals(state))
                r.set("state",state).set("source",source);
            if(eventTime>0)r.set("event",eventTime);
        }
        if(!"import".equals(source)&&"Complete".equals(state))r.set("confirmed",System.currentTimeMillis());
        db.save(r);
        return r;
    }
    void line(Row pay,String recipient,String pid,String title,int qty,String line) throws Exception {
        if(pay==null||recipient.isEmpty()||!pid.matches("[1-9][0-9]{0,9}")||qty<1||qty>100000){
            if(pay!=null)review(pay.id,"Missing recipient or package data");
            return;
        }
        String id=key(pay.id+":"+pid+":"+line);
        Row r=db.one("item",id);
        if(r==null)r=new Row("item",id).owner(recipient).parent(pay.id).at(pay.stamp).set("original",recipient);
        if(!recipient.equals(r.get("original"))){review(pay.id,"Conflicting recipient");return;}
        if(!title.isEmpty())r.set("name",text(title));
        db.save(r.set("pid",pid).set("qty",qty));
    }
    void lookup(String expected,PlayerLookupInfo result) throws Exception {
        if(result==null)return;
        String id=first(uuid(result.player.id),uuid(result.player.meta));
        if(!expected.equals(id)){review(expected,"Lookup could not verify UUID");return;}
        for(PlayerLookupInfo.Payment p:result.payments)
            payment(p.txnId,id,date(Long.toString(p.time)),java.math.BigDecimal.valueOf(p.price).toPlainString(),
                p.currency,status(String.valueOf(p.status)),"lookup",0);
    }
    // The Plugin API list uses id. A webhook's top-level id identifies
    // the event, not its payment, so apply this fallback only to feed rows.
    int importFeed(JsonArray rows) throws Exception {
        int accepted=0;
        for(JsonElement e:rows){
            if(!e.isJsonObject())continue;
            JsonObject p=e.getAsJsonObject();
            if(txn(p).isEmpty()){
                String id=val(p,"id");
                if(!ID.matcher(id).matches() || "0".equals(id) || id.startsWith("manual:")){
                    review(key(id),"Missing transaction ID");continue;
                }
                if(id.matches("[1-9][0-9]*")){
                    Row link=db.one("number",id);
                    if(link!=null)id=link.parent;
                }
                p=p.deepCopy();
                p.addProperty("transaction_id",id);
            }
            if(parse(p,"",0)!=null)accepted++;
        }
        return accepted;
    }
    Row parse(JsonObject p,String event,long eventTime) throws Exception {
        String tx=txn(p);
        if(tx.isEmpty()){review(key(val(p,"id")),"Missing transaction ID");return null;}
        JsonObject customer=obj(p,"customer"), user=obj(p,"player");
        String owner=first(identity(obj(customer,"username")),identity(user),identity(obj(p,"username")),uuid(val(p,"uuid")),uuid(val(p,"player_uuid")));
        String st=status(first(val(obj(p,"status"),"id"),val(obj(p,"status"),"description"),val(p,"status")));
        switch(event){
            case "payment.refunded":st="Refunded";break;
            case "payment.declined":st="Declined";break;
            case "payment.dispute.opened":st="Disputed";break;
            case "payment.dispute.lost":st="Chargeback";break;
            case "payment.dispute.won":st="Complete";break;
            case "payment.dispute.closed":if("Complete".equals(st))st="Review";break;
            case "payment.completed":if("Review".equals(st))st="Complete";break;
            default:break;
        }
        JsonObject price=p.has("price_paid")?obj(p,"price_paid"):obj(p,"price");
        String amount=first(val(price,"amount"),val(p,"amount"),val(p,"price"));
        String unit=first(val(price,"currency"),val(obj(p,"currency"),"iso_4217"),val(p,"currency"));
        Row pay=payment(tx,owner,date(first(val(p,"created_at"),val(p,"date"),val(p,"time"))),amount,unit,st,
            event.isEmpty()?"api":event,eventTime);
        if(pay==null)return null;
        String name=first(val(user,"name"),val(user,"username"),val(obj(customer,"username"),"username"),val(obj(p,"username"),"name"));
        if(pay.owner.isEmpty()){
            // A display name is useful to billing staff but is never proof of ownership.
            if(name.matches("[.a-zA-Z0-9_ -]{1,32}"))db.save(pay.set("displayName",name));
            review(tx,"Missing buyer UUID");
        }else {
            if(name.matches("[.a-zA-Z0-9_ -]{1,32}")){
                db.save(new Row("alias",key(name.toLowerCase(Locale.ROOT)+":"+pay.owner))
                    .owner(pay.owner).parent(name.toLowerCase(Locale.ROOT)).set("name",name));
                if(db.one("player",pay.owner)==null)db.identity(pay.owner,name);
            }
        }
        String numeric=val(p,"id");
        if(numeric.matches("[1-9][0-9]*")){
            db.save(pay.set("number",numeric));
            db.save(new Row("number",numeric).parent(tx));
        }
        if("manual".equalsIgnoreCase(first(val(obj(p,"payment_method"),"name"),val(p,"gateway"))))
            db.save(pay.set("manual","yes"));
        JsonArray products=p.has("products")?array(p,"products"):array(p,"packages");
        Map<String,Integer> counts=new HashMap<>();
        for(JsonElement e:products){
            if(!e.isJsonObject())continue;
            JsonObject product=e.getAsJsonObject();
            String pid=first(val(product,"id"),val(product,"package_id"));
            JsonObject gift=obj(product,"username");
            String to=identity(gift);
            if(absent(product,"username") && absent(product,"recipient") && absent(product,"gifted_to"))to=pay.owner;
            if(!absent(product,"recipient"))to=identity(obj(product,"recipient"));
            if(!absent(product,"gifted_to"))to=identity(obj(product,"gifted_to"));
            int nth=counts.merge(pid,1,Integer::sum);
            String q=first(val(product,"quantity"),"1");
            line(pay,to,pid,val(product,"name"),q.matches("[0-9]{1,6}")?Integer.parseInt(q):0,Integer.toString(nth));
        }
        return pay;
    }
    void webhook(JsonObject e) throws Exception {
        String id=val(e,"id"),type=val(e,"type");
        long when=date(val(e,"date"));
        if(!ID.matcher(id).matches()||when==0)throw new IOException("Invalid event");
        if(db.one("event",id)!=null)return;
        JsonObject s=obj(e,"subject");
        if(type.startsWith("payment.")){
            if(txn(s).isEmpty())throw new IOException("Missing transaction");
            parse(s,type,when);
        }else if(type.startsWith("recurring-payment.")){
            String ref=val(s,"reference");
            if(!ID.matcher(ref).matches())throw new IOException("Missing subscription");
            Row old=db.one("subscription",ref);
            if(old==null||old.stamp<when){
                JsonObject last=obj(s,"last_payment"),initial=obj(s,"initial_payment");
                if(!txn(initial).isEmpty())parse(initial,"",0);
                if(!txn(last).isEmpty())parse(last,"",0);
                String tx=first(txn(last),txn(initial));
                Row pay=db.one("payment",tx);
                String who=pay!=null?pay.owner:old==null?"":old.owner;
                db.save(new Row("subscription",ref).at(when).owner(who).parent(tx)
                    .set("state",type.substring("recurring-payment.".length())).set("next",val(s,"next_payment_at")));
                for(String t:Arrays.asList(txn(initial),txn(last))){
                    Row r=db.one("payment",t);
                    if(r!=null)db.save(r.set("subscription",ref));
                }
            }
        }
        db.save(new Row("event",id).at(when).set("type",type));
    }
    int load(File file) throws Exception {
        // Explicit, redacted UTF-8 export. Validate and import atomically. No commands run.
        if(file.length()>25000000)throw new IOException("Export too large");
        try(BufferedReader in=Files.newBufferedReader(file.toPath(),StandardCharsets.UTF_8)){
            if(!"transaction\tbuyer_uuid\ttimestamp\tamount\tcurrency\tstatus\tpackage_id\tproduct\tquantity\trecipient_uuid\tline".equals(in.readLine()))
                throw new IOException("Invalid header");
            String l;int count=0;
            while((l=in.readLine())!=null){
                String[] a=l.split("\t",-1);
                if(a.length!=11||uuid(a[1]).isEmpty()||uuid(a[9]).isEmpty()||date(a[2])==0||!a[10].matches("[1-9][0-9]*")
                    ||!a[3].matches("[0-9]{1,12}(\\.[0-9]{1,8})?")||!a[4].matches("[A-Z]{3}")||!a[6].matches("[1-9][0-9]{0,9}")
                    ||!a[8].matches("[1-9][0-9]{0,4}")||!ID.matcher(a[0]).matches())throw new IOException("Invalid row");
                Row r=db.one("payment",a[0]);
                if(r==null)r=payment(a[0],uuid(a[1]),date(a[2]),a[3],a[4],status(a[5]),"import",0);
                if(!r.owner.equals(uuid(a[1])))throw new IOException("Conflicting buyer");
                line(r,uuid(a[9]),a[6],a[7],Integer.parseInt(a[8]),a[10]);count++;
            }
            return count;
        }
    }
}
