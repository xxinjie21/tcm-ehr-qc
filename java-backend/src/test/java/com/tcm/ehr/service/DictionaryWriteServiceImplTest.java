package com.tcm.ehr.service;

import com.tcm.ehr.common.api.BusinessException;
import com.tcm.ehr.common.infra.OperationLogger;
import com.tcm.ehr.domain.po.TermEntry;
import com.tcm.ehr.domain.vo.ImportResultVO;
import com.tcm.ehr.service.impl.DictionaryWriteServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 词典写入编排的服务层契约（2026-12-04 从 Controller 下沉后补的锁）。
 *
 * <p>锁三件「搬错位置就会静默出错」的事：</p>
 * <ol>
 *   <li><b>回滚的顺序</b>：先归档「回滚前」再覆盖。反了就没有可退回的上一步状态；</li>
 *   <li><b>归档失败不得阻断写入</b>：单条写入的语义是「写入已提交，归档只记账」，
 *       所以走 archiveQuietly 收 warning，而不是抛异常；</li>
 *   <li><b>版本不存在时不留孤儿快照</b>：快照读不到就当场 400，绝不先归档再发现版本无效。</li>
 * </ol>
 */
class DictionaryWriteServiceImplTest {

    private IDictionaryService dictionaryService;
    private IDictArchiveService archiveService;
    private IDictionaryFileService fileService;
    private IDictionaryWriteService svc;

    @BeforeEach
    void setUp() {
        dictionaryService = mock(IDictionaryService.class);
        archiveService = mock(IDictArchiveService.class);
        fileService = mock(IDictionaryFileService.class);
        svc = new DictionaryWriteServiceImpl(dictionaryService, archiveService, fileService,
                mock(OperationLogger.class));
    }

    private static TermEntry term(String std, String... aliases) {
        return new TermEntry(std, List.of(aliases));
    }

    // ================================================================ 回滚

    @Test
    @DisplayName("回滚：快照不存在 → 400，且绝不先归档（不留孤儿版本）")
    void rollbackUnknownVersionDoesNotArchive() throws IOException {
        when(archiveService.readSnapshot(anyString(), anyString(), eq(7))).thenReturn(null);

        BusinessException e = assertThrows(BusinessException.class,
                () -> svc.rollbackTo("symptom", "org1", 7));

        assertEquals(4001, e.getCode());
        assertTrue(e.getMessage().contains("不存在"));
        verify(archiveService, never()).archive(anyString(), anyString(), any(), any(), anyString(), any());
        verify(dictionaryService, never()).applyTerms(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("回滚：先归档回滚前状态，再整层覆盖，最后返回双向版本号")
    void rollbackArchivesBeforeOverwriting() throws IOException {
        List<TermEntry> snapshot = List.of(term("咳嗽", "咳"), term("发热"));
        when(archiveService.readSnapshot("org1", "symptom", 3)).thenReturn(snapshot);
        when(dictionaryService.currentTerms("org1", "symptom")).thenReturn(List.of(term("旧词")));
        when(archiveService.archive(anyString(), anyString(), any(), any(), anyString(), any()))
                .thenReturn(9);
        when(dictionaryService.applyTerms(eq("symptom"), eq("org1"), any())).thenReturn("v-latest");

        Map<String, Object> out = svc.rollbackTo("symptom", "org1", 3);

        InOrder order = inOrder(archiveService, dictionaryService);
        order.verify(archiveService).archive(eq("org1"), eq("symptom"), any(), eq("PRE-ROLLBACK"),
                anyString(), anyString());
        order.verify(dictionaryService).applyTerms("symptom", "org1", snapshot);
        assertEquals("v-latest", out.get("version"));
        assertEquals(9, out.get("preRollbackArchive"));
        assertEquals(2, out.get("count"));
        assertEquals(false, out.get("emptySnapshot"));
    }

    @Test
    @DisplayName("回滚：空快照是合法的（等于清空本层），要标记出来且照常覆盖")
    void rollbackEmptySnapshotClearsLayer() throws IOException {
        when(archiveService.readSnapshot("org1", "symptom", 5)).thenReturn(List.of());
        when(dictionaryService.currentTerms("org1", "symptom")).thenReturn(List.of(term("旧词")));
        when(archiveService.archive(anyString(), anyString(), any(), any(), anyString(), any()))
                .thenReturn(6);
        when(dictionaryService.applyTerms(anyString(), anyString(), any())).thenReturn("v6");

        Map<String, Object> out = svc.rollbackTo("symptom", "org1", 5);

        assertEquals(true, out.get("emptySnapshot"));
        verify(dictionaryService).applyTerms("symptom", "org1", List.of());
    }

    @Test
    @DisplayName("回滚：覆盖失败必须冒泡（事务回滚交给容器，服务层不许吞）")
    void rollbackPropagatesOverwriteFailure() throws IOException {
        when(archiveService.readSnapshot(anyString(), anyString(), eq(3))).thenReturn(List.of(term("咳嗽")));
        when(dictionaryService.currentTerms(anyString(), anyString())).thenReturn(List.of());
        when(archiveService.archive(anyString(), anyString(), any(), any(), anyString(), any())).thenReturn(4);
        when(dictionaryService.applyTerms(anyString(), anyString(), any()))
                .thenThrow(new IOException("索引重建失败"));

        assertThrows(IOException.class, () -> svc.rollbackTo("symptom", "org1", 3));
    }

    // ================================================================ 批量保存

    @Test
    @DisplayName("批量：空词表 → 4001，提示语与前端一致")
    void batchRejectsEmptyList() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> svc.batchTerms("symptom", "org1", List.of(), null));
        assertEquals(4001, e.getCode());
        assertEquals("词表为空：至少保留 1 条", e.getMessage());
    }

