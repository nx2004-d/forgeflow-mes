package com.forgeflow.mes.staff;

import com.forgeflow.mes.badge.BadgeOrderFlowMysqlTest;
import org.junit.Assume;
import org.junit.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

import static com.forgeflow.mes.staff.StaffInput.*;
import static org.junit.Assert.*;

/** Runs the shipping migration itself in a rollback-only disposable MySQL transaction. */
public class StaffLegacyClassificationMysqlTest {
    @Test public void legacyMigrationClassifiesOnlyUniqueExactActiveGrantsAndPreservesAllExistingGrants() {
        Assume.assumeTrue("Requires disposable migrated forgeflow_test and pinned server UUID",
            System.getenv("FORGEFLOW_FLOW_TEST_URL")!=null&&System.getenv("FORGEFLOW_TEST_SERVER_UUID")!=null);
        DataSource source=new BadgeOrderFlowMysqlTest.Config().dataSource();
        JdbcTemplate db=new JdbcTemplate(source);
        FileSystemResource script=migrationFile();
        new TransactionTemplate(new DataSourceTransactionManager(source)).execute(tx->{
            tx.setRollbackOnly();
            Fixture f=new Fixture(db);
            String dept=f.department("a",true),otherDept=f.department("b",true),disabledDept=f.department("off",false);
            Long first=f.role("first","0","0"),second=f.role("second","0","0"),third=f.role("third","0","0");
            Long ambiguousRole=f.role("ambiguous","0","0"),disabledTemplateRole=f.role("offtpl","0","0");
            Long disabledDepartmentRole=f.role("offdept","0","0"),disabledRole=f.role("offrole","1","0");
            Long deletedRole=f.role("deletedrole","0","2"),orphanRole=db.queryForObject("SELECT MAX(role_id)+1000 FROM sys_role",Long.class);
            Long node1=f.workshop("node1","Y"),node2=f.workshop("node2","Y"),node3=f.workshop("node3","Y");
            Long disabledNode=f.workshop("offnode","N"),orphanNode=db.queryForObject("SELECT MAX(workshop_id)+1000 FROM md_workshop",Long.class);
            List<Long> exactRoles=list(first,second),exactNodes=list(node1,node2);

            Long exactTemplate=f.template(dept,"exact",true,exactRoles,exactNodes);
            Long emptyNodesTemplate=f.template(dept,"office",true,list(third),list());
            f.template(dept,"duplicate",true,list(first,first),exactNodes);
            f.template(dept,"nested",true,Arrays.asList(exactRoles,third),exactNodes);
            f.template(dept,"strings",true,Arrays.asList(first.toString(),second.toString()),exactNodes);
            f.template(dept,"duplicate_nodes",true,exactRoles,list(node1,node1));
            f.template(dept,"off_duplicate",false,exactRoles,exactNodes);
            f.template(disabledDept,"offdept_duplicate",true,exactRoles,exactNodes);
            f.template(dept,"ambiguous1",true,list(ambiguousRole),list(node1));
            f.template(otherDept,"ambiguous2",true,list(ambiguousRole),list(node1));
            f.template(dept,"disabled_only",false,list(disabledTemplateRole),list(node1));
            f.template(disabledDept,"offdept_only",true,list(disabledDepartmentRole),list(node1));
            f.template(dept,"offrole",true,list(disabledRole),list(node1));
            f.template(dept,"deleted_role",true,list(deletedRole),list(node1));
            f.template(dept,"orphan_role",true,list(orphanRole),list(node1));
            f.template(dept,"offnode",true,list(third),list(disabledNode));
            f.template(dept,"orphan_node",true,list(third),list(orphanNode));
            f.template(dept,"empty_roles",true,list(),list());

            Long exact=f.employee("exact","0","0",list(second,first),list(node2,node1));
            Long disabledExact=f.employee("disabled","1","0",exactRoles,exactNodes);
            Long emptyNodes=f.employee("office","0","0",list(third),list());
            Long manual=f.employee("manual","0","0",exactRoles,exactNodes);
            Long manualNone=f.employee("manualnone","0","0",exactRoles,exactNodes);
            db.update("INSERT INTO mes_staff_employee(user_id,department_code,template_id,mode,version,updated_by) VALUES(?,?,?,'CUSTOM',4,'manual')",
                manual,dept,emptyNodesTemplate);
            db.update("INSERT INTO mes_staff_employee(user_id,department_code,template_id,mode,version,updated_by) VALUES(?,NULL,NULL,'LEGACY',5,'manual')",manualNone);
            List<Long> unclassified=Arrays.asList(
                f.employee("extrarole","0","0",list(first,second,third),exactNodes),
                f.employee("missingrole","0","0",list(first),exactNodes),
                f.employee("extranode","0","0",exactRoles,list(node1,node2,node3)),
                f.employee("missingnode","0","0",exactRoles,list(node1)),
                f.employee("ambiguous","0","0",list(ambiguousRole),list(node1)),
                f.employee("offtpl","0","0",list(disabledTemplateRole),list(node1)),
                f.employee("offdept","0","0",list(disabledDepartmentRole),list(node1)),
                f.employee("offrole","0","0",list(disabledRole),list(node1)),
                f.employee("deletedrole","0","0",list(deletedRole),list(node1)),
                f.employee("orphanrole","0","0",list(orphanRole),list(node1)),
                f.employee("offnode","0","0",list(third),list(disabledNode)),
                f.employee("orphannode","0","0",list(third),list(orphanNode)),
                f.employee("empties","0","0",list(),list()),
                f.employee("deleted","0","2",exactRoles,exactNodes));

            // Deliberately build a matching template for the built-in account.
            List<Long> adminRoles=db.queryForList("SELECT role_id FROM sys_user_role WHERE user_id=1",Long.class);
            List<Long> adminNodes=db.queryForList("SELECT workshop_id FROM badge_user_department WHERE user_id=1",Long.class);
            assertFalse(adminRoles.isEmpty());
            f.template(dept,"admin",true,adminRoles,adminNodes);
            List<Map<String,Object>> adminBefore=db.queryForList("SELECT * FROM mes_staff_employee WHERE user_id=1");
            Map<String,Object> manualBefore=classification(db,manual),manualNoneBefore=classification(db,manualNone);
            Map<String,String> originals=grantFingerprints(db);

            runMigration(db,script);

            assertAutoClassification(db,exact,dept,exactTemplate);
            assertAutoClassification(db,disabledExact,dept,exactTemplate);
            assertAutoClassification(db,emptyNodes,dept,emptyNodesTemplate);
            for(Long employee:unclassified) {
                assertEquals("Unexpected classification for fixture employee "+employee,
                    Integer.valueOf(0),db.queryForObject("SELECT COUNT(*) FROM mes_staff_employee WHERE user_id=?",Integer.class,employee));
            }
            assertEquals(manualBefore,classification(db,manual));
            assertEquals(manualNoneBefore,classification(db,manualNone));
            assertEquals(adminBefore,db.queryForList("SELECT * FROM mes_staff_employee WHERE user_id=1"));
            assertEquals(originals,grantFingerprints(db));
            String classifications=fingerprint(db,"mes_staff_employee ORDER BY user_id");

            runMigration(db,script);

            assertEquals(classifications,fingerprint(db,"mes_staff_employee ORDER BY user_id"));
            assertEquals(originals,grantFingerprints(db));
            return null;
        });
    }

