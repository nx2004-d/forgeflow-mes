package com.forgeflow.tools;

import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import java.io.Console;
import java.io.File;
import java.nio.CharBuffer;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** Creates a clean, deterministic FORGEFLOW MES database without business data. */
public final class DatabaseBootstrapCli
{
    private static final Pattern SAFE_DATABASE_NAME = Pattern.compile("[A-Za-z0-9_]+");
    private static final String PASSWORD_PLACEHOLDER = "__FORGEFLOW_ADMIN_PASSWORD_HASH__";
    private static final String BOOTSTRAP_MARKER = "forgeflow.collaboration.bootstrap.ready";

    private DatabaseBootstrapCli()
    {
    }

    public static void main(String[] args)
    {
        try
        {
            Options options = Options.parse(args);
            if (options.help)
            {
                printUsage();
                return;
            }
            bootstrap(options);
        }
        catch (Exception ex)
        {
            System.err.println();
            System.err.println("FORGEFLOW database initialization failed: " + safeMessage(ex));
            if ("true".equalsIgnoreCase(System.getenv("FORGEFLOW_SETUP_DEBUG")))
            {
                ex.printStackTrace(System.err);
            }
            System.exit(1);
        }
    }

    private static void bootstrap(Options options) throws Exception
    {
        validateOptions(options);
        File schemaFile = requireFile(options.schemaPath, "schema SQL");
        File seedFile = requireFile(options.seedPath, "standard seed SQL");

        char[] databasePassword = readSecret("FORGEFLOW_DB_PASSWORD", "MySQL password (empty is allowed): ");
        char[] adminPassword = readConfirmedAdminPassword();
        try
        {
            Class.forName("com.mysql.cj.jdbc.Driver");
            String serverUrl = jdbcUrl(options, null);
            String databaseUrl = jdbcUrl(options, options.database);

            try (Connection serverConnection = DriverManager.getConnection(
                    serverUrl, options.user, new String(databasePassword)))
            {
                if (queryInt(serverConnection, "select get_lock(concat('forgeflow-bootstrap:', sha1(?)), 30)",
                        options.database) != 1)
                {
                    throw new IllegalStateException("could not acquire the database initialization lock");
                }
                int tableCount = queryInt(serverConnection,
                        "select count(*) from information_schema.tables where table_schema = ?",
                        options.database);
                if (options.ensure)
                {
                    try (Connection databaseConnection = DriverManager.getConnection(
                            databaseUrl, options.user, new String(databasePassword)))
                    {
                        if (tableCount > 0)
                        {
                            verifyBootstrapMarker(databaseConnection, options.database);
                            System.out.println("FORGEFLOW collaboration database is already initialized: " + options.database);
                            return;
                        }
                        initialize(databaseConnection, schemaFile, seedFile, adminPassword);
                        execute(databaseConnection, "update sys_config set config_value = 'false'"
                                + " where config_key = 'sys.account.captchaOnOff'");
                        assertCount(databaseConnection, "select count(*) from sys_config"
                                + " where config_key = 'sys.account.captchaOnOff' and config_value = 'false'", 1,
                                "local collaboration login configuration");
                        writeBootstrapMarker(databaseConnection);
                    }
                }
                else
                {
                    if (tableCount > 0 && !options.force)
                    {
                        throw new IllegalStateException("database " + options.database
                                + " already contains " + tableCount
                                + " tables; rerun with --force only after making a backup");
                    }
                    if (tableCount > 0)
                    {
                        confirmReset(options.database);
                        execute(serverConnection, "drop database `" + options.database + "`");
                    }
                    execute(serverConnection, "create database if not exists `" + options.database
                            + "` default character set utf8mb4 collate utf8mb4_unicode_ci");
                    try (Connection databaseConnection = DriverManager.getConnection(
                            databaseUrl, options.user, new String(databasePassword)))
                    {
                        initialize(databaseConnection, schemaFile, seedFile, adminPassword);
                    }
                }
            }

            System.out.println();
            System.out.println("FORGEFLOW MES database is ready.");
            System.out.println("Database: " + options.database);
            System.out.println("Administrator: admin");
            System.out.println("Business data: empty");
        }
        finally
        {
            Arrays.fill(databasePassword, '\0');
            Arrays.fill(adminPassword, '\0');
        }
    }

