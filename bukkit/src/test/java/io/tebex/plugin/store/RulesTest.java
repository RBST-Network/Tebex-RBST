package io.tebex.plugin.store;

import java.util.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

public class RulesTest {
    static void check(boolean test){if(!test)throw new AssertionError();}
    @org.junit.Test public void basics() throws Exception {main(new String[0]);}
    public static void main(String[] args)throws Exception{
        String id="12345678-9abc-def0-1234-123456789abc";
        check(Rules.uuid(id.replace("-","")).equals(id));
        check(Rules.uuid(".Bedrock").isEmpty()&&Rules.uuid("1-1-1-1-1").isEmpty());
        check(Rules.uuid("00000000-0000-0000-0000-000000000000").isEmpty());
        check(Rules.uuid("00000000-0000-0000-0009-080706050403").startsWith("00000000"));
        check(Rules.status("21").equals("Refund pending")&&Rules.status("unknown").equals("Review"));
        Map<String,BigDecimal> totals=new HashMap<>();
        for(int i=0;i<10000;i++)Rules.total(totals,Rules.PAID,"USD","0.01");
        Rules.total(totals,Rules.PAID,"CAD","1.00");
        Rules.total(totals,Rules.MANUAL,"USD","500");
        Rules.total(totals,"Refunded","USD","25");
        check(totals.size()==2&&totals.get("USD").toPlainString().equals("100.00"));
        String sig="0f245e66d3b4b57b95de1fe052491dbda763fe405cb3a108bb8948a4466f6412";
        check(Rules.signed("test-only","{}".getBytes(StandardCharsets.UTF_8),sig));
        check(!Rules.signed("test-only","{ }".getBytes(StandardCharsets.UTF_8),sig));
        check(!Rules.signed("test-only",new byte[0],""));
        check(Rules.date("2026-12-01 00:00:00")==Rules.date("2026-12-01T00:00:00Z"));
        check(Rules.category("Divine Rank").equals("Ranks")&&Rules.legacy("Unreal+").equals("Elite"));
        Ledger.Row a=new Ledger.Row("audit",id).set("note","a=b\n☃").set("amount",9);
        Ledger.Row b=new Ledger.Row("audit",id);b.decode(a.encode());
        check(a.fields.equals(b.fields));
        check(Rules.key("abc:1").equals(Rules.key("abc:1"))&&!Rules.key("abc:1").equals(Rules.key("abc:2")));
        System.out.println("RBST rules checks passed");
    }
}
