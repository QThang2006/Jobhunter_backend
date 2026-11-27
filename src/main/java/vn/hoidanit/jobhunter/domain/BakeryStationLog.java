package vn.hoidanit.jobhunter.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Bảng lưu nhật ký hoạt động của các máy trạm P2P tại xưởng bánh trên PostgreSQL (Supabase).
 */
@Entity
@Table(name = "bakery_station_logs")
@Getter
@Setter
public class BakeryStationLog {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String trackerHost;
    private Long companyId;
    private String companyName;
    private String eventType; // TRACKER_START | ONLINE | OFFLINE | SHARE_FILE | TIMEOUT | ADMIN_DIRECTIVE

    @Column(columnDefinition = "TEXT")
    private String detail;

    private Integer activeStationCount;
    private Integer sharedRecipeCount;
    private Instant createdAt;

    @PrePersist
    public void onCreate() {
        this.createdAt = Instant.now();
    }
}
