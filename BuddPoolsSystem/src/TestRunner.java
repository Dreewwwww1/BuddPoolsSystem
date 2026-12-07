import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * Revised unit, integration and system tests (no JUnit needed). Run:  javac *.java && java TestRunner
 * Writes test-report.txt next to where it is run.
 */
public class TestRunner {
    interface Body { void run() throws Exception; }

    static class Skip extends RuntimeException { Skip(String why) { super(why); } }

    static class T {
        String level, id, covers, name, note = "";
        Body body;
        String status = "", detail = "";
    }

    static final List<T> TESTS = new ArrayList<>();
    static T current;

    static void test(String level, String id, String covers, String name, Body b) {
        T t = new T(); t.level = level; t.id = id; t.covers = covers; t.name = name; t.body = b; TESTS.add(t);
    }

    static void note(String s) { current.note = s; }
    static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
    static void eq(Object expected, Object actual, String what) {
        if (!Objects.equals(expected, actual)) throw new AssertionError(what + ": expected <" + expected + "> but was <" + actual + ">");
    }
    static void near(double expected, double actual, String what) {
        if (Math.abs(expected - actual) > 0.001) throw new AssertionError(what + ": expected " + expected + " but was " + actual);
    }
    static void has(String text, String part) {
        if (!text.contains(part)) throw new AssertionError("output should contain \"" + part + "\" but did not.\n----- output -----\n" + text);
    }
    static void hasNot(String text, String part) {
        if (text.contains(part)) throw new AssertionError("output should NOT contain \"" + part + "\"");
    }
    static void fails(Body b, String messagePart) throws Exception {
        try { b.run(); }
        catch (BusinessException e) {
            if (!e.getMessage().contains(messagePart)) throw new AssertionError("wrong message: \"" + e.getMessage() + "\" (wanted \"" + messagePart + "\")");
            return;
        }
        throw new AssertionError("expected an error containing \"" + messagePart + "\" but the call succeeded");
    }

    // ------------------------------------------------------------------ fixture

    static class Run {
        App app; ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        String out() { return bytes.toString(); }
    }

    static class Fx {
        final Db db = new Db();
        final InventoryManager inv = new InventoryManager(db);
        final AuthService auth = new AuthService(db);
        final SalesManager sales = new SalesManager(db, inv);
        final Employee gm, retail, wh;
        static final String PW = Seed.DEMO_PASSWORD;

        Fx() {
            Seed.load(db, inv);
            gm = emp("james.wilson@example.com"); retail = emp("sarah.davis@example.com"); wh = emp("robert.miller@example.com");
        }
        Employee emp(String email) { return db.find(Employee.class, e -> e.EMP_Email.equals(email)); }
        int pid(String partNumber) { return inv.findByPartNumber(partNumber).PR_ID; }
        int qty(String pn, String loc) { return inv.quantityAt(pid(pn), loc); }
        int rows(Class<?> c) { return db.count(c); }
        LowStockAlert alert(String pn, String loc) {
            return db.find(LowStockAlert.class, a -> a.PR_ID == pid(pn) && a.LA_Location.equals(loc) && a.LA_Active);
        }
        Run script(String... lines) {
            Run r = new Run();
            r.app = new App(db, new BufferedReader(new StringReader(String.join("\n", lines) + "\n")), new PrintStream(r.bytes, true));
            r.app.echo = true;
            return r;
        }
        Run go(String... lines) { Run r = script(lines); r.app.run(); return r; }
        static String[] login(String email) { return new String[]{"1", email, PW}; }
    }

    static String[] cat(String[]... parts) {
        List<String> l = new ArrayList<>();
        for (String[] p : parts) l.addAll(Arrays.asList(p));
        return l.toArray(new String[0]);
    }
    static String[] a(String... s) { return s; }

    static final String SARAH = "sarah.davis@example.com", ROBERT = "robert.miller@example.com", JAMES = "james.wilson@example.com";

    // ------------------------------------------------------------------ definitions

    static void define() {
        defineUnit();
        defineIntegration();
        defineSystem();
        defineExtra();
    }

