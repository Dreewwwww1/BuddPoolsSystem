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
