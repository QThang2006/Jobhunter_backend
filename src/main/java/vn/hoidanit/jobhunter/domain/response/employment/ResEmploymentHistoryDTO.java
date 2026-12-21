package vn.hoidanit.jobhunter.domain.response.employment;

import lombok.Getter;
import lombok.Setter;
import vn.hoidanit.jobhunter.util.constant.EmploymentEndReasonEnum;
import vn.hoidanit.jobhunter.util.constant.EmploymentStatusEnum;

import java.time.LocalDate;

@Getter
@Setter
public class ResEmploymentHistoryDTO {
    private Long id;
    private Long companyId;
    private String companyName;
    private String companyLogo;
    private Long jobId;
    private String jobName;
    private LocalDate startDate;
    private LocalDate endDate;
    private EmploymentStatusEnum status;
    private EmploymentEndReasonEnum endReason;
    private String note;
}
