package com.vimix.workbench.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class CreationStudioAiModels {
    private CreationStudioAiModels() { }
    public record QuoteRequest(String operation, Long textModelId, String reasoningEffort, Long maxPoints,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long parentTaskId) {
        public QuoteRequest(String operation,Long textModelId,String reasoningEffort,Long maxPoints) {
            this(operation,textModelId,reasoningEffort,maxPoints,null);
        }
    }
    public record RunRequest(String operation, long expectedRevision, String clientRequestId, Long textModelId,
            Long priceVersionId, String reasoningEffort, Long maxPoints,
            @JsonInclude(JsonInclude.Include.NON_NULL) String targetAssetId,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<String> targetShotIds,
            @JsonInclude(JsonInclude.Include.NON_NULL) Map<String,Object> originalRequest,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long parentTaskId) {
        public RunRequest(String operation,long expectedRevision,String clientRequestId,Long textModelId,
                Long priceVersionId,String reasoningEffort,Long maxPoints,String targetAssetId,List<String> targetShotIds,
                Map<String,Object> originalRequest) {
            this(operation,expectedRevision,clientRequestId,textModelId,priceVersionId,reasoningEffort,maxPoints,targetAssetId,targetShotIds,originalRequest,null);
        }
        public RunRequest(String operation,long expectedRevision,String clientRequestId,Long textModelId,
                Long priceVersionId,String reasoningEffort,Long maxPoints,String targetAssetId,List<String> targetShotIds) {
            this(operation,expectedRevision,clientRequestId,textModelId,priceVersionId,reasoningEffort,maxPoints,targetAssetId,targetShotIds,null);
        }
        public RunRequest(String operation,long expectedRevision,String clientRequestId,Long textModelId,
                Long priceVersionId,String reasoningEffort,Long maxPoints) {
            this(operation,expectedRevision,clientRequestId,textModelId,priceVersionId,reasoningEffort,maxPoints,null,null);
        }
        public RunRequest(String operation,long expectedRevision,String clientRequestId,Long textModelId,
                Long priceVersionId,String reasoningEffort,Long maxPoints,String targetAssetId) {
            this(operation,expectedRevision,clientRequestId,textModelId,priceVersionId,reasoningEffort,maxPoints,targetAssetId,null);
        }
    }
    public record DescriptionTarget(String id,String kind,String name,String description) { }
    public record Quote(String operation, long textModelId, String modelName, long priceVersionId,
            String reasoningEffort, long maxPoints, BigDecimal rateUncachedInput, BigDecimal rateOutput,
            BigDecimal rateCacheRead, BigDecimal rateCacheWrite, boolean isDev,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long parentTaskId,
            @JsonInclude(JsonInclude.Include.NON_NULL) String continuationRequestId,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long continuationBudgetMicro) {
        public Quote(String operation,long textModelId,String modelName,long priceVersionId,String reasoningEffort,long maxPoints,
                BigDecimal rateUncachedInput,BigDecimal rateOutput,BigDecimal rateCacheRead,BigDecimal rateCacheWrite,boolean isDev) {
            this(operation,textModelId,modelName,priceVersionId,reasoningEffort,maxPoints,rateUncachedInput,rateOutput,rateCacheRead,rateCacheWrite,isDev,null,null,null);
        }
    }
    public record Row(long taskId, long projectId, String operation, long sourceRevision, String requestHash,
            String sourceDocument, String resultJson, Instant createdAt, Instant updatedAt) { }
    public record Job(long taskId, long projectId, String clientRequestId, String operation, long sourceRevision, String sourceScript,
            String status, Long textModelId, Long priceVersionId, boolean isDev, Map<String,Object> result,
            String errorCode, String errorMessage, Instant createdAt, Instant updatedAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) DescriptionTarget targetAsset,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<Map<String,Object>> targetShots,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<Map<String,Object>> sourceAssets,
            @JsonInclude(JsonInclude.Include.NON_NULL) Map<String,Object> originalRequest,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long parentTaskId,
            @JsonInclude(JsonInclude.Include.NON_NULL) Map<String,Object> scriptBrief,
            @JsonInclude(JsonInclude.Include.NON_NULL) String sourceScriptDraft,
            @JsonInclude(JsonInclude.Include.NON_NULL) String progressText) {
        public Job(long taskId,long projectId,String clientRequestId,String operation,long sourceRevision,String sourceScript,
                String status,Long textModelId,Long priceVersionId,boolean isDev,Map<String,Object> result,
                String errorCode,String errorMessage,Instant createdAt,Instant updatedAt,DescriptionTarget targetAsset,
                List<Map<String,Object>> targetShots,List<Map<String,Object>> sourceAssets,Map<String,Object> originalRequest,Long parentTaskId,
                Map<String,Object> scriptBrief,String sourceScriptDraft) {
            this(taskId,projectId,clientRequestId,operation,sourceRevision,sourceScript,status,textModelId,priceVersionId,isDev,result,
                    errorCode,errorMessage,createdAt,updatedAt,targetAsset,targetShots,sourceAssets,originalRequest,parentTaskId,scriptBrief,sourceScriptDraft,null);
        }
        public Job(long taskId,long projectId,String clientRequestId,String operation,long sourceRevision,String sourceScript,
                String status,Long textModelId,Long priceVersionId,boolean isDev,Map<String,Object> result,
                String errorCode,String errorMessage,Instant createdAt,Instant updatedAt,DescriptionTarget targetAsset,
                List<Map<String,Object>> targetShots,List<Map<String,Object>> sourceAssets,Map<String,Object> originalRequest,Long parentTaskId) {
            this(taskId,projectId,clientRequestId,operation,sourceRevision,sourceScript,status,textModelId,priceVersionId,isDev,result,
                    errorCode,errorMessage,createdAt,updatedAt,targetAsset,targetShots,sourceAssets,originalRequest,parentTaskId,null,null);
        }
        public Job(long taskId,long projectId,String clientRequestId,String operation,long sourceRevision,String sourceScript,
                String status,Long textModelId,Long priceVersionId,boolean isDev,Map<String,Object> result,
                String errorCode,String errorMessage,Instant createdAt,Instant updatedAt,DescriptionTarget targetAsset,
                List<Map<String,Object>> targetShots,List<Map<String,Object>> sourceAssets,Map<String,Object> originalRequest) {
            this(taskId,projectId,clientRequestId,operation,sourceRevision,sourceScript,status,textModelId,priceVersionId,isDev,result,
                    errorCode,errorMessage,createdAt,updatedAt,targetAsset,targetShots,sourceAssets,originalRequest,null);
        }
        public Job(long taskId,long projectId,String clientRequestId,String operation,long sourceRevision,String sourceScript,
                String status,Long textModelId,Long priceVersionId,boolean isDev,Map<String,Object> result,
                String errorCode,String errorMessage,Instant createdAt,Instant updatedAt,DescriptionTarget targetAsset,
                List<Map<String,Object>> targetShots,List<Map<String,Object>> sourceAssets) {
            this(taskId,projectId,clientRequestId,operation,sourceRevision,sourceScript,status,textModelId,priceVersionId,
                    isDev,result,errorCode,errorMessage,createdAt,updatedAt,targetAsset,targetShots,sourceAssets,null);
        }
        public Job(long taskId,long projectId,String clientRequestId,String operation,long sourceRevision,String sourceScript,
                String status,Long textModelId,Long priceVersionId,boolean isDev,Map<String,Object> result,
                String errorCode,String errorMessage,Instant createdAt,Instant updatedAt) {
            this(taskId,projectId,clientRequestId,operation,sourceRevision,sourceScript,status,textModelId,priceVersionId,
                    isDev,result,errorCode,errorMessage,createdAt,updatedAt,null,null,null);
        }
        public Job(long taskId,long projectId,String clientRequestId,String operation,long sourceRevision,String sourceScript,
                String status,Long textModelId,Long priceVersionId,boolean isDev,Map<String,Object> result,
                String errorCode,String errorMessage,Instant createdAt,Instant updatedAt,DescriptionTarget targetAsset) {
            this(taskId,projectId,clientRequestId,operation,sourceRevision,sourceScript,status,textModelId,priceVersionId,
                    isDev,result,errorCode,errorMessage,createdAt,updatedAt,targetAsset,null,null);
        }
    }
}
