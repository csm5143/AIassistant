package com.aiproject.aiassitant.module.knowledge.service;
import com.aiproject.aiassitant.module.chat.entity.ChatMessage;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class DocumentQuestionTest {
    ChatMessage user(String text,String session){var m=new ChatMessage();m.setRole("user");m.setSessionId(session);m.setContent(text);return m;}
    @Test void switchInheritsFieldsWithoutCopyingTheOldFactsOrFilename(){
        var first=user("先只看初筛.md，岗位总数与计划招录人数？","s");
        var fields=DocumentQuestion.fields("改看定稿.md，回答它的这两个数。",List.of(first),"s");assertTrue(fields.summary());
        var plan=new EvidencePlan(1,"owner","PINNED","now",new RetrievalScope(List.of(),List.of("b"),false,true),List.of(new EvidencePlan.Version("b","b","kb",1,"定稿.md","h","s")));
        String query=DocumentQuestion.query("改看定稿.md，回答它的这两个数。",fields,plan);
        assertTrue(query.contains("汇总数量"));assertFalse(query.contains("初筛.md"));assertFalse(query.contains("定稿.md"));
    }
    @Test void assistantNumbersAndOtherSessionsCannotSupplyFields(){
        var fake=user("岗位总数999999人","s");fake.setRole("assistant");
        assertFalse(DocumentQuestion.fields("这两个数？",List.of(fake,user("招录人数？","other")),"s").active());
    }
    @Test void explicitNewFieldsAndTopicBoundariesDoNotInherit(){
        var history=List.of(user("岗位总数？","s"),user("换个话题，设置主题","s"));
        assertFalse(DocumentQuestion.fields("这两个数？",history,"s").active());
        assertFalse(DocumentQuestion.fields("换个话题，这两个数？",List.of(user("人数？","s")),"s").active());
        var fields=DocumentQuestion.fields("请核对筛选条件",List.of(user("岗位总数？","s")),"s");assertTrue(fields.conditions());assertFalse(fields.summary());
    }
    @Test void filenameTermsCannotCreateAnIntent(){assertFalse(DocumentQuestion.fields("打开岗位总数.md",List.of(),"s").active());}
    @Test void conditionCheckIsNotConfusedWithARequestForAnArithmeticDifference(){
        var fields=DocumentQuestion.fields("两份报告的筛选条件完全相同吗？",List.of(),"s");assertTrue(fields.conditions());assertFalse(fields.summary());
    }
    @Test void rankingAndPerRowQuestionsDoNotGetRewrittenIntoAggregateOrHeaderLookups(){
        for(String q:List.of("招录人数最多的岗位是什么？","各个岗位的资格要求","每个岗位的人数","按省份分组统计人数"))assertFalse(DocumentQuestion.fields(q,List.of(),"s").active(),q);
    }
    @Test void otherDomainsDoNotGetRecruitmentTermsInjectedIntoTheirQuery(){
        String q="账户总数是多少？";String query=DocumentQuestion.query(q,DocumentQuestion.fields(q,List.of(),"s"),null);
        assertTrue(query.contains("账户总数"));assertFalse(query.contains("招录"));assertFalse(query.contains("岗位"));
    }
}
