package vn.hoidanit.jobhunter.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import vn.hoidanit.jobhunter.domain.WebChatMessage;
import vn.hoidanit.jobhunter.service.WebChatService;
import vn.hoidanit.jobhunter.util.annotation.ApiMessage;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/web-chat")
public class WebChatController {

    private final WebChatService webChatService;

    public WebChatController(WebChatService webChatService) {
        this.webChatService = webChatService;
    }

    @GetMapping("/contacts")
    @ApiMessage("Lấy danh sách hộp thư Messenger")
    public ResponseEntity<List<WebChatService.ContactSummary>> getContacts() {
        return ResponseEntity.ok(webChatService.getContactsForCurrentUser());
    }

    @GetMapping("/thread")
    @ApiMessage("Lấy lịch sử hội thoại hộp thư chung")
    public ResponseEntity<List<WebChatMessage>> getThread(
            @RequestParam("companyId") Long companyId,
            @RequestParam("candidateId") Long candidateId) {
        return ResponseEntity.ok(webChatService.getThread(companyId, candidateId));
    }

    @PutMapping("/thread/read")
    @ApiMessage("Đánh dấu hội thoại hộp thư chung đã đọc")
    public ResponseEntity<Map<String, Long>> markThreadRead(
            @RequestParam("companyId") Long companyId,
            @RequestParam("candidateId") Long candidateId) {
        return ResponseEntity.ok(Map.of("unreadCount", webChatService.markThreadAsRead(companyId, candidateId)));
    }

    @GetMapping("/messages/{partnerId}")
    @ApiMessage("Lấy lịch sử tin nhắn hội thoại")
    public ResponseEntity<List<WebChatMessage>> getMessages(@PathVariable("partnerId") Long partnerId) {
        return ResponseEntity.ok(webChatService.getConversation(partnerId));
    }

    @PutMapping("/messages/{partnerId}/read")
    @ApiMessage("Đánh dấu hội thoại đã đọc")
    public ResponseEntity<Map<String, Long>> markRead(@PathVariable("partnerId") Long partnerId) {
        return ResponseEntity.ok(Map.of("unreadCount", webChatService.markConversationAsRead(partnerId)));
    }

    @PostMapping("/send")
    @ApiMessage("Gửi tin nhắn thành công")
    public ResponseEntity<WebChatMessage> sendMessage(@RequestBody WebChatService.SendChatRequest request) {
        return ResponseEntity.ok(webChatService.sendMessage(request));
    }

    @GetMapping("/job-recruiter/{jobId}")
    @ApiMessage("Lấy hộp thư tuyển dụng của tiệm bánh theo tin đăng")
    public ResponseEntity<WebChatService.ContactSummary> getJobRecruiter(@PathVariable("jobId") Long jobId) {
        return ResponseEntity.ok(webChatService.resolveRecruiterForJob(jobId));
    }

    @GetMapping("/unread-count")
    @ApiMessage("Đếm số tin nhắn chưa đọc")
    public ResponseEntity<Map<String, Long>> getUnreadCount() {
        return ResponseEntity.ok(Map.of("unreadCount", webChatService.countTotalUnread()));
    }
}