    @Test
    @DisplayName("批量：标准词在同一份词表里重复 → 4001")
    void batchRejectsDuplicateStandardTerm() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> svc.batchTerms("symptom", "org1",
                        List.of(term("咳嗽"), term("咳嗽", "咳")), null));
        assertEquals(4001, e.getCode());
        assertTrue(e.getMessage().contains("重复"));
    }

    @Test
    @DisplayName("批量：同一别名挂到两个标准词 → 4001")
    void batchRejectsSharedAlias() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> svc.batchTerms("symptom", "org1",
                        List.of(term("咳嗽", "咳"), term("气喘", "咳")), null));
        assertEquals(4001, e.getCode());
        assertTrue(e.getMessage().contains("同时挂在"));
    }

    @Test
    @DisplayName("批量：版本不符 → 409 / 4091，且不落库")
    void batchRejectsStaleVersion() throws IOException {
        when(dictionaryService.currentVersion("org1", "symptom")).thenReturn("v2");

        BusinessException e = assertThrows(BusinessException.class,
                () -> svc.batchTerms("symptom", "org1", List.of(term("咳嗽")), "v1"));

        assertEquals(4091, e.getCode());
        assertEquals(409, e.getStatus().value());
        verify(dictionaryService, never()).applyTerms(anyString(), anyString(), any());
    }

    // ================================================================ 单条写入

    @Test
    @DisplayName("单条新增：缺 expectedVersion → 409，不写库")
    void createRequiresExpectedVersion() throws IOException {
        when(dictionaryService.currentVersion("org1", "symptom")).thenReturn("v3");

        BusinessException e = assertThrows(BusinessException.class,
                () -> svc.createTerm("symptom", "org1", term("咳嗽"), null));

        assertEquals(4091, e.getCode());
        assertTrue(e.getMessage().contains("expectedVersion"));
        verify(dictionaryService, never()).createTerm(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("单条新增：标准词为空 → 4001")
    void createRejectsBlankStandardTerm() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> svc.createTerm("symptom", "org1", term("  "), "v1"));
        assertEquals(4001, e.getCode());
        assertEquals("标准词不能为空", e.getMessage());
    }

    @Test
    @DisplayName("单条新增：归档失败只回 warning，不影响写入结果")
    void createSurvivesArchiveFailure() throws IOException {
        when(dictionaryService.currentVersion(anyString(), anyString())).thenReturn(null);
        when(dictionaryService.findConflict(anyString(), anyString(), any(), any())).thenReturn(null);
        when(dictionaryService.createTerm(anyString(), anyString(), any())).thenReturn("v4");
        when(archiveService.archiveQuietly(anyString(), anyString(), any(), any(), anyString(), any()))
                .thenReturn(IDictArchiveService.ArchiveOutcome.failed("归档写不进去"));

        Map<String, Object> out = svc.createTerm("symptom", "org1", term("咳嗽"), "v3");

        assertEquals("v4", out.get("version"));
        assertEquals(null, out.get("archiveVersion"));
        assertEquals("归档写不进去", out.get("archiveWarning"));
    }

    // ================================================================ 从文件重置

    @Test
    @DisplayName("重置：文件读不到 → 记 skipped 并继续，不清空该层")
    void resetSkipsUnreadableFile() throws IOException {
        when(fileService.read("symptom")).thenThrow(new IOException("文件缺失"));

        Map<String, Object> out = svc.resetBaseFromFile("symptom");

        assertEquals(0, ((List<?>) out.get("reset")).size());
        assertEquals(1, ((List<?>) out.get("skipped")).size());
        verify(dictionaryService, never()).applyTerms(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("重置：文件为空 → 记 skipped（不能把系统词典清空）")
    void resetSkipsEmptyFile() throws IOException {
        when(fileService.read("symptom")).thenReturn(List.of());

        Map<String, Object> out = svc.resetBaseFromFile("symptom");

        assertEquals(0, ((List<?>) out.get("reset")).size());
        assertEquals(1, ((List<?>) out.get("skipped")).size());
        verify(dictionaryService, never()).applyTerms(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("重置：成功一类时先归档再覆盖，并回报前后条数")
    @SuppressWarnings("unchecked")
    void resetArchivesThenOverwrites() throws IOException {
        when(fileService.read("symptom")).thenReturn(List.of(term("咳嗽"), term("发热")));
        when(dictionaryService.currentTerms("", "symptom")).thenReturn(List.of(term("旧词")));
        when(archiveService.archive(anyString(), anyString(), any(), any(), anyString(), any())).thenReturn(11);
        when(dictionaryService.applyTerms(eq("symptom"), eq(""), any())).thenReturn("v11");

        Map<String, Object> out = svc.resetBaseFromFile("symptom");

        List<Map<String, Object>> reset = (List<Map<String, Object>>) out.get("reset");
        assertEquals(1, reset.size());
        assertEquals(1, reset.get(0).get("before"));
        assertEquals(2, reset.get(0).get("after"));
        assertEquals(11, reset.get(0).get("archiveVersion"));
        InOrder order = inOrder(archiveService, dictionaryService);
        order.verify(archiveService).archive(eq(""), eq("symptom"), any(), eq("FILE-RESET"),
                anyString(), anyString());
        order.verify(dictionaryService).applyTerms("symptom", "", List.of(term("咳嗽"), term("发热")));
    }

    @Test
    @DisplayName("重置：类型非法 → 4001（含传空表示全部类型的入口）")
    void resetRejectsUnknownType() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> svc.resetBaseFromFile("不存在的类型"));
        assertEquals(4001, e.getCode());
        assertEquals("术语类型非法", e.getMessage());
    }

    // ================================================================ 文件导入

    @Test
    @DisplayName("导入：带了过期版本号 → 409，且不调用导入")
    void importRejectsStaleVersion() throws IOException {
        when(dictionaryService.currentVersion("", "symptom")).thenReturn("v8");

        BusinessException e = assertThrows(BusinessException.class,
                () -> svc.importDict("symptom", true, "", null, "v7"));

        assertEquals(4091, e.getCode());
        verify(dictionaryService, never()).importDictionary(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("导入：不带版本号仍可通过（老前端兼容）")
    void importAllowsMissingVersion() throws IOException {
        when(dictionaryService.currentVersion(anyString(), anyString())).thenReturn("v8");
        ImportResultVO vo = new ImportResultVO();
        when(dictionaryService.importDictionary(eq("symptom"), any(), eq(""))).thenReturn(vo);
        when(dictionaryService.currentTerms(anyString(), anyString())).thenReturn(new ArrayList<>());
        when(archiveService.archiveQuietly(anyString(), anyString(), any(), any(), anyString(), any()))
                .thenReturn(IDictArchiveService.ArchiveOutcome.ok(12));

        ImportResultVO out = svc.importDict("symptom", true, "", null, null);

        assertNotNull(out);
        assertEquals(Integer.valueOf(12), out.getArchiveVersion());
    }
}
