package vn.hoidanit.jobhunter.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import vn.hoidanit.jobhunter.domain.WebChatMessage;

import java.util.List;

@Repository
public interface WebChatMessageRepository extends JpaRepository<WebChatMessage, Long> {

    @Query("""
            SELECT m FROM WebChatMessage m
            WHERE (m.senderId = :userA AND m.receiverId = :userB)
               OR (m.senderId = :userB AND m.receiverId = :userA)
            ORDER BY m.createdAt ASC
            """)
    List<WebChatMessage> findConversation(@Param("userA") Long userA, @Param("userB") Long userB);

    @Query("""
            SELECT m FROM WebChatMessage m
            WHERE m.senderId = :userId OR m.receiverId = :userId
            ORDER BY m.createdAt DESC
            """)
    List<WebChatMessage> findAllInvolvingUser(@Param("userId") Long userId);

    @Modifying
    @Query("""
            UPDATE WebChatMessage m SET m.isRead = true
            WHERE m.senderId = :partnerId AND m.receiverId = :currentUserId AND m.isRead = false
            """)
    void markMessagesAsRead(@Param("currentUserId") Long currentUserId, @Param("partnerId") Long partnerId);

    long countByReceiverIdAndIsReadFalse(Long receiverId);

    // ===== Shared Inbox per Bakery (companyId + candidateId) =====
    List<WebChatMessage> findByCompanyIdAndCandidateIdOrderByCreatedAtAsc(Long companyId, Long candidateId);

    List<WebChatMessage> findByCompanyIdOrderByCreatedAtDesc(Long companyId);

    List<WebChatMessage> findByCandidateIdOrderByCreatedAtDesc(Long candidateId);

    List<WebChatMessage> findByCompanyIdIsNotNullOrderByCreatedAtDesc();

    List<WebChatMessage> findByCompanyIdIsNull();

    @Modifying
    @Query("""
            UPDATE WebChatMessage m SET m.isRead = true
            WHERE m.companyId = :companyId
              AND m.candidateId = :candidateId
              AND m.senderType = :senderType
              AND m.isRead = false
            """)
    void markThreadAsRead(@Param("companyId") Long companyId,
                          @Param("candidateId") Long candidateId,
                          @Param("senderType") String senderType);

    @Query("""
            SELECT COUNT(m) FROM WebChatMessage m
            WHERE m.companyId = :companyId
              AND m.senderType = 'CANDIDATE'
              AND m.isRead = false
            """)
    long countUnreadForCompany(@Param("companyId") Long companyId);

    @Query("""
            SELECT COUNT(m) FROM WebChatMessage m
            WHERE m.candidateId = :candidateId
              AND m.senderType = 'BAKERY_STAFF'
              AND m.isRead = false
            """)
    long countUnreadForCandidate(@Param("candidateId") Long candidateId);

    @Query("""
            SELECT COUNT(m) FROM WebChatMessage m
            WHERE m.companyId IS NOT NULL
              AND m.senderType = 'CANDIDATE'
              AND m.isRead = false
            """)
    long countAllUnreadFromCandidates();
}
