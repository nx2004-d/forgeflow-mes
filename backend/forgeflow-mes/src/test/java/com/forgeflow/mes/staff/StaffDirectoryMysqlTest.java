package com.forgeflow.mes.staff;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.JdbcJson;
import com.forgeflow.mes.badge.BadgeOrderFlowMysqlTest;
import com.forgeflow.mes.badge.mapper.BadgeUserDepartmentMapper;
import com.forgeflow.mes.badge.service.impl.BadgeUserDepartmentServiceImpl;
import com.forgeflow.mes.md.mapper.MdWorkshopMapper;
import com.forgeflow.mes.pro.mapper.ProUserWorkstationMapper;
import com.forgeflow.system.mapper.SysUserMapper;
import com.forgeflow.system.mapper.SysUserPostMapper;
import com.forgeflow.system.mapper.SysUserRoleMapper;
import com.forgeflow.system.service.impl.SysUserServiceImpl;
import org.junit.Test;
import org.junit.Assume;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.util.*;
import static org.junit.Assert.*;
import static com.forgeflow.mes.staff.StaffInput.*;

/** Exercises real MyBatis account and workshop writes in a rollback-only test
 * transaction against the explicitly pinned disposable integration database. */
public class StaffDirectoryMysqlTest {
    private SqlSessionTemplate mapper(DataSource source) throws Exception {
        SqlSessionFactoryBean factory=new SqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setTypeAliasesPackage("com.forgeflow.common.core.domain.entity,com.forgeflow.system.domain,com.forgeflow.mes.badge.domain,com.forgeflow.mes.md.domain,com.forgeflow.mes.pro.domain");
        factory.setMapperLocations(
            new ClassPathResource("mapper/system/SysUserMapper.xml"),
            new ClassPathResource("mapper/system/SysUserRoleMapper.xml"),
            new ClassPathResource("mapper/system/SysUserPostMapper.xml"),
            new ClassPathResource("mapper/badge/BadgeUserDepartmentMapper.xml"),
            new ClassPathResource("mapper/md/MdWorkshopMapper.xml"),
            new ClassPathResource("mapper/pro/ProUserWorkstationMapper.xml"));
        return new SqlSessionTemplate(factory.getObject());
    }
    private StaffDirectoryService directory(DataSource source,SqlSessionTemplate mapper,List<Long> revoked) {
        SysUserServiceImpl users=new SysUserServiceImpl();
        ReflectionTestUtils.setField(users,"userMapper",mapper.getMapper(SysUserMapper.class));
        ReflectionTestUtils.setField(users,"userRoleMapper",mapper.getMapper(SysUserRoleMapper.class));
        ReflectionTestUtils.setField(users,"userPostMapper",mapper.getMapper(SysUserPostMapper.class));
        BadgeUserDepartmentServiceImpl scope=new BadgeUserDepartmentServiceImpl();
        ReflectionTestUtils.setField(scope,"userDepartmentMapper",mapper.getMapper(BadgeUserDepartmentMapper.class));
        ReflectionTestUtils.setField(scope,"workshopMapper",mapper.getMapper(MdWorkshopMapper.class));
        return new StaffDirectoryService(new JdbcTemplate(source),users,scope,new StaffSessionRevoker(null,null,mapper.getMapper(SysUserMapper.class)) {
            @Override void revokeAfterCommit(Set<Long> userIds) { revoked.addAll(userIds); }
        });
    }
    private long authVersion(JdbcTemplate db,long userId) {
        return db.queryForObject("SELECT auth_version FROM sys_user WHERE user_id=?",Long.class,userId);
    }
    private static void login(long id){
        SysUser user=new SysUser(id); user.setUserName("staff-test");
        LoginUser auth=new LoginUser(id,null,user,Collections.emptySet());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(auth,null,auth.getAuthorities()));
    }

    @Test public void handoffPositionsHaveOnlyTheExpectedEffectivePermissionsAndScopes() {
        Assume.assumeTrue("Requires disposable migrated forgeflow_test and pinned server UUID",
            System.getenv("FORGEFLOW_FLOW_TEST_URL")!=null&&System.getenv("FORGEFLOW_TEST_SERVER_UUID")!=null);
        JdbcTemplate db=new JdbcTemplate(new BadgeOrderFlowMysqlTest.Config().dataSource());
        assertPosition(db,"STAMPING","铁铜制胚员","FORGEFLOW-N005",
            "badge:flow:receive,mes:stamping:produce:iron,mes:stamping:produce:other");
        assertPosition(db,"COLORING","上色派工员","FORGEFLOW-N011",
            "mes:coloring:assign");
        assertPosition(db,"PRINTING","印刷回厂品检员","FORGEFLOW-N017",
            "badge:flow:receive,mes:route:inspect");
        assertPosition(db,"PLATING","电镀前补报审批员","FORGEFLOW-N008",
            "mes:coating:reconcile");
        assertPosition(db,"PLATING","电镀后补报审批员","FORGEFLOW-N009",
            "mes:coating:reconcile");
        assertPosition(db,"PLATING","电镀作业及复核员","FORGEFLOW-N008,FORGEFLOW-N009",
            "badge:flow:receive,mes:coating:review,mes:plating:manage,mes:plating:work,mes:route:inspect");
        assertPosition(db,"COLORING","上色异常收货员","FORGEFLOW-N011",
            "badge:flow:receive");
        assertPosition(db,"SALES","售后判责员","",
            "mes:service:judge");
    }

    private static void assertPosition(JdbcTemplate db,String department,String name,String workshops,String permissions) {
        Map<String,Object> row=db.queryForMap("SELECT role_ids,workshop_ids FROM mes_staff_template "
            +"WHERE department_code=? AND name=? AND enabled=1",department,name);
        new StaffGrantPolicy(db).validate(jsonIds(row.get("role_ids")),jsonIds(row.get("workshop_ids")));
        assertEquals(name,workshops,db.queryForObject("SELECT COALESCE(GROUP_CONCAT(workshop_code ORDER BY workshop_code),'') "
            +"FROM md_workshop WHERE JSON_CONTAINS(?,CAST(workshop_id AS JSON))",String.class,JdbcJson.text(row.get("workshop_ids"))));
        assertEquals(name,permissions,db.queryForObject("SELECT GROUP_CONCAT(m.perms ORDER BY m.perms) FROM sys_role_menu rm "
            +"JOIN sys_menu m USING(menu_id) WHERE m.status='0' AND JSON_CONTAINS(?,CAST(rm.role_id AS JSON))",
            String.class,JdbcJson.text(row.get("role_ids"))));
    }

    @SuppressWarnings("unchecked")
    @Test public void defaultCustomKeepAndPreviewPreserveActualAssignments() throws Exception {
        Assume.assumeTrue("Requires disposable migrated forgeflow_test and pinned server UUID",
            System.getenv("FORGEFLOW_FLOW_TEST_URL")!=null&&System.getenv("FORGEFLOW_TEST_SERVER_UUID")!=null);
        DataSource source=new BadgeOrderFlowMysqlTest.Config().dataSource();
        JdbcTemplate db=new JdbcTemplate(source);
        List<Long> revoked=new ArrayList<>();
        StaffDirectoryService directory=directory(source,mapper(source),revoked);
        long template=db.queryForObject("SELECT id FROM mes_staff_template WHERE department_code='PLATING' AND name='电镀员'",Long.class);
        Map<String,Object> base=db.queryForMap("SELECT * FROM mes_staff_template WHERE id=?",template);
        List<Long> expectedRoles=jsonIds(base.get("role_ids")),expectedNodes=jsonIds(base.get("workshop_ids"));
        assertEquals(2,expectedRoles.size()); assertEquals(2,expectedNodes.size());
        Long qc=db.queryForObject("SELECT role_id FROM sys_role WHERE role_key='staff_v1_plating_qc' AND del_flag='0'",Long.class);
        try {
            login(1);
            new TransactionTemplate(new DataSourceTransactionManager(source)).execute(tx->{
                tx.setRollbackOnly();
                String name="staff_"+UUID.randomUUID().toString().substring(0,10);
                Map<String,Object> request=map("userName",name,"nickName",name,"password","Test-Only-2026","status","0",
                    "departmentCode","PLATING","templateId",template,"templateVersion",number(base.get("version")),"mode","DEFAULT");
                Map<String,Object> saved=directory.saveEmployee(null,request);
                long employee=number(saved.get("userId"));
                assertEquals(0L,authVersion(db,employee));
                assertEquals("DEFAULT",saved.get("mode")); assertTrue(same(expectedRoles,(List<Long>)saved.get("roleIds")));
                assertTrue(same(expectedNodes,(List<Long>)saved.get("workshopIds")));
                assertFalse(saved.containsKey("password"));
                List<Long> customRoles=new ArrayList<>(expectedRoles); customRoles.add(qc);
                Map<String,Object> edit=map("nickName",name,"status","0","departmentCode","PLATING","templateId",template,
                    "templateVersion",number(base.get("version")),"mode","CUSTOM","version",saved.get("version"),
                    "roleIds",customRoles,"workshopIds",expectedNodes);
                Map<String,Object> custom=directory.saveEmployee(employee,edit);
                assertEquals(1L,authVersion(db,employee));
                assertEquals("CUSTOM",custom.get("mode")); assertTrue(same(customRoles,(List<Long>)custom.get("roleIds")));
                assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->directory.saveEmployee(employee,edit)).getCode());
                Map<String,Object> preview=directory.preview(template,map("version",number(base.get("version")),"roleIds",expectedRoles,"workshopIds",expectedNodes));
                assertTrue(((List<Map<String,Object>>)preview.get("rows")).stream()
                    .anyMatch(r->number(r.get("userId"))==employee&&Boolean.TRUE.equals(r.get("changed"))));
                edit.put("version",custom.get("version"));
                edit.put("workshopIds",Collections.singletonList(expectedNodes.get(0)));
                Map<String,Object> narrowed=directory.saveEmployee(employee,edit);
                assertEquals(2L,authVersion(db,employee));
                edit.put("version",narrowed.get("version"));
                edit.put("nickName",name+"_new");
                directory.saveEmployee(employee,edit);
                assertEquals(2L,authVersion(db,employee));
                // A retired extra assignment is explicitly retained on KEEP.
                long retired=db.queryForObject("SELECT workshop_id FROM md_workshop WHERE workshop_code='FORGEFLOW-D002'",Long.class);
                db.update("UPDATE md_workshop SET enable_flag='N' WHERE workshop_id=?",retired);
                db.update("INSERT INTO badge_user_department(user_id,workshop_id,primary_flag) VALUES(?,?,'N')",employee,retired);
                List<Map<String,Object>> before=db.queryForList("SELECT * FROM badge_user_department WHERE user_id=? ORDER BY workshop_id",employee);
                String changedVersion=(String)directory.employeeDetail(employee).get("version");
                Map<String,Object> preserved=directory.saveEmployee(employee,map("nickName",name,"status","1","departmentCode","PLATING",
                    "templateId",null,"mode","KEEP","version",changedVersion));
                assertEquals("LEGACY",preserved.get("mode"));
                assertEquals(before,db.queryForList("SELECT * FROM badge_user_department WHERE user_id=? ORDER BY workshop_id",employee));
                assertTrue(same(customRoles,(List<Long>)preserved.get("roleIds")));
                assertEquals("1",preserved.get("status"));
                assertEquals(3L,authVersion(db,employee));
                // Reactivate, change roles and restore both workshops in one edit.
                Map<String,Object> restored=directory.saveEmployee(employee,map("nickName",name,"status","0",
                    "departmentCode","PLATING","templateId",template,"templateVersion",number(base.get("version")),
                    "mode","DEFAULT","version",preserved.get("version")));
                assertEquals("0",restored.get("status"));
                assertEquals(4L,authVersion(db,employee));
                assertEquals(Collections.nCopies(4,employee),revoked);
                assertThrows(ServiceException.class,()->directory.employeeDetail(1L));
                return null;
            });
            login(567L);
            assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,directory::catalog).getCode());
        } finally {SecurityContextHolder.clearContext();}
    }

    @Test public void renameAndResetPreserveIdentityAndAuthorizationAndInvalidateVersions() throws Exception {
        Assume.assumeTrue("Requires disposable migrated forgeflow_test and pinned server UUID",
            System.getenv("FORGEFLOW_FLOW_TEST_URL")!=null&&System.getenv("FORGEFLOW_TEST_SERVER_UUID")!=null);
        DataSource source=new BadgeOrderFlowMysqlTest.Config().dataSource();
        JdbcTemplate db=new JdbcTemplate(source);
        SqlSessionTemplate mapper=mapper(source);
        List<Long> revoked=new ArrayList<>();
        StaffDirectoryService directory=directory(source,mapper,revoked);
        try {
            login(1);
            new TransactionTemplate(new DataSourceTransactionManager(source)).execute(tx->{
                tx.setRollbackOnly();
                String name="staff_"+UUID.randomUUID().toString().substring(0,10);
                String newName=name+"_new";
                String oldPassword=UUID.randomUUID().toString().substring(0,16);
                String newPassword=UUID.randomUUID().toString().substring(0,16);
                Long template=db.queryForObject("SELECT id FROM mes_staff_template WHERE department_code='PLATING' AND name='电镀员'",Long.class);
                Map<String,Object> base=db.queryForMap("SELECT * FROM mes_staff_template WHERE id=?",template);
                Map<String,Object> created=directory.saveEmployee(null,map("userName",name,"nickName",name,"password",oldPassword,
                    "status","0","departmentCode","PLATING","templateId",template,"templateVersion",number(base.get("version")),"mode","DEFAULT"));
                Long employee=number(created.get("userId"));
                String otherPhone="139"+String.format(Locale.ROOT,"%08d",Math.floorMod(UUID.randomUUID().hashCode(),100000000));
                db.update("INSERT INTO sys_user(user_name,nick_name,phonenumber) VALUES(?,?,?)",name+"_taken",name+"_taken",otherPhone);
                db.update("INSERT INTO sys_user(user_name,nick_name,del_flag) VALUES(?,?,'2')",name+"_deleted",name+"_deleted");
                Long other=db.queryForObject("SELECT user_id FROM sys_user WHERE user_name=?",Long.class,name+"_taken");
                db.update("INSERT INTO pro_user_workstation(user_id,user_name,workstation_id) VALUES(?,?,1),(?,?,2)",employee,name,other,name);
                List<Map<String,Object>> rolesBefore=db.queryForList("SELECT * FROM sys_user_role WHERE user_id=? ORDER BY role_id",employee);
                List<Map<String,Object>> nodesBefore=db.queryForList("SELECT * FROM badge_user_department WHERE user_id=? ORDER BY workshop_id",employee);
                Map<String,Object> classificationBefore=db.queryForMap("SELECT * FROM mes_staff_employee WHERE user_id=?",employee);
                Map<String,Object> profileBefore=accountProfile(db,employee);
                String oldHash=db.queryForObject("SELECT password FROM sys_user WHERE user_id=?",String.class,employee);
                String version=(String)created.get("version");

                assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->directory.renameEmployee(employee,
                    map("version",version,"userName",name+"_taken"))).getCode());
                assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->directory.renameEmployee(employee,
                    map("version",version,"userName",name+"_deleted"))).getCode());
                assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->directory.renameEmployee(employee,
                    map("version",version,"userName",otherPhone))).getCode());
                assertEquals(Integer.valueOf(400),assertThrows(ServiceException.class,()->directory.renameEmployee(employee,
                    map("version",version,"userName","admin"))).getCode());
                assertThrows(ServiceException.class,()->directory.renameEmployee(employee,map("version",version,"userName","bad <name>")));
                assertThrows(ServiceException.class,()->directory.renameEmployee(1L,map("version",version,"userName",newName)));
                assertThrows(ServiceException.class,()->directory.resetEmployeePassword(1L,map("version",version,"password",newPassword)));
                assertTrue(revoked.isEmpty());
                assertEquals(0L,authVersion(db,employee));

                Map<String,Object> renamed=directory.renameEmployee(employee,map("version",version,"userName",newName));
                assertEquals(employee,renamed.get("userId"));
                assertEquals(newName,renamed.get("userName"));
                assertNotEquals(version,renamed.get("version"));
                assertEquals(Collections.singletonList(employee),revoked);
                assertEquals(1L,authVersion(db,employee));
                assertEquals(Integer.valueOf(0),db.queryForObject("SELECT COUNT(*) FROM sys_user WHERE user_name=?",Integer.class,name));
                assertTrue(oldHash.equals(db.queryForObject("SELECT password FROM sys_user WHERE user_id=?",String.class,employee)));
                assertEquals(name,db.queryForObject("SELECT user_name FROM pro_user_workstation WHERE user_id=?",String.class,employee));
                assertEquals(1,mapper.getMapper(ProUserWorkstationMapper.class).deleteByUserId(employee));
                assertEquals(Integer.valueOf(1),db.queryForObject("SELECT COUNT(*) FROM pro_user_workstation WHERE user_id=? AND user_name=?",Integer.class,other,name));

                assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->directory.resetEmployeePassword(employee,
                    map("version",version,"password",newPassword))).getCode());
                assertThrows(ServiceException.class,()->directory.resetEmployeePassword(employee,map("version",renamed.get("version"),"password","short")));
                Map<String,Object> reset=directory.resetEmployeePassword(employee,map("version",renamed.get("version"),"password",newPassword));
                assertFalse(reset.containsKey("password"));
                assertFalse(reset.containsKey("credential_revision"));
                assertNotEquals(renamed.get("version"),reset.get("version"));
                assertEquals(Arrays.asList(employee,employee),revoked);
                assertEquals(2L,authVersion(db,employee));
                assertEquals(0L,authVersion(db,other));
                String newHash=db.queryForObject("SELECT password FROM sys_user WHERE user_id=?",String.class,employee);
                assertFalse(SecurityUtils.matchesPassword(oldPassword,newHash));
                assertTrue(SecurityUtils.matchesPassword(newPassword,newHash));
                assertEquals(profileBefore,accountProfile(db,employee));
                assertEquals(classificationBefore,db.queryForMap("SELECT * FROM mes_staff_employee WHERE user_id=?",employee));
                assertEquals(rolesBefore,db.queryForList("SELECT * FROM sys_user_role WHERE user_id=? ORDER BY role_id",employee));
                assertEquals(nodesBefore,db.queryForList("SELECT * FROM badge_user_department WHERE user_id=? ORDER BY workshop_id",employee));
                assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->directory.renameEmployee(employee,
                    map("version",renamed.get("version"),"userName",name))).getCode());
                db.update("UPDATE sys_user SET del_flag='2' WHERE user_id=?",employee);
                assertEquals(Integer.valueOf(404),assertThrows(ServiceException.class,()->directory.renameEmployee(employee,
                    map("version",reset.get("version"),"userName",name))).getCode());
                assertEquals(Integer.valueOf(404),assertThrows(ServiceException.class,()->directory.resetEmployeePassword(employee,
                    map("version",reset.get("version"),"password",newPassword))).getCode());
                assertEquals(Arrays.asList(employee,employee),revoked);
                return null;
            });
            login(567L);
            assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,
                ()->directory.renameEmployee(7L,map("version","stale","userName","new_account"))).getCode());
            assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,
                ()->directory.resetEmployeePassword(7L,map("version","stale","password",UUID.randomUUID().toString().substring(0,16)))).getCode());
        } finally {SecurityContextHolder.clearContext();}
    }

    @SuppressWarnings("unchecked")
    @Test public void advancedEmployeeFiltersUseActualRolesBeforePagination() throws Exception {
        Assume.assumeTrue("Requires disposable migrated forgeflow_test and pinned server UUID",
            System.getenv("FORGEFLOW_FLOW_TEST_URL")!=null&&System.getenv("FORGEFLOW_TEST_SERVER_UUID")!=null);
        DataSource source=new BadgeOrderFlowMysqlTest.Config().dataSource();
        JdbcTemplate db=new JdbcTemplate(source);
        StaffDirectoryService directory=directory(source,mapper(source),new ArrayList<>());
        try {
            login(1);
            new TransactionTemplate(new DataSourceTransactionManager(source)).execute(tx->{
                tx.setRollbackOnly();
                String prefix="filter_"+UUID.randomUUID().toString().substring(0,8);
                Long plating=roleByKey(db,"plating_operator"),manager=roleByKey(db,"plating_manager"),coloring=roleByKey(db,"coloring_operator");
                db.update("UPDATE sys_role SET status='1' WHERE role_id=?",manager);
                db.update("INSERT INTO sys_role(role_name,role_key,role_sort,status,del_flag) VALUES(?,'plating_manager',130,'0','2')",prefix);
                Long deletedRole=db.queryForObject("SELECT role_id FROM sys_role WHERE role_name=?",Long.class,prefix);
                Long orphanRole=db.queryForObject("SELECT MAX(role_id)+1000 FROM sys_role",Long.class);

                Long first=filterEmployee(db,prefix+"_a","0","0",plating,manager);
                Long second=filterEmployee(db,prefix+"_b","1","0",plating,coloring);
                Long third=filterEmployee(db,prefix+"_c","0","0",coloring);
                Long noRole=filterEmployee(db,prefix+"_d","0","0");
                Long historical=filterEmployee(db,prefix+"_e","0","0",orphanRole,deletedRole);
                filterEmployee(db,prefix+"_f","0","2",plating);
                Long template=db.queryForObject("SELECT id FROM mes_staff_template WHERE department_code='PLATING' AND name='电镀员'",Long.class);
                db.update("INSERT INTO mes_staff_employee(user_id,department_code,template_id,mode,updated_by) VALUES(?,'PLATING',?,'LEGACY','filter-test')",first,template);
                List<Map<String,Object>> grantsBefore=db.queryForList("SELECT * FROM sys_user_role WHERE user_id IN (?,?,?,?) ORDER BY user_id,role_id",first,second,third,historical);

                Map<String,Object> catalog=directory.catalog();
                List<Map<String,Object>> roles=(List<Map<String,Object>>)catalog.get("roles");
                assertEquals("PLATING",StaffGrantPolicy.find(roles,plating).get("categoryCode"));
                assertEquals("PLATING",StaffGrantPolicy.find(roles,manager).get("categoryCode"));
                assertEquals(Boolean.FALSE,StaffGrantPolicy.find(roles,manager).get("enabled"));
                assertEquals("OTHER",StaffGrantPolicy.find(roles,deletedRole).get("categoryCode"));
                assertEquals("OTHER",StaffGrantPolicy.find(roles,orphanRole).get("categoryCode"));
                assertEquals(Boolean.FALSE,StaffGrantPolicy.find(roles,orphanRole).get("selectable"));
                List<Map<String,Object>> categories=(List<Map<String,Object>>)catalog.get("roleCategories");
                assertTrue(categories.stream().anyMatch(r->"OTHER".equals(r.get("code"))));
                assertTrue(categories.stream().anyMatch(r->"PLATING".equals(r.get("code"))));

                Map<String,Object> page=directory.employees(null,null,prefix,null,1,1,true,"PLATING",null);
                assertEquals(2L,number(page.get("total")).longValue());
                assertEquals(Collections.singletonList(first),employeeIds(page));
                assertEquals(Collections.singletonList(second),employeeIds(directory.employees(null,null,prefix,null,2,1,true,"PLATING",null)));
                assertEquals(Arrays.asList(first,second),employeeIds(directory.employees(null,null,prefix,null,1,10,true,null,plating)));
                assertEquals(Collections.singletonList(first),employeeIds(directory.employees("PLATING",template,prefix,"0",1,10,true,"PLATING",manager)));
                assertEquals(Collections.singletonList(second),employeeIds(directory.employees("UNCLASSIFIED",null,prefix,"1",1,10,true,"PLATING",plating)));
                assertEquals(Arrays.asList(third,second),employeeIds(directory.employees(null,null,prefix,null,1,10,true,"COLORING",null)));
                assertTrue(employeeIds(directory.employees(null,null,prefix,null,1,10,true,"COLORING",plating)).isEmpty());
                assertEquals(Collections.singletonList(noRole),employeeIds(directory.employees(null,null,prefix,null,1,10,true,"NONE",null)));
                assertTrue(employeeIds(directory.employees(null,null,prefix,null,1,10,true,"NONE",plating)).isEmpty());
                assertEquals(Collections.singletonList(historical),employeeIds(directory.employees(null,null,prefix,null,1,10,true,"OTHER",null)));
                assertEquals(Collections.singletonList(historical),employeeIds(directory.employees(null,null,prefix,null,1,10,true,"OTHER",orphanRole)));
                assertEquals(Collections.singletonList(historical),employeeIds(directory.employees(null,null,prefix,null,1,10,true,null,deletedRole)));
                assertEquals(5L,number(directory.employees(null,null,prefix,null,1,100).get("total")).longValue());
                assertThrows(ServiceException.class,()->directory.employees(null,null,prefix,null,1,10,true,"UNKNOWN",null));
                assertEquals(grantsBefore,db.queryForList("SELECT * FROM sys_user_role WHERE user_id IN (?,?,?,?) ORDER BY user_id,role_id",first,second,third,historical));

                Map<String,Object> admins=directory.employees(null,null,null,null,1,100,true,"SYSTEM",1L);
                List<Map<String,Object>> rows=(List<Map<String,Object>>)admins.get("rows");
                Map<String,Object> builtIn=rows.stream().filter(r->Long.valueOf(1L).equals(r.get("userId"))).findFirst().orElseThrow(AssertionError::new);
                assertEquals(Boolean.TRUE,builtIn.get("readOnly"));
                assertFalse(employeeIds(directory.employees(null,null,null,null,1,100,false,"SYSTEM",1L)).contains(1L));
                assertThrows(ServiceException.class,()->directory.employeeDetail(1L));
                assertThrows(ServiceException.class,()->directory.saveEmployee(1L,Collections.emptyMap()));
                Map<String,Object> normal=(Map<String,Object>)((List<?>)page.get("rows")).get(0);
                assertEquals(Boolean.FALSE,normal.get("readOnly"));
                return null;
            });
            login(567L);
            assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,
                ()->directory.employees(null,null,null,null,1,20,true,"SYSTEM",1L)).getCode());
        } finally {SecurityContextHolder.clearContext();}
    }

    private Long roleByKey(JdbcTemplate db,String key) {
        return db.queryForObject("SELECT role_id FROM sys_role WHERE role_key=? AND del_flag='0'",Long.class,key);
    }

    private Long filterEmployee(JdbcTemplate db,String name,String status,String delFlag,Long... roles) {
        db.update("INSERT INTO sys_user(user_name,nick_name,status,del_flag) VALUES(?,?,?,?)",name,name,status,delFlag);
        Long id=db.queryForObject("SELECT user_id FROM sys_user WHERE user_name=?",Long.class,name);
        for(Long role:roles) db.update("INSERT INTO sys_user_role(user_id,role_id) VALUES(?,?)",id,role);
        return id;
    }

    @SuppressWarnings("unchecked")
    private List<Long> employeeIds(Map<String,Object> result) {
        List<Long> ids=new ArrayList<>();
        for(Map<String,Object> row:(List<Map<String,Object>>)result.get("rows")) ids.add(number(row.get("userId")));
        return ids;
    }

    private Map<String,Object> accountProfile(JdbcTemplate db,Long userId) {
        Map<String,Object> profile=db.queryForMap("SELECT * FROM sys_user WHERE user_id=?",userId);
        profile.remove("user_name"); profile.remove("password"); profile.remove("update_by"); profile.remove("update_time");
        profile.remove("auth_version"); // Asserted separately for each credential change.
        return profile;
    }
}
