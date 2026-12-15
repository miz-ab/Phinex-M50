import java.sql.*;
public class InspectLegacyDb {
    public static void main(String[] args) throws Exception {
        try (Connection connection = DriverManager.getConnection(args[0], "sa", "")) {
            for (String table : new String[]{"receive_session", "receive_frame", "inbox_message", "outbound_order", "delivery_job", "delivery_attempt"}) {
                try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
                    rows.next(); System.out.println(table + ": " + rows.getLong(1));
                }
            }
        }
    }
}
