package com.aiproject.aiassitant.module.knowledge.mapper;

import com.aiproject.aiassitant.module.knowledge.entity.KbDocumentSource;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface KbDocumentSourceMapper extends BaseMapper<KbDocumentSource> {
    @org.apache.ibatis.annotations.Select("SELECT SHA2(CONCAT(content,CHAR(0),blocks_json),256) FROM kb_document_source WHERE document_id=#{id}")
    String snapshotHash(@org.apache.ibatis.annotations.Param("id") String id);
}