    // ============================== UNIT ==============================
    static void defineUnit() {
        test("Unit", "UT-01", "UC-004", "Search by part number finds exactly that product", () -> {
            Fx f = new Fx();
            List<Product> r = f.inv.search(f.retail, "PP-1001", null, false);
            eq(1, r.size(), "result count"); eq("Pool Pump", r.get(0).PR_Name, "name");
        });
        test("Unit", "UT-02", "UC-004", "Search by partial name is case-insensitive; category filter narrows results", () -> {
            Fx f = new Fx();
            eq(1, f.inv.search(f.retail, "chLORine", null, false).size(), "name match");
            eq(1, f.inv.search(f.retail, "", 3, false).size(), "category 3 (Filters)");
            eq(0, f.inv.search(f.retail, "pump", 3, false).size(), "pump within Filters");
        });
        test("Unit", "UT-03", "UC-004", "Inactive products are hidden from associates but visible to the manager", () -> {
            Fx f = new Fx();
            f.db.find(Product.class, p -> p.PR_ID == 3).PR_Active = false;
            eq(0, f.inv.search(f.retail, "PF-3001", null, false).size(), "retail sees inactive");
            eq(1, f.inv.search(f.gm, "PF-3001", null, false).size(), "manager sees inactive");
        });
        test("Unit", "UT-04", "UC-004/UC-005", "Low stock = row exists and quantity <= reorder level (boundary included)", () -> {
            Fx f = new Fx();
            check(f.inv.checkLowStock(f.pid("PP-1001"), "Retail"), "4 <= 5 should be low");
            check(!f.inv.checkLowStock(f.pid("PP-1001"), "Warehouse"), "15 > 5 should not be low");
            check(!f.inv.checkLowStock(f.pid("CT-2001"), "Parts"), "no stock row means not low");
            f.inv.receiveShipment(f.wh, f.pid("PP-1001"), "Retail", 1, "boundary");   // 4 -> 5 (equal to reorder level)
            check(f.inv.checkLowStock(f.pid("PP-1001"), "Retail"), "5 == 5 should still be low");
            f.inv.receiveShipment(f.wh, f.pid("PP-1001"), "Retail", 1, "boundary");   // 6
            check(!f.inv.checkLowStock(f.pid("PP-1001"), "Retail"), "6 > 5 should not be low");
        });
        test("Unit", "UT-05", "UC-002", "Add product rejects a duplicate part number", () -> {
            Fx f = new Fx();
            fails(() -> f.inv.addProduct(f.wh, "pp-1001", "Dup", "", 1, 1, 1, 2, 1, "Warehouse", 1, "X"), "already exists");
        });
        test("Unit", "UT-06", "UC-002", "Add product rejects negative price, unknown supplier/category and bad location", () -> {
            Fx f = new Fx();
            fails(() -> f.inv.addProduct(f.wh, "N-1", "N", "", 1, 1, 1, -2, 1, "Warehouse", 1, "X"), "negative");
            fails(() -> f.inv.addProduct(f.wh, "N-2", "N", "", 99, 1, 1, 2, 1, "Warehouse", 1, "X"), "Supplier");
            fails(() -> f.inv.addProduct(f.wh, "N-3", "N", "", 1, 99, 1, 2, 1, "Warehouse", 1, "X"), "Category");
            fails(() -> f.inv.addProduct(f.wh, "N-4", "N", "", 1, 1, 1, 2, 1, "Garage", 1, "X"), "location");
        });
        test("Unit", "UT-07", "UC-003", "Move more than available is rejected and changes nothing", () -> {
            Fx f = new Fx();
            String before = f.db.fingerprint();
            fails(() -> f.inv.moveInventory(f.wh, f.pid("PP-1001"), "Retail", "Warehouse", 99, "x"), "Only 4 available at Retail");
            fails(() -> f.inv.moveInventory(f.wh, f.pid("PP-1001"), "Retail", "Retail", 1, "x"), "different");
            eq(before, f.db.fingerprint(), "database after rejected moves");
        });
        test("Unit", "UT-08", "UC-005", "Adjustments over 20% of on-hand stock need manager approval; exactly 20% and managers do not", () -> {
            Fx f = new Fx();
            int pid = f.pid("PP-1001");
            try { f.inv.adjust(f.wh, pid, "Warehouse", InventoryManager.AdjustType.PART_TAKEN, 4, "x", false); throw new AssertionError("4 of 15 (26%) should need approval"); }
            catch (ApprovalRequired expected) { /* good */ }
            eq(15, f.qty("PP-1001", "Warehouse"), "stock unchanged after refused adjustment");
            f.inv.adjust(f.wh, pid, "Warehouse", InventoryManager.AdjustType.PART_TAKEN, 3, "exactly 20 percent is allowed", false);
            eq(12, f.qty("PP-1001", "Warehouse"), "after adjusting exactly 20%");
            f.inv.adjust(f.gm, f.pid("CT-2001"), "Warehouse", InventoryManager.AdjustType.DAMAGED, 50, "manager adjusts alone", false);
            eq(150, f.qty("CT-2001", "Warehouse"), "manager adjustment");
        });
        test("Unit", "UT-09", "UC-005", "Adjustment needs a reason and an existing stock record", () -> {
            Fx f = new Fx();
            fails(() -> f.inv.adjust(f.wh, f.pid("PP-1001"), "Warehouse", InventoryManager.AdjustType.DAMAGED, 1, "  ", false), "reason");
            fails(() -> f.inv.adjust(f.wh, f.pid("CT-2001"), "Parts", InventoryManager.AdjustType.DAMAGED, 1, "x", false), "no stock record");
        });
        test("Unit", "UT-10", "UC-006", "Availability verdicts: at counter, other locations, partial, none", () -> {
            Fx f = new Fx();
            int pp = f.pid("PP-1001");
            eq(InventoryManager.Verdict.AT_COUNTER, f.inv.checkAvailability(f.retail, pp, 3, "Retail").verdict, "3 needed");
            eq(InventoryManager.Verdict.OTHER_LOCATIONS, f.inv.checkAvailability(f.retail, pp, 10, "Retail").verdict, "10 needed");
            eq(InventoryManager.Verdict.PARTIAL, f.inv.checkAvailability(f.retail, pp, 25, "Retail").verdict, "25 needed");
            Product none = f.inv.addProduct(f.wh, "Z-0", "Empty item", "", 1, 1, 1, 2, 1, "Warehouse", 0, "Z");
            eq(InventoryManager.Verdict.NONE, f.inv.checkAvailability(f.retail, none.PR_ID, 1, "Retail").verdict, "no stock anywhere");
        });
        test("Unit", "UT-11", "UC-001", "Correct credentials sign in", () -> {
            Fx f = new Fx();
            eq("James Wilson", f.auth.signIn(JAMES, Fx.PW).fullName(), "signed-in employee");
            eq("James Wilson", f.auth.signIn("  JAMES.WILSON@example.com ", Fx.PW).fullName(), "email is trimmed and case-insensitive");
        });
        test("Unit", "UT-12", "UC-001", "Wrong password and unknown email give the same generic message", () -> {
            Fx f = new Fx();
            fails(() -> f.auth.signIn(JAMES, "wrong"), "Invalid email or password.");
            fails(() -> f.auth.signIn("nobody@example.com", Fx.PW), "Invalid email or password.");
            fails(() -> f.auth.signIn(null, null), "Invalid email or password.");
        });
        test("Unit", "UT-13", "UC-001", "Password rule: 8+ characters, a digit and a special character", () -> {
            check(AuthService.passwordProblem("Ab#1") != null, "too short");
            check(AuthService.passwordProblem("Password#") != null, "no digit");
            check(AuthService.passwordProblem("Password12") != null, "no special");
            check(AuthService.passwordProblem("Pool#Pass1") == null, "valid password rejected");
        });
        test("Unit", "UT-14", "NFR-S01", "Passwords are salted PBKDF2 hashes, never plain text", () -> {
            String h1 = AuthService.hash("Pool#Pass1"), h2 = AuthService.hash("Pool#Pass1");
            check(!h1.contains("Pool#Pass1"), "plain text stored");
            check(!h1.equals(h2), "same password must hash differently (salt)");
            check(AuthService.verify("Pool#Pass1", h1) && !AuthService.verify("pool#pass1", h1), "verify");
        });
        test("Unit", "UT-15", "UC-007", "Sale totals: subtotal, 6.625% tax rounded to cents, total", () -> {
            Fx f = new Fx();
            SaleOrder o = f.sales.startSale(f.retail, "Retail", null);
            f.sales.addLine(f.retail, o.SO_ID, f.pid("PP-1001"), 2);
            near(499.98, f.sales.order(o.SO_ID).SO_Subtotal, "subtotal");
            near(33.12, f.sales.order(o.SO_ID).SO_Tax, "tax");
            near(533.10, f.sales.order(o.SO_ID).SO_Total, "total");
        });
        test("Unit", "UT-16", "UC-007", "Cannot add more than the selling location has (also across repeated adds)", () -> {
            Fx f = new Fx();
            SaleOrder o = f.sales.startSale(f.retail, "Retail", null);
            int pp = f.pid("PP-1001");
            fails(() -> f.sales.addLine(f.retail, o.SO_ID, pp, 5), "Only 4 of Pool Pump at Retail");
            f.sales.addLine(f.retail, o.SO_ID, pp, 3);
            fails(() -> f.sales.addLine(f.retail, o.SO_ID, pp, 2), "Only 4");
            eq(3, f.sales.lines(o.SO_ID).get(0).SLI_Quantity, "line quantity after refused add");
        });
        test("Unit", "UT-17", "UC-007", "Completing needs at least one item and a payment equal to the total", () -> {
            Fx f = new Fx();
            SaleOrder o = f.sales.startSale(f.retail, "Retail", null);
            fails(() -> f.sales.finalizeSale(f.retail, o.SO_ID, 0), "at least one item");
            f.sales.addLine(f.retail, o.SO_ID, f.pid("CT-2001"), 1);
            fails(() -> f.sales.finalizeSale(f.retail, o.SO_ID, 100), "must equal the total");
            eq("OPEN", f.sales.order(o.SO_ID).SO_Status, "status after refused payment");
        });
    }

