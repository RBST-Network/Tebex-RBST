package io.tebex.plugin.store;
import com.google.gson.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class EventCardsTest {
    @Test public void bindCardToAmountAndReference()throws Exception{
        JsonObject card=JsonParser.parseString("{'id':123,'note':'test','void':false,'balance':{'currency':'USD','starting':'17.50'}}").getAsJsonObject();
        assertEquals("123",EventCards.verify(card,"test",1750));
        for(int i=0;i<4;i++){
            if(i==2)card.getAsJsonObject("balance").addProperty("currency","GBP");
            if(i==3){card.getAsJsonObject("balance").addProperty("currency","USD");card.addProperty("void",true);}
            try{EventCards.verify(card,i==0?"wrong":"test",i==1?1751:1750);fail();}
            catch(java.io.IOException expected){}
        }
    }
}
