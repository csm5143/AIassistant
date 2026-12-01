package com.aiproject.aiassitant.module.knowledge.service;

import java.util.List;

/** Immutable per-turn evidence boundary, persisted with application checkpoints. */
public record EvidencePlan(int formatVersion,String userId,String selectionMode,String resolvedAt,
                           RetrievalScope scope,List<Version> versions) {
    public EvidencePlan {versions=List.copyOf(versions);}
    public record Version(String documentId,String logicalDocumentId,String collectionId,Integer versionNumber,
                          String filename,String contentHash,String snapshotHash) {}
}
