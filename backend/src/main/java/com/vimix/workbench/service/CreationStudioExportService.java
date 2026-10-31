package com.vimix.workbench.service;

import com.vimix.asset.mapper.AssetMapper;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.CreationStudioExportMapper;
import com.vimix.workbench.mapper.CreationStudioExportMapper.MediaRow;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.model.CreationStudioModels.Row;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongFunction;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Backs up existing local project bytes only. No model, authorization, mutation or remote-download dependency. */
@Service
public class CreationStudioExportService {
    private static final TypeReference<Map<String,Object>> DOCUMENT = new TypeReference<>() { };
    private static final int PAGE_SIZE=100,MAX_ITEMS=10_000,MAX_REFERENCES=3_000,MAX_JSON_BYTES=2*1024*1024;
    private static final long MAX_TOTAL_BYTES=50L*1024*1024*1024;
    private final ProjectService projects;
    private final CreationStudioMapper documents;
    private final CreationStudioExportMapper sources;
    private final AssetMapper assets;
    private final StorageService storage;
    private final VimixProperties properties;
    private final JsonMapper json;
    private final Clock clock;

    public CreationStudioExportService(ProjectService projects,CreationStudioMapper documents,CreationStudioExportMapper sources,
            AssetMapper assets,StorageService storage,VimixProperties properties,JsonMapper json,Clock clock) {
        this.projects=projects;this.documents=documents;this.sources=sources;this.assets=assets;this.storage=storage;
        this.properties=properties;this.json=json;this.clock=clock;
    }

    public static final class Archive implements AutoCloseable {
        private final Path path;private final String filename;
        private Archive(Path path,long projectId){this.path=path;this.filename="vimix-project-"+projectId+".zip";}
        public Path path(){return path;}
        public String filename(){return filename;}
        public long sizeBytes() throws IOException{return Files.size(path);}
        public void writeTo(OutputStream output) throws IOException {
            try(InputStream input=Files.newInputStream(path)){byte[] buffer=new byte[64*1024];int read;while((read=input.read(buffer))!=-1)output.write(buffer,0,read);}
        }
        @Override public void close() throws IOException{Files.deleteIfExists(path);}
    }
    public record Entry(String source,long id,String role,String status,String outcome,String reason,
            String entry,Long objectId,String mimeType,Long sizeBytes,String sha256) { }
    private record Included(String entry,long objectId,String mimeType,long bytes,String sha256) { }
    private static final class Context {
        final List<Entry> entries=new ArrayList<>();final Map<Long,Included> objects=new LinkedHashMap<>();
        long bytes;int sourceCount;
    }