    private static void initialize(Connection connection, File schemaFile, File seedFile, char[] adminPassword)
            throws SQLException
    {
        System.out.println("[1/4] Creating database tables...");
        executeScript(connection, schemaFile);
        System.out.println("[2/4] Importing sanitized FORGEFLOW configuration...");
        executeScript(connection, seedFile);

        System.out.println("[3/4] Securing the administrator account...");
        String passwordHash = new BCryptPasswordEncoder().encode(new String(adminPassword));
        try (PreparedStatement statement = connection.prepareStatement(
                "update sys_user set password = ? where user_id = 1 and user_name = 'admin'"))
        {
            statement.setString(1, passwordHash);
            if (statement.executeUpdate() != 1)
            {
                throw new IllegalStateException("administrator seed row was not created");
            }
        }

        System.out.println("[4/4] Verifying the standard installation...");
        verify(connection, adminPassword);
    }

    private static void verifyBootstrapMarker(Connection connection, String database) throws SQLException
    {
        int configTable = queryInt(connection, "select count(*) from information_schema.tables"
                + " where table_schema = database() and table_name = 'sys_config'");
        if (configTable != 1 || queryInt(connection,
                "select count(*) from sys_config where config_key = ? and config_value = '1'", BOOTSTRAP_MARKER) != 1)
        {
            throw new IllegalStateException("database " + database
                    + " is nonempty and has no completed collaboration bootstrap; inspect its state before trying again");
        }
    }

    private static void writeBootstrapMarker(Connection connection) throws SQLException
    {
        try (PreparedStatement statement = connection.prepareStatement("insert into sys_config "
                + "(config_name, config_key, config_value, config_type, create_by, create_time)"
                + " values ('Collaboration database bootstrap', ?, '1', 'Y', 'bootstrap', now())"))
        {
            statement.setString(1, BOOTSTRAP_MARKER);
            statement.executeUpdate();
        }
    }

    private static void validateOptions(Options options)
    {
        if (!SAFE_DATABASE_NAME.matcher(options.database).matches())
        {
            throw new IllegalArgumentException("database name may contain only letters, numbers, and underscores");
        }
        if (options.port < 1 || options.port > 65535)
        {
            throw new IllegalArgumentException("invalid MySQL port: " + options.port);
        }
        if (options.ensure && options.force)
        {
            throw new IllegalArgumentException("--ensure and --force cannot be used together");
        }
    }

    private static File requireFile(String path, String label)
    {
        File file = new File(path).getAbsoluteFile();
        if (!file.isFile())
        {
            throw new IllegalArgumentException(label + " not found: " + file);
        }
        return file;
    }

    private static void executeScript(Connection connection, File file)
    {
        EncodedResource resource = new EncodedResource(new FileSystemResource(file), "UTF-8");
        ScriptUtils.executeSqlScript(connection, resource);
    }

    private static void execute(Connection connection, String sql) throws SQLException
    {
        try (Statement statement = connection.createStatement())
        {
            statement.execute(sql);
        }
    }

