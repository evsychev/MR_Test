package org.example.banner;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A single profile and coordinate system within the application's local SQLite database. */
final class BannerStore implements AutoCloseable {
    private final Connection connection;
    private final String userId;
    private final String spaceId;

    record Entry(String id, String payload, double x, double y, double z,
                 double qx, double qy, double qz, double qw, float width) {}
    record Located(String tile, Entry entry) {}

    BannerStore(Path database, String userId, String spaceId) throws SQLException {
        if (userId == null || userId.isBlank() || spaceId == null || spaceId.isBlank()) {
            throw new IllegalArgumentException("Expected a profile and coordinate system");
        }
        this.userId = userId;
        this.spaceId = spaceId;
        connection = DriverManager.getConnection("jdbc:sqlite:" + database.toAbsolutePath());
        try (var sql = connection.createStatement()) {
            sql.execute("""
                    CREATE TABLE IF NOT EXISTS qr_banners (
                        user_id TEXT NOT NULL, space_id TEXT NOT NULL, tile TEXT NOT NULL,
                        id TEXT NOT NULL, payload TEXT NOT NULL,
                        x REAL NOT NULL, y REAL NOT NULL, z REAL NOT NULL,
                        qx REAL NOT NULL, qy REAL NOT NULL, qz REAL NOT NULL, qw REAL NOT NULL,
                        width REAL NOT NULL CHECK(width > 0),
                        PRIMARY KEY(user_id, space_id, tile, id))
                    """);
        } catch (SQLException failure) {
            connection.close();
            throw failure;
        }
    }

    void put(String tile, Entry entry) throws SQLException {
        try (var sql = connection.prepareStatement("""
                INSERT INTO qr_banners(user_id,space_id,tile,id,payload,x,y,z,qx,qy,qz,qw,width)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(user_id,space_id,tile,id) DO NOTHING
                """)) {
            sql.setString(1, userId);
            sql.setString(2, spaceId);
            sql.setString(3, tile);
            sql.setString(4, entry.id());
            sql.setString(5, entry.payload());
            sql.setDouble(6, entry.x());
            sql.setDouble(7, entry.y());
            sql.setDouble(8, entry.z());
            sql.setDouble(9, entry.qx());
            sql.setDouble(10, entry.qy());
            sql.setDouble(11, entry.qz());
            sql.setDouble(12, entry.qw());
            sql.setFloat(13, entry.width());
            sql.executeUpdate();
        }
    }

    List<Located> nearby(List<String> tiles) throws SQLException {
        var result = new ArrayList<Located>();
        for (int start = 0; start < tiles.size(); start += 256) {
            var batch = tiles.subList(start, Math.min(tiles.size(), start + 256));
            String slots = String.join(",", Collections.nCopies(batch.size(), "?"));
            try (var sql = connection.prepareStatement("SELECT tile,id,payload,x,y,z,qx,qy,qz,qw,width FROM qr_banners"
                    + " WHERE user_id=? AND space_id=? AND tile IN (" + slots + ")")) {
                sql.setString(1, userId);
                sql.setString(2, spaceId);
                for (int i = 0; i < batch.size(); i++) sql.setString(3 + i, batch.get(i));
                try (var rows = sql.executeQuery()) {
                    while (rows.next()) result.add(new Located(rows.getString(1), new Entry(rows.getString(2),
                            rows.getString(3), rows.getDouble(4), rows.getDouble(5), rows.getDouble(6),
                            rows.getDouble(7), rows.getDouble(8), rows.getDouble(9), rows.getDouble(10), rows.getFloat(11))));
                }
            }
        }
        return result;
    }

    List<BannerLibrary.Saved> listSaved() throws SQLException {
        var result = new ArrayList<BannerLibrary.Saved>();
        try (var sql = connection.prepareStatement("""
                SELECT space_id,tile,id,payload,x,y,z FROM qr_banners WHERE user_id=?
                ORDER BY space_id,tile,payload,id
                """)) {
            sql.setString(1, userId);
            try (var rows = sql.executeQuery()) {
                while (rows.next()) result.add(new BannerLibrary.Saved(rows.getString(1),
                        rows.getString(2), rows.getString(3), rows.getString(4),
                        rows.getDouble(5), rows.getDouble(6), rows.getDouble(7)));
            }
        }
        return List.copyOf(result);
    }

    void deleteOne(BannerLibrary.Saved banner) throws SQLException {
        try (var sql = connection.prepareStatement(
                "DELETE FROM qr_banners WHERE user_id=? AND space_id=? AND tile=? AND id=?")) {
            sql.setString(1, userId);
            sql.setString(2, banner.space());
            sql.setString(3, banner.tile());
            sql.setString(4, banner.id());
            sql.executeUpdate();
        }
    }

    void deleteAll() throws SQLException {
        try (var sql = connection.prepareStatement("DELETE FROM qr_banners WHERE user_id=?")) {
            sql.setString(1, userId);
            sql.executeUpdate();
        }
    }

    @Override public void close() throws SQLException { connection.close(); }
}
