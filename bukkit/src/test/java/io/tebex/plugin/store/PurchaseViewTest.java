package io.tebex.plugin.store;

import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class PurchaseViewTest {
    @Test public void onlyLookupStaffDefaultToGlobal() {
        String user=UUID.randomUUID().toString();
        StoreManager.Page mine=StoreManager.Page.purchases(user,false);
        assertFalse(mine.staff);
        assertEquals("home",mine.route);
        assertEquals(user,mine.who);
        StoreManager.Page staff=StoreManager.Page.purchases(user,true);
        assertTrue(staff.staff);
        assertEquals("purchases",staff.route);
        assertEquals("",staff.who);
    }

    @Test public void pagesIncludeAllBuyersAndCountEachOrderOnce() throws Exception {
        String a=UUID.randomUUID().toString(),b=UUID.randomUUID().toString();
        try(Ledger db=new Ledger("jdbc:sqlite::memory:","","")){
            db.write(()->{
                db.identity(a,"Alex");db.identity(b,"Blake");
                for(int j=0;j<22;j++)db.save(new Ledger.Row("payment","tx"+j).at(1000+j)
                    .owner(j==0?"":j%2==0?a:b).set("state",j==20?"Refunded":"Complete"));
                for(int j=0;j<2;j++)db.save(new Ledger.Row("item","i"+j).parent("tx21")
                    .set("name","Bundle").set("qty",1));
                db.save(new Ledger.Row("delivery","cmd").owner(a));
                return null;
            });
            Views.View first=Views.purchases(db,0),last=Views.purchases(db,1);
            assertEquals("Blake",first.slots.get(10).label);
            assertEquals("account:"+b,first.slots.get(10).action);
            assertTrue(first.slots.get(10).lines[0].contains("+ 1 more"));
            assertEquals("account:"+a,first.slots.get(11).action);
            assertTrue(first.slots.get(11).lines[2].contains("Refunded"));
            assertEquals("personal",first.slots.get(44).action);
            assertEquals("next",first.slots.get(42).action);
            assertFalse(first.slots.containsKey(38));
            assertEquals("",last.slots.get(10).action);
            assertFalse(last.slots.containsKey(11));
            assertFalse(last.slots.containsKey(42));
            assertEquals("prev",last.slots.get(38).action);
        }
    }
}