    private static void verify(Connection connection, char[] adminPassword) throws SQLException
    {
        String[] inspectionPermissions = {
                "mes:stamping:work", "mes:packaging-qc:work", "mes:coating:review", "mes:coating:reconcile",
                "mes:shipping:work", "mes:shipping:manage"
        };
        for (String permission : inspectionPermissions)
        {
            assertCount(connection, "select count(*) from sys_menu where status='0' and perms=?", 1,
                    permission, permission);
        }
        assertCount(connection, "select count(*) from sys_menu where perms='mes:order:history:import'", 1,
                "historical import permission");
        assertCount(connection, "select count(distinct perms) from sys_menu where perms in "
                + "('badge:flow:receive','badge:flow:complete','badge:flow:rework:request',"
                + "'badge:flow:rework:approve','badge:flow:close','badge:flow:override')", 6,
                "order flow permissions");
        assertCount(connection, "select count(distinct perms) from sys_menu where perms in "
                + "('mes:order:edit:production','mes:order:finance:read','mes:order:finance:edit','mes:order:print',"
                + "'mes:order:artwork:read','mes:order:artwork:upload','mes:order:artwork:download','mes:order:artwork:remove')", 8,
                "order management permissions");
        assertCount(connection, "select count(distinct perms) from sys_menu where perms in "
                + "('mes:mould:intake','mes:mould:intake:review','mes:printing:work','mes:printing:manage',"
                + "'mes:coloring:work','mes:plating:work','mes:plating:manage')", 7,
                "mould, printing, coloring and plating permissions");
        assertCount(connection, "select count(*) from sys_role r join sys_role_menu rm on rm.role_id = r.role_id "
                + "join sys_menu m on m.menu_id = rm.menu_id where r.status = '0' and r.del_flag = '0' "
                + "and ((r.role_key = 'mould_intake' and m.perms = 'mes:mould:intake') "
                + "or (r.role_key = 'printing_operator' and m.perms = 'mes:printing:work') "
                + "or (r.role_key = 'coloring_operator' and m.perms = 'mes:coloring:work') "
                + "or (r.role_key = 'plating_operator' and m.perms = 'mes:plating:work') "
                + "or (r.role_key = 'plating_manager' and m.perms in ('mes:plating:work','mes:plating:manage')))"
                , 6, "mould, printing, coloring and plating operator role grants");
        assertCount(connection, "select count(*) from sys_role r join sys_role_menu rm on rm.role_id=r.role_id "
                + "join sys_menu m on m.menu_id=rm.menu_id where r.role_key='shipping_operator' "
                + "and r.status='0' and r.del_flag='0' and m.status='0' and m.perms='mes:shipping:work'", 1,
                "shipping operator grant");
        assertCount(connection, "select current_value from pro_workorder_serial_sequence where sequence_key='ORDER'", 100000,
                "unallocated order serial sequence");
        assertCount(connection, "select count(*) from sys_user where user_name = 'admin' and status = '0' and del_flag = '0'", 1,
                "administrator");
        assertCount(connection, "select count(*) from sys_role where role_key = 'admin' and status = '0'", 1,
                "administrator role");
        verifyProductionRoute(connection);
        assertCount(connection, "select count(*) from sys_config"
                + " where config_key='forgeflow.flow.stageHandoffs.enabled' and config_value='false'", 1,
                "initial stage handoff configuration");
        assertCount(connection, "select count(*) from md_workstation where workstation_code like 'FORGEFLOW-WS%' and enable_flag = 'Y'", 4,
                "production stations");
        assertCount(connection, "select count(*) from pro_process where process_code like 'FORGEFLOW-P%' and enable_flag = 'Y'", 4,
                "production stages");
        assertCount(connection, "select count(*) from badge_user_department where user_id = 1", 5,
                "administrator department assignments");
        assertCount(connection, "select count(*) from md_item_type", 48, "product categories");
        assertCount(connection, "select count(*) from md_item where item_code = 'CUSTOM-ORDER'", 1, "custom order product");
        assertCount(connection, "select count(*) from sys_auto_code_rule", 58, "numbering rules");
        assertCount(connection, "select count(*) from sys_auto_code_part", 149, "numbering rule parts");

        List<String> visibleMenus = queryStrings(connection,
                "select menu_name from sys_menu where parent_id = 0 and menu_type = 'M' and visible = '0' "
                        + "order by order_num, menu_id");
        List<String> expectedMenus = Arrays.asList("账号权限", "基础设置", "进度追踪");
        if (!expectedMenus.equals(visibleMenus))
        {
            throw new IllegalStateException("visible menus differ from the FORGEFLOW standard: " + visibleMenus);
        }

        String[] emptyBusinessTables = {
                "md_client", "pro_workorder", "pro_feedback", "badge_public_token",
                "badge_mini_binding", "badge_mini_bind_code", "pro_workorder_finance", "pro_workorder_artwork",
                "pro_workorder_change_operation", "badge_order_flow", "badge_order_stage_photo", "mes_mould_intake",
                "mes_print_person", "mes_print_assignment", "mes_print_screen", "mes_print_task_screen", "mes_print_order_photo",
                "mes_print_order_photo_detail", "mes_print_order_photo_target", "mes_print_artwork_cover",
                "mes_print_photo_type_preference", "mes_coloring_batch", "mes_coloring_action", "mes_coloring_photo",
                "mes_coloring_defect", "mes_coloring_rework_source", "mes_packaging_qc_batch",
                "mes_shipping_dispatch", "mes_shipping_reminder"
        };
        for (String table : emptyBusinessTables)
        {
            assertCount(connection, "select count(*) from " + table, 0, "empty business table " + table);
        }

        String passwordHash;
        try (PreparedStatement statement = connection.prepareStatement(
                "select password from sys_user where user_name = 'admin'"))
        {
            try (ResultSet resultSet = statement.executeQuery())
            {
                if (!resultSet.next())
                {
                    throw new IllegalStateException("administrator password row was not found");
                }
                passwordHash = resultSet.getString(1);
            }
        }
        if (PASSWORD_PLACEHOLDER.equals(passwordHash))
        {
            throw new IllegalStateException("administrator password placeholder was not replaced");
        }
        if (!new BCryptPasswordEncoder().matches(CharBuffer.wrap(adminPassword), passwordHash))
        {
            throw new IllegalStateException("administrator password verification failed");
        }
    }