    // ============================== INTEGRATION ==============================
    static void defineIntegration() {
        test("Integration", "IT-01", "UC-002", "Add product writes one PRODUCT, one INVENTORY row and one RECEIVE transaction", () -> {
            Fx f = new Fx();
            int p0 = f.rows(Product.class), i0 = f.rows(Inventory.class), t0 = f.rows(InventoryTransaction.class);
            Product p = f.inv.addProduct(f.wh, "PC-203", "Pool Cleaner 203", "Robot", 1, 4, 300, 449.99, 8, "Retail", 12, "R-04");
            eq(p0 + 1, f.rows(Product.class), "PRODUCT rows"); eq(i0 + 1, f.rows(Inventory.class), "INVENTORY rows");
            eq(t0 + 1, f.rows(InventoryTransaction.class), "transactions");
            InventoryTransaction t = f.db.find(InventoryTransaction.class, x -> x.PR_ID == p.PR_ID);
            eq("RECEIVE", t.IT_Type, "type"); eq(12, t.IT_QtyAfter, "quantity after");
        });
        test("Integration", "IT-02", "UC-003", "Move updates both stock rows and logs one TRANSFER with before/after quantities", () -> {
            Fx f = new Fx();
            int t0 = f.rows(InventoryTransaction.class);
            f.inv.moveInventory(f.wh, f.pid("PP-1001"), "Warehouse", "Retail", 5, "Restock retail");
            eq(10, f.qty("PP-1001", "Warehouse"), "warehouse"); eq(9, f.qty("PP-1001", "Retail"), "retail");
            eq(t0 + 1, f.rows(InventoryTransaction.class), "transactions");
            InventoryTransaction t = f.inv.lastTransactions(1).get(0);
            eq("TRANSFER", t.IT_Type, "type"); eq(15, t.IT_QtyBefore, "before"); eq(10, t.IT_QtyAfter, "source after");
            eq(Integer.valueOf(9), t.IT_DestQtyAfter, "destination after"); eq(3, t.EMP_Id, "who");
        });
        test("Integration", "IT-03", "UC-003", "Moving to a location with no stock row creates that row", () -> {
            Fx f = new Fx();
            int i0 = f.rows(Inventory.class);
            f.inv.moveInventory(f.wh, f.pid("CT-2001"), "Warehouse", "Parts", 5, "Parts counter stock");
            eq(i0 + 1, f.rows(Inventory.class), "INVENTORY rows"); eq(5, f.qty("CT-2001", "Parts"), "new row quantity");
        });
        test("Integration", "IT-04", "UC-003/UC-005", "A move that drops the source to the reorder level creates exactly one alert", () -> {
            Fx f = new Fx();
            int a0 = f.inv.activeAlerts().size();
            check(f.alert("PF-3001", "Retail") == null, "no alert yet (6 > 5)");
            f.inv.moveInventory(f.wh, f.pid("PF-3001"), "Retail", "Warehouse", 2, "return to warehouse");   // 6 -> 4
            eq(a0 + 1, f.inv.activeAlerts().size(), "active alerts");
            eq(4, f.alert("PF-3001", "Retail").LA_Quantity, "alert quantity");
        });
        test("Integration", "IT-05", "UC-003/receive", "Receiving enough stock switches the alert off", () -> {
            Fx f = new Fx();
            check(f.alert("PP-1001", "Retail") != null, "seed alert should exist (4 <= 5)");
            f.inv.receiveShipment(f.wh, f.pid("PP-1001"), "Retail", 15, "PO-1");
            check(f.alert("PP-1001", "Retail") == null, "alert should be inactive at 19");
            eq(19, f.qty("PP-1001", "Retail"), "stock");
        });
        test("Integration", "IT-06", "UC-005", "Adjustment writes an ADJUST transaction with employee and reason", () -> {
            Fx f = new Fx();
            f.inv.adjust(f.wh, f.pid("PP-1001"), "Warehouse", InventoryManager.AdjustType.PART_TAKEN, 2, "Used on service call", false);
            InventoryTransaction t = f.inv.lastTransactions(1).get(0);
            eq("ADJUST", t.IT_Type, "type"); eq(3, t.EMP_Id, "employee"); eq(15, t.IT_QtyBefore, "before"); eq(13, t.IT_QtyAfter, "after");
            check(t.IT_Reason.contains("Used on service call") && t.IT_Reason.contains("PART_TAKEN"), "reason text: " + t.IT_Reason);
        });
        test("Integration", "IT-07", "UC-007", "Finalizing a sale deducts stock, logs SALE transactions with the order id and completes the order", () -> {
            Fx f = new Fx();
            SaleOrder o = f.sales.startSale(f.retail, "Retail", 1);
            f.sales.addLine(f.retail, o.SO_ID, f.pid("CT-2001"), 1);
            f.sales.addLine(f.retail, o.SO_ID, f.pid("PF-3001"), 1);
            double total = f.sales.order(o.SO_ID).SO_Total;
            int t0 = f.rows(InventoryTransaction.class);
            f.sales.finalizeSale(f.retail, o.SO_ID, total);
            eq(39, f.qty("CT-2001", "Retail"), "chlorine"); eq(5, f.qty("PF-3001", "Retail"), "filter");
            eq(t0 + 2, f.rows(InventoryTransaction.class), "SALE transactions");
            eq(2, f.db.where(InventoryTransaction.class, t -> "SALE".equals(t.IT_Type) && t.SO_ID != null && t.SO_ID == o.SO_ID).size(), "SALE rows for this order");
            SaleOrder done = f.sales.order(o.SO_ID);
            eq("COMPLETE", done.SO_Status, "status"); near(total, done.SO_PaymentCollected, "payment");
        });
        test("Integration", "IT-08", "UC-007", "An open order does not reserve stock: the second order fails at completion", () -> {
            Fx f = new Fx();
            int pp = f.pid("PP-1001");
            SaleOrder o1 = f.sales.startSale(f.retail, "Retail", null), o2 = f.sales.startSale(f.retail, "Retail", null);
            f.sales.addLine(f.retail, o1.SO_ID, pp, 3);
            f.sales.addLine(f.retail, o2.SO_ID, pp, 3);               // allowed: nothing is reserved
            eq(4, f.qty("PP-1001", "Retail"), "stock with two open orders");
            f.sales.finalizeSale(f.retail, o1.SO_ID, f.sales.order(o1.SO_ID).SO_Total);
            eq(1, f.qty("PP-1001", "Retail"), "after first sale");
            fails(() -> f.sales.finalizeSale(f.retail, o2.SO_ID, f.sales.order(o2.SO_ID).SO_Total), "Not enough stock");
            eq("OPEN", f.sales.order(o2.SO_ID).SO_Status, "second order status"); eq(1, f.qty("PP-1001", "Retail"), "stock after refused sale");
        });
        test("Integration", "IT-09", "UC-002/UC-007", "Pool Cleaner 203: selling 5 takes Retail from 12 to 7 and raises a low-stock alert", () -> {
            Fx f = new Fx();
            Product p = f.inv.addProduct(f.wh, "PC-203", "Pool Cleaner 203", "Robot", 1, 4, 300, 449.99, 8, "Retail", 12, "R-04");
            check(f.alert("PC-203", "Retail") == null, "no alert at 12 (> 8)");
            SaleOrder o = f.sales.startSale(f.retail, "Retail", null);
            f.sales.addLine(f.retail, o.SO_ID, p.PR_ID, 5);
            f.sales.finalizeSale(f.retail, o.SO_ID, f.sales.order(o.SO_ID).SO_Total);
            eq(7, f.qty("PC-203", "Retail"), "quantity"); eq(7, f.alert("PC-203", "Retail").LA_Quantity, "alert quantity");
        });
        test("Integration", "IT-10", "UC-005", "Further drops while already low update the alert instead of duplicating it", () -> {
            Fx f = new Fx();
            int a0 = f.inv.activeAlerts().size();
            f.inv.adjust(f.gm, f.pid("PP-1001"), "Retail", InventoryManager.AdjustType.PART_TAKEN, 1, "used", false);   // 4 -> 3
            eq(a0, f.inv.activeAlerts().size(), "alert count"); eq(3, f.alert("PP-1001", "Retail").LA_Quantity, "alert quantity");
        });
        test("Integration", "IT-11", "NFR-R01", "A failure half-way through completing a sale rolls everything back", () -> {
            Fx f = new Fx();
            SaleOrder o = f.sales.startSale(f.retail, "Retail", null);
            f.sales.addLine(f.retail, o.SO_ID, f.pid("CT-2001"), 1);
            f.sales.addLine(f.retail, o.SO_ID, f.pid("PF-3001"), 1);
            double total = f.sales.order(o.SO_ID).SO_Total;
            String before = f.db.fingerprint();
            int[] calls = {0};
            f.inv.faultInjector = () -> { if (++calls[0] == 2) throw new IllegalStateException("simulated crash"); };
            try { f.sales.finalizeSale(f.retail, o.SO_ID, total); throw new AssertionError("fault should have escaped"); }
            catch (IllegalStateException expected) { /* good */ }
            eq(before, f.db.fingerprint(), "database after failed sale");
        });
        test("Integration", "IT-12", "NFR-R01", "A failure half-way through a move leaves both locations untouched", () -> {
            Fx f = new Fx();
            String before = f.db.fingerprint();
            int[] calls = {0};
            f.inv.faultInjector = () -> { if (++calls[0] == 2) throw new IllegalStateException("simulated crash"); };
            try { f.inv.moveInventory(f.wh, f.pid("PP-1001"), "Warehouse", "Retail", 5, "x"); throw new AssertionError("fault should have escaped"); }
            catch (IllegalStateException expected) { /* good */ }
            eq(before, f.db.fingerprint(), "database after failed move");
        });
        test("Integration", "IT-13", "UC-001", "Password reset replaces the stored hash; the old password stops working", () -> {
            Fx f = new Fx();
            f.auth.tokenGenerator = () -> "111222";
            String oldHash = f.gm.EMP_Password;
            f.auth.resetPassword(f.auth.requestReset(JAMES), "NewPool#9x");
            check(!f.db.find(Employee.class, e -> e.EMP_Id == 1).EMP_Password.equals(oldHash), "hash unchanged");
            fails(() -> f.auth.signIn(JAMES, Fx.PW), "Invalid");
            eq("James Wilson", f.auth.signIn(JAMES, "NewPool#9x").fullName(), "new password signs in");
            fails(() -> f.auth.resetPassword("111222", "Another#99x"), "not valid");    // codes are single use
        });
        test("Integration", "IT-14", "NFR-R01", "Commit hook (the SQLite save) runs once per successful transaction and never after a failure", () -> {
            Fx f = new Fx();
            int[] saves = {0};
            f.db.commitHook = d -> saves[0]++;
            f.inv.receiveShipment(f.wh, f.pid("PP-1001"), "Warehouse", 1, "x");
            eq(1, saves[0], "saves after one receive");
            f.db.tx(() -> f.db.tx(() -> null));
            eq(2, saves[0], "nested transactions save once");
            try { f.db.txVoid(() -> { throw new IllegalStateException("boom"); }); } catch (IllegalStateException ignored) { }
            eq(2, saves[0], "no save after a failed transaction");
        });
        test("Integration", "IT-15", "NFR-R01", "SQLite round trip: save everything, load into a new Db, nothing differs", () -> {
            if (!SqlitePersistence.driverAvailable()) throw new Skip("sqlite-jdbc jar not on the classpath");
            Fx f = new Fx();
            Path file = Files.createTempFile("buddpools", ".db");
            try {
                SqlitePersistence sp = SqlitePersistence.open(file.toString());
                sp.createSchema(); sp.save(f.db);
                Db copy = new Db();
                sp.load(copy); sp.close();
                eq(f.db.fingerprint(), copy.fingerprint(), "reloaded database");
            } finally { Files.deleteIfExists(file); }
        });
        test("Integration", "IT-16", "10.1 SQL", "Table definitions match the Java entities (same order, every column present)", () -> {
            eq(Db.TABLES.length, Schema.DDL.length, "table count");
            for (int i = 0; i < Db.TABLES.length; i++) {
                String ddl = Schema.DDL[i], table = Db.tableName(Db.TABLES[i]);
                check(ddl.startsWith("CREATE TABLE " + table + " ("), "DDL #" + i + " should create " + table);
                for (java.lang.reflect.Field fl : Db.columns(Db.TABLES[i]))
                    check(ddl.contains(fl.getName() + " "), table + " is missing column " + fl.getName());
            }
        });
        test("Integration", "IT-17", "UC-007", "Walk-in sale keeps a null customer; a customer sale keeps the customer id", () -> {
            Fx f = new Fx();
            SaleOrder walk = f.sales.startSale(f.retail, "Retail", null), cust = f.sales.startSale(f.retail, "Retail", 2);
            check(f.sales.order(walk.SO_ID).CU_Id == null, "walk-in should have no customer");
            eq(Integer.valueOf(2), f.sales.order(cust.SO_ID).CU_Id, "customer id");
            fails(() -> f.sales.startSale(f.retail, "Retail", 99), "Customer not found");
        });
        test("Integration", "IT-18", "Sample data", "Seed data is consistent: every foreign key points at an existing row", () -> {
            Fx f = new Fx();
            for (Employee e : f.db.all(Employee.class)) check(f.db.find(Department.class, d -> d.DPT_ID == e.DPT_ID) != null, "employee dept " + e.EMP_Id);
            for (Product p : f.db.all(Product.class)) {
                check(f.db.find(Supplier.class, s -> s.SUP_ID == p.SUP_ID) != null, "product supplier " + p.PR_ID);
                check(f.db.find(ProductCategory.class, c -> c.PC_ID == p.PC_ID) != null, "product category " + p.PR_ID);
            }
            for (Inventory i : f.db.all(Inventory.class)) check(f.inv.product(i.PR_ID) != null, "inventory product " + i.PR_ID);
            for (SaleLineItem l : f.db.all(SaleLineItem.class)) check(f.sales.order(l.SO_ID) != null, "line order " + l.SO_ID);
            for (SaleOrder o : f.db.all(SaleOrder.class)) check(o.CU_Id == null || f.db.find(Customer.class, c -> c.CU_Id == o.CU_Id) != null, "order customer " + o.SO_ID);
            for (InventoryTransaction t : f.db.all(InventoryTransaction.class)) check(f.inv.product(t.PR_ID) != null, "txn product " + t.IT_ID);
        });
    }

