package com.forgeflow.mes.staff;

import com.forgeflow.common.core.domain.TreeSelect;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.BadgeOrderFlowMysqlTest;
import com.forgeflow.system.mapper.SysMenuMapper;
import com.forgeflow.system.mapper.SysRoleMapper;
import com.forgeflow.system.mapper.SysRoleMenuMapper;
import com.forgeflow.system.mapper.SysUserMapper;
import com.forgeflow.system.service.impl.SysMenuServiceImpl;
import com.forgeflow.system.service.impl.SysRoleServiceImpl;
import org.junit.Assume;
import org.junit.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.*;
import static com.forgeflow.mes.staff.StaffInput.*;
import static org.junit.Assert.*;

/** Rollback-only service test on the explicitly pinned disposable migrated database. */
public class StaffRoleServiceMysqlTest {
    private void login(long id) {
        SysUser user=new SysUser(id); user.setUserName("staff-role-test");
        LoginUser auth=new LoginUser(id,null,user,Collections.emptySet());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(auth,null,auth.getAuthorities()));
    }

    private StaffRoleService service(DataSource source,List<Long> revoked) throws Exception {
        SqlSessionFactoryBean factory=new SqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setTypeAliasesPackage("com.forgeflow.common.core.domain.entity,com.forgeflow.system.domain");
        factory.setMapperLocations(new ClassPathResource("mapper/system/SysMenuMapper.xml"),
                new ClassPathResource("mapper/system/SysUserMapper.xml"),
                new ClassPathResource("mapper/system/SysRoleMapper.xml"),new ClassPathResource("mapper/system/SysRoleMenuMapper.xml"));
        SqlSessionTemplate mapper=new SqlSessionTemplate(factory.getObject());
        SysMenuServiceImpl menus=new SysMenuServiceImpl();
        ReflectionTestUtils.setField(menus,"menuMapper",mapper.getMapper(SysMenuMapper.class));
        ReflectionTestUtils.setField(menus,"roleMapper",mapper.getMapper(SysRoleMapper.class));
        SysRoleServiceImpl roles=new SysRoleServiceImpl();
        ReflectionTestUtils.setField(roles,"roleMapper",mapper.getMapper(SysRoleMapper.class));
        ReflectionTestUtils.setField(roles,"roleMenuMapper",mapper.getMapper(SysRoleMenuMapper.class));
        return new StaffRoleService(new JdbcTemplate(source),menus,roles,new StaffSessionRevoker(null,null,mapper.getMapper(SysUserMapper.class)) {
            @Override void revokeAfterCommit(Set<Long> userIds) { revoked.addAll(userIds); }
        });
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> form(Map<String,Object> context) {return (Map<String,Object>)context.get("role");}

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> employees(Map<String,Object> preview) {return (List<Map<String,Object>>)preview.get("employees");}

    private Map<String,Object> request(Map<String,Object> context,List<Long> permissions) {
        Map<String,Object> form=form(context);
        return map("version",context.get("version"),"roleName",form.get("roleName"),"roleKey",form.get("roleKey"),
            "roleSort",form.get("roleSort"),"status",form.get("status"),"menuCheckStrictly",form.get("menuCheckStrictly"),"menuIds",permissions);
    }

    private Long createRole(StaffRoleService roles,String key,List<Long> menus) {
        return number(form(roles.create(map("roleName",key,"roleKey",key,"roleSort",101,"status","0",
            "menuCheckStrictly",true,"menuIds",menus))).get("roleId"));
    }

    private Long createUser(JdbcTemplate db,String name) {
        db.update("INSERT INTO sys_user(user_name,nick_name) VALUES (?,?)",name,name);
        return db.queryForObject("SELECT user_id FROM sys_user WHERE user_name=?",Long.class,name);
    }

    // The first write of the legacy role-assignment path, on an independent connection.
    private void tryGrant(TransactionTemplate other,JdbcTemplate db,Long user,Long role) {
        other.executeWithoutResult(tx->{
            tx.setRollbackOnly();
            db.execute("SET SESSION innodb_lock_wait_timeout=1");
            assertEquals(1,db.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",user,role));
        });
    }

    @SuppressWarnings("unchecked")
    @Test public void roleSaveLocksNewMembershipUntilTheTransactionEnds() throws Exception {
        Assume.assumeTrue("Requires disposable migrated forgeflow_test and pinned server UUID",
            System.getenv("FORGEFLOW_FLOW_TEST_URL")!=null&&System.getenv("FORGEFLOW_TEST_SERVER_UUID")!=null);
        DataSource source=new BadgeOrderFlowMysqlTest.Config().dataSource();
        JdbcTemplate db=new JdbcTemplate(source);
        StaffRoleService roles=service(source,new ArrayList<>());
        DataSourceTransactionManager manager=new DataSourceTransactionManager(source);
        TransactionDefinition save=new AnnotationTransactionAttributeSource().getTransactionAttribute(
            StaffRoleService.class.getMethod("update",Long.class,Map.class),StaffRoleService.class);
        assertNotNull(save);
        TransactionTemplate other=new TransactionTemplate(manager);
        other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        String name="role_race_"+UUID.randomUUID().toString().substring(0,10);
        try {
            login(1);
            Long role=db.queryForObject("SELECT role_id FROM sys_role WHERE role_key='plating_operator' AND del_flag='0'",Long.class);
            Long menu=db.queryForObject("SELECT MIN(menu_id) FROM sys_menu WHERE status='0' AND menu_type IN ('M','C') AND (perms IS NULL OR perms='')",Long.class);
            assertNotNull(menu);
            Map<String,Object> current=roles.detail(role);
            List<Long> selection=new ArrayList<>((List<Long>)current.get("checkedKeys"));
            if(!selection.remove(menu)) selection.add(menu);
            Map<String,Object> edit=request(current,selection);
            edit.put("impactVersion",roles.preview(role,edit).get("impactVersion"));
            // Preview happens outside the save transaction, just as in the two HTTP calls.
            new TransactionTemplate(manager,save).executeWithoutResult(tx->{
                tx.setRollbackOnly();
                Long user=createUser(db,name);
                tryGrant(other,db,user,role);
                roles.update(role,edit);
                DataAccessException blocked=assertThrows(DataAccessException.class,()->tryGrant(other,db,user,role));
                assertTrue(blocked.getMostSpecificCause() instanceof SQLException);
                assertEquals(1205,((SQLException)blocked.getMostSpecificCause()).getErrorCode());
            });
            assertEquals(Integer.valueOf(0),db.queryForObject("SELECT COUNT(*) FROM sys_user WHERE user_name=?",Integer.class,name));
            assertEquals(current.get("version"),roles.detail(role).get("version"));
        } finally { SecurityContextHolder.clearContext(); }
    }

    @SuppressWarnings("unchecked")
    @Test public void originalTreeParentGrantsAndEmployeeImpactRemainAccurate() throws Exception {
        Assume.assumeTrue("Requires disposable migrated forgeflow_test and pinned server UUID",
            System.getenv("FORGEFLOW_FLOW_TEST_URL")!=null&&System.getenv("FORGEFLOW_TEST_SERVER_UUID")!=null);
        DataSource source=new BadgeOrderFlowMysqlTest.Config().dataSource();
        JdbcTemplate db=new JdbcTemplate(source);
        List<Long> revoked=new ArrayList<>();
        StaffRoleService roles=service(source,revoked);
        String suffix=UUID.randomUUID().toString().replace("-","").substring(0,10);
        try {
            login(1);
            new TransactionTemplate(new DataSourceTransactionManager(source)).execute(tx->{
                tx.setRollbackOnly();
                Map<String,Object> empty=roles.createContext();
                List<TreeSelect> tree=(List<TreeSelect>)empty.get("menus");
                assertFalse(tree.isEmpty());
                assertTrue(((List<?>)empty.get("permissionItems")).size()>=tree.size());
                Long permission=db.queryForObject("SELECT MIN(menu_id) FROM sys_menu WHERE perms='mes:order:artwork:read' AND status='0'",Long.class);
                assertNotNull(permission);
                Long parent=db.queryForObject("SELECT MIN(p.menu_id) FROM sys_menu p JOIN sys_menu c ON c.parent_id=p.menu_id WHERE p.status='0' AND (p.perms IS NULL OR p.perms='')",Long.class);
                assertNotNull(parent);
                List<Long> original=Arrays.asList(parent,permission);
                Long target=createRole(roles,"role_edit_"+suffix,original);
                Long redundant=createRole(roles,"role_dup_"+suffix,Collections.singletonList(permission));
                Long retired=createRole(roles,"role_old_"+suffix,Collections.singletonList(permission));
                db.update("UPDATE sys_role SET del_flag='2' WHERE role_id=?",retired);
                String historicalName=" 历史角色 "+suffix+" ";
                db.update("UPDATE sys_role SET role_name=? WHERE role_id IN (?,?)",historicalName,target,redundant);
                db.update("UPDATE sys_role SET data_scope='2',dept_check_strictly=0,remark='保留历史备注' WHERE role_id=?",target);
                db.update("INSERT INTO sys_role_dept(role_id,dept_id) VALUES (?,?)",target,1L);
                Long first=createUser(db,"re_a_"+suffix), second=createUser(db,"re_b_"+suffix),third=createUser(db,"re_c_"+suffix);
                db.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?),(?,?),(?,?)",first,target,second,target,second,redundant);
                // A soft-deleted role can still have status 0 and historical user/menu bindings.
                db.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",first,retired);
                Map<String,Object> current=roles.detail(target);
                assertTrue(same(original,(List<Long>)current.get("checkedKeys")));
                Map<String,Object> noop=request(current,original);
                Map<String,Object> nochange=roles.preview(target,noop);
                assertFalse((Boolean)nochange.get("changed"));
                noop.put("impactVersion",nochange.get("impactVersion"));
                roles.update(target,noop);
                assertTrue(revoked.isEmpty());
                assertTrue(same(original,db.queryForList("SELECT menu_id FROM sys_role_menu WHERE role_id=?",Long.class,target)));

                Long stamping=db.queryForObject("SELECT MIN(menu_id) FROM sys_menu WHERE perms='mes:stamping:work' AND status='0'",Long.class);
                Map<String,Object> incompatible=roles.preview(target,request(current,Arrays.asList(parent,permission,stamping)));
                assertTrue(((List<?>)incompatible.get("blocking")).stream().anyMatch(s->s.toString().contains("re_a_"+suffix)));

                Map<String,Object> edit=request(roles.detail(target),Collections.singletonList(parent));
                Map<String,Object> preview=roles.preview(target,edit);
                assertEquals(1,((List<?>)preview.get("removed")).size());
                assertEquals(2,employees(preview).size());
                Map<String,Object> lost=employees(preview).stream().filter(r->first.equals(r.get("userId"))).findFirst().get();
                Map<String,Object> kept=employees(preview).stream().filter(r->second.equals(r.get("userId"))).findFirst().get();
                assertEquals(Boolean.TRUE,lost.get("changed"));
                assertEquals(Collections.singleton("mes:order:artwork:read"),lost.get("removedPermissions"));
                assertEquals(Collections.emptySet(),lost.get("addedPermissions"));
                assertEquals(Boolean.FALSE,kept.get("changed"));
                assertEquals(Collections.emptySet(),kept.get("removedPermissions"));
                assertEquals(Collections.emptySet(),kept.get("addedPermissions"));
                edit.put("impactVersion",preview.get("impactVersion"));
                db.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",third,target);
                assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->roles.update(target,edit)).getCode());
                db.update("DELETE FROM sys_user_role WHERE user_id=? AND role_id=?",third,target);
                edit.remove("impactVersion");
                edit.put("impactVersion",roles.preview(target,edit).get("impactVersion"));
                roles.update(target,edit);
                assertEquals(Collections.singletonList(first),revoked);
                assertEquals(Arrays.asList(1L,0L,0L),db.queryForList(
                    "SELECT auth_version FROM sys_user WHERE user_id IN (?,?,?) ORDER BY user_id",Long.class,first,second,third));
                assertEquals(Collections.singletonList(parent),db.queryForList("SELECT menu_id FROM sys_role_menu WHERE role_id=?",Long.class,target));
                Map<String,Object> roleRow=db.queryForMap("SELECT role_name,role_key,data_scope,dept_check_strictly,remark FROM sys_role WHERE role_id=?",target);
                assertEquals(historicalName,roleRow.get("role_name"));
                assertEquals("role_edit_"+suffix,roleRow.get("role_key"));
                assertEquals("2",roleRow.get("data_scope"));
                assertFalse(enabled(roleRow.get("dept_check_strictly")));
                assertEquals("保留历史备注",roleRow.get("remark"));
                assertEquals(Collections.singletonList(1L),db.queryForList("SELECT dept_id FROM sys_role_dept WHERE role_id=?",Long.class,target));
                assertEquals(Arrays.asList(target,redundant),db.queryForList("SELECT role_id FROM sys_user_role WHERE user_id=? ORDER BY role_id",Long.class,second));
                assertEquals(Arrays.asList(target,retired),db.queryForList("SELECT role_id FROM sys_user_role WHERE user_id=? ORDER BY role_id",Long.class,first));
                assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM sys_role_menu WHERE role_id=?",Integer.class,redundant).intValue());
                assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->roles.update(target,edit)).getCode());

                Map<String,Object> invalid=request(roles.detail(target),Collections.singletonList(parent));
                invalid.put("roleKey","admin");
                assertEquals(Integer.valueOf(400),assertThrows(ServiceException.class,()->roles.preview(target,invalid)).getCode());
                Map<String,Object> adminRole=request(roles.detail(1L),Collections.emptyList());
                assertEquals(Integer.valueOf(400),assertThrows(ServiceException.class,()->roles.preview(1L,adminRole)).getCode());

                Long plate=db.queryForObject("SELECT role_id FROM sys_role WHERE role_key='plating_operator' AND del_flag='0'",Long.class);
                Map<String,Object> plateDetail=roles.detail(plate);
                Map<String,Object> disable=request(plateDetail,(List<Long>)plateDetail.get("checkedKeys"));
                disable.put("status","1");
                Map<String,Object> blocked=roles.preview(plate,disable);
                assertTrue(Boolean.TRUE.equals(blocked.get("blocked")));
                assertFalse(((List<?>)blocked.get("blocking")).isEmpty());
                disable.put("impactVersion",blocked.get("impactVersion"));
                assertThrows(ServiceException.class,()->roles.update(plate,disable));
                assertEquals("0",db.queryForObject("SELECT status FROM sys_role WHERE role_id=?",String.class,plate));
                return null;
            });
            login(8);
            assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,roles::list).getCode());
            assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,()->roles.detail(1L)).getCode());
        } finally {SecurityContextHolder.clearContext();}
    }
}