    private static void verifyProductionRoute(Connection connection) throws SQLException
    {
        JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        List<String> departments = new BadgeOrderFlowMapper(jdbc).departments().stream()
                .map(row -> (String) row.get("workshop_code"))
                .collect(Collectors.toList());
        List<String> expected = Arrays.asList("FORGEFLOW-N001", "FORGEFLOW-N002", "FORGEFLOW-N005", "FORGEFLOW-N008",
                "FORGEFLOW-N009", "FORGEFLOW-N011", "FORGEFLOW-N013", "FORGEFLOW-N014", "FORGEFLOW-N015", "FORGEFLOW-N016",
                "FORGEFLOW-N017", "FORGEFLOW-N020", "FORGEFLOW-N021");
        if (!expected.equals(departments))
        {
            throw new IllegalStateException("production route differs from the FORGEFLOW standard: " + departments);
        }
        assertCount(connection, "select count(*) from md_workshop where enable_flag='N' and attr1='RETIRED_FLOW'"
                + " and workshop_code in ('FORGEFLOW-D002','FORGEFLOW-D003','FORGEFLOW-D004')", 3, "retired production departments");
    }

    private static void assertCount(Connection connection, String sql, int expected, String label, Object... parameters)
            throws SQLException
    {
        int actual = queryInt(connection, sql, parameters);
        if (actual != expected)
        {
            throw new IllegalStateException(label + " expected " + expected + " rows but found " + actual);
        }
    }

    private static int queryInt(Connection connection, String sql, Object... parameters) throws SQLException
    {
        try (PreparedStatement statement = connection.prepareStatement(sql))
        {
            for (int i = 0; i < parameters.length; i++)
            {
                statement.setObject(i + 1, parameters[i]);
            }
            try (ResultSet resultSet = statement.executeQuery())
            {
                resultSet.next();
                return resultSet.getInt(1);
            }
        }
    }

