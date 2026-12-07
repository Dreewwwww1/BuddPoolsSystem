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
