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
}
