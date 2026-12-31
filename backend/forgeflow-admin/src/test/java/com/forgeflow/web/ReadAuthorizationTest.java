package com.forgeflow.web;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.framework.web.service.PermissionService;
import com.forgeflow.mes.pro.controller.ProWorkorderController;
import com.forgeflow.mes.pro.controller.mobile.ProWorkorderMobController;
import com.forgeflow.mes.pro.domain.ProWorkorder;
import com.forgeflow.mes.md.controller.MdWorkshopController;
import com.forgeflow.mes.md.domain.MdWorkshop;
import com.forgeflow.mes.badge.controller.BadgeOrderFlowController;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.web.controller.system.SysUserController;
import org.junit.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.method.configuration.EnableGlobalMethodSecurity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.aop.framework.Advised;
import java.lang.reflect.*;
import java.util.*;

public class ReadAuthorizationTest {
    private AnnotationConfigApplicationContext context;
    @Configuration
    @EnableGlobalMethodSecurity(prePostEnabled=true, proxyTargetClass=true)
    static class Config {
        @Bean(name="ss") public PermissionService permissions(){return new PermissionService();}
        @Bean public ProWorkorderController orders(){return spy(new ProWorkorderController());}
        @Bean public ProWorkorderMobController mobile(){return spy(new ProWorkorderMobController());}
        @Bean public MdWorkshopController workshops(){return spy(new MdWorkshopController());}
        @Bean public SysUserController users(){return spy(new SysUserController());}
        @Bean public BadgeOrderFlowService flowService(){return mock(BadgeOrderFlowService.class);}
        @Bean public BadgeOrderFlowController flow(){return new BadgeOrderFlowController(flowService());}
    }
    @Before public void setup(){
        context=new AnnotationConfigApplicationContext();
        Set<Class<?>> types=new HashSet<>();
        for(Class<?> controller:new Class<?>[]{ProWorkorderController.class,ProWorkorderMobController.class,MdWorkshopController.class,SysUserController.class}){
            for(Field field:controller.getDeclaredFields()){
                if(field.isAnnotationPresent(org.springframework.beans.factory.annotation.Autowired.class) && types.add(field.getType()))
                    context.getBeanFactory().registerSingleton("dependency"+types.size(),mock(field.getType()));
            }
        }
        context.register(Config.class);context.refresh();
    }
    @After public void cleanup(){SecurityContextHolder.clearContext();context.close();}
    private void login(String...permissions){
        SysUser user=new SysUser();user.setUserId(7L);user.setUserName("employee");
        LoginUser principal=new LoginUser(7L,103L,user,new HashSet<>(Arrays.asList(permissions)));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal,"test",Collections.emptyList()));
    }
    // Invoke real Spring method-security proxies. Stub only the business method, after
    // authorization; no database data or unrelated business writes are involved.
    private void verify(Class<?> type,String name,Class<?> argType,String permission,String... additional) throws Exception {
        Object bean=context.getBean(type),target=((Advised)bean).getTargetSource().getTarget();
        Method method=argType==null?type.getMethod(name):type.getMethod(name,argType);
        Object[] args=argType==null?new Object[0]:new Object[]{argType==Long.class?999L:argType.newInstance()};
        method.invoke(doReturn(null).when(target),args);
        for(String[] denied:new String[][]{ {},{"badge:progress:board"},{"badge:flow:receive"},{"system:user:query"}}){
            if(Arrays.asList(denied).contains(permission))continue;
            login(denied);
            try{method.invoke(bean,args);fail("Expected denial: "+name);}catch(InvocationTargetException e){assertTrue(e.getCause().toString(),e.getCause() instanceof AccessDeniedException);}
        }
        for(String allowed:concat(permission,additional)){login(allowed);assertNull(method.invoke(bean,args));}
        login("*:*:*");assertNull(method.invoke(bean,args));
    }
    private List<String> concat(String first,String[]rest){List<String> r=new ArrayList<>();r.add(first);r.addAll(Arrays.asList(rest));return r;}
    @Test public void orderList()throws Exception{verify(ProWorkorderController.class,"list",ProWorkorder.class,"mes:pro:workorder:list");}
    @Test public void orderTaskList()throws Exception{verify(ProWorkorderController.class,"listWithTaskJson",ProWorkorder.class,"mes:pro:workorder:list");}
    @Test public void orderDetail()throws Exception{verify(ProWorkorderController.class,"getInfo",Long.class,"mes:pro:workorder:query");}
    @Test public void orderHome()throws Exception{verify(ProWorkorderController.class,"getHomeList",ProWorkorder.class,"mes:pro:workorder:list");}
    @Test public void mobileList()throws Exception{verify(ProWorkorderMobController.class,"list",ProWorkorder.class,"mes:pro:workorder:list");}
    @Test public void mobileUnpaged()throws Exception{verify(ProWorkorderMobController.class,"listWithoutPage",ProWorkorder.class,"mes:pro:workorder:list");}
    @Test public void workshopList()throws Exception{verify(MdWorkshopController.class,"list",MdWorkshop.class,"mes:md:workshop:list");}
    @Test public void workshopSelector()throws Exception{verify(MdWorkshopController.class,"listAll",null,"mes:md:workshop:list","system:user:add","system:user:edit");}
    @Test public void userList()throws Exception{verify(SysUserController.class,"list",SysUser.class,"system:user:list");}
    @Test public void employeeTimelineRequiresAssignment(){
        BadgeOrderFlowService service=context.getBean(BadgeOrderFlowService.class);
        BadgeOrderFlowController controller=context.getBean(BadgeOrderFlowController.class);
        login("badge:flow:receive");
        when(service.assigned(100L,7L)).thenReturn(false);
        try{controller.timeline(100L);fail("unassigned read");}catch(ServiceException expected){assertEquals(Integer.valueOf(403),expected.getCode());}
        org.mockito.Mockito.verify(service,never()).timeline(anyLong());
        when(service.assigned(100L,7L)).thenReturn(true);when(service.timeline(100L)).thenReturn(Collections.emptyList());
        assertNotNull(controller.timeline(100L));
        org.mockito.Mockito.verify(service,times(1)).timeline(100L);
    }
    @Test public void boardTimelineRemainsReadOnly(){
        login("badge:progress:board");
        BadgeOrderFlowService service=context.getBean(BadgeOrderFlowService.class);
        when(service.timeline(100L)).thenReturn(Collections.emptyList());
        assertNotNull(context.getBean(BadgeOrderFlowController.class).timeline(100L));
        org.mockito.Mockito.verify(service,never()).assigned(anyLong(),anyLong());
    }
}
