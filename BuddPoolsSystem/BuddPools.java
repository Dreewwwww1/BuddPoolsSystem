/*
 * ====================================================================
 *  BUDD POOLS AND SPAS - INVENTORY & SALES EXTENSION   (single file)
 * ====================================================================
 *  Everything in one file: the Java code below, plus the README, the SQL script
 *  and the test results as comments at the bottom.
 *
 *  HOW TO RUN  (needs Java 11 or newer; save this file as BuddPools.java)
 *
 *    Run the system (in-memory sample data, resets every run):
 *        java BuddPools.java --memory
 *
 *    Run ALL tests (unit, integration, system) and write test-report.txt:
 *        java BuddPools.java --test
 *
 *    Print the CREATE TABLE statements / the full SQL script with sample rows:
 *        java BuddPools.java --schema
 *        java BuddPools.java --dump-sql
 *
 *    Save to a real SQLite file (buddpools.db): download sqlite-jdbc-3.36.0.3.jar
 *    (Maven Central, org.xerial:sqlite-jdbc) into the same folder, then:
 *        Mac/Linux:  java -cp sqlite-jdbc-3.36.0.3.jar BuddPools.java
 *        Windows:    java -cp sqlite-jdbc-3.36.0.3.jar BuddPools.java
 *    (the same --test flag then also runs the SQLite save/load test IT-15)
 *
 *    Or compile it the classic way:
 *        javac BuddPools.java       then       java Main --memory       or       java Main --test
 *
 *  DEMO LOGINS (password for all: Pool#Pass1)
 *    james.wilson@example.com   General Manager
 *    sarah.davis@example.com    Retail Associate
 *    robert.miller@example.com  Warehouse Associate
 *
 *  CONTENTS OF THIS FILE
 *    1. Java code:  Main, App, Auth (AuthService/Roles), InventoryManager, SalesManager,
 *                   Db, Models, Schema, SqlitePersistence, Seed, TestRunner
 *    2. (at the bottom, as comments)  README, SQL script, test results
 * ====================================================================
 */

import java.io.*;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.*;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.sql.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

