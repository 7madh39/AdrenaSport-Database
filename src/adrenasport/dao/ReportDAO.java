package adrenasport.dao;

import adrenasport.database.DBConnection;
import adrenasport.database.DatabaseSchema;
import adrenasport.model.OrderReportRecord;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

public class ReportDAO {

    public ReportDAO() {
        DatabaseSchema.ensureCoreSchema();
        seedIfNeeded();
    }

    public List<OrderReportRecord> findOrderReport(String startDate, String endDate,
                                                   String status, String search) {
        List<OrderReportRecord> rows = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
            SELECT o.order_id,
                   COALESCE(o.customer_name_snapshot,
                            CONCAT(COALESCE(u.first_name, ''), ' ', COALESCE(u.last_name, '')),
                            'Customer') AS customer_name,
                   COALESCE(oi.product_name, 'Product') AS product_name,
                   COALESCE(oi.quantity, 0) AS quantity,
                   COALESCE(oi.unit_price, 0) AS price,
                   COALESCE(oi.subtotal, o.total_amount, 0) AS total,
                   COALESCE(o.status, 'Pending') AS status,
                   o.order_date
            FROM Orders o
            LEFT JOIN Users u ON u.user_id = o.user_id
            LEFT JOIN Order_Items oi ON oi.order_id = o.order_id
            WHERE 1 = 1
            """);

        LocalDate start = parseDate(startDate);
        LocalDate end = parseDate(endDate);
        if (start != null) {
            sql.append(" AND o.order_date >= ? ");
            params.add(Timestamp.valueOf(start.atStartOfDay()));
        }
        if (end != null) {
            sql.append(" AND o.order_date < ? ");
            params.add(Timestamp.valueOf(end.plusDays(1).atStartOfDay()));
        }
        if (hasText(status) && !"All Status".equalsIgnoreCase(status)) {
            sql.append(" AND o.status = ? ");
            params.add(status);
        }
        if (hasText(search)) {
            sql.append("""
                AND (CAST(o.order_id AS CHAR) LIKE ?
                     OR LOWER(COALESCE(o.customer_name_snapshot,
                              CONCAT(COALESCE(u.first_name, ''), ' ', COALESCE(u.last_name, '')), '')) LIKE ?)
                """);
            params.add("%" + search.trim() + "%");
            params.add("%" + search.trim().toLowerCase() + "%");
        }

        sql.append(" ORDER BY o.order_date DESC, o.order_id DESC ");

        try (Connection con = DBConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql.toString())) {

            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(readRow(rs));
                }
            }
        } catch (SQLException e) {
            System.out.println("Find report error: " + e.getMessage());
        }

        return rows;
    }

    public int countOrders(String startDate, String endDate, String status, String search) {
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
            SELECT COUNT(DISTINCT o.order_id)
            FROM Orders o
            LEFT JOIN Users u ON u.user_id = o.user_id
            WHERE 1 = 1
            """);

        LocalDate start = parseDate(startDate);
        LocalDate end = parseDate(endDate);
        if (start != null) {
            sql.append(" AND o.order_date >= ? ");
            params.add(Timestamp.valueOf(start.atStartOfDay()));
        }
        if (end != null) {
            sql.append(" AND o.order_date < ? ");
            params.add(Timestamp.valueOf(end.plusDays(1).atStartOfDay()));
        }
        if (hasText(status) && !"All Status".equalsIgnoreCase(status)) {
            sql.append(" AND o.status = ? ");
            params.add(status);
        }
        if (hasText(search)) {
            sql.append("""
                AND (CAST(o.order_id AS CHAR) LIKE ?
                     OR LOWER(COALESCE(o.customer_name_snapshot,
                              CONCAT(COALESCE(u.first_name, ''), ' ', COALESCE(u.last_name, '')), '')) LIKE ?)
                """);
            params.add("%" + search.trim() + "%");
            params.add("%" + search.trim().toLowerCase() + "%");
        }

