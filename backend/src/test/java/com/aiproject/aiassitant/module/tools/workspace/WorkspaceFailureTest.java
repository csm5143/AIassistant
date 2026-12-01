package com.aiproject.aiassitant.module.tools.workspace;
import com.aiproject.aiassitant.common.BizException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class WorkspaceFailureTest {
    @Test void actionableEmptySheetErrorSurvivesTheAsyncJob(){assertEquals("表格没有内容",WorkspaceJobs.failureNote(new BizException(400,"表格没有内容")));}
    @Test void internalPathsAndMissingComponentsAreNotExposed(){assertFalse(WorkspaceJobs.failureNote(new java.io.IOException("D:/private/secret-file" )).contains("private"));assertTrue(WorkspaceJobs.failureNote(new NoClassDefFoundError("private.Component")).contains("解析组件"));}
}
