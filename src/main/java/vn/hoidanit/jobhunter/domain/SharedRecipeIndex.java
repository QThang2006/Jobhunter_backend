package vn.hoidanit.jobhunter.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Bảng lưu chỉ mục Metadata các tệp công thức / mẫu bánh đang chia sẻ P2P tại xưởng.
 * Lưu ý: Chỉ lưu tên tệp, dung lượng và mã SHA-256 (KHÔNG lưu dữ liệu nhị phân của tệp).
 */
@Entity
@Table(name = "shared_recipe_indexes")
@Getter
@Setter
public class SharedRecipeIndex {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String fileName;
    private Long fileSize;
    private String sha256Hash;
    private String stationId;
    private String bakerName;
    private String kitchenZone;
    private Long companyId;
    private String companyName;
    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    public void touch() {
        this.updatedAt = Instant.now();
    }
}
