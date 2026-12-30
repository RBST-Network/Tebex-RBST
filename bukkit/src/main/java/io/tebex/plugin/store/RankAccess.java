package io.tebex.plugin.store;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.user.User;
import net.luckperms.api.model.user.UserManager;
import net.luckperms.api.node.types.InheritanceNode;

/** Runs on the ledger worker, never on the server thread. */
final class RankAccess {
    static String apply(String uuid,String group,long until,String action) throws Exception {
        if(!group.matches("divine|celestial|elite|champion|starter|everfrost"))throw new IllegalArgumentException("Rank");
        UserManager users=LuckPermsProvider.get().getUserManager();
        User user=users.loadUser(UUID.fromString(uuid)).get(12,TimeUnit.SECONDS);
        InheritanceNode current=null;
        for(net.luckperms.api.node.Node node:user.getNodes()){
            if(node instanceof InheritanceNode && node.getValue() && node.getContexts().isEmpty()
                && !node.hasExpired() && group.equalsIgnoreCase(((InheritanceNode)node).getGroupName())){
                current=(InheritanceNode)node;break;
            }
        }
        if("verify".equals(action))return current==null?"Missing":"Present";
        if("remove".equals(action)){
            if(current==null)return "Absent";
            if(!user.data().remove(current).wasSuccessful())throw new IllegalStateException();
        }else{
            if(until>0&&until<=System.currentTimeMillis())return "Expired";
            if(current!=null){
                if(!"extend".equals(action)||!current.hasExpiry())return "Present";
                if(current.getExpiry().toEpochMilli()>=until)return "Present";
                user.data().remove(current);
            }
            InheritanceNode.Builder b=InheritanceNode.builder(group);
            if(until>0)b.expiry(java.time.Instant.ofEpochMilli(until));
            if(!user.data().add(b.build()).wasSuccessful())throw new IllegalStateException();
        }
        users.saveUser(user).get(12,TimeUnit.SECONDS);
        return "remove".equals(action)?"Removed":"Applied";
    }
}
