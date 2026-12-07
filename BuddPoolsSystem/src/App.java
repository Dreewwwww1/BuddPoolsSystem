import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.util.*;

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
