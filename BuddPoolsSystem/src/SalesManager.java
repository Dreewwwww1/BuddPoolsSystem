import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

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