    private static FileSystemResource migrationFile() {
        String filename="20261228_01_staff_classify_legacy.sql";
        for(Path base:Arrays.asList(Paths.get("..","sql"),Paths.get("sql"),Paths.get("backend","sql"))) {
            Path path=base.resolve("migrations").resolve(filename);
            if(Files.isRegularFile(path)) return new FileSystemResource(path);
        }
        throw new AssertionError("Migration source not found: "+filename);
    }

    private static void runMigration(JdbcTemplate db,FileSystemResource script) {
        db.execute((ConnectionCallback<Void>) connection->{
            ScriptUtils.executeSqlScript(connection,new EncodedResource(script,StandardCharsets.UTF_8));
            return null;
        });
    }

    private static Map<String,Object> classification(JdbcTemplate db,Long employee) {
        return db.queryForMap("SELECT * FROM mes_staff_employee WHERE user_id=?",employee);
    }

    private static void assertAutoClassification(JdbcTemplate db,Long employee,String department,Long template) {
        Map<String,Object> row=classification(db,employee);
        assertEquals(department,row.get("department_code"));
        assertEquals(template,number(row.get("template_id")));
        assertEquals("LEGACY",row.get("mode"));
        assertEquals(Long.valueOf(1L),number(row.get("version")));
        assertEquals("staff-auto-classify",row.get("updated_by"));
    }

