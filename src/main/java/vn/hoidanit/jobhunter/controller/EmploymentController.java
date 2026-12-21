package vn.hoidanit.jobhunter.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import vn.hoidanit.jobhunter.domain.User;
import vn.hoidanit.jobhunter.domain.request.employment.ReqResignDTO;
import vn.hoidanit.jobhunter.domain.response.employment.ResEmploymentHistoryDTO;
import vn.hoidanit.jobhunter.service.EmploymentService;
import vn.hoidanit.jobhunter.service.UserService;
import vn.hoidanit.jobhunter.util.SecurityUtil;
import vn.hoidanit.jobhunter.util.annotation.ApiMessage;
import vn.hoidanit.jobhunter.util.error.IdInvalidException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class EmploymentController {
    private final EmploymentService employmentService;
    private final UserService userService;

    public EmploymentController(EmploymentService employmentService, UserService userService) {
        this.employmentService = employmentService;
        this.userService = userService;
    }

    private User requireCurrentUser() throws IdInvalidException {
        String email = SecurityUtil.getCurrentUserLogin().orElse("");
        if (email.isEmpty()) {
            throw new IdInvalidException("Bạn chưa đăng nhập");
        }
        User user = userService.handleGetUserByUsername(email);
        if (user == null) {
            throw new IdInvalidException("Người dùng không tồn tại");
        }
        return user;
    }

    @GetMapping("/employment/history")
    @ApiMessage("Fetch current user's employment history")
    public ResponseEntity<List<ResEmploymentHistoryDTO>> getMyHistory() throws IdInvalidException {
        User currentUser = requireCurrentUser();
        return ResponseEntity.ok(employmentService.getHistoryForUser(currentUser));
    }

    @GetMapping("/employment/upcoming-shifts-count")
    @ApiMessage("Count upcoming shifts in current bakery")
    public ResponseEntity<Map<String, Object>> getUpcomingShiftsCount() throws IdInvalidException {
        User currentUser = requireCurrentUser();
        Map<String, Object> body = new LinkedHashMap<>();
        if (currentUser.getCompany() == null) {
            body.put("count", 0);
            body.put("companyName", null);
        } else {
            body.put("count", employmentService.countUpcomingShifts(currentUser, currentUser.getCompany()));
            body.put("companyName", currentUser.getCompany().getName());
        }
        return ResponseEntity.ok(body);
    }

    @PostMapping("/employment/resign")
    @ApiMessage("Resign from current bakery")
    public ResponseEntity<Map<String, Object>> resign(@RequestBody(required = false) ReqResignDTO req)
            throws IdInvalidException {
        User currentUser = requireCurrentUser();
        return ResponseEntity.ok(employmentService.resign(currentUser, req != null ? req.getNote() : null));
    }

    @PostMapping("/resumes/{id}/accept-offer")
    @ApiMessage("Accept job offer and switch bakery if needed")
    public ResponseEntity<Map<String, Object>> acceptOffer(@PathVariable("id") long id) throws IdInvalidException {
        User currentUser = requireCurrentUser();
        return ResponseEntity.ok(employmentService.acceptOffer(currentUser, id));
    }

    @PostMapping("/resumes/{id}/decline-offer")
    @ApiMessage("Decline job offer")
    public ResponseEntity<Void> declineOffer(@PathVariable("id") long id) throws IdInvalidException {
        User currentUser = requireCurrentUser();
        employmentService.declineOffer(currentUser, id);
        return ResponseEntity.ok(null);
    }
}
