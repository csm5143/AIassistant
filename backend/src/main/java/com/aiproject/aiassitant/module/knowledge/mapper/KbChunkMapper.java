package com.aiproject.aiassitant.module.knowledge.mapper;

import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface KbChunkMapper extends BaseMapper<KbChunk> {
    @Select("<script>SELECT c.* FROM kb_chunk c JOIN kb_document d ON d.id=c.document_id AND d.user_id=c.user_id " +
            "WHERE c.user_id=#{userId} AND d.status='READY' " +
            "<if test='documents != null and documents.size() == 1'>AND c.document_id IN <foreach collection='documents' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "<if test='documents == null or documents.size() != 1'>AND 1=0 </if>" +
            "AND REGEXP_LIKE(c.content,#{pattern},'im') ORDER BY c.ordinal,c.id LIMIT 9</script>")
    List<KbChunk> numberedQuestionResolved(@Param("pattern")String pattern,@Param("userId")String userId,@Param("documents")List<String> documents);
    @Select("<script>SELECT c.* FROM kb_chunk c WHERE c.user_id=#{userId} " +
            "AND c.document_id IN (SELECT id FROM kb_document WHERE user_id=#{userId} AND status='READY') " +
            "<if test='documents != null and !documents.isEmpty()'>AND c.document_id IN <foreach collection='documents' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "<if test='documents == null or documents.isEmpty()'>AND 1=0 </if>" +
            "AND REGEXP_LIKE(c.content,#{pattern},'im') ORDER BY c.ordinal,c.id LIMIT 513</script>")
    List<KbChunk> exactAnchorsResolved(@Param("pattern")String pattern,@Param("userId")String userId,@Param("documents")List<String> documents);
    @Select("<script>SELECT c.* FROM kb_chunk c WHERE c.user_id=#{userId} " +
            "AND c.document_id IN (SELECT id FROM kb_document WHERE user_id=#{userId} AND status='READY') " +
            "<if test='documents != null and !documents.isEmpty()'>AND c.document_id IN <foreach collection='documents' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "<if test='documents == null or documents.isEmpty()'>AND 1=0 </if>" +
            "AND REGEXP_LIKE(c.content,#{pattern},'im') ORDER BY c.ordinal,c.id LIMIT 3</script>")
    List<KbChunk> focusedSectionsResolved(@Param("pattern")String pattern,@Param("userId")String userId,@Param("documents")List<String> documents);
    // A heading may be its own chunk. Recall its physical page as well as a
    // distant answer-key page, always inside the frozen, owned READY versions.
    @Select("<script>SELECT c.* FROM kb_chunk c WHERE c.user_id=#{userId} " +
            "AND c.document_id IN (SELECT id FROM kb_document WHERE status='READY' AND user_id=#{userId}) " +
            "<if test='collections != null and !collections.isEmpty()'>AND c.collection_id IN <foreach collection='collections' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "<if test='documents != null and !documents.isEmpty()'>AND c.document_id IN <foreach collection='documents' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "<if test='documents == null or documents.isEmpty()'>AND 1=0 </if>" +
            "AND (REGEXP_LIKE(c.content,#{anchorPattern},'im') OR EXISTS (SELECT 1 FROM kb_chunk a " +
            "WHERE a.user_id=#{userId} AND a.document_id=c.document_id AND a.source_page=c.source_page " +
            "AND REGEXP_LIKE(a.content,#{anchorPattern},'im'))) " +
            "ORDER BY CASE WHEN REGEXP_LIKE(c.content,#{questionPattern},'im') THEN 0 " +
            "WHEN REGEXP_LIKE(c.content,#{answerPattern},'im') THEN 1 ELSE 2 END,c.ordinal,c.id LIMIT 12</script>")
    List<KbChunk> structureSearchScopedResolved(@Param("anchorPattern") String anchorPattern,
            @Param("questionPattern") String questionPattern,@Param("answerPattern") String answerPattern,
            @Param("userId") String userId,@Param("collections") List<String> collections,
            @Param("documents") List<String> documents);
    @Select("<script>SELECT id FROM kb_document WHERE status='READY' AND active_version=TRUE AND user_id=#{userId} " +
            "<if test='collections != null and !collections.isEmpty()'>AND collection_id IN <foreach collection='collections' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "<if test='documents != null and !documents.isEmpty()'>AND id IN <foreach collection='documents' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "</script>")
    List<String> readyDocumentIds(@Param("userId") String userId,
                                  @Param("collections") List<String> collections,
                                  @Param("documents") List<String> documents);

    @Select("<script>SELECT id FROM kb_document WHERE status='READY' AND user_id=#{userId} " +
            "<if test='collections != null and !collections.isEmpty()'>AND collection_id IN <foreach collection='collections' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "<if test='documents != null and !documents.isEmpty()'>AND id IN <foreach collection='documents' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "<if test='documents == null or documents.isEmpty()'>AND 1=0 </if></script>")
    List<String> readyDocumentIdsResolved(@Param("userId") String userId,
                                  @Param("collections") List<String> collections,
                                  @Param("documents") List<String> documents);

    @Select("<script>SELECT id AS chunk_id, MATCH(content) AGAINST(#{query} IN BOOLEAN MODE) AS score " +
            "FROM kb_chunk WHERE user_id=#{userId} AND document_id IN (SELECT id FROM kb_document WHERE status='READY' AND user_id=#{userId}) " +
            "<if test='collections != null and !collections.isEmpty()'>AND collection_id IN <foreach collection='collections' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "<if test='documents != null and !documents.isEmpty()'>AND document_id IN <foreach collection='documents' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "AND MATCH(content) AGAINST(#{query} IN BOOLEAN MODE) &gt; 0 <if test='documents == null or documents.isEmpty()'>AND 1=0 </if>ORDER BY score DESC LIMIT #{limit}</script>")
    List<Map<String,Object>> bm25SearchScopedResolved(@Param("query")String query,@Param("userId")String userId,
            @Param("collections")List<String> collections,@Param("documents")List<String> documents,@Param("limit")int limit);

    @Select("<script>SELECT id AS chunk_id, MATCH(content) AGAINST(#{query} IN BOOLEAN MODE) AS score " +
            "FROM kb_chunk WHERE user_id=#{userId} AND document_id IN (SELECT id FROM kb_document WHERE status='READY' AND user_id=#{userId}) " +
            "<if test='collections != null and !collections.isEmpty()'>AND collection_id IN <foreach collection='collections' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "<if test='documents != null and !documents.isEmpty()'>AND document_id IN <foreach collection='documents' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "AND REGEXP_LIKE(content,#{captionPattern},'im') <if test='documents == null or documents.isEmpty()'>AND 1=0 </if>ORDER BY score DESC,ordinal ASC LIMIT #{limit}</script>")
    List<Map<String,Object>> tableSearchScopedResolved(@Param("captionPattern")String captionPattern,
            @Param("query")String query,@Param("userId")String userId,
            @Param("collections")List<String> collections,@Param("documents")List<String> documents,@Param("limit")int limit);

    @Insert("""
            <script>
            INSERT INTO kb_chunk
                (id, document_id, collection_id, user_id, ordinal, content, token_count,
                 created_at, source_start, source_end, source_page, source_title)
            VALUES
            <foreach collection="rows" item="row" separator=",">
                (#{row.id}, #{row.documentId}, #{row.collectionId}, #{row.userId},
                 #{row.ordinal}, #{row.content}, #{row.tokenCount}, #{row.createdAt},
                 #{row.sourceStart,jdbcType=INTEGER}, #{row.sourceEnd,jdbcType=INTEGER},
                 #{row.sourcePage,jdbcType=INTEGER}, #{row.sourceTitle,jdbcType=VARCHAR})
            </foreach>
            </script>
            """)
    int insertBatch(@Param("rows") List<KbChunk> rows);

    @Select("<script>SELECT id AS chunk_id, MATCH(content) AGAINST(#{query} IN BOOLEAN MODE) AS score " +
            "FROM kb_chunk WHERE user_id=#{userId} AND document_id IN (SELECT id FROM kb_document WHERE status='READY' AND active_version=TRUE) " +
            "<if test='collections != null and !collections.isEmpty()'>AND collection_id IN <foreach collection='collections' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "<if test='documents != null and !documents.isEmpty()'>AND document_id IN <foreach collection='documents' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "AND MATCH(content) AGAINST(#{query} IN BOOLEAN MODE) &gt; 0 ORDER BY score DESC LIMIT #{limit}</script>")
    List<Map<String,Object>> bm25SearchScoped(@Param("query")String query,@Param("userId")String userId,
            @Param("collections")List<String> collections,@Param("documents")List<String> documents,@Param("limit")int limit);

    @Select("<script>SELECT id AS chunk_id, MATCH(content) AGAINST(#{query} IN BOOLEAN MODE) AS score " +
            "FROM kb_chunk WHERE user_id=#{userId} AND document_id IN (SELECT id FROM kb_document WHERE status='READY' AND active_version=TRUE) " +
            "<if test='collections != null and !collections.isEmpty()'>AND collection_id IN <foreach collection='collections' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "<if test='documents != null and !documents.isEmpty()'>AND document_id IN <foreach collection='documents' item='id' open='(' separator=',' close=')'>#{id}</foreach> </if>" +
            "AND REGEXP_LIKE(content,#{captionPattern},'im') ORDER BY score DESC,ordinal ASC LIMIT #{limit}</script>")
    List<Map<String,Object>> tableSearchScoped(@Param("captionPattern")String captionPattern,
            @Param("query")String query,@Param("userId")String userId,
            @Param("collections")List<String> collections,@Param("documents")List<String> documents,@Param("limit")int limit);


    @Select("SELECT id AS chunk_id, MATCH(content) AGAINST(#{query} IN BOOLEAN MODE) AS score " +
            "FROM kb_chunk WHERE user_id = #{userId} " +
            "AND document_id IN (SELECT id FROM kb_document WHERE status = 'READY' AND active_version=TRUE) " +
            "AND MATCH(content) AGAINST(#{query} IN BOOLEAN MODE) > 0 " +
            "ORDER BY score DESC LIMIT #{limit}")
    List<Map<String, Object>> bm25Search(@Param("query") String query,
                                         @Param("userId") String userId,
                                         @Param("limit") int limit);

    @Select("SELECT id AS chunk_id, MATCH(content) AGAINST(#{query} IN BOOLEAN MODE) AS score " +
            "FROM kb_chunk WHERE user_id = #{userId} AND collection_id = #{collectionId} " +
            "AND document_id IN (SELECT id FROM kb_document WHERE status = 'READY' AND active_version=TRUE) " +
            "AND MATCH(content) AGAINST(#{query} IN BOOLEAN MODE) > 0 " +
            "ORDER BY score DESC LIMIT #{limit}")
    List<Map<String, Object>> bm25SearchInCollection(@Param("query") String query,
                                                      @Param("userId") String userId,
                                                      @Param("collectionId") String collectionId,
                                                      @Param("limit") int limit);
}