    private static Map<String,String> grantFingerprints(JdbcTemplate db) {
        Map<String,String> result=new LinkedHashMap<>();
        for(String tableAndOrder:Arrays.asList("sys_user ORDER BY user_id","sys_user_role ORDER BY user_id,role_id",
            "sys_role ORDER BY role_id","sys_role_menu ORDER BY role_id,menu_id","sys_menu ORDER BY menu_id",
            "sys_user_post ORDER BY user_id,post_id","sys_role_dept ORDER BY role_id,dept_id",
            "badge_user_department ORDER BY user_id,workshop_id","md_workshop ORDER BY workshop_id",
            "mes_staff_department ORDER BY code","mes_staff_template ORDER BY id")) {
            result.put(tableAndOrder,fingerprint(db,tableAndOrder));
        }
        return result;
    }

    private static String fingerprint(JdbcTemplate db,String tableAndOrder) {
        List<Map<String,String>> rows=new ArrayList<>();
        for(Map<String,Object> row:db.queryForList("SELECT * FROM "+tableAndOrder)) {
            Map<String,String> fields=new TreeMap<>();
            row.forEach((key,value)->fields.put(key,value==null?null:
                value instanceof byte[]?Base64.getEncoder().encodeToString((byte[])value):value.toString()));
            rows.add(fields);
        }
        return digest(rows);
    }

    private static List<Long> list(Long... ids) {
        return Arrays.asList(ids);
    }

    private static final class Fixture {
        private final JdbcTemplate db;
        private final String prefix="lc_"+UUID.randomUUID().toString().substring(0,8);
        Fixture(JdbcTemplate db) { this.db=db; }

        String department(String suffix,boolean enabled) {
            String code=(prefix+"_"+suffix).toUpperCase(Locale.ROOT);
            db.update("INSERT INTO mes_staff_department(code,name,enabled,workshop_codes) VALUES(?,?,?,'[]')",code,code,enabled);
            return code;
        }

        Long role(String suffix,String status,String delFlag) {
            String key=prefix+"_"+suffix;
            db.update("INSERT INTO sys_role(role_name,role_key,role_sort,status,del_flag) VALUES(?,?,130,?,?)",key,key,status,delFlag);
            Long id=db.queryForObject("SELECT role_id FROM sys_role WHERE role_key=?",Long.class,key);
            db.update("INSERT INTO sys_role_menu(role_id,menu_id) SELECT ?,menu_id FROM sys_menu WHERE perms='mes:pro:workorder:query'",id);
            return id;
        }

        Long workshop(String suffix,String enabled) {
            String code=prefix+"_"+suffix;
            db.update("INSERT INTO md_workshop(workshop_code,workshop_name,enable_flag) VALUES(?,?,?)",code,code,enabled);
            return db.queryForObject("SELECT workshop_id FROM md_workshop WHERE workshop_code=?",Long.class,code);
        }

        Long template(String department,String suffix,boolean enabled,List<?> roles,List<?> nodes) {
            String name=prefix+"_"+suffix;
            db.update("INSERT INTO mes_staff_template(department_code,name,enabled,role_ids,workshop_ids) VALUES(?,?,?,?,?)",
                department,name,enabled,json(roles),json(nodes));
            return db.queryForObject("SELECT id FROM mes_staff_template WHERE department_code=? AND name=?",Long.class,department,name);
        }

        Long employee(String suffix,String status,String delFlag,List<Long> roles,List<Long> nodes) {
            String name=prefix+"_"+suffix;
            db.update("INSERT INTO sys_user(user_name,nick_name,status,del_flag) VALUES(?,?,?,?)",name,name,status,delFlag);
            Long id=db.queryForObject("SELECT user_id FROM sys_user WHERE user_name=?",Long.class,name);
            for(Long role:roles) db.update("INSERT INTO sys_user_role(user_id,role_id) VALUES(?,?)",id,role);
            for(int i=0;i<nodes.size();i++) {
                db.update("INSERT INTO badge_user_department(user_id,workshop_id,primary_flag) VALUES(?,?,?)",id,nodes.get(i),i==0?"Y":"N");
            }
            return id;
        }
    }
}