// ====================================================================
// Main
// ====================================================================
class Main {
    public static void main(String[] args) throws Exception {
        java.util.List<String> flags = java.util.Arrays.asList(args);
        if (flags.contains("--test")) { TestRunner.main(new String[0]); return; }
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

// ====================================================================
// App
// ====================================================================
/** Console user interface for UC-001 .. UC-007. Input and output are injectable so system tests can script it. */
class App {
    static class InputEnded extends RuntimeException { }

    final Db db;
    final AuthService auth;
    final InventoryManager inv;
    final SalesManager sales;
    private final BufferedReader in;
    private final PrintStream out;
    boolean echo;                    // print typed input back (for transcripts of scripted runs)
    Employee user;

    App(Db db, BufferedReader in, PrintStream out) {
        this.db = db; this.in = in; this.out = out;
        this.inv = new InventoryManager(db);
        this.auth = new AuthService(db);
        this.sales = new SalesManager(db, inv);
    }

    // ------------------------------------------------------------------ input helpers

    private String read(String prompt) {
        out.print(prompt);
        out.flush();
        try {
            String line = in.readLine();
            if (line == null) throw new InputEnded();
            if (echo) out.println(line);
            return line.trim();
        } catch (IOException e) { throw new InputEnded(); }
    }

    private int readInt(String prompt) {
        String s = read(prompt);
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { throw new BusinessException("Please enter a whole number."); }
    }

    private double readMoney(String prompt) {
        String s = read(prompt).replace("$", "");
        try { return Double.parseDouble(s); } catch (NumberFormatException e) { throw new BusinessException("Please enter an amount like 12.50."); }
    }

    private boolean yes(String prompt) { return read(prompt).toLowerCase().startsWith("y"); }

    // ------------------------------------------------------------------ top level

    void run() {
        out.println("=== Budd Pools and Spas - Inventory & Sales System ===");
        try {
            while (true) {
                out.println();
                out.println("1) Sign in");
                out.println("2) Forgot password");
                out.println("0) Exit");
                String c = read("Choice: ");
                try {
                    if (c.equals("1")) { if (signIn()) session(); }
                    else if (c.equals("2")) forgotPassword();
                    else if (c.equals("0")) { out.println("Goodbye."); return; }
                    else out.println("Invalid choice.");
                } catch (BusinessException e) { out.println("ERROR: " + e.getMessage()); }
            }
        } catch (InputEnded e) {
            out.println();
            out.println("(end of input)");
        }
    }

    // ------------------------------------------------------------------ UC-001 sign in / reset

    private boolean signIn() {
        String email = read("Email: ");
        String pw = read("Password: ");
        try {
            user = auth.signIn(email, pw);
        } catch (BusinessException e) { out.println("ERROR: " + e.getMessage()); return false; }
        out.println("Welcome, " + user.fullName() + " (" + user.EMP_Role + ").");
        return true;
    }

    private void forgotPassword() {
        String email = read("Account email: ");
        String token = auth.requestReset(email);
        out.println("A reset code has been sent to " + email + ". (demo: the code is " + token + ")");
        String code = read("Reset code: ");
        String np = read("New password: ");
        auth.resetPassword(code, np);
        out.println("Password changed. You can sign in with your new password.");
    }

    // ------------------------------------------------------------------ session

    private void session() {
        dashboard();
        while (true) {
            out.println();
            menu();
            String c = read("Choice: ");
            try {
                switch (c) {
                    case "1": searchItem(); break;
                    case "2": verifyAvailability(); break;
                    case "3": newSale(); break;
                    case "4": addProduct(); break;
                    case "5": moveInventory(); break;
                    case "6": adjustInventory(); break;
                    case "7": receiveShipment(); break;
                    case "8": lowStock(); break;
                    case "0": out.println("Signed out."); user = null; return;
                    default: out.println("Invalid choice.");
                }
            } catch (BusinessException e) { out.println("ERROR: " + e.getMessage()); }
        }
    }

    private void dashboard() {
        if (Roles.can(user, Perm.RECEIVE)) {
            List<LowStockAlert> alerts = inv.activeAlerts();
            out.println("Restock tasks: " + alerts.size() + " low-stock alert(s).");
            for (LowStockAlert a : alerts) out.println("  - " + alertLine(a));
        } else {
            out.println("Ready to help customers.");
        }
    }

    private void menu() {
        out.println("--- Main menu ---");
        if (Roles.can(user, Perm.SEARCH)) out.println("1) Search item");
        if (Roles.can(user, Perm.AVAILABILITY)) out.println("2) Verify availability");
        if (Roles.can(user, Perm.SALE)) out.println("3) New sale");
        if (Roles.can(user, Perm.ADD_PRODUCT)) out.println("4) Add new product");
        if (Roles.can(user, Perm.MOVE)) out.println("5) Move inventory");
        if (Roles.can(user, Perm.ADJUST)) out.println("6) Review / adjust inventory");
        if (Roles.can(user, Perm.RECEIVE)) out.println("7) Receive shipment");
        if (Roles.can(user, Perm.RECEIVE)) out.println("8) Low-stock alerts");
        out.println("0) Sign out");
    }

    // ------------------------------------------------------------------ UC-002 search

    private void searchItem() {
        Roles.require(user, Perm.SEARCH);
        String q = read("Search (part number, name or category; blank = all): ");
        out.println("Categories: " + categoryList());
        String cat = read("Category number (blank = any): ");
        Integer catId = null;
        if (!cat.isEmpty()) {
            try { catId = Integer.parseInt(cat); } catch (NumberFormatException e) { throw new BusinessException("Please enter a whole number."); }
        }
        boolean low = yes("Low stock only? (y/n): ");
        List<Product> found = inv.search(user, q, catId, low);
        if (found.isEmpty()) { out.println("No items found. Check the spelling or search by part number."); return; }
        out.println(String.format("%-10s %-22s %10s %7s", "Part #", "Name", "Price", "Total"));
        for (Product p : found)
            out.println(String.format("%-10s %-22s %10.2f %7d%s%s", p.PR_PartNumber, p.PR_Name, p.PR_UnitPrice,
                    inv.totalQuantity(p.PR_ID), inv.isLowAnywhere(p.PR_ID) ? "  LOW" : "", p.PR_Active ? "" : "  (inactive)"));
        String pn = read("Part number for details (blank = back): ");
        if (pn.isEmpty()) return;
        Product p = inv.findByPartNumber(pn);
        if (p == null || (!p.PR_Active && !Roles.can(user, Perm.VIEW_INACTIVE))) throw new BusinessException("Product not found.");
        showProduct(p);
    }

    private void showProduct(Product p) {
        out.println(p.PR_PartNumber + " - " + p.PR_Name + " ($" + String.format("%.2f", p.PR_UnitPrice) + ")");
        if (!p.PR_Description.isEmpty()) out.println("  " + p.PR_Description);
        out.println("  Reorder level: " + p.PR_ReorderLevel);
        for (Inventory i : inv.stockLines(p.PR_ID))
            out.println(String.format("  %-10s qty %4d  bin %s%s", i.INV_Location, i.INV_Quantity, i.INV_Bin,
                    inv.checkLowStock(p.PR_ID, i.INV_Location) ? "  LOW STOCK" : ""));
    }

    private String categoryList() {
        StringBuilder sb = new StringBuilder();
        for (ProductCategory c : db.all(ProductCategory.class)) sb.append(c.PC_ID).append('=').append(c.PC_Name).append("  ");
        return sb.toString().trim();
    }

    // ------------------------------------------------------------------ UC-003 availability

    private String defaultCounter() { return Roles.PARTS.equals(user.EMP_Role) ? "Parts" : "Retail"; }

    private void verifyAvailability() {
        Roles.require(user, Perm.AVAILABILITY);
        String pn = read("Part number: ");
        Product p = inv.findByPartNumber(pn);
        if (p == null) throw new BusinessException("Item not found.");
        String qs = read("Quantity needed [1]: ");
        int qty;
        if (qs.isEmpty()) qty = 1;
        else try { qty = Integer.parseInt(qs); } catch (NumberFormatException e) { throw new BusinessException("Please enter a whole number."); }
        String loc = read("Counter location [" + defaultCounter() + "]: ");
        if (loc.isEmpty()) loc = defaultCounter();
        InventoryManager.Availability a = inv.checkAvailability(user, p.PR_ID, qty, loc);
        showProduct(p);
        switch (a.verdict) {
            case AT_COUNTER: out.println("AVAILABLE at " + loc + ": " + a.atCounter + " in stock."); break;
            case OTHER_LOCATIONS:
                out.println("NOT ENOUGH at " + loc + " (" + a.atCounter + " in stock), but " + a.total + " available across locations.");
                out.println("Ask a warehouse associate to move stock to " + loc + ".");
                break;
            case PARTIAL: out.println("PARTIAL: only " + a.total + " in stock across all locations; cannot fill " + qty + "."); break;
            default: out.println("OUT OF STOCK at all locations.");
        }
    }

    // ------------------------------------------------------------------ UC-007 sale

    private void newSale() {
        Roles.require(user, Perm.SALE);
        String loc = read("Sale location [" + defaultCounter() + "]: ");
        if (loc.isEmpty()) loc = defaultCounter();
        String email = read("Customer email (blank = walk-in): ");
        Integer cid = null;
        if (!email.isEmpty()) {
            Customer c = db.find(Customer.class, x -> x.CU_Email != null && x.CU_Email.equalsIgnoreCase(email));
            if (c == null) {
                out.println("No customer with that email.");
                if (!yes("Continue as walk-in? (y/n): ")) return;
            } else { cid = c.CU_Id; out.println("Customer: " + c.fullName()); }
        }
        SaleOrder o = sales.startSale(user, loc, cid);
        final int soId = o.SO_ID;
        out.println("Sale #" + soId + " started at " + loc + (cid == null ? " (walk-in)." : "."));
        while (true) {
            o = sales.order(soId);      // always re-read: a rolled-back transaction replaces the row objects
            showCart(o);
            out.println("1) Add item  2) Change quantity  3) Remove item  4) Complete sale  5) Cancel sale");
            String c = read("Sale choice: ");
            try {
                switch (c) {
                    case "1": {
                        String pn = read("Part number: ");
                        Product p = inv.findByPartNumber(pn);
                        if (p == null) throw new BusinessException("Product not found.");
                        sales.addLine(user, o.SO_ID, p.PR_ID, readInt("Quantity: "));
                        break;
                    }
                    case "2": {
                        Product p = inv.findByPartNumber(read("Part number: "));
                        if (p == null) throw new BusinessException("Product not found.");
                        sales.setLineQuantity(user, o.SO_ID, p.PR_ID, readInt("New quantity: "));
                        break;
                    }
                    case "3": {
                        Product p = inv.findByPartNumber(read("Part number: "));
                        if (p == null) throw new BusinessException("Product not found.");
                        sales.removeLine(user, o.SO_ID, p.PR_ID);
                        break;
                    }
                    case "4": {
                        out.println(String.format("Total due: $%.2f", o.SO_Total));
                        sales.finalizeSale(user, o.SO_ID, readMoney("Payment collected: $"));
                        out.println(String.format("Sale #%d COMPLETE. Total $%.2f paid.", o.SO_ID, o.SO_Total));
                        for (SaleLineItem l : sales.lines(o.SO_ID)) {
                            if (inv.checkLowStock(l.PR_ID, o.SO_Location))
                                out.println("LOW STOCK ALERT: " + inv.product(l.PR_ID).PR_Name + " at " + o.SO_Location + " is down to "
                                        + inv.quantityAt(l.PR_ID, o.SO_Location) + ".");
                        }
                        return;
                    }
                    case "5": sales.cancelSale(user, o.SO_ID); out.println("Sale #" + o.SO_ID + " cancelled."); return;
                    default: out.println("Invalid choice.");
                }
            } catch (BusinessException e) { out.println("ERROR: " + e.getMessage()); }
        }
    }

    private void showCart(SaleOrder o) {
        out.println("--- Sale #" + o.SO_ID + " (" + o.SO_Location + ") ---");
        for (SaleLineItem l : sales.lines(o.SO_ID))
            out.println(String.format("  %-10s %-20s %3d x %8.2f", inv.product(l.PR_ID).PR_PartNumber, inv.product(l.PR_ID).PR_Name,
                    l.SLI_Quantity, l.SLI_UnitPrice));
        out.println(String.format("  Subtotal %.2f   Tax %.2f   Total %.2f", o.SO_Subtotal, o.SO_Tax, o.SO_Total));
    }

    // ------------------------------------------------------------------ UC-004 add product

    private void addProduct() {
        Roles.require(user, Perm.ADD_PRODUCT);
        String pn = read("Part number: ");
        String name = read("Name: ");
        String desc = read("Description: ");
        out.println("Suppliers: " + supplierList());
        int sup = readInt("Supplier number: ");
        out.println("Categories: " + categoryList());
        int cat = readInt("Category number: ");
        double cost = readMoney("Unit cost: $");
        double price = readMoney("Unit price: $");
        int reorder = readInt("Reorder level: ");
        String loc = read("Starting location (Warehouse/Retail/Parts): ");
        int qty = readInt("Starting quantity: ");
        String bin = read("Bin: ");
        Product p = inv.addProduct(user, pn, name, desc, sup, cat, cost, price, reorder, loc, qty, bin);
        out.println("Product added: " + p.PR_PartNumber + " - " + p.PR_Name + " (" + qty + " at " + loc + ").");
        if (inv.checkLowStock(p.PR_ID, loc)) out.println("Note: starting quantity is at or below the reorder level.");
    }

    private String supplierList() {
        StringBuilder sb = new StringBuilder();
        for (Supplier s : db.all(Supplier.class)) sb.append(s.SUP_ID).append('=').append(s.SUP_Name).append("  ");
        return sb.toString().trim();
    }

    // ------------------------------------------------------------------ UC-005 move

    private void moveInventory() {
        Roles.require(user, Perm.MOVE);
        Product p = needProduct(read("Part number: "));
        out.println("Current stock: " + stockSummary(p));
        String from = read("Move from: ");
        String to = read("Move to: ");
        int qty = readInt("Quantity: ");
        String reason = read("Reason: ");
        InventoryTransaction t = inv.moveInventory(user, p.PR_ID, from, to, qty, reason);
        out.println("Moved " + qty + " x " + p.PR_Name + " from " + from + " to " + to + ". "
                + from + ": " + t.IT_QtyBefore + " -> " + t.IT_QtyAfter + ", " + to + ": now " + t.IT_DestQtyAfter + ".");
        if (inv.checkLowStock(p.PR_ID, from)) out.println("LOW STOCK ALERT: " + p.PR_Name + " at " + from + " is down to " + t.IT_QtyAfter + ".");
    }

    // ------------------------------------------------------------------ UC-006 adjust

    private void adjustInventory() {
        Roles.require(user, Perm.ADJUST);
        Product p = needProduct(read("Part number: "));
        out.println("Current stock: " + stockSummary(p));
        out.println("Last transactions:");
        int shown = 0;
        for (InventoryTransaction t : inv.lastTransactions(200)) {
            if (t.PR_ID != p.PR_ID) continue;
            out.println("  " + t.IT_Timestamp + " " + t.IT_Type + " " + t.IT_Quantity + " (" + t.IT_QtyBefore + "->" + t.IT_QtyAfter + ") " + t.IT_Reason);
            if (++shown == 10) break;
        }
        String loc = read("Location: ");
        out.println("1) Part taken  2) Damaged  3) Count correction");
        String t = read("Adjustment type: ");
        InventoryManager.AdjustType type;
        if (t.equals("1")) type = InventoryManager.AdjustType.PART_TAKEN;
        else if (t.equals("2")) type = InventoryManager.AdjustType.DAMAGED;
        else if (t.equals("3")) type = InventoryManager.AdjustType.COUNT_CORRECTION;
        else throw new BusinessException("Invalid adjustment type.");
        int qty = readInt(type == InventoryManager.AdjustType.COUNT_CORRECTION ? "Counted quantity: " : "Quantity: ");
        String reason = read("Reason: ");
        InventoryTransaction done;
        try {
            done = inv.adjust(user, p.PR_ID, loc, type, qty, reason, false);
        } catch (ApprovalRequired e) {
            out.println(e.getMessage());
            Employee mgr = auth.signIn(read("Manager email: "), read("Manager password: "));
            if (!Roles.can(mgr, Perm.APPROVE)) throw new BusinessException("That account cannot approve adjustments.");
            done = inv.adjust(user, p.PR_ID, loc, type, qty, reason + " (approved by " + mgr.fullName() + ")", true);
        }
        out.println("Adjusted " + p.PR_Name + " at " + loc + ": " + done.IT_QtyBefore + " -> " + done.IT_QtyAfter + ".");
        if (inv.checkLowStock(p.PR_ID, loc)) out.println("LOW STOCK ALERT: " + p.PR_Name + " at " + loc + " is at " + done.IT_QtyAfter + ".");
    }

    // ------------------------------------------------------------------ receive & alerts

    private void receiveShipment() {
        Roles.require(user, Perm.RECEIVE);
        Product p = needProduct(read("Part number: "));
        String loc = read("Receiving location: ");
        int qty = readInt("Quantity received: ");
        String ref = read("Reference / note: ");
        InventoryTransaction t = inv.receiveShipment(user, p.PR_ID, loc, qty, ref);
        out.println("Received " + qty + " x " + p.PR_Name + " at " + loc + ": " + t.IT_QtyBefore + " -> " + t.IT_QtyAfter + ".");
    }

    private void lowStock() {
        Roles.require(user, Perm.RECEIVE);
        List<LowStockAlert> alerts = inv.activeAlerts();
        if (alerts.isEmpty()) { out.println("No active low-stock alerts."); return; }
        out.println("Active low-stock alerts:");
        for (LowStockAlert a : alerts) out.println("  - " + alertLine(a));
    }

    private String alertLine(LowStockAlert a) {
        Product p = inv.product(a.PR_ID);
        return p.PR_PartNumber + " " + p.PR_Name + " at " + a.LA_Location + ": " + a.LA_Quantity + " on hand (reorder level " + a.LA_ReorderLevel + ")";
    }

    // ------------------------------------------------------------------ small helpers

    private Product needProduct(String pn) {
        Product p = inv.findByPartNumber(pn);
        if (p == null) throw new BusinessException("Product not found.");
        return p;
    }

    private String stockSummary(Product p) {
        StringBuilder sb = new StringBuilder();
        for (Inventory i : inv.stockLines(p.PR_ID)) sb.append(i.INV_Location).append('=').append(i.INV_Quantity).append("  ");
        return sb.toString().trim();
    }
}

// ====================================================================
// Auth
// ====================================================================
/** Error that is shown to the user as a plain message (not a crash). */
class BusinessException extends RuntimeException {
    BusinessException(String message) { super(message); }
}

enum Perm { SEARCH, AVAILABILITY, SALE, ADD_PRODUCT, MOVE, ADJUST, RECEIVE, APPROVE, VIEW_INACTIVE }

class Roles {
    static final String GM = "General Manager", WAREHOUSE = "Warehouse Associate",
                        RETAIL = "Retail Associate", PARTS = "Parts Counter Staff";

    static Set<Perm> permissions(String role) {
        if (GM.equals(role)) return EnumSet.allOf(Perm.class);
        if (WAREHOUSE.equals(role)) return EnumSet.of(Perm.SEARCH, Perm.ADD_PRODUCT, Perm.MOVE, Perm.ADJUST, Perm.RECEIVE);
        if (RETAIL.equals(role) || PARTS.equals(role)) return EnumSet.of(Perm.SEARCH, Perm.AVAILABILITY, Perm.SALE);
        return EnumSet.noneOf(Perm.class);
    }

    static boolean can(Employee e, Perm p) { return e != null && permissions(e.EMP_Role).contains(p); }

    static void require(Employee e, Perm p) {
        if (!can(e, p)) throw new BusinessException("You are not authorized to use that function.");
    }
}

class AuthService {
    private static final int ITERATIONS = 20000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Db db;
    private final Map<String, Integer> resetTokens = new HashMap<>();
    static final int MAX_FAILURES = 5;
    static final long LOCK_MS = 15 * 60 * 1000L;
    private final Map<String, Integer> failures = new HashMap<>();
    private final Map<String, Long> lockedUntil = new HashMap<>();
    java.util.function.LongSupplier clock = System::currentTimeMillis;   // tests can move time forward
    java.util.function.Supplier<String> tokenGenerator = () -> String.format("%06d", RANDOM.nextInt(1_000_000));

    AuthService(Db db) { this.db = db; }

    /** UC-001: returns the signed-in employee or throws a business error. */
    Employee signIn(String email, String password) {
        String key = email == null ? "" : email.trim().toLowerCase();
        Long until = lockedUntil.get(key);
        if (until != null) {
            if (clock.getAsLong() < until) throw new BusinessException("Too many failed attempts. This account is locked for 15 minutes.");
            lockedUntil.remove(key); failures.remove(key);
        }
        Employee e = email == null ? null : db.find(Employee.class, x -> x.EMP_Email.equalsIgnoreCase(email.trim()));
        if (e == null || !e.EMP_Active || password == null || !verify(password, e.EMP_Password)) {
            if (failures.merge(key, 1, Integer::sum) >= MAX_FAILURES) lockedUntil.put(key, clock.getAsLong() + LOCK_MS);
            throw new BusinessException("Invalid email or password.");
        }
        failures.remove(key);
        return e;
    }

    /** Creates a one-time reset token for an active account. Unknown emails are rejected. */
    String requestReset(String email) {
        Employee e = email == null ? null : db.find(Employee.class, x -> x.EMP_Email.equalsIgnoreCase(email.trim()) && x.EMP_Active);
        if (e == null) throw new BusinessException("No active account was found for that email.");
        String token = tokenGenerator.get();
        resetTokens.put(token, e.EMP_Id);
        return token;
    }

    void resetPassword(String token, String newPassword) {
        Integer id = token == null ? null : resetTokens.get(token);
        if (id == null) throw new BusinessException("That reset code is not valid.");
        String problem = passwordProblem(newPassword);
        if (problem != null) throw new BusinessException(problem);
        db.txVoid(() -> db.find(Employee.class, x -> x.EMP_Id == id).EMP_Password = hash(newPassword));
        resetTokens.remove(token);
    }

    static String passwordProblem(String p) {
        if (p == null || p.length() < 8) return "Password must be at least 8 characters.";
        boolean digit = false, special = false;
        for (char ch : p.toCharArray()) {
            if (Character.isDigit(ch)) digit = true;
            else if (!Character.isLetter(ch)) special = true;
        }
        if (!digit) return "Password must contain at least one digit.";
        if (!special) return "Password must contain at least one special character.";
        return null;
    }

    static String hash(String password) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return Base64.getEncoder().encodeToString(salt) + ":" + Base64.getEncoder().encodeToString(pbkdf2(password, salt));
    }

    static boolean verify(String password, String stored) {
        if (stored == null || !stored.contains(":")) return false;
        String[] parts = stored.split(":");
        byte[] salt = Base64.getDecoder().decode(parts[0]);
        byte[] expected = Base64.getDecoder().decode(parts[1]);
        return java.security.MessageDigest.isEqual(expected, pbkdf2(password, salt));
    }

    private static byte[] pbkdf2(String password, byte[] salt) {
        try {
            KeySpec spec = new PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
}

// ====================================================================
// InventoryManager
// ====================================================================
/** Adjustments above the limit need a manager (UC-006). App catches this and asks for a manager sign-in. */
class ApprovalRequired extends BusinessException {
    ApprovalRequired(String message) { super(message); }
}

/** UC-002 add product, UC-003 move, UC-004 search, UC-005 review/adjust, UC-006 availability, plus receiving and low-stock alerts. */
class InventoryManager {
    static final String[] LOCATIONS = {"Warehouse", "Retail", "Parts"};
    static final List<String> SELLING_LOCATIONS = Arrays.asList("Retail", "Parts");
    static final int APPROVAL_PERCENT = 20;
    static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    enum AdjustType { PART_TAKEN, DAMAGED, COUNT_CORRECTION }
    enum Verdict { AT_COUNTER, OTHER_LOCATIONS, PARTIAL, NONE }

    static class Availability {
        Product product; Verdict verdict; int atCounter, total; String counter; List<Inventory> lines;
    }

    private final Db db;
    /** Test hook: called right after stock changes, so a test can simulate a crash mid-transaction (NFR-R01). */
    Runnable faultInjector;

    InventoryManager(Db db) { this.db = db; }

    static String now() { return LocalDateTime.now().format(STAMP); }

    static boolean validLocation(String loc) { return Arrays.asList(LOCATIONS).contains(loc); }

    // ------------------------------------------------------------------ UC-002 search

    List<Product> search(Employee emp, String query, Integer categoryId, boolean lowOnly) {
        Roles.require(emp, Perm.SEARCH);
        String q = query == null ? "" : query.trim().toLowerCase();
        boolean showInactive = Roles.can(emp, Perm.VIEW_INACTIVE);
        List<Product> out = new ArrayList<>();
        for (Product p : db.all(Product.class)) {
            if (!p.PR_Active && !showInactive) continue;
            if (categoryId != null && p.PC_ID != categoryId) continue;
            if (!q.isEmpty()) {
                ProductCategory pc = db.find(ProductCategory.class, c -> c.PC_ID == p.PC_ID);
                boolean hit = p.PR_PartNumber.toLowerCase().contains(q) || p.PR_Name.toLowerCase().contains(q)
                        || (pc != null && pc.PC_Name.toLowerCase().contains(q));
                if (!hit) continue;
            }
            if (lowOnly && !isLowAnywhere(p.PR_ID)) continue;
            out.add(p);
        }
        out.sort(Comparator.comparing(p -> p.PR_PartNumber));
        return out;
    }

    Product findByPartNumber(String partNumber) {
        if (partNumber == null) return null;
        return db.find(Product.class, p -> p.PR_PartNumber.equalsIgnoreCase(partNumber.trim()));
    }

    Product product(int id) { return db.find(Product.class, p -> p.PR_ID == id); }

    int quantityAt(int pid, String loc) {
        Inventory i = db.find(Inventory.class, x -> x.PR_ID == pid && x.INV_Location.equals(loc));
        return i == null ? 0 : i.INV_Quantity;
    }

    int totalQuantity(int pid) {
        int t = 0;
        for (Inventory i : db.where(Inventory.class, x -> x.PR_ID == pid)) t += i.INV_Quantity;
        return t;
    }

    List<Inventory> stockLines(int pid) {
        List<Inventory> l = db.where(Inventory.class, x -> x.PR_ID == pid);
        l.sort(Comparator.comparing(x -> x.INV_Location));
        return l;
    }

    // ------------------------------------------------------------------ low stock

    /** Low stock = a stock row exists at the location and quantity is at or below the reorder level. */
    boolean checkLowStock(int pid, String loc) {
        Inventory i = db.find(Inventory.class, x -> x.PR_ID == pid && x.INV_Location.equals(loc));
        Product p = product(pid);
        return i != null && p != null && i.INV_Quantity <= p.PR_ReorderLevel;
    }

    boolean isLowAnywhere(int pid) {
        for (Inventory i : db.where(Inventory.class, x -> x.PR_ID == pid)) if (checkLowStock(pid, i.INV_Location)) return true;
        return false;
    }

    /** Creates/updates an active alert when low, deactivates it once stock recovers. */
    void afterQuantityChange(int pid, String loc) {
        LowStockAlert active = db.find(LowStockAlert.class, a -> a.PR_ID == pid && a.LA_Location.equals(loc) && a.LA_Active);
        Product p = product(pid);
        if (checkLowStock(pid, loc)) {
            int q = quantityAt(pid, loc);
            if (active == null) {
                LowStockAlert a = new LowStockAlert();
                a.LA_ID = db.nextId(LowStockAlert.class, "LA_ID");
                a.PR_ID = pid; a.LA_Location = loc; a.LA_Quantity = q; a.LA_ReorderLevel = p.PR_ReorderLevel;
                a.LA_CreatedAt = now(); a.LA_Active = true;
                db.insert(a);
            } else { active.LA_Quantity = q; active.LA_ReorderLevel = p.PR_ReorderLevel; }
        } else if (active != null) active.LA_Active = false;
    }

    void refreshAllAlerts() {
        db.txVoid(() -> { for (Inventory i : new ArrayList<>(db.all(Inventory.class))) afterQuantityChange(i.PR_ID, i.INV_Location); });
    }

    List<LowStockAlert> activeAlerts() {
        List<LowStockAlert> l = db.where(LowStockAlert.class, a -> a.LA_Active);
        l.sort(Comparator.comparingInt(a -> a.LA_ID));
        return l;
    }

    // ------------------------------------------------------------------ UC-003 availability

    Availability checkAvailability(Employee emp, int pid, int qty, String counterLocation) {
        Roles.require(emp, Perm.AVAILABILITY);
        Product p = product(pid);
        if (p == null || (!p.PR_Active && !Roles.can(emp, Perm.VIEW_INACTIVE))) throw new BusinessException("Item not found.");
        if (qty <= 0) throw new BusinessException("Quantity must be at least 1.");
        Availability a = new Availability();
        a.product = p; a.counter = counterLocation; a.lines = stockLines(pid);
        a.atCounter = quantityAt(pid, counterLocation); a.total = totalQuantity(pid);
        if (a.total >= qty) a.verdict = a.atCounter >= qty ? Verdict.AT_COUNTER : Verdict.OTHER_LOCATIONS;
        else a.verdict = a.total > 0 ? Verdict.PARTIAL : Verdict.NONE;
        return a;
    }

    // ------------------------------------------------------------------ UC-004 add product

    Product addProduct(Employee emp, String partNumber, String name, String description, int supplierId, int categoryId,
                       double cost, double price, int reorderLevel, String location, int quantity, String bin) {
        Roles.require(emp, Perm.ADD_PRODUCT);
        if (partNumber == null || partNumber.trim().isEmpty()) throw new BusinessException("Part number is required.");
        if (name == null || name.trim().isEmpty()) throw new BusinessException("Product name is required.");
        if (findByPartNumber(partNumber) != null) throw new BusinessException("Part number " + partNumber.trim() + " already exists.");
        if (db.find(Supplier.class, s -> s.SUP_ID == supplierId) == null) throw new BusinessException("Supplier not found.");
        if (db.find(ProductCategory.class, c -> c.PC_ID == categoryId) == null) throw new BusinessException("Category not found.");
        if (cost < 0 || price < 0) throw new BusinessException("Cost and price cannot be negative.");
        if (price <= cost) throw new BusinessException("Unit price must be greater than unit cost.");
        if (reorderLevel < 0) throw new BusinessException("Reorder level cannot be negative.");
        if (quantity < 0) throw new BusinessException("Quantity cannot be negative.");
        if (!validLocation(location)) throw new BusinessException("Unknown location: " + location);
        return db.tx(() -> {
            Product p = new Product();
            p.PR_ID = db.nextId(Product.class, "PR_ID");
            p.SUP_ID = supplierId; p.PC_ID = categoryId; p.PR_PartNumber = partNumber.trim(); p.PR_Name = name.trim();
            p.PR_Description = description == null ? "" : description.trim();
            p.PR_UnitCost = cost; p.PR_UnitPrice = price; p.PR_ReorderLevel = reorderLevel; p.PR_Active = true;
            db.insert(p);
            Inventory i = new Inventory();
            i.PR_ID = p.PR_ID; i.INV_Location = location; i.INV_Quantity = quantity; i.INV_Bin = bin == null ? "" : bin.trim();
            db.insert(i);
            record("RECEIVE", p.PR_ID, null, location, quantity, 0, quantity, null, "Initial stock for new product", emp, null);
            afterQuantityChange(p.PR_ID, location);
            return p;
        });
    }

    // ------------------------------------------------------------------ UC-005 move

    InventoryTransaction moveInventory(Employee emp, int pid, String from, String to, int qty, String reason) {
        Roles.require(emp, Perm.MOVE);
        if (product(pid) == null) throw new BusinessException("Product not found.");
        if (!validLocation(from) || !validLocation(to)) throw new BusinessException("Unknown location.");
        if (from.equals(to)) throw new BusinessException("Source and destination must be different.");
        if (qty <= 0) throw new BusinessException("Quantity must be at least 1.");
        int have = quantityAt(pid, from);
        if (have < qty) throw new BusinessException("Only " + have + " available at " + from + ".");
        return db.tx(() -> {
            int destBefore = quantityAt(pid, to);
            change(pid, from, -qty);
            change(pid, to, qty);
            InventoryTransaction t = record("TRANSFER", pid, from, to, qty, have, have - qty, destBefore + qty, reason, emp, null);
            afterQuantityChange(pid, from);
            afterQuantityChange(pid, to);
            return t;
        });
    }

    // ------------------------------------------------------------------ UC-006 adjust

    /** UC-005: a change bigger than 20% of the stock on hand needs a manager; if stock is 0, any change does. */
    boolean requiresApproval(Employee emp, int have, int delta) {
        if (Roles.can(emp, Perm.APPROVE) || delta == 0) return false;
        return have == 0 || Math.abs(delta) * 100 > APPROVAL_PERCENT * have;
    }

    /** PART_TAKEN / DAMAGED remove `quantity`; COUNT_CORRECTION sets the stock to the counted `quantity`. */
    InventoryTransaction adjust(Employee emp, int pid, String loc, AdjustType type, int quantity, String reason, boolean approved) {
        Roles.require(emp, Perm.ADJUST);
        if (product(pid) == null) throw new BusinessException("Product not found.");
        if (!validLocation(loc)) throw new BusinessException("Unknown location.");
        if (reason == null || reason.trim().isEmpty()) throw new BusinessException("A reason is required.");
        int have = quantityAt(pid, loc);
        if (db.find(Inventory.class, x -> x.PR_ID == pid && x.INV_Location.equals(loc)) == null)
            throw new BusinessException("That product has no stock record at " + loc + ".");
        int delta;
        if (type == AdjustType.COUNT_CORRECTION) {
            if (quantity < 0) throw new BusinessException("Counted quantity cannot be negative.");
            delta = quantity - have;
        } else {
            if (quantity <= 0) throw new BusinessException("Quantity must be at least 1.");
            if (quantity > have) throw new BusinessException("Only " + have + " on hand at " + loc + ".");
            delta = -quantity;
        }
        if (delta == 0) throw new BusinessException("The count already matches; nothing to adjust.");
        if (!approved && requiresApproval(emp, have, delta))
            throw new ApprovalRequired("Adjustments of more than " + APPROVAL_PERCENT + "% of the stock on hand need manager approval.");
        final int d = delta;
        return db.tx(() -> {
            change(pid, loc, d);
            InventoryTransaction t = record("ADJUST", pid, loc, null, Math.abs(d), have, have + d, null,
                    type + ": " + reason.trim(), emp, null);
            afterQuantityChange(pid, loc);
            return t;
        });
    }

    // ------------------------------------------------------------------ receive shipment

    InventoryTransaction receiveShipment(Employee emp, int pid, String loc, int qty, String reason) {
        Roles.require(emp, Perm.RECEIVE);
        if (product(pid) == null) throw new BusinessException("Product not found.");
        if (!validLocation(loc)) throw new BusinessException("Unknown location.");
        if (qty <= 0) throw new BusinessException("Quantity must be at least 1.");
        int before = quantityAt(pid, loc);
        return db.tx(() -> {
            change(pid, loc, qty);
            InventoryTransaction t = record("RECEIVE", pid, null, loc, qty, before, before + qty, null,
                    reason == null || reason.trim().isEmpty() ? "Shipment received" : reason.trim(), emp, null);
            afterQuantityChange(pid, loc);
            return t;
        });
    }

    // ------------------------------------------------------------------ used by SalesManager

    void deductForSale(Employee emp, int soId, int pid, String loc, int qty) {
        int have = quantityAt(pid, loc);
        if (have < qty) throw new BusinessException("Not enough stock at " + loc + " (have " + have + ").");
        change(pid, loc, -qty);
        record("SALE", pid, loc, null, qty, have, have - qty, null, "Sale #" + soId, emp, soId);
        afterQuantityChange(pid, loc);
    }

    List<InventoryTransaction> lastTransactions(int n) {
        List<InventoryTransaction> l = new ArrayList<>(db.all(InventoryTransaction.class));
        l.sort((a, b) -> Integer.compare(b.IT_ID, a.IT_ID));
        return l.stream().limit(n).collect(Collectors.toList());
    }

    // ------------------------------------------------------------------ helpers

    /** Changes a stock row (creating it when missing); then runs the test fault hook. */
    private void change(int pid, String loc, int delta) {
        Inventory i = db.find(Inventory.class, x -> x.PR_ID == pid && x.INV_Location.equals(loc));
        if (i == null) {
            i = new Inventory();
            i.PR_ID = pid; i.INV_Location = loc; i.INV_Quantity = 0; i.INV_Bin = "";
            db.insert(i);
        }
        if (i.INV_Quantity + delta < 0) throw new BusinessException("Stock cannot go below zero.");
        i.INV_Quantity += delta;
        if (faultInjector != null) faultInjector.run();
    }

    private InventoryTransaction record(String type, int pid, String from, String to, int qty, int before, int after,
                                        Integer destAfter, String reason, Employee emp, Integer soId) {
        InventoryTransaction t = new InventoryTransaction();
        t.IT_ID = db.nextId(InventoryTransaction.class, "IT_ID");
        t.PR_ID = pid; t.IT_Type = type; t.IT_FromLocation = from; t.IT_ToLocation = to; t.IT_Quantity = qty;
        t.IT_QtyBefore = before; t.IT_QtyAfter = after; t.IT_DestQtyAfter = destAfter; t.IT_Reason = reason;
        t.EMP_Id = emp.EMP_Id; t.IT_Timestamp = now(); t.SO_ID = soId;
        return db.insert(t);
    }
}

// ====================================================================
// SalesManager
// ====================================================================
/** UC-007 : build a sale at a selling location, then finalize it (payment, stock deduction, record) atomically. */
class SalesManager {
    static final double TAX_RATE = 0.06625;   // NJ sales tax (assumption)
    private final Db db;
    private final InventoryManager inv;

    SalesManager(Db db, InventoryManager inv) { this.db = db; this.inv = inv; }

    static double round2(double v) { return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue(); }

    /** customerId null = walk-in customer. */
    SaleOrder startSale(Employee emp, String location, Integer customerId) {
        Roles.require(emp, Perm.SALE);
        if (!InventoryManager.SELLING_LOCATIONS.contains(location)) throw new BusinessException("Sales can only be made at Retail or Parts.");
        if (customerId != null && db.find(Customer.class, c -> c.CU_Id == customerId) == null) throw new BusinessException("Customer not found.");
        return db.tx(() -> {
            SaleOrder o = new SaleOrder();
            o.SO_ID = db.nextId(SaleOrder.class, "SO_ID");
            o.CU_Id = customerId; o.EMP_Id = emp.EMP_Id; o.SO_Date = InventoryManager.now(); o.SO_Location = location;
            o.SO_Status = "OPEN";
            return db.insert(o);
        });
    }

    SaleOrder order(int soId) { return db.find(SaleOrder.class, o -> o.SO_ID == soId); }

    List<SaleLineItem> lines(int soId) { return db.where(SaleLineItem.class, l -> l.SO_ID == soId); }

    List<SaleOrder> openOrders() { return db.where(SaleOrder.class, o -> "OPEN".equals(o.SO_Status)); }

    private SaleOrder openOrder(int soId) {
        SaleOrder o = order(soId);
        if (o == null) throw new BusinessException("Sale not found.");
        if (!"OPEN".equals(o.SO_Status)) throw new BusinessException("That sale is already " + o.SO_Status.toLowerCase() + ".");
        return o;
    }

    void addLine(Employee emp, int soId, int pid, int qty) {
        Roles.require(emp, Perm.SALE);
        SaleOrder o = openOrder(soId);
        Product p = inv.product(pid);
        if (p == null || !p.PR_Active) throw new BusinessException("Product not found.");
        if (qty <= 0) throw new BusinessException("Quantity must be at least 1.");
        SaleLineItem existing = db.find(SaleLineItem.class, l -> l.SO_ID == soId && l.PR_ID == pid);
        int wanted = qty + (existing == null ? 0 : existing.SLI_Quantity);
        int have = inv.quantityAt(pid, o.SO_Location);
        if (wanted > have) throw new BusinessException("Only " + have + " of " + p.PR_Name + " at " + o.SO_Location + ".");
        db.txVoid(() -> {
            if (existing != null) existing.SLI_Quantity = wanted;
            else {
                SaleLineItem l = new SaleLineItem();
                l.SO_ID = soId; l.PR_ID = pid; l.SLI_Quantity = qty; l.SLI_UnitPrice = p.PR_UnitPrice;
                db.insert(l);
            }
            recalc(o);
        });
    }

    void setLineQuantity(Employee emp, int soId, int pid, int qty) {
        Roles.require(emp, Perm.SALE);
        SaleOrder o = openOrder(soId);
        SaleLineItem l = db.find(SaleLineItem.class, x -> x.SO_ID == soId && x.PR_ID == pid);
        if (l == null) throw new BusinessException("That item is not on the sale.");
        if (qty <= 0) { removeLine(emp, soId, pid); return; }
        int have = inv.quantityAt(pid, o.SO_Location);
        if (qty > have) throw new BusinessException("Only " + have + " available at " + o.SO_Location + ".");
        db.txVoid(() -> { l.SLI_Quantity = qty; recalc(o); });
    }

    void removeLine(Employee emp, int soId, int pid) {
        Roles.require(emp, Perm.SALE);
        SaleOrder o = openOrder(soId);
        SaleLineItem l = db.find(SaleLineItem.class, x -> x.SO_ID == soId && x.PR_ID == pid);
        if (l == null) throw new BusinessException("That item is not on the sale.");
        db.txVoid(() -> { db.delete(l); recalc(o); });
    }

    private void recalc(SaleOrder o) {
        double sub = 0;
        for (SaleLineItem l : lines(o.SO_ID)) sub += l.SLI_UnitPrice * l.SLI_Quantity;
        o.SO_Subtotal = round2(sub);
        o.SO_Tax = round2(o.SO_Subtotal * TAX_RATE);
        o.SO_Total = round2(o.SO_Subtotal + o.SO_Tax);
    }

    /** Payment must equal the total. Stock deduction, SALE transactions and COMPLETE status are one transaction. */
    SaleOrder finalizeSale(Employee emp, int soId, double payment) {
        Roles.require(emp, Perm.SALE);
        SaleOrder existing = order(soId);
        if (existing != null && "COMPLETE".equals(existing.SO_Status)) return existing;   // retry: no duplicate sale
        SaleOrder o = openOrder(soId);
        List<SaleLineItem> items = lines(soId);
        if (items.isEmpty()) throw new BusinessException("Add at least one item before completing the sale.");
        if (Math.abs(round2(payment) - o.SO_Total) > 0.001)
            throw new BusinessException(String.format("Payment must equal the total of $%.2f.", o.SO_Total));
        return db.tx(() -> {
            for (SaleLineItem l : items) inv.deductForSale(emp, soId, l.PR_ID, o.SO_Location, l.SLI_Quantity);
            o.SO_PaymentCollected = round2(payment);
            o.SO_Status = "COMPLETE";
            return o;
        });
    }

    void cancelSale(Employee emp, int soId) {
        Roles.require(emp, Perm.SALE);
        SaleOrder o = openOrder(soId);
        db.txVoid(() -> o.SO_Status = "CANCELLED");
    }
}

// ====================================================================
// Db
// ====================================================================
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

// ====================================================================
// Models
// ====================================================================
// Entity classes. Every public field has exactly the same name as its database column,
// so the same classes serve the in-memory database and the SQLite persistence layer.

class Department {
    public int DPT_ID;
    public String DPT_DESC, DPT_Name, DPT_Location;
}

class Employee {
    public int EMP_Id, DPT_ID;
    public String EMP_Email, EMP_Password, EMP_Role, EMP_FirstName, EMP_LastName;
    public String EMP_DateOfBirth, EMP_PhoneNum, EMP_DateStarted;
    public double EMP_Salary;
    public boolean EMP_Active;
    String fullName() { return EMP_FirstName + " " + EMP_LastName; }
}

class Customer {
    public int CU_Id;
    public String CU_Email, CU_Password, CU_FirstName, CU_LastName;
    public String CU_DateOfBirth, CU_PhoneNum, CU_CreationDate;
    String fullName() { return CU_FirstName + " " + CU_LastName; }
}

class Supplier {
    public int SUP_ID;
    public String SUP_Name, SUP_Location;
}

class ProductCategory {
    public int PC_ID;
    public String PC_Name, PC_Description;
}

class Product {
    public int PR_ID, SUP_ID, PC_ID;
    public String PR_PartNumber, PR_Name, PR_Description;
    public double PR_UnitCost, PR_UnitPrice;
    public int PR_ReorderLevel;
    public boolean PR_Active;
}

class Inventory {
    public int PR_ID;
    public String INV_Location;
    public int INV_Quantity;
    public String INV_Bin;
}

class Invoice {
    public int IV_ID, SUP_ID, EMP_Id;
    public String IV_Date;
    public double IV_Total;
}

class SaleOrder {
    public int SO_ID;
    public Integer CU_Id;               // null = walk-in sale
    public int EMP_Id;
    public String SO_Date, SO_Location, SO_Status;
    public double SO_Subtotal, SO_Tax, SO_Total, SO_PaymentCollected;
}

class SaleLineItem {
    public int SO_ID, PR_ID, SLI_Quantity;
    public double SLI_UnitPrice;
}

class ServiceRequest {
    public int SR_ID, CU_Id, EMP_Id;
    public String SR_Date, SR_Type, SR_Notes;
}

class InventoryTransaction {
    public int IT_ID, PR_ID;
    public String IT_Type, IT_FromLocation, IT_ToLocation;
    public int IT_Quantity, IT_QtyBefore, IT_QtyAfter;
    public Integer IT_DestQtyAfter;     // only used by TRANSFER
    public String IT_Reason;
    public int EMP_Id;
    public String IT_Timestamp;
    public Integer SO_ID;               // only used by SALE
}

class LowStockAlert {
    public int LA_ID, PR_ID;
    public String LA_Location;
    public int LA_Quantity, LA_ReorderLevel;
    public String LA_CreatedAt;
    public boolean LA_Active;
}

// ====================================================================
// Schema
// ====================================================================
/** SQLite DDL. Order matches Db.TABLES (parent tables first). Column names match the entity fields. */
class Schema {
    static final String[] DDL = {
        "CREATE TABLE DEPARTMENT (DPT_ID INTEGER PRIMARY KEY AUTOINCREMENT, DPT_DESC TEXT, DPT_Name TEXT NOT NULL, DPT_Location TEXT)",
        "CREATE TABLE EMPLOYEE (EMP_Id INTEGER PRIMARY KEY AUTOINCREMENT, DPT_ID INTEGER NOT NULL REFERENCES DEPARTMENT(DPT_ID), "
            + "EMP_Email TEXT NOT NULL UNIQUE, EMP_Password TEXT NOT NULL, EMP_Role TEXT NOT NULL, EMP_FirstName TEXT NOT NULL, EMP_LastName TEXT NOT NULL, "
            + "EMP_DateOfBirth TEXT, EMP_PhoneNum TEXT, EMP_DateStarted TEXT, EMP_Salary REAL, EMP_Active INTEGER NOT NULL DEFAULT 1)",
        "CREATE TABLE CUSTOMER (CU_Id INTEGER PRIMARY KEY AUTOINCREMENT, CU_Email TEXT UNIQUE, CU_Password TEXT, CU_FirstName TEXT NOT NULL, CU_LastName TEXT NOT NULL, "
            + "CU_DateOfBirth TEXT, CU_PhoneNum TEXT, CU_CreationDate TEXT)",
        "CREATE TABLE SUPPLIER (SUP_ID INTEGER PRIMARY KEY AUTOINCREMENT, SUP_Name TEXT NOT NULL, SUP_Location TEXT)",
        "CREATE TABLE PRODUCT_CATEGORY (PC_ID INTEGER PRIMARY KEY AUTOINCREMENT, PC_Name TEXT NOT NULL, PC_Description TEXT)",
        "CREATE TABLE PRODUCT (PR_ID INTEGER PRIMARY KEY AUTOINCREMENT, SUP_ID INTEGER NOT NULL REFERENCES SUPPLIER(SUP_ID), PC_ID INTEGER NOT NULL REFERENCES PRODUCT_CATEGORY(PC_ID), "
            + "PR_PartNumber TEXT NOT NULL UNIQUE, PR_Name TEXT NOT NULL, PR_Description TEXT, PR_UnitCost REAL NOT NULL CHECK (PR_UnitCost >= 0), "
            + "PR_UnitPrice REAL NOT NULL CHECK (PR_UnitPrice >= 0), PR_ReorderLevel INTEGER NOT NULL CHECK (PR_ReorderLevel >= 0), PR_Active INTEGER NOT NULL DEFAULT 1)",
        "CREATE TABLE INVENTORY (PR_ID INTEGER NOT NULL REFERENCES PRODUCT(PR_ID), INV_Location TEXT NOT NULL, INV_Quantity INTEGER NOT NULL CHECK (INV_Quantity >= 0), "
            + "INV_Bin TEXT, PRIMARY KEY (PR_ID, INV_Location))",
        "CREATE TABLE INVOICE (IV_ID INTEGER PRIMARY KEY AUTOINCREMENT, SUP_ID INTEGER NOT NULL REFERENCES SUPPLIER(SUP_ID), EMP_Id INTEGER NOT NULL REFERENCES EMPLOYEE(EMP_Id), "
            + "IV_Date TEXT, IV_Total REAL)",
        "CREATE TABLE SALE_ORDER (SO_ID INTEGER PRIMARY KEY AUTOINCREMENT, CU_Id INTEGER REFERENCES CUSTOMER(CU_Id), EMP_Id INTEGER NOT NULL REFERENCES EMPLOYEE(EMP_Id), "
            + "SO_Date TEXT, SO_Location TEXT, SO_Status TEXT NOT NULL, SO_Subtotal REAL, SO_Tax REAL, SO_Total REAL, SO_PaymentCollected REAL)",
        "CREATE TABLE SALE_LINE_ITEM (SO_ID INTEGER NOT NULL REFERENCES SALE_ORDER(SO_ID), PR_ID INTEGER NOT NULL REFERENCES PRODUCT(PR_ID), "
            + "SLI_Quantity INTEGER NOT NULL CHECK (SLI_Quantity > 0), SLI_UnitPrice REAL NOT NULL, PRIMARY KEY (SO_ID, PR_ID))",
        "CREATE TABLE SERVICE_REQUEST (SR_ID INTEGER PRIMARY KEY AUTOINCREMENT, CU_Id INTEGER NOT NULL REFERENCES CUSTOMER(CU_Id), EMP_Id INTEGER NOT NULL REFERENCES EMPLOYEE(EMP_Id), "
            + "SR_Date TEXT, SR_Type TEXT, SR_Notes TEXT)",
        "CREATE TABLE INVENTORY_TRANSACTION (IT_ID INTEGER PRIMARY KEY AUTOINCREMENT, PR_ID INTEGER NOT NULL REFERENCES PRODUCT(PR_ID), IT_Type TEXT NOT NULL, "
            + "IT_FromLocation TEXT, IT_ToLocation TEXT, IT_Quantity INTEGER NOT NULL, IT_QtyBefore INTEGER, IT_QtyAfter INTEGER, IT_DestQtyAfter INTEGER, IT_Reason TEXT, "
            + "EMP_Id INTEGER NOT NULL REFERENCES EMPLOYEE(EMP_Id), IT_Timestamp TEXT NOT NULL, SO_ID INTEGER REFERENCES SALE_ORDER(SO_ID))",
        "CREATE TABLE LOW_STOCK_ALERT (LA_ID INTEGER PRIMARY KEY AUTOINCREMENT, PR_ID INTEGER NOT NULL REFERENCES PRODUCT(PR_ID), LA_Location TEXT NOT NULL, "
            + "LA_Quantity INTEGER NOT NULL, LA_ReorderLevel INTEGER NOT NULL, LA_CreatedAt TEXT, LA_Active INTEGER NOT NULL DEFAULT 1)"
    };
}

// ====================================================================
// SqlitePersistence
// ====================================================================
/** Saves/loads the in-memory Db to a SQLite file through JDBC. Needs the sqlite-jdbc jar on the classpath. */
class SqlitePersistence {
    private final Connection conn;

    private SqlitePersistence(Connection c) { this.conn = c; }

    static boolean driverAvailable() {
        try { Class.forName("org.sqlite.JDBC"); return true; } catch (ClassNotFoundException e) { return false; }
    }

    /** Returns null when the SQLite driver is not on the classpath. */
    static SqlitePersistence open(String path) {
        if (!driverAvailable()) return null;
        try {
            Connection c = DriverManager.getConnection("jdbc:sqlite:" + path);
            try (Statement st = c.createStatement()) { st.execute("PRAGMA foreign_keys = ON"); }
            return new SqlitePersistence(c);
        } catch (SQLException e) { throw new IllegalStateException("Cannot open database: " + e.getMessage(), e); }
    }

    boolean hasTables() {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT name FROM sqlite_master WHERE type='table' AND name='EMPLOYEE'")) {
            return rs.next();
        } catch (SQLException e) { throw new IllegalStateException(e); }
    }

    void createSchema() {
        try (Statement st = conn.createStatement()) {
            for (String ddl : Schema.DDL) st.execute(ddl);
        } catch (SQLException e) { throw new IllegalStateException(e); }
    }

    void load(Db db) {
        try {
            for (Class<?> c : Db.TABLES) {
                List<Field> cols = Db.columns(c);
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT * FROM " + Db.tableName(c))) {
                    while (rs.next()) {
                        Object row = c.getDeclaredConstructor().newInstance();
                        for (Field f : cols) readField(rs, f, row);
                        db.insert(row);
                    }
                }
            }
        } catch (SQLException | ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    void save(Db db) {
        try {
            conn.setAutoCommit(false);
            try {
                try (Statement st = conn.createStatement()) {
                    for (int i = Db.TABLES.length - 1; i >= 0; i--) st.execute("DELETE FROM " + Db.tableName(Db.TABLES[i]));
                }
                for (Class<?> c : Db.TABLES) {
                    List<Field> cols = Db.columns(c);
                    StringBuilder names = new StringBuilder(), marks = new StringBuilder();
                    for (Field f : cols) {
                        if (names.length() > 0) { names.append(','); marks.append(','); }
                        names.append(f.getName()); marks.append('?');
                    }
                    String sql = "INSERT INTO " + Db.tableName(c) + " (" + names + ") VALUES (" + marks + ")";
                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                        for (Object row : db.all(c)) {
                            int i = 1;
                            for (Field f : cols) writeField(ps, i++, f, row);
                            ps.executeUpdate();
                        }
                    }
                }
                conn.commit();
            } catch (SQLException | RuntimeException | IllegalAccessException e) {
                conn.rollback();
                throw new IllegalStateException(e);
            } finally { conn.setAutoCommit(true); }
        } catch (SQLException e) { throw new IllegalStateException("Save failed: " + e.getMessage(), e); }
    }

    void close() { try { conn.close(); } catch (SQLException ignored) { } }

    private static void readField(ResultSet rs, Field f, Object row) throws SQLException, IllegalAccessException {
        String n = f.getName();
        Class<?> t = f.getType();
        if (t == int.class) f.setInt(row, rs.getInt(n));
        else if (t == double.class) f.setDouble(row, rs.getDouble(n));
        else if (t == boolean.class) f.setBoolean(row, rs.getInt(n) != 0);
        else if (t == Integer.class) { int v = rs.getInt(n); f.set(row, rs.wasNull() ? null : v); }
        else f.set(row, rs.getString(n));
    }

    private static void writeField(PreparedStatement ps, int i, Field f, Object row) throws SQLException, IllegalAccessException {
        Class<?> t = f.getType();
        Object v = f.get(row);
        if (v == null) ps.setNull(i, t == Integer.class ? Types.INTEGER : Types.VARCHAR);
        else if (t == int.class || t == Integer.class) ps.setInt(i, (Integer) v);
        else if (t == double.class) ps.setDouble(i, (Double) v);
        else if (t == boolean.class) ps.setInt(i, ((Boolean) v) ? 1 : 0);
        else ps.setString(i, (String) v);
    }
}

/** Prints the DDL plus INSERT statements for every row (to regenerate the Section 10 SQL). */
class SqlDump {
    static void print(Db db, java.io.PrintStream out) {
        out.println("PRAGMA foreign_keys = ON;");
        for (String ddl : Schema.DDL) out.println(ddl + ";");
        out.println();
        try {
            for (Class<?> c : Db.TABLES) {
                for (Object row : db.all(c)) {
                    StringBuilder names = new StringBuilder(), vals = new StringBuilder();
                    for (Field f : Db.columns(c)) {
                        if (names.length() > 0) { names.append(", "); vals.append(", "); }
                        names.append(f.getName());
                        Object v = f.get(row);
                        if (v == null) vals.append("NULL");
                        else if (v instanceof Boolean) vals.append(((Boolean) v) ? 1 : 0);
                        else if (v instanceof String) vals.append('\'').append(((String) v).replace("'", "''")).append('\'');
                        else vals.append(v);
                    }
                    out.println("INSERT INTO " + Db.tableName(c) + " (" + names + ") VALUES (" + vals + ");");
                }
            }
        } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
    }
}

// ====================================================================
// Seed
// ====================================================================
/** Starting data (from Section 7.4 sample data). Every demo account uses the password Pool#Pass1. */
class Seed {
    static final String DEMO_PASSWORD = "Pool#Pass1";
    private static String demoHash;     // hashing is slow on purpose, so do it once

    static String demoHash() {
        if (demoHash == null) demoHash = AuthService.hash(DEMO_PASSWORD);
        return demoHash;
    }

    static void load(Db db, InventoryManager inv) {
        db.txVoid(() -> {
            dept(db, 1, "Finance and accounting", "Finance", "Main Office");
            dept(db, 2, "Human resources", "Human Resources", "Main Office");
            dept(db, 3, "Inventory and stock control", "Inventory Management", "Warehouse");

            emp(db, 1, 3, "james.wilson@example.com", Roles.GM, "James", "Wilson", "1980-04-12", "856-555-0101", "2015-03-02", 85000);
            emp(db, 2, 3, "sarah.davis@example.com", Roles.RETAIL, "Sarah", "Davis", "1995-09-23", "856-555-0102", "2021-06-14", 38000);
            emp(db, 3, 3, "robert.miller@example.com", Roles.WAREHOUSE, "Robert", "Miller", "1990-01-30", "856-555-0103", "2019-11-04", 42000);

            cust(db, 1, "emily.carter@example.com", "Emily", "Carter");
            cust(db, 2, "michael.brown@example.com", "Michael", "Brown");
            cust(db, 3, "jessica.lee@example.com", "Jessica", "Lee");

            Supplier s1 = new Supplier(); s1.SUP_ID = 1; s1.SUP_Name = "AquaSupply Co."; s1.SUP_Location = "Camden, NJ"; db.insert(s1);
            Supplier s2 = new Supplier(); s2.SUP_ID = 2; s2.SUP_Name = "BlueWave Distributors"; s2.SUP_Location = "Philadelphia, PA"; db.insert(s2);

            category(db, 1, "Pumps", "Pool and spa pumps");
            category(db, 2, "Chemicals", "Sanitizers and balancers");
            category(db, 3, "Filters", "Filters and cartridges");
            category(db, 4, "Cleaners", "Pool cleaners and vacuums");

            product(db, 1, 1, 1, "PP-1001", "Pool Pump", "Variable speed pool pump", 150.00, 249.99, 5);
            product(db, 2, 2, 2, "CT-2001", "Chlorine Tablets", "3-inch stabilized chlorine tablets", 70.00, 115.10, 20);
            product(db, 3, 1, 3, "PF-3001", "Pool Filter", "Cartridge pool filter", 80.00, 129.95, 5);

            // stock now, and how much of it was sold by the three sample sales (so opening balances add up)
            stock(db, 1, "Warehouse", 15, "A-01", 0);
            stock(db, 1, "Retail", 4, "R-01", 1);
            stock(db, 2, "Warehouse", 200, "A-02", 0);
            stock(db, 2, "Retail", 40, "R-02", 2);
            stock(db, 3, "Warehouse", 20, "A-03", 0);
            stock(db, 3, "Retail", 6, "R-03", 1);
            stock(db, 3, "Parts", 3, "P-01", 0);

            sale(db, 1, 1, 2, 1, 1, 1);
            sale(db, 2, 2, 2, 2, 2, 2);
            sale(db, 3, 3, 2, 3, 3, 1);

            invoice(db, 1, 1, 3, "2026-01-10", 3000.00);
            invoice(db, 2, 2, 3, "2026-01-17", 1400.00);
            invoice(db, 3, 1, 3, "2026-01-24", 1600.00);

            service(db, 1, 1, 2, "2026-02-03", "Pool opening", "Seasonal opening and water test");
            service(db, 2, 2, 2, "2026-02-10", "Filter service", "Cartridge clean and replace");
            service(db, 3, 3, 2, "2026-02-18", "Pump repair", "Pump seal replacement");
        });
        inv.refreshAllAlerts();
    }

    private static void dept(Db db, int id, String desc, String name, String loc) {
        Department d = new Department(); d.DPT_ID = id; d.DPT_DESC = desc; d.DPT_Name = name; d.DPT_Location = loc; db.insert(d);
    }

    private static void emp(Db db, int id, int dept, String email, String role, String first, String last,
                            String dob, String phone, String started, double salary) {
        Employee e = new Employee();
        e.EMP_Id = id; e.DPT_ID = dept; e.EMP_Email = email; e.EMP_Password = demoHash(); e.EMP_Role = role;
        e.EMP_FirstName = first; e.EMP_LastName = last; e.EMP_DateOfBirth = dob; e.EMP_PhoneNum = phone;
        e.EMP_DateStarted = started; e.EMP_Salary = salary; e.EMP_Active = true;
        db.insert(e);
    }

    private static void cust(Db db, int id, String email, String first, String last) {
        Customer c = new Customer();
        c.CU_Id = id; c.CU_Email = email; c.CU_Password = demoHash(); c.CU_FirstName = first; c.CU_LastName = last;
        c.CU_DateOfBirth = "1990-01-01"; c.CU_PhoneNum = "856-555-02" + (10 + id); c.CU_CreationDate = "2026-01-05";
        db.insert(c);
    }

    private static void category(Db db, int id, String name, String desc) {
        ProductCategory c = new ProductCategory(); c.PC_ID = id; c.PC_Name = name; c.PC_Description = desc; db.insert(c);
    }

    private static void product(Db db, int id, int sup, int cat, String pn, String name, String desc, double cost, double price, int reorder) {
        Product p = new Product();
        p.PR_ID = id; p.SUP_ID = sup; p.PC_ID = cat; p.PR_PartNumber = pn; p.PR_Name = name; p.PR_Description = desc;
        p.PR_UnitCost = cost; p.PR_UnitPrice = price; p.PR_ReorderLevel = reorder; p.PR_Active = true;
        db.insert(p);
    }

    private static void stock(Db db, int pid, String loc, int qty, String bin, int soldLater) {
        Inventory i = new Inventory(); i.PR_ID = pid; i.INV_Location = loc; i.INV_Quantity = qty; i.INV_Bin = bin; db.insert(i);
        txn(db, "RECEIVE", pid, null, loc, qty + soldLater, 0, qty + soldLater, "Opening balance", null);
    }

    private static void sale(Db db, int soId, int cust, int emp, int pid, int qty, int line) {
        Product p = db.find(Product.class, x -> x.PR_ID == pid);
        SaleOrder o = new SaleOrder();
        o.SO_ID = soId; o.CU_Id = cust; o.EMP_Id = emp; o.SO_Date = "2026-02-0" + soId; o.SO_Location = "Retail"; o.SO_Status = "COMPLETE";
        o.SO_Subtotal = SalesManager.round2(p.PR_UnitPrice * qty);
        o.SO_Tax = SalesManager.round2(o.SO_Subtotal * SalesManager.TAX_RATE);
        o.SO_Total = SalesManager.round2(o.SO_Subtotal + o.SO_Tax);
        o.SO_PaymentCollected = o.SO_Total;
        db.insert(o);
        SaleLineItem l = new SaleLineItem(); l.SO_ID = soId; l.PR_ID = pid; l.SLI_Quantity = qty; l.SLI_UnitPrice = p.PR_UnitPrice; db.insert(l);
        int now = db.find(Inventory.class, x -> x.PR_ID == pid && x.INV_Location.equals("Retail")).INV_Quantity;
        txn(db, "SALE", pid, "Retail", null, qty, now + qty, now, "Sale #" + soId, soId);
    }

    private static void invoice(Db db, int id, int sup, int emp, String date, double total) {
        Invoice v = new Invoice(); v.IV_ID = id; v.SUP_ID = sup; v.EMP_Id = emp; v.IV_Date = date; v.IV_Total = total; db.insert(v);
    }

    private static void service(Db db, int id, int cust, int emp, String date, String type, String notes) {
        ServiceRequest r = new ServiceRequest();
        r.SR_ID = id; r.CU_Id = cust; r.EMP_Id = emp; r.SR_Date = date; r.SR_Type = type; r.SR_Notes = notes; db.insert(r);
    }

    private static void txn(Db db, String type, int pid, String from, String to, int qty, int before, int after, String reason, Integer soId) {
        InventoryTransaction t = new InventoryTransaction();
        t.IT_ID = db.nextId(InventoryTransaction.class, "IT_ID");
        t.PR_ID = pid; t.IT_Type = type; t.IT_FromLocation = from; t.IT_ToLocation = to; t.IT_Quantity = qty;
        t.IT_QtyBefore = before; t.IT_QtyAfter = after; t.IT_Reason = reason; t.EMP_Id = 3;
        t.IT_Timestamp = "2026-02-01 08:00:00"; t.SO_ID = soId;
        db.insert(t);
    }
}

// ====================================================================
// TestRunner
// ====================================================================
/**
 * Revised unit, integration and system tests (no JUnit needed). Run:  javac *.java && java TestRunner
 * Writes test-report.txt next to where it is run.
 */
class TestRunner {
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

/*
 * ====================================================================
 * README (original project README)
 * ====================================================================
 * Budd Pools and Spas - Inventory & Sales Extension (Java console app)
 * =====================================================================
 * Files (all in src/): Main, App (console UI), AuthService/Roles (Auth.java), InventoryManager, SalesManager,
 * Db (in-memory store with rollback), Schema + SqlitePersistence (JDBC/SQLite), Seed (sample data), Models, TestRunner.
 * 
 * Needs Java 11 or newer.
 * 
 * RUN THE TESTS (no extra downloads needed)
 *   cd src
 *   javac --release 11 *.java
 *   java TestRunner            -> prints PASS/FAIL per test and writes test-report.txt
 * 
 * RUN THE APP WITH SQLITE (saves to buddpools.db)
 *   1. Download sqlite-jdbc-3.36.0.3.jar (Maven Central: org.xerial:sqlite-jdbc) into src/
 *   2. Mac/Linux:  javac -cp ".:sqlite-jdbc-3.36.0.3.jar" *.java
 *                  java  -cp ".:sqlite-jdbc-3.36.0.3.jar" Main
 *      Windows:    use ";" instead of ":" in -cp
 *   With the jar present, "java TestRunner" also runs IT-15 (SQLite save/load round trip).
 * 
 * RUN WITHOUT SQLITE:  java Main --memory      (data resets every run)
 * PRINT THE TABLES:    java Main --schema       (CREATE TABLE statements)
 * PRINT SAMPLE SQL:    java Main --dump-sql     (CREATE TABLE + INSERT statements, for Section 10)
 * 
 * DEMO LOGINS (password for all: Pool#Pass1)
 *   james.wilson@example.com   General Manager      (everything, can approve adjustments)
 *   sarah.davis@example.com    Retail Associate     (search, availability, sales)
 *   robert.miller@example.com  Warehouse Associate  (search, add product, move, adjust, receive)
 * Demo customers for sales: emily.carter@example.com, michael.brown@example.com, jessica.lee@example.com
 * 
 * RULES BUILT IN
 *   Low stock = a stock row exists at that location and quantity <= product reorder level.
 *   Adjustments over 20% of the stock on hand need a manager sign-in (non-managers); five failed sign-ins lock an account for 15 minutes; unit price must exceed unit cost. Sale tax 6.625%. Payment must equal total.
 *   An open sale does not reserve stock. Everything that changes stock is one all-or-nothing transaction.
 * 
 */

/*
 * ====================================================================
 * SQL SCRIPT (CREATE TABLE + INSERT, SQLite)
 * ====================================================================
 * PRAGMA foreign_keys = ON;
 * CREATE TABLE DEPARTMENT (DPT_ID INTEGER PRIMARY KEY AUTOINCREMENT, DPT_DESC TEXT, DPT_Name TEXT NOT NULL, DPT_Location TEXT);
 * CREATE TABLE EMPLOYEE (EMP_Id INTEGER PRIMARY KEY AUTOINCREMENT, DPT_ID INTEGER NOT NULL REFERENCES DEPARTMENT(DPT_ID), EMP_Email TEXT NOT NULL UNIQUE, EMP_Password TEXT NOT NULL, EMP_Role TEXT NOT NULL, EMP_FirstName TEXT NOT NULL, EMP_LastName TEXT NOT NULL, EMP_DateOfBirth TEXT, EMP_PhoneNum TEXT, EMP_DateStarted TEXT, EMP_Salary REAL, EMP_Active INTEGER NOT NULL DEFAULT 1);
 * CREATE TABLE CUSTOMER (CU_Id INTEGER PRIMARY KEY AUTOINCREMENT, CU_Email TEXT UNIQUE, CU_Password TEXT, CU_FirstName TEXT NOT NULL, CU_LastName TEXT NOT NULL, CU_DateOfBirth TEXT, CU_PhoneNum TEXT, CU_CreationDate TEXT);
 * CREATE TABLE SUPPLIER (SUP_ID INTEGER PRIMARY KEY AUTOINCREMENT, SUP_Name TEXT NOT NULL, SUP_Location TEXT);
 * CREATE TABLE PRODUCT_CATEGORY (PC_ID INTEGER PRIMARY KEY AUTOINCREMENT, PC_Name TEXT NOT NULL, PC_Description TEXT);
 * CREATE TABLE PRODUCT (PR_ID INTEGER PRIMARY KEY AUTOINCREMENT, SUP_ID INTEGER NOT NULL REFERENCES SUPPLIER(SUP_ID), PC_ID INTEGER NOT NULL REFERENCES PRODUCT_CATEGORY(PC_ID), PR_PartNumber TEXT NOT NULL UNIQUE, PR_Name TEXT NOT NULL, PR_Description TEXT, PR_UnitCost REAL NOT NULL CHECK (PR_UnitCost >= 0), PR_UnitPrice REAL NOT NULL CHECK (PR_UnitPrice >= 0), PR_ReorderLevel INTEGER NOT NULL CHECK (PR_ReorderLevel >= 0), PR_Active INTEGER NOT NULL DEFAULT 1);
 * CREATE TABLE INVENTORY (PR_ID INTEGER NOT NULL REFERENCES PRODUCT(PR_ID), INV_Location TEXT NOT NULL, INV_Quantity INTEGER NOT NULL CHECK (INV_Quantity >= 0), INV_Bin TEXT, PRIMARY KEY (PR_ID, INV_Location));
 * CREATE TABLE INVOICE (IV_ID INTEGER PRIMARY KEY AUTOINCREMENT, SUP_ID INTEGER NOT NULL REFERENCES SUPPLIER(SUP_ID), EMP_Id INTEGER NOT NULL REFERENCES EMPLOYEE(EMP_Id), IV_Date TEXT, IV_Total REAL);
 * CREATE TABLE SALE_ORDER (SO_ID INTEGER PRIMARY KEY AUTOINCREMENT, CU_Id INTEGER REFERENCES CUSTOMER(CU_Id), EMP_Id INTEGER NOT NULL REFERENCES EMPLOYEE(EMP_Id), SO_Date TEXT, SO_Location TEXT, SO_Status TEXT NOT NULL, SO_Subtotal REAL, SO_Tax REAL, SO_Total REAL, SO_PaymentCollected REAL);
 * CREATE TABLE SALE_LINE_ITEM (SO_ID INTEGER NOT NULL REFERENCES SALE_ORDER(SO_ID), PR_ID INTEGER NOT NULL REFERENCES PRODUCT(PR_ID), SLI_Quantity INTEGER NOT NULL CHECK (SLI_Quantity > 0), SLI_UnitPrice REAL NOT NULL, PRIMARY KEY (SO_ID, PR_ID));
 * CREATE TABLE SERVICE_REQUEST (SR_ID INTEGER PRIMARY KEY AUTOINCREMENT, CU_Id INTEGER NOT NULL REFERENCES CUSTOMER(CU_Id), EMP_Id INTEGER NOT NULL REFERENCES EMPLOYEE(EMP_Id), SR_Date TEXT, SR_Type TEXT, SR_Notes TEXT);
 * CREATE TABLE INVENTORY_TRANSACTION (IT_ID INTEGER PRIMARY KEY AUTOINCREMENT, PR_ID INTEGER NOT NULL REFERENCES PRODUCT(PR_ID), IT_Type TEXT NOT NULL, IT_FromLocation TEXT, IT_ToLocation TEXT, IT_Quantity INTEGER NOT NULL, IT_QtyBefore INTEGER, IT_QtyAfter INTEGER, IT_DestQtyAfter INTEGER, IT_Reason TEXT, EMP_Id INTEGER NOT NULL REFERENCES EMPLOYEE(EMP_Id), IT_Timestamp TEXT NOT NULL, SO_ID INTEGER REFERENCES SALE_ORDER(SO_ID));
 * CREATE TABLE LOW_STOCK_ALERT (LA_ID INTEGER PRIMARY KEY AUTOINCREMENT, PR_ID INTEGER NOT NULL REFERENCES PRODUCT(PR_ID), LA_Location TEXT NOT NULL, LA_Quantity INTEGER NOT NULL, LA_ReorderLevel INTEGER NOT NULL, LA_CreatedAt TEXT, LA_Active INTEGER NOT NULL DEFAULT 1);
 * 
 * INSERT INTO DEPARTMENT (DPT_ID, DPT_DESC, DPT_Name, DPT_Location) VALUES (1, 'Finance and accounting', 'Finance', 'Main Office');
 * INSERT INTO DEPARTMENT (DPT_ID, DPT_DESC, DPT_Name, DPT_Location) VALUES (2, 'Human resources', 'Human Resources', 'Main Office');
 * INSERT INTO DEPARTMENT (DPT_ID, DPT_DESC, DPT_Name, DPT_Location) VALUES (3, 'Inventory and stock control', 'Inventory Management', 'Warehouse');
 * INSERT INTO EMPLOYEE (EMP_Id, DPT_ID, EMP_Email, EMP_Password, EMP_Role, EMP_FirstName, EMP_LastName, EMP_DateOfBirth, EMP_PhoneNum, EMP_DateStarted, EMP_Salary, EMP_Active) VALUES (1, 3, 'james.wilson@example.com', 'UUYtOjFOey2WEDU0RUK/Pw==:/ZNeQRA/oigkf0Ilr1LQiQKvHcVT8jSBw6G7CVpch88=', 'General Manager', 'James', 'Wilson', '1980-04-12', '856-555-0101', '2015-03-02', 85000.0, 1);
 * INSERT INTO EMPLOYEE (EMP_Id, DPT_ID, EMP_Email, EMP_Password, EMP_Role, EMP_FirstName, EMP_LastName, EMP_DateOfBirth, EMP_PhoneNum, EMP_DateStarted, EMP_Salary, EMP_Active) VALUES (2, 3, 'sarah.davis@example.com', 'UUYtOjFOey2WEDU0RUK/Pw==:/ZNeQRA/oigkf0Ilr1LQiQKvHcVT8jSBw6G7CVpch88=', 'Retail Associate', 'Sarah', 'Davis', '1995-09-23', '856-555-0102', '2021-06-14', 38000.0, 1);
 * INSERT INTO EMPLOYEE (EMP_Id, DPT_ID, EMP_Email, EMP_Password, EMP_Role, EMP_FirstName, EMP_LastName, EMP_DateOfBirth, EMP_PhoneNum, EMP_DateStarted, EMP_Salary, EMP_Active) VALUES (3, 3, 'robert.miller@example.com', 'UUYtOjFOey2WEDU0RUK/Pw==:/ZNeQRA/oigkf0Ilr1LQiQKvHcVT8jSBw6G7CVpch88=', 'Warehouse Associate', 'Robert', 'Miller', '1990-01-30', '856-555-0103', '2019-11-04', 42000.0, 1);
 * INSERT INTO CUSTOMER (CU_Id, CU_Email, CU_Password, CU_FirstName, CU_LastName, CU_DateOfBirth, CU_PhoneNum, CU_CreationDate) VALUES (1, 'emily.carter@example.com', 'UUYtOjFOey2WEDU0RUK/Pw==:/ZNeQRA/oigkf0Ilr1LQiQKvHcVT8jSBw6G7CVpch88=', 'Emily', 'Carter', '1990-01-01', '856-555-0211', '2026-01-05');
 * INSERT INTO CUSTOMER (CU_Id, CU_Email, CU_Password, CU_FirstName, CU_LastName, CU_DateOfBirth, CU_PhoneNum, CU_CreationDate) VALUES (2, 'michael.brown@example.com', 'UUYtOjFOey2WEDU0RUK/Pw==:/ZNeQRA/oigkf0Ilr1LQiQKvHcVT8jSBw6G7CVpch88=', 'Michael', 'Brown', '1990-01-01', '856-555-0212', '2026-01-05');
 * INSERT INTO CUSTOMER (CU_Id, CU_Email, CU_Password, CU_FirstName, CU_LastName, CU_DateOfBirth, CU_PhoneNum, CU_CreationDate) VALUES (3, 'jessica.lee@example.com', 'UUYtOjFOey2WEDU0RUK/Pw==:/ZNeQRA/oigkf0Ilr1LQiQKvHcVT8jSBw6G7CVpch88=', 'Jessica', 'Lee', '1990-01-01', '856-555-0213', '2026-01-05');
 * INSERT INTO SUPPLIER (SUP_ID, SUP_Name, SUP_Location) VALUES (1, 'AquaSupply Co.', 'Camden, NJ');
 * INSERT INTO SUPPLIER (SUP_ID, SUP_Name, SUP_Location) VALUES (2, 'BlueWave Distributors', 'Philadelphia, PA');
 * INSERT INTO PRODUCT_CATEGORY (PC_ID, PC_Name, PC_Description) VALUES (1, 'Pumps', 'Pool and spa pumps');
 * INSERT INTO PRODUCT_CATEGORY (PC_ID, PC_Name, PC_Description) VALUES (2, 'Chemicals', 'Sanitizers and balancers');
 * INSERT INTO PRODUCT_CATEGORY (PC_ID, PC_Name, PC_Description) VALUES (3, 'Filters', 'Filters and cartridges');
 * INSERT INTO PRODUCT_CATEGORY (PC_ID, PC_Name, PC_Description) VALUES (4, 'Cleaners', 'Pool cleaners and vacuums');
 * INSERT INTO PRODUCT (PR_ID, SUP_ID, PC_ID, PR_PartNumber, PR_Name, PR_Description, PR_UnitCost, PR_UnitPrice, PR_ReorderLevel, PR_Active) VALUES (1, 1, 1, 'PP-1001', 'Pool Pump', 'Variable speed pool pump', 150.0, 249.99, 5, 1);
 * INSERT INTO PRODUCT (PR_ID, SUP_ID, PC_ID, PR_PartNumber, PR_Name, PR_Description, PR_UnitCost, PR_UnitPrice, PR_ReorderLevel, PR_Active) VALUES (2, 2, 2, 'CT-2001', 'Chlorine Tablets', '3-inch stabilized chlorine tablets', 70.0, 115.1, 20, 1);
 * INSERT INTO PRODUCT (PR_ID, SUP_ID, PC_ID, PR_PartNumber, PR_Name, PR_Description, PR_UnitCost, PR_UnitPrice, PR_ReorderLevel, PR_Active) VALUES (3, 1, 3, 'PF-3001', 'Pool Filter', 'Cartridge pool filter', 80.0, 129.95, 5, 1);
 * INSERT INTO INVENTORY (PR_ID, INV_Location, INV_Quantity, INV_Bin) VALUES (1, 'Warehouse', 15, 'A-01');
 * INSERT INTO INVENTORY (PR_ID, INV_Location, INV_Quantity, INV_Bin) VALUES (1, 'Retail', 4, 'R-01');
 * INSERT INTO INVENTORY (PR_ID, INV_Location, INV_Quantity, INV_Bin) VALUES (2, 'Warehouse', 200, 'A-02');
 * INSERT INTO INVENTORY (PR_ID, INV_Location, INV_Quantity, INV_Bin) VALUES (2, 'Retail', 40, 'R-02');
 * INSERT INTO INVENTORY (PR_ID, INV_Location, INV_Quantity, INV_Bin) VALUES (3, 'Warehouse', 20, 'A-03');
 * INSERT INTO INVENTORY (PR_ID, INV_Location, INV_Quantity, INV_Bin) VALUES (3, 'Retail', 6, 'R-03');
 * INSERT INTO INVENTORY (PR_ID, INV_Location, INV_Quantity, INV_Bin) VALUES (3, 'Parts', 3, 'P-01');
 * INSERT INTO INVOICE (IV_ID, SUP_ID, EMP_Id, IV_Date, IV_Total) VALUES (1, 1, 3, '2026-01-10', 3000.0);
 * INSERT INTO INVOICE (IV_ID, SUP_ID, EMP_Id, IV_Date, IV_Total) VALUES (2, 2, 3, '2026-01-17', 1400.0);
 * INSERT INTO INVOICE (IV_ID, SUP_ID, EMP_Id, IV_Date, IV_Total) VALUES (3, 1, 3, '2026-01-24', 1600.0);
 * INSERT INTO SALE_ORDER (SO_ID, CU_Id, EMP_Id, SO_Date, SO_Location, SO_Status, SO_Subtotal, SO_Tax, SO_Total, SO_PaymentCollected) VALUES (1, 1, 2, '2026-02-01', 'Retail', 'COMPLETE', 249.99, 16.56, 266.55, 266.55);
 * INSERT INTO SALE_ORDER (SO_ID, CU_Id, EMP_Id, SO_Date, SO_Location, SO_Status, SO_Subtotal, SO_Tax, SO_Total, SO_PaymentCollected) VALUES (2, 2, 2, '2026-02-02', 'Retail', 'COMPLETE', 230.2, 15.25, 245.45, 245.45);
 * INSERT INTO SALE_ORDER (SO_ID, CU_Id, EMP_Id, SO_Date, SO_Location, SO_Status, SO_Subtotal, SO_Tax, SO_Total, SO_PaymentCollected) VALUES (3, 3, 2, '2026-02-03', 'Retail', 'COMPLETE', 389.85, 25.83, 415.68, 415.68);
 * INSERT INTO SALE_LINE_ITEM (SO_ID, PR_ID, SLI_Quantity, SLI_UnitPrice) VALUES (1, 1, 1, 249.99);
 * INSERT INTO SALE_LINE_ITEM (SO_ID, PR_ID, SLI_Quantity, SLI_UnitPrice) VALUES (2, 2, 2, 115.1);
 * INSERT INTO SALE_LINE_ITEM (SO_ID, PR_ID, SLI_Quantity, SLI_UnitPrice) VALUES (3, 3, 3, 129.95);
 * INSERT INTO SERVICE_REQUEST (SR_ID, CU_Id, EMP_Id, SR_Date, SR_Type, SR_Notes) VALUES (1, 1, 2, '2026-02-03', 'Pool opening', 'Seasonal opening and water test');
 * INSERT INTO SERVICE_REQUEST (SR_ID, CU_Id, EMP_Id, SR_Date, SR_Type, SR_Notes) VALUES (2, 2, 2, '2026-02-10', 'Filter service', 'Cartridge clean and replace');
 * INSERT INTO SERVICE_REQUEST (SR_ID, CU_Id, EMP_Id, SR_Date, SR_Type, SR_Notes) VALUES (3, 3, 2, '2026-02-18', 'Pump repair', 'Pump seal replacement');
 * INSERT INTO INVENTORY_TRANSACTION (IT_ID, PR_ID, IT_Type, IT_FromLocation, IT_ToLocation, IT_Quantity, IT_QtyBefore, IT_QtyAfter, IT_DestQtyAfter, IT_Reason, EMP_Id, IT_Timestamp, SO_ID) VALUES (1, 1, 'RECEIVE', NULL, 'Warehouse', 15, 0, 15, NULL, 'Opening balance', 3, '2026-02-01 08:00:00', NULL);
 * INSERT INTO INVENTORY_TRANSACTION (IT_ID, PR_ID, IT_Type, IT_FromLocation, IT_ToLocation, IT_Quantity, IT_QtyBefore, IT_QtyAfter, IT_DestQtyAfter, IT_Reason, EMP_Id, IT_Timestamp, SO_ID) VALUES (2, 1, 'RECEIVE', NULL, 'Retail', 5, 0, 5, NULL, 'Opening balance', 3, '2026-02-01 08:00:00', NULL);
 * INSERT INTO INVENTORY_TRANSACTION (IT_ID, PR_ID, IT_Type, IT_FromLocation, IT_ToLocation, IT_Quantity, IT_QtyBefore, IT_QtyAfter, IT_DestQtyAfter, IT_Reason, EMP_Id, IT_Timestamp, SO_ID) VALUES (3, 2, 'RECEIVE', NULL, 'Warehouse', 200, 0, 200, NULL, 'Opening balance', 3, '2026-02-01 08:00:00', NULL);
 * INSERT INTO INVENTORY_TRANSACTION (IT_ID, PR_ID, IT_Type, IT_FromLocation, IT_ToLocation, IT_Quantity, IT_QtyBefore, IT_QtyAfter, IT_DestQtyAfter, IT_Reason, EMP_Id, IT_Timestamp, SO_ID) VALUES (4, 2, 'RECEIVE', NULL, 'Retail', 42, 0, 42, NULL, 'Opening balance', 3, '2026-02-01 08:00:00', NULL);
 * INSERT INTO INVENTORY_TRANSACTION (IT_ID, PR_ID, IT_Type, IT_FromLocation, IT_ToLocation, IT_Quantity, IT_QtyBefore, IT_QtyAfter, IT_DestQtyAfter, IT_Reason, EMP_Id, IT_Timestamp, SO_ID) VALUES (5, 3, 'RECEIVE', NULL, 'Warehouse', 20, 0, 20, NULL, 'Opening balance', 3, '2026-02-01 08:00:00', NULL);
 * INSERT INTO INVENTORY_TRANSACTION (IT_ID, PR_ID, IT_Type, IT_FromLocation, IT_ToLocation, IT_Quantity, IT_QtyBefore, IT_QtyAfter, IT_DestQtyAfter, IT_Reason, EMP_Id, IT_Timestamp, SO_ID) VALUES (6, 3, 'RECEIVE', NULL, 'Retail', 7, 0, 7, NULL, 'Opening balance', 3, '2026-02-01 08:00:00', NULL);
 * INSERT INTO INVENTORY_TRANSACTION (IT_ID, PR_ID, IT_Type, IT_FromLocation, IT_ToLocation, IT_Quantity, IT_QtyBefore, IT_QtyAfter, IT_DestQtyAfter, IT_Reason, EMP_Id, IT_Timestamp, SO_ID) VALUES (7, 3, 'RECEIVE', NULL, 'Parts', 3, 0, 3, NULL, 'Opening balance', 3, '2026-02-01 08:00:00', NULL);
 * INSERT INTO INVENTORY_TRANSACTION (IT_ID, PR_ID, IT_Type, IT_FromLocation, IT_ToLocation, IT_Quantity, IT_QtyBefore, IT_QtyAfter, IT_DestQtyAfter, IT_Reason, EMP_Id, IT_Timestamp, SO_ID) VALUES (8, 1, 'SALE', 'Retail', NULL, 1, 5, 4, NULL, 'Sale #1', 3, '2026-02-01 08:00:00', 1);
 * INSERT INTO INVENTORY_TRANSACTION (IT_ID, PR_ID, IT_Type, IT_FromLocation, IT_ToLocation, IT_Quantity, IT_QtyBefore, IT_QtyAfter, IT_DestQtyAfter, IT_Reason, EMP_Id, IT_Timestamp, SO_ID) VALUES (9, 2, 'SALE', 'Retail', NULL, 2, 42, 40, NULL, 'Sale #2', 3, '2026-02-01 08:00:00', 2);
 * INSERT INTO INVENTORY_TRANSACTION (IT_ID, PR_ID, IT_Type, IT_FromLocation, IT_ToLocation, IT_Quantity, IT_QtyBefore, IT_QtyAfter, IT_DestQtyAfter, IT_Reason, EMP_Id, IT_Timestamp, SO_ID) VALUES (10, 3, 'SALE', 'Retail', NULL, 3, 9, 6, NULL, 'Sale #3', 3, '2026-02-01 08:00:00', 3);
 * INSERT INTO LOW_STOCK_ALERT (LA_ID, PR_ID, LA_Location, LA_Quantity, LA_ReorderLevel, LA_CreatedAt, LA_Active) VALUES (1, 1, 'Retail', 4, 5, '2026-12-04 16:35:47', 1);
 * INSERT INTO LOW_STOCK_ALERT (LA_ID, PR_ID, LA_Location, LA_Quantity, LA_ReorderLevel, LA_CreatedAt, LA_Active) VALUES (2, 3, 'Parts', 3, 5, '2026-12-04 16:35:47', 1);
 * 
 */

/*
 * ====================================================================
 * TEST RESULTS (last run: 60 passed, 0 failed, 1 skipped)
 * ====================================================================
 * Budd Pools and Spas - test report
 * Run: 2026-12-07 14:17:28
 * 
 * PASS UT-01  [UC-004] Search by part number finds exactly that product
 * PASS UT-02  [UC-004] Search by partial name is case-insensitive; category filter narrows results
 * PASS UT-03  [UC-004] Inactive products are hidden from associates but visible to the manager
 * PASS UT-04  [UC-004/UC-005] Low stock = row exists and quantity <= reorder level (boundary included)
 * PASS UT-05  [UC-002] Add product rejects a duplicate part number
 * PASS UT-06  [UC-002] Add product rejects negative price, unknown supplier/category and bad location
 * PASS UT-07  [UC-003] Move more than available is rejected and changes nothing
 * PASS UT-08  [UC-005] Adjustments over 20% of on-hand stock need manager approval; exactly 20% and managers do not
 * PASS UT-09  [UC-005] Adjustment needs a reason and an existing stock record
 * PASS UT-10  [UC-006] Availability verdicts: at counter, other locations, partial, none
 * PASS UT-11  [UC-001] Correct credentials sign in
 * PASS UT-12  [UC-001] Wrong password and unknown email give the same generic message
 * PASS UT-13  [UC-001] Password rule: 8+ characters, a digit and a special character
 * PASS UT-14  [NFR-S01] Passwords are salted PBKDF2 hashes, never plain text
 * PASS UT-15  [UC-007] Sale totals: subtotal, 6.625% tax rounded to cents, total
 * PASS UT-16  [UC-007] Cannot add more than the selling location has (also across repeated adds)
 * PASS UT-17  [UC-007] Completing needs at least one item and a payment equal to the total
 * PASS IT-01  [UC-002] Add product writes one PRODUCT, one INVENTORY row and one RECEIVE transaction
 * PASS IT-02  [UC-003] Move updates both stock rows and logs one TRANSFER with before/after quantities
 * PASS IT-03  [UC-003] Moving to a location with no stock row creates that row
 * PASS IT-04  [UC-003/UC-005] A move that drops the source to the reorder level creates exactly one alert
 * PASS IT-05  [UC-003/receive] Receiving enough stock switches the alert off
 * PASS IT-06  [UC-005] Adjustment writes an ADJUST transaction with employee and reason
 * PASS IT-07  [UC-007] Finalizing a sale deducts stock, logs SALE transactions with the order id and completes the order
 * PASS IT-08  [UC-007] An open order does not reserve stock: the second order fails at completion
 * PASS IT-09  [UC-002/UC-007] Pool Cleaner 203: selling 5 takes Retail from 12 to 7 and raises a low-stock alert
 * PASS IT-10  [UC-005] Further drops while already low update the alert instead of duplicating it
 * PASS IT-11  [NFR-R01] A failure half-way through completing a sale rolls everything back
 * PASS IT-12  [NFR-R01] A failure half-way through a move leaves both locations untouched
 * PASS IT-13  [UC-001] Password reset replaces the stored hash; the old password stops working
 * PASS IT-14  [NFR-R01] Commit hook (the SQLite save) runs once per successful transaction and never after a failure
 * SKIP IT-15  [NFR-R01] SQLite round trip: save everything, load into a new Db, nothing differs
 *        sqlite-jdbc jar not on the classpath
 * PASS IT-16  [10.1 SQL] Table definitions match the Java entities (same order, every column present)
 * PASS IT-17  [UC-007] Walk-in sale keeps a null customer; a customer sale keeps the customer id
 * PASS IT-18  [Sample data] Seed data is consistent: every foreign key points at an existing row
 * PASS ST-01  [UC-001] Manager signs in and sees the dashboard with restock tasks
 * PASS ST-02  [UC-001] Wrong password is refused and no menu appears
 * PASS ST-03  [UC-001] Forgot password: reset code, new password, then sign in with it
 * PASS ST-04  [UC-001] A weak new password is refused during reset
 * PASS ST-05  [UC-001/NFR-S01] Roles: a retail associate has no add-product option and is refused if she types it
 * PASS ST-06  [UC-004] Search: results table, product detail with LOW STOCK flag, and a no-match message
 * PASS ST-07  [UC-006] Availability: at counter, elsewhere in the store, and partial
 * PASS ST-08  [UC-002] Warehouse associate adds Pool Cleaner 203; product, stock row and RECEIVE record exist
 * PASS ST-09  [UC-003] Move 5 pumps from Warehouse to Retail
 * PASS ST-10  [UC-003] Moving more than exists is refused with the available amount
 * PASS ST-11  [UC-003/receive] Receive a shipment: Warehouse pumps 15 -> 40
 * PASS ST-12  [UC-005] Small adjustment (damaged, 2 units) goes through without approval
 * PASS ST-13  [UC-005] Large adjustment needs a manager sign-in; approval is recorded
 * PASS ST-14  [UC-005] Approval by someone who cannot approve is refused and stock stays the same
 * PASS ST-15  [UC-007] Customer sale: two pumps, total $533.10, stock deducted, low-stock notice
 * PASS ST-16  [UC-007] Walk-in sale with the wrong payment is refused; cancelling leaves stock alone
 * PASS ST-17  [UC-007] Asking for more than the counter holds is refused
 * PASS ST-18  [UC-002/UC-007] End to end: add Pool Cleaner 203 (12), sell 5, stock 7 raises a low-stock alert
 * PASS ST-19  [NFR-P01] Performance: search across 1,500 products answers in under 2 seconds
 *        note: 1,503 products; search + low-stock search took 55 ms
 * PASS ST-20  [NFR-R01] Reliability: a crash while completing a 2-item sale leaves stock, transactions and the order intact
 * PASS ST-21  [NFR-S01] Security: inactive account refused; stored passwords are hashes; warehouse cannot sell
 * PASS UT-18  [UC-001] Five failed sign-ins lock the account for 15 minutes
 * PASS UT-19  [UC-002] Unit price must be greater than unit cost
 * PASS UT-20  [UC-005] Approval rule: more than 20% needs a manager; when stock is 0 any change does
 * PASS IT-19  [UC-007] Finalizing an already COMPLETE order returns it and does not sell or deduct again
 * PASS ST-22  [UC-001/NFR-S01] Five wrong passwords lock the account even if the sixth try is correct
 * 
 * Summary
 *   Unit         pass 20   fail 0   skipped 0
 *   Integration  pass 18   fail 0   skipped 1
 *   System       pass 22   fail 0   skipped 0
 *   TOTAL        pass 60   fail 0   skipped 1
 * 
 * Not automated: NFR-U01 (usability) is checked by hand.
 * 
 */
