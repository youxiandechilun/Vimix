package com.vimix.workbench.service.media;

/** 当前已接入协议的参考图能力；报价和执行使用同一限制，超限必须明确拒绝。 */
public final class MediaReferencePolicy {
    private MediaReferencePolicy() {}
    public record VideoInputCapabilities(boolean firstFrame,int maxReferenceImages,boolean referenceImagesWithFirstFrame,
            boolean referenceImagesWithoutFirstFrame,boolean referenceImagesReady,String unavailableReason) { }

    public static VideoInputCapabilities videoInputs(com.vimix.modelcfg.model.ModelRows.ModelRow model) {
        if (!"VIDEO".equals(model.kind())) return null;
        boolean images=model.inputs().contains("image");
        int maximum=images ? videoReferences(model.protocol()) : 0;
        boolean supported=java.util.Set.of("yuanai-video","openai-video","ark-video","dev").contains(model.protocol()) || model.isDev();
        boolean ready=maximum>0;
        String reason=!images ? "所选模型未声明图片输入能力" : maximum==0
                ? "当前视频适配器尚未接入辅助参考图" : null;
        boolean combination=maximum>0 && (!"yuanai-video".equals(model.protocol()) || "grok-imagine-video-1.5-6s".equals(model.modelId()));
        return new VideoInputCapabilities(images&&supported,maximum,combination,maximum>0,ready,reason);
    }

    public static int imageInputs(String protocol) {
        return switch (protocol) {
            case "openai-image" -> 4;
            case "ark-image" -> 1;
            default -> 4;
        };
    }
    public static int videoReferences(String protocol) {
        return java.util.Set.of("openai-video","yuanai-video").contains(protocol) ? 7 : 0;
    }

    public static void validateImage(MediaAdapter.Input input) {
        long additional = input.referenceImages().stream().filter(path -> !path.equals(input.inputImage())).distinct().count();
        if (additional > 0 && input.inputImage() == null) {
            throw new MediaAdapter.RejectedException("INPUT_INVALID", "参考图需要同时指定主图，不能忽略参考图生成");
        }
        int maximum = imageInputs(input.model().protocol());
        if ((input.inputImage() == null ? 0 : 1) + additional > maximum) {
            throw new MediaAdapter.RejectedException("CAPABILITY_UNSUPPORTED", "所选图片协议最多支持 " + maximum + " 张输入图，请减少参考图片或更换模型");
        }
    }

    public static void validateVideo(MediaAdapter.Input input) {
        long references = input.referenceImages().stream().filter(path -> !path.equals(input.inputImage())).distinct().count();
        int maximum = videoReferences(input.model().protocol());
        if (references > maximum) throw new MediaAdapter.RejectedException("CAPABILITY_UNSUPPORTED",
                "所选视频协议支持额外参考图数量为 " + maximum + "，请检查输入或更换模型");
    }
}