    // ============================== SYSTEM ==============================
    static void defineSystem() {
        test("System", "ST-01", "UC-001", "Manager signs in and sees the dashboard with restock tasks", () -> {
            Fx f = new Fx();
            String out = f.go(cat(Fx.login(JAMES), a("0", "0"))).out();
            has(out, "Welcome, James Wilson (General Manager)."); has(out, "Restock tasks: 2 low-stock alert(s).");
            has(out, "8) Low-stock alerts"); has(out, "Signed out."); has(out, "Goodbye.");
        });
        test("System", "ST-02", "UC-001", "Wrong password is refused and no menu appears", () -> {
            Fx f = new Fx();
            String out = f.go("1", JAMES, "wrong-password", "0").out();
            has(out, "Invalid email or password."); hasNot(out, "Main menu"); hasNot(out, "Welcome");
        });
        test("System", "ST-03", "UC-001", "Forgot password: reset code, new password, then sign in with it", () -> {
            Fx f = new Fx();
            Run r = f.script("2", JAMES, "424242", "NewPool#9x", "1", JAMES, "NewPool#9x", "0", "0");
            r.app.auth.tokenGenerator = () -> "424242";
            r.app.run();
            has(r.out(), "Password changed."); has(r.out(), "Welcome, James Wilson");
        });
        test("System", "ST-04", "UC-001", "A weak new password is refused during reset", () -> {
            Fx f = new Fx();
            Run r = f.script("2", JAMES, "424242", "short", "1", JAMES, Fx.PW, "0", "0");
            r.app.auth.tokenGenerator = () -> "424242";
            r.app.run();
            has(r.out(), "at least 8 characters"); has(r.out(), "Welcome, James Wilson");   // old password still works
        });
        test("System", "ST-05", "UC-001/NFR-S01", "Roles: a retail associate has no add-product option and is refused if she types it", () -> {
            Fx f = new Fx();
            String out = f.go(cat(Fx.login(SARAH), a("4", "0", "0"))).out();
            has(out, "3) New sale"); hasNot(out, "4) Add new product"); hasNot(out, "Low-stock alerts");
            has(out, "You are not authorized to use that function.");
        });
        test("System", "ST-06", "UC-004", "Search: results table, product detail with LOW STOCK flag, and a no-match message", () -> {
            Fx f = new Fx();
            String out = f.go(cat(Fx.login(SARAH), a("1", "pump", "", "n", "PP-1001", "1", "zzz", "", "n", "0", "0"))).out();
            has(out, "PP-1001"); has(out, "Pool Pump"); has(out, "bin R-01  LOW STOCK"); has(out, "No items found.");
        });
        test("System", "ST-07", "UC-006", "Availability: at counter, elsewhere in the store, and partial", () -> {
            Fx f = new Fx();
            String out = f.go(cat(Fx.login(SARAH), a("2", "PP-1001", "2", "", "2", "PP-1001", "10", "", "2", "PP-1001", "50", "", "0", "0"))).out();
            has(out, "AVAILABLE at Retail: 4 in stock.");
            has(out, "NOT ENOUGH at Retail (4 in stock), but 19 available across locations."); has(out, "Ask a warehouse associate");
            has(out, "PARTIAL: only 19 in stock across all locations; cannot fill 50.");
        });
        test("System", "ST-08", "UC-002", "Warehouse associate adds Pool Cleaner 203; product, stock row and RECEIVE record exist", () -> {
            Fx f = new Fx();
            String out = f.go(cat(Fx.login(ROBERT), a("4", "PC-203", "Pool Cleaner 203", "Robotic pool cleaner", "1", "4", "300", "449.99", "8", "Retail", "12", "R-04", "0", "0"))).out();
            has(out, "Product added: PC-203 - Pool Cleaner 203 (12 at Retail).");
            eq(12, f.qty("PC-203", "Retail"), "stock"); eq("RECEIVE", f.inv.lastTransactions(1).get(0).IT_Type, "last transaction");
        });
        test("System", "ST-09", "UC-003", "Move 5 pumps from Warehouse to Retail", () -> {
            Fx f = new Fx();
            String out = f.go(cat(Fx.login(ROBERT), a("5", "PP-1001", "Warehouse", "Retail", "5", "Restock retail", "0", "0"))).out();
            has(out, "Moved 5 x Pool Pump from Warehouse to Retail. Warehouse: 15 -> 10, Retail: now 9.");
            eq(10, f.qty("PP-1001", "Warehouse"), "warehouse"); eq(9, f.qty("PP-1001", "Retail"), "retail");
            check(f.alert("PP-1001", "Retail") == null, "alert should clear at 9");
        });
        test("System", "ST-10", "UC-003", "Moving more than exists is refused with the available amount", () -> {
            Fx f = new Fx();
            String out = f.go(cat(Fx.login(ROBERT), a("5", "PP-1001", "Retail", "Warehouse", "50", "x", "0", "0"))).out();
            has(out, "ERROR: Only 4 available at Retail."); eq(4, f.qty("PP-1001", "Retail"), "retail unchanged");
        });
        test("System", "ST-11", "UC-003/receive", "Receive a shipment: Warehouse pumps 15 -> 40", () -> {
            Fx f = new Fx();
            String out = f.go(cat(Fx.login(ROBERT), a("7", "PP-1001", "Warehouse", "25", "PO-1001", "0", "0"))).out();
            has(out, "Received 25 x Pool Pump at Warehouse: 15 -> 40."); eq(40, f.qty("PP-1001", "Warehouse"), "stock");
        });
        test("System", "ST-12", "UC-005", "Small adjustment (damaged, 2 units) goes through without approval", () -> {
            Fx f = new Fx();
            String out = f.go(cat(Fx.login(ROBERT), a("6", "PP-1001", "Warehouse", "2", "2", "Water damage", "0", "0"))).out();
            has(out, "Adjusted Pool Pump at Warehouse: 15 -> 13."); hasNot(out, "manager approval");
        });
        test("System", "ST-13", "UC-005", "Large adjustment needs a manager sign-in; approval is recorded", () -> {
            Fx f = new Fx();
            String out = f.go(cat(Fx.login(ROBERT), a("6", "CT-2001", "Warehouse", "3", "150", "Cycle count", JAMES, Fx.PW, "0", "0"))).out();
            has(out, "need manager approval"); has(out, "Adjusted Chlorine Tablets at Warehouse: 200 -> 150.");
            eq(150, f.qty("CT-2001", "Warehouse"), "stock");
            check(f.inv.lastTransactions(1).get(0).IT_Reason.contains("approved by James Wilson"), "approval not recorded");
        });
        test("System", "ST-14", "UC-005", "Approval by someone who cannot approve is refused and stock stays the same", () -> {
            Fx f = new Fx();
            String out = f.go(cat(Fx.login(ROBERT), a("6", "CT-2001", "Warehouse", "3", "150", "Cycle count", SARAH, Fx.PW, "0", "0"))).out();
            has(out, "That account cannot approve adjustments."); eq(200, f.qty("CT-2001", "Warehouse"), "stock unchanged");
        });
        test("System", "ST-15", "UC-007", "Customer sale: two pumps, total $533.10, stock deducted, low-stock notice", () -> {
            Fx f = new Fx();
            String out = f.go(cat(Fx.login(SARAH), a("3", "", "emily.carter@example.com", "1", "PP-1001", "2", "4", "533.10", "0", "0"))).out();
            has(out, "Customer: Emily Carter"); has(out, "Total 533.10"); has(out, "COMPLETE. Total $533.10 paid.");
            has(out, "LOW STOCK ALERT: Pool Pump at Retail is down to 2.");
            eq(2, f.qty("PP-1001", "Retail"), "retail stock");
        });
        test("System", "ST-16", "UC-007", "Walk-in sale with the wrong payment is refused; cancelling leaves stock alone", () -> {
            Fx f = new Fx();
            String out = f.go(cat(Fx.login(SARAH), a("3", "", "", "1", "CT-2001", "1", "4", "100", "5", "0", "0"))).out();
            has(out, "(walk-in)"); has(out, "Payment must equal the total of $122.73."); has(out, "cancelled");
            eq(40, f.qty("CT-2001", "Retail"), "stock unchanged");
            eq(3, f.db.where(SaleOrder.class, o -> "COMPLETE".equals(o.SO_Status)).size(), "completed sales (the 3 from the seed only)");
            eq("CANCELLED", f.sales.order(4).SO_Status, "status of the cancelled sale");
        });
        test("System", "ST-17", "UC-007", "Asking for more than the counter holds is refused", () -> {
            Fx f = new Fx();
            String out = f.go(cat(Fx.login(SARAH), a("3", "", "", "1", "PP-1001", "9", "5", "0", "0"))).out();
            has(out, "ERROR: Only 4 of Pool Pump at Retail.");
        });
        test("System", "ST-18", "UC-002/UC-007", "End to end: add Pool Cleaner 203 (12), sell 5, stock 7 raises a low-stock alert", () -> {
            Fx f = new Fx();
            double sub = SalesManager.round2(449.99 * 5);
            double total = SalesManager.round2(sub + SalesManager.round2(sub * SalesManager.TAX_RATE));
            String out = f.go(cat(Fx.login(ROBERT), a("4", "PC-203", "Pool Cleaner 203", "Robotic pool cleaner", "1", "4", "300", "449.99", "8", "Retail", "12", "R-04", "0"),
                    Fx.login(SARAH), a("3", "", "", "1", "PC-203", "5", "4", String.format("%.2f", total), "0"),
                    Fx.login(JAMES), a("8", "0", "0"))).out();
            has(out, "LOW STOCK ALERT: Pool Cleaner 203 at Retail is down to 7.");
            has(out, "PC-203 Pool Cleaner 203 at Retail: 7 on hand (reorder level 8)");
            eq(7, f.qty("PC-203", "Retail"), "stock");
        });
        test("System", "ST-19", "NFR-P01", "Performance: search across 1,500 products answers in under 2 seconds", () -> {
            Fx f = new Fx();
            for (int i = 1; i <= 1500; i++) {
                Product p = new Product();
                p.PR_ID = 1000 + i; p.SUP_ID = 1; p.PC_ID = 1 + i % 4; p.PR_PartNumber = String.format("BULK-%05d", i); p.PR_Name = "Bulk item " + i;
                p.PR_Description = ""; p.PR_UnitCost = 1; p.PR_UnitPrice = 2; p.PR_ReorderLevel = 5; p.PR_Active = true;
                f.db.insert(p);
                Inventory inv = new Inventory(); inv.PR_ID = p.PR_ID; inv.INV_Location = "Warehouse"; inv.INV_Quantity = i % 9; inv.INV_Bin = "B"; f.db.insert(inv);
            }
            long t0 = System.nanoTime();
            int hits = f.inv.search(f.retail, "BULK-007", null, false).size();
            int low = f.inv.search(f.retail, "", null, true).size();
            long ms = (System.nanoTime() - t0) / 1_000_000;
            note("1,503 products; search + low-stock search took " + ms + " ms");
            check(hits == 100 && low > 1000, "unexpected result counts: " + hits + " / " + low);
            check(ms < 2000, "too slow: " + ms + " ms");
        });
        test("System", "ST-20", "NFR-R01", "Reliability: a crash while completing a 2-item sale leaves stock, transactions and the order intact", () -> {
            Fx f = new Fx();
            int t0 = f.rows(InventoryTransaction.class);
            double total = SalesManager.round2(115.10 + 129.95);
            total = SalesManager.round2(total + SalesManager.round2(total * SalesManager.TAX_RATE));
            // exact payment, so the failure is the injected crash and not a payment mismatch
            Run r = f.script(cat(Fx.login(SARAH), a("3", "", "", "1", "CT-2001", "1", "1", "PF-3001", "1", "4", String.format("%.2f", total), "5", "0", "0")));
            int[] calls = {0};
            r.app.inv.faultInjector = () -> { if (++calls[0] == 2) throw new BusinessException("Simulated system failure"); };
            r.app.run();
            has(r.out(), "ERROR: Simulated system failure");
            eq(40, f.qty("CT-2001", "Retail"), "chlorine unchanged"); eq(6, f.qty("PF-3001", "Retail"), "filter unchanged");
            eq(t0, f.rows(InventoryTransaction.class), "no partial transactions");
            eq(0, f.db.where(SaleOrder.class, o -> "COMPLETE".equals(o.SO_Status) && o.SO_ID > 3).size(), "no completed sale");
        });
        test("System", "ST-21", "NFR-S01", "Security: inactive account refused; stored passwords are hashes; warehouse cannot sell", () -> {
            Fx f = new Fx();
            f.emp(ROBERT).EMP_Active = false;
            String out = f.go("1", ROBERT, Fx.PW, "0").out();
            has(out, "Invalid email or password."); hasNot(out, "Welcome");
            for (Employee e : f.db.all(Employee.class)) check(!e.EMP_Password.equals(Fx.PW) && AuthService.verify(Fx.PW, e.EMP_Password), "password storage for " + e.EMP_Email);
            Fx g = new Fx();
            has(g.go(cat(Fx.login(ROBERT), a("3", "0", "0"))).out(), "You are not authorized to use that function.");
        });
    }