    private static List<String> queryStrings(Connection connection, String sql) throws SQLException
    {
        List<String> values = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet resultSet = statement.executeQuery(sql))
        {
            while (resultSet.next())
            {
                values.add(resultSet.getString(1));
            }
        }
        return values;
    }

    private static String jdbcUrl(Options options, String database)
    {
        String catalog = database == null ? "" : "/" + database;
        return "jdbc:mysql://" + options.host + ":" + options.port + catalog
                + "?useUnicode=true&characterEncoding=utf8&useSSL=false"
                + "&allowPublicKeyRetrieval=true&serverTimezone=UTC";
    }

    private static char[] readConfirmedAdminPassword()
    {
        String environmentPassword = System.getenv("FORGEFLOW_ADMIN_PASSWORD");
        if (environmentPassword != null && !environmentPassword.isEmpty())
        {
            validateAdminPassword(environmentPassword.toCharArray());
            return environmentPassword.toCharArray();
        }

        Console console = System.console();
        if (console == null)
        {
            throw new IllegalStateException("no interactive console; set FORGEFLOW_ADMIN_PASSWORD in the environment");
        }
        char[] password = console.readPassword("New FORGEFLOW admin password: ");
        char[] confirmation = console.readPassword("Confirm FORGEFLOW admin password: ");
        if (password == null || confirmation == null || !Arrays.equals(password, confirmation))
        {
            if (password != null)
            {
                Arrays.fill(password, '\0');
            }
            if (confirmation != null)
            {
                Arrays.fill(confirmation, '\0');
            }
            throw new IllegalArgumentException("administrator passwords do not match");
        }
        Arrays.fill(confirmation, '\0');
        validateAdminPassword(password);
        return password;
    }

    private static void validateAdminPassword(char[] password)
    {
        if (password == null || password.length < 10)
        {
            throw new IllegalArgumentException("administrator password must contain at least 10 characters");
        }
    }

    private static char[] readSecret(String environmentName, String prompt)
    {
        String value = System.getenv(environmentName);
        if (value != null)
        {
            return value.toCharArray();
        }
        Console console = System.console();
        if (console == null)
        {
            throw new IllegalStateException("no interactive console; set " + environmentName + " in the environment");
        }
        char[] secret = console.readPassword(prompt);
        return secret == null ? new char[0] : secret;
    }

    private static void confirmReset(String database)
    {
        String confirmation = System.getenv("FORGEFLOW_DB_CONFIRM");
        if (confirmation == null)
        {
            Console console = System.console();
            if (console == null)
            {
                throw new IllegalStateException("set FORGEFLOW_DB_CONFIRM=" + database + " to confirm the reset");
            }
            confirmation = console.readLine("Type database name '%s' to permanently reset it: ", database);
        }
        if (!database.equals(confirmation))
        {
            throw new IllegalStateException("database reset was not confirmed");
        }
    }

    private static String safeMessage(Exception ex)
    {
        String message = ex.getMessage();
        return message == null || message.trim().isEmpty() ? ex.getClass().getSimpleName() : message;
    }

    private static void printUsage()
    {
        System.out.println("FORGEFLOW MES standard database initializer");
        System.out.println();
        System.out.println("Options:");
        System.out.println("  --host <host>          MySQL host (default: 127.0.0.1)");
        System.out.println("  --port <port>          MySQL port (default: 3306)");
        System.out.println("  --database <name>      Database name (default: forgeflow_mes)");
        System.out.println("  --user <name>          MySQL user (default: root)");
        System.out.println("  --schema <path>        Structure SQL path");
        System.out.println("  --seed <path>          FORGEFLOW seed SQL path");
        System.out.println("  --ensure               Initialize an empty, provisioned collaboration database or check its marker");
        System.out.println("  --force                Reset an existing non-empty database after confirmation");
        System.out.println("  --help                 Show this help");
        System.out.println();
        System.out.println("Secrets are read from the console or FORGEFLOW_DB_PASSWORD and FORGEFLOW_ADMIN_PASSWORD.");
    }

    private static final class Options
    {
        private String host = environmentOrDefault("FORGEFLOW_DB_HOST", "127.0.0.1");
        private int port = Integer.parseInt(environmentOrDefault("FORGEFLOW_DB_PORT", "3306"));
        private String database = environmentOrDefault("FORGEFLOW_DB_NAME", "forgeflow_mes");
        private String user = environmentOrDefault("FORGEFLOW_DB_USER", "root");
        private String schemaPath = environmentOrDefault("FORGEFLOW_SCHEMA_SQL", "sql/forgeflow_schema.sql");
        private String seedPath = environmentOrDefault("FORGEFLOW_SEED_SQL", "sql/bootstrap/forgeflow_standard_seed.sql");
        private boolean force = "true".equalsIgnoreCase(System.getenv("FORGEFLOW_DB_FORCE"));
        private boolean ensure;
        private boolean help;

        private static Options parse(String[] args)
        {
            Options options = new Options();
            for (int i = 0; i < args.length; i++)
            {
                String argument = args[i];
                if ("--force".equals(argument))
                {
                    options.force = true;
                }
                else if ("--ensure".equals(argument))
                {
                    options.ensure = true;
                }
                else if ("--help".equals(argument) || "-h".equals(argument))
                {
                    options.help = true;
                }
                else if ("--host".equals(argument))
                {
                    options.host = requireValue(args, ++i, argument);
                }
                else if ("--port".equals(argument))
                {
                    options.port = Integer.parseInt(requireValue(args, ++i, argument));
                }
                else if ("--database".equals(argument))
                {
                    options.database = requireValue(args, ++i, argument);
                }
                else if ("--user".equals(argument))
                {
                    options.user = requireValue(args, ++i, argument);
                }
                else if ("--schema".equals(argument))
                {
                    options.schemaPath = requireValue(args, ++i, argument);
                }
                else if ("--seed".equals(argument))
                {
                    options.seedPath = requireValue(args, ++i, argument);
                }
                else
                {
                    throw new IllegalArgumentException("unknown option: " + argument);
                }
            }
            return options;
        }

        private static String requireValue(String[] args, int index, String option)
        {
            if (index >= args.length || args[index].trim().isEmpty())
            {
                throw new IllegalArgumentException("missing value for " + option);
            }
            return args[index];
        }

        private static String environmentOrDefault(String name, String defaultValue)
        {
            String value = System.getenv(name);
            return value == null || value.trim().isEmpty() ? defaultValue : value.trim();
        }
    }
}
