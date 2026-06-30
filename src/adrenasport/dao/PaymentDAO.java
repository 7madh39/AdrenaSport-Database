package adrenasport.dao;

import adrenasport.database.DBConnection;
import adrenasport.database.DatabaseSchema;
import adrenasport.model.PaymentRecord;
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

public class PaymentDAO {

    private static final String OPENING_DATE_KEY = "store_opening_date";

    public PaymentDAO() {
        DatabaseSchema.ensureCoreSchema();
        new ReportDAO();
        ensureOpeningDate();
        seedIfNeeded();
        syncOpeningDiscounts();
    }

    public List<PaymentRecord> findPayments(String searchType, String search,
                                            String sortField, String sortOrder,
                                            String startDate, String endDate) {
        syncOpeningDiscounts();
        List<PaymentRecord> rows = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
            SELECT p.payment_id,
                   p.order_id,
                   COALESCE(o.user_id, 0) AS customer_id,
                   COALESCE(o.customer_name_snapshot,
                            CONCAT(COALESCE(u.first_name, ''), ' ', COALESCE(u.last_name, '')),
                            'Customer') AS customer_name,
                   COALESCE(u.email, '') AS customer_email,
                   COALESCE(u.phone, '') AS customer_phone,
                   COALESCE(oi.product_name, pr.product_name, 'Product') AS product_name,
                   COALESCE(c.category_name,
                       CASE
                           WHEN LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%shoe%'
                                OR LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%air max%'
                                OR LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%ultraboost%'
                                OR LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%jordan%'
                                OR LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%force%' THEN 'Shoes'
                           WHEN LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%bag%' THEN 'Accessories'
                           WHEN LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%football%'
                                OR LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%racket%' THEN 'Equipment'
                           WHEN LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%shirt%'
                                OR LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%hoodie%'
                                OR LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%jacket%'
                                OR LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%leggings%'
                                OR LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%cap%' THEN 'Clothing'
                           ELSE 'General'
                       END) AS product_category,
                   COALESCE(b.brand_name,
                       CASE
                           WHEN LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%nike%' THEN 'Nike'
                           WHEN LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%adidas%' THEN 'Adidas'
                           WHEN LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%puma%' THEN 'Puma'
                           WHEN LOWER(COALESCE(oi.product_name, pr.product_name, '')) LIKE '%under armour%' THEN 'Under Armour'
                           ELSE 'AdrenaSport'
                       END) AS product_brand,
                   COALESCE(oi.quantity, 1) AS quantity,
                   COALESCE(oi.unit_price, p.amount) AS unit_price,
                   COALESCE(oi.subtotal, p.amount) AS line_total,
                   p.payment_method,
                   p.amount,
                   p.discount_amount,
                   p.final_amount,
                   p.payment_status,
                   p.payment_date,
                   o.order_date,
                   COALESCE(p.invoice_number, CONCAT('INV', p.payment_id)) AS invoice_number,
                   CASE WHEN p.discount_amount > 0 THEN TRUE ELSE FALSE END AS opening_discount_applied
            FROM Payments p
            LEFT JOIN Orders o ON o.order_id = p.order_id
            LEFT JOIN Users u ON u.user_id = o.user_id
            LEFT JOIN (
                SELECT oi.*
                FROM Order_Items oi
                JOIN (
                    SELECT order_id, MIN(order_item_id) AS order_item_id
                    FROM Order_Items
                    GROUP BY order_id
                ) first_item ON first_item.order_id = oi.order_id
                            AND first_item.order_item_id = oi.order_item_id
            ) oi ON oi.order_id = p.order_id
            LEFT JOIN Product_Variants pv ON pv.variant_id = oi.variant_id
            LEFT JOIN Products pr ON pr.product_id = pv.product_id
            LEFT JOIN Brands b ON b.brand_id = pr.brand_id
            LEFT JOIN Categories c ON c.category_id = pr.category_id
            WHERE 1 = 1
            """);

        if (hasText(search)) {
            String value = "%" + search.trim().toLowerCase() + "%";
            if ("Payment ID".equalsIgnoreCase(searchType)) {
                sql.append("""
                    AND (LOWER(CAST(p.payment_id AS CHAR)) LIKE ?
                         OR LOWER(CONCAT('pay', p.payment_id)) LIKE ?)
                    """);
                params.add(value);
                params.add(value);
            } else {
                sql.append("""
                    AND (LOWER(CAST(p.order_id AS CHAR)) LIKE ?
                         OR LOWER(CONCAT('ord', p.order_id)) LIKE ?
                         OR LOWER(CONCAT('ord', p.order_id + 1000)) LIKE ?)
                    """);
                params.add(value);
                params.add(value);
                params.add(value);
            }
        }

        LocalDate start = parseDate(startDate);
        LocalDate end = parseDate(endDate);
        if (start != null) {
            sql.append(" AND p.payment_date >= ? ");
            params.add(Timestamp.valueOf(start.atStartOfDay()));
        }
        if (end != null) {
            sql.append(" AND p.payment_date < ? ");
            params.add(Timestamp.valueOf(end.plusDays(1).atStartOfDay()));
        }

        sql.append(" ORDER BY ")
                .append(sortColumn(sortField))
                .append(" ")
                .append("Descending".equalsIgnoreCase(sortOrder) ? "DESC" : "ASC")
                .append(", p.payment_id DESC");

        try (Connection con = DBConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql.toString())) {

            if (con == null) {
                return rows;
            }

            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(readRow(rs));
                }
            }
        } catch (SQLException e) {
            System.out.println("Find payments error: " + e.getMessage());
        }

        return rows;
    }

    public boolean approvePayment(int paymentId) {
        String sql = "UPDATE Payments SET payment_status = 'Approved' WHERE payment_id = ?";
        try (Connection con = DBConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql)) {

            if (con == null) {
                return false;
            }

            ps.setInt(1, paymentId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.out.println("Approve payment error: " + e.getMessage());
            return false;
        }
    }

    public boolean deletePayment(int paymentId) {
        String sql = "DELETE FROM Payments WHERE payment_id = ?";
        try (Connection con = DBConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql)) {

            if (con == null) {
                return false;
            }

            ps.setInt(1, paymentId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.out.println("Delete payment error: " + e.getMessage());
            return false;
        }
    }

    public LocalDate getOpeningDate() {
        String sql = "SELECT setting_value FROM App_Settings WHERE setting_key = ?";
        try (Connection con = DBConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql)) {

            if (con == null) {
                return LocalDate.now();
            }

            ps.setString(1, OPENING_DATE_KEY);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Date.valueOf(rs.getString(1)).toLocalDate();
                }
            }
        } catch (SQLException | IllegalArgumentException e) {
            System.out.println("Read opening date error: " + e.getMessage());
        }

        return LocalDate.now().plusDays(13);
    }

    public boolean setOpeningDate(LocalDate openingDate) {
        String sql = """
            INSERT INTO App_Settings (setting_key, setting_value)
            VALUES (?, ?)
            ON DUPLICATE KEY UPDATE setting_value = VALUES(setting_value)
            """;
        try (Connection con = DBConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql)) {

            if (con == null) {
                return false;
            }

            ps.setString(1, OPENING_DATE_KEY);
            ps.setString(2, openingDate.toString());
            ps.executeUpdate();
            syncOpeningDiscounts();
            return true;
        } catch (SQLException e) {
            System.out.println("Set opening date error: " + e.getMessage());
            return false;
        }
    }

    private void ensureOpeningDate() {
        try (Connection con = DBConnection.getConnection()) {
            if (con == null || isSettingPresent(con, OPENING_DATE_KEY)) {
                return;
            }
            setSetting(con, OPENING_DATE_KEY, LocalDate.now().plusDays(13).toString());
        } catch (SQLException e) {
            System.out.println("Ensure opening date error: " + e.getMessage());
        }
    }

    private void seedIfNeeded() {
        try (Connection con = DBConnection.getConnection()) {
            if (con == null) {
                return;
            }
            if (isSettingEnabled(con, "payment_seed_done") && countPayments(con) > 0) {
                return;
            }

            LocalDate openingDate = getOpeningDate();
            List<Integer> orderIds = new ArrayList<>();
            List<Double> totals = new ArrayList<>();
            String orderSql = """
                SELECT o.order_id, COALESCE(o.final_amount, o.total_amount, 0) AS amount
                FROM Orders o
                ORDER BY o.order_id
                LIMIT 12
                """;
            try (PreparedStatement ps = con.prepareStatement(orderSql);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    orderIds.add(rs.getInt("order_id"));
                    totals.add(rs.getDouble("amount"));
                }
            }

            String[] methods = {"Credit Card", "PayPal", "Cash", "Credit Card", "PayPal", "Cash",
                "Credit Card", "PayPal", "Cash", "Credit Card", "PayPal", "Cash"};
            String[] statuses = {"Approved", "Pending", "Approved", "Cancelled", "Approved", "Pending",
                "Approved", "Cancelled", "Approved", "Pending", "Approved", "Approved"};

            String insert = """
                INSERT INTO Payments
                    (payment_id, order_id, amount, payment_method, payment_date, payment_status, invoice_number)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE payment_id = payment_id
                """;
            for (int i = 0; i < orderIds.size(); i++) {
                LocalDate day = i % 3 == 0 ? openingDate : openingDate.minusDays(i % 2 + 1);
                LocalDateTime paymentTime = day.atTime(10 + (i % 9), (i * 7) % 60);
                try (PreparedStatement ps = con.prepareStatement(insert)) {
                    int paymentId = 1001 + i;
                    ps.setInt(1, paymentId);
                    ps.setInt(2, orderIds.get(i));
                    ps.setDouble(3, totals.get(i));
                    ps.setString(4, methods[i % methods.length]);
                    ps.setTimestamp(5, Timestamp.valueOf(paymentTime));
                    ps.setString(6, statuses[i % statuses.length]);
                    ps.setString(7, "INV" + paymentId);
                    ps.executeUpdate();
                }
            }

            setSetting(con, "payment_seed_done", "true");
            syncOpeningDiscounts();
        } catch (SQLException e) {
            System.out.println("Seed payments error: " + e.getMessage());
        }
    }

    private void syncOpeningDiscounts() {
        LocalDate openingDate = getOpeningDate();
        String sql = """
            UPDATE Payments
            SET discount_amount = CASE
                    WHEN DATE(payment_date) = ? THEN ROUND(amount * 0.10, 2)
                    ELSE 0
                END,
                final_amount = CASE
                    WHEN DATE(payment_date) = ? THEN ROUND(amount * 0.90, 2)
                    ELSE amount
                END
            """;
        try (Connection con = DBConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql)) {

            if (con == null) {
                return;
            }

            ps.setDate(1, Date.valueOf(openingDate));
            ps.setDate(2, Date.valueOf(openingDate));
            ps.executeUpdate();
        } catch (SQLException e) {
            System.out.println("Sync opening discounts error: " + e.getMessage());
        }
    }

    private PaymentRecord readRow(ResultSet rs) throws SQLException {
        PaymentRecord row = new PaymentRecord();
        row.setPaymentId(rs.getInt("payment_id"));
        row.setOrderId(rs.getInt("order_id"));
        row.setCustomerId(rs.getInt("customer_id"));
        row.setCustomerName(rs.getString("customer_name"));
        row.setCustomerEmail(rs.getString("customer_email"));
        row.setCustomerPhone(rs.getString("customer_phone"));
        row.setProductName(rs.getString("product_name"));
        row.setProductCategory(rs.getString("product_category"));
        row.setProductBrand(rs.getString("product_brand"));
        row.setQuantity(rs.getInt("quantity"));
        row.setUnitPrice(rs.getDouble("unit_price"));
        row.setLineTotal(rs.getDouble("line_total"));
        row.setPaymentMethod(rs.getString("payment_method"));
        row.setAmount(rs.getDouble("amount"));
        row.setDiscountAmount(rs.getDouble("discount_amount"));
        row.setFinalAmount(rs.getDouble("final_amount"));
        row.setPaymentStatus(rs.getString("payment_status"));
        Timestamp ts = rs.getTimestamp("payment_date");
        row.setPaymentDate(ts == null ? "" : String.valueOf(ts).substring(0, 16));
        Timestamp orderTs = rs.getTimestamp("order_date");
        row.setOrderDate(orderTs == null ? "" : String.valueOf(orderTs).substring(0, 10));
        row.setInvoiceNumber(rs.getString("invoice_number"));
        row.setOpeningDiscountApplied(rs.getBoolean("opening_discount_applied"));
        return row;
    }

    private String sortColumn(String sortField) {
        if ("Payment ID".equalsIgnoreCase(sortField)) {
            return "p.payment_id";
        }
        if ("Date".equalsIgnoreCase(sortField)) {
            return "p.payment_date";
        }
        if ("Payment Method".equalsIgnoreCase(sortField)) {
            return "p.payment_method";
        }
        if ("Status".equalsIgnoreCase(sortField)) {
            return "p.payment_status";
        }
        if ("Order ID".equalsIgnoreCase(sortField)) {
            return "p.order_id";
        }
        return "p.final_amount";
    }

    private int countPayments(Connection con) throws SQLException {
        try (Statement st = con.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM Payments")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private boolean isSettingPresent(Connection con, String key) throws SQLException {
        String sql = "SELECT 1 FROM App_Settings WHERE setting_key = ?";
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setString(1, key);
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

