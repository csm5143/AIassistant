package com.aiproject.aiassitant.module.knowledge.service;
/** Counts real requests; zero-token cache hits do not count as provider requests. */
public class RetrievalStats {
    public int embeddingRequests, embeddingCacheHits, rerankRequests, rerankDocuments, retrievalCacheHits, lexicalQueries;
    public long embeddingTokens, rerankInputChars, elapsedMs;
    public int reportedEmbeddingRequests;
    public int evidenceChars;
    public int evidenceReuseQueries,reusedEvidenceChunks,comparisonDocuments;
    public int anchorScanRows,anchorScanTruncated;
    public int evidenceFocusQueries,evidenceFocusPruned;
    public boolean degraded;
    private final java.util.List<java.util.Map<String,Object>> candidates=new java.util.ArrayList<>();
    public void candidate(com.aiproject.aiassitant.module.knowledge.entity.KbChunk c,String stage,Double score,String reason){
        if(candidates.size()>=128)return;
        var row=new java.util.LinkedHashMap<String,Object>();row.put("chunkId",c.getId());row.put("documentId",c.getDocumentId());
        row.put("page",c.getSourcePage());row.put("stage",stage);if(score!=null&&Double.isFinite(score))row.put("score",score);row.put("reason",reason);
        candidates.add(row);
    }
    public java.util.Map<String,Object> view(){
        var result=new java.util.LinkedHashMap<String,Object>();
        result.put("embeddingRequests",embeddingRequests);result.put("embeddingTokens",embeddingTokens);result.put("embeddingCacheHits",embeddingCacheHits);
        result.put("embeddingUsageComplete",reportedEmbeddingRequests==embeddingRequests);
        result.put("rerankRequests",rerankRequests);result.put("rerankDocuments",rerankDocuments);result.put("rerankInputChars",rerankInputChars);
        result.put("retrievalCacheHits",retrievalCacheHits);result.put("lexicalQueries",lexicalQueries);result.put("retrievalMs",elapsedMs);result.put("evidenceChars",evidenceChars);result.put("degraded",degraded);
        result.put("evidenceReuseQueries",evidenceReuseQueries);result.put("reusedEvidenceChunks",reusedEvidenceChunks);result.put("comparisonDocuments",comparisonDocuments);
        result.put("candidateDecisions",java.util.List.copyOf(candidates));result.put("candidateTraceLimit",128);
        result.put("anchorScanRows",anchorScanRows);result.put("anchorScanTruncated",anchorScanTruncated);
        result.put("evidenceFocusQueries",evidenceFocusQueries);result.put("evidenceFocusPruned",evidenceFocusPruned);
        return result;
    }
}
