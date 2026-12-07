import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Small relational store. Tables are lists of entity rows. tx() gives all-or-nothing
 * behaviour: if anything throws, every table is restored to how it was before the
 * transaction started (NFR-R01). After a successful commit the commitHook (SQLite save) runs.
 */
class Db {
    /** Parent tables first, so foreign keys can be satisfied when inserting in this order. */
    static final Class<?>[] TABLES = {
        Department.class, Employee.class, Customer.class, Supplier.class, ProductCategory.class,
        Product.class, Inventory.class, Invoice.class, SaleOrder.class, SaleLineItem.class,
        ServiceRequest.class, InventoryTransaction.class, LowStockAlert.class
    };

    private Map<Class<?>, List<Object>> data = new LinkedHashMap<>();
    private int depth = 0;
    Consumer<Db> commitHook;            // e.g. save everything to SQLite

    Db() { for (Class<?> c : TABLES) data.put(c, new ArrayList<>()); }

    @SuppressWarnings("unchecked")
    <T> List<T> all(Class<T> c) { return (List<T>) (List<?>) data.get(c); }

    <T> T insert(T row) { data.get(row.getClass()).add(row); return row; }

    <T> void delete(T row) { data.get(row.getClass()).remove(row); }

    <T> T find(Class<T> c, Predicate<T> test) {
        for (T row : all(c)) if (test.test(row)) return row;
        return null;
    }

    <T> List<T> where(Class<T> c, Predicate<T> test) {
        List<T> out = new ArrayList<>();
        for (T row : all(c)) if (test.test(row)) out.add(row);
        return out;
    }

    int nextId(Class<?> c, String idField) {
        int max = 0;
        try {
            Field f = c.getDeclaredField(idField);
            for (Object row : data.get(c)) max = Math.max(max, f.getInt(row));
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        return max + 1;
    }

    /** Runs work as one transaction. Nested calls join the outer transaction. */
    <T> T tx(java.util.function.Supplier<T> work) {
        if (depth > 0) {
            depth++;
            try { return work.get(); } finally { depth--; }
        }
        Map<Class<?>, List<Object>> snapshot = copyData();
        depth = 1;
        try {
            T result = work.get();
            depth = 0;
            if (commitHook != null) commitHook.accept(this);
            return result;
        } catch (RuntimeException | Error e) {
            data = snapshot;
            depth = 0;
            throw e;
        }
    }

    void txVoid(Runnable work) { tx(() -> { work.run(); return null; }); }

    /** One string describing every row in every table; used to prove "nothing changed". */
    String fingerprint() {
        StringBuilder sb = new StringBuilder();
        for (Class<?> c : TABLES) {
            sb.append(c.getSimpleName()).append(':').append(data.get(c).size()).append('\n');
            for (Object row : data.get(c)) sb.append(describe(row)).append('\n');
        }
        return sb.toString();
    }

    int count(Class<?> c) { return data.get(c).size(); }

    // ---------- reflection helpers shared with SQLite persistence ----------

    static String tableName(Class<?> c) {
        return c.getSimpleName().replaceAll("([a-z])([A-Z])", "$1_$2").toUpperCase();
    }

    static List<Field> columns(Class<?> c) {
        List<Field> list = new ArrayList<>();
        for (Field f : c.getDeclaredFields())
            if (!Modifier.isStatic(f.getModifiers()) && !f.isSynthetic()) list.add(f);
        return list;
    }

    static String describe(Object row) {
        StringBuilder sb = new StringBuilder();
        try {
            for (Field f : columns(row.getClass())) sb.append(f.getName()).append('=').append(f.get(row)).append(';');
        } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        return sb.toString();
    }

    private Map<Class<?>, List<Object>> copyData() {
        Map<Class<?>, List<Object>> copy = new LinkedHashMap<>();
        for (Map.Entry<Class<?>, List<Object>> e : data.entrySet()) {
            List<Object> rows = new ArrayList<>(e.getValue().size());
            for (Object row : e.getValue()) rows.add(copyRow(row));
            copy.put(e.getKey(), rows);
        }
        return copy;
    }

    private static Object copyRow(Object row) {
        try {
            Object c = row.getClass().getDeclaredConstructor().newInstance();
            for (Field f : columns(row.getClass())) f.set(c, f.get(row));
            return c;
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
}
