package vn.hoidanit.jobhunter.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import vn.hoidanit.jobhunter.domain.BakeryStationLog;

import java.util.List;

@Repository
public interface BakeryStationLogRepository extends JpaRepository<BakeryStationLog, Long> {
    List<BakeryStationLog> findTop50ByOrderByCreatedAtDesc();
    List<BakeryStationLog> findTop50ByCompanyIdOrderByCreatedAtDesc(Long companyId);
}
