package vn.hoidanit.jobhunter.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import vn.hoidanit.jobhunter.util.constant.EmploymentEndReasonEnum;
import vn.hoidanit.jobhunter.util.constant.EmploymentStatusEnum;

import java.time.Instant;
import java.time.LocalDate;

@Entity
@Table(name = "employment_histories")
@Getter
@Setter
public class EmploymentHistory {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "company_id", nullable = false)
    private Company company;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "job_id")
    private Job job;

    private LocalDate startDate;

    private LocalDate endDate;

    @Enumerated(EnumType.STRING)
    private EmploymentStatusEnum status = EmploymentStatusEnum.ACTIVE;

    @Enumerated(EnumType.STRING)
    private EmploymentEndReasonEnum endReason;

    @Column(columnDefinition = "TEXT")
    private String note;

    private Instant createdAt;
    private Instant updatedAt;

    @PrePersist
    public void handleBeforeCreate() {
        this.createdAt = Instant.now();
        if (this.status == null) {
            this.status = EmploymentStatusEnum.ACTIVE;
        }
    }

    @PreUpdate
    public void handleBeforeUpdate() {
        this.updatedAt = Instant.now();
    }
}
