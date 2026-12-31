package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static com.forgeflow.mes.order.CoordinationRoster.*;

public class CoordinationTest {
    private static List<String> actions(String role,String status,String type,Integer a,Integer b) {
        Map<String,Object> row=new HashMap<>();
        row.put("role",role);row.put("status",status);row.put("rawStatus",status);row.put("type",type);
        List<Map<String,Object>> tasks=new ArrayList<>();
        if(a!=null||b!=null){
            tasks.add(Collections.singletonMap("qty",a));tasks.add(Collections.singletonMap("qty",b));
        }
        return CoordinationRead.actions(row,tasks);
    }
    @Test public void bothVerifiedCountsRequired(){
        List<String> start=actions("SUPERVISOR","ACTIVE","CHECK",null,null);
        assertTrue(start.contains("assign"));
        assertFalse(start.contains("reassign"));
        assertFalse(start.contains("done"));
        List<String> partial=actions("SUPERVISOR","ACTIVE","CHECK",0,null);
        assertFalse(partial.contains("assign"));
        assertTrue(partial.contains("reassign"));
        assertFalse(partial.contains("done"));
        assertTrue(partial.contains("escalate"));
        List<String> different=actions("SUPERVISOR","ACTIVE","CHECK",800,790);
        assertFalse(different.contains("done"));
        assertTrue(different.contains("assign"));
        assertFalse(different.contains("reassign"));
        assertTrue(actions("SUPERVISOR","ACTIVE","CHECK",800,800).contains("done"));
        assertTrue(actions("SUPERVISOR","ACTIVE","FOLLOW",null,null).contains("done"));
        assertFalse(actions("SUPERVISOR","ACTIVE","FOLLOW",null,null).contains("reassign"));
        for(String role:Arrays.asList("ADMIN","SEND","RECEIVE"))
            assertFalse(actions(role,"ACTIVE","CHECK",1,null).contains("reassign"));
        for(String state:Arrays.asList("NEW","ESCALATED","DONE"))
            assertFalse(actions("SUPERVISOR",state,"CHECK",1,null).contains("reassign"));
    }
    @Test public void separateDuties(){
        assertEquals(Collections.singletonList("take"),actions("SUPERVISOR","NEW","CHECK",null,null));
        assertEquals(Collections.singletonList("intervene"),actions("ADMIN","ESCALATED","CHECK",null,null));
        assertTrue(actions("SUPERVISOR","ESCALATED","CHECK",null,null).isEmpty());
        assertTrue(actions("ADMIN","ACTIVE","CHECK",null,null).isEmpty());
        assertTrue(actions("RECEIVE","DONE","CHECK",null,null).isEmpty());
        assertTrue(actions("SEND","NEW","CHECK",null,null).isEmpty());
        Map<String,Object> row=new HashMap<>();
        row.put("role","SEND");row.put("rawStatus","ACTIVE");
        assertEquals(Collections.singletonList("accept"),CoordinationRead.actions(row,Collections.emptyList()));
        row.put("taken",1);
        assertEquals(Collections.singletonList("count"),CoordinationRead.actions(row,Collections.emptyList()));
        row.put("counted",1);
        assertTrue(CoordinationRead.actions(row,Collections.emptyList()).isEmpty());
    }
    @Test public void quantityIsIndependentNonNegativeInteger(){
        assertEquals(0,CoordinationService.quantity(0));
        assertEquals(800,CoordinationService.quantity("800"));
        for(Object invalid:Arrays.asList(-1,null,1.2,"",true,"1e3","2147483648"))
            assertThrows(ServiceException.class,()->CoordinationService.quantity(invalid));
        assertThrows(ServiceException.class,()->CoordinationService.note(Collections.singletonMap("note","　 ")));
    }
    private static User user(long id,long workshop,boolean admin){
        Map<String,Object> row=new HashMap<>();
        row.put("userId",id);row.put("name","user"+id);row.put("isAdmin",admin);
        User user=new User(row);
        user.workshops.put(workshop,"shop"+workshop);
        return user;
    }
    @Test public void onlyAssignedProductionDepartmentsAndDifferentPeople(){
        Map<Long,User> users=new HashMap<>();
        users.put(1L,user(1,17,true));
        users.put(2L,user(2,8,false));
        users.put(3L,user(3,17,false));
        users.put(4L,user(4,15,false));
        users.put(5L,user(5,16,false));
        Candidates c=new Candidates(users,17,16,Arrays.asList(15L,16L,17L));
        assertNull(c.supervisor(1,1));
        assertNull(c.supervisor(1,2));
        assertTrue(c.canCheck(3));
        assertEquals(2,c.workers(3,true).size());
        assertEquals(2,c.workers(3,false).size());
        Candidates restricted=new Candidates(users,17,16,Collections.emptyList());
        assertFalse(restricted.canCheck(3));
        assertEquals(0,restricted.membership(users.get(5L),false));
        assertEquals(16,restricted.membership(users.get(5L),true));
    }

