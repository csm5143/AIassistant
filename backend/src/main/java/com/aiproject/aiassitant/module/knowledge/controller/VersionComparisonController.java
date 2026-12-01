package com.aiproject.aiassitant.module.knowledge.controller;

import com.aiproject.aiassitant.common.*;
import com.aiproject.aiassitant.module.knowledge.service.VersionComparisonService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/knowledge/documents/{documentId}/comparisons")
@RequiredArgsConstructor
public class VersionComparisonController {
    private final VersionComparisonService comparisons;
    private final com.aiproject.aiassitant.module.knowledge.service.VersionExplanationService explanations;
    public record CompareRequest(String afterVersionId){}
    @PostMapping public R<Map<String,Object>> start(@PathVariable String documentId,@RequestBody CompareRequest request)throws IOException{return R.ok(comparisons.start(SecurityUtil.getCurrentUserId(),documentId,request.afterVersionId()));}
    @GetMapping("/{taskId}") public R<Map<String,Object>> get(@PathVariable String documentId,@PathVariable String taskId)throws IOException{return R.ok(comparisons.get(SecurityUtil.getCurrentUserId(),documentId,taskId));}
    @GetMapping("/{taskId}/changes/{changeId}/source") public R<Map<String,Object>> source(@PathVariable String documentId,@PathVariable String taskId,@PathVariable String changeId,@RequestParam String side,@RequestParam(defaultValue="0")int offset)throws IOException{return R.ok(comparisons.source(SecurityUtil.getCurrentUserId(),documentId,taskId,changeId,side,offset));}
    @PostMapping("/{taskId}/explanations") public R<Map<String,Object>> explain(@PathVariable String documentId,@PathVariable String taskId,@RequestBody com.aiproject.aiassitant.module.knowledge.service.VersionExplanationService.Request request)throws IOException{return R.ok(explanations.start(SecurityUtil.getCurrentUserId(),documentId,taskId,request));}
    @GetMapping("/{taskId}/explanations/{explanationId}") public R<Map<String,Object>> explanation(@PathVariable String documentId,@PathVariable String taskId,@PathVariable String explanationId)throws IOException{
        var task=comparisons.explanation(SecurityUtil.getCurrentUserId(),documentId,taskId,explanationId);
        var view=new java.util.LinkedHashMap<String,Object>();view.put("id",task.id);view.put("status",task.status);view.put("note",task.note);view.put("result",task.result);view.put("modelRequests",task.modelRequests);view.put("reportedModelRequests",task.reportedModelRequests);view.put("promptTokens",task.promptTokens);view.put("completionTokens",task.completionTokens);view.put("usageIncomplete",task.modelRequests>task.reportedModelRequests);return R.ok(view);
    }
}
