package vn.hoidanit.jobhunter.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Bảng lưu tin nhắn Chat Messenger trên Web (Mô hình Client-Server qua WebSocket STOMP)
 * giữa Nhà tuyển dụng (HR) và Ứng viên.
 */
@Entity
@Table(name = "web_chat_messages")
@Getter
@Setter
public class WebChatMessage {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long senderId;
    private String senderName;
    private String senderEmail;

    private Long receiverId;
    private String receiverName;
    private String receiverEmail;

    private Long jobId;
    private String jobName;

    // Shared Inbox theo tiệm bánh: mỗi cặp (companyId, candidateId) là 1 hội thoại riêng 1-1
    // Tất cả HR đang hoạt động của companyId đều cùng đọc & trả lời được mạch này.
    private Long companyId;
    private String companyName;
    private Long candidateId;
    private String senderType; // "CANDIDATE" | "BAKERY_STAFF"

    @Column(columnDefinition = "TEXT", nullable = false)
    private String content;

    private boolean isRead = false;
    private Instant createdAt;

    @PrePersist
    public void onCreate() {
        this.createdAt = Instant.now();
    }
}
