package io.tebex.plugin.store;

import com.google.gson.*;
import java.io.*;
import java.math.BigDecimal;
import java.net.*;
import java.nio.charset.StandardCharsets;

/** The coordinator persists only IDs. Never log response bodies, bearer codes or headers. */
public final class EventCards {
    private final String secret;
    public EventCards(String secret) { this.secret=secret; }
    private JsonObject request(String suffix,JsonObject post)throws Exception {
        if(secret==null||secret.trim().isEmpty())throw new IOException("Store not linked");
        HttpURLConnection c=(HttpURLConnection)new URL("https://plugin.tebex.io/gift-cards"+suffix).openConnection();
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
    public String execute(String action,String ref,int cents,String id)throws Exception {
        if(!ref.matches("[a-f0-9-]{36}/[a-f0-9-]{36}")||cents<1||cents>15000)throw new IllegalArgumentException();
        String note="RBST event "+ref;
        if("create".equals(action)){
            JsonObject body=new JsonObject();
            body.addProperty("amount",BigDecimal.valueOf(cents,2));body.addProperty("note",note);
            return verify(request("",body).getAsJsonObject("data"),note,cents);
        }
        if("reveal".equals(action)&&id.matches("[1-9][0-9]{0,18}")){
            JsonObject card=request("/"+id,null).getAsJsonObject("data");
            String code=card.get("code").getAsString().replace(" ","");
            if(!id.equals(verify(card,note,cents))||!code.matches("[0-9]{16}"))throw new IOException("Invalid card");
            return code;
        }
        if(!"find".equals(action))throw new IllegalArgumentException();
        String found="";
        for(int page=1;page<=100;page++){
            JsonObject response=request("?paginated=true&page="+page,null);
            for(JsonElement item:response.getAsJsonArray("data")){
                JsonObject card=item.getAsJsonObject();
                if(!card.has("note")||card.get("note").isJsonNull()||!note.equals(card.get("note").getAsString()))continue;
                if(!found.isEmpty())throw new IOException("Multiple matches");
                found=verify(card,note,cents);
            }
            if(!response.has("meta")||response.get("meta").isJsonNull())return found;
            JsonObject pages=response.getAsJsonObject("meta").getAsJsonObject("pagination");
            if(pages.get("current_page").getAsInt()!=page)throw new IOException("Pagination mismatch");
            if(pages.get("total_pages").getAsInt()<=page)return found;
        }
        throw new IOException("Reconciliation page limit");
    }
}
