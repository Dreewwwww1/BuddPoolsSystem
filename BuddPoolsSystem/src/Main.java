import java.io.BufferedReader;
import java.io.InputStreamReader;

public class Main {
    public static void main(String[] args) throws Exception {
        java.util.List<String> flags = java.util.Arrays.asList(args);
        Db db = new Db();
        InventoryManager seeder = new InventoryManager(db);

        if (flags.contains("--schema")) {
            for (String ddl : Schema.DDL) System.out.println(ddl + ";");
            return;
        }
        if (flags.contains("--dump-sql")) {
            Seed.load(db, seeder);
            SqlDump.print(db, System.out);
            return;
        }

        SqlitePersistence sp = flags.contains("--memory") ? null : SqlitePersistence.open("buddpools.db");
        if (sp == null) {
            if (!flags.contains("--memory"))
                System.out.println("(SQLite driver not found - running with in-memory data. Add sqlite-jdbc to the classpath to save to buddpools.db.)");
            Seed.load(db, seeder);
        } else if (!sp.hasTables()) {
            sp.createSchema();
            Seed.load(db, seeder);
            sp.save(db);
            System.out.println("(created buddpools.db with sample data)");
        } else {
            sp.load(db);
        }
        if (sp != null) db.commitHook = sp::save;

        new App(db, new BufferedReader(new InputStreamReader(System.in)), System.out).run();
        if (sp != null) sp.close();
    }
}