    // ============================== EXTRA (rules from the full use-case text) ==============================
    static void defineExtra() {
        test("Unit", "UT-18", "UC-001", "Five failed sign-ins lock the account for 15 minutes", () -> {
            Fx f = new Fx();
            long[] now = {1_000_000L};
            f.auth.clock = () -> now[0];
            for (int i = 0; i < 5; i++) fails(() -> f.auth.signIn(JAMES, "bad"), "Invalid email or password.");
            fails(() -> f.auth.signIn(JAMES, Fx.PW), "locked");
            now[0] += 14 * 60 * 1000L;
            fails(() -> f.auth.signIn(JAMES, Fx.PW), "locked");
            now[0] += 2 * 60 * 1000L;
            eq("James Wilson", f.auth.signIn(JAMES, Fx.PW).fullName(), "sign in after the lock expires");
        });
        test("Unit", "UT-19", "UC-002", "Unit price must be greater than unit cost", () -> {
            Fx f = new Fx();
            fails(() -> f.inv.addProduct(f.wh, "P-1", "Same", "", 1, 1, 10, 10, 1, "Warehouse", 1, "X"), "greater than unit cost");
            fails(() -> f.inv.addProduct(f.wh, "P-2", "Less", "", 1, 1, 10, 5, 1, "Warehouse", 1, "X"), "greater than unit cost");
        });
        test("Unit", "UT-20", "UC-005", "Approval rule: more than 20% needs a manager; when stock is 0 any change does", () -> {
            Fx f = new Fx();
            f.inv.adjust(f.wh, f.pid("PP-1001"), "Warehouse", InventoryManager.AdjustType.PART_TAKEN, 3, "20 percent", false);   // 15 -> 12
            try { f.inv.adjust(f.wh, f.pid("PP-1001"), "Warehouse", InventoryManager.AdjustType.PART_TAKEN, 3, "25 percent", false); throw new AssertionError("3 of 12 (25%) should need approval"); }
            catch (ApprovalRequired expected) { /* good */ }
            Product none = f.inv.addProduct(f.wh, "Z-9", "Empty item", "", 1, 1, 1, 2, 1, "Warehouse", 0, "Z");
            try { f.inv.adjust(f.wh, none.PR_ID, "Warehouse", InventoryManager.AdjustType.COUNT_CORRECTION, 5, "found stock", false); throw new AssertionError("change from zero should need approval"); }
            catch (ApprovalRequired expected) { /* good */ }
            f.inv.adjust(f.gm, none.PR_ID, "Warehouse", InventoryManager.AdjustType.COUNT_CORRECTION, 5, "found stock", false);
            eq(5, f.qty("Z-9", "Warehouse"), "manager count correction");
        });
        test("Integration", "IT-19", "UC-007", "Finalizing an already COMPLETE order returns it and does not sell or deduct again", () -> {
            Fx f = new Fx();
            SaleOrder o = f.sales.startSale(f.retail, "Retail", null);
            f.sales.addLine(f.retail, o.SO_ID, f.pid("CT-2001"), 1);
            double total = f.sales.order(o.SO_ID).SO_Total;
            f.sales.finalizeSale(f.retail, o.SO_ID, total);
            int t0 = f.rows(InventoryTransaction.class);
            SaleOrder again = f.sales.finalizeSale(f.retail, o.SO_ID, total);
            eq("COMPLETE", again.SO_Status, "status"); eq(39, f.qty("CT-2001", "Retail"), "stock deducted once");
            eq(t0, f.rows(InventoryTransaction.class), "no new transactions");
        });
        test("System", "ST-22", "UC-001/NFR-S01", "Five wrong passwords lock the account even if the sixth try is correct", () -> {
            Fx f = new Fx();
            String out = f.go("1", JAMES, "x", "1", JAMES, "x", "1", JAMES, "x", "1", JAMES, "x", "1", JAMES, "x", "1", JAMES, Fx.PW, "0").out();
            has(out, "locked for 15 minutes"); hasNot(out, "Welcome");
        });
    }

