package uz.pricemonitor.store;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;

/** SQLite connection URL and small JDBC helpers shared by the repositories. */
public final class Db {
    private Db() {}

    /**
     * WAL lets readers run while one writer commits; IMMEDIATE transactions take the write lock up front so two
     * transactions never deadlock on a read→write upgrade; busy_timeout makes a second writer wait instead of failing.
     */
    public static String url(Path dbFile) {
        return "jdbc:sqlite:" + dbFile.toAbsolutePath().toString().replace('\\', '/')
                + "?journal_mode=WAL&synchronous=NORMAL&foreign_keys=true&busy_timeout=10000&transaction_mode=IMMEDIATE";
    }

    /** sqlite-jdbc returns Integer or Long from getObject depending on magnitude; never cast it. */
    public static Long longOrNull(ResultSet rs, String col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    public static Integer intOrNull(ResultSet rs, String col) throws SQLException {
        int v = rs.getInt(col);
        return rs.wasNull() ? null : v;
    }

    /** Money is stored as TEXT; parse it exactly (getBigDecimal would also work, this keeps the contract explicit). */
    public static BigDecimal money(ResultSet rs, String col) throws SQLException {
        String s = rs.getString(col);
        return s == null ? null : new BigDecimal(s);
    }

    /** Value to bind for a money column: plain decimal string, never scientific notation, never a double. */
    public static String money(BigDecimal v) {
        return v == null ? null : v.toPlainString();
    }
}
