package adrenasport.dao;

import adrenasport.database.DBConnection;
import adrenasport.database.DatabaseSchema;
import adrenasport.model.ProductRecord;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

public class ProductDAO {

    private String lastErrorMessage;

    public ProductDAO() {
        DatabaseSchema.ensureCoreSchema();
        createTablesIfNeeded();
        seedIfEmpty();
    }

    public String getLastErrorMessage() {
        return lastErrorMessage;
    }

    public List<ProductRecord> findProducts(String search, String productName, String brand, String category,
                                            Double minPrice, Double maxPrice, String sortBy, String direction) {
        clearLastError();
        List<ProductRecord> products = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
            SELECT p.product_id, COALESCE(v.variant_id, 0) AS variant_id,
                   p.product_name, COALESCE(v.price, 0) AS price,
                   COALESCE(b.brand_name, '') AS brand,
                   COALESCE(v.stock_quantity, 0) AS quantity,
                   COALESCE(c.category_name, '') AS category,
                   COALESCE(p.description, '') AS description
            FROM Products p
            LEFT JOIN Product_Variants v ON v.product_id = p.product_id
            LEFT JOIN Brands b ON b.brand_id = p.brand_id
            LEFT JOIN Categories c ON c.category_id = p.category_id
            WHERE 1 = 1
            """);

        if (hasText(search)) {
            sql.append("""
                AND (LOWER(p.product_name) LIKE ?
                     OR LOWER(COALESCE(b.brand_name, '')) LIKE ?
                     OR LOWER(COALESCE(c.category_name, '')) LIKE ?
                     OR LOWER(COALESCE(p.description, '')) LIKE ?)
                """);
            String value = "%" + search.toLowerCase() + "%";
            params.add(value);
            params.add(value);
            params.add(value);
            params.add(value);
        }

        if (hasText(productName)) {
            sql.append(" AND LOWER(p.product_name) LIKE ? ");
            params.add("%" + productName.toLowerCase() + "%");
        }

        if (hasText(brand) && !"All Brands".equalsIgnoreCase(brand)) {
            sql.append(" AND b.brand_name = ? ");
            params.add(brand);
        }

        if (hasText(category) && !"All Categories".equalsIgnoreCase(category)) {
            sql.append(" AND c.category_name = ? ");
            params.add(category);
        }

        if (minPrice != null) {
            sql.append(" AND COALESCE(v.price, 0) >= ? ");
            params.add(minPrice);
        }

        if (maxPrice != null) {
            sql.append(" AND COALESCE(v.price, 0) <= ? ");
            params.add(maxPrice);
        }

        sql.append(" ORDER BY ").append(sortColumn(sortBy)).append(" ");
        sql.append("Descending".equalsIgnoreCase(direction) ? "DESC" : "ASC");

        try (Connection con = DBConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql.toString())) {

            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    products.add(readProduct(rs));
                }
            }
        } catch (SQLException e) {
            setDatabaseError("loading products", e);
        }

        return products;
    }

    public boolean addProduct(ProductRecord product) {
        clearLastError();
        String productSql = """
            INSERT INTO Products (product_name, description, category_id, brand_id)
            VALUES (?, ?, ?, ?)
            """;

        try (Connection con = DBConnection.getConnection()) {
            con.setAutoCommit(false);
            int brandId = ensureBrand(con, product.getBrand());
            int categoryId = ensureCategory(con, product.getCategory());
            int productId;

            try (PreparedStatement ps = con.prepareStatement(productSql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, product.getProductName());
                ps.setString(2, product.getDescription());
                ps.setInt(3, categoryId);
                ps.setInt(4, brandId);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (!keys.next()) {
                        con.rollback();
                        lastErrorMessage = "Database did not return the new product id.";
                        return false;
                    }
                    productId = keys.getInt(1);
                }
            }

            product.setProductId(productId);
            insertVariant(con, product);
            con.commit();
            return true;
        } catch (SQLException e) {
            setDatabaseError("adding product", e);
            return false;
        }
    }

    public boolean updateProduct(ProductRecord product) {
        clearLastError();
        String productSql = """
            UPDATE Products
            SET product_name = ?, description = ?, category_id = ?, brand_id = ?
            WHERE product_id = ?
            """;
        String variantSql = """
            UPDATE Product_Variants
            SET price = ?, stock_quantity = ?
            WHERE variant_id = ?
            """;

        try (Connection con = DBConnection.getConnection()) {
            con.setAutoCommit(false);
            int brandId = ensureBrand(con, product.getBrand());
            int categoryId = ensureCategory(con, product.getCategory());

            try (PreparedStatement ps = con.prepareStatement(productSql)) {
                ps.setString(1, product.getProductName());
                ps.setString(2, product.getDescription());
                ps.setInt(3, categoryId);
                ps.setInt(4, brandId);
                ps.setInt(5, product.getProductId());
                ps.executeUpdate();
            }

            if (product.getVariantId() > 0) {
                try (PreparedStatement ps = con.prepareStatement(variantSql)) {
                    ps.setDouble(1, product.getPrice());
                    ps.setInt(2, product.getQuantity());
                    ps.setInt(3, product.getVariantId());
                    ps.executeUpdate();
                }
            } else {
                insertVariant(con, product);
            }

            con.commit();
            return true;
        } catch (SQLException e) {
            setDatabaseError("updating product", e);
            return false;
        }
    }

    public boolean deleteProduct(int productId) {
        clearLastError();
        try (Connection con = DBConnection.getConnection()) {
            con.setAutoCommit(false);
            try (PreparedStatement ps = con.prepareStatement("DELETE FROM Product_Variants WHERE product_id = ?")) {
                ps.setInt(1, productId);
                ps.executeUpdate();
            }

            try (PreparedStatement ps = con.prepareStatement("DELETE FROM Products WHERE product_id = ?")) {
                ps.setInt(1, productId);
                boolean deleted = ps.executeUpdate() > 0;
                con.commit();
                return deleted;
            }
        } catch (SQLException e) {
            setDatabaseError("deleting product", e);
            return false;
        }
    }

    public boolean deleteAllProducts() {
        clearLastError();
        try (Connection con = DBConnection.getConnection()) {
            con.setAutoCommit(false);
            try (Statement st = con.createStatement()) {
                st.executeUpdate("DELETE FROM Product_Variants");
                st.executeUpdate("DELETE FROM Products");
            }
            setSeedDisabled(con, true);
            con.commit();
            return true;
        } catch (SQLException e) {
            setDatabaseError("deleting all products", e);
            return false;
        }
    }

    public List<String> findBrands() {
        return findNames("Brands", "brand_name");
    }

    public List<String> findCategories() {
        return findNames("Categories", "category_name");
    }

    private void createTablesIfNeeded() {
        DatabaseSchema.ensureCoreSchema();
        clearLastError();
    }

    private void seedIfEmpty() {
        String countSql = "SELECT COUNT(*) FROM Products";
        try (Connection con = DBConnection.getConnection();
             Statement st = con.createStatement();
             ResultSet rs = st.executeQuery(countSql)) {

            if (rs.next() && rs.getInt(1) > 0) {
                return;
            }
            if (isSeedDisabled(con)) {
                return;
            }
        } catch (SQLException e) {
            setDatabaseError("checking product seed data", e);
            return;
        }

        Object[][] demo = {
            {"T-Shirt", 120.0, "Nike", 31, "Clothing", "High performance basketball shoes"},
            {"Basketball Shoe", 150.0, "Adidas", 30, "Shoes", "Professional football shoes"},
            {"Football Shoe", 130.0, "Puma", 40, "Shoes", "Breathable sports t-shirt"},
            {"Sports T-Shirt", 35.0, "Nike", 100, "Clothing", "Comfortable training pants"},
            {"Training Pant", 45.0, "Adidas", 80, "Clothing", "Professional football"},
            {"Football", 80.0, "Adidas", 90, "Equipment", "Lightweight tennis racket"},
            {"Tennis Racket", 120.0, "Wilson", 25, "Equipment", "Comfortable running shoes"},
            {"Running Shoe", 110.0, "Nike", 15, "Shoes", "High Quality"},
            {"Tennis T-Shirt", 25.0, "Under Armour", 41, "Clothing", "Official size basketball"},
            {"Running T-Shirt", 40.0, "Spalding", 68, "Clothing", "Large sports bag"},
            {"Sports Bag", 55.0, "Nike", 42, "Accessories", "Warm sports hoodie"},
            {"Hoodie", 60.0, "Under Armour", 55, "Clothing", "Warm sports hoodie"}
        };

        for (Object[] row : demo) {
            ProductRecord product = new ProductRecord();
            product.setProductName(String.valueOf(row[0]));
            product.setPrice(((Number) row[1]).doubleValue());
            product.setBrand(String.valueOf(row[2]));
            product.setQuantity(((Number) row[3]).intValue());
            product.setCategory(String.valueOf(row[4]));
            product.setDescription(String.valueOf(row[5]));
            addProduct(product);
        }
    }

    private boolean isSeedDisabled(Connection con) throws SQLException {
        String sql = "SELECT setting_value FROM App_Settings WHERE setting_key = 'product_seed_disabled'";
        try (PreparedStatement ps = con.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            return rs.next() && "true".equalsIgnoreCase(rs.getString(1));
        }
    }

    private void setSeedDisabled(Connection con, boolean disabled) throws SQLException {
        String sql = """
            INSERT INTO App_Settings (setting_key, setting_value)
            VALUES ('product_seed_disabled', ?)
            ON DUPLICATE KEY UPDATE setting_value = VALUES(setting_value)
            """;
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setString(1, String.valueOf(disabled));
            ps.executeUpdate();
        }
    }

    private void insertVariant(Connection con, ProductRecord product) throws SQLException {
        String sql = """
            INSERT INTO Product_Variants (product_id, sku, price, stock_quantity, color, size)
            VALUES (?, ?, ?, ?, 'Default', 'Standard')
            """;
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setInt(1, product.getProductId());
            ps.setString(2, "AS-" + product.getProductId() + "-" + System.currentTimeMillis());
            ps.setDouble(3, product.getPrice());
            ps.setInt(4, product.getQuantity());
            ps.executeUpdate();
        }
    }

    private int ensureBrand(Connection con, String brand) throws SQLException {
        return ensureLookup(con, "Brands", "brand_id", "brand_name", hasText(brand) ? brand : "Generic");
    }

    private int ensureCategory(Connection con, String category) throws SQLException {
        return ensureLookup(con, "Categories", "category_id", "category_name", hasText(category) ? category : "General");
    }

    private int ensureLookup(Connection con, String table, String idColumn, String nameColumn, String name) throws SQLException {
        String select = "SELECT " + idColumn + " FROM " + table + " WHERE LOWER(" + nameColumn + ") = LOWER(?)";
        try (PreparedStatement ps = con.prepareStatement(select)) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1);
                }
            }
        }

        String insert = "INSERT INTO " + table + " (" + nameColumn + ", description) VALUES (?, ?)";
        try (PreparedStatement ps = con.prepareStatement(insert, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, name);
            ps.setString(2, name + " items");
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getInt(1);
                }
            }
        }

        throw new SQLException("Could not resolve lookup value: " + table + "." + name);
    }

    private List<String> findNames(String table, String column) {
        clearLastError();
        List<String> names = new ArrayList<>();
        String sql = "SELECT " + column + " FROM " + table + " ORDER BY " + column;

        try (Connection con = DBConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {

            while (rs.next()) {
                names.add(rs.getString(1));
            }
        } catch (SQLException e) {
            setDatabaseError("loading " + table + " names", e);
        }

        return names;
    }

    private ProductRecord readProduct(ResultSet rs) throws SQLException {
        ProductRecord product = new ProductRecord();
        product.setProductId(rs.getInt("product_id"));
        product.setVariantId(rs.getInt("variant_id"));
        product.setProductName(rs.getString("product_name"));
        product.setPrice(rs.getDouble("price"));
        product.setBrand(rs.getString("brand"));
        product.setQuantity(rs.getInt("quantity"));
        product.setCategory(rs.getString("category"));
        product.setDescription(rs.getString("description"));
        return product;
    }

    private String sortColumn(String sortBy) {
        if ("Product Name".equalsIgnoreCase(sortBy)) {
            return "p.product_name";
        }
        if ("Price".equalsIgnoreCase(sortBy)) {
            return "COALESCE(v.price, 0)";
        }
        if ("Brand".equalsIgnoreCase(sortBy)) {
            return "b.brand_name";
        }
        if ("Quantity".equalsIgnoreCase(sortBy)) {
            return "COALESCE(v.stock_quantity, 0)";
        }
        if ("Category".equalsIgnoreCase(sortBy)) {
            return "c.category_name";
        }
        return "p.product_id";
    }

    private void setDatabaseError(String action, SQLException e) {
        lastErrorMessage = "Database error while " + action + ": " + e.getMessage();
        System.out.println(lastErrorMessage);
    }

    private void clearLastError() {
        lastErrorMessage = null;
    }

    private boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }
}