    // ------------------------------------------------------------------ runner

    public static void main(String[] args) throws Exception {
        define();
        int pass = 0, fail = 0, skip = 0;
        Map<String, int[]> perLevel = new LinkedHashMap<>();
        StringBuilder report = new StringBuilder();
        report.append("Budd Pools and Spas - test report\n").append("Run: ").append(InventoryManager.now()).append("\n\n");
        for (T t : TESTS) {
            current = t;
            int[] counts = perLevel.computeIfAbsent(t.level, k -> new int[3]);
            try { t.body.run(); t.status = "PASS"; pass++; counts[0]++; }
            catch (Skip s) { t.status = "SKIP"; t.detail = s.getMessage(); skip++; counts[2]++; }
            catch (Throwable e) { t.status = "FAIL"; t.detail = e.getMessage() == null ? e.toString() : e.getMessage(); fail++; counts[1]++; }
            String line = String.format("%-4s %-6s [%s] %s", t.status, t.id, t.covers, t.name);
            report.append(line).append('\n');
            System.out.println(line);
            if (!t.note.isEmpty()) { report.append("       note: ").append(t.note).append('\n'); System.out.println("       note: " + t.note); }
            if (!t.detail.isEmpty()) { String d = "       " + t.detail.replace("\n", "\n       "); report.append(d).append('\n'); System.out.println(d); }
        }
        report.append("\nSummary\n");
        System.out.println("\nSummary");
        for (Map.Entry<String, int[]> e : perLevel.entrySet()) {
            String s = String.format("  %-12s pass %2d   fail %d   skipped %d", e.getKey(), e.getValue()[0], e.getValue()[1], e.getValue()[2]);
            report.append(s).append('\n'); System.out.println(s);
        }
        String total = String.format("  TOTAL        pass %2d   fail %d   skipped %d", pass, fail, skip);
        report.append(total).append('\n').append("\nNot automated: NFR-U01 (usability) is checked by hand.\n");
        System.out.println(total);
        Files.write(Paths.get("test-report.txt"), report.toString().getBytes("UTF-8"));
        System.exit(fail == 0 ? 0 : 1);
    }
}
