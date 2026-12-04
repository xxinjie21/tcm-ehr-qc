package com.tcm.ehr.service.impl;

import com.tcm.ehr.common.nlp.EntityNormalizer;

import com.tcm.ehr.common.concurrency.DistLock;

import com.tcm.ehr.common.qc.QcRuleSet;
import com.tcm.ehr.domain.dto.DeleteRecordsDTO;
import com.tcm.ehr.domain.dto.FiltersDTO;
import com.tcm.ehr.domain.dto.ReviewDTO;
import com.tcm.ehr.domain.po.Record;
import com.tcm.ehr.domain.vo.QcBatchResultVO;
import com.tcm.ehr.service.IReviewWriteService;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 事务注解的落点（批3·B3-1，批次 3 补强）。
 *
 * <p>锁的是一件很容易写错的事：{@code @Transactional} 只在<b>经过代理的 public 方法</b>上生效。
 * 本仓库真正干活的是 private / 包级方法（{@code RecordServiceImpl.doDelete}、
 * {@code QcServiceImpl.processOne}），它们只被同类自调用 —— 注解加在那里等于没加，
 * 而代码看起来「已经加过事务了」。所以这里断言注解落在 public 入口上，
 * 并额外断言 {@code processOne} 的<b>可见性是 public</b>（批次 3 从包级改为 public 正是为此：
 * 调用方是另一个 Bean，只有走代理才会开事务）。</p>
 *
 * <p>另有一处<b>刻意不加</b>事务，不在这里断言、只在实现里写了原因：
 * {@code DictionaryServiceImpl.importDictionary}（方法内没有 DB 写，只有文件与 ES，
 * 都不随事务回滚）。</p>
 */
class TransactionAnnotationTest {

    private static void assertTransactional(Class<?> type, String method, Class<?>... params)
            throws NoSuchMethodException {
        Method m = type.getMethod(method, params);
        assertTrue(m.isAnnotationPresent(Transactional.class),
                type.getSimpleName() + "#" + method + " 应有 @Transactional：多写操作必须原子，"
                        + "否则中途失败会留下子表已删、主表未删这类的孤儿状态");
    }

    /** 删除会先清 review_tasks 再删 records（fk_review_record），两段写必须同生共死 */
    @Test
    void recordDeletionIsTransactional() throws NoSuchMethodException {
        assertTransactional(RecordServiceImpl.class, "deleteRecords", DeleteRecordsDTO.class);
        assertTransactional(RecordServiceImpl.class, "deleteByFilter", FiltersDTO.class);
    }

    /**
     * 复核会写结构化数据 + 评分 + 任务状态，中途失败会让分数与任务状态对不上。
     *
     * <p>批次 26.4：事务落在 {@link IReviewWriteService} —— 它独占「读改写」时段，
     * 而归一（走 ES）被特意留在事务外。</p>
     */
    @Test
    void reviewWriteIsTransactional() throws NoSuchMethodException {
        assertTransactional(ReviewWriteServiceImpl.class, "review", String.class, ReviewDTO.class);
    }

    /**
     * 批次 26.e 定案 A：入口 {@link ReviewServiceImpl#review} 刻意不带 @Transactional。
     *
     * <p>加上就会把 {@code EntityNormalizer.normalizeMap} 的 ES 往返重新包进事务，
     * ES 往返期间数据库连接被占住 —— 正是这次要拆开的东西。</p>
     */
    @Test
    void reviewEntryIsNotTransactional() throws NoSuchMethodException {
        assertTrue(!ReviewServiceImpl.class.getMethod("review", String.class, ReviewDTO.class)
                        .isAnnotationPresent(Transactional.class),
                "ReviewServiceImpl#review 不应带 @Transactional：归一（ES）必须在事务外");
    }

    /**
     * 批次 26.2：批任务提交要在事务里跑，锁的释放才会被推迟到提交之后。
     *
     * <p>不加事务时 {@code DistLock} 会在临界区一结束就放锁（此时行还不可见），
     * 并发读会读到「没有活跃任务」的空窗，于是双双入库 —— 正是这次要修的东西。</p>
     */
    @Test
    void batchSubmitIsTransactional() throws NoSuchMethodException {
        assertTransactional(QcBatchServiceImpl.class, "submit",
                com.tcm.ehr.domain.dto.QcBatchDTO.class);
        assertTransactional(NlpBatchServiceImpl.class, "submit",
                com.tcm.ehr.domain.dto.NlpBatchDTO.class, String.class);
    }

    /**
     * 单条质控：先写 records 再 upsert review_tasks，两段写必须同生共死。
     *
     * <p>{@code getMethod} 只返回 public 方法 —— 若有人把可见性改回包级，
     * 本断言会直接以 NoSuchMethodException 失败，等于挡住「注解加了但不生效」这个坑。</p>
     */
    @Test
    void qcProcessOneIsTransactionalAndPublic() throws NoSuchMethodException {
        assertTransactional(QcServiceImpl.class, "processOne",
                Record.class, QcBatchResultVO.class, java.util.Set.class, QcRuleSet.class);
    }

    /**
     * 词典回滚：归档「回滚前快照」与整层覆盖必须同生共死。
     *
     * <p>不加事务时覆盖失败会留下孤儿版本 —— 归档已提交、覆盖没发生，
     * 历史列表里多出一条没有后续动作的 v，而且用户看不出它是废的。</p>
     */
    @Test
    void dictionaryRollbackIsTransactional() throws NoSuchMethodException {
        assertTransactional(DictionaryWriteServiceImpl.class, "rollbackTo",
                String.class, String.class, int.class);
    }

    /**
     * 词典「从文件重置」刻意<b>不</b>带事务：语义是「能恢复几类算几类」。
     *
     * <p>方法级 {@code @Transactional} 会让第 5 类失败时把前 4 类已完成的覆盖一起回滚，
     * 与「读不到的跳过、其它继续」的契约相反。逐类型的单元由实现里的
     * {@code TransactionTemplate} 提供。</p>
     */
    @Test
    void dictionaryFileResetIsNotTransactional() throws NoSuchMethodException {
        assertTrue(!DictionaryWriteServiceImpl.class.getMethod("resetBaseFromFile", String.class)
                        .isAnnotationPresent(Transactional.class),
                "重置必须逐类型独立事务，方法级 @Transactional 会一类失败回滚全部");
    }
}
