package com.aiproject.aiassitant.module.knowledge.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("kb_version_event")
public class KbVersionEvent {
    @TableId(type=IdType.INPUT) private String id;
    private String userId,logicalDocumentId,versionId,previousVersionId,action,actorType,actorId;
    private LocalDateTime createdAt;
}
