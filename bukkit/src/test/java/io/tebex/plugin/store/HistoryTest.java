package io.tebex.plugin.store;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class HistoryTest {
    final String a="12345678-1234-1234-1234-123456789abc",b="12345678-1234-1234-1234-123456789abd";
    @Test public void replayGiftRefundAndRestart() throws Exception {
        File tmp=Files.createTempDirectory("tebex").resolve("test.db").toFile();
        String url="jdbc:sqlite:"+tmp;
        try(Ledger db=new Ledger(url,"","")){
            History h=new History(db);
            JsonObject e=JsonParser.parseString("{\"id\":\"ev1\",\"type\":\"payment.completed\",\"date\":\"2026-01-01T00:00:00Z\","
                +"\"subject\":{\"transaction_id\":\"tbx-1\",\"customer\":{\"email\":\"private@example.invalid\",\"username\":{\"id\":\""+a+"\"}},"
                +"\"price\":{\"amount\":4.99,\"currency\":\"USD\"},\"products\":[{\"id\":12,\"name\":\"Key\",\"username\":{\"id\":\""+b+"\"}}]}}").getAsJsonObject();
            db.write(()->{h.webhook(e);h.webhook(e);return null;});
            assertEquals(1,db.all("payment").size());
            assertEquals(1,db.owned("item",b).size());
            assertTrue(db.owned("item",a).isEmpty());
            assertFalse(db.one("payment","tbx-1").fields.toString().contains("private"));
            e.addProperty("id","ev2");e.addProperty("type","payment.refunded");e.addProperty("date","2026-01-03T00:00:00Z");
            db.write(()->{h.webhook(e);return null;});
            e.addProperty("id","ev3");e.addProperty("type","payment.completed");e.addProperty("date","2026-01-02T00:00:00Z");
            db.write(()->{h.webhook(e);h.payment("tbx-1",a,0,"4.99","USD","Complete","lookup",0);return null;});
            assertEquals("Refunded",db.one("payment","tbx-1").get("state"));
            db.write(()->{db.identity(a,"Test");db.identity(b,"Test");return null;});
            assertEquals("",db.resolve("Test"));
        }
        try(Ledger db=new Ledger(url,"","")){db.connect();assertEquals("Refunded",db.one("payment","tbx-1").get("state"));}
    }
    @Test public void importIsAtomicAndReplaySafe() throws Exception {
        File tmp=File.createTempFile("history",".tsv");
        String header="transaction\tbuyer_uuid\ttimestamp\tamount\tcurrency\tstatus\tpackage_id\tproduct\tquantity\trecipient_uuid\tline";
        String line="tbx-a\t"+a+"\t2026-01-01T00:00:00Z\t5.00\tUSD\t1\t4\tKeys\t2\t"+b+"\t1";
        try(Ledger db=new Ledger("jdbc:sqlite::memory:","","")){
            History h=new History(db);
            Files.write(tmp.toPath(),Arrays.asList(header,line,"bad"),StandardCharsets.UTF_8);
            assertThrows(IOException.class,()->db.write(()->h.load(tmp)));
            assertTrue(db.all("payment").isEmpty());
            Files.write(tmp.toPath(),Arrays.asList(header,line),StandardCharsets.UTF_8);
            db.write(()->h.load(tmp));db.write(()->h.load(tmp));
            assertEquals(1,db.all("item").size());
            assertEquals(2,db.owned("item",b).get(0).number("qty"));
        }
    }
}
