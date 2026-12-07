import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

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
