package io.tebex.plugin.store;

import com.google.gson.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class EventCardsTest {
    private static final String REF="12345678-1234-1234-1234-123456789abc/00000000-0000-0000-0009-000000000001";
    private static final String NOTE="RBST event "+REF;
    private static JsonObject card(int id,String note,String currency,String amount,boolean isVoid){
        JsonObject o=new JsonObject(),balance=new JsonObject();
        o.addProperty("id",id);o.addProperty("note",note);o.addProperty("void",isVoid);
        o.addProperty("code","0000 0000 0000 0000");
        balance.addProperty("currency",currency);balance.addProperty("starting",amount);
        o.add("balance",balance);return o;
    }
    private static JsonObject response(JsonElement data){JsonObject o=new JsonObject();o.add("data",data);return o;}
    private static JsonObject info(String currency){
        JsonObject i=new JsonObject(),a=new JsonObject(),c=new JsonObject();c.addProperty("iso_4217",currency);a.add("currency",c);i.add("account",a);return i;
    }
    private static JsonObject page(int page,int last,int total,JsonArray cards){
        JsonObject o=response(cards),m=new JsonObject(),p=new JsonObject();
        p.addProperty("current_page",page);p.addProperty("total_pages",last);p.addProperty("total",total);p.addProperty("count",cards.size());p.addProperty("per_page",25);
        m.add("pagination",p);o.add("meta",m);return o;
    }
    @Test public void bindCardToAmountAndReference()throws Exception{
        assertEquals("123",EventCards.verify(card(123,NOTE,"USD","17.50",false),NOTE,1750));
        for(JsonObject c:new JsonObject[]{card(123,"wrong","USD","17.50",false),card(123,NOTE,"USD","17.51",false),card(123,NOTE,"GBP","17.50",false),card(123,NOTE,"USD","17.50",true)}){
            try{EventCards.verify(c,NOTE,1750);fail("bad response accepted");}catch(IOException expected){}
        }
    }
    @Test public void createOnlyAfterCurrencyCheckAndNeverReturnsBearerCode()throws Exception{
        List<String> paths=new ArrayList<>();
        EventCards cards=new EventCards((path,body)->{
            paths.add(path);
            if(path.equals("/information")){assertNull(body);return info("USD");}
            assertEquals("/gift-cards",path);assertNotNull(body);
            assertEquals(0,body.get("amount").getAsBigDecimal().compareTo(new BigDecimal("17.50")));
            assertEquals(NOTE,body.get("note").getAsString());
            return response(card(123,NOTE,"USD","17.50",false));
        });
        assertEquals("123",cards.execute("create",REF,1750,""));
        assertEquals(java.util.Arrays.asList("/information","/gift-cards"),paths);
    }
    @Test public void wrongCurrencyNeverCreates()throws Exception{
        EventCards cards=new EventCards((path,body)->{assertEquals("/information",path);assertNull(body);return info("GBP");});
        try{cards.execute("create",REF,1750,"");fail();}catch(IOException expected){}
    }
    @Test public void ambiguousCreateNeverAutomaticallyRetries()throws Exception{
        List<String> calls=new ArrayList<>();
        EventCards cards=new EventCards((path,body)->{calls.add(path);if(path.equals("/information"))return info("USD");throw new IOException("test timeout after creation");});
        try{cards.execute("create",REF,1750,"");fail();}catch(IOException expected){}
        assertEquals(java.util.Arrays.asList("/information","/gift-cards"),calls);
    }
    @Test public void malformedIdAndAmountNeverCallTransport()throws Exception{
        EventCards cards=new EventCards((path,body)->{fail("transport called");return null;});
        for(String ref:new String[]{"------------------------------------/------------------------------------",REF.toUpperCase(java.util.Locale.ROOT),"123/123","",null}){
            try{cards.execute("create",ref,1750,"");fail();}catch(IllegalArgumentException expected){}
        }
        for(int cents:new int[]{0,-5,15001}){
            try{cards.execute("create",REF,cents,"");fail();}catch(IllegalArgumentException expected){}
        }
        try{cards.execute("reveal",REF,1750,null);fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void revealChecksOwnerReferenceAndValue()throws Exception{
        EventCards cards=new EventCards((path,body)->{assertEquals("/gift-cards/123",path);assertNull(body);return response(card(123,NOTE,"USD","17.50",false));});
        assertEquals("0000000000000000",cards.execute("reveal",REF,1750,"123"));
        EventCards wrong=new EventCards((path,body)->response(card(123,"different","USD","17.50",false)));
        try{wrong.execute("reveal",REF,1750,"123");fail();}catch(IOException expected){}
    }
    @Test public void findsExistingReferenceWithoutPosting()throws Exception{
        EventCards cards=new EventCards((path,body)->{
            assertNull(body);assertEquals("/gift-cards?paginated=true&page=1",path);
            JsonArray a=new JsonArray();a.add(card(123,NOTE,"USD","17.50",false));return page(1,1,1,a);
        });
        assertEquals("123",cards.execute("find",REF,1750,""));
    }
    @Test public void noMatchingCardIsOnlyReportedAfterCompleteListing()throws Exception{
        EventCards empty=new EventCards((path,body)->page(1,1,0,new JsonArray()));
        assertEquals("",empty.execute("find",REF,1750,""));
        EventCards missingMeta=new EventCards((path,body)->response(new JsonArray()));
        try{missingMeta.execute("find",REF,1750,"");fail();}catch(IOException expected){}
        EventCards truncated=new EventCards((path,body)->page(1,1,2,new JsonArray()));
        try{truncated.execute("find",REF,1750,"");fail();}catch(IOException expected){}
    }
    @Test public void duplicateMatchAndUnstablePaginationFailClosed()throws Exception{
        JsonArray a=new JsonArray();a.add(card(1,NOTE,"USD","17.50",false));a.add(card(2,NOTE,"USD","17.50",false));
        EventCards duplicate=new EventCards((path,body)->page(1,1,2,a));
        try{duplicate.execute("find",REF,1750,"");fail();}catch(IOException expected){}
        EventCards changed=new EventCards((path,body)->{
            JsonArray rows=new JsonArray();
            if(path.endsWith("=1")){for(int i=1;i<=25;i++)rows.add(card(i,"unrelated","USD","1",false));return page(1,2,26,rows);}
            rows.add(card(25,"unrelated","USD","1",false));return page(2,2,26,rows);
        });
        try{changed.execute("find",REF,1750,"");fail();}catch(IOException expected){}
    }
}