    private static Map<String,Object> task(String side,long user,String status,Integer qty) {
        Map<String,Object> row=new HashMap<>();
        row.put("side",side);row.put("userId",user);row.put("status",status);row.put("qty",qty);
        return row;
    }
    @Test public void replacementKeepsSubmittedSideAndExcludesCurrentPeople() {
        Map<Long,User> users=new HashMap<>();
        users.put(1L,user(1,8,true)); // admin
        users.put(2L,user(2,8,false)); // supervisor
        users.put(3L,user(3,8,false));
        users.put(4L,user(4,8,false));
        users.put(5L,user(5,7,false)); // previous department
        users.put(6L,user(6,9,false)); // unrelated
        Candidates c=new Candidates(users,8,7,Collections.emptyList());
        List<Map<String,Object>> pair=Arrays.asList(task("SEND",3,"SUBMITTED",0),task("RECEIVE",4,"ACCEPTED",null));
        assertTrue(c.replacements(2,true,pair).isEmpty());
        assertTrue(c.replacements(2,false,pair).isEmpty());
        users.put(7L,user(7,8,false));
        List<Map<String,Object>> available=c.replacements(2,false,pair);
        assertEquals(1,available.size());
        assertEquals(7,num(available.get(0),"userId"));
        assertEquals(8,num(available.get(0),"workshopId"));
        assertNull(c.worker(2,1,false));
        assertNull(c.worker(2,2,false));
        assertNull(c.worker(2,5,false));
        assertNull(c.worker(2,6,true));
    }
    @Test public void activeSenderMustLeaveTheOnlyReceiverForTheBlockedSide() {
        Map<Long,User> users=new HashMap<>();
        users.put(3L,user(3,17,false));
        users.put(4L,user(4,20,false));
        Candidates c=new Candidates(users,20,17,Collections.emptyList());
        List<Map<String,Object>> pair=Arrays.asList(task("SEND",3,"ACCEPTED",null),task("RECEIVE",81,"NEW",null));
        pair.get(1).put("unavailable",true);
        assertTrue(c.replacements(2,true,pair).isEmpty());
        assertEquals(4,num(c.replacements(2,false,pair).get(0),"userId"));
        users.get(3L).workshops.put(20L,"shop20");
        assertEquals(4,num(c.replacements(2,true,pair).get(0),"userId"));
        pair.set(0,task("SEND",4,"SUBMITTED",120));
        assertEquals(3,num(c.replacements(2,false,pair).get(0),"userId"));
    }
    @Test public void outgoingReceiverCanReplaceTheBlockedSenderAfterTheFirstChange() {
        Map<Long,User> users=new HashMap<>();
        users.put(3L,user(3,20,false));
        users.put(4L,user(4,20,false));
        Candidates c=new Candidates(users,20,17,Collections.emptyList());
        List<Map<String,Object>> pair=Arrays.asList(task("SEND",80,"NEW",null),task("RECEIVE",3,"ACCEPTED",null));
        pair.get(0).put("unavailable",true);
        assertEquals(4,num(c.replacements(2,false,pair).get(0),"userId"));
        pair.set(1,task("RECEIVE",4,"SUBMITTED",0));
        assertEquals(3,num(c.replacements(2,true,pair).get(0),"userId"));
    }
    @Test public void bothFormerAssigneesUnavailableReplaceOneSideAtATime() {
        Map<Long,User> users=new HashMap<>();
        users.put(2L,user(2,20,false));
        users.put(3L,user(3,17,false));
        users.put(4L,user(4,20,false));
        Candidates c=new Candidates(users,20,17,Collections.emptyList());
        List<Map<String,Object>> pair=Arrays.asList(task("SEND",80,"NEW",null),task("RECEIVE",81,"NEW",null));
        pair.forEach(t->t.put("unavailable",true));
        Map<String,Object> row=new HashMap<>();
        row.put("role","SUPERVISOR");row.put("rawStatus","ACTIVE");row.put("type","CHECK");
        assertTrue(CoordinationRead.actions(row,pair).contains("reassign"));
        assertEquals(1,c.replacements(2,false,pair).size());
        assertEquals(1,c.replacements(2,true,pair).size());
        assertEquals(3,num(c.replacements(2,true,pair).get(0),"userId"));
        users.remove(3L);
        assertTrue(c.replacements(2,true,pair).isEmpty());
        assertTrue(c.replacements(2,false,pair).isEmpty());
        users.put(3L,user(3,17,false));
        pair.set(1,task("RECEIVE",4,"NEW",null));
        List<Map<String,Object>> choices=c.replacements(2,true,pair);
        assertEquals(1,choices.size());
        assertEquals(3,num(choices.get(0),"userId"));
        assertEquals(17,num(choices.get(0),"workshopId"));
        assertTrue(c.replacements(2,false,pair).isEmpty());
    }
}
