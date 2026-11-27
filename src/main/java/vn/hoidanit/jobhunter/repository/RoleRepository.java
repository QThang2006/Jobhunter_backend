package vn.hoidanit.jobhunter.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import vn.hoidanit.jobhunter.domain.Role;

public interface RoleRepository extends JpaRepository<Role,Long>, JpaSpecificationExecutor<Role> {
    boolean existsByName(String name);
    Role findByName(String name);

    @Query("SELECT COUNT(p) > 0 FROM Role r JOIN r.permissions p WHERE r.id = :roleId AND p.apiPath = :apiPath AND UPPER(p.method) = UPPER(:method)")
    boolean hasPermission(@Param("roleId") Long roleId, @Param("apiPath") String apiPath, @Param("method") String method);

    @Query("SELECT COUNT(p) > 0 FROM Role r JOIN r.permissions p WHERE r.id = :roleId")
    boolean hasAnyPermission(@Param("roleId") Long roleId);
}
