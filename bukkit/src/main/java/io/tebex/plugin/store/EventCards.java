package io.tebex.plugin.store;

import com.google.gson.*;
import java.io.*;
import java.math.BigDecimal;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** The coordinator persists only IDs. Never log response bodies, bearer codes or headers. */
public final class EventCards {
    interface Transport { JsonObject request(String path, JsonObject post) throws Exception; }
    private final Transport transport;
    public EventCards(String secret) { this.transport=(path,post)->httpRequest(secret,path,post); }
    EventCards(Transport transport) { this.transport=transport; }
    private static JsonObject httpRequest(String secret,String path,JsonObject post)throws Exception {
        if(secret==null||secret.trim().isEmpty())throw new IOException("Store not linked");
        HttpURLConnection c=(HttpURLConnection)new URL("https://plugin.tebex.io"+path).openConnection();
        c.setConnectTimeout(5000);c.setReadTimeout(10000);c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setRequestProperty("X-Tebex-Secret",secret);
        c.setRequestProperty("Accept","application/json");
        try{
            if(post!=null){
                byte[] body=post.toString().getBytes(StandardCharsets.UTF_8);
                c.setRequestMethod("POST");c.setDoOutput(true);
                c.setFixedLengthStreamingMode(body.length);
                c.setRequestProperty("Content-Type","application/json");
                try(OutputStream out=c.getOutputStream()){out.write(body);}
            }
            int status=c.getResponseCode();
            if(status!=200&&status!=201)throw new IOException("Card HTTP "+status);
            try(InputStream in=c.getInputStream()){
                return JsonParser.parseString(new String(StoreSync.read(in,8388608),StandardCharsets.UTF_8)).getAsJsonObject();
            }
        }finally{c.disconnect();}
    }
    static String verify(JsonObject o,String note,int cents)throws IOException {
        JsonObject b=o.getAsJsonObject("balance");
        String id=o.get("id").getAsString();
        if(!id.matches("[1-9][0-9]{0,18}")||o.get("void").getAsBoolean()||!note.equals(o.get("note").getAsString())
            ||!"USD".equals(b.get("currency").getAsString())
            ||b.get("starting").getAsBigDecimal().compareTo(BigDecimal.valueOf(cents,2))!=0)
            throw new IOException("Card details mismatch");
        return id;
    }
    static boolean validReference(String ref) {
        if(ref==null) return false;
        String[] parts=ref.split("/",-1);
        if(parts.length!=2)return false;
        try{return UUID.fromString(parts[0]).toString().equals(parts[0]) &&
                   UUID.fromString(parts[1]).toString().equals(parts[1]);}
        catch(IllegalArgumentException invalid){return false;}
    }
    public String execute(String action,String ref,int cents,String id)throws Exception {
        if(!validReference(ref)||cents<1||cents>15000)throw new IllegalArgumentException("Invalid event reward reference or amount");
        String note="RBST event "+ref;
        if("create".equals(action)){
            // Tebex creates in the STORE currency; reject a non-USD store before the POST.
            JsonObject info=transport.request("/information",null);
            JsonObject currency=info.getAsJsonObject("account").getAsJsonObject("currency");
            if(!"USD".equals(currency.get("iso_4217").getAsString()))throw new IOException("Store currency is not USD");
            JsonObject body=new JsonObject();
            body.addProperty("amount",BigDecimal.valueOf(cents,2));body.addProperty("note",note);
            return verify(transport.request("/gift-cards",body).getAsJsonObject("data"),note,cents);
        }
        if("reveal".equals(action)&&id!=null&&id.matches("[1-9][0-9]{0,18}")){
            JsonObject card=transport.request("/gift-cards/"+id,null).getAsJsonObject("data");
            String code=card.get("code").getAsString().replace(" ","");
            if(!id.equals(verify(card,note,cents))||!code.matches("[0-9]{16}"))throw new IOException("Invalid card");
            return code;
        }
        if(!"find".equals(action))throw new IllegalArgumentException();
        String found="";
        Integer expectedTotal=null, expectedPages=null;
        Set<String> seenIds=new HashSet<>();
        for(int page=1;page<=100;page++){
            JsonObject response=transport.request("/gift-cards?paginated=true&page="+page,null);
            JsonArray cards=response.getAsJsonArray("data");
            if(!response.has("meta")||response.get("meta").isJsonNull())throw new IOException("Missing pagination metadata");
            JsonObject pages=response.getAsJsonObject("meta").getAsJsonObject("pagination");
            int total=pages.get("total").getAsInt(), last=pages.get("total_pages").getAsInt();
            if(pages.get("current_page").getAsInt()!=page||total<0||total>2500||last<0||last>100||
               (total>0 && last!=(total+24)/25)||(total==0 && last>1)||
               pages.get("per_page").getAsInt()!=25||pages.get("count").getAsInt()!=cards.size()||cards.size()>25||
               (expectedTotal!=null&&(expectedTotal!=total||expectedPages!=last)))throw new IOException("Unstable pagination");
            expectedTotal=total;expectedPages=last;
            for(JsonElement item:cards){
                JsonObject card=item.getAsJsonObject();
                String listedId=card.get("id").getAsString();
                if(!listedId.matches("[1-9][0-9]{0,18}")||!seenIds.add(listedId))throw new IOException("Duplicate or invalid listed card ID");
                if(!card.has("note")||card.get("note").isJsonNull()||!note.equals(card.get("note").getAsString()))continue;
                if(!found.isEmpty())throw new IOException("Multiple matches");
                found=verify(card,note,cents);
            }
            if(last<=page){
                if(seenIds.size()!=total)throw new IOException("Incomplete reconciliation");
                return found;
            }
        }
        throw new IOException("Reconciliation page limit");
    }
}
