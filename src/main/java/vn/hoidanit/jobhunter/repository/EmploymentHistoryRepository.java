package vn.hoidanit.jobhunter.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import vn.hoidanit.jobhunter.domain.Company;
import vn.hoidanit.jobhunter.domain.EmploymentHistory;
import vn.hoidanit.jobhunter.domain.User;
import vn.hoidanit.jobhunter.util.constant.EmploymentStatusEnum;

import java.util.List;
import java.util.Optional;

@Repository
public interface EmploymentHistoryRepository extends JpaRepository<EmploymentHistory, Long> {
    List<EmploymentHistory> findByUserOrderByStartDateDescIdDesc(User user);

    Optional<EmploymentHistory> findFirstByUserAndCompanyAndStatusOrderByStartDateDescIdDesc(
            User user, Company company, EmploymentStatusEnum status);

    Optional<EmploymentHistory> findFirstByUserAndStatusOrderByStartDateDescIdDesc(
            User user, EmploymentStatusEnum status);

    List<EmploymentHistory> findByCompanyOrderByStartDateDescIdDesc(Company company);
}