    public Archive prepare(long userId,long projectId) {
        var project=projects.get(userId,projectId);
        if(project.id()!=projectId||project.userId()!=userId||!"STUDIO".equals(project.workspace()))throw BusinessException.notFound();
        Row row=documents.find(projectId).orElse(null);
        if(row!=null&&row.projectId()!=projectId)throw BusinessException.notFound();
        String raw=row==null?"{\"schemaVersion\":1,\"script\":\"\",\"assets\":[],\"shots\":[],\"settings\":{}}":row.documentJson();
        if(raw==null||raw.getBytes(StandardCharsets.UTF_8).length>MAX_JSON_BYTES)throw bad("项目文档过大，无法备份");
        Map<String,Object> document;
        try{document=json.readValue(raw,DOCUMENT);}catch(RuntimeException malformed){throw bad("项目文档无法读取，原数据未更改");}
        if(document==null)throw bad("项目文档无法读取，原数据未更改");
        Context context=new Context();Map<Long,List<String>> references=new LinkedHashMap<>();
        collect(document,"$",0,new int[]{0},references,context);
        if(references.size()>MAX_REFERENCES)throw bad("项目关联素材过多，请拆分备份");
        Path temp=null;
        try {
            Path directory=properties.dataPath().resolve("temporary/exports");Files.createDirectories(directory);
            temp=Files.createTempFile(directory,"studio-"+projectId+"-",".zip");
            try(ZipOutputStream zip=new ZipOutputStream(Files.newOutputStream(temp),StandardCharsets.UTF_8)) {
                zip.setLevel(Deflater.BEST_SPEED);writeBytes(zip,"project.json",raw.getBytes(StandardCharsets.UTF_8),context);
                for(var reference:references.entrySet()) {
                    AssetRow asset=assets.find(userId,reference.getKey()).orElse(null);
                    if(asset==null||asset.userId()!=userId){skip(context,"ASSET",reference.getKey(),String.join(",",reference.getValue()),"MISSING","ASSET_UNAVAILABLE");continue;}
                    addAsset(zip,context,userId,asset,"ASSET",asset.id(),String.join(",",reference.getValue()),"AVAILABLE");
                }
                page(after->sources.candidates(userId,projectId,after,PAGE_SIZE),candidate->{
                    if(candidate.userId()!=userId||candidate.projectId()!=projectId){skip(context,"CANDIDATE",candidate.id(),"result",candidate.status(),"NOT_OWNED");return;}
                    if(candidate.isDev()){skip(context,"CANDIDATE",candidate.id(),"result",candidate.status(),"DEVELOPMENT_RESULT");return;}
                    if(!"AVAILABLE".equals(candidate.status())){skip(context,"CANDIDATE",candidate.id(),"result",candidate.status(),"SAVED".equals(candidate.status())?"SAVED_RESULT_LISTED_AS_WORK":"RESULT_NOT_AVAILABLE");return;}
                    if(candidate.expiresAt()==null||!candidate.expiresAt().isAfter(clock.instant())){skip(context,"CANDIDATE",candidate.id(),"result",candidate.status(),"EXPIRED");return;}
                    addResult(zip,context,userId,projectId,candidate,"CANDIDATE");
                });
                page(after->sources.works(userId,projectId,after,PAGE_SIZE),work->{
                    if(work.userId()!=userId||work.projectId()!=projectId){skip(context,"WORK",work.id(),"result",work.status(),"NOT_OWNED");return;}
                    if(work.isDev()){skip(context,"WORK",work.id(),"result",work.status(),"DEVELOPMENT_RESULT");return;}
                    if("MOVED".equals(work.status())&&work.movedAssetId()!=null){
                        var moved=assets.find(userId,work.movedAssetId()).orElse(null);
                        if(moved==null||moved.userId()!=userId)skip(context,"WORK",work.id(),"moved-result",work.status(),"MOVED_ASSET_UNAVAILABLE");
                        else addAsset(zip,context,userId,moved,"WORK",work.id(),"moved-result",work.status());return;
                    }
                    if(!Set.of("ACTIVE","PERMANENT").contains(work.status())){skip(context,"WORK",work.id(),"result",work.status(),"ARCHIVED".equals(work.status())?"ARCHIVED":"EXPIRED_OR_REMOVED");return;}
                    if(!"PERMANENT".equals(work.status())&&!work.permanent()&&(work.expiresAt()==null||!work.expiresAt().isAfter(clock.instant()))){skip(context,"WORK",work.id(),"result",work.status(),"EXPIRED");return;}
                    addResult(zip,context,userId,projectId,work,"WORK");
                });
                var manifest=new LinkedHashMap<String,Object>();manifest.put("format","vimix-studio-backup");manifest.put("version",1);
                manifest.put("projectId",project.id());manifest.put("projectTitle",project.title());manifest.put("projectStatus",project.status());
                manifest.put("documentRevision",row==null?0:row.revision());manifest.put("exportedAt",clock.instant().toString());
                manifest.put("mediaBytes",context.bytes-raw.getBytes(StandardCharsets.UTF_8).length);
                manifest.put("entries",context.entries);manifest.put("remoteUrlsDownloaded",false);
                manifest.put("notes",List.of("project.json保留原可编辑文档，媒体对应关系见entries。","归档、过期、删除、开发与丢失结果列为SKIPPED。","不含登录凭证、账单、远端URL内容或新的生成结果。"));
                zip.setLevel(Deflater.BEST_SPEED);writeBytes(zip,"manifest.json",json.writeValueAsString(manifest).getBytes(StandardCharsets.UTF_8),context);
            }
            return new Archive(temp,projectId);
        } catch(IOException failure) {
            if(temp!=null)deleteQuietly(temp);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,"项目备份失败，原项目与素材未更改");
        } catch(RuntimeException failure) {if(temp!=null)deleteQuietly(temp);throw failure;}
    }

    private void collect(Object node,String path,int depth,int[] nodes,Map<Long,List<String>> references,Context context) {
        if(depth>40||++nodes[0]>100_000)throw bad("项目结构过于复杂，无法备份");
        if(node instanceof Map<?,?> map)for(var item:map.entrySet()) {
            String key=String.valueOf(item.getKey()),location=(path+"."+key);Object value=item.getValue();
            if(Set.of("assetId","firstFrameAssetId","mainReferenceAssetId").contains(key)&&value!=null)addReference(value,location,references,context);
            else if("referenceAssetIds".equals(key)&&value instanceof List<?> ids)for(Object id:ids)addReference(id,location,references,context);
            else if(value instanceof Map<?,?>||value instanceof List<?>)collect(value,location,depth+1,nodes,references,context);
        }
        else if(node instanceof List<?> list)for(int index=0;index<list.size();index++)collect(list.get(index),path+"["+index+"]",depth+1,nodes,references,context);
    }
    private void addReference(Object raw,String role,Map<Long,List<String>> references,Context context) {
        if(!(raw instanceof Number number)||!Double.isFinite(number.doubleValue())||number.doubleValue()!=number.longValue()||number.longValue()<1){skip(context,"ASSET",0,role,"INVALID","INVALID_REFERENCE");return;}
        var paths=references.computeIfAbsent(number.longValue(),ignored->new ArrayList<>());
        if(references.size()>MAX_REFERENCES)throw bad("项目关联素材过多，请拆分备份");
        if(paths.size()<4)paths.add(role.length()>256?role.substring(0,256):role);
    }
    @FunctionalInterface private interface RowConsumer { void accept(MediaRow row) throws IOException; }
    private void page(LongFunction<List<MediaRow>> query,RowConsumer consumer) throws IOException {
        long after=0;int count=0;
        while(true){List<MediaRow> page=query.apply(after);if(page==null||page.isEmpty())return;
            if(page.size()>PAGE_SIZE)throw bad("备份目录返回异常");
            for(var row:page){if(row.id()<=after||++count>MAX_ITEMS)throw bad("项目结果过多或目录异常，请拆分备份");after=row.id();consumer.accept(row);}
            if(page.size()<PAGE_SIZE)return;
        }
    }
    private void addResult(ZipOutputStream zip,Context context,long owner,long projectId,MediaRow row,String source) throws IOException {
        if("TEXT".equals(row.kind())){
            var text="CANDIDATE".equals(source)?sources.candidateText(owner,projectId,row.id()):sources.workText(owner,projectId,row.id());
            if(text.isEmpty()){skip(context,source,row.id(),"result",row.status(),"TEXT_UNAVAILABLE_OR_TOO_LARGE");return;}
            addText(zip,context,source,row.id(),"result",row.status(),text.get());return;
        }
        addObject(zip,context,owner,source,row.id(),"result",row.status(),row.objectId());
    }
    private void addAsset(ZipOutputStream zip,Context context,long owner,AssetRow asset,String source,long sourceId,String role,String status) throws IOException {
        if("TEXT".equals(asset.assetType())){if(asset.textContent()==null)skip(context,source,sourceId,role,status,"TEXT_UNAVAILABLE");else addText(zip,context,source,sourceId,role,status,asset.textContent());return;}
        addObject(zip,context,owner,source,sourceId,role,status,asset.objectId());
    }
    private void addText(ZipOutputStream zip,Context context,String source,long id,String role,String status,String text) throws IOException {
        byte[] bytes=text.getBytes(StandardCharsets.UTF_8);if(bytes.length>MAX_JSON_BYTES){skip(context,source,id,role,status,"TEXT_TOO_LARGE");return;}
        String name="texts/"+source.toLowerCase()+"-"+id+".txt";writeBytes(zip,name,bytes,context);
        context.entries.add(new Entry(source,id,role,status,"INCLUDED",null,name,null,"text/plain",(long)bytes.length,digest(bytes)));
    }
    private void addObject(ZipOutputStream zip,Context context,long owner,String source,long id,String role,String status,Long objectId) throws IOException {
        if(objectId==null){skip(context,source,id,role,status,"NO_LOCAL_OBJECT");return;}
        ObjectRow object;
        try{object=storage.object(objectId);}catch(BusinessException absent){skip(context,source,id,role,status,"OBJECT_UNAVAILABLE");return;}
        if(object.id()!=objectId||object.ownerUserId()!=owner){skip(context,source,id,role,status,"OBJECT_NOT_OWNED");return;}
        String extension=extension(object.mimeType());if(extension==null){skip(context,source,id,role,status,"UNSUPPORTED_MEDIA");return;}
        Included previous=context.objects.get(object.id());
        if(previous!=null){context.entries.add(included(source,id,role,status,previous));return;}
        Path local;
        try {
            Path root=switch(object.scope()){case "PERSISTENT"->properties.dataPath().resolve("persistent/objects");case "TEMPORARY"->properties.dataPath().resolve("temporary/candidates");case "REFERENCE"->properties.dataPath().resolve("temporary/reference");default->throw new IllegalStateException("invalid scope");};
            local=storage.path(object).toAbsolutePath().normalize();root=root.toAbsolutePath().normalize();
            if(!local.startsWith(root)){skip(context,source,id,role,status,"UNSAFE_STORAGE_PATH");return;}
            if(!Files.isRegularFile(local,LinkOption.NOFOLLOW_LINKS)){skip(context,source,id,role,status,"LOCAL_FILE_MISSING");return;}
            if(!local.toRealPath().startsWith(root.toRealPath())){skip(context,source,id,role,status,"UNSAFE_STORAGE_PATH");return;}
            if(object.sizeBytes()<=0||Files.size(local)!=object.sizeBytes()){skip(context,source,id,role,status,"LOCAL_FILE_SIZE_MISMATCH");return;}
        } catch(IllegalStateException invalid){skip(context,source,id,role,status,"UNSAFE_STORAGE_PATH");return;}
        catch(IOException absent){skip(context,source,id,role,status,"LOCAL_FILE_MISSING");return;}
        checkLimit(context,object.sizeBytes());
        String name="media/object-"+object.id()+"."+extension;MessageDigest digest=sha();
        try(InputStream input=Files.newInputStream(local,LinkOption.NOFOLLOW_LINKS)) {
            zip.setLevel(Deflater.NO_COMPRESSION);zip.putNextEntry(new ZipEntry(name));
            byte[] buffer=new byte[64*1024];long copied=0;int read;
            while((read=input.read(buffer))!=-1){copied+=read;if(copied>object.sizeBytes())throw new IOException("media changed");digest.update(buffer,0,read);zip.write(buffer,0,read);}
            if(copied!=object.sizeBytes())throw new IOException("media changed");zip.closeEntry();context.bytes+=copied;
        }
        Included entry=new Included(name,object.id(),object.mimeType(),object.sizeBytes(),HexFormat.of().formatHex(digest.digest()));
        context.objects.put(object.id(),entry);context.entries.add(included(source,id,role,status,entry));
    }
    private Entry included(String source,long id,String role,String status,Included value){return new Entry(source,id,role,status,"INCLUDED",null,value.entry(),value.objectId(),value.mimeType(),value.bytes(),value.sha256());}
    private void skip(Context context,String source,long id,String role,String status,String reason){if(++context.sourceCount>MAX_ITEMS*3)throw bad("项目结果过多，请拆分备份");context.entries.add(new Entry(source,id,role,status,"SKIPPED",reason,null,null,null,null,null));}
    private void checkLimit(Context context,long bytes){if(bytes<0||bytes>MAX_TOTAL_BYTES-context.bytes||context.entries.size()>MAX_ITEMS*3)throw bad("项目备份超过50GiB或文件过多，请拆分备份");}
    private void writeBytes(ZipOutputStream zip,String name,byte[] bytes,Context context) throws IOException {checkLimit(context,bytes.length);zip.putNextEntry(new ZipEntry(name));zip.write(bytes);zip.closeEntry();context.bytes+=bytes.length;}
    private static String extension(String mime){if(mime==null)return null;return switch(mime){case "image/png"->"png";case "image/jpeg"->"jpg";case "image/webp"->"webp";case "image/gif"->"gif";case "video/mp4"->"mp4";case "video/webm"->"webm";case "video/quicktime"->"mov";case "audio/mpeg"->"mp3";case "audio/wav","audio/x-wav"->"wav";case "audio/mp4"->"m4a";default->null;};}
    private static MessageDigest sha(){try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    private static String digest(byte[] bytes){return HexFormat.of().formatHex(sha().digest(bytes));}
    private static void deleteQuietly(Path path){try{Files.deleteIfExists(path);}catch(IOException ignored){/* A failed response must not delete source objects. */}}
    private static BusinessException bad(String message){return new BusinessException(ErrorCode.BAD_REQUEST,message);}
}
