package com.aiproject.aiassitant.module.ai.service;

import com.aiproject.aiassitant.module.chat.entity.ChatSession;
import com.aiproject.aiassitant.module.tools.workspace.ToolFileStore;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChatTurnRouterTest {
    private final ChatSession session = new ChatSession();
    private final ToolFileStore.Asset exam = asset("exam", "模拟试卷.pdf");
    private final ToolFileStore.Asset guide = asset("guide", "政治讲义.pdf");

    @Test void retainedAttachmentsDoNotForceTheFullPathForGreetings() {
        session.setKnowledgeMode("AUTO");
        assertEquals(ChatTurnRouter.Kind.CHAT, plan("你好", List.of(exam)).kind());
    }

    @Test void explicitAttachmentSelectionNarrowsEvenWhenAKnowledgeCollectionIsSelected() {
        session.setKnowledgeMode("SELECTED");
        var result = plan("只看政治讲义.pdf，解释第3页", List.of(exam,guide));
        assertEquals(ChatTurnRouter.Kind.ATTACHMENT, result.kind());
        assertEquals(List.of("guide"), result.attachmentIds());
        assertFalse(result.preparedReader());
        var follow = ChatTurnRouter.plan(session, "那下一页呢？", List.of(exam,guide), false,
                false,false,List.of("只看政治讲义.pdf，解释第3页"),ChatTurnRouter.Kind.ATTACHMENT,List.of("guide"));
        assertEquals(List.of("guide"), follow.attachmentIds());
        assertEquals(ChatTurnRouter.Kind.ATTACHMENT, follow.kind());
    }

    @Test void explicitMixedRequestKeepsBothSourcesEvenIfKnowledgeIsDisabled() {
        session.setKnowledgeMode("NONE");
        var result = plan("结合模拟试卷.pdf和知识库的政治讲义.pdf，解释第5题",List.of(exam));
        assertEquals(ChatTurnRouter.Kind.MIXED,result.kind());
        assertFalse(result.preparedReader());
        assertEquals("结合对话附件和知识库的政治讲义.pdf，解释第5题",
                ChatTurnRouter.knowledgeQuestion("结合模拟试卷.pdf和知识库的政治讲义.pdf，解释第5题",List.of(exam)));
        var follow = ChatTurnRouter.plan(session, "那下一项呢？", List.of(exam,guide), false,
                false,false,List.of(),ChatTurnRouter.Kind.MIXED,List.of("exam"));
        assertEquals(ChatTurnRouter.Kind.MIXED, follow.kind());
        assertEquals(List.of("exam"), follow.attachmentIds());
    }

    @Test void onlyKnowledgeCannotInheritAttachmentAndPinnedVersionWins() {
        session.setKnowledgeMode("SELECTED");
        assertEquals(ChatTurnRouter.Kind.KNOWLEDGE, plan("只看知识库讲义，不用附件",List.of(exam)).kind());
        assertEquals(ChatTurnRouter.Kind.KNOWLEDGE, ChatTurnRouter.plan(session, "只看附件",List.of(exam),
                false,true,false,List.of(),null,List.of()).kind());
    }

    @Test void preservesPdfReadingOptionsAndDirectFileActions() {
        session.setKnowledgeMode("AUTO");
        var read = plan("请核对第3页的双栏版面",List.of(exam));
        assertTrue(read.preparedReader());
        assertTrue(read.textFirst());
        assertTrue(read.layout());
        assertEquals(3,read.page());
        var full = plan("请对这份 PDF 全文精读",List.of(exam));
        assertTrue(full.preparedReader());
        assertFalse(full.textFirst());
        assertEquals(ChatTurnRouter.Kind.FILE_OPERATION,plan("把这份 PDF 的第 3 页导出",List.of(exam)).kind());
        assertEquals(ChatTurnRouter.Kind.FILE_OPERATION,plan("只把这份 PDF 的第 3 页导出",List.of(exam)).kind());
    }

    private ChatTurnRouter.Plan plan(String question, List<ToolFileStore.Asset> files) {
        return ChatTurnRouter.plan(session,question,files,false,false,false,List.of(),null,List.of());
    }

    private static ToolFileStore.Asset asset(String id, String name) {
        return new ToolFileStore.Asset(id,"session",name,"application/pdf",1,"upload","");
    }
}
