package io.tebex.plugin.store;

import java.util.*;
import java.io.*;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import io.tebex.plugin.store.Ledger.Row;

final class Products {
    final StoreManager app;
    final Ledger db;
    final Properties policy=new Properties();
    Products(StoreManager m){app=m;db=m.db;}
    void load() throws Exception {
        File file=new File(app.plugin.getDataFolder(),"rbst-products.properties");
        if(!file.exists()){
            file.getParentFile().mkdirs();
            try(InputStream in=app.plugin.getResource("rbst-products.properties")){
                Files.copy(in,file.toPath());
            }
        }
        try(Reader reader=Files.newBufferedReader(file.toPath(),StandardCharsets.UTF_8)){policy.load(reader);}
    }
    String rule(String pid){return policy.getProperty("product."+pid,"").trim();}
    String title(Row item)throws Exception{
        Row product=db.one("product",item.get("pid"));
        return History.first(item.get("name"),product==null?"":product.get("name"),"Package "+item.get("pid"));
    }
    String group(Row i){
        String rule=rule(i.get("pid"));
        return rule.matches("rank:(divine|celestial|elite|champion|starter|everfrost):[0-9]{1,4}")?rule.split(":")[1]:"";
    }
    long expires(Row i){
        if(i.number("until")>0)return i.number("until");
        if(group(i).isEmpty())return 0;
        long days=Long.parseLong(rule(i.get("pid")).split(":")[2]);
        return days==0?0:i.stamp+days*86400000L;
    }
    boolean active(Row i)throws Exception {
        if("yes".equals(i.get("revoked")) || !i.get("pending").isEmpty())return false;
        Row p=db.one("payment",i.parent);
        if(p==null||(!Rules.PAID.equals(p.get("state"))&&!Rules.MANUAL.equals(p.get("state"))))return false;
        if(!p.get("subscription").isEmpty()){
            Row sub=db.one("subscription",p.get("subscription"));
            if(sub==null||"ended".equals(sub.get("state")))return false;
        }
        return expires(i)==0||expires(i)>System.currentTimeMillis();
    }
    List<Row> traces(Row item)throws Exception{
        List<Row> out=new ArrayList<>();Row pay=db.one("payment",item.parent);
        if(pay!=null&&!pay.get("number").isEmpty()){
            for(Row r:db.children("delivery",pay.get("number")))
                if(item.get("pid").equals(r.get("pid"))&&item.owner.equals(r.owner))out.add(r);
        }
        return out;
    }
    String delivery(Row item)throws Exception{
        if(!item.get("pending").isEmpty())return "Review";
        if(!item.get("result").isEmpty())return item.get("result");
        List<Row> rows=traces(item);
        if(rows.isEmpty())return "Unverified";
        boolean waiting=false;
        for(Row r:rows){
            if("Failed".equals(r.get("state")))return "Failed";
            if("Pending".equals(r.get("state")))waiting=true;
        }
        return waiting?"Pending":"Dispatched";
    }
    private void require(boolean ok,String why){if(!ok)throw new StoreManager.Refusal(why);}
    private String lp(String who,String group,long until,String action)throws Exception{
        require(app.hasLP,"LuckPerms is unavailable.");
        return RankAccess.apply(who,group,until,action);
    }
    // Only a matched, recent, complete payment with one observed successful
    // delivery can be used for paid rank recovery. No title-based grants.
    boolean proven(Row i,Row payment)throws Exception{
        if(payment==null||payment.number("confirmed")<System.currentTimeMillis()-900000L||
            !"Complete".equals(payment.get("state"))||!"".equals(payment.get("subscription"))||
            !"".equals(payment.get("manual"))||i.number("qty")!=1||i.owner.isEmpty()||
            !"".equals(i.get("revoked"))||!i.owner.equals(i.get("original")))return false;
        List<Row> evidence=traces(i);
        return evidence.size()==1&&"Dispatched".equals(evidence.get(0).get("state"))&&
            db.children("item",i.parent).size()==1&&payment.number("dated")==1;
    }
    String recover(String u,String actor)throws Exception{
        Map<String,Row> best=new HashMap<>();
        List<String> tiers=Arrays.asList("starter","champion","elite","celestial","divine");
        int reviewed=0,fixed=0;
        for(Row i:db.owned("item",u)){
            String g=group(i);
            if(g.isEmpty()||!active(i)||(!i.get("mapping").isEmpty()&&!i.get("mapping").equals(rule(i.get("pid")))))continue;
            Row p=db.one("payment",i.parent);
            if(!("yes".equals(i.get("managed"))&&Rules.MANUAL.equals(p.get("state")))&&!proven(i,p)){reviewed++;continue;}
            String family=tiers.contains(g)?"rank":g;
            Row prev=best.get(family);
            if(prev==null||tiers.indexOf(group(prev))<tiers.indexOf(g)||
                (g.equals(group(prev))&&expires(prev)!=0&&(expires(i)==0||expires(i)>expires(prev))))best.put(family,i);
        }
        for(Row i:best.values()){
            if("Missing".equals(lp(u,group(i),0,"verify"))){
                String result=change(actor,u,"restore",i.id,"","Verified missing rank",UUID.randomUUID().toString());
                if("Applied".equals(result))fixed++;
            }
        }
        return "Recovered "+fixed+" rank(s). "+reviewed+" unverified or subscription item(s) require staff review.";
    }
    String change(String actor,String who,String op,String id,String arg,String why,String request)throws Exception{
        require(why.length()>=3 && why.length()<=160,"Provide a reason of 3-160 characters.");
        if("note".equals(op)){
            db.write(()->{db.audit(actor,who,id,"note",why);return null;});return "Staff note recorded.";
        }
        if("verify".equals(op)){
            Row i=db.one("item",id);
            require(i!=null&&i.owner.equals(who),"Item changed. Open the menu again.");
            String answer=group(i).isEmpty()?delivery(i):lp(who,group(i),0,"verify");
            db.write(()->{db.audit(actor,who,id,op,why+" / "+answer);return null;});
            return "Verification: "+answer;
        }
        Row i=db.write(()->{
            require(db.one("attempt",request)==null,"Already submitted.");
            Row r;
            if("grant".equals(op)){
                Row product=db.one("product",id);
                require(product!=null&&"false".equals(product.get("disabled")),"Choose an enabled product.");
                require(!rule(id).isEmpty(),"This package has no approved delivery mapping.");
                String ref="manual:"+request;
                db.save(new Row("payment",ref).owner(who).set("state",Rules.MANUAL).set("manual","yes").set("amount","0"));
                r=new Row("item",request).owner(who).parent(ref).set("pid",id).set("name",product.get("name"))
                    .set("original",who).set("qty",1);
            }else{
                r=db.one("item",id);
                require(r!=null&&r.owner.equals(who),"Product changed. Refresh first.");
                require(r.get("pending").isEmpty(),"Uncertain previous attempt. Inspect the audit log.");
                require(!"yes".equals(r.get("revoked")),"Already revoked.");
                if(!"revoke".equals(op))require(active(r),"Payment held, expired or inactive.");
            }
            String g=group(r);
            require(r.number("qty")==1,"Multi-unit order. Review in Tebex.");
            if("transfer".equals(op)||"extend".equals(op)||"revoke".equals(op)){
                require(!g.isEmpty()&&"yes".equals(r.get("managed")),"Only manager-applied ranks support this action.");
                if(!"extend".equals(op)){
                    for(Row other:db.owned("item",who))if(!other.id.equals(r.id)&&g.equals(group(other))&&active(other))
                        throw new StoreManager.Refusal("Another purchase also owns this rank.");
                }
                if("transfer".equals(op))require(!Rules.uuid(arg).isEmpty()&&!arg.equals(who),"Invalid destination UUID.");
                if("extend".equals(op))require(arg.matches("[1-9][0-9]{0,2}")&&expires(r)>0,"Use 1-999 days on a timed rank.");
            }else if("restore".equals(op)){
                Row payment=db.one("payment",r.parent);
                require(!g.isEmpty()&&(("yes".equals(r.get("managed"))&&Rules.MANUAL.equals(payment.get("state")))||proven(r,payment)),"Not recoverable.");
            }else if("redeliver".equals(op)){
                require(!rule(r.get("pid")).isEmpty(),"No approved mapping.");
                if(!g.isEmpty()&&expires(r)>0)require(db.one("payment",r.parent).number("dated")==1,"Purchase date unavailable.");
                if(g.isEmpty()){
                    List<Row> commands=traces(r);
                    require(commands.size()==1&&"Failed".equals(commands.get(0).get("state"))
                        &&r.get("retry").isEmpty()&&db.children("item",r.parent).size()==1,
                        "Only a single recorded failed command can be retried once.");
                    r.set("retry",request);
                }
            }else require("grant".equals(op),"Unknown action.");
            String mapping=rule(r.get("pid"));
            require(!g.isEmpty()||"tag".equals(mapping)||mapping.startsWith("command:"),"Invalid mapping.");
            if(!r.get("mapping").isEmpty())require(mapping.equals(r.get("mapping")),"Product mapping changed. Review manually.");
            if("tag".equals(mapping))require("grant".equals(op),"Use the original custom tag receipt in the console.");
            db.save(r.set("pending",request).set("mapping",mapping));
            db.save(new Row("attempt",request).owner(who).parent(r.id).set("op",op).set("state","Review"));
            db.audit(actor,who,r.id,op+" requested",why+" "+arg);
            return r;
        });
        // Persist the attempt BEFORE external effects. Never retry an ambiguous crash.
        String g=group(i),mapping=i.get("mapping"),result;
        long until=expires(i);
        if(!g.isEmpty()){
            if("transfer".equals(op)){
                require("Missing".equals(lp(arg,g,0,"verify")),"Destination already has this rank. Review attempt.");
                require("Present".equals(lp(who,g,0,"verify")),"Source no longer has this rank.");
                require("Removed".equals(lp(who,g,0,"remove")),"Removal failed. Review transfer.");
                try{
                    result=lp(arg,g,until,"apply");
                    require("Applied".equals(result),"Destination changed.");
                }catch(Exception failure){lp(who,g,until,"apply");throw failure;}
                i.owner(arg);
            }else if("revoke".equals(op)){
                result=lp(who,g,0,"remove");i.set("revoked","yes");
            }else{
                if("extend".equals(op)){until+=Long.parseLong(arg)*86400000L;i.set("until",until);}
                result=lp(who,g,until,op);
                if("Applied".equals(result))i.set("managed","yes");
            }
        }else{
            String cmd="tag".equals(mapping)?"rbstcustomtags grant "+who+" 1 rbst-"+i.id:
                mapping.substring("command:".length()).replace("{uuid}",who).replace("{receipt}",i.id);
            require(cmd.matches("[a-zA-Z0-9_.: -]{1,220}") && cmd.contains(who),"Invalid configured command.");
            result=app.command(cmd)?"Dispatched":"Failed";
        }
        final String outcome=result;
        db.write(()->{
            Row current=db.one("item",i.id);
            require(current!=null&&request.equals(current.get("pending")),"Attempt changed. Review.");
            db.save(i.set("pending","").set("result",outcome));
            db.save(db.one("attempt",request).set("state",outcome));
            db.audit(actor,who,i.id,op+" "+outcome,why+" "+arg);
            if("transfer".equals(op))db.audit(actor,arg,i.id,"received from "+who,why);
            return null;
        });
        return outcome;
    }
}
