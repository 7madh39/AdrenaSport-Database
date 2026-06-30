package adrenasport.dao;

import adrenasport.database.DBConnection;
import adrenasport.database.DatabaseSchema;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class AnalyticsDAO {

    private static final String[] MONTHS = {
        "Jan", "Feb", "Mar", "Apr", "May", "Jun",
        "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
    };

    public DashboardStats loadStats() {
        DatabaseSchema.ensureCoreSchema();
        DashboardStats stats = new DashboardStats();
        fillEmptyTrend(stats);

        try (Connection con = DBConnection.getConnection()) {
            if (con == null) {
                return stats;
            }

            stats.totalOrders = intValue(con, "SELECT COUNT(*) FROM Orders");
            stats.totalCustomers = intValue(con, """
                SELECT COUNT(*)
                FROM Users
                WHERE LOWER(COALESCE(role, '')) = 'customer'
                """);
            stats.totalEmployees = intValue(con, """
                SELECT COUNT(*)
                FROM Users
                WHERE LOWER(COALESCE(role, '')) = 'employee'
                """);
            stats.totalProducts = intValue(con, "SELECT COUNT(*) FROM Products");
            stats.lowStockCount = intValue(con, """
                SELECT COUNT(*)
                FROM Product_Variants
                WHERE COALESCE(stock_quantity, 0) <= 30
                """);
            stats.pendingApplications = intValue(con, """
                SELECT COUNT(*)
                FROM Job_Applications
                WHERE LOWER(COALESCE(status, 'pending')) = 'pending'
                """);
            stats.ordersChange = countPeriodChange(con, "Orders", "order_date", "");
            stats.customersChange = countPeriodChange(con, "Users", "created_at",
                    "LOWER(COALESCE(role, '')) = 'customer'");
            stats.employeesChange = countPeriodChange(con, "Employee_Profiles", "hire_date", "");
            stats.productsChange = countPeriodChange(con, "Products", "created_at", "");

            stats.revenue = readRevenue(con);
            stats.revenueChange = readRevenueChange(con);
            stats.discountLoss = readDiscountLoss(con);
            stats.discountedPayments = readDiscountedPayments(con);
            stats.canceledLoss = readCanceledLoss(con);
            stats.loss = stats.discountLoss + stats.canceledLoss;
            stats.profit = Math.max(0, stats.revenue - stats.loss);

            stats.orderStatuses = loadOrderStatuses(con);
            stats.paymentStatuses = loadPaymentStatuses(con);
            stats.topProducts = loadTopProducts(con);
            stats.lowStockItems = loadLowStockItems(con);
            stats.recentActivity = loadRecentActivity(con);
            stats.bestCustomer = loadBestCustomer(con);
            stats.bestEmployee = loadBestEmployee(con);
            loadMonthlyTrend(con, stats);
        } catch (SQLException e) {
            System.out.println("Analytics load error: " + e.getMessage());
        }

        return stats;
    }

    private double readRevenue(Connection con) throws SQLException {
        double revenue = 0;
        if (tableExists(con, "payments")) {
            String amount = hasColumn(con, "payments", "final_amount")
                    ? "COALESCE(NULLIF(final_amount, 0), amount, 0)"
                    : "COALESCE(amount, 0)";
            revenue = doubleValue(con, """
                SELECT COALESCE(SUM(%s), 0)
                FROM Payments
                WHERE LOWER(COALESCE(payment_status, '')) IN ('approved', 'completed', 'paid')
                """.formatted(amount));
        }

        if (revenue <= 0 && tableExists(con, "orders")) {
            revenue = doubleValue(con, """
                SELECT COALESCE(SUM(COALESCE(NULLIF(final_amount, 0), total_amount, 0)), 0)
                FROM Orders
                WHERE LOWER(COALESCE(status, '')) NOT IN ('cancelled', 'canceled')
                """);
        }
        return revenue;
    }

    private double readRevenueChange(Connection con) throws SQLException {
        if (!tableExists(con, "payments") || !hasColumn(con, "payments", "payment_date")) {
            return 0;
        }
        String amount = hasColumn(con, "payments", "final_amount")
                ? "COALESCE(NULLIF(final_amount, 0), amount, 0)"
                : "COALESCE(amount, 0)";
        String approved = "LOWER(COALESCE(payment_status, '')) IN ('approved', 'completed', 'paid')";
        String sql = """
            SELECT
                COALESCE(SUM(CASE
                    WHEN payment_date >= CURRENT_DATE - INTERVAL 7 DAY
                     AND %s THEN %s ELSE 0 END), 0) AS current_value,
                COALESCE(SUM(CASE
                    WHEN payment_date >= CURRENT_DATE - INTERVAL 14 DAY
                     AND payment_date < CURRENT_DATE - INTERVAL 7 DAY
                     AND %s THEN %s ELSE 0 END), 0) AS previous_value
            FROM Payments
            """.formatted(approved, amount, approved, amount);
        return periodChange(con, sql);
    }

    private double countPeriodChange(Connection con, String table, String dateColumn, String condition)
            throws SQLException {
        if (!tableExists(con, table) || !hasColumn(con, table, dateColumn)) {
            return 0;
        }
        String filter = condition == null || condition.isBlank() ? "" : " AND " + condition;
        String sql = """
            SELECT
                COALESCE(SUM(CASE
                    WHEN %s >= CURRENT_DATE - INTERVAL 7 DAY %s THEN 1 ELSE 0 END), 0) AS current_value,
                COALESCE(SUM(CASE
                    WHEN %s >= CURRENT_DATE - INTERVAL 14 DAY
                     AND %s < CURRENT_DATE - INTERVAL 7 DAY %s THEN 1 ELSE 0 END), 0) AS previous_value
            FROM %s
            """.formatted(dateColumn, filter, dateColumn, dateColumn, filter, table);
        return periodChange(con, sql);
    }

    private double periodChange(Connection con, String sql) {
        try (Statement st = con.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            if (!rs.next()) {
                return 0;
            }
            double current = rs.getDouble("current_value");
            double previous = rs.getDouble("previous_value");
            if (previous <= 0) {
                return current > 0 ? 100.0 : 0;
            }
            return ((current - previous) / previous) * 100.0;
        } catch (SQLException e) {
            return 0;
        }
    }

    private double readDiscountLoss(Connection con) throws SQLException {
        if (!tableExists(con, "payments") || !hasColumn(con, "payments", "discount_amount")) {
            return 0;
        }
        return doubleValue(con, "SELECT COALESCE(SUM(discount_amount), 0) FROM Payments");
    }

    private int readDiscountedPayments(Connection con) throws SQLException {
        if (!tableExists(con, "payments") || !hasColumn(con, "payments", "discount_amount")) {
            return 0;
        }
        return intValue(con, "SELECT COUNT(*) FROM Payments WHERE COALESCE(discount_amount, 0) > 0");
    }

    private double readCanceledLoss(Connection con) throws SQLException {
        if (!tableExists(con, "orders")) {
            return 0;
        }
        return doubleValue(con, """
            SELECT COALESCE(SUM(COALESCE(NULLIF(final_amount, 0), total_amount, 0)), 0)
            FROM Orders
            WHERE LOWER(COALESCE(status, '')) IN ('cancelled', 'canceled')
            """);
    }

    private List<NameValue> loadOrderStatuses(Connection con) throws SQLException {
        List<NameValue> rows = new ArrayList<>();
        if (!tableExists(con, "orders")) {
            return rows;
        }

        String sql = """
            SELECT COALESCE(NULLIF(status, ''), 'Pending') AS label,
                   COUNT(*) AS total
            FROM Orders
            GROUP BY COALESCE(NULLIF(status, ''), 'Pending')
            ORDER BY total DESC
            """;
        try (Statement st = con.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                rows.add(new NameValue(rs.getString("label"), rs.getDouble("total"), 0));
            }
        }
        return rows;
    }

    private List<NameValue> loadPaymentStatuses(Connection con) throws SQLException {
        List<NameValue> rows = new ArrayList<>();
        if (!tableExists(con, "payments")) {
            return rows;
        }

        String amount = hasColumn(con, "payments", "final_amount")
                ? "COALESCE(NULLIF(final_amount, 0), amount, 0)"
                : "COALESCE(amount, 0)";
        String sql = """
            SELECT COALESCE(NULLIF(payment_status, ''), 'Pending') AS label,
                   COUNT(*) AS total,
                   COALESCE(SUM(%s), 0) AS money
            FROM Payments
            GROUP BY COALESCE(NULLIF(payment_status, ''), 'Pending')
            ORDER BY total DESC
            """.formatted(amount);
        try (Statement st = con.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                rows.add(new NameValue(rs.getString("label"), rs.getDouble("money"), rs.getDouble("total")));
            }
        }
        return rows;
    }

    private List<NameValue> loadTopProducts(Connection con) throws SQLException {
        List<NameValue> rows = new ArrayList<>();
        if (!tableExists(con, "order_items")) {
            return rows;
        }

        String sql = """
            SELECT COALESCE(NULLIF(oi.product_name, ''), p.product_name, 'Product') AS label,
                   COALESCE(SUM(oi.quantity), 0) AS sold,
                   COALESCE(SUM(COALESCE(oi.subtotal, oi.quantity * oi.unit_price, 0)), 0) AS revenue
            FROM Order_Items oi
            LEFT JOIN Product_Variants pv ON pv.variant_id = oi.variant_id
            LEFT JOIN Products p ON p.product_id = pv.product_id
            GROUP BY COALESCE(NULLIF(oi.product_name, ''), p.product_name, 'Product')
            ORDER BY sold DESC, revenue DESC
            LIMIT 5
            """;
        try (Statement st = con.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                rows.add(new NameValue(rs.getString("label"), rs.getDouble("sold"), rs.getDouble("revenue")));
            }
        }
        return rows;
    }

    private List<NameValue> loadLowStockItems(Connection con) throws SQLException {
        List<NameValue> rows = new ArrayList<>();
        if (!tableExists(con, "product_variants")) {
            return rows;
        }

        String sql = """
            SELECT COALESCE(p.product_name, 'Product') AS label,
                   COALESCE(v.stock_quantity, 0) AS stock,
                   COALESCE(v.price, 0) AS price
            FROM Product_Variants v
            LEFT JOIN Products p ON p.product_id = v.product_id
            WHERE COALESCE(v.stock_quantity, 0) <= 30
            ORDER BY COALESCE(v.stock_quantity, 0) ASC, p.product_name ASC
            LIMIT 5
            """;
        try (Statement st = con.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                rows.add(new NameValue(rs.getString("label"), rs.getDouble("stock"), rs.getDouble("price")));
            }
        }
        return rows;
    }

    private BestPerson loadBestCustomer(Connection con) throws SQLException {
        if (!tableExists(con, "orders")) {
            return new BestPerson("No customer yet", "Total spent", 0, 0);
        }

        String sql = """
            SELECT COALESCE(o.customer_name_snapshot,
                            CONCAT(COALESCE(u.first_name, ''), ' ', COALESCE(u.last_name, '')),
                            'Customer') AS name,
                   COUNT(o.order_id) AS orders,
                   COALESCE(SUM(COALESCE(NULLIF(o.final_amount, 0), o.total_amount, 0)), 0) AS spent
            FROM Orders o
            LEFT JOIN Users u ON u.user_id = o.user_id
            WHERE LOWER(COALESCE(o.status, '')) NOT IN ('cancelled', 'canceled')
            GROUP BY COALESCE(o.customer_name_snapshot,
                              CONCAT(COALESCE(u.first_name, ''), ' ', COALESCE(u.last_name, '')),
                              'Customer')
            ORDER BY spent DESC, orders DESC
            LIMIT 1
            """;
        try (Statement st = con.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            if (rs.next()) {
                return new BestPerson(rs.getString("name"), "Total spent",
                        rs.getDouble("spent"), rs.getInt("orders"));
            }
        }
        return new BestPerson("No customer yet", "Total spent", 0, 0);
    }

    private BestPerson loadBestEmployee(Connection con) throws SQLException {
        if (!tableExists(con, "users")) {
            return new BestPerson("No employee yet", "Team member", 0, 0);
        }

        String sql = """
            SELECT CONCAT(COALESCE(first_name, ''), ' ', COALESCE(last_name, '')) AS name
            FROM Users
            WHERE LOWER(COALESCE(role, '')) = 'employee'
            ORDER BY user_id DESC
            LIMIT 1
            """;
        try (Statement st = con.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            if (rs.next()) {
                return new BestPerson(rs.getString("name"), "Latest hired employee", 0, 0);
            }
        }
        return new BestPerson("No employee yet", "Team member", 0, 0);
    }

    private List<Activity> loadRecentActivity(Connection con) throws SQLException {
        List<Activity> rows = new ArrayList<>();

        if (tableExists(con, "orders")) {
            String sql = """
                SELECT order_date AS event_time,
                       CONCAT('Order #', order_id, ' - ', COALESCE(status, 'Pending')) AS title,
                       COALESCE(customer_name_snapshot, 'Customer order') AS subtitle
                FROM Orders
                ORDER BY order_date DESC
                LIMIT 4
                """;
            addActivities(con, rows, sql, "Order");
        }

        if (tableExists(con, "payments")) {
            String sql = """
                SELECT payment_date AS event_time,
                       CONCAT('Payment #', payment_id, ' - ', COALESCE(payment_status, 'Pending')) AS title,
                       CONCAT(COALESCE(payment_method, 'Payment'), ' / $', COALESCE(final_amount, amount, 0)) AS subtitle
                FROM Payments
                ORDER BY payment_date DESC
                LIMIT 4
                """;
            addActivities(con, rows, sql, "Payment");
        }

        if (tableExists(con, "job_applications")) {
            String dateColumn = hasColumn(con, "job_applications", "applied_at")
                    ? "applied_at"
                    : hasColumn(con, "job_applications", "submitted_at") ? "submitted_at"
                    : hasColumn(con, "job_applications", "application_date") ? "application_date" : "CURRENT_TIMESTAMP";
            String nameColumn = hasColumn(con, "job_applications", "full_name") ? "full_name" : "applicant_name";
            String sql = """
                SELECT %s AS event_time,
                       CONCAT('Job application - ', COALESCE(status, 'Pending')) AS title,
                       COALESCE(%s, 'Applicant') AS subtitle
                FROM Job_Applications
                ORDER BY %s DESC
                LIMIT 4
                """.formatted(dateColumn, nameColumn, dateColumn);
            addActivities(con, rows, sql, "Application");
        }

        rows.sort(Comparator.comparing(Activity::sortableTime).reversed());
        if (rows.size() > 6) {
            return new ArrayList<>(rows.subList(0, 6));
        }
        return rows;
    }

    private void addActivities(Connection con, List<Activity> rows, String sql, String type) {
        try (Statement st = con.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                Timestamp ts = rs.getTimestamp("event_time");
                LocalDateTime time = ts == null ? LocalDateTime.now() : ts.toLocalDateTime();
                rows.add(new Activity(type, rs.getString("title"), rs.getString("subtitle"), time));
            }
        } catch (SQLException e) {
            System.out.println("Analytics activity error: " + e.getMessage());
        }
    }

    private void loadMonthlyTrend(Connection con, DashboardStats stats) throws SQLException {
        if (!tableExists(con, "orders")) {
            return;
        }

        Map<Integer, TrendPoint> points = new HashMap<>();
        for (TrendPoint p : stats.trend) {
            points.put(p.monthNumber, p);
        }

        String sql = """
            SELECT MONTH(order_date) AS month_number,
                   COALESCE(SUM(CASE
                       WHEN LOWER(COALESCE(status, '')) NOT IN ('cancelled', 'canceled')
                       THEN COALESCE(NULLIF(final_amount, 0), total_amount, 0)
                       ELSE 0
                   END), 0) AS profit_value,
                   COALESCE(SUM(CASE
                       WHEN LOWER(COALESCE(status, '')) IN ('cancelled', 'canceled')
                       THEN COALESCE(NULLIF(final_amount, 0), total_amount, 0)
                       ELSE 0
                   END), 0) AS loss_value
            FROM Orders
            GROUP BY MONTH(order_date)
            ORDER BY month_number
            """;
        try (Statement st = con.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                int month = rs.getInt("month_number");
                TrendPoint p = points.get(month);
                if (p != null) {
                    p.profit = rs.getDouble("profit_value");
                    p.loss = rs.getDouble("loss_value");
                }
            }
        }
    }

    private void fillEmptyTrend(DashboardStats stats) {
        stats.trend.clear();
        for (int i = 0; i < MONTHS.length; i++) {
            stats.trend.add(new TrendPoint(i + 1, MONTHS[i], 0, 0));
        }
    }

    private int intValue(Connection con, String sql) {
        try (Statement st = con.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (SQLException e) {
            return 0;
        }
    }

    private double doubleValue(Connection con, String sql) {
        try (Statement st = con.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getDouble(1) : 0;
        } catch (SQLException e) {
            return 0;
        }
    }

    private boolean tableExists(Connection con, String tableName) throws SQLException {
        String sql = """
            SELECT 1
            FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND LOWER(table_name) = LOWER(?)
            """;
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setString(1, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private boolean hasColumn(Connection con, String tableName, String columnName) throws SQLException {
        String sql = """
            SELECT 1
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND LOWER(table_name) = LOWER(?)
              AND LOWER(column_name) = LOWER(?)
            """;
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setString(1, tableName);
            ps.setString(2, columnName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public static class DashboardStats {
        public double revenue;
        public double profit;
        public double loss;
        public double discountLoss;
        public double canceledLoss;
        public int discountedPayments;
        public int totalOrders;
        public int totalCustomers;
        public int totalEmployees;
        public int totalProducts;
        public int lowStockCount;
        public int pendingApplications;
        public double revenueChange;
        public double ordersChange;
        public double customersChange;
        public double employeesChange;
        public double productsChange;
        public final List<TrendPoint> trend = new ArrayList<>();
        public List<NameValue> orderStatuses = Collections.emptyList();
        public List<NameValue> paymentStatuses = Collections.emptyList();
        public List<NameValue> topProducts = Collections.emptyList();
        public List<NameValue> lowStockItems = Collections.emptyList();
        public List<Activity> recentActivity = Collections.emptyList();
        public BestPerson bestCustomer = new BestPerson("No customer yet", "Total spent", 0, 0);
        public BestPerson bestEmployee = new BestPerson("No employee yet", "Team member", 0, 0);
    }

    public static class TrendPoint {
        public final int monthNumber;
        public final String month;
        public double profit;
        public double loss;

        TrendPoint(int monthNumber, String month, double profit, double loss) {
            this.monthNumber = monthNumber;
            this.month = month;
            this.profit = profit;
            this.loss = loss;
        }
    }

    public static class NameValue {
        public final String name;
        public final double value;
        public final double extra;

        NameValue(String name, double value, double extra) {
            this.name = name == null || name.isBlank() ? "Unknown" : name;
            this.value = value;
            this.extra = extra;
        }
    }

    public static class BestPerson {
        public final String name;
        public final String label;
        public final double amount;
        public final int count;

        BestPerson(String name, String label, double amount, int count) {
            this.name = name == null || name.isBlank() ? "Unknown" : name.trim();
            this.label = label;
            this.amount = amount;
            this.count = count;
        }
    }

    public static class Activity {
        public final String type;
        public final String title;
        public final String subtitle;
        public final LocalDateTime time;

        Activity(String type, String title, String subtitle, LocalDateTime time) {
            this.type = type;
            this.title = title == null ? "" : title;
            this.subtitle = subtitle == null ? "" : subtitle;
            this.time = time == null ? LocalDateTime.now() : time;
        }

        LocalDateTime sortableTime() {
            return time;
        }

        public String timeLabel() {
            return time.format(DateTimeFormatter.ofPattern("MMM dd, HH:mm"));
        }
    }
}

