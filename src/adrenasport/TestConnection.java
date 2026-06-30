package adrenasport;

import adrenasport.database.DBConnection;
import adrenasport.database.DatabaseSchema;

public class TestConnection {

    public static void main(String[] args) {

        DatabaseSchema.ensureCoreSchema();
        String role = DBConnection.login("admin@gmail.com", "1234");

        if (role != null) {
            System.out.println("Login Success! Role: " + role);
        } else {
            System.out.println("Login Failed!");
        }
    }
}
