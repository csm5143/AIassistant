package com.aiproject.aiassitant.module.knowledge.mapper;

import com.aiproject.aiassitant.module.knowledge.entity.KbDocument;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface KbDocumentMapper extends BaseMapper<KbDocument> {
    @org.apache.ibatis.annotations.Select("SELECT * FROM kb_document WHERE id=#{id} FOR UPDATE")
    KbDocument lockRoot(@org.apache.ibatis.annotations.Param("id") String id);

    @org.apache.ibatis.annotations.Select("SELECT current.id FROM kb_document current JOIN kb_document chosen " +
        "ON current.logical_document_id=chosen.logical_document_id AND current.user_id=chosen.user_id " +
        "WHERE chosen.id=#{id} AND chosen.user_id=#{user} AND current.active_version=TRUE")
    String activeVersionId(@org.apache.ibatis.annotations.Param("id") String id,@org.apache.ibatis.annotations.Param("user") String user);
}
