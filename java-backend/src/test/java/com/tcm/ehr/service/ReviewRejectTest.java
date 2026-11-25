package com.tcm.ehr.service;

import com.tcm.ehr.common.config.QcRuleStore;
import com.tcm.ehr.common.exception.ConcurrentOperationException;
import com.tcm.ehr.common.exception.ForbiddenException;
import com.tcm.ehr.common.exception.ResourceNotFoundException;
import com.tcm.ehr.common.utils.EntityNormalizer;
import com.tcm.ehr.common.utils.QcScorer;
import com.tcm.ehr.common.utils.ReviewTaskUtil;
import com.tcm.ehr.domain.dto.ReviewDTO;
import com.tcm.ehr.domain.po.Record;
import com.tcm.ehr.domain.po.ReviewTask;
import com.tcm.ehr.domain.vo.ReviewResultVO;
import com.tcm.ehr.mapper.RecordMapper;
import com.tcm.ehr.mapper.ReviewTaskMapper;
import com.tcm.ehr.service.impl.ReviewServiceImpl;
import com.tcm.ehr.service.impl.ReviewWriteServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 人工复核「复核不通过」：原因必填 + 无效隔离 + 作废任务 + 指纹防并发，全程不物理删除。 */
class ReviewRejectTest {

    private static final String GROUP = "grp-reject";
    private RecordMapper recordMapper;
    private ReviewTaskMapper reviewTaskMapper;
    private ReviewServiceImpl service;

    @BeforeEach
    void setUp() {
        org.springframework.mock.web.MockHttpServletRequest req =
                new org.springframework.mock.web.MockHttpServletRequest();
        req.setAttribute("currentUserId", "u-1");
        req.setAttribute("currentUsername", "reviewer");
        req.setAttribute("currentRole", "用户");
        req.setAttribute("currentOrgId", GROUP);
        req.setAttribute("currentOrgRole", "member");
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(req));

        recordMapper = Mockito.mock(RecordMapper.class);
        reviewTaskMapper = Mockito.mock(ReviewTaskMapper.class);
        IReviewWriteService write = new ReviewWriteServiceImpl(recordMapper, reviewTaskMapper,
                new ObjectMapper(), Mockito.mock(QcRuleStore.class));
        service = new ReviewServiceImpl(recordMapper,
                Mockito.mock(EntityNormalizer.class), write);
    }

    @AfterEach
    void tearDown() {
        org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
    }

    private Record record(String id) {
        Record r = new Record();
        r.setId(id);
        r.setOrgId(GROUP);
        r.setGender("男");
        r.setAge("35");
        r.setPattern("脾虚");
        r.setPrescription("党参15g");
        r.setStructuredData("{\"symptoms\":[]}");
        r.setScore(85);
        r.setGrade(QcScorer.GRADE_PENDING);
        r.setStatus("reviewing");
        return r;
    }

    private ReviewTask task(String id, String recordId) {
        ReviewTask t = new ReviewTask();
        t.setId(id);
        t.setRecordId(recordId);
        t.setOrgId(GROUP);
        t.setStatus("pending");
        t.setIsObsolete(0);
        return t;
    }

    private ReviewDTO dto(String reason) {
        ReviewDTO d = new ReviewDTO();
        d.setComment(reason);
        return d;
    }

    @Test
    void blankReasonRejectedBeforeAnyWrite() {
        Record r = record("d-0");
        when(recordMapper.selectById("d-0")).thenReturn(r);
        when(reviewTaskMapper.selectList(ArgumentMatchers.any())).thenReturn(List.of(task("t-0", "d-0")));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.reject("d-0", dto("   ")));
        assertEquals("复核不通过必须写明原因", e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> service.reject("d-0", null));
        verify(recordMapper, never()).updateCleanFields(
                ArgumentMatchers.anyString(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                ArgumentMatchers.any());
        verify(reviewTaskMapper, never()).obsoleteActive(
                ArgumentMatchers.anyString(), ArgumentMatchers.any(LocalDateTime.class));
    }

    @Test
    void rejectIsolatesRecordAndObsoletesTask() {
        Record r = record("d-1");
        when(recordMapper.selectById("d-1")).thenReturn(r);
        when(reviewTaskMapper.selectList(ArgumentMatchers.any())).thenReturn(List.of(task("t-1", "d-1")));

        ReviewResultVO vo = service.reject("d-1", dto("核心字段缺失且无法补录"));

        assertEquals("无效", vo.getStatus());
        assertEquals(85, vo.getScore());
        verify(recordMapper).updateCleanFields(
                ArgumentMatchers.eq("d-1"), ArgumentMatchers.eq("男"), ArgumentMatchers.eq("35"),
                ArgumentMatchers.eq("脾虚"), ArgumentMatchers.eq("党参15g"),
                ArgumentMatchers.eq("invalid"), ArgumentMatchers.eq(QcScorer.GRADE_INVALID));
        verify(reviewTaskMapper).obsoleteActive(
                ArgumentMatchers.eq("d-1"), ArgumentMatchers.any(LocalDateTime.class));
    }

    @Test
    void noActiveTaskThrowsUnifiedCode() {
        when(recordMapper.selectById("d-2")).thenReturn(record("d-2"));
        when(reviewTaskMapper.selectList(ArgumentMatchers.any())).thenReturn(List.of());

        ResourceNotFoundException e = assertThrows(ResourceNotFoundException.class,
                () -> service.reject("d-2", dto("任务已完结")));
        assertEquals(1006, e.getCode());
        verify(recordMapper, never()).updateCleanFields(
                ArgumentMatchers.anyString(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                ArgumentMatchers.any());
    }

    @Test
    void alreadyInvalidCannotBeRejectedTwice() {
        Record r = record("d-3");
        r.setGrade(QcScorer.GRADE_INVALID);
        when(recordMapper.selectById("d-3")).thenReturn(r);

        assertThrows(ForbiddenException.class, () -> service.reject("d-3", dto("重复不通过")));
        verify(reviewTaskMapper, never()).obsoleteActive(
                ArgumentMatchers.anyString(), ArgumentMatchers.any(LocalDateTime.class));
    }

    @Test
    void crossOrgRecordIsRejected() {
        Record r = record("d-4");
        r.setOrgId("other-group");
        when(recordMapper.selectById("d-4")).thenReturn(r);

        assertThrows(ForbiddenException.class, () -> service.reject("d-4", dto("跨组织")));
    }

    @Test
    void staleFingerprintRejectsBeforeAnyWrite() {
        Record r = record("d-5");
        when(recordMapper.selectById("d-5")).thenReturn(r);
        when(reviewTaskMapper.selectList(ArgumentMatchers.any())).thenReturn(List.of(task("t-5", "d-5")));

        ReviewDTO dto = dto("指纹过期");
        dto.setFingerprint(ReviewTaskUtil.fingerprint("{\"symptoms\":[]}", 100, "合格"));
        assertThrows(ConcurrentOperationException.class, () -> service.reject("d-5", dto));
        verify(recordMapper, never()).updateCleanFields(
                ArgumentMatchers.anyString(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                ArgumentMatchers.any());
        verify(reviewTaskMapper, never()).obsoleteActive(
                ArgumentMatchers.anyString(), ArgumentMatchers.any(LocalDateTime.class));
    }
}
