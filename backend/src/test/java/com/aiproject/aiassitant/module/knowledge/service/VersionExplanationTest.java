package com.aiproject.aiassitant.module.knowledge.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class VersionExplanationTest {
    final ObjectMapper json=new ObjectMapper();
    final Map<String,Map<String,String>> sources=Map.of("change-1",Map.of("before","住宿上限300元，仅适用于正式员工。","after","住宿上限400元，不含试用期员工。"));
    Map<String,Object> item(){return new LinkedHashMap<>(Map.of("changeId","change-1","summary","上限由300元调整为400元","impact","适用范围需要同时核对","uncertainty","不推断生效日期","quotes",List.of(Map.of("side","before","text","住宿上限300元"),Map.of("side","after","text","住宿上限400元"))));}
    String response(Map<String,Object> row)throws Exception{return json.writeValueAsString(Map.of("items",List.of(row)));}
    @Test void dualSideQuotesAreLocatedButDoNotClaimSemanticVerification()throws Exception{var result=VersionExplanationService.validate(response(item()),sources,json);assertEquals(1,result.size());assertFalse(result.get(0).containsKey("supported"));}
    @Test void fabricatedQuoteIsRejected()throws Exception{var row=item();row.put("quotes",List.of(Map.of("side","before","text","住宿上限999元"),Map.of("side","after","text","住宿上限400元")));assertThrows(IllegalArgumentException.class,()->VersionExplanationService.validate(response(row),sources,json));}
    @Test void quoteFromWrongSideIsRejected()throws Exception{var row=item();row.put("quotes",List.of(Map.of("side","before","text","住宿上限400元"),Map.of("side","after","text","住宿上限400元")));assertThrows(IllegalArgumentException.class,()->VersionExplanationService.validate(response(row),sources,json));}
    @Test void missingOldSideQuoteIsRejected()throws Exception{var row=item();row.put("quotes",List.of(Map.of("side","after","text","住宿上限400元")));assertThrows(IllegalArgumentException.class,()->VersionExplanationService.validate(response(row),sources,json));}
    @Test void modelCannotCiteUnselectedChange()throws Exception{var row=item();row.put("changeId","change-999");assertThrows(IllegalArgumentException.class,()->VersionExplanationService.validate(response(row),sources,json));}
    @Test void omittedChangeDoesNotBecomeAnImplicitNoChangeConclusion(){assertThrows(IllegalArgumentException.class,()->VersionExplanationService.validate("{\"items\":[]}",sources,json));}
    @Test void appendedUnstructuredOutputIsRejected()throws Exception{assertThrows(Exception.class,()->VersionExplanationService.validate(response(item())+"其他内容",sources,json));}
    @Test void emptyQuotesAreNotEvidence()throws Exception{var row=item();row.put("quotes",List.of(Map.of("side","before","text"," "),Map.of("side","after","text","住宿上限400元")));assertThrows(IllegalArgumentException.class,()->VersionExplanationService.validate(response(row),sources,json));}
    @Test void addedTextNeedsOnlyNewSideEvidence()throws Exception{var row=item();row.put("quotes",List.of(Map.of("side","after","text","住宿上限400元")));assertEquals(1,VersionExplanationService.validate(response(row),Map.of("change-1",Map.of("after",sources.get("change-1").get("after"))),json).size());}
    @Test void duplicateRowsAreRejected()throws Exception{String raw=json.writeValueAsString(Map.of("items",List.of(item(),item())));assertThrows(IllegalArgumentException.class,()->VersionExplanationService.validate(raw,Map.of("change-1",sources.get("change-1"),"change-2",sources.get("change-1")),json));}
}
