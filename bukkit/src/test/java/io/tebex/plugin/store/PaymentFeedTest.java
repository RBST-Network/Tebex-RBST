package io.tebex.plugin.store;

import com.google.gson.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class PaymentFeedTest {
    private static final String U="00000000-0000-0000-0009-010203040506";
    private static final String ORDER="{\"id\":\"tbx-example\",\"amount\":\"6.55\",\"status\":\"Complete\","
        +"\"currency\":{\"iso_4217\":\"USD\"},\"date\":\"2026-12-30 15:00:00\","
        +"\"player\":{\"name\":\".Example\",\"uuid\":\""+U+"\"},"
        +"\"packages\":[{\"id\":123,\"name\":\"Tag\",\"quantity\":1,\"username\":null}]}";
    @Test public void idOnlyPurchasesPopulateGlobalAndPersonalHistory() throws Exception {
        try(Ledger db=new Ledger("jdbc:sqlite::memory:","","")){
            History h=new History(db);
            for(String payload:new String[]{"{\"data\":["+ORDER+"],\"last_page\":1}","["+ORDER+"]","{\"payments\":["+ORDER+"]}"}){
                JsonArray rows=StoreSync.envelope(JsonParser.parseString(payload)).getAsJsonArray("data");
                assertEquals(1,(int)db.write(()->h.importFeed(rows)));
            }
            assertEquals(1,db.owned("payment",U).size());
            assertEquals(1,db.owned("item",U).size());
            assertEquals("USD",db.one("payment","tbx-example").get("currency"));
            Views.View view=Views.purchases(db,0);
            assertFalse(view.empty);
            assertEquals(".Example",view.slots.get(10).label);
            assertEquals("account:"+U,view.slots.get(10).action);
            assertFalse(view.slots.containsKey(22));
            assertEquals("syncfeed",view.slots.get(37).action);
        }
    }
    @Test public void invalidRowsAndNameOnlyOrders() throws Exception {
        try(Ledger db=new Ledger("jdbc:sqlite::memory:","","")){
            History h=new History(db);
            db.write(()->{db.identity(U,".Example");return null;});
            JsonArray rows=JsonParser.parseString("[{\"id\":42,\"player\":{\"name\":\".Example\"}},null,{}]").getAsJsonArray();
            assertEquals(1,(int)db.write(()->h.importFeed(rows)));
            assertTrue(db.owned("payment",U).isEmpty());
            assertEquals(1,db.all("payment").size());
            assertEquals("",Views.purchases(db,0).slots.get(10).action);
            assertEquals("42",db.one("number","42").parent);
        }
    }
    @Test public void explicitTransactionTakesPrecedence() throws Exception {
        try(Ledger db=new Ledger("jdbc:sqlite::memory:","","")){
            History h=new History(db);
            JsonArray rows=JsonParser.parseString("[{\"id\":51,\"txn_id\":\"tbx-safe\"},{\"id\":51}]").getAsJsonArray();
            db.write(()->h.importFeed(rows));
            assertEquals(1,db.all("payment").size());
            assertEquals("tbx-safe",db.one("number","51").parent);
        }
    }
    @Test public void rejectUnknownEnvelope() {
        assertThrows(java.io.IOException.class,()->StoreSync.envelope(JsonParser.parseString("{\"error\":true}")));
        assertEquals("",History.txn(JsonParser.parseString("{\"id\":\"event-id\"}").getAsJsonObject()));
    }
}
