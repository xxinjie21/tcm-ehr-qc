package com.tcm.ehr.service;

import com.tcm.ehr.domain.po.TermEntry;
import com.tcm.ehr.domain.vo.DictionaryLintVO;

import java.util.List;

        /**
         * 词表质量体检。
         *
         * 与其它词典相关的服务刻意分开：体检是纯计算，不读库、不写库、不碰 ES，
         * 可以对着任意一份词表离线跑。理由是词表通常在入库前要核对好几轮，
         * 让每次核对都走一次「上传 → 写入数据库 → 重建索引」代价太大而且会留下垃圾数据。
         */
public interface IDictionaryLintService {

    /**
     * 体检一份词表。
     *
     * @param type    术语类型（disease/pattern/…），用于给出针对性建议
     * @param entries 待体检的词条
     * @return 体检结论：硬错误 + 警告 + 高频问题
     */
    DictionaryLintVO lint(String type, List<TermEntry> entries);

    /**
     * 体检一份词表，失败时返回一份空结论而不抛。
     *
     * 体检只是「提醒」：如果它自己抛异常就把整个解析带崩，用户连文件内容都看不到 ——
     * 那是本末倒置。后备放在服务层而非 Controller，后者只负责编排、不做异常后备。
     *
     * @param type    术语类型
     * @param entries 待体检的词条
     * @return 体检结论；内部出错时返回只带 total 的空结论
     */
    DictionaryLintVO lintSafely(String type, List<TermEntry> entries);
}
