package com.oneshop.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/** Small operational journal, not a catalog entity or a background deletion worker. */
@Repository
public class ImageCleanupRepository {
    public record Task(UUID id, String publicId) { }
    private final JdbcTemplate jdbc;

    public ImageCleanupRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public UUID enqueue(String publicId) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into image_cleanup_tasks(task_id,public_id) values(?,?)", id.toString(), publicId);
        return id;
    }

    public Task lock(UUID id) {
        return jdbc.query("select task_id,public_id from image_cleanup_tasks where task_id=? for update",
                (rs, n) -> new Task(UUID.fromString(rs.getString(1)), rs.getString(2)), id.toString())
                .stream().findFirst().orElse(null);
    }

    /** InnoDB next-key locking at REPEATABLE READ protects the absence of references until the external delete finishes, including shared files. */
    public boolean isReferenced(String publicId) {
        for (String query : List.of(
                "select 1 from brands where logo_public_id=? limit 1 for update",
                "select 1 from categories where image_public_id=? limit 1 for update",
                "select 1 from product_images where public_id=? limit 1 for update")) {
            if (!jdbc.queryForList(query, Integer.class, publicId).isEmpty()) return true;
        }
        return false;
    }

    public void complete(UUID id) { jdbc.update("delete from image_cleanup_tasks where task_id=?", id.toString()); }

    public void failed(UUID id, String reason) {
        jdbc.update("update image_cleanup_tasks set attempts=attempts+1,last_error=? where task_id=?",
                reason.length() > 500 ? reason.substring(0, 500) : reason, id.toString());
    }

    public List<UUID> pending(int limit) {
        return jdbc.query("select task_id from image_cleanup_tasks order by created_at,task_id limit ?",
                (rs, n) -> UUID.fromString(rs.getString(1)), limit);
    }
}
