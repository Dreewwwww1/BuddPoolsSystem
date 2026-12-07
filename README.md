# BuddPoolsSystem
Budd Pools and Spas - Inventory & Sales Extension (Java console app)
=====================================================================
Files (all in src/): Main, App (console UI), AuthService/Roles (Auth.java), InventoryManager, SalesManager,
Db (in-memory store with rollback), Schema + SqlitePersistence (JDBC/SQLite), Seed (sample data), Models, TestRunner.

Needs Java 11 or newer.

RUN THE TESTS (no extra downloads needed)
  cd src
  javac --release 11 *.java
  java TestRunner            -> prints PASS/FAIL per test and writes test-report.txt

RUN THE APP WITH SQLITE (saves to buddpools.db)
  1. Download sqlite-jdbc-3.36.0.3.jar (Maven Central: org.xerial:sqlite-jdbc) into src/
  2. Mac/Linux:  javac -cp ".:sqlite-jdbc-3.36.0.3.jar" *.java
                 java  -cp ".:sqlite-jdbc-3.36.0.3.jar" Main
     Windows:    use ";" instead of ":" in -cp
  With the jar present, "java TestRunner" also runs IT-15 (SQLite save/load round trip).

RUN WITHOUT SQLITE:  java Main --memory      (data resets every run)
PRINT THE TABLES:    java Main --schema       (CREATE TABLE statements)
PRINT SAMPLE SQL:    java Main --dump-sql     (CREATE TABLE + INSERT statements, for Section 10)

DEMO LOGINS (password for all: Pool#Pass1)
  james.wilson@example.com   General Manager      (everything, can approve adjustments)
  sarah.davis@example.com    Retail Associate     (search, availability, sales)
  robert.miller@example.com  Warehouse Associate  (search, add product, move, adjust, receive)
Demo customers for sales: emily.carter@example.com, michael.brown@example.com, jessica.lee@example.com

RULES BUILT IN
  Low stock = a stock row exists at that location and quantity <= product reorder level.
  Adjustments over 20% of the stock on hand need a manager sign-in (non-managers); five failed sign-ins lock an account for 15 minutes; unit price must exceed unit cost. Sale tax 6.625%. Payment must equal total.
  An open sale does not reserve stock. Everything that changes stock is one all-or-nothing transaction.
