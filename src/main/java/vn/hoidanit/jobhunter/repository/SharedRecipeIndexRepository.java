package vn.hoidanit.jobhunter.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import vn.hoidanit.jobhunter.domain.SharedRecipeIndex;

import java.util.List;

@Repository
public interface SharedRecipeIndexRepository extends JpaRepository<SharedRecipeIndex, Long> {
    List<SharedRecipeIndex> findTop100ByOrderByUpdatedAtDesc();
    List<SharedRecipeIndex> findTop100ByCompanyIdOrderByUpdatedAtDesc(Long companyId);
    void deleteByCompanyId(Long companyId);
    void deleteByCompanyIdIsNull();
    long countByCompanyId(Long companyId);
}
