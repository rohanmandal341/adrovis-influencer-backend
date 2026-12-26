package com.adrovis.influencer.maintenance;

import java.time.Instant;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** The site-wide maintenance switch, kept in one row of public.site_status. */
@Service
public class SiteStatus {

    private static final Logger log = LoggerFactory.getLogger(SiteStatus.class);
    private static final long FRESH_NANOS = 5_000_000_000L;
    private static final State LIVE = new State(false, "", null, null);

    private final JdbcTemplate jdbc;
    private State state = LIVE;
    private long readAt;
    private boolean read;

    public SiteStatus(@Qualifier("primaryDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /** Reads the database at most every five seconds. When it cannot be read, the last known state stays in force. */
    public synchronized State current() {
        if (!read || System.nanoTime() - readAt > FRESH_NANOS) {
            read = true;
            readAt = System.nanoTime();
            try {
                state = load();
            } catch (DataAccessException exception) {
                log.warn("Site status not read, keeping maintenance={}: {}", state.maintenance(),
                        exception.getClass().getSimpleName());
            }
        }
        return state;
    }

    public synchronized State change(boolean maintenance, String message, String by) {
        jdbc.update("INSERT INTO public.site_status(id, maintenance, message, updated_by, updated_at) "
                + "VALUES (true, ?, ?, ?, now()) ON CONFLICT (id) DO UPDATE SET maintenance = EXCLUDED.maintenance, "
                + "message = EXCLUDED.message, updated_by = EXCLUDED.updated_by, updated_at = now()", maintenance, message, by);
        state = load();
        read = true;
        readAt = System.nanoTime();
        log.info("Maintenance mode set to {}", maintenance);
        return state;
    }

    private State load() {
        return jdbc.query("SELECT maintenance, message, updated_by, updated_at FROM public.site_status",
                rows -> rows.next() ? new State(rows.getBoolean(1), rows.getString(2), rows.getString(3),
                        rows.getTimestamp(4).toInstant()) : LIVE);
    }

    public record State(boolean maintenance, String message, String updatedBy, Instant updatedAt) { }
}