        try (Connection con = DBConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql.toString())) {

            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }

            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            System.out.println("Count report orders error: " + e.getMessage());
            return 0;
        }
    }

    private void seedIfNeeded() {
        try (Connection con = DBConnection.getConnection()) {
            if (isSettingEnabled(con, "report_seed_done")) {
                return;
            }

            Object[][] demo = {
                {"Ahmed", "Hassan", "ahmed.report@gmail.com", "Nike Air Max 270", 2, 120.0, "Completed", "2025-12-10 10:30:00"},
                {"Sara", "Ali", "sara.report@gmail.com", "Adidas Ultraboost 22", 1, 180.0, "Pending", "2025-12-10 11:15:00"},
                {"Mohamed", "Farouk", "mohamed.report@gmail.com", "Puma RS-X", 1, 110.0, "Completed", "2025-12-10 12:05:00"},
                {"Omar", "Khaled", "omar.report@gmail.com", "Under Armour Hoodie", 2, 55.0, "Cancelled", "2025-12-10 13:20:00"},
                {"Laila", "Mahmoud", "laila.report@gmail.com", "Nike Sports T-Shirt", 3, 25.0, "Completed", "2025-12-10 14:45:00"},
                {"Youssef", "Ahmed", "youssef.report@gmail.com", "Adidas Football", 1, 40.0, "Pending", "2025-12-10 15:30:00"},
                {"Menna", "Samir", "menna.report@gmail.com", "Puma Leggings", 1, 35.0, "Completed", "2025-12-10 16:10:00"},
                {"Hassan", "Mostafa", "hassan.report@gmail.com", "Nike Air Jordan 1", 1, 150.0, "Cancelled", "2025-12-10 17:25:00"},
                {"Nada", "Essam", "nada.report@gmail.com", "Adidas Cap", 2, 15.0, "Completed", "2025-12-10 18:15:00"},
                {"Kareem", "Adel", "kareem.report@gmail.com", "Under Armour Bag", 1, 60.0, "Pending", "2025-12-10 19:40:00"},
                {"Amr", "Wagdy", "amr.report@gmail.com", "Puma Jacket", 1, 85.0, "Completed", "2025-12-10 20:05:00"},
                {"Rania", "Tarek", "rania.report@gmail.com", "Nike Air Force 1", 1, 130.0, "Completed", "2025-12-10 21:10:00"}
            };

            for (Object[] row : demo) {
                int userId = ensureCustomer(con, String.valueOf(row[0]), String.valueOf(row[1]), String.valueOf(row[2]));
                insertOrder(con, userId, String.valueOf(row[0]) + " " + row[1],
                        String.valueOf(row[3]), ((Number) row[4]).intValue(),
                        ((Number) row[5]).doubleValue(), String.valueOf(row[6]),
                        String.valueOf(row[7]));
            }

            setSetting(con, "report_seed_done", "true");
        } catch (SQLException e) {
            System.out.println("Seed report error: " + e.getMessage());
        }
    }

    private int ensureCustomer(Connection con, String firstName, String lastName, String email) throws SQLException {
        String select = "SELECT user_id FROM Users WHERE LOWER(email) = LOWER(?)";
        try (PreparedStatement ps = con.prepareStatement(select)) {
            ps.setString(1, email);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1);
                }
            }
        }

        String insert = hasColumn(con, "users", "status")
                ? """
                  INSERT INTO Users
                      (first_name, last_name, email, password, phone, role, gender, birth_date, balance, status)
                  VALUES (?, ?, ?, '1234', '0590000000', 'Customer', 'Other', '2000-01-01', 0, 'active')
                  """
                : """
                  INSERT INTO Users
                      (first_name, last_name, email, password, phone, role, gender, birth_date, balance)
                  VALUES (?, ?, ?, '1234', '0590000000', 'Customer', 'Other', '2000-01-01', 0)
                  """;
        try (PreparedStatement ps = con.prepareStatement(insert, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, firstName);
            ps.setString(2, lastName);
            ps.setString(3, email);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getInt(1);
                }
            }
        }

        throw new SQLException("Could not create report customer: " + email);
    }

    private void insertOrder(Connection con, int userId, String customerName, String productName,
                             int quantity, double price, String status, String orderDate) throws SQLException {
        double total = quantity * price;
        String orderSql = """
            INSERT INTO Orders
                (user_id, customer_name_snapshot, order_date, total_amount, final_amount, status)
            VALUES (?, ?, ?, ?, ?, ?)
            """;
        int orderId;
        try (PreparedStatement ps = con.prepareStatement(orderSql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, userId);
            ps.setString(2, customerName);
            ps.setTimestamp(3, Timestamp.valueOf(LocalDateTime.parse(orderDate.replace(" ", "T"))));
            ps.setDouble(4, total);
            ps.setDouble(5, total);
            ps.setString(6, status);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new SQLException("Could not create order");
                }
                orderId = keys.getInt(1);
            }
        }

        String itemSql = """
            INSERT INTO Order_Items
                (order_id, product_name, quantity, unit_price, subtotal)
            VALUES (?, ?, ?, ?, ?)
            """;
        try (PreparedStatement ps = con.prepareStatement(itemSql)) {
            ps.setInt(1, orderId);
            ps.setString(2, productName);
            ps.setInt(3, quantity);
            ps.setDouble(4, price);
            ps.setDouble(5, total);
            ps.executeUpdate();
        }
    }

    private OrderReportRecord readRow(ResultSet rs) throws SQLException {
        OrderReportRecord row = new OrderReportRecord();
        row.setOrderId(rs.getInt("order_id"));
        row.setCustomerName(rs.getString("customer_name"));
        row.setProductName(rs.getString("product_name"));
        row.setQuantity(rs.getInt("quantity"));
        row.setPrice(rs.getDouble("price"));
        row.setTotal(rs.getDouble("total"));
        row.setStatus(rs.getString("status"));
        Timestamp ts = rs.getTimestamp("order_date");
        row.setOrderDate(ts == null ? "" : String.valueOf(ts).substring(0, 16));
        return row;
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

    private boolean isSettingEnabled(Connection con, String key) throws SQLException {
        String sql = "SELECT setting_value FROM App_Settings WHERE setting_key = ?";
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && "true".equalsIgnoreCase(rs.getString(1));
            }
        }
    }

    private void setSetting(Connection con, String key, String value) throws SQLException {
        String sql = """
            INSERT INTO App_Settings (setting_key, setting_value)
            VALUES (?, ?)
            ON DUPLICATE KEY UPDATE setting_value = VALUES(setting_value)
            """;
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    private LocalDate parseDate(String value) {
        if (!hasText(value)) {
            return null;
        }
        try {
            return Date.valueOf(value.trim()).toLocalDate();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }
}

